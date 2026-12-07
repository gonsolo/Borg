#!/usr/bin/env python3
"""Table of area_units.sh: GF180 mm2 (memory = firtool's mem_* arrays, flip-flops) and
Artix-7 cells from yosys, with and without DSP48s; LUT includes LUTs used as RAM.
Usage: area_units.py <emit dir>"""
import os
import re
import sys


def gf180(path):
    area, mem = {}, 0.0
    for m in re.finditer(r"Chip area for (top )?module '\\(\S+)': ([\d.]+)", open(path).read()):
        area[(m.group(1) or "") + m.group(2)] = float(m.group(3))
    top = next((v for k, v in area.items() if k.startswith("top ")), max(area.values()))
    mem = sum(v for k, v in area.items() if k.startswith("mem_"))
    return top / 1e6, mem / 1e6


def xc7(path):
    cells = {}
    for m in re.finditer(r"^\s+(\d+)\s+(LUT\d|FD\w+|CARRY4|DSP48E1|RAM\w+)\s*$", open(path).read(),
                         re.M):
        cells[m.group(2)] = cells.get(m.group(2), 0) + int(m.group(1))
    pick = lambda p: sum(v for k, v in cells.items() if k.startswith(p))
    ram = sum(v * (4 if k.endswith("M") else 2 if k.endswith("D") else 1)
              for k, v in cells.items() if k.startswith("RAM"))   # LUTs of the SLICEM RAMs
    return pick("LUT") + ram, pick("FD"), pick("DSP"), pick("CARRY4")


def main(root):
    print(f"{'unit':16} {'GF180 mm2':>9} {'memory':>7}   {'LUT':>6} {'FF':>6} {'DSP':>4}"
          f" {'CARRY4':>6}   {'LUT, no DSP':>11}")
    for u in sorted(os.listdir(root)):
        d = os.path.join(root, u)
        if not os.path.exists(os.path.join(d, "gf180.stat")):
            continue
        a, m = gf180(os.path.join(d, "gf180.stat"))
        lut, ff, dsp, carry = xc7(os.path.join(d, "xc7.stat"))
        lut_n = xc7(os.path.join(d, "xc7-nodsp.stat"))[0]
        print(f"{u:16} {a:9.4f} {m:7.4f}   {lut:6} {ff:6} {dsp:4} {carry:6}   {lut_n:11}")


if __name__ == "__main__":
    main(sys.argv[1])
