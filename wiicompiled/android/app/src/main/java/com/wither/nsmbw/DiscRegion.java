package com.wither.nsmbw;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** A disc and its extracted game partition can have different revisions. */
enum DiscRegion {
    USA("RSBE01", "USA", 1, "main", "179574a14c484279efef84db58e55fe31bc2e3cf6c99efc0d20e7b322ec088be"),
    PAL("RSBP01", "Europe / Australia", 0, "pal", "7c46be5447a861cdc652cd132d7e820c247090d672d3185a14c6b6656633ddf2");

    final String id, label, library;
    private final int partitionRevision;
    private final String sha256;

    DiscRegion(String id, String label, int partitionRevision, String library, String sha256) {
        this.id = id;
        this.label = label;
        this.partitionRevision = partitionRevision;
        this.library = library;
        this.sha256 = sha256;
    }

    static DiscRegion detect(byte[] header, boolean outer) throws IOException {
        if (header.length < 8) throw new IOException("The disc header is incomplete.");
        String id = new String(header, 0, 6, StandardCharsets.US_ASCII);
        for (DiscRegion region : values()) {
            if (!region.id.equals(id)) continue;
            if ((header[7] & 255) != (outer ? 1 : region.partitionRevision)) {
                throw new IOException("Unsupported " + region.label + " revision. Use a revision 1 disc.");
            }
            return region;
        }
        throw new IOException("Expected Super Smash Bros. Brawl for USA (RSBE01) or Europe (RSBP01).");
    }

    static DiscRegion extracted(File dir) throws IOException {
        try (InputStream in = new FileInputStream(new File(dir, "sys/boot.bin"))) {
            byte[] header = new byte[8];
            if (AppFiles.readFully(in, header) != header.length) throw new IOException("Incomplete sys/boot.bin.");
            return detect(header, false);
        }
    }

    void verifyExecutable(File dol) throws IOException {
        try (InputStream in = new FileInputStream(dol)) {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[65536];
            for (int n; (n = in.read(buf)) != -1;) digest.update(buf, 0, n);
            String hash = String.format(Locale.ROOT, "%064x", new java.math.BigInteger(1, digest.digest()));
            if (!hash.equals(sha256)) throw new IOException("This main.dol does not match the " + label + " engine.");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException("Cannot verify main.dol.", e);
        }
    }
}
