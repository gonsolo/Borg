#!/usr/bin/env python3
"""The ablations' verdicts under the area of several technologies (r_c as results.py).

Usage: verdicts_tech.py <run dir> <ablations.txt> [tech=root ...] [board=<file>]
Techs default to the directories of <run dir>/area-tech. A root holds base/Borg.stat and, per
ablation, <name>/var/Borg.stat and <name>/base/Borg.stat (area_asic.sh, area_incr.sh). A tech named
<pdk>-<variant> (e.g. asap7-qn) takes the macros of <pdk>. SRAM: sram_macros.py, 'rule' (the
narrowest macros) and 'best' (real macros). board: lines "<base|ablation> <cycles per frame>".
A verdict: pays if r_c r_a > 1.05 by sums and by geometric mean, loses if both < 0.95.
"""
import os
import sys

sys.dont_write_bytecode = True
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import area_asic as A  # noqa: E402
import results as R  # noqa: E402
import sram_macros as S  # noqa: E402

DEV = {'LUT': 133800, 'FF': 267600, 'RAMB36': 365, 'RAMB18': 730, 'DSP': 740}  # XC7A200T
W = {k: DEV['LUT'] / v for k, v in DEV.items()}


def leq(d):
    return sum(W[k] * d[k] for k in W)


def total(stat):
    """Borg's area in mm2 from a merged stat (area_asic.txt rounds to 0.001 mm2)."""
    return A.total(A.parse(stat), 'Borg')[0] / 1e6


def shares(roots):
    """Per-unit share of the measured design, flip-flop arrays, as area_asic.py's rows."""
    cols = {}
    for t, root in roots.items():
        mods = A.parse(f'{root}/base/Borg.stat')
        borg, bmem = A.total(mods, 'Borg')
        rows, used = [], [0.0, 0.0]
        for row, parts in A.ROWS:
            a = m = 0.0
            for mod, n in parts:
                x, y = (mods[mod[:-1]][0], 0.0) if mod.endswith('/') else A.total(mods, mod)
                a, m = a + n * x, m + n * y
            used = [used[0] + a, used[1] + m]
            rows.append((row.split(':')[0], a / borg, m / borg))
        rows.append(('Other (glue)', (borg - used[0]) / borg, (bmem - used[1]) / borg))
        rows.append(('Borg (mm2; memory share)', borg / 1e6, bmem / borg))
        cols[t] = rows
    ts = list(cols)
    print(f'{"unit: % of Borg (memory arrays %)":34}' + ''.join(f'{t:>18}' for t in ts))
    for i, (row, _, _) in enumerate(cols[ts[0]]):
        k = 1 if row.startswith('Borg') else 100
        print(f'{row:34}' + ''.join(
            f'{k * cols[t][i][1]:10.{4 if k == 1 else 1}f} ({100 * cols[t][i][2]:4.1f}%)'
            for t in ts))


def area_ratios(run, names, roots):
    """ablation -> {measure: r_a}; measures '<tech> ff', '<tech> rule', '<tech> best', fpga."""
    out = {n: {} for n in names}
    base = {}
    for t, root in roots.items():
        a0 = total(f'{root}/base/Borg.stat')
        stat = f'{root}/base/Borg.stat'
        pdk = t.split('-')[0]
        base[t] = (a0, {h: S.deltas(pdk, stat, h) for h in ('rule', 'best')})
        for n in names:
            dg = total(f'{root}/{n}/var/Borg.stat') - total(f'{root}/{n}/base/Borg.stat')
            out[n][f'{t} ff'] = (a0 + dg) / a0
            for h in ('rule', 'best'):
                if pdk == 'gf180' and h == 'best':
                    continue   # only x8 macros: best = rule
                dm, di = base[t][1][h]
                m0 = a0 - dm - di
                out[n][f'{t} {h}'] = (m0 + dg + (dm if n == 'no-caches' else 0)) / m0
    fa0 = R.fpga(f'{run}/bitstream/utilization_hier.rpt')
    for n in names:
        fa = R.fpga(f'{run}/ablations/{n}/vivado/utilization_hier.rpt')
        if fa and fa0:
            out[n]['fpga LUT'] = fa['LUT'] / fa0['LUT']
            out[n]['fpga LUTeq'] = leq(fa) / leq(fa0)
    return out, base


