package com.wither.nsmbw;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.StatFs;
import android.os.SystemClock;
import android.provider.OpenableColumns;

import com.wither.nsmbw.build.DeviceBuilder;
import com.wither.nsmbw.build.WiiDisc;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Imports a disc image and/or builds the game on the phone (DeviceBuilder), in the foreground with a notification,
 * so it carries on with the screen off or the app in the background. One job at a time; the launcher shows its
 * state (status()).
 */
public final class BuildService extends Service {
    static final String EXTRA_BUILD = "build";  // build after the import (or alone, from the imported game)
    private static final String CHANNEL = "build";
    private static final int NOTIFICATION = 1;
    private static final int DONE_NOTIFICATION = 2;

    /** What the launcher shows. */
    static final class Status {
        volatile boolean running;
        volatile String title = "", detail = "", error, result;
        volatile int step, steps;
        volatile long done, total;
        volatile long startedAt;
        final BuildEstimate estimate = new BuildEstimate();

        String remaining() {
            return estimate.remaining(SystemClock.elapsedRealtime(), done, total);
        }
        final List<String> log = new ArrayList<>();
    }

    private static final Status STATUS = new Status();
    private static volatile DeviceBuilder builder;
    private static volatile boolean cancelled;

    static Status status() { return STATUS; }

    static void cancel() {
        cancelled = true;
        final DeviceBuilder b = builder;
        if (b != null) b.cancel();
    }

    /** Starts an import of the given disc image parts (may be empty) and/or a build. */
    static void start(Context context, List<Uri> image, boolean build) {
        if (STATUS.running) return;
        final Intent intent = new Intent(context, BuildService.class).putExtra(EXTRA_BUILD, build);
        if (!image.isEmpty()) {
            final ClipData clip = ClipData.newRawUri("disc", image.get(0));
            for (int i = 1; i < image.size(); ++i) clip.addItem(new ClipData.Item(image.get(i)));
            intent.setClipData(clip);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }
        STATUS.running = true;  // at once, so the launcher shows it
        STATUS.error = null;
        STATUS.result = null;
        context.startForegroundService(intent);
    }

