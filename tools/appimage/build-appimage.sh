#!/usr/bin/env bash
# Packs dist/BrawlRecompiled-x86_64.AppImage from the Linux build (wiicompiled/linux-build, see README).
# PRIVATE: the engine holds the game's translated code, so this AppImage is for your own devices only:
# never publish it. No disc data goes in; the game reads your own extracted disc at run time.
#   bash tools/appimage/build-appimage.sh [--runtime-file <type2 runtime>]
set -euo pipefail
root=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
build=$root/wiicompiled/linux-build
tool=${APPIMAGETOOL:-$HOME/dev/vpngate/build/downloads/appimagetool.AppImage}
runtime_args=()
[[ ${1:-} == --runtime-file ]] && runtime_args=(--runtime-file "$2")

appdir=$root/dist/BrawlRecompiled.AppDir
lib=$appdir/usr/lib/brawl-recompiled
out=$root/dist/BrawlRecompiled-x86_64.AppImage
[[ -x $build/WiiCompiled ]] || { echo "missing $build/WiiCompiled: build the WiiCompiled target first" >&2; exit 1; }

rm -rf "$appdir"
mkdir -p "$lib/startup"
cp "$build/WiiCompiled" "$lib/brawl-engine"
cp "$build/dsp_coef.bin" "$build/cacert.pem" "$lib/"
cp -r "$build/wii_bootstrap" "$lib/"
cp -L "$build/_deps/png-build/libpng16.so.16" "$lib/" 2>/dev/null || true   # only if the build links it shared
cp "$root/tools/cheats-RSBE01.ini" "$lib/default-cheats.ini"
cp "$root/launcher/smash_ball.png" "$lib/startup/"
mkdir -p "$appdir/usr/share/licenses/brawl-recompiled"
cp "$root/wiicompiled/LICENSE" "$root/wiicompiled/THIRD-PARTY-NOTICES.md" "$root/tools/CREDITS.txt" \
    "$appdir/usr/share/licenses/brawl-recompiled/"
cp "$root/tools/appimage/AppRun" "$appdir/AppRun"
cp "$root/tools/appimage/brawl-recompiled.desktop" "$appdir/"
cp "$root/launcher/smash_preview.png" "$appdir/brawl-recompiled.png"
chmod 755 "$appdir/AppRun" "$lib/brawl-engine"

# Guards: no disc data, no portable marker (the AppImage is read-only: data goes to ~/.local/share).
if find "$appdir" \( -name main.dol -o -name '*.rel' -o -name '*.pac' -o -name '*.brres' -o -name portable.txt \) | grep -q .; then
    echo "disc data or portable.txt in the AppDir" >&2; exit 1
fi

ARCH=x86_64 "$tool" --no-appstream "${runtime_args[@]}" "$appdir" "$out" >"$root/dist/appimagetool.log" 2>&1 ||
    { cat "$root/dist/appimagetool.log"; exit 1; }
echo "DONE: $out ($(du -h "$out" | cut -f1))"