def rows(run, w, base, board):
    n, extra, d = w[0], w[4], f'{run}/ablations/{w[0]}'
    r, _ = R.ratios(base, R.tsv(f'{d}/set/summary.tsv'))
    if extra != '-':
        x, _ = R.ratios(R.tsv(f'{run}/ablations/base-{extra[:-4]}/summary.tsv'),
                        R.tsv(f'{d}/extra/summary.tsv'))
        if 'cts (all)' in x:
            r[f'{extra[:-4]} ({x["cts (all)"][0]} cases)'] = x['cts (all)']
    out = [(g, s, gm) for g, (_, s, gm) in sorted(r.items())]
    if n in board and 'base' in board:
        out.append(('vkQuake, board', board[n] / board['base'], board[n] / board['base']))
    return out


def verdict(s, g):
    return 'pays' if min(s, g) > 1.05 else 'loses' if max(s, g) < 0.95 else 'near'


def main(run, abl, roots, board):
    ws = R.names(abl)
    names = [w[0] for w in ws]
    ra, ab = area_ratios(run, names, roots)
    ms = list(next(iter(ra.values())))
    print('# Base areas (mm2): ' + '; '.join(
        f'{t} {a:.3f} flip-flops, {a - sum(d["rule"]):.3f} rule SRAM, '
        f'{a - sum(d["best"]):.3f} best SRAM' for t, (a, d) in ab.items()))
    print('# SRAM deltas (flip-flop minus macro, mm2; memory unit, instruction cache): '
          + '; '.join(f'{t} rule {d["rule"][0]:.4f} {d["rule"][1]:.4f} best {d["best"][0]:.4f} '
                      f'{d["best"][1]:.4f}' for t, (a, d) in ab.items()))
    print('\n## Per-unit area of the measured design, flip-flop arrays\n')
    shares(roots)
    print('\n## r_a (ablated over measured design)\n')
    print(f'{"ablation":16}' + ''.join(f'{m:>15}' for m in ms))
    for n in names:
        print(f'{n:16}' + ''.join(f'{ra[n].get(m, float("nan")):15.4f}' for m in ms))
    base = R.tsv(f'{run}/workloads/summary.tsv')
    print('\n## r_c r_a: sums/geometric mean, verdict (P pays, L loses, . near break-even)\n')
    mark = {'pays': 'P', 'loses': 'L', 'near': '.'}
    rs = {w[0]: rows(run, w, base, board) for w in ws}
    for n in names:
        print(f'### {n}: {R.TITLES.get(n, n)}')
        print(f'{"workload":26}{"r_c":>13}' + ''.join(f'{m:>15}' for m in ms if m in ra[n]))
        for lab, s, g in rs[n]:
            x = [(s * ra[n][m], g * ra[n][m]) for m in ms if m in ra[n]]
            print(f'{lab:26}{s:6.3f}/{g:6.3f}' + ''.join(
                f'  {a:.3f}/{b:.3f} {mark[verdict(a, b)]}' for a, b in x))
        print()
    print('## Verdicts that differ from GF180 with the same storage (ff vs gf180 ff, '
          'SRAM vs gf180 rule) or from the FPGA in LUT-equivalents\n')
    for n in names:
        for lab, s, g in rs[n]:
            v = {m: verdict(s * ra[n][m], g * ra[n][m]) for m in ms if m in ra[n]}
            for m in v:
                ref = 'gf180 ff' if m.endswith('ff') else 'gf180 rule'
                if m.startswith(('gf180', 'fpga')) or ref not in v or v[m] == v[ref]:
                    continue
                print(f'{n:15} {lab:26} {m:11} {v[m]:5} (GF180 {v[ref]}, '
                      f'FPGA LUT-eq {v.get("fpga LUTeq", "-")})')


if __name__ == '__main__':
    run, abl = sys.argv[1:3]
    kv = dict(a.split('=', 1) for a in sys.argv[3:])
    bf = kv.pop('board', None)
    board = {}
    if bf and os.path.exists(bf):
        board = {l.split()[0]: float(l.split()[1]) for l in open(bf)
                 if l.strip() and l[0] != '#'}
    t = os.path.join(run, 'area-tech')
    ds = sorted(d for d in os.listdir(t) if os.path.isdir(os.path.join(t, d))) if not kv else []
    roots = kv or {d: os.path.join(t, d) for d in sorted(ds, key=lambda d: d != 'gf180')}
    main(run, abl, roots, board)