    private NotificationManager notifications;
    private PowerManager.WakeLock wake;
    private long lastNotify;

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(CHANNEL, "Building the game",
                NotificationManager.IMPORTANCE_LOW));
        startForeground(NOTIFICATION, notification("Starting…", 0, 0), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        final List<Uri> image = new ArrayList<>();
        final ClipData clip = intent != null ? intent.getClipData() : null;
        if (clip != null) for (int i = 0; i < clip.getItemCount(); ++i) image.add(clip.getItemAt(i).getUri());
        final boolean build = intent != null && intent.getBooleanExtra(EXTRA_BUILD, false);
        if (build) AppDiagnostics.markBuildStarted(this);
        wake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "brawl:build");
        wake.acquire(6 * 60 * 60 * 1000L);
        new Thread(() -> work(image, build), "build").start();
        return START_NOT_STICKY;
    }

    private void work(List<Uri> image, boolean build) {
        cancelled = false;
        STATUS.running = true;
        STATUS.startedAt = SystemClock.elapsedRealtime();
        STATUS.step = STATUS.steps = 0;
        STATUS.done = STATUS.total = 0;
        STATUS.title = STATUS.detail = "";
        STATUS.estimate.reset(build, DeviceBuilder.defaultJobs(this), STATUS.startedAt);
        synchronized (STATUS.log) {
            STATUS.log.clear();
        }
        String result = null, error = null;
        try {
            if (!image.isEmpty()) {
                importImage(image);
                result = "Imported " + AppFiles.active(this).label + ". Tap Play to start.";
            }
            if (build && !cancelled) {
                STATUS.estimate.startBuild(DeviceBuilder.linkOnly(this));
                final DeviceBuilder b = new DeviceBuilder(this, new DeviceBuilder.Listener() {
                    @Override public void step(int index, int count, String title) {
                        STATUS.estimate.begin(index + 1, SystemClock.elapsedRealtime());
                        STATUS.step = index + 1;
                        STATUS.steps = count;
                        STATUS.title = title;
                        STATUS.done = STATUS.total = 0;
                        STATUS.detail = "";
                        notifyProgress(true);
                    }
                    @Override public void progress(long done, long total, String detail) {
                        STATUS.estimate.progress(done, SystemClock.elapsedRealtime());
                        STATUS.done = done;
                        STATUS.total = total;
                        STATUS.detail = detail;
                        notifyProgress(false);
                    }
                    @Override public void log(String line) {
                        synchronized (STATUS.log) {
                            STATUS.log.add(line);
                            if (STATUS.log.size() > 200) STATUS.log.remove(0);
                        }
                    }
                });
                builder = b;
                b.build(AppFiles.gameDir(this), DeviceBuilder.defaultJobs(this));
                final long minutes = (SystemClock.elapsedRealtime() - STATUS.startedAt) / 60000;
                result = "The game is built (" + minutes + " min). Tap Play.";
            }
        } catch (InterruptedException e) {
            error = "Stopped. Start the build again to carry on where it stopped.";
        } catch (Exception e) {
            error = cancelled ? "Stopped. Start the build again to carry on where it stopped." : e.getMessage();
            if (build && !cancelled) AppDiagnostics.saveCrash("The on-device build failed", e);
        } catch (OutOfMemoryError e) {
            AppDiagnostics.saveCrash("The on-device build ran out of memory", e);
            error = "The build ran out of memory. Restart the phone, close other apps, then start the build again; completed files are kept.";
        } finally {
            builder = null;
            AppDiagnostics.markBuildFinished(this);
        }
        STATUS.result = result;
        STATUS.error = error;
        STATUS.running = false;
        if (wake.isHeld()) wake.release();
        stopForeground(STOP_FOREGROUND_REMOVE);
        notifications.notify(DONE_NOTIFICATION, new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(error == null ? "Brawl Recompiled is ready" : "The build stopped")
                .setContentText(error == null ? result : error)
                .setContentIntent(openLauncher())
                .setAutoCancel(true).build());
        stopSelf();
    }

    // --- disc image import ---------------------------------------------------------------------------------------

    /** Extracts a .wbfs (with its .wbf1... parts) or .iso into the game folder, the way an import does. */
    private void importImage(List<Uri> uris) throws IOException {
        STATUS.step = 0;
        STATUS.steps = 0;
        STATUS.title = "Read your disc";
        // The parts in name order: Game.wbfs, Game.wbf1, Game.wbf2...
        final List<String[]> named = new ArrayList<>();
        for (Uri u : uris) named.add(new String[] {displayName(u), u.toString()});
        named.sort((a, b) -> partOrder(a[0]) - partOrder(b[0]));
        final List<ParcelFileDescriptor> pfds = new ArrayList<>();
        final List<FileChannel> channels = new ArrayList<>();
        try {
            for (String[] n : named) {
                final ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(Uri.parse(n[1]), "r");
                if (pfd == null) throw new IOException("cannot open " + n[0]);
                pfds.add(pfd);
                channels.add(new FileInputStream(pfd.getFileDescriptor()).getChannel());
            }
            final WiiDisc disc = new WiiDisc(WiiDisc.files(channels));
            final String id = disc.gameId();
            final byte[] header = (id + "\0" + (char) disc.revision()).getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
            final String problem = AppFiles.headerProblem(header, true);
            if (problem != null) throw new IOException(problem);
            final File staging = new File(AppFiles.baseDir(this), "game.importing");
            AppFiles.deleteRecursively(staging);
            if (new StatFs(AppFiles.dataDir(this).getPath()).getAvailableBytes() < (8L << 30)) {
                throw new IOException("not enough free space: extracting the game needs about 8 GB free");
            }
            disc.extract(staging, (done, total, what) -> {
                STATUS.estimate.progress(done >> 20, SystemClock.elapsedRealtime());
                STATUS.done = done >> 20;
                STATUS.total = total >> 20;
                STATUS.detail = String.format(Locale.ROOT, "%d of %d MB", done >> 20, total >> 20);
                notifyProgress(false);
                return !cancelled;
            });
            try {
                AppFiles.installGame(this, staging, DiscRegion.detect(header, true));
            } finally {
                AppFiles.deleteRecursively(staging);
            }
        } finally {
            for (ParcelFileDescriptor p : pfds) {
                try {
                    p.close();
                } catch (IOException ignored) {
                    // closing a read-only descriptor
                }
            }
        }
    }

    /** .wbfs first, then .wbf1, .wbf2...; anything else (an .iso) as is. */
    private static int partOrder(String name) {
        final String n = name.toLowerCase(Locale.ROOT);
        final int dot = n.lastIndexOf('.');
        final String ext = dot >= 0 ? n.substring(dot + 1) : "";
        if (ext.startsWith("wbf") && ext.length() == 4 && Character.isDigit(ext.charAt(3))) return ext.charAt(3) - '0' + 1;
        return 0;
    }

    private String displayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getString(0);
        } catch (RuntimeException ignored) {
            // no name: keep the picker's order
        }
        return uri.getLastPathSegment() != null ? uri.getLastPathSegment() : "";
    }

    // --- notification ----------------------------------------------------------------------------------------------

    private void notifyProgress(boolean force) {
        final long now = SystemClock.elapsedRealtime();
        if (!force && now - lastNotify < 1000) return;
        lastNotify = now;
        final String text = STATUS.steps > 0
                ? STATUS.step + "/" + STATUS.steps + " " + STATUS.title + (STATUS.detail.isEmpty() ? "" : ": " + STATUS.detail)
                : STATUS.title + (STATUS.detail.isEmpty() ? "" : ": " + STATUS.detail);
        notifications.notify(NOTIFICATION, notification(STATUS.remaining() + " · " + text, STATUS.done, STATUS.total));
    }

    private Notification notification(String text, long done, long total) {
        final Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("Building Brawl Recompiled")
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openLauncher());
        if (total > 0) b.setProgress(1000, (int) (done * 1000 / total), false);
        else b.setProgress(0, 0, true);
        return b.build();
    }

    private PendingIntent openLauncher() {
        return PendingIntent.getActivity(this, 0, new Intent(this, LauncherActivity.class)
                .putExtra(LauncherActivity.EXTRA_SHOW_START_MENU, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }
}
