package com.wither.nsmbw;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.function.IntConsumer;

/** Read-only FAT16/32 SD image. Only the selected build is written to the empty staging directory. */
final class RawMod {
    private final FileChannel image;
    private final long length;
    private long fat, root, data;
    private int rootBytes, clusterBytes, clusters, width, rootCluster;
    private final BitSet used = new BitSet();
    private final byte[] table = new byte[512];
    private long tableOffset = -1;
    private int entries, files;

    private static int u16(byte[] b, int i) {
        return (b[i] & 255) | ((b[i + 1] & 255) << 8);
    }

    private static long u32(byte[] b, int i) {
        return u16(b, i) | ((long) u16(b, i + 2) << 16);
    }

    private void read(long offset, byte[] bytes) throws IOException {
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        while (buffer.hasRemaining()) {
            if (image.read(buffer, offset + buffer.position()) <= 0) throw new IOException("Truncated SD image");
        }
    }

    RawMod(FileChannel image) throws IOException {
        this.image = image;
        length = image.size();
        byte[] sector = new byte[512];
        read(0, sector);
        if (volume(0, length, sector)) return;
        // Dolphin images may contain a bare volume or a primary MBR partition.
        if (u16(sector, 510) == 0xaa55) {
            for (int p = 446; p < 510; p += 16) {
                long start = u32(sector, p + 8) * 512, size = u32(sector, p + 12) * 512;
                if (start == 0 || size < 512 || start + size > length) continue;
                byte[] boot = new byte[512];
                read(start, boot);
                if (volume(start, size, boot)) return;
            }
        }
        throw new IOException("Choose a FAT16 or FAT32 Wii SD card image (.raw).");
    }

    private boolean volume(long start, long size, byte[] b) {
        int sector = u16(b, 11), perCluster = b[13] & 255, reserved = u16(b, 14), copies = b[16];
        if (u16(b, 510) != 0xaa55 || sector < 512 || sector > 4096 || Integer.bitCount(sector) != 1
                || Integer.bitCount(perCluster) != 1 || reserved == 0 || copies < 1 || copies > 2) return false;
        long sectors = u16(b, 19) != 0 ? u16(b, 19) : u32(b, 32);
        long fatSize = (u16(b, 22) != 0 ? u16(b, 22) : u32(b, 36)) * sector;
        fat = start + (long) reserved * sector;
        root = fat + copies * fatSize;
        rootBytes = u16(b, 17) * 32;
        data = root + rootBytes;
        clusterBytes = sector * perCluster;
        long count = (start + sectors * sector - data) / clusterBytes;
        if (sectors * sector > size || count < 4085 || count > 0x0fffffee || rootBytes % sector != 0) return false;
        clusters = (int) count;
        width = clusters < 65525 ? 2 : 4;
        if ((clusters + 2L) * width > fatSize) return false;
        rootCluster = width == 2 ? 0 : (int) u32(b, 44);
        return width == 2 ? rootBytes > 0 && u16(b, 22) != 0
                : rootBytes == 0 && u16(b, 22) == 0 && rootCluster >= 2 && rootCluster <= clusters + 1;
    }

    private int next(int cluster) throws IOException {
        long pos = fat + (long) cluster * width;
        if (tableOffset != (pos & ~511L)) {
            tableOffset = pos & ~511L;
            read(tableOffset, table);
        }
        int i = (int) (pos & 511);
        int value = width == 2 ? u16(table, i) : (int) u32(table, i) & 0x0fffffff;
        if (value >= (width == 2 ? 0xfff8 : 0x0ffffff8)) return -1;
        if (value < 2) throw new IOException("Broken FAT chain");
        return value;
    }

    private void block(int cluster, byte[] bytes) throws IOException {
        if (cluster < 2 || cluster > clusters + 1 || used.get(cluster)) throw new IOException("Invalid or repeated FAT cluster");
        used.set(cluster);
        read(data + (long) (cluster - 2) * clusterBytes, bytes);
    }

    private static final class Entry {
        String name;
        int cluster, depth;
        long size;
        boolean directory;
        List<Entry> children;
    }

    private static final int[] LONG_CHARS = {1,3,5,7,9,14,16,18,20,22,24,28,30};

