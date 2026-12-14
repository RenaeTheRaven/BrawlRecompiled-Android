package com.wither.nsmbw;

import android.app.Activity;
import android.app.AlertDialog;
import android.util.DisplayMetrics;
import android.util.Log;

/**
 * The app's settings (Display and Controls), on the start menu. They are saved to the app's
 * preferences and written to Config.toml before every start; the game's own settings window (the
 * gear on the save file screen and the pause menus) changes resolution, aspect and the FPS counter
 * while playing, and the app keeps those choices. Mods picks the SD card build that loads (Config.toml
 * [mods] sd_codes, which the game reads at start).
 */
final class SettingsMenu {
    private static final String TAG = "NSMBW";

    private final Activity activity;
    private final AppSettings settings;

    private SettingsMenu(Activity activity) {
        this.activity = activity;
        this.settings = new AppSettings(activity);
    }

    static void show(Activity activity) {
        new SettingsMenu(activity).showMain();
    }

    private void showMain() {
        final String[] languages = {"English", "Français", "Deutsch", "Español", "Italiano"};
        final String[] items = AppFiles.isPal(activity)
                ? new String[] {"Display", "Controls", "Mods: " + currentModLabel(),
                    "Game language: " + languages[settings.languageIndex()]}
                : new String[] {"Display", "Controls", "Mods: " + currentModLabel()};
        new AlertDialog.Builder(activity)
                .setTitle("Settings")
                .setItems(items, (dialog, which) -> {
                    if (which == 0) showDisplayMenu();
                    else if (which == 1) showControlsMenu();
                    else if (which == 2) showModsMenu();
                    else new AlertDialog.Builder(activity)
                            .setTitle("Game language (next launch)")
                            .setSingleChoiceItems(languages, settings.languageIndex(), (choice, index) -> {
                                settings.setLanguage(index);
                                choice.dismiss();
                                save();
                                showMain();
                            })
                            .setNegativeButton("Back", (choice, index) -> showMain())
                            .show();
                })
                .setNegativeButton("Done", null)
                .show();
    }

    private void save() {
        try {
            AppFiles.writeConfig(activity, settings);
        } catch (Exception e) {
            Log.e(TAG, "could not save the settings", e);
        }
    }

    private void showDisplayMenu() {
        final String[] items = {
            "Aspect Ratio: " + aspectLabel(settings.aspectMode()),
            "Render Resolution: " + AppSettings.resolutionLabel(settings.resolutionScale()),
            "FPS Counter: " + (settings.showFps() ? "On" : "Off"),
            "Frametime Graph: " + (settings.frameGraph() ? "On" : "Off"),
            "Spinning Coins: " + (settings.spinningCoins() ? "On" : "Off"),
            "Graphics Compatibility: " + gpuCompatLabel(settings.gpuCompat()),
        };
        new AlertDialog.Builder(activity)
                .setTitle("Display")
                .setItems(items, (dialog, which) -> {
                    if (which == 0) showAspectChoice();
                    else if (which == 1) showResolutionChoice();
                    else if (which == 2) { settings.setShowFps(!settings.showFps()); save(); showDisplayMenu(); }
                    else if (which == 3) { settings.setFrameGraph(!settings.frameGraph()); save(); showDisplayMenu(); }
                    else if (which == 4) { settings.setSpinningCoins(!settings.spinningCoins()); save(); showDisplayMenu(); }
                    else showGpuCompatChoice();
                })
                .setNegativeButton("Back", (dialog, which) -> showMain())
                .show();
    }

    private static String gpuCompatLabel(int mode) {
        if (mode == AppSettings.GPU_COMPAT_ON) return "On";
        if (mode == AppSettings.GPU_COMPAT_OFF) return "Off";
        return "Auto";
    }

    /**
     * Fixes for phone GPUs whose drivers break the game's 3D models (scrambled textures, exploding
     * characters). Auto turns them on for the GPUs known to need them; On and Off force them.
     */
    private void showGpuCompatChoice() {
        final String[] labels = {
            "Auto (recommended): on for the GPUs that need it",
            "On: always use the GPU fixes",
            "Off: never use them",
        };
        new AlertDialog.Builder(activity)
                .setTitle("Graphics Compatibility")
                .setSingleChoiceItems(labels, settings.gpuCompat(), (dialog, which) -> {
                    settings.setGpuCompat(which);
                    save();
                    dialog.dismiss();
                    showDisplayMenu();
                })
                .setNegativeButton("Back", (dialog, which) -> showDisplayMenu())
                .show();
    }

    private static String aspectLabel(int mode) {
        switch (mode) {
            case AppSettings.ASPECT_4_3: return "Original 4:3";
            case AppSettings.ASPECT_16_9: return "16:9";
            default: return "Fill Screen";
        }
    }

