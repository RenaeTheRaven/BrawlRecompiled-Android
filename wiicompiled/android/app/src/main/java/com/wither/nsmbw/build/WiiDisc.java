package com.wither.nsmbw.build;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.List;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * A Wii disc image (.wbfs, or a plain .iso), and the extraction of its game partition into the folder layout Dolphin's
 * "Extract Entire Disc" makes (sys/ and files/). The Java twin of tools/extract_wbfs.py. Plain Java: no Android.
 */
public final class WiiDisc {
    /** Random access to the image's bytes: one file, or the parts of a split .wbfs one after another. */
    public interface Source {
        /** Reads up to len bytes at off; returns how many (0 at the end). */
        int read(long off, byte[] buf, int pos, int len) throws IOException;
        long size() throws IOException;
    }

    public interface Progress {
        /** done/total in bytes; false to stop. */
        boolean update(long done, long total, String what);
    }

    private static final byte[] COMMON_KEY = hex("EBE42A225E8593E448D9C5457381AAF7");  // retail Wii common key 0
    private static final int WII_MAGIC = 0x5D1C9EA3;

    private final Source src;
    private final boolean wbfs;
    private int blockSize;
    private int[] wlba;
    private long holes;

    public WiiDisc(Source src) throws IOException {
        this.src = src;
        final byte[] h = new byte[512];
        readFully(src, 0, h, 0, h.length);
        if (h[0] == 'W' && h[1] == 'B' && h[2] == 'F' && h[3] == 'S') {
            wbfs = true;
            final int hdSector = 1 << (h[8] & 0xFF);
            blockSize = 1 << (h[9] & 0xFF);
            final int n = (int) ((143432L * 2 * 0x8000) / blockSize);  // the table covers a dual-layer disc
            final byte[] table = new byte[0x100 + n * 2];
            readFully(src, hdSector, table, 0, table.length);
            wlba = new int[n];
            for (int i = 0; i < n; ++i) wlba[i] = ((table[0x100 + 2 * i] & 0xFF) << 8) | (table[0x101 + 2 * i] & 0xFF);
        } else {
            wbfs = false;
            if (u32(h, 0x18) != WII_MAGIC) throw new IOException("this is not a Wii disc image (.wbfs or .iso)");
        }
    }

    /** The 6-character game ID, without decrypting anything. */
    public String gameId() throws IOException {
        return new String(read(0, 6), StandardCharsets.US_ASCII);
    }

    /** The disc revision (byte 7 of the disc header). */
    public int revision() throws IOException {
        return read(7, 1)[0] & 0xFF;
    }

    /** Reads disc bytes (unencrypted disc offsets). */
    byte[] read(long off, int n) throws IOException {
        final byte[] out = new byte[n];
        int at = 0;
        while (n > 0) {
            if (wbfs) {
                final long i = off / blockSize;
                final int o = (int) (off % blockSize);
                final int c = Math.min(n, blockSize - o);
                final int w = i < wlba.length ? wlba[(int) i] : 0;
                if (w != 0) {
                    final long fileOff = (long) w * blockSize + o;
                    if (readFully(src, fileOff, out, at, c) < c) {
                        throw new IOException("the image ends early: if it is split (.wbfs + .wbf1...), pick all of its parts");
                    }
                } else {
                    ++holes;  // a block the image does not store (scrubbed): zeros
                }
                off += c; at += c; n -= c;
            } else {
                final int got = readFully(src, off, out, at, n);
                if (got < n) ++holes;
                return out;
            }
        }
        return out;
    }

    /** The decrypted game (data) partition. */
    public final class Partition {
        private final Cipher aes;
        private final SecretKeySpec key;
        private final long base;
        private long cluster = -1;
        private final byte[] plain = new byte[0x7C00];

        Partition(long off) throws IOException {
            final byte[] t = WiiDisc.this.read(off, 0x2C0);
            if (t[0x1F1] != 0) throw new IOException("only discs encrypted with the retail common key are supported");
            try {
                aes = Cipher.getInstance("AES/CBC/NoPadding");
                final byte[] iv = new byte[16];
                System.arraycopy(t, 0x1DC, iv, 0, 8);
                final byte[] titleKey = new byte[16];
                System.arraycopy(t, 0x1BF, titleKey, 0, 16);
                aes.init(Cipher.DECRYPT_MODE, new SecretKeySpec(COMMON_KEY, "AES"), new IvParameterSpec(iv));
                key = new SecretKeySpec(aes.doFinal(titleKey), "AES");
            } catch (GeneralSecurityException e) {
                throw new IOException("AES is unavailable: " + e, e);
            }
            base = off + ((long) u32(t, 0x2B8) << 2);
        }

