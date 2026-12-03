#!/usr/bin/env python3
"""Makes the on-device builder's kit: everything the phone needs to compile and link libmain.so itself, with NOTHING
made from the game in it.

    make_kit.py <android build dir> <NDK> <kit out dir>

The Android build dir is a configured and built wiicompiled/android-build (tools/android-builder/builder.py makes
one). The kit is taken from that build's own graph, so it cannot describe a build that does not exist:

- every compile command whose source the translator generates (shards, dispatch, registration, data-section init,
  symbol table, data blobs) becomes a flag template in recipe.json; those sources are made on the phone;
- every other object and archive of the link (the runtime, aurora, Dawn, SDL, mbedtls, ...) is copied in, debug
  info stripped; libmkw_base_shared.a (the translated shards) is not: the phone makes it;
- the headers those generated sources include (from their .d files), from the workspace, the fetched dependencies
  and the NDK, are copied in, plus what the translator reads (projects/brawl, runtime/src);
- the link line, expanded to the raw ld.lld command with every NDK library it resolves copied in.

Paths in recipe.json are spelled with @KIT@ (the kit's folder on the phone) and @OUT@ / @GAME_OBJECTS@ / @SHARDS@
placeholders. Game-derived files are refused: the script fails if anything under generated/ would be copied.
"""
import hashlib
import json
import os
import re
import shlex
import shutil
import subprocess
import sys
from pathlib import Path

GAME_CLASSES = [  # (class, source path pattern), first match wins
    ("shard", re.compile(r"/generated/build_shards/base_common/[^/]+\.cpp$")),
    ("product", re.compile(r"/generated/build_shards/base_(dispatch|registration)/[^/]+\.cpp$")),
    ("runtime", re.compile(r"/generated/(data_sections_init|guest_symbol_table)\.cpp$")),
    ("asm", re.compile(r"/generated/data_sections_init_blobs\.S$")),
]


