package com.wither.nsmbw;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.util.zip.ZipInputStream;

/**
 * Start screen: play, or import the player's own game the way Dolphin extracts it (the folder, or
 * a zip of it). Until a game is imported the Dolphin steps are shown here; Help repeats them.
 */
public final class LauncherActivity extends Activity {
    private static final int REQUEST_IMPORT = 1;
    private static final int REQUEST_ZIP = 2;
    private static final int REQUEST_IMAGE = 3;
    private static final int REQUEST_MOD_FOLDER = 4;
    private static final int REQUEST_MOD_ZIP = 5;
    private static final int REQUEST_EXPORT_LOGS = 6;
    private static final int REQUEST_MOD_RAW = 7;
    /** Set by GameActivity.restartForSession: open the game again once its old process is gone. */
    static final String EXTRA_RESTART_GAME = "restartGame";
    /** Set by the game's "Start Menu": show this screen even with Skip Start Menu on. */
    static final String EXTRA_SHOW_START_MENU = "showStartMenu";

    static final String PROJECT_URL = "https://github.com/WitherBlitz/NSMB-Wii-Multiplayer-Recompilation";

    private static final String DISC = BuildConfig.DUAL ? "USA or Europe/Australia (revision 1)"
            : BuildConfig.PAL ? "Europe/Australia (RSBP01, revision 1)"
            : "USA (RSBE01, revision 1)";
    private static final String DOLPHIN_STEPS =
            "Use your own Super Smash Bros. Brawl for " + DISC + ". Easiest: in Dolphin on a "
            + "computer, right-click the game, choose Properties, Filesystem, then right-click the disc and "
            + "choose Extract Entire Disc. Copy that folder (or a zip of it) to this phone and tap Import. "
            + "Dolphin shows the revision under Properties > Info.";

    private AppSettings settings;
    private Button skip;

    private TextView status;
    private Button play;
    private static final int REQUEST_SAVE_FOLDER = 8, REQUEST_SAVE_ZIP = 9;
    private Button switchDisc, importSave;
    private View steps;
    // The on-device builder (an APK without the prebuilt game): build button and progress.
    private Button build;
    private LinearLayout buildBox;
    private ProgressBar buildBar;
    private TextView buildStep, buildDetail, buildLog;
    private boolean buildWasRunning;
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        settings = new AppSettings(this);
        AppFiles.modsDir(this);
        // Skip Start Menu: straight into the game, unless the game sent the player here or is
        // restarting itself into a LAN session.
        final Intent launch = getIntent();
        final boolean asked = launch != null && (launch.getBooleanExtra(EXTRA_SHOW_START_MENU, false)
                || launch.getBooleanExtra(EXTRA_RESTART_GAME, false));
        ModDiagnostics startup = null;
        if (savedInstanceState == null && !asked && settings.skipStartMenu() && AppFiles.gameReady(this)
                && gameBuilt() && !BuildService.status().running) {
            startup = AppFiles.checkMods(this);
            if (!startup.hasWarnings()) {
                Screens.startGame(this);
                overridePendingTransition(0, 0);
                finish();
                return;
            }
        }
        final int pad = dp(24);
        final LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(pad, dp(12), pad, pad);
        column.setGravity(Gravity.CENTER_HORIZONTAL);

