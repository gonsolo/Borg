#!/usr/bin/env python3
"""results.py <run dir> <ablations.txt> [csv]: the ablation table: area and cycle ratios of each
ablation against the baseline, and r_c * r_a (Markdown on stdout, one CSV row per group).

Cycles: the workload sets' summary.tsv of the baseline (workloads/) and of each ablation
(ablations/<name>/set/, and extra/ against ablations/base-<list>/); a workload counts when it
passes (CTS Pass, vkcube exit 0, vkQuake memories as captured) on both. Per group: n, the ratio
of summed cycles and the geometric mean of the per-workload ratios. Area: GF180 cell area of
Borg (base run + the variant's change against the base synthesized on the same module set) and
Artix-7 LUTs of Borg. r_a = ablated / full; a unit pays for itself on a group and technology when
r_c * r_a > 1."""
import csv
import math
import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import area_fpga  # noqa: E402

TITLES = {
    'msaa-multipass': 'Multi-pass MSAA instead of per-sample tiles',
    'tex-software': 'Software sampling instead of the texture unit',
    'no-caches': 'No caches in the memory unit',
    'no-rast': 'Raster program on the core instead of the raster unit',
    'setup-mem': 'Setup program from memory instead of a ROM',
}
OK = ('Pass', '0', 'same')


def tsv(path):
    if not os.path.exists(path):
        return {}
    lines = open(path).read().splitlines()
    head = lines[0].split('\t')
    rows = {}
    for line in lines[1:]:
        w = dict(zip(head, line.split('\t')))
        rows[(w['kind'], w['name'])] = w
    return rows


def group_of(kind, w):
    if kind == 'cts':
        return 'cts:' + w['group']
    return {'vkcube': 'vkcube', 'quake-frame': 'vkQuake frames'}.get(kind)


def passes(base, var, p):
    b, v = base.get(('quake', p)), var.get(('quake', p))
    return b is not None and v is not None and b['result'] in OK and v['result'] in OK


def ratios(base, var):
    """group -> (n, sum ratio, geomean ratio), and the workloads failing only on the variant."""
    acc, fails = {}, []
    for key, b in base.items():
        g = group_of(key[0], b)
        v = var.get(key)
        if g is None or v is None:
            continue
        if key[0] == 'quake-frame':
            ok = all(passes(base, var, p) for p in b['result'].split('+'))
        else:
            ok = b['result'] in OK and v['result'] in OK
            if b['result'] in OK and v['result'] not in OK:
                fails.append((key[1], v['result']))
        cb, cv = int(b['cycles']), int(v['cycles'])
        if not ok or not cb or not cv:
            continue
        for gg in [g] + (['cts (all)'] if key[0] == 'cts' else []):
            a = acc.setdefault(gg, [0, 0, 0, 0.0])
            a[0] += 1; a[1] += cb; a[2] += cv; a[3] += math.log(cv / cb)
    return {g: (a[0], a[2] / a[1], math.exp(a[3] / a[0])) for g, a in acc.items()}, fails


def gf180(p):
    """(total, logic, memory) mm2 of Borg from area_asic.txt."""
    if not os.path.exists(p):
        return None
    for line in open(p):
        if line.startswith('Borg total'):
            w = line.split()
            return float(w[-2]), float(w[-4]), float(w[-3])
    return None


def fpga(rpt):
    if not os.path.exists(rpt):
        return None
    t = area_fpga.parse(rpt)
    top = next(k for k in t if k.endswith('/b') or k == 'b')
    return dict(zip(('LUT', 'FF', 'RAMB36', 'RAMB18', 'DSP'), t[top]))


def wns(rpt):
    """WNS of the core clock (_mmcm_CLKOUT0) in Vivado's timing summary."""
    if not os.path.exists(rpt):
        return None
    on = False
    for line in open(rpt):
        on = on or 'Intra Clock Table' in line
        if on and line.split()[:1] == ['_mmcm_CLKOUT0']:
            return float(line.split()[1])
    return None


