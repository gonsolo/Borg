#!/usr/bin/env python3
"""summary.py <set dir> [frames.txt]: per-workload sums of set.sh's timelines (summary.tsv) and
the group totals and geometric means (stdout).

Per workload: cycles = sequencer busy; core running, flusher busy, DMA, memory busy, issued
instructions (I), texture requests (T), quads to the edge test (F), of them empty, vertex shader
runs (V), tile writes, blended tile writes (B), tile visits (P). vkQuake: one row per pass and,
with frames.txt (<frame> <pass>...), one per frame."""
import glob
import math
import os
import sys
from collections import defaultdict

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from tl import COLS, sums  # noqa: E402


def results(o):
    res = {}
    for f in glob.glob(os.path.join(o, '*.res')):
        for line in open(f):
            w = line.split()
            if len(w) >= 2:
                res[w[-1]] = ' '.join(w[:-1])
    return res


def main(o, fpath=None):
    res = results(o)
    rows = []
    for kind in ['cts', 'vkcube', 'quake']:
        for p in sorted(glob.glob(os.path.join(o, 'tl', kind, '*.tl'))):
            name = os.path.basename(p)[:-3]
            group = name.split('.')[1] if kind == 'cts' else kind
            rows.append((kind, group, name, res.get(name, '?'), sums(p)))
    frames = defaultdict(list)
    if fpath and os.path.exists(fpath):
        for line in open(fpath):
            w = line.split()
            if len(w) >= 2 and not line.startswith('#'):
                frames[w[0]] += w[1:]
    byname = {r[2]: r for r in rows}
    for f, passes in sorted(frames.items()):
        if all(p in byname for p in passes):
            s = dict.fromkeys(COLS, 0)
            for p in passes:
                for k in COLS:
                    s[k] += byname[p][4][k]
            rows.append(('quake-frame', 'quake-frame', f, '+'.join(passes), s))
    with open(os.path.join(o, 'summary.tsv'), 'w') as t:
        t.write('\t'.join(['kind', 'group', 'name', 'result'] + COLS) + '\n')
        for k, g, n, r, s in rows:
            t.write('\t'.join([k, g, n, r] + [str(s[c]) for c in COLS]) + '\n')
    bad = [(n, r) for k, g, n, r, s in rows
           if k != 'quake-frame' and r not in ('Pass', '0', 'same')]
    print(f'{len(rows)} rows in summary.tsv; not Pass / exit 0 / same memory: {len(bad)}')
    for n, r in bad:
        print(f'  {r}: {n}')
    groups = defaultdict(list)
    for k, g, n, r, s in rows:
        groups[g if k != 'cts' else 'cts:' + g].append(s)
        if k == 'cts':
            groups['cts (all)'].append(s)
    print(f'\n{"group":<26}{"n":>4}{"cycles":>14}{"geomean":>12}{"core":>13}{"flush":>13}'
          f'{"issued":>13}')
    for g in sorted(groups):
        v = groups[g]
        cyc = [s['cycles'] for s in v if s['cycles']]
        gm = math.exp(sum(map(math.log, cyc)) / len(cyc)) if cyc else 0
        tot = lambda c: sum(s[c] for s in v)  # noqa: E731
        print(f'{g:<26}{len(v):>4}{tot("cycles"):>14,}{gm:>12,.0f}{tot("core"):>13,}'
              f'{tot("flush"):>13,}{tot("I"):>13,}')
    print('\nvkcube: frame (busy), flusher, core; flusher cycles per 4x4 tile')
    for k, g, n, r, s in rows:
        if k == 'vkcube':
            w, h = map(int, n[6:].split('x'))
            tiles = (w // 4) * ((h + 3) // 4)
            print(f'  {n:<16}{s["cycles"]:>12,}{s["flush"]:>12,}{s["core"]:>12,}'
                  f'{s["flush"] / tiles:>8.1f}')


if __name__ == '__main__':
    main(*sys.argv[1:3])
