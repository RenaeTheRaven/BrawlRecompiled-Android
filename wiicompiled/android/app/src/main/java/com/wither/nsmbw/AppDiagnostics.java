package com.wither.nsmbw;

import android.app.ActivityManager;
import android.app.Application;
import android.os.Build;
import android.os.Process;
import android.util.Log;

import com.wither.nsmbw.build.DeviceBuilder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.RandomAccessFile;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Crash and interrupted-build breadcrumbs, stored where the app's Files folder exposes them. */
public final class AppDiagnostics extends Application {
    private static final String TAG = "BrawlDiagnostics";
    private static final String BUILD_MARKER = "build-running";
    private static final String GAME_MARKER = "game-running";
    private static volatile android.content.Context appContext;

    @Override public void onCreate() {
        super.onCreate();
        appContext = getApplicationContext();
        installCrashHandler();
        if (Build.VERSION.SDK_INT >= 28 && getPackageName().equals(Application.getProcessName())) {
            recoverInterruptedSessions(this);
        }
    }

    private void installCrashHandler() {
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            saveCrash("Uncaught Java exception in " + processName() + " (thread " + thread.getName() + ")", error);
            if (previous != null) previous.uncaughtException(thread, error);
            else {
                Process.killProcess(Process.myPid());
                System.exit(10);
            }
        });
    }

    static void markBuildStarted(android.content.Context context) {
        writeMarker(context, BUILD_MARKER);
    }

    static void markBuildFinished(android.content.Context context) {
        deleteMarker(context, BUILD_MARKER);
    }

    static void markGameStarted(android.content.Context context) { writeMarker(context, GAME_MARKER); }
    static void markGameFinished(android.content.Context context) { deleteMarker(context, GAME_MARKER); }

    private static void writeMarker(android.content.Context context, String name) {
        try {
            File marker = new File(new File(context.getFilesDir(), "builder"), name);
            File parent = marker.getParentFile();
            if (parent != null) parent.mkdirs();
            try (FileOutputStream out = new FileOutputStream(marker, false)) {
                out.write((new Date().toString() + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        } catch (Exception e) { Log.w(TAG, "could not write session marker", e); }
    }

    private static void deleteMarker(android.content.Context context, String name) {
        try { new File(new File(context.getFilesDir(), "builder"), name).delete(); }
        catch (Exception ignored) { }
    }

    static void recoverInterruptedSessions(android.content.Context context) {
        final File base = new File(context.getFilesDir(), "builder");
        final File buildMarker = new File(base, BUILD_MARKER);
        if (buildMarker.isFile() && !BuildService.status().running) {
            String started = readMarker(buildMarker);
            StringBuilder report = new StringBuilder("Brawl Recompiled crash report\n")
                    .append("Time: ").append(new Date()).append('\n')
                    .append("Event: The on-device build process ended without recording completion. Android may have stopped it under memory pressure.\n")
                    .append("Build started: ").append(started).append(deviceInfo(context));
            File log = DeviceBuilder.logFile(context);
            if (log.isFile()) report.append("\nLast build output:\n").append(readTail(log, 16000));
            writeCrash(report.toString());
            buildMarker.delete();
        }
        final File gameMarker = new File(base, GAME_MARKER);
        if (gameMarker.isFile() && !isProcessRunning(context, context.getPackageName() + ":game")) {
            String report = "Brawl Recompiled crash report\nTime: " + new Date()
                    + "\nEvent: The game process ended without a clean shutdown. This can indicate a native crash or Android stopping the process; Android does not expose its private native tombstone to the app.\n"
                    + "Game started: " + readMarker(gameMarker) + deviceInfo(context);
            writeCrash(report);
            gameMarker.delete();
        }
    }

    private static String readMarker(File marker) {
        try { return new String(java.nio.file.Files.readAllBytes(marker.toPath()), java.nio.charset.StandardCharsets.UTF_8); }
        catch (Exception ignored) { return "unknown\n"; }
    }

    private static boolean isProcessRunning(android.content.Context context, String name) {
        ActivityManager manager = context.getSystemService(ActivityManager.class);
        if (manager == null) return false;
        java.util.List<ActivityManager.RunningAppProcessInfo> processes = manager.getRunningAppProcesses();
        if (processes == null) return false;
        for (ActivityManager.RunningAppProcessInfo process : processes) {
            if (name.equals(process.processName)) return true;
        }
        return false;
    }

    static void saveCrash(String summary, Throwable error) {
        final StringBuilder report = new StringBuilder();
        report.append("Brawl Recompiled crash report\n")
                .append("Time: ").append(new Date()).append('\n')
                .append("Event: ").append(summary).append('\n')
                .append(deviceInfo(null)).append('\n');
        if (error != null) {
            final StringWriter trace = new StringWriter();
            error.printStackTrace(new PrintWriter(trace));
            report.append("Exception:\n").append(trace);
        }
        writeCrash(report.toString());
    }

    private static void writeCrash(String report) {
        try {
            android.content.Context context = appContext;
            if (context == null) return;
            File dir = new File(AppFiles.dataDir(context), "Logs");
            if (!dir.isDirectory() && !dir.mkdirs()) return;
            String name = "crash-" + new SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.ROOT).format(new Date()) + ".txt";
            try (FileOutputStream out = new FileOutputStream(new File(dir, name))) {
                out.write(report.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        } catch (Throwable e) {
            Log.e(TAG, "could not save crash report", e);
        }
    }

    static String deviceInfo(android.content.Context context) {
        final StringBuilder info = new StringBuilder();
        info.append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(" (").append(Build.DEVICE).append(")\n")
                .append("Android: ").append(Build.VERSION.RELEASE).append(" / API ").append(Build.VERSION.SDK_INT).append('\n')
                .append("Process: ").append(processName()).append(" (pid ").append(Process.myPid()).append(")\n");
        if (context != null) {
            try {
                ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
                context.getSystemService(ActivityManager.class).getMemoryInfo(memory);
                info.append("Memory: total ").append(memory.totalMem >> 20).append(" MB, available ")
                        .append(memory.availMem >> 20).append(" MB, low-memory flag ").append(memory.lowMemory).append('\n');
                info.append("App version: ").append(context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName).append('\n');
            } catch (Exception ignored) { }
        }
        return info.toString();
    }

    private static String processName() {
        return Build.VERSION.SDK_INT >= 28 ? Application.getProcessName() : "unknown";
    }

    private static String readTail(File file, int maxChars) {
        try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
            int length = (int) Math.min(input.length(), maxChars);
            byte[] bytes = new byte[length];
            input.seek(input.length() - length);
            input.readFully(bytes);
            return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception ignored) { return "(could not read build.log)\n"; }
    }
}
