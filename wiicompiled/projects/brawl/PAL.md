# European Brawl port

The default PC launcher and single-kit builder require US revision 1.
The public dual-kit builder supports US and PAL revision 1. See [build instructions](../../../tools/ondevice/README.md).
The experimental PAL launcher uses a separate Android application ID
(`local.brawlrecompiled.pal`), European disc checks and its own data directory.
It recognizes `RSBP01.GCT` in mod folders and ZIP files. US codes target a
different executable. Test vanilla first. Game language in Settings selects
English, French, German, Spanish or Italian for the next launch. The Android
launcher stays in English.

## Reproduce the comparison

Run from the repository root. Set `US` and `PAL` to the extracted DATA folders
containing `sys/main.dol`, `sys/boot.bin`, and `files/module`. Set `OUT` to a
local directory outside version control. The hook report uses GNU nm and the
unstripped Android library built from this checkout.

```sh
tool=wiicompiled/projects/brawl/tools
mkdir -p "$OUT"
python3 "$tool/test_compare_pal.py"
python3 "$tool/compare_pal.py" "$US" "$PAL" > "$OUT/all.tsv"
python3 "$tool/compare_pal.py" "$US" "$PAL" --hooks wiicompiled/android-build/libmain.so > "$OUT/hooks.tsv"
python3 "$tool/compare_pal.py" "$US" "$PAL" --modules extras/brawl-decomp/config/RSBE01_02 > "$OUT/modules.tsv"
```

The DOL report uses guest addresses. The module report uses offsets within
each module's executable section, before placement. A dash means unresolved.
The reports only describe counterparts of known US symbols. PAL-only
functions need independent discovery.

## Evidence and limitations

- The RSBP01 sample has outer revision 1 and partition revision 0. Its main.dol
  SHA-256 is `7c46be5447a861cdc652cd132d7e820c247090d672d3185a14c6b6656633ddf2`.
  Its startup code initializes r13 to `0x805A6320` and r2 to `0x805AB0E0`.
- The comparison found candidates for 13,954 of 14,278 DOL symbols. The
  compiled library has 311 distinct native handlers associated with 316
  source addresses in the US map. All 316 have candidates. OSLink,
  OSResetSystem and SCGetAspectRatio rely on neighboring anchors alone.
- Across 126 modules, 38 text sections changed size. The comparison found
  candidates for 75,362 of 78,244 US module symbols. Of 2,882 unresolved,
  1,028 are in sora_melee and 207 in sora_scene.
- A unique match masks relocated instruction fields, which can hide changes
  to constants. Short functions use branch targets, neighboring offsets, or
  a matching run between anchors. REL24 checks compare the relocation at
  the corresponding instruction where both caller and callee have matches.
  All 96,667 comparable calls agreed. This excludes unresolved calls.
- The reports are review aids. Do not substitute them for MAP.txt or write
  their addresses into the US runtime automatically.

## Build a local PAL APK on Linux

Start with an existing US PC build of this checkout (including the decomp
config, unstripped native library, translator and CMake dependency cache).
Use absolute paths for the two extracted discs and output directory. The
following commands use the reports from above and create a new directory
under `OUT`. Set up the Android SDK, NDK, JDK 17, .NET 8, Gradle, Ninja and
CMake as for the US build. The Python scripts require Python 3.10 or newer.

```sh
bash tools/test-pal-import.sh "$US" "$PAL"
python3 "$tool/stage_pal.py" "$US" "$PAL" "$OUT" "$OUT/experiment"
bash tools/build-pal-test.sh "$OUT/experiment"
```

The build produces `Brawl-PAL-local.apk` under `experiment`. This is a private
build containing code translated from your disc. Keep the entire output
directory outside source control and do not redistribute the APK. To package
an already built PAL library again, pass `--package-only` after the directory.
The US builder kit cannot compile PAL code on the device.

## Thor validation

The first PAL build used the retail stack boundary `0x805B6F60` as arena low.
The game loaded sora_melee at `0x807058C0`, below its translated address
`0x8070D600`. This caused a missing translated target during initialization.
The tested build reserves `0x7D40` bytes above the stack so the arena runs
from `0x805BECA0` to `0x817D63C0`. The prelink calculation still starts at
the original stack boundary. Each subsequent resident image uses the PAL
fixed image and BSS sizes aligned to 32 bytes, plus the measured US allocation
gaps. The Thor runtime log confirmed all seven resident images and BSS
addresses matched this layout.

All five languages reached their localized main menu. A new PAL save was
created in Spanish and reused after restarting. English Training loaded
Zelda, Pikachu and WarioWare, Inc. and accepted movement. The test used
the extracted game folder, without mods. Full matches, PAL mod compatibility,
other revisions and a distributable on-device PAL builder remain unverified.

The staging tool supplements candidate symbols with PAL direct calls, loader
entry points and external REL24 targets. It remaps native calls and global
data references in a private source copy. Only the retail executable pair
described here has been analyzed. The PAL work started from the stable
branch and does not include the separate RAW importer prerelease.

## Combined local launcher

After staging the US Android engine in `wiicompiled/android/native` and building
the PAL experiment above, use JDK 17 and Gradle on PATH with dependencies cached.

```sh
bash tools/test-pal-import.sh "$US" "$PAL"
bash tools/package-dual-android.sh "$OUT/experiment"
```

The script prints the private APK path. Keep it local because it contains
both translated engines. The app installs as `local.brawlrecompiled.dual`.
Import a supported ISO or WBFS to select its region automatically. Extracted
folders and ZIP imports use the partition header. The launcher checks the
executable before activating the import. With both regions installed, use
the switch below Play to change regions without importing again.

Each region keeps its game files, saves, settings, logs and mods under
`RSBE01` or `RSBP01`. Standalone app data is separate and is not migrated.
