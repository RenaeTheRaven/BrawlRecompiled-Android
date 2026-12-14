"""Find candidate PAL addresses from two extracted Brawl DATA folders.

Usage: python3 compare_pal.py USA/DATA PAL/DATA > candidates.tsv
Read-only comparison. A unique masked sequence is a lead for review, not a
verified function boundary or a safe address for a runtime override.
"""
import argparse
import bisect
import collections
from pathlib import Path
import re
import subprocess
import struct
import sys

from addr_map import Dol, r13_r2, skeleton, sext26
from prelink_rels import Rel


def load(folder, game):
    header = (folder / "sys/boot.bin").read_bytes()
    if header[:6] != game:
        raise ValueError(f"Expected {game.decode()} in {folder}")
    dol = Dol(folder / "sys/main.dol")
    bases = r13_r2(dol)
    print(game.decode(), "partition revision", header[7], "r13/r2",
          *(hex(base) if base else "unknown" for base in bases), file=sys.stderr)
    return dol


def masked(dol, start, end):
    words = skeleton(dol.words(start, end - start))
    return struct.pack(f">{len(words)}I", *words)


def native_hooks(library, names):
    """Use the unstripped Android runtime to exclude stale/disabled source registrations."""
    symbols = subprocess.check_output(["nm", "-C", str(library)], text=True)
    handlers = set(re.findall(r"AbiRawCpuThunk<&(\w+)>::Invoke", symbols))
    if not handlers:
        raise ValueError("Expected an unstripped Android libmain.so with native ABI thunks")
    pattern = re.compile(r"(?:PPC_NATIVE_OVERRIDE(?:_VOID)?|REGISTER_NATIVE_FUNCTION(?:_AS)?)"
                         r"\s*\(\s*(?:0x)?([0-9a-fA-F]{8})\s*,\s*(\w+)")
    hooks = {}
    for path in (Path(__file__).resolve().parents[3] / "runtime/src").rglob("*.cpp"):
        for addr, handler in pattern.findall(path.read_text()):
            a = int(addr, 16)
            if handler in handlers and a in names:
                if a in hooks and hooks[a] != handler:
                    raise ValueError(f"Multiple handlers for {addr}")
                hooks[a] = handler
    missing = handlers - set(hooks.values())
    if missing:
        raise ValueError(f"Unaccounted native thunks: {sorted(missing)}")
    return hooks


def calls(dol, address, size):
    for i, word in enumerate(dol.words(address, size)):
        # Unlinked REL calls often have an empty displacement awaiting relocation.
        if word >> 26 == 18 and word & 3 == 1 and word & 0x03fffffc:
            yield address + 4 * i + sext26(word & 0x03fffffc)


def extend(us, pal, spans, anchors):
    """Infer short/repeated functions without feeding tentative matches back into the anchors."""
    targets = collections.defaultdict(set)
    for a, b in anchors.items():
        size = spans[a]
        for x, y in zip(calls(us, a, size), calls(pal, b, size)):
            if x in spans and pal.is_text(y):
                targets[x].add(y)
    # A uniform displacement on both sides constrains otherwise ambiguous short bodies.
    bounds = {}
    runs = set()
    prev = None
    pending = []
    for a in sorted(spans):
        if a not in anchors:
            pending.append(a)
            continue
        if pending and prev is not None and anchors[a] - a == anchors[prev] - prev:
            # Repeated small functions can leave long stretches with no unique anchors.
            # Require the entire intervening sequence to agree before bridging a long gap.
            start = pending[0]
            offset = anchors[a] - a
            if (a - prev > 0x4000 and any(lo <= start < a <= hi for lo, hi in us.text)
                    and any(lo <= start + offset < a + offset <= hi for lo, hi in pal.text)
                    and masked(us, start, a) == masked(pal, start + offset, a + offset)):
                runs.update(pending)
            if a - prev <= 0x4000 or start in runs:
                for x in pending:
                    bounds[x] = x + offset
        prev, pending = a, []
    results = {}
    occupied = set(anchors.values())
    for a, size in spans.items():
        if a in anchors:
            results[a] = (anchors[a], "unique")
            continue
        options = targets[a].copy()
        if a in bounds:
            options.add(bounds[a])
        if len(options) != 1:
            continue
        b = options.pop()
        if b in occupied or not pal.is_text(b) or not pal.is_text(b + size - 1):
            continue
        if masked(us, a, a + size) != masked(pal, b, b + size):
            continue
        evidence = "+".join(k for k, v in [("call", targets[a]), ("run" if a in runs else "neighbors", a in bounds)] if v)
        results[a] = (b, evidence)
    counts = collections.Counter(b for b, _ in results.values())
    return {a: pair for a, pair in results.items() if counts[pair[0]] == 1}


