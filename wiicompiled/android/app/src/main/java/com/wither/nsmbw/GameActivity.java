package com.wither.nsmbw;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.os.Process;
import android.system.Os;
import android.util.Log;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Toast;

import org.libsdl.app.SDLActivity;

/**
 * The game: SDL's activity running libmain.so (the translated game, its runtime, SDL and Dawn,
 * linked into one library), with the on-screen remote and the phone's motion on top.
 */
public final class GameActivity extends SDLActivity
        implements TouchControlsView.Listener, MotionInput.Listener {
    private static final String TAG = "NSMBW";

    /** Player 1's on-screen remote and motion (runtime/src/android/android_bridge.cpp). */
    static native void nativeSetTouchState(int buttons, boolean shake, float tilt);
    /** The on-screen GameCube controller for port 1 (dolphin/pad.h bits, sticks -100..100, up positive). */
    static native void nativeSetTouchPad(boolean shown, int buttons, int stickX, int stickY, int cStickX, int cStickY);
    /** Whether the game's settings window is up (it takes the screen's touches). */
    static native boolean nativeOverlayOpen();
    static native int[] nativeMatchHud();

    /** The Display menu: aspect, render scale (480 lines per 1x), FPS counter (DisplaySettings). */
    static native void nativeApplyDisplaySettings(int aspect, float renderScale, boolean showFps);

    /** "GPU name\n1|0": the GPU the game draws with and whether its compatibility fixes are on. */
    static native String nativeGraphicsInfo();

    /** What this phone is called in LAN room lists (netplay). */
    static native void nativeSetDeviceName(String name);

    /** Whether this run is a LAN session, and leaving one (the host keeps the session's save). */
    static native boolean nativeSessionActive();
    static native void nativePrepareToLeave();
    /** A tap on the game's menus, as fractions of the screen. */
    static native void nativeTap(float x, float y);
    /** Whether a menu that taps drive is up (the remote is hidden then). */
    static native boolean nativeTapScreen();
    /** {render scale, show FPS, aspect} after the game's own settings window changed them, else null. */
    static native float[] nativeTakeSettings();

    private WifiManager.MulticastLock multicastLock;

    private AppSettings settings;
    private boolean bootWidescreen;  // the game reads 4:3 versus widescreen once, when it starts
    private TouchControlsView touch;
    private MotionInput motion;
    private boolean nativeReady;
    private boolean motionShake;
    private int padButtons, padStickX, padStickY, padCStickX, padCStickY;
    private boolean overlayOpen;
    private android.hardware.input.InputManager inputManager;
    private final android.hardware.input.InputManager.InputDeviceListener gamepadListener =
            new android.hardware.input.InputManager.InputDeviceListener() {
                @Override public void onInputDeviceAdded(int id) { updateTouchVisibility(); }
                @Override public void onInputDeviceRemoved(int id) { updateTouchVisibility(); }
                @Override public void onInputDeviceChanged(int id) { updateTouchVisibility(); }
            };
    private float motionTilt;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        settings = new AppSettings(this);
        bootWidescreen = settings.aspectMode() != AppSettings.ASPECT_4_3;
        try {
            AppFiles.prepareRuntime(this);
            AppFiles.writeConfig(this, settings);
            // Read by runtime/src/platform/host_platform.cpp before anything else starts.
            if (BuildConfig.MALI_DIAGNOSTIC) Os.setenv("BRAWL_MALI_DIAGNOSTIC", "1", true);
            Os.setenv("WIICOMPILED_RUNTIME_DIR", AppFiles.runtimeDir(this).getAbsolutePath(), true);
            Os.setenv("WIICOMPILED_DATA_DIR", AppFiles.dataDir(this).getAbsolutePath(), true);
            // The translated battle code lets fighters drift upward after jumps in Smash Universe.
            // Limit the interpreter fallback to this game process and the verified US code list.
            if (AppFiles.checkMods(this).needsUniverseCompatibility()) {
                Os.setenv("BRAWL_INTERPRET", "8070A940-80760000", true);
            }
        } catch (Exception e) {
            Log.e(TAG, "could not prepare the game's files", e);
            Toast.makeText(this, "Could not prepare the game's files: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
        AppDiagnostics.markGameStarted(this);
        super.onCreate(savedInstanceState);
        final android.hardware.display.DisplayManager displays =
                getSystemService(android.hardware.display.DisplayManager.class);
        if (displays != null) displays.registerDisplayListener(displayListener, focusHandler);
        nativeReady = !SDLActivity.mBrokenLibraries;
        if (nativeReady) {
            nativeSetDeviceName(deviceName());
        }
        // LAN rooms are found with broadcasts, which many Wi-Fi drivers drop unless an app holds this.
        final WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wifi != null) {
            multicastLock = wifi.createMulticastLock("nsmbw-lan");
            multicastLock.setReferenceCounted(false);
            multicastLock.acquire();
        }

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // The on-screen GameCube controller (player 1), over the game. Shown while no gamepad is connected unless
        // the Controls setting says otherwise; hidden, it takes no touches.
        touch = new TouchControlsView(this);
        touch.setListener(this);
        addContentView(touch, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        inputManager = getSystemService(android.hardware.input.InputManager.class);
        if (inputManager != null) inputManager.registerInputDeviceListener(gamepadListener, focusHandler);
        applyControlSettings();
        motion = new MotionInput(this, this);
    }

    /** SDL is linked into libmain.so, so that one library is all there is to load. */
    @Override
    protected String[] getLibraries() {
        return new String[] {BuildConfig.DUAL ? AppFiles.active(this).library : "main"};
    }

    /**
     * A PC-built APK carries libmain.so; the on-device builder's APK carries none, and the game is the library built
     * on this phone (DeviceBuilder), loaded from the app's files.
     */
    private String phoneBuiltLibrary() {
        if (new java.io.File(getApplicationInfo().nativeLibraryDir, "libmain.so").isFile()) return null;
        final java.io.File built = com.wither.nsmbw.build.DeviceBuilder.builtLibrary(this);
        return built != null ? built.getPath() : null;
    }

    @Override
    public void loadLibraries() {
        final String built = phoneBuiltLibrary();
        if (built == null) {
            super.loadLibraries();
            return;
        }
        System.loadLibrary("png16");  // libmain.so needs it; it ships in the APK
        System.load(built);
    }

    @Override
    protected String getMainSharedObject() {
        final String built = phoneBuiltLibrary();
        return built != null ? built : super.getMainSharedObject();
    }

    // The game's menus take taps and the remote hides while they are up; it comes back a moment
    // after they go, so it doesn't blink while one menu screen hands over to the next.
    private final android.os.Handler menuPoll = new android.os.Handler(android.os.Looper.getMainLooper());
    private long lastTapScreen;
    private final Runnable pollMenu = new Runnable() {
        @Override
        public void run() {
            final long now = android.os.SystemClock.uptimeMillis();
            if (nativeReady) {
                // The game's settings window: keep its choices, the config is rewritten at each start.
                final float[] changed = nativeTakeSettings();
                if (changed != null) {
                    settings.setResolutionScale(changed[0]);
                    settings.setShowFps(changed[1] > 0.5f);
                    if (changed.length > 2) settings.setAspectMode(Math.round(changed[2]));
                    if (changed.length > 3) settings.setSpinningCoins(changed[3] > 0.5f);
                    if (changed.length > 4) settings.setFrameGraph(changed[4] > 0.5f);
                }
            }
            if (nativeReady && companion != null) {
                try {
                    companion.update(nativeMatchHud());
                } catch (UnsatisfiedLinkError e) {
                    Log.e(TAG, "match HUD bridge missing from libmain.so", e);
                    companion.dismiss();
                    companion = null;
                }
            }
            if (nativeReady) {
                boolean open = false;
                try {
                    open = nativeOverlayOpen();
                } catch (UnsatisfiedLinkError e) {
                    // an older libmain.so: the controls simply stay up
                }
                if (open != overlayOpen) {
                    overlayOpen = open;
                    updateTouchVisibility();
                }
            }
            if (nativeReady && nativeTapScreen()) {
                lastTapScreen = now;
                touch.setMenuMode(true);
            } else if (now - lastTapScreen > 600) {
                touch.setMenuMode(false);
            }
            menuPoll.postDelayed(this, 100);
        }
    };

    @Override
    public void onTap(float x, float y) {
        if (nativeReady) nativeTap(x, y);
    }

    // Dual-screen focus (AYN Thor): a touch on the other screen moves input focus there while this activity stays
    // resumed, and the controller's buttons then go to whatever runs on that screen (Cocoon's menu on Start). When
    // this activity loses top-resumed state but is still resumed, it takes the focus back after a moment.
    private boolean resumed;
    private final android.os.Handler focusHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable reclaimFocus = () -> {
        // Split screen / freeform: the other app's focus is the player's choice, not a stray touch.
        if (!resumed || isFinishing() || getDisplay() == null || isInMultiWindowMode()) return;
        relaunchOn(getDisplay().getDisplayId(), "took the controller focus back from the other screen");
    };

    /** Brings this activity to the front of its display (only its own: see followDisplays). */
    private void relaunchOn(int displayId, String why) {
        // Re-launching this (singleTask) activity on its own display makes that display the focused one again;
        // moveTaskToFront alone leaves focus where it is when the task is already on top of its display.
        try {
            final android.content.Intent again = new android.content.Intent(this, GameActivity.class)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                            | android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION);
            final android.app.ActivityOptions options = android.app.ActivityOptions.makeBasic();
            options.setLaunchDisplayId(displayId);
            startActivity(again, options.toBundle());
            Log.i(TAG, why + " (display " + displayId + ")");
        } catch (RuntimeException e) {
            Log.w(TAG, "cannot bring the game to display " + displayId, e);
        }
    }

    // An external screen (USB-C, a dock) plugged in while playing closes the companion. The game itself can't follow
    // it: Android starts a second instance on the new display rather than moving this one, and the runtime starts
    // once per process, so the game opens there on its next start (Screens.startGame). Unplugged, the companion
    // returns on a built-in second screen.
    private final Runnable followDisplays = this::followDisplays;
    private boolean toldExternal;

    private void followDisplays() {
        if (isFinishing()) return;
        final android.view.Display external = Screens.external(this);
        if (external != null) {
            if (companion != null) {
                companion.dismiss();
                companion = null;
            }
            if (getDisplay() != null && getDisplay().getDisplayId() != external.getDisplayId() && !toldExternal) {
                toldExternal = true;
                Toast.makeText(this, "External screen connected: the game opens on it the next time you start it.",
                        Toast.LENGTH_LONG).show();
            }
        } else if (resumed) {
            showCompanion();
        }
        // A display coming or going moves Android's focused display (to the new screen, or to Cocoon on the Thor's
        // bottom screen), which takes the controller with it: bring the focus back to the game's own screen.
        if (resumed && !isInMultiWindowMode() && getDisplay() != null) {
            relaunchOn(getDisplay().getDisplayId(), "took the controller focus back after a screen change");
        }
    }

    private final android.hardware.display.DisplayManager.DisplayListener displayListener =
            new android.hardware.display.DisplayManager.DisplayListener() {
                @Override public void onDisplayAdded(int displayId) { followSoon(); }
                @Override public void onDisplayRemoved(int displayId) { followSoon(); }
                @Override public void onDisplayChanged(int displayId) {}
            };

    private void followSoon() {
        focusHandler.removeCallbacks(followDisplays);
        focusHandler.postDelayed(followDisplays, 700);
    }

    // Bottom-screen companion (match HUD, moves, controls) on the device's other screen, if it has one.
    private CompanionPresentation companion;

    private void showCompanion() {
        if (companion != null || getDisplay() == null) return;
        // An external screen shows the game only: no companion anywhere while one is connected.
        if (Screens.external(this) != null) return;
        final android.view.Display d = Screens.builtInSecond(this, getDisplay().getDisplayId());
        if (d != null) {
            try {
                BrawlData.loadMod(this);
                companion = new CompanionPresentation(this, d);
                companion.show();
                Log.i(TAG, "companion on display " + d.getDisplayId());
            } catch (RuntimeException e) {  // WindowManager.InvalidDisplayException and friends
                Log.w(TAG, "cannot show the companion on display " + d.getDisplayId(), e);
                companion = null;
            }
        }
    }

    @Override
    public void onTopResumedActivityChanged(boolean isTopResumedActivity) {
        super.onTopResumedActivityChanged(isTopResumedActivity);
        Log.i(TAG, "top resumed: " + isTopResumedActivity);
        focusHandler.removeCallbacks(reclaimFocus);
        if (!isTopResumedActivity) focusHandler.postDelayed(reclaimFocus, 300);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        menuPoll.removeCallbacks(pollMenu);
        menuPoll.post(pollMenu);
        hideSystemBars();
        showCompanion();
        if (motion != null) {
            motion.start(settings.motionTilt(), settings.motionShake());
        }
    }

    @Override
    protected void onPause() {
        resumed = false;
        focusHandler.removeCallbacks(reclaimFocus);
        if (companion != null) {
            companion.dismiss();
            companion = null;
        }
        menuPoll.removeCallbacks(pollMenu);
        if (motion != null) motion.stop();
        if (touch != null) touch.release();
        super.onPause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            hideSystemBars();
        } else if (touch != null) {
            touch.release();  // a dialog or the shade took the screen: let go of every button
        }
    }

    @Override
    public void onBackPressed() {
        onMenu();
    }

    /** SDL takes the Back key as keyboard input before onBackPressed: the Back menu gets it first. */
    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        if (event.getKeyCode() == android.view.KeyEvent.KEYCODE_BACK) {
            if (event.getAction() == android.view.KeyEvent.ACTION_UP && !event.isCanceled()) {
                onMenu();
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    /** "Start Menu": back to the launcher (its settings, Skip Start Menu); the game's process ends. */
    private void openStartMenu(boolean inSession) {
        if (inSession) {
            nativePrepareToLeave();  // the host keeps the session's progress
        }
        startActivity(new Intent(this, LauncherActivity.class)
                .putExtra(LauncherActivity.EXTRA_SHOW_START_MENU, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
        finish();
    }

    /** "Leave LAN Game": keep the host's progress, then start the game again on its own. */
    private void leaveSession() {
        nativePrepareToLeave();
        restartForSession();  // with the session file gone, the next start is an ordinary one
    }

    /** The name the user gave the phone, else its model. */
    private String deviceName() {
        String name = Settings.Global.getString(getContentResolver(), Settings.Global.DEVICE_NAME);
        if (name == null || name.trim().isEmpty()) {
            name = Build.MODEL;
        }
        return name == null ? "Phone" : name.trim();
    }

    /**
     * Network play: the runtime has written the session (netplay_start.cpp); start the game again in a
     * fresh process. The launcher waits for this one to end, then opens the game, which finds the
     * session and boots into it. Called from the game thread.
     */
    void restartForSession() {
        runOnUiThread(() -> {
            final Intent intent = new Intent(this, LauncherActivity.class)
                    .putExtra(LauncherActivity.EXTRA_RESTART_GAME, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(intent);
            finish();
        });
    }

    @Override
    protected void onDestroy() {
        if (multicastLock != null && multicastLock.isHeld()) {
            multicastLock.release();
        }
        focusHandler.removeCallbacks(followDisplays);
        if (inputManager != null) inputManager.unregisterInputDeviceListener(gamepadListener);
        final android.hardware.display.DisplayManager displays =
                getSystemService(android.hardware.display.DisplayManager.class);
        if (displays != null) displays.unregisterDisplayListener(displayListener);
        if (isFinishing()) AppDiagnostics.markGameFinished(this);
        super.onDestroy();
        if (isFinishing()) {
            // The runtime starts once per process; the next start must get a fresh one.
            Process.killProcess(Process.myPid());
        }
    }

    // --- input ---------------------------------------------------------------------------------

    @Override
    public void onPadInput(int buttons, int stickX, int stickY, int cStickX, int cStickY) {
        padButtons = buttons;
        padStickX = stickX;
        padStickY = stickY;
        padCStickX = cStickX;
        padCStickY = cStickY;
        pushPad();
    }

    private void pushPad() {
        if (!nativeReady) return;
        try {
            nativeSetTouchPad(touch.controlsVisible(), padButtons, padStickX, padStickY, padCStickX, padCStickY);
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "touch controller bridge missing from libmain.so", e);
        }
    }

    /** A real gamepad (not a keyboard, not a virtual device) is connected: the Thor's own controls count. */
    private boolean gamepadConnected() {
        for (int id : android.view.InputDevice.getDeviceIds()) {
            final android.view.InputDevice d = android.view.InputDevice.getDevice(id);
            if (d == null || d.isVirtual()) continue;
            final int sources = d.getSources();
            if ((sources & android.view.InputDevice.SOURCE_GAMEPAD) == android.view.InputDevice.SOURCE_GAMEPAD
                    || (sources & android.view.InputDevice.SOURCE_JOYSTICK) == android.view.InputDevice.SOURCE_JOYSTICK) {
                return true;
            }
        }
        return false;
    }

    private void updateTouchVisibility() {
        if (touch == null) return;
        final int mode = settings.touchMode();
        final boolean wanted = mode == AppSettings.TOUCH_ON || (mode == AppSettings.TOUCH_AUTO && !gamepadConnected());
        touch.setControlsVisible(wanted && !overlayOpen);
        pushPad();
    }

    @Override
    public void onMotion(float tilt, boolean shake) {
        motionTilt = tilt;
        motionShake = shake;
        pushInput();
    }

    private void pushInput() {
        if (!nativeReady) return;
        try {
            nativeSetTouchState(0, motionShake, motionTilt);
        } catch (UnsatisfiedLinkError e) {
            nativeReady = false;
            Log.e(TAG, "touch input bridge missing from libmain.so", e);
        }
    }

    private void applyControlSettings() {
        touch.setOpacity(settings.touchOpacity());
        touch.setHaptics(settings.haptics());
        updateTouchVisibility();
    }

    private void hideSystemBars() {
        getWindow().setDecorFitsSystemWindows(false);
        final WindowInsetsController controller = getWindow().getInsetsController();
        if (controller != null) {
            controller.hide(WindowInsets.Type.systemBars());
            controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }

    // --- menu ----------------------------------------------------------------------------------

    /**
     * The phone's Back gesture: back to the start menu (where the settings are), leave a LAN game,
     * or quit. There is no on-screen menu button; the game's own settings window (the gear on the
     * save file screen and the pause menus) covers resolution and the FPS counter while playing.
     */
    @Override
    public void onMenu() {
        touch.release();
        final boolean inSession = nativeReady && nativeSessionActive();
        final java.util.List<String> items = new java.util.ArrayList<>();
        items.add("Start Menu");
        if (inSession) items.add("Leave LAN Game");
        items.add("Quit Game");
        new AlertDialog.Builder(this)
                .setTitle("Super Smash Bros. Brawl")
                .setItems(items.toArray(new String[0]), (dialog, which) -> {
                    final String item = items.get(which);
                    if (item.equals("Start Menu")) openStartMenu(inSession);
                    else if (item.equals("Leave LAN Game")) leaveSession();
                    else finish();
                })
                .setNegativeButton("Back to the Game", null)
                .show();
    }
}
