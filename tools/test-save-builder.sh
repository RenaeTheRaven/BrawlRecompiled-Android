#!/usr/bin/env bash
# Optional arguments: US and PAL ZIPs of the extracted Brawl save data directories.
set -eu
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
src=wiicompiled/android/app/src/main/java/com/wither/nsmbw
cat > "$tmp/Check.java" <<'JAVA'
package com.wither.nsmbw;
import java.io.*;
import java.nio.file.Files;

class Check {
    static void require(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    static void add(SaveImport save, String path, int version) throws IOException {
        byte[] data = new byte[50816];
        data[3] = (byte)version;
        data[6] = (byte)0xc6;
        data[7] = 0x60;
        save.add(path, new ByteArrayInputStream(data));
    }

    public static void main(String[] args) throws Exception {
        File root = new File(args[0]);
        File data = new File(root, "NAND/title/00010000/52534245/data");
        require(data.mkdirs());
        require(new File(data, "previous").createNewFile());
        for (String test : new String[]{"wrong", "escape", "duplicate", "incomplete", "mixed", "short"}) {
            try (SaveImport s = new SaveImport(root, false)) {
                add(s, test.equals("escape") ? "../autosv0.bin" : "autosv0.bin", test.equals("wrong") ? 21 : 20);
                if (test.equals("duplicate")) add(s, "AUTOSV0.BIN", 20);
                if (test.equals("short")) s.add("autosv1.bin", new ByteArrayInputStream(new byte[4]));
                if (!test.equals("incomplete")) add(s, test.equals("mixed") ? "other/autosv1.bin" : "autosv1.bin", 20);
                s.install();
                throw new AssertionError(test);
            } catch (IOException expected) {
                require(new File(data, "previous").isFile());
            }
        }
        try (SaveImport s = new SaveImport(root, false)) {
            add(s, "autosv0.bin", 20);
            add(s, "autosv1.bin", 20);
            require(new File(s.install(), "previous").isFile());
            require(new File(data, "autosv1.bin").length() == 50816);
        }
        for (int i = 1; i < args.length; ++i) {
            try (SaveImport s = new SaveImport(root, i == 2)) {
                s.zip(new FileInputStream(args[i]));
                s.install();
            }
        }
        BuildEstimate e = new BuildEstimate();
        e.reset(true, 3, 0);
        e.begin(3, 0);
        require(e.remaining(60000, 0, 0).equals("About 50 min left"));
        e.begin(4, 60000);
        e.progress(400, 60000);
        require(e.remaining(120000, 420, 620).equals("About 11 min left"));
        e.progress(420, 120000);
        e.progress(430, 180000);
        require(e.remaining(180000, 430, 620).equals("About 15 min left"));
        e.begin(5, 120000);
        require(e.remaining(121000, 0, 0).startsWith("Under"));
        e.reset(false, 3, 0);
        e.progress(0, 0);
        require(e.remaining(60000, 500, 2000).equals("About 3 min left"));
        System.out.println("Save import, backup, rejection and build estimate checks passed");
    }
}
JAVA
javac -d "$tmp" "$src/SaveImport.java" "$src/BuildEstimate.java" "$tmp/Check.java"
java -cp "$tmp" com.wither.nsmbw.Check "$tmp" "$@"

cat > "$tmp/CheckLimit.java" <<'JAVA'
package com.wither.nsmbw.build;
class CheckLimit {
    public static void main(String[] args) throws Exception {
        assert CompileLimit.lowMemory(7686L << 20);
        assert CompileLimit.lowMemory(8L << 30);
        assert !CompileLimit.lowMemory((8L << 30) + 1);
        CompileLimit c = new CompileLimit();
        c.reset(1);
        for (int i = 0; i < 10; i++) assert c.sample(6000, false, false) == 1;
        c.reset(3);
        assert c.sample(4000, false, false) == 3;
        assert c.sample(1900, false, false) == 1;
        c.acquire();
        Thread waiter = new Thread(() -> {
            try { c.acquire(); c.release(); }
            catch (InterruptedException e) { throw new AssertionError(e); }
        });
        waiter.setDaemon(true);
        waiter.start();
        waiter.join(100);
        assert waiter.isAlive();
        assert c.sample(4000, false, false) == 1;
        assert c.sample(4000, false, false) == 1;
        assert c.sample(4000, false, false) == 2;
        waiter.join(2000);
        assert !waiter.isAlive();
        c.release();
        assert c.sample(4500, false, true) == 1;
        c.reset(3);
        assert c.sample(4500, true, false) == 1;
        System.out.println("RAM threshold, thermal fallback and compiler recovery checks passed");
    }
}
JAVA
javac -d "$tmp" "$src/build/CompileLimit.java" "$tmp/CheckLimit.java"
java -ea -cp "$tmp" com.wither.nsmbw.build.CheckLimit
