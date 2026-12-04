#!/usr/bin/env python3
"""fit.py <summary.tsv> [board frames.tsv]: the cost model on the workload set of one commit.

cycles = c_v V + c_f F + c_t T + c_b B + c_p P + c_i I + c_0 per workload, non-negative least
squares on the relative error (every workload weighs the same), as cost_fit.py, but with an
exact NNLS (Lawson-Hanson). Fits:
  fit-only:  the 122 CTS cases and vkcube at six sizes; vkQuake held out entirely;
  fit+game:  the same plus the vkQuake passes, each frame's passes held out together.
Reports coefficients, leave-one-out and leave-one-group-out errors, and the held-out errors on
the vkQuake passes and frames (simulator) and on the board's frames (spawn view)."""
import os
import sys
from collections import defaultdict

import numpy as np

X = ['V', 'F', 'T', 'B', 'P', 'I']
NAMES = X + ['1']


def nnls(a, b, iters=500):
    """min |a x - b|, x >= 0 (Lawson and Hanson)."""
    n = a.shape[1]
    x = np.zeros(n); p = np.zeros(n, bool)
    w = a.T @ (b - a @ x)
    for _ in range(iters):
        if p.all() or w[~p].max() <= 1e-12 * max(1.0, np.abs(w).max()):
            break
        j = np.argmax(np.where(p, -np.inf, w)); p[j] = True
        while True:
            z = np.zeros(n)
            z[p] = np.linalg.lstsq(a[:, p], b, rcond=None)[0]
            if z[p].min() > 0:
                x = z
                break
            q = p & (z <= 0)
            t = np.min(x[q] / (x[q] - z[q]))
            x = x + t * (z - x)
            p &= x > 1e-12
        w = a.T @ (b - a @ x)
    return x


def fit(x, y):
    return nnls(x / y[:, None], np.ones_like(y))


def stats(e):
    e = 100 * np.abs(np.asarray(e))
    return f'median {np.median(e):5.1f}%  90th {np.percentile(e, 90):5.1f}%  worst {e.max():5.1f}%'


def load(path):
    rows = []
    with open(path) as f:
        head = f.readline().rstrip('\n').split('\t')
        for line in f:
            r = dict(zip(head, line.rstrip('\n').split('\t')))
            for k in ['cycles'] + X:
                r[k] = float(r[k])
            rows.append(r)
    return rows


def vec(r):
    return np.array([r[k] for k in X] + [1.0])


def report(title, train, held, frames, board):
    print(f'\n=== {title}: {len(train)} workloads in the fit ===')
    x = np.array([vec(r) for r in train]); y = np.array([r['cycles'] for r in train])
    c = fit(x, y)
    print('coefficients (cycles per unit): '
          + ', '.join(f'{n} {v:.2f}' for n, v in zip(NAMES, c)))
    share = (x * c).sum(0) / (x @ c).sum()
    print('share of predicted cycles: '
          + ', '.join(f'{n} {100 * s:.1f}%' for n, s in zip(NAMES, share)))
    rel = (x @ c - y) / y
    print(f'fit error            {stats(rel)}')
    # Leave one out; vkQuake passes leave their whole frame out (passes of one frame differ).
    key = lambda r: r.get('frame') or r['name']
    loo = np.zeros(len(y))
    for k in set(map(key, train)):
        m = np.array([key(r) != k for r in train])
        ck = fit(x[m], y[m])
        loo[~m] = (x[~m] @ ck - y[~m]) / y[~m]
    print(f'leave-one-out        {stats(loo)}')
    worst = np.argsort(-np.abs(loo))[:4]
    for i in worst:
        print(f'   {100 * loo[i]:+7.1f}%  {y[i] / 1e6:7.2f}M  {train[i]["name"]}')
    groups = defaultdict(list)
    for i, r in enumerate(train):
        groups[r['group']].append(i)
    print(f'{"group":<16}{"n":>4}  leave-one-out (signed median)  |  leave-group-out')
    for g in sorted(groups):
        ix = np.array(groups[g]); m = np.ones(len(y), bool); m[ix] = False
        cg = fit(x[m], y[m])
        lgo = (x[ix] @ cg - y[ix]) / y[ix]
        print(f'{g:<16}{len(ix):>4}  {stats(loo[ix])} ({100 * np.median(loo[ix]):+.1f}%)'
              f'  |  {stats(lgo)} ({100 * np.median(lgo):+.1f}%)')
    out = {'c': c}
    if held:
        hx = np.array([vec(r) for r in held]); hy = np.array([r['cycles'] for r in held])
        e = (hx @ c - hy) / hy
        print(f'held-out passes ({len(held)})  {stats(e)}  signed median '
              f'{100 * np.median(e):+.1f}%, sum {100 * ((hx @ c).sum() / hy.sum() - 1):+.1f}%')
        for r, ei in zip(held, e):
            print(f'   {100 * ei:+7.1f}%  {r["cycles"] / 1e6:7.3f}M  {r["name"]}')
    pred = {}
    for f, passes in frames.items():   # a frame in the fit: predicted from a fit without it
        m = np.array([r.get('frame') != f for r in train])
        cf = c if m.all() else fit(x[m], y[m])
        pred[f] = sum(vec(r) @ cf for r in passes)
    if frames:
        e = [(pred[f] / sum(r['cycles'] for r in p) - 1) for f, p in frames.items()]
        print(f'sim frames ({len(frames)})  {stats(e)}')
        for (f, p), ei in zip(frames.items(), e):
            print(f'   {100 * ei:+7.1f}%  measured {sum(r["cycles"] for r in p) / 1e6:.3f}M  '
                  f'predicted {pred[f] / 1e6:.3f}M  {f}')
    for f, (cyc, n) in board.items():
        if f in pred:
            print(f'board {f}: {n} frames, measured {cyc / 1e6:.3f}M per frame; predicted '
                  f'{pred[f] / 1e6:.3f}M ({100 * (pred[f] / cyc - 1):+.1f}%); simulator measured '
                  f'{sum(r["cycles"] for r in frames[f]) / 1e6:.3f}M '
                  f'({100 * (sum(r["cycles"] for r in frames[f]) / cyc - 1):+.1f}%)')
    return out


def main():
    rows = load(sys.argv[1])
    board = {}
    if len(sys.argv) > 2 and os.path.exists(sys.argv[2]):
        for line in open(sys.argv[2]):
            w = line.split()
            if w and not w[0].startswith('#'):
                board[w[0]] = (float(w[1]), int(w[2]))
    fr = {r['name']: r['result'].split('+') for r in rows if r['kind'] == 'quake-frame'}
    of = {p: f for f, ps in fr.items() for p in ps}
    base = [r for r in rows if r['kind'] in ('cts', 'vkcube') and r['cycles'] > 0]
    quake = [r for r in rows if r['kind'] == 'quake' and r['cycles'] > 0]
    for r in quake:
        r['frame'] = of.get(r['name'])
    frames = {f: [r for r in quake if r['name'] in ps] for f, ps in fr.items()}
    report('fit-only (CTS + vkcube), vkQuake held out', base, quake, frames, board)
    report('fit+game (CTS + vkcube + vkQuake passes)', base + quake, [], frames, board)


if __name__ == '__main__':
    main()