        /** Reads n bytes at off in decrypted-data space. */
        public byte[] read(long off, int n) throws IOException {
            final byte[] out = new byte[n];
            read(off, out, 0, n);
            return out;
        }

        void read(long off, byte[] out, int at, int n) throws IOException {
            while (n > 0) {
                final long ci = off / 0x7C00;
                final int o = (int) (off % 0x7C00);
                if (ci != cluster) {
                    final byte[] raw = WiiDisc.this.read(base + ci * 0x8000, 0x8000);
                    try {
                        final byte[] iv = new byte[16];
                        System.arraycopy(raw, 0x3D0, iv, 0, 16);
                        aes.init(Cipher.DECRYPT_MODE, key, new IvParameterSpec(iv));
                        aes.doFinal(raw, 0x400, 0x7C00, plain, 0);
                    } catch (GeneralSecurityException e) {
                        throw new IOException("decryption failed: " + e, e);
                    }
                    cluster = ci;
                }
                final int c = Math.min(n, 0x7C00 - o);
                System.arraycopy(plain, o, out, at, c);
                off += c; at += c; n -= c;
            }
        }
    }

    public Partition gamePartition() throws IOException {
        for (int g = 0; g < 4; ++g) {
            final byte[] e = read(0x40000 + g * 8L, 8);
            final long count = u32(e, 0) & 0xFFFFFFFFL, table = (u32(e, 4) & 0xFFFFFFFFL) << 2;
            for (int i = 0; i < count; ++i) {
                final byte[] p = read(table + i * 8L, 8);
                if (u32(p, 4) == 0) return new Partition((u32(p, 0) & 0xFFFFFFFFL) << 2);
            }
        }
        throw new IOException("the disc has no game partition");
    }

    /** One file of the game partition's file system. */
    public static final class Entry {
        public final String path;
        public final long offset, size;
        Entry(String path, long offset, long size) { this.path = path; this.offset = offset; this.size = size; }
    }

    /** Extracts the game partition into dst (sys/ and files/). Returns the number of files written. */
    public int extract(File dst, Progress progress) throws IOException {
        final Partition p = gamePartition();
        final byte[] boot = p.read(0, 0x440);
        if (!new String(boot, 0, 6, StandardCharsets.US_ASCII).equals(gameId()) || u32(boot, 0x18) != WII_MAGIC) {
            throw new IOException("the game partition did not decrypt (bad image?)");
        }
        final long dolOff = (u32(boot, 0x420) & 0xFFFFFFFFL) << 2;
        final long fstOff = (u32(boot, 0x424) & 0xFFFFFFFFL) << 2;
        final int fstSize = (int) ((u32(boot, 0x428) & 0xFFFFFFFFL) << 2);

        final byte[] hdr = p.read(dolOff, 0x100);
        long dolSize = 0;
        for (int i = 0; i < 18; ++i) {
            final long sz = u32(hdr, 0x90 + 4 * i) & 0xFFFFFFFFL;
            if (sz != 0) dolSize = Math.max(dolSize, (u32(hdr, 4 * i) & 0xFFFFFFFFL) + sz);
        }
        final byte[] apl = p.read(0x2440, 0x20);
        write(new File(dst, "sys/boot.bin"), boot);
        write(new File(dst, "sys/bi2.bin"), p.read(0x440, 0x2000));
        write(new File(dst, "sys/apploader.img"), p.read(0x2440, 0x20 + u32(apl, 0x14) + u32(apl, 0x18)));
        final byte[] fst = p.read(fstOff, fstSize);
        write(new File(dst, "sys/fst.bin"), fst);

        final List<Entry> files = new ArrayList<>();
        files.add(new Entry("sys/main.dol", dolOff, dolSize));
        final int n = u32(fst, 8);
        walk(fst, n, 1, n, "files/", files);
        long total = 0;
        for (Entry e : files) total += e.size;
        long done = 0;
        final byte[] buf = new byte[0x100000];
        for (Entry e : files) {
            final File out = new File(dst, e.path);
            mkdirs(out.getParentFile());
            try (OutputStream os = new FileOutputStream(out)) {
                for (long o = 0; o < e.size; o += buf.length) {
                    final int c = (int) Math.min(buf.length, e.size - o);
                    p.read(e.offset + o, buf, 0, c);
                    os.write(buf, 0, c);
                    done += c;
                    if (progress != null && !progress.update(done, total, e.path)) throw new IOException("cancelled");
                }
            }
        }
        return files.size();
    }

