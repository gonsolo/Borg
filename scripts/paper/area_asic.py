#!/usr/bin/env python3
"""Area per unit from a hierarchical yosys 'stat -liberty' (area_asic.sh).

Usage: area_asic.py Borg.stat [um2]   (um2: areas in um^2, for small nodes such as ASAP7)
Rows follow area_fpga.py; a unit is a module with all its submodules, times its instance count.
Memory = firtool's memory arrays (NAME_<depth>x<width>), flip-flops here, block RAM on the FPGA.
"""
import re
import sys

# table row -> (module, instances) under Borg, as in area_fpga.py
ROWS = [
    ("Shader core: 4 lanes, fetch, exec mask, exp/log",
     [("BorgLane", 4), ("Fetch", 1), ("ExecMask", 1), ("ExpLogUnit", 1), ("BorgCore/", 1)]),
    ("Raster unit: edge planes, coverage, depth", [("RasterUnit", 1)]),
    ("Texture unit", [("TexUnit", 1)]),
    ("Memory unit", [("MemUnit", 1)]),
    ("Fragment operations: depth, stencil, blend", [("BorgShaderDispatcher", 1)]),
    ("Rasterizer iterator", [("BorgIterator", 1)]),
    ("Draw front end, binner, compute",
     [("BorgSequencer", 1), ("BorgBinner", 1), ("BorgComputeSequencer", 1)]),
    ("Tile buffer, loader, flusher, DMA",
     [("BorgTileBuffer", 1), ("BorgTileLoader", 1), ("BorgTileFlusher", 1), ("BorgDMA", 1)]),
    ("Registers", [("BorgGpuRegs", 1)]),
]


def parse(path):
    """Module -> (local area, local sequential area, {submodule: count})."""
    mods, name, subs, in_subs = {}, None, {}, False
    for line in open(path):
        m = re.match(r"=== (.+) ===", line)
        if m:
            name, subs, in_subs = m.group(1), {}, False
            continue
        if name is None or name == "design hierarchy":
            continue
        if re.match(r"\s+\d+\s+-\s+submodules", line):
            in_subs = True
            continue
        m = re.match(r"\s+(\d+)\s+-\s+(\S+)$", line)
        if in_subs and m:
            subs[m.group(2)] = int(m.group(1))
            continue
        m = re.search(r"Chip area for module '\\(\S+)': ([\d.]+)", line)
        if m:
            mods[name] = [float(m.group(2)), 0.0, subs]
            in_subs = False
        m = re.search(r"used for sequential elements: ([\d.]+)", line)
        if m and name in mods:
            mods[name][1] = float(m.group(1))
    return mods


MEM = re.compile(r"_\d+x\d+$")   # firtool's memory arrays, flip-flops on this flow


def total(mods, name):
    """(area, area of memory arrays) of one instance, submodules included; 0 if absent."""
    if name not in mods:
        return 0.0, 0.0
    area, _, subs = mods[name]
    mem = area if MEM.search(name) else 0.0
    for s, n in subs.items():
        a, m = total(mods, s)
        area, mem = area + n * a, mem + n * m
    return area, mem


def main(path, k=1e6):
    mods = parse(path)
    borg, borg_mem = total(mods, "Borg")
    unit = 'Unit (mm2)' if k == 1e6 else 'Unit (um2)'
    print(f"{unit:48} {'logic':>7} {'memory':>7} {'total':>7}  area %")
    used = [0.0, 0.0]
    for row, parts in ROWS:
        a = m = 0.0
        for mod, n in parts:
            x, y = (mods[mod[:-1]][0], 0.0) if mod.endswith("/") else total(mods, mod)
            a, m = a + n * x, m + n * y
        used = [used[0] + a, used[1] + m]
        print(f"{row:48} {(a - m) / k:7.3f} {m / k:7.3f} {a / k:7.3f}"
              f"  {100 * a / borg:5.1f}")
    a, m = borg - used[0], borg_mem - used[1]
    print(f"{'Other (Borg glue)':48} {(a - m) / k:7.3f} {m / k:7.3f} {a / k:7.3f}"
          f"  {100 * a / borg:5.1f}")
    print(f"{'Borg total':48} {(borg - borg_mem) / k:7.3f} {borg_mem / k:7.3f}"
          f" {borg / k:7.3f}  100.0")


if __name__ == "__main__":
    main(sys.argv[1], 1.0 if sys.argv[2:] == ['um2'] else 1e6)
