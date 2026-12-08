#!/usr/bin/env python3
"""cost_loo_blend.py <summary.tsv>: fit.py's leave-one-out error over the CTS and vkcube
workloads, without the pipeline (blend-state) cases, and with one pipeline case kept in the fit:
how much the many near-identical blend cases weigh on the cost model."""
import os
import sys

import numpy as np

sys.dont_write_bytecode = True
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import fit as F  # noqa: E402


def loo(x, y):
    e = np.zeros(len(y))
    for i in range(len(y)):
        m = np.ones(len(y), bool)
        m[i] = False
        e[i] = (x[i] @ F.fit(x[m], y[m]) - y[i]) / y[i]
    return e


rows = [r for r in F.load(sys.argv[1]) if r['kind'] in ('cts', 'vkcube') and r['cycles'] > 0]
x = np.array([F.vec(r) for r in rows])
y = np.array([r['cycles'] for r in rows])
g = np.array([r['group'] for r in rows])
e = loo(x, y)
print('all', F.stats(e))
print('without pipeline', F.stats(e[g != 'pipeline']))
keep = g != 'pipeline'
keep[np.where(g == 'pipeline')[0][0]] = True
print(f'fit with one pipeline case ({keep.sum()} workloads)', F.stats(loo(x[keep], y[keep])),
      'coef', np.round(F.fit(x[keep], y[keep]), 2))
