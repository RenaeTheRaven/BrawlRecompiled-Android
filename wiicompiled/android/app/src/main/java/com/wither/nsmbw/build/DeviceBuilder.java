package com.wither.nsmbw.build;

import com.wither.nsmbw.AppFiles;

import android.app.ActivityManager;
import android.content.Context;
import android.content.res.AssetManager;
import android.os.PowerManager;
import android.os.StatFs;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Builds libmain.so on the phone from the player's own game: the app ships no code made from the game, only the
 * tools (clang and lld in the native library folder, the translator and a prebuilt runtime "kit" in the assets,
 * made by tools/ondevice). The steps are the PC build's (tools/android-builder/builder.py), the same commands with
 * the same flags (recipe.json, taken from the PC build's own graph):
 *
 *   modules     BrawlModules: the .rel modules pre-linked (brawl_modules.rel, main_translate.dol)
 *   translate   the translator: the game's PowerPC code as C++ (about 600 shards)
 *   compile     clang, several at once
 *   link        lld, with the prebuilt runtime
 *
 * A build that stops (the phone restarts, the app is closed) resumes where it was: compiled objects are kept, and
 * stay after the build, so an app update that changes only the prebuilt runtime just links again (compile.stamp
 * says what the objects depend on). Everything made from the game stays in the app's private storage.
 */
public final class DeviceBuilder {
    public interface Listener {
        void step(int index, int count, String title);
        /** done/total; total 0 = no measure. */
        void progress(long done, long total, String detail);
        void log(String line);
    }

    public static final String[] STEPS = {
        "Unpack the build tools", "Link the game's modules", "Translate the game's code",
        "Compile (the long part)", "Link the game", "Finish",
    };

    private final Context context;
    private final Listener listener;
    private final boolean lowMemory;
    private final CompileLimit compileLimit = new CompileLimit();
    private long stageStarted;
    private int stage;
    private final File base, kit, translator, objects, log;
    private volatile boolean cancelled;
    private final List<Process> running = new ArrayList<>();

    private static String kitDir(Context context) {
        return AppFiles.isPal(context) ? "builder-pal" : "builder";
    }

    public DeviceBuilder(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
        final ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
        this.context.getSystemService(ActivityManager.class).getMemoryInfo(memory);
        lowMemory = CompileLimit.lowMemory(memory.totalMem);
        base = new File(this.context.getFilesDir(), kitDir(context));
        kit = new File(base, "kit");
        translator = new File(base, "translator");
        objects = new File(base, "obj");
        log = new File(base, "build.log");
    }

    // --- what is installed -----------------------------------------------------------------------------------------

    /** This APK carries the on-device builder (and no prebuilt game). */
    public static boolean available(Context context) {
        final String libs = context.getApplicationInfo().nativeLibraryDir;
        return new File(libs, "libclang.so").isFile() && !new File(libs, "libmain.so").isFile();
    }

    /** The library a finished build installed. */
    public static File library(Context context) {
        return new File(context.getFilesDir(), AppFiles.isPal(context) ? "game-lib-pal/libmain.so" : "game-lib/libmain.so");
    }

    /** The game library built on this phone for this app version, or null. */
    public static File builtLibrary(Context context) {
        final File lib = library(context);
        final File stamp = new File(lib.getParentFile(), "stamp");
        try {
            if (lib.isFile() && stamp.isFile() && read(stamp).equals(kitStamp(context))) return lib;
        } catch (IOException ignored) {
            // no stamp: not built
        }
        return null;
    }

    /** True when the app was updated and the game's compiled code still fits: the build is only a link, seconds. */
    public static boolean linkOnly(Context context) {
        final File base = new File(context.getFilesDir(), kitDir(context));
        try {
            final File work = new File(base, "work.stamp");
            return library(context).isFile() && new File(base, "obj/units.txt").isFile() && work.isFile()
                    && read(work).startsWith(compileStamp(context) + "|");
        } catch (IOException e) {
            return false;
        }
    }

    public static File logFile(Context context) {
        return new File(new File(context.getFilesDir(), kitDir(context)), "build.log");
    }

    /** What the game's objects are compiled with (headers, flags): the kit stamp when the APK has no compile stamp. */
    static String compileStamp(Context context) throws IOException {
        try (InputStream in = context.getAssets().open(kitDir(context) + "/compile.stamp")) {
            return new String(readAll(in), StandardCharsets.UTF_8).trim();
        } catch (java.io.FileNotFoundException e) {
            return kitStamp(context);
        }
    }

    /** The kit's identity: a new app version with a different runtime needs a new build. */
    static String kitStamp(Context context) throws IOException {
        try (InputStream in = context.getAssets().open(kitDir(context) + "/kit.stamp")) {
            return new String(readAll(in), StandardCharsets.UTF_8).trim();
        }
    }

    /** Parallel compile jobs: every core, but about 1.5 GB of RAM each (the shards are large). */
    public static int defaultJobs(Context context) {
        final ActivityManager am = context.getSystemService(ActivityManager.class);
        final ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        final long gb = mi.totalMem >> 30;
        // A clang process can use around 1.5 GB, and Android's per-app limit is lower than
        // physical RAM. In particular, 8 GB phones must compile serially to leave room for
        // Android, the app and the translator. Keep the larger-device parallelism conservative.
        final int byRam = am.isLowRamDevice() || gb <= 8 ? 1 : gb <= 12 ? 2 : 3;
        return Math.max(1, Math.min(Runtime.getRuntime().availableProcessors(), byRam));
    }

    /** Translator workers also hold large generated-code structures; do not size them by CPU count alone. */
    private static int translationThreads(Context context) {
        final ActivityManager am = context.getSystemService(ActivityManager.class);
        final ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        final long gb = mi.totalMem >> 30;
        final int byRam = am.isLowRamDevice() || gb <= 8 ? 1 : gb <= 12 ? 2 : 4;
        return Math.max(1, Math.min(Runtime.getRuntime().availableProcessors(), byRam));
    }

    public void cancel() {
        cancelled = true;
        synchronized (running) {
            for (Process p : running) p.destroyForcibly();
        }
    }

    // --- the build -------------------------------------------------------------------------------------------------

    /** Builds from the extracted game at gameRoot (sys/, files/). Returns the installed library. */
    public File build(File gameRoot, int jobs) throws IOException, InterruptedException {
        if (lowMemory) jobs = 1;
        compileLimit.reset(jobs);
        stage = 0;
        final long started = SystemClock.elapsedRealtime();
        mkdirs(base);
        try (PrintWriter w = new PrintWriter(new FileOutputStream(log, false))) {
            w.println("Brawl Recompiled on-device build, " + jobs + " jobs, " + new java.util.Date());
        }
        logLine("Low-memory build: " + lowMemory);
        logLine("Build pid=" + android.os.Process.myPid() + " app=" + context.getPackageManager()
                .getApplicationLabel(context.getApplicationInfo()));
        final java.util.concurrent.ScheduledExecutorService monitor = Executors.newSingleThreadScheduledExecutor();
        try {
            monitor.scheduleWithFixedDelay(this::sampleMemory, 0, 5, java.util.concurrent.TimeUnit.SECONDS);
            File result = buildGame(gameRoot, jobs);
            logStageTime();
            logLine("[timing] build total ms=" + (SystemClock.elapsedRealtime() - started));
            return result;
        } finally {
            monitor.shutdownNow();
        }
    }

    private void sampleMemory() {
        try {
            ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
            context.getSystemService(ActivityManager.class).getMemoryInfo(info);
            int thermal = context.getSystemService(PowerManager.class).getCurrentThermalStatus();
            int limit = compileLimit.sample(info.availMem >> 20, info.lowMemory,
                    thermal >= PowerManager.THERMAL_STATUS_SEVERE);
            logLine("[device] " + new java.util.Date() + " MiB total=" + (info.totalMem >> 20)
                    + " available=" + (info.availMem >> 20) + " threshold=" + (info.threshold >> 20)
                    + " thermal=" + thermal + " compilerLimit=" + limit
                    + " low=" + info.lowMemory + " storageFree=" + (base.getUsableSpace() >> 20));
        } catch (RuntimeException ignored) {
            // Sampling must never interrupt a build.
        }
    }

    private File buildGame(File gameRoot, int jobs) throws IOException, InterruptedException {
        final String stamp = kitStamp(context);
        final File free = context.getFilesDir();
        final long needed = 3L << 30;
        if (new StatFs(free.getPath()).getAvailableBytes() < needed) {
            throw new IOException("not enough free space: the build needs about 3 GB free on the phone");
        }

        step(0);
        unpack(kitDir(context) + "/kit.zip", kit, stamp);
        unpack("builder/translator.zip", translator, read(context.getAssets(), "builder/translator.stamp"));
        final JSONObject recipe;
        try {
            recipe = new JSONObject(read(new File(kit, "recipe.json")));
        } catch (JSONException e) {
            throw new IOException("the kit's recipe.json is broken: " + e.getMessage(), e);
        }
        // The game's objects depend on the translator's output, the kit's headers and flags, and the game: when one of those
        // changes (an app update that changes them, another game) the build starts over. An update that changes only
        // the prebuilt runtime keeps them, and the build is just the link.
        final File workStamp = new File(base, "work.stamp");
        final String workKey = compileStamp(context) + "|" + new File(gameRoot, "sys/main.dol").length();
        final File generated = new File(kit, "wc/generated");
        final File game = new File(kit, "game");
        if (!workStamp.isFile() || !read(workStamp).equals(workKey)) {
            deleteRecursively(generated);
            deleteRecursively(objects);
            write(workStamp, workKey);
        }
        final File manifest = new File(objects, "units.txt");
        List<String[]> units = keptUnits(manifest);
        if (units != null) {
            logLine("the game's compiled code is kept from the last build: linking only");
        } else {
            units = compileGame(gameRoot, recipe, generated, game, jobs);
            final StringBuilder m = new StringBuilder();
            for (String[] u : units) m.append(u[0]).append('\t').append(new File(u[2]).getName()).append('\n');
            write(manifest, m.toString());
        }

        step(4);
        final File out = new File(base, "libmain.so.tmp");
        out.delete();
        // --strip-all: the symbol table only (the PC build strips it the same way, with llvm-strip).
        final List<String> args = new ArrayList<>(Arrays.asList(tool("liblld.so"), "-flavor", "gnu",
                "--threads=" + jobs, "--strip-all"));
        final List<String> template = strings(recipe, "link");
        for (String a : template) {
            switch (a) {
                case "@OUT@": args.add(out.getPath()); break;
                case "@GAME_OBJECTS@":
                    for (String[] u : units) if (!u[0].equals("shard")) args.add(u[2]);
                    break;
                case "@SHARDS@":
                    args.add("--start-lib");  // the shards as archive members, like libmkw_base_shared.a
                    for (String[] u : units) if (u[0].equals("shard")) args.add(u[2]);
                    args.add("--end-lib");
                    break;
                default: args.add(kitPaths(a));
            }
        }
        run(args, base, null, "lld");

        step(5);
        final File lib = library(context);
        mkdirs(lib.getParentFile());
        lib.delete();
        if (!out.renameTo(lib)) throw new IOException("cannot move the library into place");
        write(new File(lib.getParentFile(), "stamp"), stamp);
        // The translated sources (about 1.5 GB) go; the objects (about 500 MB) stay, so that an app update with a new
        // runtime only has to link again.
        deleteRecursively(generated);
        deleteRecursively(game);
        logLine("done: " + lib + " (" + (lib.length() >> 20) + " MB)");
        return lib;
    }

    /** Steps 2 to 4: the game's modules, its translation and its compilation. Returns the units, in link order. */
    private List<String[]> compileGame(File gameRoot, JSONObject recipe, File generated, File game, int jobs)
            throws IOException, InterruptedException {
        step(1);
        BrawlModules.build(new File(gameRoot, "files/module"), new File(gameRoot, "sys/main.dol"),
                new File(kit, "wc/projects/brawl/gecko/codehandler.bin"), game, AppFiles.isPal(context));
        logLine("modules linked");

        step(2);
        final File translated = new File(generated, ".done");
        if (!translated.isFile()) {
            logLine("translator threads: " + translationThreads(context));
            final File wc = new File(kit, "wc");
            final String project = "projects/brawl/recomp.yml";
            translate(wc, "translate-recursive", "0x8000403C", "--project", project,
                    "--outdir", "generated/functions", "--output-metadata", "generated/base_translation_output.json",
                    "--production-source-bundle", "generated/base_translation_sources.bin", "--no-function-files",
                    "--no-state-free-abi", "--data-in-text", "projects/brawl/resident_data_ranges.txt", "--prune-stale",
                    "--threads", String.valueOf(translationThreads(context)));
            translate(wc, "generate-data-init", "--project", project);
            translate(wc, "emit-build-shards", "--project", project,
                    "--base-metadata", "generated/base_translation_output.json",
                    "--base-functions-dir", "generated/functions", "--native-source-dir", "runtime/src",
                    "--out", "generated/build_shards", "--base-shards", "600");
            // What only the translator needed: the big intermediate files.
            new File(generated, "base_translation_sources.bin").delete();
            write(translated, "ok");
        }

        step(3);
        final List<String[]> units = new ArrayList<>();  // {class, source, object}
        addUnits(units, recipe, "shard", generated);
        addUnits(units, recipe, "product", generated);
        for (String name : strings(recipe, "runtime_sources")) units.add(unit("runtime", new File(generated, name)));
        for (String name : strings(recipe, "asm_sources")) units.add(unit("asm", new File(generated, name)));
        compile(recipe, units, jobs);
        return units;

    }

    /** The units a finished build kept (units.txt beside the objects), or null when they are not all there. */
    private List<String[]> keptUnits(File manifest) throws IOException {
        if (!manifest.isFile()) return null;
        final List<String[]> units = new ArrayList<>();
        for (String line : read(manifest).split("\n")) {
            if (line.isEmpty()) continue;
            final int tab = line.indexOf('\t');
            if (tab <= 0) return null;
            final File obj = new File(new File(objects, line.substring(0, tab)), line.substring(tab + 1));
            if (!obj.isFile()) return null;
            units.add(new String[] {line.substring(0, tab), "", obj.getPath()});
        }
        return units.isEmpty() ? null : units;
    }

    private void translate(File wc, String... args) throws IOException, InterruptedException {
        final List<String> cmd = new ArrayList<>();
        cmd.add(tool("libdotnethost.so"));
        cmd.add(translator.getPath());
        cmd.add("Translator.Cli.dll");
        cmd.addAll(Arrays.asList(args));
        run(cmd, wc, translator.getPath(), "translator");
    }

    private void addUnits(List<String[]> units, JSONObject recipe, String cls, File generated) throws IOException {
        try {
            final JSONArray dirs = recipe.getJSONObject("shard_dirs").getJSONArray(cls);
            for (int i = 0; i < dirs.length(); ++i) {
                final File dir = new File(generated, dirs.getString(i));
                final File[] files = dir.listFiles((d, n) -> n.endsWith(".cpp"));
                if (files == null || files.length == 0) throw new IOException("the translator made no " + dir.getName());
                Arrays.sort(files);
                for (File f : files) units.add(unit(cls, f));
            }
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    private String[] unit(String cls, File source) {
        final File obj = new File(new File(objects, cls), source.getName() + ".o");
        return new String[] {cls, source.getPath(), obj.getPath()};
    }

    private void compile(JSONObject recipe, List<String[]> units, int jobs)
            throws IOException, InterruptedException {
        final AtomicInteger done = new AtomicInteger();
        final List<String[]> todo = new ArrayList<>();
        for (String[] u : units) {
            if (new File(u[2]).isFile()) done.incrementAndGet();  // kept from a build that stopped
            else todo.add(u);
        }
        final int total = units.size();
        listener.progress(done.get(), total, done.get() + " of " + total + " files");
        sampleMemory();
        final ExecutorService pool = Executors.newFixedThreadPool(jobs);
        try {
            final List<Future<?>> futures = new ArrayList<>();
            for (String[] u : todo) {
                futures.add(pool.submit(() -> {
                    if (cancelled) throw new InterruptedException();
                    final File obj = new File(u[2]);
                    mkdirs(obj.getParentFile());
                    final File tmp = new File(u[2] + ".tmp");
                    final List<String> cmd = new ArrayList<>();
                    cmd.add(tool("libclang.so"));
                    if (!u[0].equals("asm")) cmd.add("--driver-mode=g++");
                    for (String a : strings(recipe.getJSONObject("compile"), u[0])) cmd.add(kitPaths(a));
                    cmd.addAll(Arrays.asList("-resource-dir", new File(kit, "ndk/lib/clang/18").getPath(),
                            "-c", u[1], "-o", tmp.getPath()));
                    // Clang reports elapsed time and peak memory to the existing build log.
                    cmd.add("-fproc-stat-report");
                    compileLimit.acquire();
                    try {
                        run(cmd, base, null, "clang " + new File(u[1]).getName());
                    } finally {
                        compileLimit.release();
                    }
                    if (!tmp.renameTo(obj)) throw new IOException("cannot write " + obj);
                    final int n = done.incrementAndGet();
                    listener.progress(n, total, n + " of " + total + " files");
                    return null;
                }));
            }
            for (Future<?> f : futures) {
                try {
                    f.get();
                } catch (java.util.concurrent.ExecutionException e) {
                    cancel();
                    final Throwable c = e.getCause();
                    if (c instanceof IOException) throw (IOException) c;
                    if (c instanceof InterruptedException) throw (InterruptedException) c;
                    throw new IOException(c);
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // --- processes -------------------------------------------------------------------------------------------------

    private String tool(String name) {
        return new File(context.getApplicationInfo().nativeLibraryDir, name).getPath();
    }

    private String kitPaths(String arg) {
        return arg.replace("@KIT@", kit.getPath());
    }

    /** Runs a tool; its output goes to the log (and the last lines into the error when it fails). */
    private void run(List<String> cmd, File cwd, String libraryPath, String what)
            throws IOException, InterruptedException {
        if (cancelled) throw new InterruptedException();
        final ProcessBuilder pb = new ProcessBuilder(cmd).directory(cwd).redirectErrorStream(true);
        final Map<String, String> env = pb.environment();
        env.put("TMPDIR", context.getCacheDir().getPath());
        env.put("HOME", base.getPath());
        env.put("DOTNET_SYSTEM_GLOBALIZATION_INVARIANT", "1");
        env.put("DOTNET_CLI_TELEMETRY_OPTOUT", "1");
        if ("translator".equals(what)) env.put("BRAWL_BUILD_DIAGNOSTICS", "1");
        if (lowMemory && "translator".equals(what)) env.put("BRAWL_LOW_MEMORY", "1");
        if (libraryPath != null) env.put("LD_LIBRARY_PATH", libraryPath);
        final Process p = pb.start();
        synchronized (running) {
            running.add(p);
        }
        final List<String> tail = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                logLine(line);
                tail.add(line);
                if (tail.size() > 12) tail.remove(0);
            }
        } finally {
            synchronized (running) {
                running.remove(p);
            }
        }
        final int code = p.waitFor();
        if (code != 0 || "translator".equals(what)) logLine(what + " exit=" + code);
        if (cancelled) throw new InterruptedException();
        if (code != 0) {
            throw new IOException(what + " failed (exit " + code + ")" + (tail.isEmpty() ? "" : ":\n" + String.join("\n", tail)));
        }
    }

    private void logStageTime() {
        if (stage > 0) logLine("[timing] step=" + stage + " ms=" + (SystemClock.elapsedRealtime() - stageStarted));
    }

    private void step(int i) throws InterruptedException {
        if (cancelled) throw new InterruptedException();
        logStageTime();
        stageStarted = SystemClock.elapsedRealtime();
        stage = i + 1;
        logLine("== " + (i + 1) + "/" + STEPS.length + " " + STEPS[i]);
        listener.step(i, STEPS.length, STEPS[i]);
    }

    private synchronized void logLine(String line) {
        listener.log(line);
        try (PrintWriter w = new PrintWriter(new FileOutputStream(log, true))) {
            w.println(line);
        } catch (IOException ignored) {
            // the log is best effort
        }
    }

    // --- files -----------------------------------------------------------------------------------------------------

    /** Unpacks an asset zip into dir unless dir already holds that version. */
    private void unpack(String asset, File dir, String stamp) throws IOException {
        final File mark = new File(dir, ".stamp");
        if (mark.isFile() && read(mark).equals(stamp)) return;
        deleteRecursively(dir);
        mkdirs(dir);
        final String root = dir.getCanonicalPath() + File.separator;
        int count = 0;
        try (ZipInputStream in = new ZipInputStream(new java.io.BufferedInputStream(context.getAssets().open(asset), 1 << 16))) {
            ZipEntry e;
            final byte[] buf = new byte[1 << 16];
            while ((e = in.getNextEntry()) != null) {
                final File f = new File(dir, e.getName());
                if (!f.getCanonicalPath().startsWith(root)) throw new IOException("bad path in " + asset);
                if (e.isDirectory()) {
                    mkdirs(f);
                    continue;
                }
                mkdirs(f.getParentFile());
                try (OutputStream out = new FileOutputStream(f)) {
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                if (++count % 200 == 0) listener.progress(0, 0, asset.substring(asset.lastIndexOf('/') + 1) + ": " + count + " files");
            }
        }
        write(mark, stamp);
    }

    private static List<String> strings(JSONObject o, String key) throws IOException {
        try {
            final JSONArray a = o.getJSONArray(key);
            final List<String> out = new ArrayList<>(a.length());
            for (int i = 0; i < a.length(); ++i) out.add(a.getString(i));
            return out;
        } catch (JSONException e) {
            throw new IOException("recipe.json: " + e.getMessage(), e);
        }
    }

    static String read(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim();
    }

    static String read(AssetManager assets, String name) throws IOException {
        try (InputStream in = assets.open(name)) {
            return new String(readAll(in), StandardCharsets.UTF_8).trim();
        }
    }

    static byte[] readAll(InputStream in) throws IOException {
        final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        final byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    static void write(File f, String text) throws IOException {
        mkdirs(f.getParentFile());
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    static void mkdirs(File dir) throws IOException {
        WiiDisc.mkdirs(dir);
    }

    public static void deleteRecursively(File f) {
        if (f.isDirectory() && !Files.isSymbolicLink(f.toPath())) {
            final File[] children = f.listFiles();
            if (children != null) for (File c : children) deleteRecursively(c);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
