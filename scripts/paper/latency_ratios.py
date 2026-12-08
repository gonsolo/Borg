#!/usr/bin/env python3
"""latency_ratios.py <latency dir> <ablations.txt>: summed cycles and each ablation's r_c per
simulated memory latency, from the latency stage's sets (<dir>/<design>/lat<L>/summary.tsv;
design "base" is the unchanged one). A workload counts when it passes on both designs (as in
results.py). Per latency: the summed cycles of every design over its passing workloads, and per
ablation r_c by summed cycles / by geometric mean for all CTS cases, per group, the mean of the
CTS group ratios (each group weighted alike), vkcube and vkQuake."""
import os
import sys

sys.dont_write_bytecode = True
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import results as R  # noqa: E402


def main(o, abl):
    names = ['base'] + [w[0] for w in R.names(abl) if os.path.isdir(os.path.join(o, w[0]))]
    lats = sorted(int(d[3:]) for d in os.listdir(os.path.join(o, 'base')) if d.startswith('lat'))
    for lat in lats:
        sets = {n: R.tsv(f'{o}/{n}/lat{lat}/summary.tsv') for n in names}
        tot = {n: sum(int(w['cycles']) for w in s.values() if w['result'] in R.OK
                      and w['kind'] != 'quake-frame') for n, s in sets.items()}
        print(f'latency {lat}: ' + '  '.join(f'{n} {tot[n] / 1e6:.2f}M' for n in names if sets[n]))
        for n in names[1:]:
            if not sets[n]:
                continue
            r, _ = R.ratios(sets['base'], sets[n])
            grp = {g: v for g, v in sorted(r.items()) if g.startswith('cts:')}
            line = f'  {n:16s}'
            if 'cts (all)' in r:
                k, s, g = r['cts (all)']
                line += f' CTS ({k}) {s:.3f}/{g:.3f}'
            line += ''.join(f'  {g[4:]} {v[1]:.3f}/{v[2]:.3f}' for g, v in grp.items())
            if grp:
                line += f'  group mean {sum(v[1] for v in grp.values()) / len(grp):.3f}'
            for g in ('vkcube', 'vkQuake frames'):
                if g in r:
                    line += f'  {g} {r[g][1]:.3f}/{r[g][2]:.3f}'
            print(line)


if __name__ == '__main__':
    main(*sys.argv[1:3])