def dol_names():
    symbols = Path(__file__).resolve().parents[1] / "MAP.txt"
    names = {}
    for line in symbols.read_text().splitlines():
        addr, name = line.split(maxsplit=1)
        names[int(addr, 16)] = name
    return names


def match(us, pal, names):
    # Index the first eight instructions of each sufficiently long US function.
    # Search only aligned offsets and compare the entire mapped function span.
    prefixes = collections.defaultdict(list)
    matches = collections.defaultdict(list)
    spans = {}
    for start, end in us.text:
        starts = sorted(a for a in names if start <= a < end)
        for a, b in zip(starts, starts[1:] + [end]):
            spans[a] = b - a
            if b - a >= 32:
                body = masked(us, a, b)
                prefixes[body[:32]].append((a, body))
    for start, end in pal.text:
        section = masked(pal, start, end)
        for i in range(0, len(section) - 31, 4):
            for addr, body in prefixes.get(section[i:i + 32], ()):
                if len(matches[addr]) < 2 and section.startswith(body, i):
                    matches[addr].append(start + i)
    unique = {a: hits[0] for a, hits in matches.items() if len(hits) == 1}
    counts = collections.Counter(unique.values())
    anchors = {a: b for a, b in unique.items() if counts[b] == 1}
    found = extend(us, pal, spans, anchors)
    return check_matches(us, pal, spans, found)


def check_matches(us, pal, spans, found):
    """Drop overlapping candidates and contradictory direct-call edges at both ends."""
    rejected = set()
    last, end = None, -1
    for a, (b, _) in sorted(found.items(), key=lambda pair: pair[1][0]):
        if b < end:
            rejected.update((last, a))
        if b + spans[a] > end:
            last, end = a, b + spans[a]
        for x, y in zip(calls(us, a, spans[a]), calls(pal, b, spans[a])):
            if x in found and found[x][0] != y:
                rejected.update((a, x))
    return {a: pair for a, pair in found.items() if a not in rejected}


def compare(us, pal, library=None):
    names = dol_names()
    found = match(us, pal, names)
    selected = native_hooks(library, names) if library else names
    print("us_address\tpal_candidate\tus_symbol\tevidence")
    stats = collections.Counter()
    for addr, name in sorted(selected.items()):
        candidate, evidence = found.get(addr, (None, "unresolved"))
        stats[evidence] += 1
        value = f"{candidate:08X}" if candidate is not None else "-"
        print(f"{addr:08X}\t{value}\t{name}\t{evidence}")
    print(f"{len(selected)} symbols: {dict(stats)}", file=sys.stderr)


class ModuleText:
    """Section-relative addresses for the one executable section of each retail REL."""
    def __init__(self, module):
        sections = [(i, o, size) for i, (o, executable, size) in enumerate(module.secs) if executable and size]
        if len(sections) != 1 or sections[0][0] != 1:
            raise ValueError(f"Unexpected text layout in {module.name}")
        _, offset, size = sections[0]
        self.data = module.raw[offset:offset + size]
        if len(self.data) != size or size % 4:
            raise ValueError(f"Invalid text size in {module.name}")
        self.text = [(0, size)]

    def words(self, a, size):
        return struct.unpack_from(f">{size // 4}I", self.data, a)

    def is_text(self, a):
        return 0 <= a < len(self.data)


