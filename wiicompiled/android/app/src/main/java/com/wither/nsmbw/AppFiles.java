package com.wither.nsmbw;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Where the game's files live on the phone.
 *
 * <ul>
 * <li>Runtime files (DSP ROM, pipeline cache, Wii bootstrap NAND, CA bundle) travel in the APK's
 * assets/runtime and are unpacked to internal storage once per install or update; the native side
 * finds them through WIICOMPILED_RUNTIME_DIR.</li>
 * <li>User data (Config.toml, NAND with the saves, caches, logs) and the player's game data
 * (game/files, game/sys) live in the app's external files directory,
 * Android/data/com.wither.nsmbw/files, which a PC can reach over USB; WIICOMPILED_DATA_DIR.</li>
 * </ul>
 */
final class AppFiles {
    private AppFiles() {}

    static File dataDir(Context context) {
        final File external = context.getExternalFilesDir(null);
        final File dir = external != null ? external : new File(context.getFilesDir(), "data");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    static File gameDir(Context context) { return new File(dataDir(context), "game"); }

    /** The virtual SD card's folder, where mods go. Made here so it is there to copy mods into. */
    static File modsDir(Context context) {
        final File dir = new File(dataDir(context), "SD");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    static File runtimeDir(Context context) { return new File(context.getFilesDir(), "runtime"); }

    /** An extracted disc: sys/main.dol and the files/ tree. */
    static boolean isGameRoot(File dir) {
        return new File(dir, "sys/main.dol").isFile() && new File(dir, "files").isDirectory();
    }

    static boolean hasGameData(Context context) { return isGameRoot(gameDir(context)); }

    /** Imported, and the one game and revision this port runs. */
    static boolean gameReady(Context context) {
        return hasGameData(context) && gameProblem(gameDir(context)) == null;
    }

    /** Why the extracted game at `root` can't be played, or null when it can. */
    static String gameProblem(File root) {
        if (!isGameRoot(root)) {
            return "That isn't an extracted game: it needs the files and sys folders Dolphin's "
                    + "Extract Entire Disc makes.";
        }
        final byte[] header = new byte[8];
        try (InputStream in = new FileInputStream(new File(root, "sys/boot.bin"))) {
            if (readFully(in, header) < header.length) {
                return "Its sys/boot.bin is too short, so the game can't be identified.";
            }
        } catch (IOException e) {
            return "It has no sys/boot.bin, so the game can't be identified.";
        }
        return headerProblem(header);
    }

    /**
     * The first 8 bytes of sys/boot.bin name the game (6 characters) and its revision (byte 7).
     * This port runs only the USA disc, revision 1: other revisions put the game's code elsewhere.
     */
    static String headerProblem(byte[] header) {
        final String id = new String(header, 0, 6, StandardCharsets.US_ASCII);
        final int revision = header[7] & 0xFF;
        if (!id.equals("RSBE01")) {
            return "That is " + id.trim() + ", not Super Smash Bros. Brawl for the USA (RSBE01). "
                    + "This port runs only the USA disc, revision 1.";
        }
        if (revision != 1) {
            return "That is Super Smash Bros. Brawl revision " + revision + ". This port runs only "
                    + "revision 1 (Dolphin shows it under Properties > Info).";
        }
        return null;
    }

    static int readFully(InputStream in, byte[] buffer) throws IOException {
        int total = 0;
        while (total < buffer.length) {
            final int read = in.read(buffer, total, buffer.length - total);
            if (read <= 0) {
                break;
            }
            total += read;
        }
        return total;
    }

    /** Unpacks assets/runtime when this APK has not done it yet. */
    static void prepareRuntime(Context context) throws IOException {
        final File dir = runtimeDir(context);
        final File stampFile = new File(dir, ".apk-stamp");
        final String stamp = apkStamp(context);
        if (stamp.equals(readText(stampFile))) {
            return;
        }
        deleteRecursively(dir);
        if (!dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException("cannot create " + dir);
        }
        copyAssetTree(context.getAssets(), "runtime", dir);
        writeText(stampFile, stamp);
    }

    /**
     * Writes Config.toml from the settings before every start. The runtime reads it once at boot;
     * changes made while playing go through JNI as well and are saved here the next time.
     */
    static void writeConfig(Context context, AppSettings settings) throws IOException {
        final File config = new File(dataDir(context), "Config.toml");
        final String game = gameDir(context).getAbsolutePath().replace('\\', '/');
        final String text = "# Written by the app before every start; change settings in the game menu.\n"
                + "\n[video]\n"
                + "aspect_mode = " + settings.aspectMode() + "\n"
                + "gpu_compat = " + settings.gpuCompat() + "\n"
                + "resolution_multiplier = " + String.format(Locale.ROOT, "%.2f", settings.resolutionScale()) + "\n"
                + "frame_interpolation_fps = 0\n"
                + "graphics_api = \"auto\"\n"
                + "skip_unready_pipelines = true\n"
                + "disable_copy_filter = true\n"
                + "show_fps = " + settings.showFps() + "\n"
                + "spinning_coins = " + settings.spinningCoins() + "\n"
                + "frame_graph = " + settings.frameGraph() + "\n"
                + "texture_replacements = false\n"
                + "texture_dumps = false\n"
                + "\n[audio]\n"
                + "volume = 1.0\n"
                + "muted = false\n"
                + "attenuate_music_when_media_plays = false\n"
                + "mix_worker = true\n"
                + "\n[network]\nenabled = false\n"
                + "\n[discord]\nenabled = false\n"
                + "\n[paths]\n"
                + "dvd_root = '" + game + "'\n";
        writeText(config, text + keptSections(config));
    }

    /** The SD card folder Config.toml's [mods] sd_codes names: "" = the first build found, "vanilla" = no mods. */
    static String modBuild(Context context) throws IOException {
        final File config = new File(dataDir(context), "Config.toml");
        if (!config.isFile()) return "";
        boolean inMods = false;
        for (String line : readAll(config).split("\n")) {
            final String t = line.trim();
            if (t.startsWith("[") && t.endsWith("]")) {
                inMods = t.substring(1, t.length() - 1).trim().equals("mods");
            } else if (inMods && t.startsWith("sd_codes")) {
                final int eq = t.indexOf('=');
                if (eq < 0) continue;
                String v = t.substring(eq + 1).trim();
                if (v.length() >= 2 && (v.charAt(0) == '\'' || v.charAt(0) == '"')) v = v.substring(1, v.length() - 1);
                return v;
            }
        }
        return "";
    }

    /** Writes [mods] sd_codes, keeping the rest of Config.toml (the game's own menu writes the same key). */
    static void setModBuild(Context context, String build) throws IOException {
        final File config = new File(dataDir(context), "Config.toml");
        final StringBuilder out = new StringBuilder();
        if (config.isFile()) {
            boolean inMods = false;
            for (String line : readAll(config).split("\n", -1)) {
                final String t = line.trim();
                if (t.startsWith("[") && t.endsWith("]")) inMods = t.substring(1, t.length() - 1).trim().equals("mods");
                if (!inMods) out.append(line).append('\n');
            }
        }
        while (out.length() > 1 && out.charAt(out.length() - 1) == '\n' && out.charAt(out.length() - 2) == '\n')
            out.setLength(out.length() - 1);
        out.append("\n[mods]\nsd_codes = '").append(build.replace("'", "")).append("'\n");
        writeText(config, out.toString());
    }

    /**
     * The mod builds on the SD card: folders of UserData/SD holding RSBE01.GCT (rex_, Project+, P+Ex...),
     * also one level down for a download unpacked into a folder of its own. Paths are relative to SD.
     */
    static java.util.List<String> modBuilds(Context context) {
        final java.util.List<String> builds = new java.util.ArrayList<>();
        final File sd = modsDir(context);
        final File[] top = sd.listFiles(File::isDirectory);
        if (top == null) return builds;
        java.util.Arrays.sort(top);
        for (File dir : top) {
            if (hasCodes(dir)) { builds.add(dir.getName()); continue; }
            final File[] inner = dir.listFiles(File::isDirectory);
            if (inner == null) continue;
            java.util.Arrays.sort(inner);
            for (File sub : inner) if (hasCodes(sub)) builds.add(dir.getName() + "/" + sub.getName());
        }
        return builds;
    }

    private static boolean hasCodes(File dir) {
        final String[] names = dir.list();
        if (names == null) return false;
        for (String n : names) if (n.equalsIgnoreCase("RSBE01.GCT")) return true;
        return false;
    }

    /** A build's name as players know it, from its usual SD card folder. */
    static String modBuildLabel(String folder) {
        final String leaf = folder.substring(folder.lastIndexOf('/') + 1);
        switch (leaf.toLowerCase(Locale.ROOT)) {
            case "rex_": return "Super Smash REX";
            case "project+": return "Project+";
            case "p+ex": return "Project+Ex";
            case "minusery": return "Brawl Minus";
            case "legacyxp": return "Legacy XP";
            default: return folder;
        }
    }

    /** Tables of the old Config.toml the app doesn't write (the game's own: keyboard keybinds...). */
    private static final java.util.Set<String> APP_TABLES =
            new java.util.HashSet<>(java.util.Arrays.asList("video", "audio", "network", "discord", "paths"));

    private static String keptSections(File config) {
        if (!config.isFile()) return "";
        final StringBuilder kept = new StringBuilder();
        try (java.io.BufferedReader in = new java.io.BufferedReader(new java.io.InputStreamReader(
                new java.io.FileInputStream(config), java.nio.charset.StandardCharsets.UTF_8))) {
            boolean keep = false;
            String line;
            while ((line = in.readLine()) != null) {
                final String trimmed = line.trim();
                if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                    final String name = trimmed.substring(1, trimmed.length() - 1).trim();
                    keep = !APP_TABLES.contains(name);
                    if (keep) kept.append('\n');
                }
                if (keep) kept.append(line).append('\n');
            }
        } catch (IOException e) {
            android.util.Log.w("NSMBW", "could not read the old Config.toml", e);
        }
        return kept.toString();
    }

    private static String apkStamp(Context context) {
        try {
            final PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            return info.getLongVersionCode() + ":" + info.lastUpdateTime;
        } catch (PackageManager.NameNotFoundException e) {
            return "unknown";
        }
    }

    /** Copies an asset directory recursively. AssetManager.list() is empty for a file. */
    private static void copyAssetTree(AssetManager assets, String path, File target) throws IOException {
        final String[] children = assets.list(path);
        if (children == null || children.length == 0) {
            try (InputStream in = assets.open(path); OutputStream out = new FileOutputStream(target)) {
                copy(in, out);
            }
            return;
        }
        if (!target.mkdirs() && !target.isDirectory()) {
            throw new IOException("cannot create " + target);
        }
        for (String child : children) {
            copyAssetTree(assets, path + "/" + child, new File(target, child));
        }
    }

    static void copy(InputStream in, OutputStream out) throws IOException {
        final byte[] buffer = new byte[1 << 16];
        int read;
        while ((read = in.read(buffer)) > 0) {
            out.write(buffer, 0, read);
        }
    }

    static void deleteRecursively(File file) {
        final File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteRecursively(child);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    private static String readText(File file) {
        if (!file.isFile()) {
            return "";
        }
        try (InputStream in = new FileInputStream(file)) {
            final byte[] bytes = new byte[(int) Math.min(file.length(), 4096)];
            final int read = in.read(bytes);
            return read > 0 ? new String(bytes, 0, read, StandardCharsets.UTF_8) : "";
        } catch (IOException e) {
            return "";
        }
    }

    private static String readAll(File file) throws IOException {
        return new String(java.nio.file.Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    private static void writeText(File file, String text) throws IOException {
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }
}