def names(path):
    text = re.sub(r'\\\n', ' ', open(path).read())
    return [w.split() for w in text.splitlines() if w.strip() and not w.startswith('#')]


def main(o, abl, csv_path=None):
    base = tsv(f'{o}/workloads/summary.tsv')
    ga0 = gf180(f'{o}/area/gf180-default/out/area_asic.txt')
    fa0 = fpga(f'{o}/bitstream/utilization_hier.rpt')
    rows = []
    print('# Ablations: area, cycles, r_c * r_a\n')
    print(f'Baseline: GF180 {ga0} mm2 (total, logic, memory); Artix-7 {fa0}; WNS _mmcm_CLKOUT0 '
          f'{wns(f"{o}/bitstream/timing.rpt")} ns\n')
    for w in names(abl):
        n, extra, d = w[0], w[4], f'{o}/ablations/{w[0]}'
        gv, gb = gf180(f'{d}/gf180/var/area_asic.txt'), gf180(f'{d}/gf180/base/area_asic.txt')
        ga = tuple(x + y - z for x, y, z in zip(ga0, gv, gb)) if gv and gb and ga0 else None
        fa = fpga(f'{d}/vivado/utilization_hier.rpt')
        ra_g = ga[0] / ga0[0] if ga else None
        ra_f = fa['LUT'] / fa0['LUT'] if fa and fa0 else None
        print(f'## {n}: {TITLES.get(n, n)}\n')
        if ga:
            print(f'GF180: {ga[0]:.3f} mm2 against {ga0[0]:.3f}: {100 * (ra_g - 1):+.1f}% '
                  f'(logic {ga[1] - ga0[1]:+.3f}, memory {ga[2] - ga0[2]:+.3f} mm2)')
        if ra_f:
            dd = {k: fa[k] - fa0[k] for k in fa}
            print(f'Artix-7: {fa["LUT"]:.0f} LUTs against {fa0["LUT"]:.0f}: '
                  f'{100 * (ra_f - 1):+.1f}%; FF {dd["FF"]:+.0f}, RAMB36 {dd["RAMB36"]:+g}, '
                  f'RAMB18 {dd["RAMB18"]:+g}, DSP {dd["DSP"]:+.0f}; WNS _mmcm_CLKOUT0 '
                  f'{wns(f"{d}/vivado/timing.rpt")} ns')
        r, fails = ratios(base, tsv(f'{d}/set/summary.tsv'))
        if extra != '-':
            x, f2 = ratios(tsv(f'{o}/ablations/base-{extra[:-4]}/summary.tsv'),
                           tsv(f'{d}/extra/summary.tsv'))
            if 'cts (all)' in x:
                r[f'{extra[:-4]} ({x["cts (all)"][0]} cases)'] = x['cts (all)']
            fails += f2
        print('\n| group | n | r_c (sum) | r_c (geomean) | r_c r_a GF180 | r_c r_a Artix-7 |')
        print('|---|---:|---:|---:|---:|---:|')
        for g, (k, rs, rg) in sorted(r.items()):
            pg = f'{rs * ra_g:.3f}' if ra_g else '-'
            pf = f'{rs * ra_f:.3f}' if ra_f else '-'
            print(f'| {g} | {k} | {rs:.3f} | {rg:.3f} | {pg} | {pf} |')
            rows.append([n, g, k, f'{rs:.4f}', f'{rg:.4f}', f'{ra_g:.4f}' if ra_g else '',
                         f'{ra_f:.4f}' if ra_f else ''])
        if fails:
            print(f'\nFail on the variant, Pass on the baseline ({len(fails)}): '
                  + ', '.join(f'{a} ({b})' for a, b in sorted(fails)))
        print()
    if csv_path:
        with open(csv_path, 'w', newline='') as f:
            c = csv.writer(f)
            c.writerow(['ablation', 'group', 'n', 'r_c_sum', 'r_c_geomean', 'r_a_gf180',
                        'r_a_artix7'])
            c.writerows(rows)


if __name__ == '__main__':
    main(*sys.argv[1:4])
