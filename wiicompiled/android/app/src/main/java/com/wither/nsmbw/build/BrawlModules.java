package com.wither.nsmbw.build;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The binary half of projects/brawl/tools/build_modules.py (with prelink_rels.py's linker), for the on-device
 * builder: every .rel module pre-linked at its home as one synthetic REL (brawl_modules.rel), and main.dol plus the
 * resident modules and the Gecko code handler as main_translate.dol. The text outputs of that script (function maps,
 * module layout) are the same for every copy of the game and ship with the source.
 *
 * A port, byte for byte: the translator checks main_translate.dol against the SHA-256 in recomp.yml. Python's
 * bytearray slice assignment is reproduced by {@link Buf} so out-of-range writes behave the same. Plain Java.
 */
public final class BrawlModules {
    static final long HOME_BASE = 0x94000000L;
    static final long FIRST_HOME = 0x94004000L;
    static final long HOME_LIMIT = 0x97C00000L;
    static final Map<String, long[]> RESIDENT = new LinkedHashMap<>();
    private static final Map<String, long[]> PAL = new LinkedHashMap<>();
    static {
        RESIDENT.put("sora_menu_name", new long[] {0x80673FA0L, 0x80680AA0L});
        RESIDENT.put("sora_menu_sel_char_access", new long[] {0x80680C40L, 0x80682720L});
        RESIDENT.put("sora_menu_sel_char", new long[] {0x80682800L, 0x806A3960L});
        RESIDENT.put("sora_menu_rule", new long[] {0x806A3A60L, 0x806B07E0L});
        RESIDENT.put("sora_menu_sel_stage", new long[] {0x806B08C0L, 0x806BB380L});
        RESIDENT.put("sora_scene", new long[] {0x806BB480L, 0x80708C40L});
        RESIDENT.put("sora_melee", new long[] {0x8070A940L, 0x80B84DC0L});
        PAL.put("sora_menu_name", new long[] {0x80675da0L, 0x8067ff60L});
        PAL.put("sora_menu_sel_char_access", new long[] {0x80680100L, 0x80681be0L});
        PAL.put("sora_menu_sel_char", new long[] {0x80681cc0L, 0x806a2f40L});
        PAL.put("sora_menu_rule", new long[] {0x806a3040L, 0x806afea0L});
        PAL.put("sora_menu_sel_stage", new long[] {0x806aff80L, 0x806baa00L});
        PAL.put("sora_scene", new long[] {0x806bab00L, 0x8070b900L});
        PAL.put("sora_melee", new long[] {0x8070d600L, 0x80b88b00L});
    }
    static final long CODE_HANDLER = 0x80001800L;

    private BrawlModules() {}

    /** A growable byte array with Python bytearray slice semantics. */
    static final class Buf {
        byte[] a;
        Buf(int n) { a = new byte[n]; }
        Buf(byte[] data) { a = data; }
        int len() { return a.length; }

        byte[] get(long start, long end) {
            final int s = (int) Math.max(0, Math.min(start, a.length));
            final int e = (int) Math.max(s, Math.min(end, a.length));
            return Arrays.copyOfRange(a, s, e);
        }

        void set(long start, long end, byte[] data) {
            final int s = (int) Math.max(0, Math.min(start, a.length));
            final int e = (int) Math.max(s, Math.min(end, a.length));
            if (e - s == data.length) {
                System.arraycopy(data, 0, a, s, data.length);
                return;
            }
            final byte[] n = new byte[a.length - (e - s) + data.length];
            System.arraycopy(a, 0, n, 0, s);
            System.arraycopy(data, 0, n, s, data.length);
            System.arraycopy(a, e, n, s + data.length, a.length - e);
            a = n;
        }

        void append(byte[] data) { set(a.length, a.length, data); }
    }

    static long be32(byte[] b, long o) {
        final int i = (int) o;
        return ((b[i] & 0xFFL) << 24) | ((b[i + 1] & 0xFFL) << 16) | ((b[i + 2] & 0xFFL) << 8) | (b[i + 3] & 0xFFL);
    }

    static int be16(byte[] b, long o) {
        final int i = (int) o;
        return ((b[i] & 0xFF) << 8) | (b[i + 1] & 0xFF);
    }

    static byte[] p32(long v) {
        return new byte[] {(byte) (v >>> 24), (byte) (v >>> 16), (byte) (v >>> 8), (byte) v};
    }

    static long align(long v) { return (v + 0x1F) & ~0x1FL; }

    static final class Rel {
        final String name;
        final byte[] raw;
        final long id, nsec, secoff, ver, bssSize, relOff, impOff, impSize;
        final int prologSec, epilogSec;
        final long prolog, epilog;
        final long[][] secs;  // {offset, exec, size}
        final int bssIndex;
        long image, bss;
        Long veneerBase;
        final LinkedHashMap<Long, Long> veneers = new LinkedHashMap<>();

        Rel(File path) throws IOException {
            final String file = path.getName();
            name = file.substring(0, file.length() - 4);
            raw = Files.readAllBytes(path.toPath());
            id = be32(raw, 0); nsec = be32(raw, 12); secoff = be32(raw, 16); ver = be32(raw, 28);
            bssSize = be32(raw, 32); relOff = be32(raw, 36); impOff = be32(raw, 40); impSize = be32(raw, 44);
            prologSec = raw[48] & 0xFF; epilogSec = raw[49] & 0xFF;
            prolog = be32(raw, 52); epilog = be32(raw, 56);
            secs = new long[(int) nsec][];
            int bi = 0;
            for (int i = 0; i < nsec; ++i) {
                final long o = be32(raw, secoff + 8L * i), s = be32(raw, secoff + 8L * i + 4);
                secs[i] = new long[] {o & ~1L, o & 1L, s};
                if (bi == 0 && i != 0 && (o & ~1L) == 0 && s != 0) bi = i;
            }
            bssIndex = bi;
        }

        void place(long image, long bss, Long veneers) {
            this.image = image; this.bss = bss; this.veneerBase = veneers; this.veneers.clear();
        }

        List<Long> farCallTargets() {
            final java.util.TreeSet<Long> out = new java.util.TreeSet<>();
            for (long k = 0; k < impSize / 8; ++k) {
                final long impMod = be32(raw, impOff + 8 * k);
                long c = be32(raw, impOff + 8 * k + 4);
                while (impMod == 0) {
                    final int typ = raw[(int) c + 2] & 0xFF;
                    final long add = be32(raw, c + 4);
                    c += 8;
                    if (typ == 203) break;
                    if (typ == 10) out.add(add);
                }
            }
            return new ArrayList<>(out);
        }

        long veneer(long target) throws IOException {
            Long at = veneers.get(target);
            if (at == null) {
                if (veneerBase == null) throw new IOException(name + ": no veneer area for 0x" + Long.toHexString(target));
                at = veneerBase + 16L * veneers.size();
                veneers.put(target, at);
            }
            return at;
        }

        long secAddr(int i) { return i == bssIndex ? bss : image + secs[i][0]; }

        long end() {
            final long v = veneerBase != null && veneerBase != 0 ? veneerBase + 16L * farCallTargets().size() : 0;
            return Math.max(image + raw.length, Math.max(bss + bssSize, v));
        }

        long fixSize() { return ver >= 3 ? be32(raw, 0x48) : raw.length; }
    }

    static int rel24Imports(Rel m, Set<Long> fromIds) {
        int count = 0;
        for (long k = 0; k < m.impSize / 8; ++k) {
            final long impMod = be32(m.raw, m.impOff + 8 * k);
            long c = be32(m.raw, m.impOff + 8 * k + 4);
            while (fromIds.contains(impMod)) {
                final int typ = m.raw[(int) c + 2] & 0xFF;
                c += 8;
                if (typ == 203) break;
                if (typ == 10) ++count;
            }
        }
        return count;
    }

    /** prelink_rels.link: each module's memory image right after OSLink, as {base, image}. */
    static Map<String, Object[]> link(Map<Long, Rel> mods) throws IOException {
        final Map<String, Object[]> out = new LinkedHashMap<>();
        for (Rel m : mods.values()) {
            final long base = Math.min(m.image, m.bss);
            final Buf mem = new Buf((int) (m.end() - base));
            mem.set(m.image - base, m.image - base + m.raw.length, m.raw);
            for (long k = 0; k < m.impSize / 8; ++k) {
                final long impMod = be32(m.raw, m.impOff + 8 * k);
                final long ro = be32(m.raw, m.impOff + 8 * k + 4);
                final Rel src = impMod != 0 ? mods.get(impMod) : null;
                if (impMod != 0 && src == null) continue;  // a module outside the layout: left unrelocated
                long c = ro, cur = 0;
                while (true) {
                    final int delta = be16(m.raw, c);
                    final int typ = m.raw[(int) c + 2] & 0xFF;
                    final int ssec = m.raw[(int) c + 3] & 0xFF;
                    final long add = be32(m.raw, c + 4);
                    c += 8;
                    if (typ == 203) break;
                    if (typ == 202) { cur = m.secAddr(ssec); continue; }
                    cur += delta;
                    if (typ == 0 || typ == 201) continue;
                    long tgt = (impMod == 0 ? add : src.secAddr(ssec) + add) & 0xFFFFFFFFL;
                    final long d = cur;
                    final long o = d - base;
                    switch (typ) {
                        case 1: mem.set(o, o + 4, p32(tgt)); break;
                        case 2: mem.set(o, o + 4, p32((rd32(mem, o) & ~0x03FFFFFCL) | (tgt & 0x03FFFFFCL))); break;
                        case 3: case 4: mem.set(o, o + 2, p16(tgt)); break;
                        case 5: mem.set(o, o + 2, p16(tgt >> 16)); break;
                        case 6: mem.set(o, o + 2, p16((tgt >> 16) + ((tgt & 0x8000) != 0 ? 1 : 0))); break;
                        case 7: case 8: case 9:
                            mem.set(o, o + 4, p32((rd32(mem, o) & ~0xFFFCL) | (tgt & 0xFFFCL))); break;
                        case 10:
                            if (!(-0x2000000L <= tgt - d && tgt - d < 0x2000000L)) tgt = m.veneer(tgt);
                            mem.set(o, o + 4, p32((rd32(mem, o) & ~0x03FFFFFCL) | ((tgt - d) & 0x03FFFFFCL)));
                            break;
                        case 11: case 12: case 13:
                            if (!(-0x8000L <= tgt - d && tgt - d < 0x8000L)) {
                                throw new IOException(m.name + ": rel14 cannot reach its target");
                            }
                            mem.set(o, o + 4, p32((rd32(mem, o) & ~0xFFFCL) | ((tgt - d) & 0xFFFCL)));
                            break;
                        default:
                            throw new IOException(m.name + ": unhandled relocation type " + typ);
                    }
                }
            }
            for (Map.Entry<Long, Long> v : m.veneers.entrySet()) {
                final long tgt = v.getKey(), at = v.getValue();
                final long lo = tgt & 0xFFFF;
                final long ha = ((tgt >> 16) + ((lo & 0x8000) != 0 ? 1 : 0)) & 0xFFFF;
                final long[] words = {0x3D800000L | ha, 0x398C0000L | lo, 0x7D8903A6L, 0x4E800420L};
                for (int i = 0; i < 4; ++i) mem.set(at + 4L * i - base, at + 4L * i - base + 4, p32(words[i]));
            }
            out.put(m.name, new Object[] {base, mem});
        }
        return out;
    }

    static long rd32(Buf mem, long o) throws IOException {
        final byte[] b = mem.get(o, o + 4);
        if (b.length != 4) throw new IOException("relocation outside the module");
        return be32(b, 0);
    }

    static byte[] p16(long v) { return new byte[] {(byte) (v >>> 8), (byte) v}; }

    /**
     * Writes brawl_modules.rel and main_translate.dol (into outDir) from the disc's files/module folder, its
     * sys/main.dol, and the Gecko code handler (projects/brawl/gecko/codehandler.bin).
     */
    public static void build(File moduleDir, File mainDol, File codeHandler, File outDir) throws IOException {
        build(moduleDir, mainDol, codeHandler, outDir, false);
    }

    public static void build(File moduleDir, File mainDol, File codeHandler, File outDir, boolean pal) throws IOException {
        final Map<String, long[]> resident = pal ? PAL : RESIDENT;
        final long veneerStart = resident.get("sora_melee")[1];
        final File[] files = moduleDir.listFiles((d, n) -> n.endsWith(".rel"));
        if (files == null || files.length == 0) throw new IOException("no modules in " + moduleDir);
        final List<Rel> mods = new ArrayList<>();
        for (File f : files) mods.add(new Rel(f));
        mods.sort((a, b) -> Long.compare(a.id, b.id));
        final Set<Long> ids = new HashSet<>();
        final Set<Long> residentIds = new HashSet<>(), onDemandIds = new HashSet<>();
        for (Rel m : mods) {
            if (!ids.add(m.id)) throw new IOException("duplicate module ids");
            (resident.containsKey(m.name) ? residentIds : onDemandIds).add(m.id);
        }
        long addr = FIRST_HOME;
        long residentVeneers = veneerStart;
        for (Rel m : mods) {
            final long[] res = resident.get(m.name);
            if (res != null) {
                m.place(res[0], res[1], residentVeneers);
                residentVeneers += 16L * rel24Imports(m, onDemandIds);
                continue;
            }
            final long image = addr;
            final long bss = align(image + m.fixSize());
            final long veneers = align(bss + Math.max(m.bssSize, 4));
            final long far = m.farCallTargets().size() + rel24Imports(m, residentIds);
            addr = align(veneers + 16 * far);
            m.place(image, bss, veneers);
        }
        if (addr > HOME_LIMIT) throw new IOException("the modules do not fit below 0x97C00000");
        final Map<Long, Rel> byId = new LinkedHashMap<>();
        for (Rel m : mods) byId.put(m.id, m);
        final Map<String, Object[]> linked = link(byId);

        // The synthetic REL.
        final long end = addr;
        final Buf mem = new Buf((int) (end - HOME_BASE));
        final List<long[]> sections = new ArrayList<>();
        sections.add(new long[] {0, 0, 0});
        for (Rel m : mods) {
            if (resident.containsKey(m.name)) continue;
            final long base = (Long) linked.get(m.name)[0];
            final Buf image = (Buf) linked.get(m.name)[1];
            final long n = m.fixSize();
            mem.set(m.image - HOME_BASE, m.image - HOME_BASE + n, image.get(m.image - base, m.image - base + n));
            for (int i = 0; i < m.secs.length; ++i) {
                if (i == 0 || m.secs[i][2] == 0) continue;
                sections.add(new long[] {m.secAddr(i) - HOME_BASE, m.secs[i][1], m.secs[i][2]});
            }
            if (!m.veneers.isEmpty()) {
                final long v = 16L * m.veneers.size();
                mem.set(m.veneerBase - HOME_BASE, m.veneerBase - HOME_BASE + v,
                        image.get(m.veneerBase - base, m.veneerBase - base + v));
                sections.add(new long[] {m.veneerBase - HOME_BASE, 1, v});
            }
        }
        final long hdrSize = 0x4C + 8L * sections.size();
        if (hdrSize > FIRST_HOME - HOME_BASE) throw new IOException("too many module sections");
        final long size = mem.len();
        final java.io.ByteArrayOutputStream hdr = new java.io.ByteArrayOutputStream();
        for (long v : new long[] {0x7E, 0, 0, sections.size(), 0x4C, 0, 0, 3, 0, size, size, 0}) hdr.write(p32(v));
        hdr.write(new byte[4]);  // prolog/epilog/unresolved/bss section indices
        for (long v : new long[] {0, 0, 0, 0x20, 0x20, size}) hdr.write(p32(v));
        for (long[] s : sections) {
            hdr.write(p32(s[0] | (s[1] != 0 ? 1 : 0)));
            hdr.write(p32(s[2]));
        }
        mem.set(0, hdrSize, hdr.toByteArray());
        WiiDisc.write(new File(outDir, "brawl_modules.rel"), mem.a);

        // The resident modules (and their veneers, and the code handler) as extra text sections of main.dol.
        long lo = Long.MAX_VALUE, hi = 0;
        for (long[] r : resident.values()) lo = Math.min(lo, r[0]);
        for (Rel m : mods) if (resident.containsKey(m.name)) hi = Math.max(hi, m.image + m.fixSize());
        final Buf span = new Buf((int) align(hi - lo));
        final Buf veneerSpan = new Buf((int) align(Math.max(residentVeneers - veneerStart, 4)));
        for (Rel m : mods) {
            if (!resident.containsKey(m.name)) continue;
            final long base = (Long) linked.get(m.name)[0];
            final Buf image = (Buf) linked.get(m.name)[1];
            final long n = m.fixSize();
            span.set(m.image - lo, m.image - lo + n, image.get(m.image - base, m.image - base + n));
            if (!m.veneers.isEmpty()) {
                final long v = 16L * m.veneers.size();
                veneerSpan.set(m.veneerBase - veneerStart, m.veneerBase - veneerStart + v,
                        image.get(m.veneerBase - base, m.veneerBase - base + v));
            }
        }
        final Buf dol = new Buf(Files.readAllBytes(mainDol.toPath()));
        final long[] h = new long[57];
        for (int i = 0; i < 57; ++i) h[i] = be32(dol.a, 4L * i);
        final byte[] handler = Files.readAllBytes(codeHandler.toPath());
        final long[] ats = {lo, veneerStart, CODE_HANDLER};
        final byte[][] blobs = {span.a, veneerSpan.a, handler};
        for (int b = 0; b < 3; ++b) {
            int slot = -1;
            for (int i = 0; i < 7; ++i) if (h[36 + i] == 0) { slot = i; break; }
            if (slot < 0) throw new IOException("main.dol has no free text section");
            dol.append(new byte[(int) (align(dol.len()) - dol.len())]);
            h[slot] = dol.len();
            h[18 + slot] = ats[b];
            h[36 + slot] = blobs[b].length;
            dol.append(blobs[b]);
        }
        final java.io.ByteArrayOutputStream header = new java.io.ByteArrayOutputStream();
        for (long v : h) header.write(p32(v));
        dol.set(0, 0xE4, header.toByteArray());
        WiiDisc.write(new File(outDir, "main_translate.dol"), dol.a);
    }

    /** Test entry: BrawlModules <files/module> <main.dol> <codehandler.bin> <out dir>. */
    public static void main(String[] args) throws IOException {
        build(new File(args[0]), new File(args[1]), new File(args[2]), new File(args[3]), args.length > 4 && args[4].equals("PAL"));
    }
}
