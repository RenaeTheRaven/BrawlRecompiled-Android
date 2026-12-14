"""Stage a local PAL translation experiment from compare_pal.py reports, outside the US tree."""
import argparse
import csv
import hashlib
from pathlib import Path
import re
import shutil

from addr_map import Dol, r13_r2, refs
from build_modules import RESIDENT, align, build, fix_size
from compare_pal import Rel, ModuleText, calls, dol_names, rel_calls

WC = Path(__file__).resolve().parents[3]
PAL_SHA = "7c46be5447a861cdc652cd132d7e820c247090d672d3185a14c6b6656633ddf2"


# On RSBP01 the game placed sora_melee at 0x807058C0 with the retail arena.
# Reserving this much immediately above the boot stack moves all seven resident
# images and their BSS to the prelinked layout, as checked on the Thor.
PAL_ARENA_RESERVE = 0x7D40


def boot_stack(dol):
    hi, lo = dol.words(0x8000421c, 8)
    if hi >> 16 != 0x3c20 or lo >> 16 != 0x6021:
        raise ValueError("Unexpected initial stack setup")
    return align((hi & 65535) << 16 | lo & 65535)


def placement(mods, arena):
    # Hypothesis for the first boot: OverlayCommon keeps the US allocation order
    # and allocator overhead. Recompute every image/BSS size from the selected disc.
    result = {}
    cursor = arena + 0xbee40
    gaps = [0xe0, 0xc0, 0xe0, 0xc0, 0xe0, 0xe0, 0]
    for name, padding in zip(RESIDENT, gaps, strict=True):
        m = mods[name]
        bss = align(cursor + fix_size(m))
        result[name] = cursor, bss
        cursor = align(bss + m.bss_size) + padding
    if cursor > 0x81800000:
        raise ValueError("Resident modules exceed MEM1")
    return result


def report(path):
    with path.open() as stream:
        yield from csv.DictReader(stream, delimiter="\t")


def symbols(reports, mods, dol):
    main, modules = {}, {name: {} for name in mods}
    for row in report(reports / "all.tsv"):
        if row["pal_candidate"] != "-":
            main[int(row["pal_candidate"], 16)] = row["us_symbol"]
    for row in report(reports / "modules.tsv"):
        if row["pal_offset"] != "-":
            modules[row["module"]][int(row["pal_offset"], 16)] = row["symbol"]
    if any(not values for values in modules.values()) or not main:
        raise ValueError("Incomplete PAL report")
    # Include PAL-only entry points reached by relative calls and the REL loader.
    by_id = {m.id: m.name for m in mods.values()}
    for start, end in dol.text:
        for target in calls(dol, start, end - start):
            if dol.is_text(target):
                main.setdefault(target, f"fn_{target:08X}")
    for name, m in mods.items():
        code = ModuleText(m)
        for target in calls(code, 0, len(code.data)):
            if code.is_text(target):
                modules[name].setdefault(target, f"fn_{target:X}")
        for section, offset in [(m.prolog_sec, m.prolog), (m.epilog_sec, m.epilog), (m.unres_sec, m.unres)]:
            if section == 1:
                modules[name].setdefault(offset, f"fn_{offset:X}")
        for mid, offset in rel_calls(m).values():
            if mid in by_id:
                modules[by_id[mid]].setdefault(offset, f"fn_{offset:X}")
            elif mid == 0 and dol.is_text(offset):
                main.setdefault(offset, f"fn_{offset:08X}")
    return main, modules


def runtime_addresses(usa, pal, reports):
    """Pair global references made at corresponding instruction offsets."""
    us = Dol(usa / "sys/main.dol")
    if hashlib.sha256(us.b).hexdigest() != "179574a14c484279efef84db58e55fe31bc2e3cf6c99efc0d20e7b322ec088be":
        raise ValueError("Expected US revision 1")
    names = sorted(dol_names())
    mapping = {int(row["us_address"], 16): int(row["pal_candidate"], 16)
               for row in report(reports / "all.tsv") if row["pal_candidate"] != "-"}
    old, new = r13_r2(us), r13_r2(pal)
    pairs = {}
    for a, end in zip(names, names[1:]):
        if a not in mapping or end - a > 0x10000:
            continue
        b = mapping[a]
        targets = dict(refs(pal, b, end - a, *new))
        for i, x in refs(us, a, end - a, *old):
            y = targets.get(i, 0)
            if 0x804064e0 <= x < 0x805a5160 and 0x80409300 <= y < 0x805a6f60:
                pairs.setdefault(x, set()).add(y)
        for hook in (0x801e9a2c, 0x80200984):
            if a <= hook < end:
                target = b + hook - a
                if us.words(hook, 4) == pal.words(target, 4) == [0x4e800020]:
                    mapping[hook] = target
    mapping.update({x: next(iter(ys)) for x, ys in pairs.items() if len(ys) == 1})
    # Within the retrace queue, GX state storage and the adjacent debug counter.
    for x, base in [(0x805a082c, 0x805a0828), (0x804de760, 0x804de6e0), (0x805a161c, 0x805a1618)]:
        mapping[x] = mapping[base] + x - base
    mapping[0x805b5100] = boot_stack(pal) - 0x60
    for hook in (0x801e9a2c, 0x80200984):
        if hook not in mapping:
            raise ValueError(f"Unverified frame hook {hook:#x}")
    return mapping, old[0], new[0]