    private void showAspectChoice() {
        final String[] labels = {"Original 4:3", "16:9", "Fill Screen"};
        new AlertDialog.Builder(activity)
                .setTitle("Aspect Ratio")
                .setSingleChoiceItems(labels, settings.aspectMode(), (dialog, which) -> {
                    settings.setAspectMode(which);
                    save();
                    dialog.dismiss();
                    showDisplayMenu();
                })
                .setNegativeButton("Back", (dialog, which) -> showDisplayMenu())
                .show();
    }

    /** The aspect the game renders: Fill follows the screen (landscape), never narrower than 16:9. */
    private float renderAspect() {
        switch (settings.aspectMode()) {
            case AppSettings.ASPECT_4_3: return 4f / 3f;
            case AppSettings.ASPECT_16_9: return 16f / 9f;
            default: {
                final DisplayMetrics m = activity.getResources().getDisplayMetrics();
                final int w = Math.max(m.widthPixels, m.heightPixels);
                final int h = Math.min(m.widthPixels, m.heightPixels);
                return h > 0 ? Math.max((float) w / h, 16f / 9f) : 16f / 9f;
            }
        }
    }

    private void showResolutionChoice() {
        final float[] scales = AppSettings.RESOLUTION_SCALES;
        final String[] labels = new String[scales.length];
        final float aspect = renderAspect();
        int selected = 0;
        for (int i = 0; i < scales.length; ++i) {
            if (scales[i] <= 0f) {
                final DisplayMetrics m = activity.getResources().getDisplayMetrics();
                // 0 is capped at 1080 lines by the runtime; -1 is the full screen.
                final int sw = Math.max(m.widthPixels, m.heightPixels), sh = Math.min(m.widthPixels, m.heightPixels);
                final int lines = scales[i] == 0f ? Math.min(sh, 1080) : sh;
                labels[i] = AppSettings.resolutionLabel(scales[i]) + "  ·  " + Math.round((float) sw * lines / sh)
                        + "×" + lines;
                if (scales[i] == settings.resolutionScale()) selected = i;
                continue;
            }
            final int lines = Math.round(480 * scales[i]);
            labels[i] = AppSettings.resolutionLabel(scales[i]) + "  ·  " + Math.round(lines * aspect) + "×" + lines;
            if (Math.abs(scales[i] - settings.resolutionScale()) < 0.01f) selected = i;
        }
        new AlertDialog.Builder(activity)
                .setTitle("Render Resolution")
                .setSingleChoiceItems(labels, selected, (dialog, which) -> {
                    settings.setResolutionScale(scales[which]);
                    save();
                    dialog.dismiss();
                    showDisplayMenu();
                })
                .setNegativeButton("Back", (dialog, which) -> showDisplayMenu())
                .show();
    }

    private void showControlsMenu() {
        final String[] items = {
            "Touch controls: " + AppSettings.touchModeLabel(settings.touchMode()),
            "Touch controls opacity: " + Math.round(settings.touchOpacity() * 100) + "%",
            "Tilt (turn the phone): " + (settings.motionTilt() ? "On" : "Off"),
            "Shake (jolt the phone): " + (settings.motionShake() ? "On" : "Off"),
            "Vibration: " + (settings.haptics() ? "On" : "Off"),
        };
        new AlertDialog.Builder(activity)
                .setTitle("Controls")
                .setItems(items, (dialog, which) -> {
                    switch (which) {
                        case 0: settings.setTouchMode((settings.touchMode() + 1) % 3); break;
                        case 1: {
                            // 40, 60, 80, 100%
                            final float next = settings.touchOpacity() + 0.2f;
                            settings.setTouchOpacity(next > 1.01f ? 0.4f : next);
                            break;
                        }
                        case 2: settings.setMotionTilt(!settings.motionTilt()); break;
                        case 3: settings.setMotionShake(!settings.motionShake()); break;
                        default: settings.setHaptics(!settings.haptics()); break;
                    }
                    showControlsMenu();
                })
                .setNegativeButton("Back", (dialog, which) -> showMain())
                .show();
    }

    private String autoBuild(java.util.List<String> builds) {
        for (String build : builds) if (!build.contains("/")) return AppFiles.modBuildLabel(build);
        return builds.isEmpty() ? "no mods" : "nested folders skipped";
    }

    private String currentModLabel() {
        String chosen = "";
        try {
            chosen = AppFiles.modBuild(activity);
        } catch (Exception e) {
            Log.w(TAG, "could not read the mod choice", e);
        }
        if (chosen.equals("vanilla")) return "Vanilla Brawl";
        if (!chosen.isEmpty()) return AppFiles.modBuildLabel(chosen);
        final java.util.List<String> builds = AppFiles.modBuilds(activity);
        return builds.isEmpty() ? "None installed" : "Auto (" + autoBuild(builds) + ")";
    }

