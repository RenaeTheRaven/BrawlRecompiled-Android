#!/usr/bin/env bash
# Host smoke test. Requires a JDK, dosfstools and mtools.
set -eu
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
cat > "$tmp/Check.java" <<'JAVA'
package com.wither.nsmbw;
import java.io.*;
public class Check {
    public static void main(String[] args) throws Exception {
        try (FileInputStream in = new FileInputStream(args[0])) {
            String name = new RawMod(in.getChannel()).extract(new File(args[1]), args.length > 3 ? args[3] : "RSBE01.GCT", n -> {});
            if (!String.valueOf(name).equals(args[2])) throw new AssertionError(name);
        } catch (IOException e) {
            if (!args[2].equals("reject")) throw e;
        }
    }
}
JAVA
javac -d "$tmp" wiicompiled/android/app/src/main/java/com/wither/nsmbw/RawMod.java "$tmp/Check.java"
cd "$tmp"
check() { java -cp . com.wither.nsmbw.Check "$@"; }
mkdir out root bad
printf 'test' > RSBE01.GCT
head -c 123456 /dev/urandom > payload
truncate -s 32M card.raw
mkfs.fat -F 16 card.raw
check card.raw bad reject
mcopy -i card.raw RSBE01.GCT ::/
check card.raw root null
cmp RSBE01.GCT root/RSBE01.GCT
check card.raw bad reject RSBP01.GCT
mren -i card.raw ::/RSBE01.GCT ::/RSBP01.GCT
check card.raw bad reject
mkdir pal
check card.raw pal null RSBP01.GCT
cmp RSBE01.GCT pal/RSBP01.GCT
truncate -s 96M full.raw
mkfs.fat -F 32 full.raw
folder='Example Mod + Long Name'
mmd -i full.raw "::/$folder" "::/$folder/pf"
mcopy -i full.raw RSBE01.GCT "::/$folder/"
mcopy -i full.raw payload "::/$folder/pf/a long filename for testing.bin"
mcopy -i full.raw payload ::/unrelated
python3 - <<'PY'
import struct, shutil, os
m = bytearray(1048576)
m[510:512] = b'\x55\xaa'
m[450] = 12
struct.pack_into('<II', m, 454, 2048, os.stat('full.raw').st_size // 512)
with open('partition.raw', 'wb') as f, open('full.raw', 'rb') as src:
    f.write(m)
    shutil.copyfileobj(src, f)
PY
check partition.raw out "$folder"
cmp payload 'out/pf/a long filename for testing.bin'
cmp RSBE01.GCT out/RSBE01.GCT
test ! -e out/unrelated
truncate -s 1M full.raw
check full.raw bad reject
echo 'RAW mod checks passed'
