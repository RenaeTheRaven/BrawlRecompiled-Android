package com.wither.nsmbw;

import android.app.Activity;
import android.app.ActivityOptions;
import android.content.Context;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.util.Log;
import android.view.Display;

import java.io.File;

/**
 * The device's screens. A screen built into the device (the AYN Thor's bottom screen) shows the companion; an
 * external one (USB-C / DisplayPort, a dock's HDMI, a wireless display) shows the game itself, with no companion.
 */
final class Screens {
    private static final String TAG = "NSMBW";

    // android.view.Display.getType() values (hidden API, stable since Android 4.2).
    private static final int TYPE_INTERNAL = 1;
    private static final int TYPE_EXTERNAL = 2;
    private static final int TYPE_WIFI = 3;
    private static final int TYPE_OVERLAY = 4;

    private Screens() {}

    /** Display.getType(), or -1 when the platform hides it. */
    static int type(Display display) {
        try {
            return (int) Display.class.getMethod("getType").invoke(display);
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(TAG, "cannot read the type of display " + display.getDisplayId(), e);
            return -1;
        }
    }

    /**
     * Testing without a monitor: with files/debug-overlay-external present, a developer-options "Simulate secondary
     * displays" screen counts as external.
     */
    private static boolean overlayCountsAsExternal(Context context) {
        final File dir = context.getExternalFilesDir(null);
        return dir != null && new File(dir, "debug-overlay-external").isFile();
    }

    static boolean isExternal(Context context, Display display) {
        if (display.getDisplayId() == Display.DEFAULT_DISPLAY) return false;
        final int type = type(display);
        return type == TYPE_EXTERNAL || type == TYPE_WIFI || (type == TYPE_OVERLAY && overlayCountsAsExternal(context));
    }

    /** A connected external screen, or null. */
    static Display external(Context context) {
        final DisplayManager dm = context.getSystemService(DisplayManager.class);
        if (dm == null) return null;
        for (Display d : dm.getDisplays()) {
            if (d.getState() != Display.STATE_OFF && isExternal(context, d)) return d;
        }
        return null;
    }

    /** A second screen built into the device for the companion, or null; never an external one. */
    static Display builtInSecond(Context context, int own) {
        final DisplayManager dm = context.getSystemService(DisplayManager.class);
        if (dm == null) return null;
        for (Display d : dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
            if (d.getDisplayId() != own && type(d) == TYPE_INTERNAL) return d;
        }
        return null;
    }

    /** Starts the game on the external screen when one is connected, else where the caller is. */
    static void startGame(Activity from) {
        final Intent intent = new Intent(from, GameActivity.class);
        final Display external = external(from);
        if (external == null) {
            from.startActivity(intent);
            return;
        }
        try {
            final ActivityOptions options = ActivityOptions.makeBasic();
            options.setLaunchDisplayId(external.getDisplayId());
            from.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), options.toBundle());
            Log.i(TAG, "game started on external display " + external.getDisplayId());
        } catch (RuntimeException e) {  // SecurityException when the display won't take this app
            Log.w(TAG, "cannot start on display " + external.getDisplayId() + "; using this screen", e);
            from.startActivity(new Intent(from, GameActivity.class));
        }
    }
}
