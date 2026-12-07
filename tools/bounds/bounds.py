#!/usr/bin/env python3
"""The three upper bounds from runs of tools/bounds (cts.sh, vkcube.sh, quake.sh).

  bounds.py blend <base dir> <no-blend dir>   cycles with and without the shader blend
  bounds.py geo <dir> [dir ...]               vertex reuse and clipping, from DIRECT_COUNTS

A dir holds tl/<name>.tl (DIRECT_TIMELINE) and counts/<name>.counts; cycles are the sequencer's
busy cycles summed over the timeline, as in the paper's workload set.
"""
import glob
import math
import os
import struct
import sys

REC = struct.Struct('<Q28H3I5H2x')   # scripts/timeline.py


def busy(path):
    data = open(path, 'rb').read()
    return sum(REC.unpack_from(data, o)[1] for o in range(0, len(data) - REC.size + 1, REC.size))


def name(path):
    return os.path.basename(path).rsplit('.', 1)[0]


def cycles(d):
    return {name(p): busy(p) for p in glob.glob(os.path.join(d, 'tl', '*.tl'))}


def short(n):
    return n.replace('dEQP-VK.', '').replace('pipeline.monolithic.blend.format.', 'blend.')[:60]


def blend(base, noblend):
    a, b = cycles(base), cycles(noblend)
    both = sorted(set(a) & set(b))
    print(f"{'workload':60} {'cycles':>11} {'no blend':>11} {'saved':>6}")
    for n in both:
        print(f"{short(n):60} {a[n]:11,} {b[n]:11,} {100 * (a[n] - b[n]) / a[n]:5.1f}%")
    sa, sb = sum(a[n] for n in both), sum(b[n] for n in both)
    gm = math.exp(sum(math.log(b[n] / a[n]) for n in both) / len(both))
    print(f"{len(both)} workloads: sum {sa:,} -> {sb:,} ({100 * (sa - sb) / sa:.2f}% saved), "
          f"geometric mean ratio {gm:.4f}")


def parse_counts(path):
    """Draw lines, and the last cumulative total block."""
    draws, total, classes = [], {}, {}
    for line in open(path):
        f = line.split()
        if not f or f[0] == '#':
            continue
        if f[0] == 'draw':
            draws.append([int(x) for x in f[1:]])
        elif f[0] == 'total':
            total = dict(zip(f[1::2], map(int, f[2::2])))
        elif f[0] == 'class':
            classes[f[1]] = dict(zip(f[2::2], map(int, f[3::2])))
    return draws, total, classes


def geo(dirs):
    files = [p for d in dirs for p in sorted(glob.glob(os.path.join(d, 'counts', '*.counts')))]
    cyc = {}
    for d in dirs:
        cyc.update(cycles(d))
    draws, vswait, cls, names = [], 0, {}, []
    for p in files:
        dr, t, c = parse_counts(p)
        draws += dr
        vswait += t.get('vswait', 0)
        names.append(name(p))
        for k, v in c.items():
            acc = cls.setdefault(k, {})
            for kk, vv in v.items():
                acc[kk] = acc.get(kk, 0) + vv
    work = sum(cyc.get(n, 0) for n in names)
    print(f"{len(files)} workloads, {work:,} busy cycles, {len(draws)} draws")

    # draw: runs unique miss16 miss32 allhit16 allhit32 vswait
    runs = sum(d[0] for d in draws)
    if runs:
        uniq = sum(d[1] for d in draws)
        c_run = vswait / runs
        rows = [
            ("perfect reuse, 3 vertices per run", runs - sum(math.ceil(d[1] / 3) for d in draws)),
            ("perfect reuse, 4 vertices per run", runs - sum(math.ceil(d[1] / 4) for d in draws)),
            ("FIFO 16, a run skipped on 3 hits", sum(d[4] for d in draws)),
            ("FIFO 32, a run skipped on 3 hits", sum(d[5] for d in draws)),
            ("FIFO 16, misses 4 per run", runs - sum(math.ceil(d[2] / 4) for d in draws)),
            ("FIFO 32, misses 4 per run", runs - sum(math.ceil(d[3] / 4) for d in draws)),
        ]
        print(f"\nVertex shader: {runs:,} runs (one per triangle), {3 * runs:,} corners, "
              f"{uniq:,} unique vertices ({3 * runs / max(uniq, 1):.2f} corners per vertex);"
              f" {c_run:,.0f} cycles per run (the front waiting on it)")
        print(f"{'post-transform cache':36} {'runs saved':>11} {'cycles':>13} {'of busy':>8}")
        for label, saved in rows:
            print(f"{label:36} {saved:11,} {saved * c_run:13,.0f} "
                  f"{100 * saved * c_run / max(work, 1):7.2f}%")

    if cls:
        print("\nTriangles by class (inside: W > 0 and 0 <= Z <= W at every corner; crossing: "
              "W > 0, some Z outside;\nbehind: some W <= 0, boxed by the setup ROM or binned "
              "over the whole grid)")
        cols = ['tris', 'skipped', 'setup', 'tiles', 'tiles_out', 'pairs', 'pairs_out', 'bin',
                'bin_out', 'p2', 'p2_out', 'raster', 'raster_out']
        print(f"{'class':13} " + ' '.join(f"{c:>10}" for c in cols))
        for k, v in cls.items():
            print(f"{k:13} " + ' '.join(f"{v.get(c, 0):10,}" for c in cols))
        ins = cls.get('inside', {})
        s_in = ins.get('setup', 0) / max(ins.get('tris', 0), 1)
        print("_out: on tiles outside the box of the triangle clipped to the whole view volume "
              "(x and y too, so an upper\nbound: a guard-band clipper clips less; for inside "
              "triangles only x/y and rounding); p2_out: Pass 2's\ncycles on such tiles, "
              "approximate (Pass 2's triangle index lags its tile)")
        print(f"\nClipper bound: binning on those tiles, Pass 2 at the class's cycles per binned "
              f"pair for the pairs there,\nand setup above the inside class's {s_in:,.0f} cycles "
              "per triangle")
        bound = 0
        for k, v in cls.items():
            if not v.get('tris'):
                continue
            setup = 0 if k == 'inside' else max(0, round(v['setup'] - v['tris'] * s_in))
            p2 = round(v['pairs_out'] * v['p2'] / max(v['pairs'], 1))
            b = setup + v['bin_out'] + p2
            bound += b
            print(f"{k:13} setup {setup:12,}  bin {v['bin_out']:12,}  pass 2 {p2:12,}  = {b:12,}")
        print(f"{'total':13} {bound:,} cycles, {100 * bound / max(work, 1):.2f}% of busy")


if __name__ == '__main__':
    if len(sys.argv) >= 4 and sys.argv[1] == 'blend':
        blend(sys.argv[2], sys.argv[3])
    elif len(sys.argv) >= 3 and sys.argv[1] == 'geo':
        geo(sys.argv[2:])
    else:
        sys.exit(__doc__)
