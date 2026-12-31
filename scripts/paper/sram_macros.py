#!/usr/bin/env python3
"""SRAM-macro estimate for any PDK with single-port macro LEFs.

Usage: sram_macros.py <tech> <Borg.stat>   (tech: gf180, ihp, asap7)
LEF directories: GF180_SRAM_LEF (default: the checkout's gf180mcu), IHP_PDK (ihp-sg13g2),
ASAP7_SRAM_LEF (asap7_sram_0p0's generated/LEF).
Arrays in macros: the memory unit's load and varying caches, the instruction cache with its line
state (one 512x47 array). Two mappings per array:
  rule: the PDK's narrowest macros, smallest depth >= the array's, ceil(W/w) of them
  best: the least outline area of real macros covering depth x width (any mix, depth stacked)
GF180 has only x8 macros, so there both are the same.
"""
import glob
import math
import os
import re
import sys

E = os.environ.get
GF180 = os.path.join(os.path.dirname(os.path.abspath(__file__)), '../../asic/wafer.space/gf180mcu/'
                     'gf180mcuD/libs.ref/gf180mcu_fd_ip_sram/lef')
PDK = {
    'gf180': (E('GF180_SRAM_LEF', GF180) + '/*.lef', r'sram(\d+)x(\d+)m8wm1', lambda d, w: (d, w)),
    'ihp': (E('IHP_PDK', '') + '/libs.ref/sg13g2_sram/lef/RM_IHPSG13_1P_*.lef',
            r'1P_(\d+)x(\d+)_', lambda d, w: (d, w)),
    'asap7': (E('ASAP7_SRAM_LEF', '') + '/srambank_*.lef', r'srambank_(\d+)x4x(\d+)_',
              lambda r, w: (4 * r, w)),   # rows x 4 = words
}
# name -> (depth, width, flip-flop modules in Borg.stat)
ARRAYS = {
    'load cache data': (64, 128, ['lcData_64x128']),
    'load cache tags': (64, 30, ['lcMeta_64x30']),
    'varying cache': (128, 134, ['fcMem_128x134']),
    'instruction cache': (512, 47, ['instructionMemory_512x32', 'lineHit_lines_512x15']),
}


def macros(tech):
    pat, rx, dw = PDK[tech]
    out = {}
    for f in glob.glob(pat):
        n = os.path.basename(f)[:-4]
        m = re.search(rx, n)
        s = re.search(r'^\s*SIZE\s+([\d.]+)\s+BY\s+([\d.]+)', open(f).read(), re.M)
        d, w = dw(int(m.group(1)), int(m.group(2)))
        a = float(s.group(1)) * float(s.group(2))
        if (d, w) not in out or a < out[(d, w)][1]:
            out[(d, w)] = (n, a)
    return out   # (depth, width) -> (name, um^2)


def rule(ms, D, W):
    wmin = min(w for _, w in ms)
    d = min(d for d, w in ms if w == wmin and d >= D)
    n = math.ceil(W / wmin)
    return n * ms[(d, wmin)][1], f'{n} x {ms[(d, wmin)][0]}'


def best(ms, D, W):
    # min-cost cover of W bits; a macro of depth d < D is stacked ceil(D/d) times
    opts = [(w, math.ceil(D / d) * a, f'{math.ceil(D / d)}x{n}' if d < D else n)
            for (d, w), (n, a) in ms.items()]
    top = W + max(w for w, _, _ in opts)
    cost = [0.0] + [math.inf] * top
    pick = [None] * (top + 1)
    for b in range(1, top + 1):
        for w, a, n in opts:
            c = cost[max(0, b - w)] + a
            if c < cost[b]:
                cost[b], pick[b] = c, (w, n)
    b = min(range(W, top + 1), key=lambda x: cost[x])
    area, used = cost[b], []
    while b > 0:
        w, n = pick[b]
        used.append(n)
        b = max(0, b - w)
    names = {n: used.count(n) for n in used}
    return area, ' + '.join(f'{c} x {n}' for n, c in sorted(names.items()))


def stat_areas(path):
    return {m.group(1): float(m.group(2)) for m in re.finditer(
        r"Chip area for module '\\(\S+)': ([\d.]+)", open(path).read())}


def estimate(tech, stat):
    """{array: (flop um2, rule um2, rule text, best um2, best text)}"""
    ms, fl = macros(tech), stat_areas(stat)
    if not ms:
        sys.exit(f'sram_macros.py: no {tech} macros in {PDK[tech][0]}')
    out = {}
    for k, (D, W, mods) in ARRAYS.items():
        f = sum(fl[m] for m in mods)
        out[k] = (f, *rule(ms, D, W), *best(ms, D, W))
    return out


def deltas(tech, stat, how):
    """(memory unit, instruction cache) flip-flop minus macro area in mm2; how: rule or best."""
    e, i = estimate(tech, stat), 1 if how == 'rule' else 3
    mem = sum(max(0, e[k][0] - e[k][i]) for k in e if k != 'instruction cache')
    ic = max(0, e['instruction cache'][0] - e['instruction cache'][i])
    return mem / 1e6, ic / 1e6


def main(tech, stat):
    ms, e = macros(tech), estimate(tech, stat)
    fl = stat_areas(stat)
    print(f'# {tech}: {len(ms)} single-port macros from {PDK[tech][0]}')
    wmin = min(w for _, w in ms)
    print('# um2 per bit, narrowest macros (x%d): ' % wmin + ', '.join(
        f'{d} words {ms[(d, w)][1] / (d * w):.4g}' for d, w in sorted(ms) if w == wmin))
    print('# um2 per bit, widest macro per depth: ' + ', '.join(
        f'{d}x{w} {ms[(d, w)][1] / (d * w):.4g}' for d, w in sorted(
            max(((d, w) for d, w in ms if d == dd), key=lambda x: x[1])
            for dd in sorted({d for d, _ in ms}))))
    print(f'# flip-flop array um2 per bit (lcData_64x128): {fl["lcData_64x128"] / (64 * 128):.4g}')
    print(f'{"array":18} {"flops mm2":>9} {"rule mm2":>9} {"best mm2":>9} {"rule/best":>9}  '
          'rule macros | best macros')
    t = [0.0, 0.0, 0.0]
    for k, (f, ra, rn, ba, bn) in e.items():
        t = [t[0] + f, t[1] + ra, t[2] + ba]
        print(f'{k:18} {f / 1e6:9.4f} {ra / 1e6:9.4f} {ba / 1e6:9.4f} {ra / ba - 1:+9.1%}  '
              f'{rn} | {bn}')
    print(f'{"total":18} {t[0] / 1e6:9.4f} {t[1] / 1e6:9.4f} {t[2] / 1e6:9.4f} '
          f'{t[1] / t[2] - 1:+9.1%}')


if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2])