def rel_calls(module):
    """REL24 relocation site in .text -> (target module ID, section-relative offset or DOL address)."""
    result = {}
    for i in range(module.imp_size // 8):
        target, cursor = struct.unpack_from(">II", module.raw, module.imp_off + 8 * i)
        section = offset = 0
        while True:
            delta, kind, index, addend = struct.unpack_from(">HBBI", module.raw, cursor)
            cursor += 8
            if kind == 203:
                break
            if kind == 202:
                section, offset = index, 0
                continue
            offset += delta
            if kind == 10 and section == 1 and (target == 0 or index == 1):
                result[offset] = (target, addend)
    return result


def check_relocations(records, dol_map):
    """Compare external calls at the same instruction within paired module functions."""
    maps = {0: dol_map}
    maps.update({a.id: found for a, _, _, found in records})
    supported, rejected = set(), set()
    checked = conflicts = 0
    for a, b, names, found in records:
        old, new = rel_calls(a), rel_calls(b)
        starts = sorted(names)
        for site, (target, x) in old.items():
            index = bisect.bisect_right(starts, site) - 1
            if index < 0 or starts[index] not in found:
                continue
            start = starts[index]
            translated = found[start][0] + site - start
            expected = maps.get(target, {}).get(x)
            if expected is None:
                continue
            checked += 1
            if new.get(translated) == (target, expected[0]):
                supported.add((target, x))
            else:
                conflicts += 1
                rejected.add((a.id, start))
                if target:
                    rejected.add((target, x))
    for a, _, _, found in records:
        for addr, (candidate, evidence) in list(found.items()):
            if (a.id, addr) in rejected:
                del found[addr]
            elif (a.id, addr) in supported:
                found[addr] = (candidate, evidence + "+rel24")
    print(f"{checked} paired REL24 calls, {conflicts} conflicts, "
          f"{sum(t == 0 for t, _ in supported)} distinct DOL targets corroborated", file=sys.stderr)


def modules(usa, pal, config, dol_map):
    def inventory(root):
        return {p.stem: p for p in (root / "files/module").glob("*.rel")}

    src, dst = inventory(usa), inventory(pal)
    if not src or src.keys() != dst.keys():
        raise ValueError("Missing or mismatched module inventory")
    pattern = re.compile(r"^(\S+) = [.]text:0x([0-9A-Fa-f]+); // type:function", re.M)
    print("module\tus_offset\tpal_offset\tsymbol\tevidence")
    stats = collections.Counter()
    records = []
    changed = 0
    for name in sorted(src):
        a, b = Rel(src[name]), Rel(dst[name])
        if a.id != b.id:
            raise ValueError(f"Module ID mismatch for {name}")
        us, eu = ModuleText(a), ModuleText(b)
        changed += len(us.data) != len(eu.data)
        symbols = (config / "rels" / name / "symbols.txt").read_text()
        names = {int(offset, 16): symbol for symbol, offset in pattern.findall(symbols)}
        if not names or not all(us.is_text(addr) and addr % 4 == 0 for addr in names):
            raise ValueError(f"Invalid US symbols for {name}")
        if us.data == eu.data:
            found = {addr: (addr, "identical-text") for addr in names}
        else:
            found = match(us, eu, names)
        records.append((a, b, names, found))
    check_relocations(records, dol_map)
    for a, _, names, found in records:
        name = a.name
        for addr, symbol in sorted(names.items()):
            candidate, evidence = found.get(addr, (None, "unresolved"))
            stats[evidence] += 1
            value = f"{candidate:08X}" if candidate is not None else "-"
            print(f"{name}\t{addr:08X}\t{value}\t{symbol}\t{evidence}")
    print(f"{len(src)} modules, {changed} changed text lengths: {dict(stats)}", file=sys.stderr)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("usa", type=Path)
    parser.add_argument("pal", type=Path)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--modules", type=Path, help="compare REL text using US decomp config directory")
    mode.add_argument("--hooks", type=Path, help="limit report to native hooks from unstripped libmain.so")
    args = parser.parse_args()
    us, pal = load(args.usa, b"RSBE01"), load(args.pal, b"RSBP01")
    if args.modules:
        modules(args.usa, args.pal, args.modules, match(us, pal, dol_names()))
    else:
        compare(us, pal, args.hooks)
