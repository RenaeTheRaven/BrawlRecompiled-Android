package com.wither.nsmbw;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;

/** Resolve both self-contained builds and the Wii codes/ + PROJECTM/pf layout. */
final class ModLayout<T> {
    interface Children<T> { List<T> list(T directory) throws IOException; }

    final T assets;
    final T externalCodes;
    final T externalConfig;

    private ModLayout(T assets, T codes, T config) {
        this.assets = assets;
        externalCodes = codes;
        externalConfig = config;
    }

    static <T> ModLayout<T> find(T root, String codes, Children<T> children,
                                  Function<T, String> name, Predicate<T> directory) throws IOException {
        List<T> level = new ArrayList<>();
        level.add(root);
        ModLayout<T> fallback = null;
        for (int depth = 0; depth < 5 && !level.isEmpty(); depth++) {
            List<T> next = new ArrayList<>();
            for (T dir : level) {
                T codeDir = null, project = null, config = null, gameConfig = null, gct = null;
                boolean pf = false;
                for (T item : children.list(dir)) {
                    String n = name.apply(item);
                    if (directory.test(item)) {
                        if (!n.equals("__MACOSX")) next.add(item);
                        if (n.equalsIgnoreCase("codes")) codeDir = item;
                        if (n.equalsIgnoreCase("projectm")) project = item;
                        if (n.equalsIgnoreCase("pf")) pf = true;
                    } else if (n.equalsIgnoreCase(codes)) gct = item;
                    else if (n.equalsIgnoreCase("gc.txt")) config = item;
                    else if (n.equalsIgnoreCase("gameconfig.txt")) gameConfig = item;
                }
                if (gct != null) {
                    ModLayout<T> direct = new ModLayout<>(dir, null, config == null ? gameConfig : null);
                    if (pf || config != null || gameConfig != null) return direct;
                    if (fallback == null) fallback = direct;
                }
                if (codeDir == null || project == null) continue;
                T external = null;
                for (T item : children.list(codeDir)) {
                    if (!directory.test(item) && name.apply(item).equalsIgnoreCase(codes)) external = item;
                }
                if (external == null) continue;
                boolean hasPf = false, ownCodes = false, ownConfig = false;
                for (T item : children.list(project)) {
                    String n = name.apply(item);
                    if (directory.test(item)) hasPf |= n.equalsIgnoreCase("pf");
                    else {
                        ownCodes |= n.equalsIgnoreCase(codes);
                        ownConfig |= n.equalsIgnoreCase("gc.txt");
                    }
                }
                if (!hasPf || ownCodes) continue;
                T source = config != null ? config : gameConfig;
                if (!ownConfig && source == null)
                    throw new IOException("Missing gameconfig.txt beside codes and PROJECTM. Select the complete SD card.");
                return new ModLayout<>(project, external, ownConfig ? null : source);
            }
            if (fallback != null) return fallback;
            level = next;
        }
        return null;
    }

    /** ZIP contents are already in private staging. Add the runtime's two sidecar files there. */
    static File prepareZip(File root, String codes) throws IOException {
        ModLayout<File> layout = find(root, codes, dir -> {
            File[] files = dir.listFiles();
            if (files == null) throw new IOException("Cannot read extracted mod folder");
            Arrays.sort(files);
            return Arrays.asList(files);
        }, File::getName, File::isDirectory);
        if (layout == null) return null;
        if (layout.externalCodes != null)
            java.nio.file.Files.copy(layout.externalCodes.toPath(), new File(layout.assets, codes).toPath());
        if (layout.externalConfig != null)
            java.nio.file.Files.copy(layout.externalConfig.toPath(), new File(layout.assets, "gc.txt").toPath());
        return layout.assets;
    }
}
