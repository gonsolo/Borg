#!/usr/bin/env python3
"""tables.py area <area_asic.txt | area_fpga.py output> <csv>: an area table as CSV.
tables.py cts <board-cts dir> <csv>: per fraction of the board's conformance run: result and the
Passed, Failed, Not supported and Warnings counts of deqp-vk's summary, and the totals."""
import csv
import glob
import os
import re
import sys

STATS = ['Passed', 'Failed', 'Not supported', 'Warnings']


def area(txt, out):
    lines = [l.rstrip('\n') for l in open(txt) if l.strip()]
    if lines[0].startswith('Unit (mm2)'):
        head = ['unit', 'logic_mm2', 'memory_mm2', 'total_mm2', 'total_pct']
    else:
        head = ['unit', 'LUT', 'FF', 'RAMB36', 'RAMB18', 'DSP', 'LUT_pct']
    rows = [[l[:48].strip()] + l[48:].split() for l in lines[1:]]
    with open(out, 'w', newline='') as f:
        csv.writer(f).writerows([head] + rows)


def cts(d, out):
    rows, tot = [], [0] * len(STATS)
    for i in range(16):
        f = os.path.join(d, f'f{i}')
        res = open(os.path.join(f, 'result')).read().strip() if os.path.exists(
            os.path.join(f, 'result')) else 'missing'
        n = [0] * len(STATS)
        for log in glob.glob(os.path.join(f, 'deqp.log')):
            for line in open(log, errors='replace'):
                m = re.match(r'\s+(Passed|Failed|Not supported|Warnings):\s+(\d+)/', line)
                if m:
                    n[STATS.index(m.group(1))] = int(m.group(2))
        tot = [a + b for a, b in zip(tot, n)]
        rows.append([i, res] + n)
    rows.append(['all', 'ok' if all(r[1] == 'ok' for r in rows) else 'bad'] + tot)
    with open(out, 'w', newline='') as f:
        csv.writer(f).writerows([['fraction', 'result'] + STATS] + rows)


if __name__ == '__main__':
    {'area': area, 'cts': cts}[sys.argv[1]](*sys.argv[2:4])