    private static void walk(byte[] fst, int n, int i, int end, String path, List<Entry> out) {
        while (i < end) {
            final long a = u32(fst, i * 12 + 4) & 0xFFFFFFFFL;
            final long b = u32(fst, i * 12 + 8) & 0xFFFFFFFFL;
            final String name = fstName(fst, n, i);
            if (fst[i * 12] != 0) {
                walk(fst, n, i + 1, (int) b, path + name + "/", out);
                i = (int) b;
            } else {
                out.add(new Entry(path + name, a << 2, b));
                ++i;
            }
        }
    }

    private static String fstName(byte[] fst, int n, int i) {
        final int names = n * 12;
        final int o = ((fst[i * 12 + 1] & 0xFF) << 16) | ((fst[i * 12 + 2] & 0xFF) << 8) | (fst[i * 12 + 3] & 0xFF);
        int e = names + o;
        while (fst[e] != 0) ++e;
        return new String(fst, names + o, e - names - o, StandardCharsets.UTF_8);
    }

    public long holes() { return holes; }

    /** The parts of a split image (or one file) as one Source. */
    public static Source files(java.util.List<java.nio.channels.FileChannel> parts) throws IOException {
        final long[] starts = new long[parts.size() + 1];
        for (int i = 0; i < parts.size(); ++i) starts[i + 1] = starts[i] + parts.get(i).size();
        return new Source() {
            @Override public int read(long off, byte[] buf, int pos, int len) throws IOException {
                for (int i = 0; i < parts.size(); ++i) {
                    if (off >= starts[i] && off < starts[i + 1]) {
                        final int n = (int) Math.min(len, starts[i + 1] - off);
                        final int got = parts.get(i).read(java.nio.ByteBuffer.wrap(buf, pos, n), off - starts[i]);
                        return Math.max(got, 0);
                    }
                }
                return 0;
            }
            @Override public long size() { return starts[parts.size()]; }
        };
    }

    /** Test entry: WiiDisc <out dir> <image> [more parts]. */
    public static void main(String[] args) throws IOException {
        final java.util.List<java.nio.channels.FileChannel> parts = new java.util.ArrayList<>();
        for (int i = 1; i < args.length; ++i) parts.add(java.nio.channels.FileChannel.open(new File(args[i]).toPath()));
        final WiiDisc disc = new WiiDisc(files(parts));
        System.out.println(disc.gameId() + " rev " + disc.revision());
        final int n = disc.extract(new File(args[0]), null);
        System.out.println(n + " files, holes " + disc.holes());
    }

    // --- helpers ---------------------------------------------------------------------------------------------------

    static int readFully(Source s, long off, byte[] buf, int pos, int len) throws IOException {
        int total = 0;
        while (total < len) {
            final int got = s.read(off + total, buf, pos + total, len - total);
            if (got <= 0) break;
            total += got;
        }
        return total;
    }

    static int u32(byte[] b, int o) {
        return ((b[o] & 0xFF) << 24) | ((b[o + 1] & 0xFF) << 16) | ((b[o + 2] & 0xFF) << 8) | (b[o + 3] & 0xFF);
    }

    static byte[] hex(String s) {
        final byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; ++i) out[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return out;
    }

    static void mkdirs(File dir) throws IOException {
        if (dir != null && !dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException("cannot create " + dir);
        }
    }

    static void write(File file, byte[] data) throws IOException {
        mkdirs(file.getParentFile());
        try (OutputStream os = new FileOutputStream(file)) {
            os.write(data);
        }
    }
}
