#!/usr/bin/env python3
"""Stages the on-device builder APK's contents into wiicompiled/android/native-builder (then: gradle -Pbuilder).

    stage_builder.py --build <android-build> --ndk <NDK> --llvm <llvm work dir> --translator <publish dir>
                     --openssl <openssl build dir> --host <libdotnethost.so>

Inputs, all made by the scripts beside this one:
  --build       a configured and built wiicompiled/android-build (tools/android-builder/builder.py)
  --llvm        build-llvm.sh's work dir (android/bin/clang-18, android/bin/lld)
  --translator  the translator published for linux-bionic-arm64 (see README.md)
  --openssl     OpenSSL 3 built for android-arm64 (libssl.so, libcrypto.so)
  --host        dotnet_host.c built as libdotnethost.so

Output (none of it made from the game; make_kit.py refuses anything that is):
  jniLibs/arm64-v8a/  libclang.so, liblld.so (programs, named lib*.so so Android installs them where they may run),
                      libdotnethost.so, libpng16.so
  assets/builder/     kit.zip + kit.stamp (+ compile.stamp), translator.zip + translator.stamp
  assets/runtime/     the runtime's data files (as the PC build stages them)
"""
import argparse
import hashlib
import os
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
WC = ROOT / "wiicompiled"
OUT = WC / "android" / "native-builder"


def zip_dir(src, dest):
    """A deterministic zip of a folder (sorted, fixed times), so its hash names its contents."""
    with zipfile.ZipFile(dest, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as z:
        for f in sorted(p for p in src.rglob("*") if p.is_file()):
            info = zipfile.ZipInfo(str(f.relative_to(src)), date_time=(2026, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o644 << 16
            z.writestr(info, f.read_bytes())
    return hashlib.sha256(dest.read_bytes()).hexdigest()[:16]


def main():
    ap = argparse.ArgumentParser()
    for a in ("build", "ndk", "llvm", "translator", "openssl", "host"):
        ap.add_argument("--" + a, required=True, type=Path)
    a = ap.parse_args()
    strip = a.ndk / "toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"

    shutil.rmtree(OUT, ignore_errors=True)
    libs = OUT / "jniLibs" / "arm64-v8a"
    builder = OUT / "assets" / "builder"
    runtime = OUT / "assets" / "runtime"
    for d in (libs, builder, runtime):
        d.mkdir(parents=True)

    # Programs and libraries.
    for src, name in ((a.llvm / "android/bin/clang-18", "libclang.so"), (a.llvm / "android/bin/lld", "liblld.so"),
                      (a.host, "libdotnethost.so"), (a.build / "_deps/png-build/libpng16.so", "libpng16.so")):
        subprocess.run([str(strip), "--strip-unneeded", "-o", str(libs / name), str(src)], check=True)

    # The kit: prebuilt runtime, headers, link recipe.
    kit = OUT.parent / "native-builder-kit"
    env = dict(os.environ)
    subprocess.run([sys.executable, str(HERE / "make_kit.py"), str(a.build), str(a.ndk), str(kit)], check=True, env=env)
    stamp = zip_dir(kit, builder / "kit.zip")
    (builder / "kit.stamp").write_text(stamp + "\n")
    stamp_file = kit.parent / (kit.name + ".compile-stamp")  # written by make_kit.py
    shutil.move(stamp_file, builder / "compile.stamp")
    shutil.rmtree(kit)

    # The translator: the .NET app and runtime (Mono, linux-bionic-arm64), with OpenSSL for its hashing.
    tr = OUT.parent / "native-builder-translator"
    shutil.rmtree(tr, ignore_errors=True)
    shutil.copytree(a.translator, tr)
    for junk in list(tr.glob("*.a")) + list(tr.glob("*.pdb")) + list(tr.glob("*.dbg")):
        junk.unlink()
    (tr / "Translator.Cli").unlink(missing_ok=True)  # its apphost: libdotnethost.so stands in (see dotnet_host.c)
    for lib in ("libssl.so", "libcrypto.so"):
        subprocess.run([str(strip), "--strip-unneeded", "-o", str(tr / lib), str(a.openssl / lib)], check=True)
    tstamp = zip_dir(tr, builder / "translator.zip")
    (builder / "translator.stamp").write_text(tstamp + "\n")
    shutil.rmtree(tr)

    # The runtime's data files, as the PC build stages them (tools/android-builder/builder.py).
    for name in ("dsp_coef.bin", "cacert.pem"):
        shutil.copyfile(a.build / name, runtime / name)
    shutil.copytree(a.build / "wii_bootstrap", runtime / "wii_bootstrap")
    shutil.copyfile(ROOT / "tools" / "cheats-RSBE01.ini", runtime / "default-cheats.ini")

    total = sum(f.stat().st_size for f in OUT.rglob("*") if f.is_file())
    print(f"staged {OUT} ({total / 1048576:.0f} MiB), kit {stamp}, translator {tstamp}")


if __name__ == "__main__":
    main()
