#!/usr/bin/env python3
"""Rebalance the CTS workload set: select_workloads.py <cases> [--cap N] [--per-state K] [--seed S]

<cases>: one dEQP-VK case per line, optionally a tab and its cycles on the measured design (as in
the baseline's summary). Rule, in this order:
  1. Blend-state variants: pipeline cases with the same name up to the last component draw the same
     shader and differ only in blend state; keep K of each such family (default 2).
  2. Cap per group (draw, graphicsfuzz, pipeline, rasterization, texture): at most N (default 16).
Both picks are random.Random(S) samples (default 1202), so the set is fixed. The selected cases go
to stdout, the composition before and after (cases and, with cycles, share of summed cycles) to
stderr.
"""
import argparse
import collections
import random
import sys

ap = argparse.ArgumentParser()
ap.add_argument('cases')
ap.add_argument('--cap', type=int, default=16)
ap.add_argument('--per-state', type=int, default=2)
ap.add_argument('--seed', type=int, default=1202)
a = ap.parse_args()

rows = []
for line in open(a.cases):
    f = line.split()
    if f and f[0].startswith('dEQP-VK.'):
        rows.append((f[0], float(f[1]) if len(f) > 1 else None))
group = lambda n: n.split('.')[1]
rng = random.Random(a.seed)


def pick(items, k):
    return sorted(items) if len(items) <= k else sorted(rng.sample(sorted(items), k))


fam = collections.defaultdict(list)
for n, _ in rows:
    fam[n.rsplit('.', 1)[0] if group(n) == 'pipeline' else n].append(n)
kept = {n for f in sorted(fam) for n in pick(fam[f], a.per_state)}
by = collections.defaultdict(list)
for n in sorted(kept):
    by[group(n)].append(n)
sel = {n for g in sorted(by) for n in pick(by[g], a.cap)}


def composition(names):
    cyc = {n: c for n, c in rows}
    have = all(cyc[n] is not None for n in names)
    tot = sum(cyc[n] for n in names) if have else 0
    out = []
    for g in sorted({group(n) for n in names}):
        ns = [n for n in names if group(n) == g]
        share = f' {100 * sum(cyc[n] for n in ns) / tot:5.1f}% of cycles' if have and tot else ''
        out.append(f'  {g:14s} {len(ns):4d}{share}')
    return '\n'.join(out)


print(f'all {len(rows)}:\n{composition([n for n, _ in rows])}', file=sys.stderr)
print(f'selected {len(sel)} (cap {a.cap}, {a.per_state} per blend family, seed {a.seed}):\n'
      f'{composition(sorted(sel))}', file=sys.stderr)
for n in sorted(sel):
    print(n)