    private List<Entry> list(Entry dir) throws IOException {
        if (dir.children != null) return dir.children;
        List<Entry> result = dir.children = new ArrayList<>();
        int c = dir.cluster;
        boolean fixed = dir.depth == 0 && width == 2;
        byte[] b = new byte[fixed ? rootBytes : clusterBytes];
        char[] longName = new char[260];
        int expected = -1, checksum = -1;
        do {
            if (fixed) read(root, b);
            else block(c, b);
            for (int i = 0; i < b.length; i += 32) {
                int first = b[i] & 255, attr = b[i + 11] & 255;
                if (first == 0) return result;
                if (first == 229) { expected = -1; continue; }
                if (attr == 15) {
                    int seq = first & 63;
                    if ((first & 64) != 0) {
                        expected = seq;
                        checksum = b[i + 13];
                        java.util.Arrays.fill(longName, (char) 0);
                    }
                    if (seq < 1 || seq > 20 || expected != seq || checksum != b[i + 13])
                        throw new IOException("Invalid FAT long name");
                    for (int j = 0; j < 13; j++) longName[(seq - 1) * 13 + j] = (char) u16(b, i + LONG_CHARS[j]);
                    expected--;
                    continue;
                }
                if ((attr & 8) != 0) { expected = -1; continue; }
                if (++entries > 250000 || dir.depth > 64) throw new IOException("SD image directory limit exceeded");
                Entry e = new Entry();
                if (expected == 0) {
                    int sum = 0;
                    for (int j = 0; j < 11; j++) sum = (((sum & 1) << 7) + (sum >> 1) + b[i + j]) & 255;
                    if ((byte) sum != checksum) throw new IOException("Invalid FAT filename checksum");
                    int n = 0;
                    while (n < longName.length && longName[n] != 0) n++;
                    e.name = new String(longName, 0, n);
                } else {
                    if (first == '.') continue;
                    String base = new String(b, i, 8, "ISO-8859-1").trim();
                    String ext = new String(b, i + 8, 3, "ISO-8859-1").trim();
                    if ((b[i + 12] & 8) != 0) base = base.toLowerCase(java.util.Locale.ROOT);
                    if ((b[i + 12] & 16) != 0) ext = ext.toLowerCase(java.util.Locale.ROOT);
                    e.name = ext.isEmpty() ? base : base + "." + ext;
                }
                expected = -1;
                if (e.name.isEmpty() || e.name.equals(".") || e.name.equals("..") || e.name.contains("/")
                        || e.name.contains("\\") || e.name.indexOf(0) >= 0) throw new IOException("Unsafe SD image path");
                e.directory = (attr & 16) != 0;
                e.depth = dir.depth + 1;
                e.cluster = u16(b, i + 26);
                if (width == 4) e.cluster |= (u16(b, i + 20) & 4095) << 16;
                e.size = u32(b, i + 28);
                result.add(e);
            }
            if (fixed) break;
            c = next(c);
        } while (c != -1);
        return result;
    }

    String extract(File staging, String codes, IntConsumer progress) throws IOException {
        Entry top = new Entry();
        top.cluster = rootCluster;
        ModLayout<Entry> layout = ModLayout.find(top, codes, this::list, e -> e.name, e -> e.directory);
        if (layout == null) throw new IOException("No Wii mod found in this image (missing " + codes + ").");
        byte[] buffer = new byte[clusterBytes];
        copy(layout.assets, staging, buffer, progress);
        if (layout.externalCodes != null)
            copyFile(layout.externalCodes, new File(staging, codes), buffer, progress);
        if (layout.externalConfig != null) {
            File config = new File(staging, "gc.txt");
            if (layout.externalCodes == null) {
                java.nio.file.Files.copy(new File(staging, layout.externalConfig.name).toPath(), config.toPath());
            } else {
                copyFile(layout.externalConfig, config, buffer, progress);
            }
        }
        return layout.assets.name;
    }

    private void copy(Entry dir, File folder, byte[] buffer, IntConsumer progress) throws IOException {
        for (Entry e : list(dir)) {
            File target = new File(folder, e.name);
            if (e.directory) {
                if (!target.mkdir()) throw new IOException("Cannot create " + target);
                copy(e, target, buffer, progress);
            } else {
                copyFile(e, target, buffer, progress);
            }
        }
    }

    private void copyFile(Entry e, File target, byte[] buffer, IntConsumer progress) throws IOException {
        if (!target.createNewFile()) throw new IOException("Duplicate SD filename " + e.name);
        try (FileOutputStream out = new FileOutputStream(target)) {
            int c = e.cluster;
            long left = e.size;
            while (left > 0) {
                block(c, buffer);
                int n = (int) Math.min(left, buffer.length);
                out.write(buffer, 0, n);
                left -= n;
                if (left > 0) c = next(c);
            }
        }
        progress.accept(++files);
    }
}
