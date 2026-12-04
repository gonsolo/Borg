#!/usr/bin/env python3
"""predict.py <baseline summary.tsv> <variant summary.tsv>...: each variant's cycles
predicted by the baseline's fit (CTS + vkcube, fit.py's fit-only coefficients) from the
variant's own event counts (V, F, T, B, P, I: an ablation moves work into instructions).
Per variant: the measured and predicted cycle ratio to the baseline (summed and geometric mean
over the workloads both ran) and the per-workload error of the prediction."""
import os
import sys

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from fit import fit, load, vec   # noqa: E402


def main(base_path, variants):
    base = {r['name']: r for r in load(base_path)
            if r['kind'] in ('cts', 'vkcube', 'quake') and r['cycles'] > 0}
    train = [r for r in base.values() if r['kind'] in ('cts', 'vkcube')]
    c = fit(np.array([vec(r) for r in train]), np.array([r['cycles'] for r in train]))
    print('coefficients: ' + ', '.join(f'{v:.2f}' for v in c) + '  (V F T B P I 1)')
    for path in variants:
        name = os.path.basename(os.path.dirname(os.path.dirname(os.path.abspath(path))))
        rows = [r for r in load(path) if r['name'] in base and r['cycles'] > 0
                and r['result'] in ('Pass', '0', 'same')]
        print(f'\n== {name}: {len(rows)} workloads ({path})')
        for g in sorted({r['kind'] for r in rows}) + ['all']:
            sel = [r for r in rows if g in ('all', r['kind'])]
            m = np.array([r['cycles'] for r in sel])
            b = np.array([base[r['name']]['cycles'] for r in sel])
            p = np.array([vec(r) @ c for r in sel])
            pb = np.array([vec(base[r['name']]) @ c for r in sel])
            e = 100 * np.abs(p / m - 1)
            print(f'  {g:<7}{len(sel):>4}  measured x{m.sum() / b.sum():.3f} (geo '
                  f'x{np.exp(np.mean(np.log(m / b))):.3f})  predicted x{p.sum() / pb.sum():.3f}'
                  f' (geo x{np.exp(np.mean(np.log(p / pb))):.3f})  error median '
                  f'{np.median(e):.1f}% 90th {np.percentile(e, 90):.1f}% worst {e.max():.1f}%')
        dI = sum(r['I'] for r in rows) / sum(base[r['name']]['I'] for r in rows)
        dF = sum(r['F'] for r in rows) / max(sum(base[r['name']]['F'] for r in rows), 1)
        dT = sum(r['T'] for r in rows) / max(sum(base[r['name']]['T'] for r in rows), 1)
        print(f'  counts vs baseline: I x{dI:.3f}, F x{dF:.3f}, T x{dT:.3f}')


if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2:])
