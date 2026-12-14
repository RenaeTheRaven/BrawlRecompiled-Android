#!/usr/bin/env bash
set -eu
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
cat > "$tmp/Check.java" <<'JAVA'
package com.wither.nsmbw;
import java.io.*;
import java.nio.file.*;
import java.util.*;

class Check {
    static File sd;
    static void check(boolean warning, String contains, String chosen, String... builds) {
        ModDiagnostics result = ModDiagnostics.inspect(sd, "RSBE01", chosen, Arrays.asList(builds));
        if (result.hasWarnings() != warning || !result.report().contains(contains)) throw new AssertionError(result.report());
    }
    static void codes(Path file, int size) throws IOException {
        try (DataOutputStream out = new DataOutputStream(Files.newOutputStream(file))) {
            out.writeLong(0x00d0c0de00d0c0deL);
            out.write(new byte[size - 8]);
        }
    }
    public static void main(String[] args) throws Exception {
        sd = new File(args[0], "SD");
        sd.mkdir();
        check(false, "No SD build", "");
        check(false, "disabled", "vanilla");
        check(true, "missing", "missing");
        check(true, "nested", "", "wrapper/rex_");
        Path rex = Files.createDirectory(sd.toPath().resolve("rex_"));
        codes(rex.resolve("RSBP01.GCT"), 16);
        check(true, "different region", "");
        if (ModDiagnostics.inspect(sd, "RSBP01", "rex_", List.of("rex_")).report().indexOf("requires US") < 0)
            throw new AssertionError();
        Path code = rex.resolve("RSBE01.GCT");
        Files.write(code, new byte[16]);
        check(true, "Invalid Gecko", "rex_", "rex_");
        codes(code, 105176);
        check(true, "does not fit", "rex_", "rex_");
        Path cfg = rex.resolve("gc.txt");
        Files.writeString(cfg, "RSBP01:\ncodeliststart = 80566528\ncodelistend = 805a0000\n");
        check(true, "no matching section", "rex_", "rex_");
        Files.writeString(cfg, "RSB?01:\ncodeliststart = 80566528\ncodelistend = 805a0000\n");
        check(true, "common2.pac", "rex_", "rex_");
        for (String name : List.of("pf/system/common2.pac", "pf/module/sy_core.rel")) {
            Path p = rex.resolve(name);
            Files.createDirectories(p.getParent());
            Files.write(p, new byte[1]);
        }
        check(false, "Basic file checks passed", "", "nested/test", "rex_");
        Path logs = Files.createDirectories(sd.toPath().resolve("Logs/base_1"));
        Files.writeString(logs.resolve("console.log"), "unrelated\n[mod] [gecko] 13145 code lines from rex_\nFile Read  (SD): pf\n");
        String report = ModDiagnostics.lastRun(logs.getParent().toFile());
        if (!report.contains("13145") || !report.contains("SD file reads") || report.contains("unrelated"))
            throw new AssertionError(report);
        System.out.println("Mod diagnostic checks passed");
    }
}
JAVA
javac -d "$tmp" wiicompiled/android/app/src/main/java/com/wither/nsmbw/ModDiagnostics.java "$tmp/Check.java"
java -cp "$tmp" com.wither.nsmbw.Check "$tmp"
