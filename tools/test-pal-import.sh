#!/usr/bin/env bash
# Exercise the real launcher checks against extracted US and PAL DATA folders.
set -euo pipefail
cd "$(dirname "$0")/.."
sdk=${ANDROID_HOME:-$HOME/Android/Sdk}
jar="$sdk/platforms/android-34/android.jar"
src=wiicompiled/android/app/src/main/java/com/wither/nsmbw
temp=$(mktemp -d)
trap 'rm -rf "$temp"' EXIT
cat > "$temp/Check.java" <<'JAVA'
package com.wither.nsmbw;

import java.io.File;
import java.nio.file.Files;

class Check {
    public static void main(String[] args) throws Exception {
        File us = new File(args[0]), pal = new File(args[1]);
        if (AppFiles.gameProblem(BuildConfig.PAL ? pal : us) != null) throw new AssertionError("valid disc rejected");
        if ((AppFiles.gameProblem(BuildConfig.PAL ? us : pal) == null) != BuildConfig.DUAL) throw new AssertionError("wrong region accepted");
        byte[] header = Files.readAllBytes(new File(pal, "sys/boot.bin").toPath());
        if (AppFiles.headerProblem(header, true) == null) throw new AssertionError("revision 0 disc accepted");
        header[7] = 1;
        if ((AppFiles.headerProblem(header, true) == null) != (BuildConfig.PAL || BuildConfig.DUAL)) throw new AssertionError("disc revision");
        if (AppFiles.headerProblem(header, false) == null) throw new AssertionError("wrong partition revision");
        if (DiscRegion.extracted(pal) != DiscRegion.PAL || DiscRegion.extracted(us) != DiscRegion.USA) {
            throw new AssertionError("incorrect region");
        }
        if (BuildConfig.DUAL) {
            if (AppFiles.gameProblem(us, DiscRegion.PAL) == null || AppFiles.gameProblem(pal, DiscRegion.USA) == null)
                throw new AssertionError("cross-region engine selection");
            for (File data : new File[] {us, pal}) {
                File iso = new File(args[2], "header.iso");
                byte[] bytes = Files.readAllBytes(new File(data, "sys/boot.bin").toPath());
                bytes[7] = 1;
                Files.write(iso.toPath(), bytes);
                try (java.io.FileInputStream in = new java.io.FileInputStream(iso)) {
                    com.wither.nsmbw.build.WiiDisc disc = new com.wither.nsmbw.build.WiiDisc(
                            com.wither.nsmbw.build.WiiDisc.files(java.util.Collections.singletonList(in.getChannel())));
                    if (!DiscRegion.extracted(data).id.equals(disc.gameId()) || disc.revision() != 1)
                        throw new AssertionError("ISO detection");
                }
            }
        }
        File config = new File(args[2], "Config.toml");
        java.lang.reflect.Method keep = AppFiles.class.getDeclaredMethod("keptSections", File.class, String.class);
        keep.setAccessible(true);
        String original = "[game]\nlanguage = 'en'\nother = 1\n[mods]\nsd_codes = 'vanilla'\n";
        Files.writeString(config.toPath(), original);
        for (String language : new String[] {"fr", "de", "es", "it", "en"}) {
            String result = (String) keep.invoke(null, config, BuildConfig.PAL ? language : null);
            String expected = BuildConfig.PAL ? language : "en";
            if (!result.contains("language = '" + expected + "'") || result.indexOf("language") != result.lastIndexOf("language")
                    || !result.contains("other = 1") || !result.contains("sd_codes = 'vanilla'")) {
                throw new AssertionError("config rewrite: " + result);
            }
            Files.writeString(config.toPath(), result);
        }
        if (BuildConfig.PAL || BuildConfig.DUAL) {
            File corrupt = new File(args[2], "bad-" + BuildConfig.DUAL);
            Files.createDirectories(new File(corrupt, "files").toPath());
            Files.createDirectories(new File(corrupt, "sys").toPath());
            Files.copy(new File(pal, "sys/boot.bin").toPath(), new File(corrupt, "sys/boot.bin").toPath());
            Files.write(new File(corrupt, "sys/main.dol").toPath(), new byte[100]);
            if (AppFiles.gameProblem(corrupt) == null) throw new AssertionError("corrupt DOL accepted");
        }
    }
}
JAVA
for mode in usa pal dual; do
    pal=false; dual=false
    if [[ $mode == pal ]]; then pal=true; fi
    if [[ $mode == dual ]]; then dual=true; fi
    echo "package com.wither.nsmbw; class BuildConfig {static final boolean PAL=$pal, DUAL=$dual;}" > "$temp/BuildConfig.java"
    javac -cp "$jar" -d "$temp" "$temp/Check.java" "$temp/BuildConfig.java" "$src/AppSettings.java" "$src/AppFiles.java" "$src/ModDiagnostics.java" "$src/DiscRegion.java" "$src/build/WiiDisc.java"
    java -cp "$temp:$jar" com.wither.nsmbw.Check "$1" "$2" "$temp"
done
echo "US, PAL and dual-region import checks passed"
# Compare Android's module linker against the PAL PC build, when provided.
if [[ -n ${3:-} ]]; then
    javac -cp "$temp" -d "$temp" "$src/build/BrawlModules.java"
    java -cp "$temp" com.wither.nsmbw.build.BrawlModules "$2/files/module" "$2/sys/main.dol" \
        "$3/wiicompiled/projects/brawl/gecko/codehandler.bin" "$temp" PAL
    for name in brawl_modules.rel main_translate.dol; do
        cmp "$temp/$name" "$3/game/$name"
    done
    echo "PAL module linker matches PC build"
fi
