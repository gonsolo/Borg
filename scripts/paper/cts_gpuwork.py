#!/usr/bin/env python3
"""cts_gpuwork.py <deqp.log>...: the unique CTS results over the given logs (e.g. board-cts's 16
fractions) and the passing cases that do GPU work: a case does when its log block records a draw
(a captured or uploaded vertex shader) or creates a compute pipeline."""
import collections
import re
import sys

RES = re.compile(r'  (Pass|NotSupported|Fail|QualityWarning|CompatibilityWarning|InternalError'
                 r'|Crash|Timeout|ResourceError)')
res, draw, comp = {}, set(), set()
for path in sys.argv[1:]:
    case = None
    for line in open(path, errors='replace'):
        if line.startswith("Test case '"):
            case = line[11:line.index("'", 11)]
        elif case is None:
            continue
        elif RES.match(line):
            res.setdefault(case, []).append(line.split()[0])
            case = None
        elif 'borgvk: captured vertex shader (' in line or 'borgvk: uploaded vertex shader (' in line:
            draw.add(case)
        elif 'borgvk: compute shader' in line:
            comp.add(case)
allres = collections.Counter(r for v in res.values() for r in v)
uniq = collections.Counter(v[0] for v in res.values())
print('results', sum(allres.values()), dict(allres))
print('unique cases', len(res), dict(uniq), 'cases seen >1:',
      sum(1 for v in res.values() if len(v) > 1))
p = {c for c, v in res.items() if 'Pass' in v}
print('pass unique', len(p))
print('pass with draw', len(p & draw), 'with compute', len(p & comp), 'either',
      len(p & (draw | comp)))
g = collections.Counter(c.split('.')[1] for c in p & (draw | comp))
for k, n in collections.Counter(c.split('.')[1] for c in p).most_common():
    print(f'  {k:20s} pass {n:6d} gpu {g[k]:6d}')
