#!/usr/bin/env python3
# SPDX-FileCopyrightText: © 2026 Andreas Wendleder
# SPDX-License-Identifier: GPL-3.0-or-later
"""
compare_ppm.py — Pixel-exact PPM comparison for Borg render regression tests.

Usage:
    python3 scripts/compare_ppm.py <candidate.ppm> <golden.ppm> [--max-diff N]

Exits 0 on pass, 1 on fail.
"""

import sys
import argparse
import re


def parse_ppm(path: str):
    """Parse a P3 or P6 PPM file. Returns (width, height, pixels) where pixels is a
    flat list of (r, g, b) integer tuples."""
    with open(path, 'rb') as f:
        raw = f.read()
    m = re.match(rb'P6\s+(\d+)\s+(\d+)\s+(\d+)\s', raw)
    if m:
        w, h, maxval, data = int(m[1]), int(m[2]), int(m[3]), raw[m.end():]
        if maxval != 255:
            raise ValueError(f"{path}: P6 with maxval {maxval}")
        return w, h, [tuple(data[3 * i:3 * i + 3]) for i in range(w * h)]
    with open(path, 'r', errors='replace') as f:
        lines = []
        for line in f:
            stripped = line.strip()
            if stripped and not stripped.startswith('#'):
                lines.append(stripped)

    tokens = ' '.join(lines).split()
    it = iter(tokens)
    magic = next(it)
    if magic != 'P3':
        raise ValueError(f"{path}: expected P3 PPM, got {magic!r}")
    w, h = int(next(it)), int(next(it))
    maxval = int(next(it))
    scale = 255 / maxval if maxval != 255 else 1
    pixels = []
    for _ in range(w * h):
        r = int(round(int(next(it)) * scale))
        g = int(round(int(next(it)) * scale))
        b = int(round(int(next(it)) * scale))
        pixels.append((r, g, b))
    return w, h, pixels


def compare(candidate: str, golden: str, max_diff: int = 0, max_fail_pixels: int = 0) -> bool:
    cw, ch, cpix = parse_ppm(candidate)
    gw, gh, gpix = parse_ppm(golden)

    if (cw, ch) != (gw, gh):
        print(f"  FAIL  size mismatch: candidate={cw}x{ch}, golden={gw}x{gh}")
        return False

    n_fail = 0
    worst = 0
    worst_pos = (-1, -1)
    for i, (cp, gp) in enumerate(zip(cpix, gpix)):
        diff = max(abs(cp[c] - gp[c]) for c in range(3))
        if diff > max_diff:
            n_fail += 1
            if diff > worst:
                worst = diff
                worst_pos = (i % cw, i // cw)

    if n_fail > max_fail_pixels:
        print(f"  FAIL  {n_fail}/{cw*ch} pixels differ "
              f"(max_diff={max_diff}, max_fail_pixels={max_fail_pixels}, "
              f"worst={worst} at {worst_pos})")
        return False

    if n_fail > 0:
        print(f"  PASS  {cw}x{ch} pixels match with {n_fail} discrepancies "
              f"(max_diff={max_diff}, max_fail_pixels={max_fail_pixels}, "
              f"worst={worst} at {worst_pos})")
    else:
        print(f"  PASS  {cw}x{ch} pixels match (max_diff={max_diff})")
    return True


def main():
    ap = argparse.ArgumentParser(description="Compare two PPM files pixel-by-pixel")
    ap.add_argument("candidate", help="Rendered PPM to test")
    ap.add_argument("golden",    help="Known-good golden PPM")
    ap.add_argument("--max-diff", type=int, default=0,
                    help="Max allowed per-channel difference (default: 0 = exact)")
    ap.add_argument("--max-fail-pixels", type=int, default=0,
                    help="Max number of pixels allowed to exceed max-diff (default: 0)")
    args = ap.parse_args()

    try:
        ok = compare(args.candidate, args.golden, args.max_diff, args.max_fail_pixels)
    except FileNotFoundError as e:
        print(f"  FAIL  File not found: {e}")
        sys.exit(1)
    except Exception as e:
        print(f"  FAIL  Error: {e}")
        sys.exit(1)

    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