    /** Which build runs: the first one on the SD card, one picked by name, or the game without mods. */
    private void showModsMenu() {
        final java.util.List<String> builds = AppFiles.modBuilds(activity);
        String chosen = "";
        try {
            chosen = AppFiles.modBuild(activity);
        } catch (Exception e) {
            Log.w(TAG, "could not read the mod choice", e);
        }
        final java.util.List<String> values = new java.util.ArrayList<>();
        final java.util.List<String> labels = new java.util.ArrayList<>();
        values.add("");
        labels.add(builds.isEmpty() ? "Auto: no mods yet (Add a mod, below)"
                : "Auto: " + autoBuild(builds));
        values.add("vanilla");
        labels.add("Vanilla Brawl (no mods)");
        for (String b : builds) {
            values.add(b);
            final String name = AppFiles.modBuildLabel(b);
            labels.add(name.equals(b) ? b : name + "  ·  SD/" + b);
        }
        if (!values.contains(chosen)) {  // a build that was removed: the game falls back to the first one
            values.add(chosen);
            labels.add(AppFiles.modBuildLabel(chosen) + " (missing)");
        }
        new AlertDialog.Builder(activity)
                .setTitle("Mods")
                .setSingleChoiceItems(labels.toArray(new String[0]), values.indexOf(chosen), (dialog, which) -> {
                    try {
                        AppFiles.setModBuild(activity, values.get(which));
                    } catch (Exception e) {
                        Log.e(TAG, "could not save the mod choice", e);
                    }
                    dialog.dismiss();
                    showMain();
                })
                .setPositiveButton("Add a mod…", (dialog, which) -> showAddMod())
                .setNeutralButton("Check mods", (dialog, which) -> showChecks())
                .setNegativeButton("Back", (dialog, which) -> showMain())
                .show();
    }

    /** A mod's Wii (console) download: its .zip, .raw SD image, or the folder it was extracted to. Copied onto the SD card. */
    private void showAddMod() {
        if (!(activity instanceof LauncherActivity)) return;
        final String[] items = {"From a .zip", "From a .raw SD card image", "From an extracted folder (for .rar and .7z downloads)"};
        new AlertDialog.Builder(activity)
                .setTitle("Add a mod")
                .setItems(items, (dialog, which) -> {
                    LauncherActivity launcher = (LauncherActivity) activity;
                    if (which == 1) launcher.pickRawMod();
                    else launcher.pickMod(which == 0);
                })
                .setNegativeButton("Back", (dialog, which) -> showModsMenu())
                .show();
    }

    /** The app's folder in the system's Files app (listed there as "Brawl Recompiled"); mods go in its SD folder. */
    private void showChecks() {
        new Thread(() -> {
            String report = AppFiles.modReport(activity);
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                new AlertDialog.Builder(activity)
                        .setTitle("Mod diagnostics")
                        .setMessage(report)
                        .setPositiveButton("Copy report", (dialog, which) -> {
                            android.content.ClipboardManager clipboard =
                                    activity.getSystemService(android.content.ClipboardManager.class);
                            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Mod diagnostics", report));
                            android.widget.Toast.makeText(activity, "Report copied", android.widget.Toast.LENGTH_SHORT).show();
                        })
                        .setNeutralButton("Open in Files", (dialog, which) -> openModsFolder())
                        .setNegativeButton("Back", (dialog, which) -> showModsMenu())
                        .show();
            });
        }, "mod-diagnostics").start();
    }

    private void openModsFolder() {
        AppFiles.modsDir(activity);
        final String authority = activity.getPackageName() + AppFilesProvider.AUTHORITY_SUFFIX;
        // Files opens a provider's root, not a folder inside it.
        final android.net.Uri root = android.provider.DocumentsContract.buildRootUri(authority, AppFilesProvider.ROOT);
        final android.content.Intent view = new android.content.Intent(android.content.Intent.ACTION_VIEW)
                .setDataAndType(root, android.provider.DocumentsContract.Root.MIME_TYPE_ITEM)
                .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        try {
            activity.startActivity(view);
        } catch (android.content.ActivityNotFoundException e) {
            new AlertDialog.Builder(activity)
                    .setTitle("Mods folder")
                    .setMessage("Open the Files app: the app's folder is listed there as \"Brawl Recompiled\". "
                            + "Mods go in its SD folder.")
                    .setPositiveButton("OK", null)
                    .show();
        }
    }
}