def stage_runtime(reports, wc, arena, fst, addresses):
    mapping, old, new = addresses
    hooks = {}
    for row in report(reports / "hooks.tsv"):
        hooks[int(row["us_address"], 16)] = int(row["pal_candidate"], 16)
    if len(hooks) != 316 or len(set(hooks.values())) != len(hooks):
        raise ValueError("Expected 316 distinct PAL hook candidates")
    if any(mapping.get(a) != b for a, b in hooks.items()):
        raise ValueError("DOL and native reports disagree")
    # Only rewrite address tokens. Function names can contain historical addresses.
    token = re.compile(r"(?<![\w])(?:0x)?(80[0-9a-fA-F]{6})(?=[uU]?\b)")
    def replace(hit):
        # This macro pastes its first argument into a C++ identifier, not a guest address.
        if hit.string.endswith("NSMBW_GX_POKE_NOOP(", 0, hit.start()):
            return hit[0]
        value = mapping.get(int(hit[1], 16))
        return hit[0] if value is None else hit[0][:-8] + f"{value:08X}"

    def relative(hit):
        address = old - int(hit[2], 16)
        return hit[1] + f"0x{new - mapping[address]:04X}u"

    for sub in ("src", "include"):
        dest = wc / "runtime" / sub
        shutil.copytree(WC / "runtime" / sub, dest)
        for path in dest.rglob("*"):
            if path.suffix not in (".cpp", ".h", ".inc", ".hpp"):
                continue
            original = path.read_text()
            text = token.sub(replace, original)
            text = re.sub(r"\bfunc_(80[0-9A-Fa-f]{6})\b",
                          lambda hit: "func_" + token.sub(replace, hit[1]), text)
            text = text.replace("RSBE01", "RSBP01").replace("52534245", "52534250")
            text = re.sub(r"(r13 - |SDA1_BASE - |kAlarmQueueOffsetFromR13 = |Sda1Offset = )0x([0-9a-fA-F]+)u", relative, text)
            if path.name == "game_folder.cpp":
                text = text.replace("kRevision = 1;", "kRevision = 0;")
                text = text.replace("USA, RSBP01, revision 1", "Europe, RSBP01, partition revision 0")
            if path.name == "system_bridge.cpp":
                text = text.replace("0x805B5160u", f"0x{arena:08X}u")
                text = text.replace("0x817DA5A0u", f"0x{fst:08X}u").replace("0x30310001u", "0x30310000u")
            if text != original:
                path.write_text(text)


def stage(usa, data, reports, output):
    source = data / "sys/main.dol"
    if hashlib.sha256(source.read_bytes()).hexdigest() != PAL_SHA:
        raise ValueError("Unsupported PAL main.dol")
    if (data / "sys/boot.bin").read_bytes()[:8] != b"RSBP01\x00\x00":
        raise ValueError("Wrong PAL partition header")
    if output.resolve().is_relative_to(WC.parent):
        raise ValueError("Choose an output directory outside the checkout")
    dol = Dol(source)
    arena = boot_stack(dol)
    fst = 0x81800000 - align((data / "sys/fst.bin").stat().st_size)
    sda, sda2 = r13_r2(dol)
    mod_dir = data / "files/module"
    mods = {p.stem: Rel(p) for p in mod_dir.glob("*.rel")}
    if len(mods) != 126:
        raise ValueError("Expected all 126 retail modules")
    layout = placement(mods, arena)
    main, modules = symbols(reports, mods, dol)
    addresses = runtime_addresses(usa, dol, reports)
    output.mkdir()
    wc, game = output / "wiicompiled", output / "game"
    game.mkdir()
    project = wc / "projects/brawl"
    shutil.copytree(WC / "projects/brawl/gecko", project / "gecko")
    for folder in ("aurora-main", "runtime/assets", "runtime/cmake", "runtime/third_party", "runtime/tests"):
        shutil.copytree(WC / folder, wc / folder)
    shutil.copy2(WC / "runtime/CMakeLists.txt", wc / "runtime")
    stage_runtime(reports, wc, arena + PAL_ARENA_RESERVE, fst, addresses)
    (project / "MAP.txt").write_text("".join(f"{a:08X} {name}\n" for a, name in sorted(main.items())))
    build(mod_dir, None, game / "brawl_modules.rel", wc, source, layout, modules)
    digest = hashlib.sha256((game / "main_translate.dol").read_bytes()).hexdigest()
    yaml = (WC / "projects/brawl/recomp.yml").read_text()
    yaml = re.sub(r"sha256: [a-f0-9]{64}", f"sha256: {digest}", yaml)
    yaml = yaml.replace("rsbe01", "rsbp01").replace("RSBE01", "RSBP01").replace("region: E", "region: P")
    yaml = yaml.replace("0x805A4420", f"0x{sda:08X}").replace("0x805A9320", f"0x{sda2:08X}")
    yaml = yaml.replace("(USA)", "(PAL experiment)")
    (project / "recomp.yml").write_text("\n".join(line for line in yaml.splitlines()
                                                 if not line.lstrip().startswith("#")) + "\n")
    print(f"PAL translation only: arena {arena + PAL_ARENA_RESERVE:08X}..{fst:08X}, {len(main)} main entries")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("usa", type=Path)
    parser.add_argument("data", type=Path)
    parser.add_argument("reports", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    stage(args.usa, args.data, args.reports, args.output)
