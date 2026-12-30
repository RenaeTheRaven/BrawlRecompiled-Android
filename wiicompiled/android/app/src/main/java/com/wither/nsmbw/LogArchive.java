package com.wither.nsmbw;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

final class LogArchive {
    static void addLogFile(ZipOutputStream zip, File file, String name) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        try (InputStream in = new BufferedInputStream(new java.io.FileInputStream(file))) {
            byte[] buffer = new byte[16 * 1024];
            int n;
            while ((n = in.read(buffer)) >= 0) if (n > 0) zip.write(buffer, 0, n);
        }
        zip.closeEntry();
    }

    static void addLogTree(ZipOutputStream zip, File root, File current, String prefix) throws IOException {
        final File[] children = current.listFiles();
        if (children == null) return;
        // Put recent sessions ahead of older crash reports.
        java.util.Arrays.sort(children, java.util.Comparator.comparingLong(File::lastModified)
                .reversed().thenComparing(File::getName));
        for (File child : children) {
            if (child.isDirectory()) addLogTree(zip, root, child, prefix);
            else if (child.isFile()) {
                // Only share text diagnostics. Leave guest RAM snapshots on the device.
                String name = child.getName().toLowerCase(java.util.Locale.ROOT);
                if (!name.endsWith(".log") && !name.endsWith(".txt")) continue;
                String relative = root.toPath().relativize(child.toPath()).toString().replace(File.separatorChar, '/');
                addLogFile(zip, child, prefix + relative);
            }
        }
    }
}