        final LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        final TextView title = text("Brawl Recompiled", 34);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.START);
        header.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(link("Help", v -> showHelp()));
        column.addView(header, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        final TextView subtitle = text("Super Smash Bros. Brawl, recompiled to run natively on Android", 15);
        subtitle.setGravity(Gravity.START);
        column.addView(subtitle, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        status = text("", 16);
        status.setPadding(0, dp(20), 0, dp(12));
        column.addView(status);

        play = button("Play");
        play.setOnClickListener(v -> playChecked(AppFiles.checkMods(this)));
        column.addView(play);
        switchDisc = button("Switch disc");
        switchDisc.setOnClickListener(v -> {
            DiscRegion other = otherDisc();
            String problem = AppFiles.gameProblem(new File(AppFiles.dataDir(this, other), "game"), other);
            try {
                if (problem != null) throw new IOException(problem);
                AppFiles.select(this, other);
                refresh();
            } catch (IOException e) {
                new AlertDialog.Builder(this).setMessage(e.getMessage()).setPositiveButton("OK", null).show();
            }
        });
        column.addView(switchDisc);

        build = button("Build the Game");
        build.setOnClickListener(v -> startBuild(new ArrayList<>()));
        column.addView(build);
        buildBox = new LinearLayout(this);
        buildBox.setOrientation(LinearLayout.VERTICAL);
        buildBox.setGravity(Gravity.CENTER_HORIZONTAL);
        buildBox.setPadding(0, dp(12), 0, 0);
        buildStep = text("", 16);
        buildStep.setGravity(Gravity.START);
        buildBox.addView(buildStep);
        buildBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        buildBox.addView(buildBar);
        buildDetail = text("", 13);
        buildDetail.setGravity(Gravity.START);
        buildDetail.setTextColor(Color.rgb(170, 178, 186));
        buildBox.addView(buildDetail);
        buildLog = text("", 11);
        buildLog.setGravity(Gravity.START);
        buildLog.setTypeface(Typeface.MONOSPACE);
        buildLog.setTextColor(Color.rgb(140, 148, 156));
        buildLog.setMaxLines(6);
        buildBox.addView(buildLog);
        android.widget.CheckBox awake = new android.widget.CheckBox(this);
        awake.setText("Keep screen awake while building");
        awake.setTextColor(Color.WHITE);
        awake.setChecked(settings.keepBuildAwake());
        awake.setOnCheckedChangeListener((v, checked) -> {
            settings.setKeepBuildAwake(checked);
            buildBox.setKeepScreenOn(checked && BuildService.status().running);
        });
        buildBox.addView(awake);
        final Button stop = button("Stop the Build");
        stop.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setMessage("Stop the build? Starting it again carries on where it stopped.")
                .setPositiveButton("Stop", (d, w) -> BuildService.cancel())
                .setNegativeButton("Keep Building", null).show());
        buildBox.addView(stop);
        column.addView(buildBox, new LinearLayout.LayoutParams(Math.min(dp(560),
                getResources().getDisplayMetrics().widthPixels - 2 * pad), LinearLayout.LayoutParams.WRAP_CONTENT));

        skip = button("");
        skip.setOnClickListener(v -> {
            settings.setSkipStartMenu(!settings.skipStartMenu());
            updateSkipButton();
        });
        column.addView(skip);
        final TextView skipHelp = text("On: opening the app goes straight into the game. "
                + "In the game, the phone's Back gesture and Start Menu bring you back here.", 13);
        skipHelp.setTextColor(Color.rgb(170, 178, 186));
        skipHelp.setPadding(0, dp(4), 0, 0);
        column.addView(skipHelp);
        updateSkipButton();

        final Button settingsButton = button("Settings");
        settingsButton.setOnClickListener(v -> SettingsMenu.show(this));
        column.addView(settingsButton);

        importSave = button("Import Save…");
        importSave.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("Import save for " + AppFiles.active(this).label)
                .setItems(new String[]{"Extracted data folder", "Save ZIP"}, (d, which) -> {
                    if (which == 0) startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQUEST_SAVE_FOLDER);
                    else startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQUEST_SAVE_ZIP);
                }).setNegativeButton("Cancel", null).show());
        column.addView(importSave);

        final Button exportLogs = button("Export Logs…");
        exportLogs.setOnClickListener(v -> pickLogExport());
        column.addView(exportLogs);

        final Button devices = button("Tailscale & LAN Devices");
        devices.setOnClickListener(v -> DevicesDialog.show(this));
        column.addView(devices);

        // How to get the game files, the same steps KartPad gives, until a game is imported.
        final LinearLayout stepsBox = new LinearLayout(this);
        stepsBox.setOrientation(LinearLayout.VERTICAL);
        stepsBox.setPadding(0, dp(24), 0, 0);
        final TextView stepsTitle = text("Get the game files (once)", 20);
        stepsTitle.setTypeface(Typeface.DEFAULT_BOLD);
        stepsTitle.setGravity(Gravity.START);
        stepsBox.addView(stepsTitle);
        final TextView stepsText = text(
                "1. In Dolphin on a computer, right-click Super Smash Bros. Brawl and choose Properties.\n"
                + "2. Open Filesystem, right-click the disc at the top and choose Extract Entire Disc.\n"
                + "3. Copy that folder (or a zip of it) to this phone.\n"
                + "4. Tap Import from Extracted Game Data Folder… or Import Game Data Zip… below and choose it.\n\n"
                + "Use the disc for " + DISC + ": Dolphin shows the revision under Properties > Info.", 15);
        stepsText.setGravity(Gravity.START);
        stepsText.setPadding(0, dp(6), 0, 0);
        stepsText.setLineSpacing(dp(3), 1f);
        stepsBox.addView(stepsText);
        steps = stepsBox;
        column.addView(stepsBox, new LinearLayout.LayoutParams(Math.min(dp(560),
                getResources().getDisplayMetrics().widthPixels - 2 * pad), LinearLayout.LayoutParams.WRAP_CONTENT));

        final TextView importHelp = text("Import your own Super Smash Bros. Brawl for " + DISC + " once. "
                + "Easiest: the folder Dolphin's Extract Entire Disc makes (DATA, or the folder that holds it), "
                + "or a zip of that folder. Your saves are kept.", 13);
        importHelp.setTextColor(Color.rgb(170, 178, 186));
        importHelp.setPadding(0, dp(24), 0, 0);
        column.addView(importHelp);

        final Button importImage = button("Import Disc Image (.wbfs / .iso)…");
        importImage.setOnClickListener(v -> pickImage());
        column.addView(importImage);
        final Button importFolder = button("Import from Extracted Game Data Folder…");
        importFolder.setOnClickListener(v -> startActivityForResult(
                new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQUEST_IMPORT));
        column.addView(importFolder);
        final Button importZip = button("Import Game Data Zip…");
        importZip.setOnClickListener(v -> pickZip());
        column.addView(importZip);

        final TextView version = text("Brawl Recompiled " + versionText(), 13);
        version.setTextColor(Color.rgb(120, 128, 136));
        version.setPadding(0, dp(24), 0, 0);
        column.addView(version);

        final ScrollView scroll = new ScrollView(this);
        scroll.addView(column);
        setContentView(scroll);
        if (startup != null) playChecked(startup);
        restartGameIfAsked(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        restartGameIfAsked(intent);
    }

    private void playChecked(ModDiagnostics check) {
        if (!check.hasWarnings()) {
            Screens.startGame(this);
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Check mod installation")
                .setMessage(check.report())
                .setPositiveButton("Settings", (dialog, which) -> SettingsMenu.show(this))
                .setNegativeButton("Cancel", null)
                .setNeutralButton("Play anyway", (dialog, which) -> Screens.startGame(this))
                .show();
    }

    private void pickLogExport() {
        final String name = "brawl-recompiled-logs-"
                + new SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT).format(new Date()) + ".zip";
        final Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/zip")
                .putExtra(Intent.EXTRA_TITLE, name);
        startActivityForResult(intent, REQUEST_EXPORT_LOGS);
    }

    /** Saves a small diagnostics archive through Android's file picker, so the player chooses Downloads or sharing. */
    private void exportLogs(Uri target) {
        Toast.makeText(this, "Preparing logs…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                OutputStream raw = getContentResolver().openOutputStream(target);
                if (raw == null) throw new IOException("could not open the selected file");
                try (ZipOutputStream zip = new ZipOutputStream(raw)) {
                    zip.putNextEntry(new ZipEntry("diagnostics.txt"));
                    zip.write((AppDiagnostics.deviceInfo(this) + "\nCollected: " + new Date() + "\n")
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    zip.closeEntry();
                    zip.putNextEntry(new ZipEntry("mod-diagnostics.txt"));
                    zip.write(AppFiles.modReport(this).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    zip.closeEntry();
                    final File builderLog = com.wither.nsmbw.build.DeviceBuilder.logFile(this);
                    if (builderLog.isFile()) addLogFile(zip, builderLog, "builder/build.log");
                    final File runtimeLogs = new File(AppFiles.dataDir(this), "Logs");
                    if (runtimeLogs.isDirectory()) addLogTree(zip, runtimeLogs, runtimeLogs, "runtime/");
                }
                runOnUiThread(() -> Toast.makeText(this, "Logs saved. You can find the ZIP where you chose to save it.", Toast.LENGTH_LONG).show());
            } catch (Exception e) {
                runOnUiThread(() -> new AlertDialog.Builder(this).setMessage("Could not export logs: " + e.getMessage())
                        .setPositiveButton("OK", null).show());
            }
        }, "export-logs").start();
    }

    private static void addLogFile(ZipOutputStream zip, File file, String name) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        try (InputStream in = new BufferedInputStream(new java.io.FileInputStream(file))) {
            byte[] buffer = new byte[16 * 1024];
            int n;
            while ((n = in.read(buffer)) >= 0) if (n > 0) zip.write(buffer, 0, n);
        }
        zip.closeEntry();
    }

    private static void addLogTree(ZipOutputStream zip, File root, File current, String prefix) throws IOException {
        final File[] children = current.listFiles();
        if (children == null) return;
        java.util.Arrays.sort(children);
        for (File child : children) {
            if (child.isDirectory()) addLogTree(zip, root, child, prefix);
            else if (child.isFile()) {
                String relative = root.toPath().relativize(child.toPath()).toString().replace(File.separatorChar, '/');
                addLogFile(zip, child, prefix + relative);
            }
        }
    }

    /** Network play: the game asked to be started again into a LAN session. */
    private void restartGameIfAsked(Intent intent) {
        if (intent == null || !intent.getBooleanExtra(EXTRA_RESTART_GAME, false)) {
            return;
        }
        intent.removeExtra(EXTRA_RESTART_GAME);
        status.setText("Starting the LAN game...");
        main.postDelayed(() -> Screens.startGame(this), 700);
    }

    @Override
    protected void onResume() {
        super.onResume();
        AppDiagnostics.recoverInterruptedSessions(this);
        refresh();
        main.post(buildPoll);
    }

    @Override
    protected void onPause() {
        super.onPause();
        main.removeCallbacks(buildPoll);
        if (buildBox != null) buildBox.setKeepScreenOn(false);
    }

    /** Whether this APK builds the game on the phone, and whether that is done. */
    private boolean builderEdition() { return com.wither.nsmbw.build.DeviceBuilder.available(this); }

    private boolean gameBuilt() {
        return !builderEdition() || com.wither.nsmbw.build.DeviceBuilder.builtLibrary(this) != null;
    }

    private final Runnable buildPoll = new Runnable() {
        @Override
        public void run() {
            final BuildService.Status st = BuildService.status();
            if (st.running) {
                buildWasRunning = true;
                buildStep.setText(st.steps > 0 ? "Step " + st.step + " of " + st.steps + ": " + st.title
                        : st.title.isEmpty() ? "Starting…" : st.title);
                buildBar.setIndeterminate(st.total <= 0);
                if (st.total > 0) {
                    buildBar.setMax(1000);
                    buildBar.setProgress((int) (st.done * 1000 / st.total));
                }
                final long minutes = (android.os.SystemClock.elapsedRealtime() - st.startedAt) / 60000;
                buildDetail.setText(st.detail + (st.detail.isEmpty() ? "" : " · ") + minutes + " min elapsed · " + st.remaining() + "\n"
                        + "You can leave the app: the build carries on (keep the phone charging).");
                synchronized (st.log) {
                    final int from = Math.max(0, st.log.size() - 6);
                    buildLog.setText(String.join("\n", st.log.subList(from, st.log.size())));
                }
            } else if (buildWasRunning) {
                buildWasRunning = false;
                refresh();
                final String message = st.error != null ? "The build stopped: " + st.error : st.result;
                if (message != null) {
                    new AlertDialog.Builder(LauncherActivity.this).setMessage(message)
                            .setPositiveButton("OK", null).show();
                }
            }
            updateBuildViews();
            main.postDelayed(this, 500);
        }
    };

    private void updateBuildViews() {
        final boolean running = BuildService.status().running;
        switchDisc.setEnabled(!running);
        buildBox.setKeepScreenOn(running && settings.keepBuildAwake());
        buildBox.setVisibility(running ? View.VISIBLE : View.GONE);
        final boolean ready = AppFiles.gameReady(this);
        build.setVisibility(builderEdition() && ready && !running && !gameBuilt() ? View.VISIBLE : View.GONE);
        build.setText(builderEdition() && com.wither.nsmbw.build.DeviceBuilder.linkOnly(this)
                ? "Update the Game" : "Build the Game");
        importSave.setEnabled(ready && !running);
        play.setEnabled(ready && gameBuilt() && !running);
    }

    /** Imports the picked disc image (if any) and builds the game, in BuildService. */
    private void startBuild(List<Uri> image) {
        if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(
                android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {android.Manifest.permission.POST_NOTIFICATIONS}, 0);
        }
        BuildService.start(this, image, builderEdition());
        buildWasRunning = true;
        updateBuildViews();
    }

    private void updateSkipButton() {
        skip.setText("Skip Start Menu: " + (settings.skipStartMenu() ? "On" : "Off"));
    }

    private DiscRegion otherDisc() {
        return AppFiles.isPal(this) ? DiscRegion.USA : DiscRegion.PAL;
    }

    private void refresh() {
        DiscRegion active = AppFiles.active(this);
        boolean canSwitch = BuildConfig.DUAL && AppFiles.isGameRoot(new File(AppFiles.dataDir(this, otherDisc()), "game"));
        switchDisc.setVisibility(canSwitch ? View.VISIBLE : View.GONE);
        if (canSwitch) switchDisc.setText("Switch to " + otherDisc().label);
        final boolean present = AppFiles.hasGameData(this);
        final String problem = present ? AppFiles.gameProblem(AppFiles.gameDir(this), active) : null;
        if (!present) {
            status.setText(BuildConfig.DUAL ? "Import a USA or European disc image (.iso or .wbfs), folder or ZIP. The region is detected automatically."
                    : builderEdition()
                    ? "No game yet. Import your disc image (.wbfs or .iso), or the folder Dolphin extracted: "
                      + "the app then builds the game from it, once."
                    : "No game data yet. Import the folder Dolphin made, or a zip of it.");
        } else if (problem != null) {
            status.setText("The imported game can't be played. " + problem);
        } else if (!gameBuilt() && com.wither.nsmbw.build.DeviceBuilder.linkOnly(this)) {
            status.setText("The app was updated: tap Update the Game to link the game again with it. "
                    + "Its compiled code is kept, so this takes seconds.");
        } else if (!gameBuilt()) {
            status.setText("Game data is installed and checked. Build the game once to play: this phone "
                    + "translates and compiles it, which takes a while (keep it charging). You can leave the app "
                    + "while it builds.");
        } else {
            status.setText(BuildConfig.DUAL ? active.label + " (" + active.id + ") · Ready to play"
                    : "Game data is installed and checked.");
        }
        updateBuildViews();
        steps.setVisibility(present && problem == null ? View.GONE : View.VISIBLE);
    }

    /** Getting Started, laid out like KartPad's. */
    private void showHelp() {
        final LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(24), dp(16), dp(24), dp(16));
        section(column, "1. Import Super Smash Bros. Brawl", DOLPHIN_STEPS);
        section(column, "2. Play", "Tap Play. For LAN play, move up to the Couch button at the top right of the save file screen and switch it to LAN; "
                + "every player imports their own game.");
        section(column, "Stuck on a step?", "The GitHub page covers the supported game, the steps above "
                + "and common problems.");
        column.addView(link("Setup Guide on GitHub", v -> openWeb(PROJECT_URL + "#getting-the-game-files")));
        final TextView version = text("Brawl Recompiled " + versionText(), 13);
        version.setGravity(Gravity.START);
        version.setTextColor(Color.rgb(170, 178, 186));
        version.setPadding(0, dp(16), 0, 0);
        column.addView(version);
        final ScrollView scroll = new ScrollView(this);
        scroll.addView(column);
        new AlertDialog.Builder(this).setTitle("Getting Started").setView(scroll)
                .setPositiveButton("Done", null).show();
    }

    private void section(LinearLayout column, String title, String body) {
        final TextView heading = text(title, 20);
        heading.setGravity(Gravity.START);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        column.addView(heading);
        final TextView text = text(body, 15);
        text.setGravity(Gravity.START);
        text.setTextColor(Color.rgb(200, 206, 212));
        text.setPadding(0, dp(6), 0, dp(18));
        column.addView(text);
    }

    private void openWeb(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (ActivityNotFoundException e) {
            new AlertDialog.Builder(this).setMessage(url).setPositiveButton("OK", null).show();
        }
    }

    private String versionText() {
        try {
            final PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            return info.versionName + " · Build " + info.getLongVersionCode();
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }

    /** A .wbfs (pick all its parts if it is split: .wbfs, .wbf1...) or an .iso. */
    private void pickImage() {
        final Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(intent, REQUEST_IMAGE);
    }

    private void pickZip() {
        final Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES,
                new String[] {"application/zip", "application/x-zip-compressed", "application/x-zip"});
        startActivityForResult(intent, REQUEST_ZIP);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) {
            return;
        }
        if (requestCode == REQUEST_EXPORT_LOGS) {
            if (data.getData() != null) exportLogs(data.getData());
            return;
        }
        if (requestCode == REQUEST_IMAGE) {
            final List<Uri> parts = new ArrayList<>();
            if (data.getClipData() != null) {
                for (int i = 0; i < data.getClipData().getItemCount(); ++i) parts.add(data.getClipData().getItemAt(i).getUri());
            } else if (data.getData() != null) {
                parts.add(data.getData());
            }
            if (!parts.isEmpty()) startBuild(parts);
            return;
        }
        if (data.getData() == null) {
            return;
        }
        final Uri uri = data.getData();
        if (requestCode == REQUEST_SAVE_FOLDER || requestCode == REQUEST_SAVE_ZIP) {
            if (BuildService.status().running) return;
            DiscRegion region = AppFiles.active(this);
            new AlertDialog.Builder(this).setTitle("Replace " + region.label + " save?")
                    .setMessage("Importing this " + region.id + " save replaces all current progress for this region. The previous save will be kept in Save backups.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Import", (dialog, which) -> runImport("Importing save", "Checking save files…",
                            progress -> copySave(uri, requestCode == REQUEST_SAVE_ZIP, region))).show();
        } else if (requestCode == REQUEST_IMPORT) {
            runImport(progress -> copyGame(uri, progress));
        } else if (requestCode == REQUEST_ZIP) {
            runImport(progress -> copyZip(uri, progress));
        } else if (requestCode == REQUEST_MOD_FOLDER) {
            runImport("Adding a mod", "Looking for the mod…", progress -> copyModFolder(uri, progress));
        } else if (requestCode == REQUEST_MOD_RAW) {
            runImport("Adding a mod", "Reading the SD image…", progress -> copyRawMod(uri, progress));
        } else if (requestCode == REQUEST_MOD_ZIP) {
            runImport("Adding a mod", "Unpacking the mod…", progress -> copyModZip(uri, progress));
        }
    }

    // --- import --------------------------------------------------------------------------------

    private interface Progress { void update(int done, int total, String text); }

    private interface ImportJob { String run(Progress progress) throws IOException; }

    private static final class Entry {
        final String id, name;
        final boolean directory;
        Entry(String id, String name, boolean directory) { this.id = id; this.name = name; this.directory = directory; }
    }

    private void runImport(ImportJob job) { runImport("Importing game data", "Looking at the game files…", job); }

    private void runImport(String title, String first, ImportJob job) {
        final ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        final TextView label = text(first, 14);
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(16), dp(24), dp(8));
        box.addView(bar);
        box.addView(label);
        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(title).setView(box).setCancelable(false).show();

        new Thread(() -> {
            String result;
            try {
                result = job.run((done, total, text) -> main.post(() -> {
                    bar.setIndeterminate(total <= 0);
                    if (total > 0) {
                        bar.setMax(total);
                        bar.setProgress(done);
                    }
                    label.setText(text);
                }));
            } catch (Exception e) {
                if (!BuildService.status().running) {
                    AppFiles.deleteRecursively(stagingDir());
                    AppFiles.deleteRecursively(modStagingDir());
                }
                result = "Import failed: " + e.getMessage();
            }
            final String message = result;
            main.post(() -> {
                dialog.dismiss();
                refresh();
                new AlertDialog.Builder(this).setMessage(message).setPositiveButton("OK", null).show();
            });
        }, "game-import").start();
    }

    private String copySave(Uri uri, boolean zip, DiscRegion region) throws IOException {
        ContentResolver resolver = getContentResolver();
        try (SaveImport save = new SaveImport(AppFiles.dataDir(this, region), region == DiscRegion.PAL)) {
            if (zip) {
                save.zip(resolver.openInputStream(uri));
            } else {
                String id = DocumentsContract.getTreeDocumentId(uri);
                for (Entry entry : list(resolver, uri, id)) {
                    if (entry.directory || !SaveImport.recognized(entry.name)) continue;
                    Uri file = DocumentsContract.buildDocumentUriUsingTree(uri, entry.id);
                    try (InputStream in = resolver.openInputStream(file)) {
                        save.add(entry.name, in);
                    }
                }
            }
            File backup = save.install();
            return "Imported " + region.label + " save." + (backup == null ? "" :
                    "\nPrevious save in Save backups/" + backup.getName());
        }
    }

    private File stagingDir() { return new File(AppFiles.baseDir(this), "game.importing"); }

    /** The checked game at `root` (inside the staging folder) becomes the game; saves stay. */
    private String install(File root, int fileCount) throws IOException {
        final File staging = stagingDir();
        DiscRegion region = AppFiles.installGame(this, root, null);
        AppFiles.deleteRecursively(staging);
        return "Imported " + region.label + " (" + fileCount + " files). "
                + (gameBuilt() ? "Tap Play to start." : "Tap Build the Game to make it playable on this phone.");
    }

    /** A folder from the document picker: copied into the staging folder, checked, then swapped in. */
    private String copyGame(Uri tree, Progress progress) throws IOException {
        final ContentResolver resolver = getContentResolver();
        String rootId = DocumentsContract.getTreeDocumentId(tree);
        if (!looksLikeGame(resolver, tree, rootId)) {
            String nested = null;
            for (Entry e : list(resolver, tree, rootId)) {
                if (e.directory && e.name.equalsIgnoreCase("DATA") && looksLikeGame(resolver, tree, e.id)) nested = e.id;
            }
            if (nested == null) {
                return "That folder is not an extracted game: it needs files/ and sys/ (or a DATA folder holding "
                        + "them), as Dolphin's Extract Entire Disc makes.";
            }
            rootId = nested;
        }
        // Which game and revision, before copying anything.
        final String problem = treeProblem(resolver, tree, rootId);
        if (problem != null) {
            return problem;
        }
        final List<String[]> files = new ArrayList<>();  // {documentId, relative path}
        collect(resolver, tree, rootId, "", files);

        final File staging = stagingDir();
        AppFiles.deleteRecursively(staging);
        for (int i = 0; i < files.size(); ++i) {
            final File target = new File(staging, files.get(i)[1]);
            final File parent = target.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("cannot create " + parent);
            final Uri document = DocumentsContract.buildDocumentUriUsingTree(tree, files.get(i)[0]);
            try (InputStream in = resolver.openInputStream(document); OutputStream out = new FileOutputStream(target)) {
                if (in == null) throw new IOException("cannot read " + files.get(i)[1]);
                AppFiles.copy(in, out);
            }
            progress.update(i + 1, files.size(), (i + 1) + " of " + files.size() + " files");
        }
        return install(staging, files.size());
    }

    /** sys/boot.bin of the picked folder names the game and its revision. */
    private String treeProblem(ContentResolver resolver, Uri tree, String rootId) throws IOException {
        String sysId = null;
        for (Entry e : list(resolver, tree, rootId)) {
            if (e.directory && e.name.equals("sys")) sysId = e.id;
        }
        String bootId = null;
        if (sysId != null) {
            for (Entry e : list(resolver, tree, sysId)) {
                if (!e.directory && e.name.equals("boot.bin")) bootId = e.id;
            }
        }
        if (bootId == null) {
            return "That folder has no sys/boot.bin, so the game can't be identified.";
        }
        final byte[] header = new byte[8];
        try (InputStream in = resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, bootId))) {
            if (in == null || AppFiles.readFully(in, header) < header.length) {
                return "That folder's sys/boot.bin is too short, so the game can't be identified.";
            }
        }
        return AppFiles.headerProblem(header, false);
    }

    /** A zip of the folder Dolphin extracted: unpacked into the staging folder, checked, swapped in. */
    private String copyZip(Uri zip, Progress progress) throws IOException {
        final long size = documentSize(zip);
        final File staging = stagingDir();
        AppFiles.deleteRecursively(staging);
        if (!staging.mkdirs()) throw new IOException("cannot create " + staging);
        final String stagingPath = staging.getCanonicalPath() + File.separator;
        int count = 0;
        try (InputStream raw = getContentResolver().openInputStream(zip)) {
            if (raw == null) throw new IOException("cannot read the zip");
            final CountingInputStream counted = new CountingInputStream(new BufferedInputStream(raw, 1 << 16));
            try (ZipInputStream in = new ZipInputStream(counted)) {
                ZipEntry entry;
                while ((entry = in.getNextEntry()) != null) {
                    // Windows PowerShell's zips separate (and end folder entries) with backslashes.
                    final String name = entry.getName().replace('\\', '/');
                    final File target = new File(staging, name);
                    if (!target.getCanonicalPath().startsWith(stagingPath)) {
                        throw new IOException("the zip holds a path outside its folder: " + name);
                    }
                    if (entry.isDirectory() || name.endsWith("/")) {
                        if (!target.isDirectory() && !target.mkdirs()) throw new IOException("cannot create " + target);
                        continue;
                    }
                    final File parent = target.getParentFile();
                    if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("cannot create " + parent);
                    try (OutputStream out = new FileOutputStream(target)) {
                        AppFiles.copy(in, out);
                    }
                    ++count;
                    if (size > 0) {
                        final int permille = (int) Math.min(1000, counted.count * 1000 / size);
                        progress.update(permille, 1000, String.format(Locale.ROOT, "%d of %d MB",
                                counted.count >> 20, size >> 20));
                    } else {
                        progress.update(0, 0, count + " files");
                    }
                }
            }
        }
        final File root = findGameRoot(staging, 3);
        if (root == null) {
            AppFiles.deleteRecursively(staging);
            return "That zip doesn't hold an extracted game: zip the folder Dolphin's Extract Entire Disc made "
                    + "(the one with files and sys in it).\n\nNothing was changed.";
        }
        return install(root, count);
    }

    /** The extracted game inside an unpacked zip: its top, DATA, or a folder holding either. */
    private static File findGameRoot(File dir, int depth) {
        if (AppFiles.isGameRoot(dir)) return dir;
        if (depth == 0) return null;
        final File[] children = dir.listFiles(File::isDirectory);
        if (children == null) return null;
        for (File child : children) {
            if (child.getName().equals("__MACOSX")) continue;
            final File found = findGameRoot(child, depth - 1);
            if (found != null) return found;
        }
        return null;
    }

    private long documentSize(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[] {OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getLong(0);
        } catch (RuntimeException ignored) {
            // no size: progress counts files instead
        }
        return -1;
    }

    private static final class CountingInputStream extends FilterInputStream {
        long count;
        CountingInputStream(InputStream in) { super(in); }
        @Override public int read() throws IOException {
            final int b = super.read();
            if (b >= 0) ++count;
            return b;
        }
        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            final int read = super.read(buffer, offset, length);
            if (read > 0) count += read;
            return read;
        }
        @Override public long skip(long n) throws IOException {
            final long skipped = super.skip(n);
            count += skipped;
            return skipped;
        }
    }

    private boolean looksLikeGame(ContentResolver resolver, Uri tree, String id) {
        boolean sys = false, filesDir = false;
        for (Entry e : list(resolver, tree, id)) {
            if (e.directory && e.name.equals("sys")) sys = true;
            if (e.directory && e.name.equals("files")) filesDir = true;
        }
        return sys && filesDir;
    }

    private void collect(ContentResolver resolver, Uri tree, String id, String prefix, List<String[]> out) {
        for (Entry e : list(resolver, tree, id)) {
            final String path = prefix.isEmpty() ? e.name : prefix + "/" + e.name;
            if (e.directory) collect(resolver, tree, e.id, path, out);
            else out.add(new String[] {e.id, path});
        }
    }

    private List<Entry> list(ContentResolver resolver, Uri tree, String id) {
        final List<Entry> entries = new ArrayList<>();
        final Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id);
        final String[] columns = {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        };
        try (Cursor c = resolver.query(children, columns, null, null, null)) {
            while (c != null && c.moveToNext()) {
                entries.add(new Entry(c.getString(0), c.getString(1),
                        DocumentsContract.Document.MIME_TYPE_DIR.equals(c.getString(2))));
            }
        }
        return entries;
    }

    // --- mods ----------------------------------------------------------------------------------
    // A mod's Wii download goes onto the SD card as its build folder: the shallowest folder holding RSBE01.GCT
    // (rex_, Project+, P+Ex...), as the game's own "Add a mod" does on a PC. Files already there are replaced and
    // others kept, so costumes added to a build's pf folder stay.

    /** Settings > Mods > Add a mod: a .zip of the mod's Wii download, or the folder it was extracted to. */
    void pickMod(boolean zip) {
        if (!zip) {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQUEST_MOD_FOLDER);
            return;
        }
        final Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES,
                new String[] {"application/zip", "application/x-zip-compressed", "application/x-zip"});
        startActivityForResult(intent, REQUEST_MOD_ZIP);
    }

    private String noBuild() {
        return "No Wii SD card build in there (no " + AppFiles.modCodes(this) + "). Use the mod's Wii "
            + "(console) download. A .rar or .7z must be extracted first, with a file manager that can, and the "
            + "extracted folder picked here.";
    }

    private File modStagingDir() { return new File(AppFiles.dataDir(this), "mod.importing"); }

    private String copyModFolder(Uri tree, Progress progress) throws IOException {
        final ContentResolver resolver = getContentResolver();
        final String rootId = DocumentsContract.getTreeDocumentId(tree);
        // Breadth first, so the shallowest build wins.
        List<Entry> level = new ArrayList<>();
        level.add(new Entry(rootId, treeName(resolver, tree, rootId), true));
        Entry build = null;
        for (int depth = 0; depth < 5 && build == null && !level.isEmpty(); ++depth) {
            final List<Entry> next = new ArrayList<>();
            for (Entry dir : level) {
                for (Entry e : list(resolver, tree, dir.id)) {
                    if (!e.directory && e.name.equalsIgnoreCase(AppFiles.modCodes(this)) && build == null) build = dir;
                    if (e.directory && !e.name.equals("__MACOSX")) next.add(e);
                }
            }
            level = next;
        }
        if (build == null) return noBuild();
        final List<String[]> files = new ArrayList<>();
        collect(resolver, tree, build.id, "", files);
        final File target = new File(AppFiles.modsDir(this), build.name);
        for (int i = 0; i < files.size(); ++i) {
            final File out = new File(target, files.get(i)[1]);
            final File parent = out.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("cannot create " + parent);
            final Uri document = DocumentsContract.buildDocumentUriUsingTree(tree, files.get(i)[0]);
            try (InputStream in = resolver.openInputStream(document); OutputStream o = new FileOutputStream(out)) {
                if (in == null) throw new IOException("cannot read " + files.get(i)[1]);
                AppFiles.copy(in, o);
            }
            progress.update(i + 1, files.size(), (i + 1) + " of " + files.size() + " files");
        }
        return modAdded(build.name, files.size());
    }

    void pickRawMod() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*"); // Providers disagree on the MIME type of .raw images.
        startActivityForResult(intent, REQUEST_MOD_RAW);
    }

    private String copyRawMod(Uri uri, Progress progress) throws IOException {
        File staging = modStagingDir();
        AppFiles.deleteRecursively(staging);
        if (!staging.mkdirs()) throw new IOException("cannot create " + staging);
        try {
            String name;
            android.os.ParcelFileDescriptor fd = getContentResolver().openFileDescriptor(uri, "r");
            if (fd == null) throw new IOException("Cannot open the SD image");
            try (android.os.ParcelFileDescriptor.AutoCloseInputStream in =
                         new android.os.ParcelFileDescriptor.AutoCloseInputStream(fd)) {
                if (fd.getStatSize() < 0) throw new IOException("Save the .raw image locally first.");
                name = new RawMod(in.getChannel()).extract(staging, AppFiles.modCodes(this), count -> {
                    if (count == 1 || count % 50 == 0) progress.update(0, 0, count + " files");
                });
            }
            if (name == null) {
                String display = displayName(uri);
                name = display == null ? "" : display.replaceFirst("(?i)[.]raw$", "").trim();
                if (name.isEmpty() || name.equals(".") || name.equals("..") || name.contains("/")
                        || name.contains("\\")) name = "SD mod";
            }
            int moved = moveInto(staging, new File(AppFiles.modsDir(this), name));
            return modAdded(name, moved);
        } finally {
            AppFiles.deleteRecursively(staging);
        }
    }

    private String copyModZip(Uri zip, Progress progress) throws IOException {
        final long size = documentSize(zip);
        final File staging = modStagingDir();
        AppFiles.deleteRecursively(staging);
        if (!staging.mkdirs()) throw new IOException("cannot create " + staging);
        final String stagingPath = staging.getCanonicalPath() + File.separator;
        try (InputStream raw = getContentResolver().openInputStream(zip)) {
            if (raw == null) throw new IOException("cannot read the zip");
            final CountingInputStream counted = new CountingInputStream(new BufferedInputStream(raw, 1 << 16));
            try (ZipInputStream in = new ZipInputStream(counted)) {
                ZipEntry entry;
                int count = 0;
                while ((entry = in.getNextEntry()) != null) {
                    final String name = entry.getName().replace('\\', '/');
                    final File target = new File(staging, name);
                    if (!target.getCanonicalPath().startsWith(stagingPath)) {
                        throw new IOException("the zip holds a path outside its folder: " + name);
                    }
                    if (entry.isDirectory() || name.endsWith("/")) {
                        if (!target.isDirectory() && !target.mkdirs()) throw new IOException("cannot create " + target);
                        continue;
                    }
                    final File parent = target.getParentFile();
                    if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("cannot create " + parent);
                    try (OutputStream out = new FileOutputStream(target)) {
                        AppFiles.copy(in, out);
                    }
                    ++count;
                    if (size > 0) {
                        final int permille = (int) Math.min(1000, counted.count * 1000 / size);
                        progress.update(permille, 1000, String.format(Locale.ROOT, "%d of %d MB",
                                counted.count >> 20, size >> 20));
                    } else {
                        progress.update(0, 0, count + " files");
                    }
                }
            }
        }
        File build = null;
        List<File> level = new ArrayList<>();
        level.add(staging);
        for (int depth = 0; depth < 5 && build == null && !level.isEmpty(); ++depth) {
            final List<File> next = new ArrayList<>();
            for (File dir : level) {
                final File[] children = dir.listFiles();
                if (children == null) continue;
                java.util.Arrays.sort(children);
                for (File c : children) {
                    if (c.isFile() && c.getName().equalsIgnoreCase(AppFiles.modCodes(this)) && build == null) build = dir;
                    if (c.isDirectory() && !c.getName().equals("__MACOSX")) next.add(c);
                }
            }
            level = next;
        }
        // The codes at the top of the zip: the build is named after the zip.
        if (build != null && build.equals(staging)) {
            String name = new File(zip.getLastPathSegment() == null ? "mod" : zip.getLastPathSegment()).getName();
            final String display = displayName(zip);
            if (display != null) name = display;
            if (name.toLowerCase(Locale.ROOT).endsWith(".zip")) name = name.substring(0, name.length() - 4);
            final File renamed = new File(staging.getParentFile(), "mod.importing.top");
            AppFiles.deleteRecursively(renamed);
            if (!staging.renameTo(renamed)) throw new IOException("cannot move the mod into place");
            final File holder = new File(staging, name.replace('/', '_').replace(':', '_'));
            if (!staging.mkdirs() || !renamed.renameTo(holder)) throw new IOException("cannot move the mod into place");
            build = holder;
        }
        if (build == null) {
            AppFiles.deleteRecursively(staging);
            return noBuild();
        }
        final int moved = moveInto(build, new File(AppFiles.modsDir(this), build.getName()));
        AppFiles.deleteRecursively(staging);
        return modAdded(build.getName(), moved);
    }

    /** Moves every file under `from` to the same place under `to`, replacing files already there. */
    private static int moveInto(File from, File to) throws IOException {
        int moved = 0;
        final File[] children = from.listFiles();
        if (children == null) return 0;
        if (!to.isDirectory() && !to.mkdirs()) throw new IOException("cannot create " + to);
        for (File c : children) {
            final File target = new File(to, c.getName());
            if (c.isDirectory()) {
                moved += moveInto(c, target);
            } else {
                if (target.exists() && !target.delete()) throw new IOException("cannot replace " + target);
                if (!c.renameTo(target)) throw new IOException("cannot move " + c.getName());
                ++moved;
            }
        }
        return moved;
    }

    private String modAdded(String name, int files) throws IOException {
        AppFiles.setModBuild(this, name);
        ModDiagnostics check = AppFiles.checkMods(this);
        if (check.hasWarnings()) return "Copied " + files + " files. Check the installation before playing.\n\n" + check.report();
        return "Added " + AppFiles.modBuildLabel(name) + " (" + files + " files) to the SD card, and chose it in "
                + "Settings > Mods. Tap Play to start it.";
    }

    private String treeName(ContentResolver resolver, Uri tree, String id) {
        try (Cursor c = resolver.query(DocumentsContract.buildDocumentUriUsingTree(tree, id),
                new String[] {DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        } catch (RuntimeException ignored) {
            // no name: a neutral one
        }
        return "mod";
    }

    private String displayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getString(0);
        } catch (RuntimeException ignored) {
            // no name
        }
        return null;
    }

    // --- views ---------------------------------------------------------------------------------

    private TextView text(String value, int sp) {
        final TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        view.setTextColor(Color.WHITE);
        view.setGravity(Gravity.CENTER_HORIZONTAL);
        return view;
    }

    private TextView link(String label, View.OnClickListener onClick) {
        final TextView view = text(label, 16);
        view.setTextColor(Color.rgb(255, 138, 128));
        view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setPadding(dp(12), dp(10), dp(12), dp(10));
        view.setOnClickListener(onClick);
        view.setBackgroundResource(android.R.drawable.list_selector_background);
        return view;
    }

    private Button button(String label) {
        final Button view = new Button(this);
        view.setText(label);
        view.setAllCaps(false);
        final LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(320), LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(8);
        view.setLayoutParams(params);
        return view;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
