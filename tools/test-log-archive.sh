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
import java.util.zip.*;

class Check {
    public static void main(String[] args) throws IOException {
        Path root = Files.createDirectory(Paths.get(args[0], "Logs"));
        Path old = Files.createDirectory(root.resolve("base_1_pid844"));
        Path latest = Files.createDirectory(root.resolve("base_2_pid2736"));
        for (String name : List.of("mem1.bin", "mem1.bin.mem2", "crash_sigsegv.txt", "console.log"))
            Files.writeString(old.resolve(name), name);
        Files.writeString(latest.resolve("console.log"), "latest");
        if (!old.toFile().setLastModified(10000)) throw new AssertionError();
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(data)) {
            LogArchive.addLogTree(out, root.toFile(), root.toFile(), "runtime/");
        }
        List<String> contents = new ArrayList<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(data.toByteArray()))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null)
                contents.add(entry.getName() + "=" + new String(in.readAllBytes()));
        }
        if (!contents.equals(List.of("runtime/base_2_pid2736/console.log=latest",
                "runtime/base_1_pid844/console.log=console.log",
                "runtime/base_1_pid844/crash_sigsegv.txt=crash_sigsegv.txt"))
                || !Files.exists(old.resolve("mem1.bin.mem2"))) throw new AssertionError(contents);
    }
}
JAVA
javac -d "$tmp" wiicompiled/android/app/src/main/java/com/wither/nsmbw/LogArchive.java "$tmp/Check.java"
java -cp "$tmp" com.wither.nsmbw.Check "$tmp"
