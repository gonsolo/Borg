#!/usr/bin/env python3
"""Fit cycles = c_v V + c_f F + c_t T + c_b B + c_p P + c_i I + c_0 to timeline recordings.

Usage: cost_fit.py <dir with *.tl> [more dirs]   (direct_sim DIRECT_TIMELINE recordings)
Per recording: V vertex shader runs (one per triangle), F quads to the edge test, T texture
requests (one per quad), B blended tile writes, P tile visits, I shader instructions issued;
cycles = sequencer busy.
Prints the coefficients, the fit error and the leave-one-out error.
"""
import glob
import os
import struct
import sys

import numpy as np

REC = struct.Struct('<Q28H3I5H2x')
T_BUSY, T_ISSUED, T_TEXREQ = 1, 6, 20   # record indices: cycle, n[0..27], fsm, tile, draw, ...
TILE, QUADS, VS, BLENDS = 30, 32, 34, 36
NAMES = ['V', 'F', 'T', 'B', 'P', 'I', '1']


def counts(path):
    data = open(path, 'rb').read()
    if not data or len(data) % REC.size:
        return None
    cyc = v = f = t = b = p = ins = 0
    last = None
    for i in range(0, len(data), REC.size):
        r = REC.unpack_from(data, i)
        cyc += r[T_BUSY]; ins += r[T_ISSUED]; t += r[T_TEXREQ]
        f += r[QUADS]; v += r[VS]; b += r[BLENDS]
        if r[T_BUSY] and r[TILE] != last:
            p += 1; last = r[TILE]
    return cyc, [v, f, t, b, p, ins, 1]


def fit(x, y):
    """Least squares on the relative error (each workload counts the same), every coefficient
    >= 0: drop the most negative one and refit."""
    keep = list(range(x.shape[1]))
    x, y = x / y[:, None], np.ones_like(y)
    while True:
        c, *_ = np.linalg.lstsq(x[:, keep], y, rcond=None)
        if c.min() >= 0:
            full = np.zeros(x.shape[1]); full[keep] = c
            return full
        keep.pop(int(np.argmin(c)))


def main(dirs):
    rows = []
    for d in dirs:
        for p in sorted(glob.glob(os.path.join(d, '*.tl'))):
            c = counts(p)
            if c and c[0]:
                rows.append((os.path.basename(p)[:-3], *c))
    names = [r[0] for r in rows]
    y = np.array([r[1] for r in rows], float)
    x = np.array([r[2] for r in rows], float)
    c = fit(x, y)
    rel = np.abs(x @ c - y) / y
    loo = []
    for i in range(len(y)):
        m = np.arange(len(y)) != i
        loo.append(abs(x[i] @ fit(x[m], y[m]) - y[i]) / y[i])
    loo = np.array(loo)
    print(f'{len(y)} recordings, {y.sum() / 1e6:.1f}M cycles')
    print('coefficients (cycles per unit): '
          + ', '.join(f'{n} {v:.1f}' for n, v in zip(NAMES, c)))
    print(f'fit error: median {100 * np.median(rel):.1f}%, '
          f'90th {100 * np.percentile(rel, 90):.1f}%')
    print(f'leave-one-out: median {100 * np.median(loo):.1f}%, '
          f'90th {100 * np.percentile(loo, 90):.1f}%')
    share = (x * c).sum(0) / (x @ c).sum()
    print('share of predicted cycles: ' + ', '.join(f'{n} {100 * s:.0f}%'
                                                   for n, s in zip(NAMES, share)))
    groups = {}
    for i, n in enumerate(names):
        g = n.split('.')[1] if n.startswith('dEQP-VK.') else n.rstrip('0123456789x')
        groups.setdefault(g, []).append(loo[i])
    print('leave-one-out by group (n, median, max):')
    for g, e in sorted(groups.items()):
        print(f'  {g:14} {len(e):4d} {100 * np.median(e):6.1f}% {100 * max(e):6.1f}%')
    worst = np.argsort(-loo)[:5]
    print('worst (leave-one-out):')
    for i in worst:
        print(f'  {100 * loo[i]:6.1f}%  {y[i] / 1e6:7.2f}M  {names[i][:76]}')


if __name__ == '__main__':
    main(sys.argv[1:])