def main():
    build, ndk, kit = (Path(a).resolve() for a in sys.argv[1:4])
    wc = build.parent
    tc = ndk / "toolchains/llvm/prebuilt/linux-x86_64"
    ninja = os.environ.get("NINJA", "ninja")
    strip = tc / "bin/llvm-strip"
    if kit.exists():
        shutil.rmtree(kit)
    kit.mkdir(parents=True)

    def kit_path(p):
        """Where a build-machine path lives in the kit, as @KIT@/..., or None if outside all known roots."""
        p = str(p)
        for root, name in ((str(wc / "generated"), None), (str(build), "build"), (str(wc), "wc"), (str(tc), "ndk")):
            if p == root or p.startswith(root + "/"):
                if name is None:
                    return "@GEN@" + p[len(root):]
                return f"@KIT@/{name}" + p[len(root):]
        return None

    def copy_in(src, stripped=False):
        """Copies a build-machine file into the kit at its kit path; returns that @KIT@ path."""
        kp = kit_path(src)
        if kp is None or kp.startswith("@GEN@"):
            raise SystemExit(f"refusing to copy {src}: not a workspace/build/NDK file, or made from the game")
        dst = kit / kp[len("@KIT@/"):]
        if not dst.exists():
            dst.parent.mkdir(parents=True, exist_ok=True)
            if stripped and str(src).endswith((".o", ".a")):
                subprocess.run([str(strip), "--strip-debug", "-o", str(dst), str(src)], check=True)
            else:
                shutil.copy2(src, dst)
        return kp

    def rewrite(arg):
        """Rewrites any absolute build-machine path inside one argument."""
        for root in sorted((str(wc / "generated"), str(build), str(wc), str(tc)), key=len, reverse=True):
            if root in arg:
                return arg.replace(root, kit_path(root))
        return arg

    # 1. Compile templates for the generated sources.
    compdb = json.loads(subprocess.run([ninja, "-C", str(build), "-t", "compdb"], check=True,
                                       capture_output=True, text=True).stdout)
    templates, game_objects = {}, set()
    for entry in compdb:
        src = str(Path(entry["directory"], entry["file"]).resolve())
        cls = next((c for c, pat in GAME_CLASSES if pat.search(src)), None)
        if cls is None:
            continue
        args = shlex.split(entry["command"])
        out = args[args.index("-o") + 1]
        game_objects.add(str(Path(build, out).resolve()))
        flags, skip = [], 0
        i = 1
        while i < len(args):
            a = args[i]
            if a in ("-MT", "-MF", "-o", "-c"):
                i += 2
                continue
            if a in ("-MD", "-g", "-Winvalid-pch", "-pipe"):
                i += 1
                continue
            if a == "-Xclang" and i + 3 < len(args) and args[i + 1] in ("-include-pch", "-include"):
                if args[i + 1] == "-include":  # the PCH's header, included plainly (same meaning)
                    hxx = Path(args[i + 3])
                    real = re.search(r'#include "([^"]+)"', hxx.read_text()).group(1)
                    flags += ["-include", rewrite(real)]
                i += 4
                continue
            flags.append(rewrite(a))
            i += 1
        if cls in templates and templates[cls] != flags:
            raise SystemExit(f"{cls}: generated sources compile with different flags; cannot template them")
        templates[cls] = flags
    missing = [c for c, _ in GAME_CLASSES if c not in templates]
    if missing:
        raise SystemExit(f"no generated sources of class {missing} in the build")

    # 2. Headers they include (the PCH headers too), from ninja's dependency log.
    log = subprocess.run([ninja, "-C", str(build), "-t", "deps"], check=True, capture_output=True,
                         text=True).stdout
    headers, current, seen = set(), None, set()
    for line in log.splitlines():
        if line and not line.startswith(" "):
            target = line.split(":", 1)[0]
            t = str(Path(build, target).resolve())
            current = t if (t in game_objects or target.endswith("cmake_pch.hxx.pch")) else None
            if current:
                seen.add(current)
            continue
        dep = line.strip()
        if not current or not dep:
            continue
        p = Path(os.path.normpath(Path(dep) if os.path.isabs(dep) else Path(build, dep)))
        kp = kit_path(p)
        if kp is None:
            raise SystemExit(f"header outside the known roots: {p}")
        if kp.startswith("@GEN@") or p.suffix == ".hxx" or p == Path(current):
            continue  # made on the phone (or the PCH stub, replaced by -include above)
        if p.suffix in (".cpp", ".S", ".c"):
            continue
        headers.add(p)
    if not game_objects <= seen:
        raise SystemExit(f"no dependency record for {len(game_objects - seen)} generated objects: build first")
    for h in sorted(headers):
        copy_in(h)

    # 3. What the translator reads (and the runtime's own sources, which it scans for native registrations).
    for rel in ("runtime/src", "runtime/include", "projects/brawl"):
        for f in sorted((wc / rel).rglob("*")):
            if f.is_file() and "/tools/" not in str(f) and "__pycache__" not in str(f):
                copy_in(f)

    # 4. The link: the raw ld.lld command.
    cmds = subprocess.run([ninja, "-C", str(build), "-t", "commands", "libmain.so"], check=True,
                          capture_output=True, text=True).stdout.splitlines()
    link = cmds[-1]
    link = next(part.strip() for part in link.split("&&") if "clang" in part and " -o " in part)
    largs = shlex.split(link)
    expanded = subprocess.run([largs[0], "-###"] + largs[1:], cwd=build, capture_output=True, text=True).stderr
    lld = shlex.split(next(l for l in expanded.splitlines() if "ld.lld" in l and l.lstrip().startswith('"')))
    assert Path(lld[0]).name in ("ld.lld", "ld"), lld[0]
    libdirs = [Path(a[2:]) for a in lld if a.startswith("-L")]
    sysroot = next(Path(a.split("=", 1)[1]) for a in lld if a.startswith("--sysroot="))
    recipe_link, placed_game, static = [], False, False

    def resolve_lib(name, static_only):
        for d in libdirs:
            if name.startswith(":"):  # -l:file.a names the file itself
                cands = [name[1:]]
            else:
                cands = [f"lib{name}.a"] if static_only else [f"lib{name}.so", f"lib{name}.a"]
            for cand in cands:
                p = d / cand
                if p.exists():
                    return p
        raise SystemExit(f"cannot resolve -l{name}")

    def take_lib(p):
        """Copies a library, following linker scripts (libc++.a is INPUT(-lc++_static -lc++abi))."""
        data = p.read_bytes()[:8]
        if not (data.startswith(b"!<arch>") or data.startswith(b"\x7fELF")):  # a linker script
            for n in re.findall(r"-l(\S+?)[\s)]", p.read_text()):
                take_lib(resolve_lib(n, True))
            copy_in(p)
            return
        copy_in(p, stripped=True)

    i = 1
    while i < len(lld):
        a = lld[i]
        if a.startswith("--dependency-file"):
            i += 1
            continue
        if a == "-o":
            recipe_link += ["-o", "@OUT@"]
            i += 2
            continue
        if a in ("-soname", "-m", "-z", "-u", "-T", "--version-script"):  # options with a value
            recipe_link += [a, lld[i + 1]]
            i += 2
            continue
        if a == "-Bstatic":
            static = True
        elif a == "-Bdynamic":
            static = False
        if a.startswith("-l"):
            take_lib(resolve_lib(a[2:], static))
            recipe_link.append(a)
            i += 1
            continue
        if a.startswith("--sysroot="):
            recipe_link.append("--sysroot=" + kit_path(sysroot))
            i += 1
            continue
        if a.startswith("-L"):
            recipe_link.append("-L" + kit_path(Path(a[2:])))
            i += 1
            continue
        p = Path(a) if os.path.isabs(a) else Path(build, a)
        if not a.startswith("-") and p.suffix in (".o", ".a", ".so") and p.exists():
            p = p.resolve()
            if str(p) in game_objects:
                if not placed_game:
                    recipe_link.append("@GAME_OBJECTS@")
                    placed_game = True
            elif p.name == "libmkw_base_shared.a":
                recipe_link.append("@SHARDS@")
            else:
                recipe_link.append(copy_in(p, stripped=True))
            i += 1
            continue
        recipe_link.append(a)
        i += 1
    if "@SHARDS@" not in recipe_link or not placed_game:
        raise SystemExit("the link has no shard archive or no generated objects: unexpected build")

    # The libraries the APK ships beside libmain.so, which libmain.so needs at run time.
    recipe = {
        "compile": templates,
        "link": recipe_link,
        "shard_dirs": {"shard": ["build_shards/base_common"],
                       "product": ["build_shards/base_dispatch", "build_shards/base_registration"]},
        "runtime_sources": ["data_sections_init.cpp", "guest_symbol_table.cpp"],
        "asm_sources": ["data_sections_init_blobs.S"],
    }
    (kit / "recipe.json").write_text(json.dumps(recipe, indent=1))

    # What the game's objects depend on, as one hash beside the kit (stage_builder.py ships it as compile.stamp): the
    # compile flags, the headers' contents, and the translator's output for this build (hashed only; it stays out of
    # the kit). A phone keeps its objects across app updates with the same hash, and only links again.
    key = hashlib.sha256(json.dumps(templates, sort_keys=True).encode())
    for h in sorted(headers):
        key.update(kit_path(h).encode() + b"\0" + hashlib.sha256(h.read_bytes()).digest())
    gen = wc / "generated"
    outputs = [gen / n for n in ("data_sections_init.cpp", "guest_symbol_table.cpp", "data_sections_init_blobs.S",
                                 "RuntimeConfig.h")]
    for d in ("build_shards", "data_sections_init_blobs"):
        outputs += [f for f in (gen / d).rglob("*") if f.is_file()]
    for f in sorted(outputs):
        data = f.read_bytes()
        for root, name in ((str(gen), "@GEN@"), (str(build), "@BUILD@"), (str(wc), "@WC@")):
            data = data.replace(root.encode(), name.encode())  # paths differ between machines; the code doesn't
        key.update(f.relative_to(gen).as_posix().encode() + b"\0" + hashlib.sha256(data).digest())
    (kit.parent / (kit.name + ".compile-stamp")).write_text(key.hexdigest()[:16] + "\n")

    # Nothing made from the game: no file under generated/, no shard archive, no libmain.so.
    for f in kit.rglob("*"):
        if f.is_file() and ("/generated/" in str(f) or f.name in ("libmkw_base_shared.a", "libmain.so")
                            or f.suffix in (".dol", ".rel")):
            raise SystemExit(f"game-derived file in the kit: {f}")
    size = sum(f.stat().st_size for f in kit.rglob("*") if f.is_file())
    print(f"kit: {kit} ({size / 1048576:.0f} MiB), {len(headers)} headers, "
          f"{len([a for a in recipe_link if a.startswith('@KIT@')])} link inputs")


if __name__ == "__main__":
    main()
