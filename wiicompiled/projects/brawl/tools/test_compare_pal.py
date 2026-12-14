"""Synthetic tests for the PAL comparison. No disc data required."""
import contextlib
import io
import struct
from types import SimpleNamespace
import unittest

from compare_pal import ModuleText, check_matches, check_relocations, match, rel_calls


def section(words):
    data = struct.pack(f">{len(words)}I", *words)
    return ModuleText(SimpleNamespace(raw=data, secs=[(0, False, 0), (0, True, len(data))], name="test"))


def module(target):
    # Enter .text, advance past a nop record, call main.dol, then end the stream.
    records = [(0, 202, 1, 0), (4, 201, 0, 0), (8, 10, 0, target), (0, 203, 0, 0)]
    raw = struct.pack(">II", 0, 8) + b"".join(struct.pack(">HBBI", *r) for r in records)
    return SimpleNamespace(id=1, imp_size=8, imp_off=0, raw=raw)


class CompareTests(unittest.TestCase):
    def test_shift_and_short_callee(self):
        words = [0x48000021] + [0x60000000] * 7 + [0x4e800020] + [0x7c0802a6] * 8
        found = match(section(words), section([0x60000000] + words), [0, 32, 36])
        self.assertEqual(found, {0: (4, "unique"), 32: (36, "call+neighbors"), 36: (40, "unique")})

    def test_long_gap_requires_contiguous_match(self):
        words = [0x7c0802a6] * 8 + [0x60000000] * 4100 + [0x4e800020] * 8
        names = [0, 32, 36, 32 + 4100 * 4]
        original = section(words)
        self.assertEqual(match(original, original, names)[32], (32, "run"))
        words[100] = 0x4e800020
        self.assertNotIn(32, match(original, section(words), names))

    def test_repeated_body_has_no_anchor(self):
        us = section([0x60000000] * 8)
        pal = section([0x60000000] * 16)
        self.assertEqual(match(us, pal, [0]), {})

    def test_conflicting_call(self):
        us = section([0x48000005, 0x4e800020, 0x4e800020])
        pal = section([0x48000009, 0x4e800020, 0x4e800020])
        found = {0: (0, "unique"), 4: (4, "unique")}
        self.assertEqual(check_matches(us, pal, {0: 4, 4: 4}, found), {})

    def test_overlap(self):
        code = section([0x60000000] * 4)
        found = {0: (0, "unique"), 8: (4, "unique")}
        self.assertEqual(check_matches(code, code, {0: 8, 8: 8}, found), {})

    def test_relocation_conflict(self):
        self.assertEqual(rel_calls(module(100)), {12: (0, 100)})
        for expected in [200, 300]:
            found = {0: (0, "unique")}
            with contextlib.redirect_stderr(io.StringIO()):
                check_relocations([(module(100), module(200), {0: "caller"}, found)], {100: (expected, "unique")})
            self.assertEqual(bool(found), expected == 200)


if __name__ == "__main__":
    unittest.main()
