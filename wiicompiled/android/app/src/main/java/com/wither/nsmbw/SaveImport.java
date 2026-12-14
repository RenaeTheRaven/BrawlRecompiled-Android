package com.wither.nsmbw;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Stage one extracted Brawl title save. Never copy arbitrary NAND paths from a backup. */
final class SaveImport implements AutoCloseable {
    private final File root, target, staged;
    private final boolean pal;
    private String directory;

    SaveImport(File root, boolean pal) throws IOException {
        this.root = root;
        this.pal = pal;
        String id = pal ? "52534250" : "52534245";
        target = new File(root, "NAND/title/00010000/" + id + "/data");
        // Use the same directory permissions as a game-created save on Android shared storage.
        staged = new File(root, ".save-" + java.util.UUID.randomUUID());
        if (!staged.mkdir()) throw new IOException("Cannot stage the save.");
    }

    private static int size(String name) {
        switch (name) {
            case "autosv0.bin": case "autosv1.bin": return 50816;
            case "advsv0.bin": case "advsv1.bin": return 955744;
            case "net0.bin": case "net1.bin": return 10272;
            case "wc24pubk.mod": return 16;
            case "banner.bin": return 29344;
            case "collect.vff": return 14630912;
            default: return 0;
        }
    }

    static boolean recognized(String name) {
        return size(name.toLowerCase(Locale.ROOT)) > 0;
    }

    void add(String path, InputStream in) throws IOException {
        String lower = path.replace('\\', '/').toLowerCase(Locale.ROOT);
        int slash = lower.lastIndexOf('/');
        String dir = lower.substring(0, slash + 1);
        String name = lower.substring(slash + 1);
        int expected = size(name);
        if (expected == 0) return;
        if (in == null) throw new IOException("Cannot read " + name);
        if (dir.startsWith("/") || ("/" + dir).contains("/../")) throw new IOException("Invalid save path.");
        for (String part : dir.split("/")) {
            if (part.matches("525342[0-9a-f]{2}|rsb[a-z]01")
                    && !part.equals(pal ? "52534250" : "52534245")
                    && !part.equals(pal ? "rsbp01" : "rsbe01")) {
                throw new IOException("This save is for a different region.");
            }
        }
        if (directory != null && !directory.equals(dir)) throw new IOException("Select just one save folder.");
        directory = dir;
        File file = new File(staged, name);
        if (!file.createNewFile()) throw new IOException("Duplicate file " + name);
        try (OutputStream out = new FileOutputStream(file)) {
            byte[] buf = new byte[65536];
            int count = 0;
            for (int n; (n = in.read(buf)) != -1;) {
                count += n;
                if (count > expected) throw new IOException("Oversized " + name);
                out.write(buf, 0, n);
            }
            if (count != expected) throw new IOException("Unexpected size for " + name);
        }
    }

    void zip(InputStream input) throws IOException {
        if (input == null) throw new IOException("Cannot read this ZIP.");
        try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(input))) {
            int entries = 0;
            for (ZipEntry e; (e = zip.getNextEntry()) != null;) {
                if (++entries > 256) throw new IOException("Select a ZIP of one save folder.");
                if (e.isDirectory()) continue;
                String name = e.getName();
                if (recognized(name.substring(name.lastIndexOf('/') + 1))) {
                    add(name, zip);
                } else {
                    byte[] buf = new byte[8192];
                    int count = 0;
                    for (int n; (n = zip.read(buf)) != -1;) {
                        if ((count += n) > 1048576) throw new IOException("Unexpected file in save ZIP.");
                    }
                }
            }
        }
    }

    File install() throws IOException {
        boolean found = false;
        for (String name : new String[]{"autosv0.bin", "autosv1.bin"}) {
            File file = new File(staged, name);
            if (!file.isFile()) throw new IOException("Incomplete Brawl save. Missing " + name + ".");
            try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
                int version = in.readInt(), length = in.readInt();
                if (version == 0 && length == 0) continue; // unused slot
                if (version != (pal ? 21 : 20) || length != 0xc660) {
                    throw new IOException("Unsupported save or wrong region. Check " + name + ".");
                }
                found = true;
            }
        }
        if (!found) throw new IOException("Select the extracted Brawl data folder containing autosv0.bin and autosv1.bin.");
        Files.createDirectories(target.getParentFile().toPath());
        File backup = null;
        if (target.exists()) {
            File backups = new File(root, "Save backups");
            Files.createDirectories(backups.toPath());
            backup = new File(backups, (pal ? "RSBP01-" : "RSBE01-") + System.currentTimeMillis());
            if (backup.exists() || !target.renameTo(backup)) throw new IOException("Could not back up the current save.");
        }
        if (!staged.renameTo(target)) {
            if (backup != null && !backup.renameTo(target)) throw new IOException("Restore your previous save from " + backup);
            throw new IOException("Could not install the save.");
        }
        return backup;
    }

    @Override public void close() {
        File[] files = staged.listFiles();
        if (files != null) for (File file : files) file.delete();
        staged.delete();
    }
}
