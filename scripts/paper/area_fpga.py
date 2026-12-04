#!/usr/bin/env python3
"""Area per unit on Artix-7 from Vivado's hierarchical utilization report.

Usage: area_fpga.py utilization_hier.rpt
Rows map Borg's module instances to the units of the area table; 'other' is Borg minus the
listed ones; a missing instance counts 0.
"""
import sys

# table row -> instance paths under Borg (b), as in report_utilization -hierarchical
ROWS = [
    ("Shader core: 4 lanes, fetch, exec mask, exp/log",
     ["core/lanes_0", "core/lanes_1", "core/lanes_2", "core/lanes_3", "core/fetch", "core/exec",
      "core/ExpLogUnit", "core/"]),
    ("Raster unit: edge planes, coverage, depth", ["core/rasterUnit"]),
    ("Texture unit", ["core/texUnit"]),
    ("Memory unit", ["core/memUnit"]),
    ("Fragment operations: depth, stencil, blend", ["rast/dispatcher"]),
    ("Rasterizer iterator", ["rast/iterator"]),
    ("Draw front end, binner, compute", ["sequencer", "binner", "compute"]),
    ("Tile buffer, loader, flusher, DMA", ["tile", "loader", "flusher", "dma"]),
    ("Registers", ["rdlRegs"]),
]
COLS = ("LUT", "FF", "RAMB36", "RAMB18", "DSP")


def parse(path):
    """Instance path -> (LUT, FF, RAMB36, RAMB18, DSP), path built from indentation."""
    units, stack = {}, []
    for line in open(path):
        f = line.split("|")
        if len(f) < 11 or not f[1].strip() or f[1].strip() == "Instance":
            continue
        name = f[1].rstrip()
        depth = (len(name) - len(name.lstrip())) // 2
        stack = stack[:depth] + [name.strip()]
        try:
            vals = (int(f[3]), int(f[7]), float(f[8]), float(f[9]), int(f[10]))
        except ValueError:
            continue
        units["/".join(stack)] = vals
    return units


def main(path):
    u = parse(path)
    top = next(k for k in u if k.endswith("/b") or k == "b")
    base = top + "/"
    borg = u[top]
    children = {k[len(base):]: v for k, v in u.items() if k.startswith(base)}
    print(f"{'Unit':48} " + " ".join(f"{c:>7}" for c in COLS) + "  LUT %")
    used = [0] * 5
    for name, insts in ROWS:
        tot = [0] * 5
        for i in insts:
            if i == "core/":   # the core's own logic: core minus all its children
                core = children["core"]
                kids = [v for k, v in children.items()
                        if k.count("/") == 1 and k.startswith("core/")]
                own = [core[j] - sum(k[j] for k in kids) for j in range(5)]
                tot = [a + b for a, b in zip(tot, own)]
            else:
                tot = [a + b for a, b in zip(tot, children.get(i, [0] * 5))]
        used = [a + b for a, b in zip(used, tot)]
        print(f"{name:48} " + " ".join(f"{v:>7g}" for v in tot)
              + f"  {100 * tot[0] / borg[0]:5.1f}")
    other = [a - b for a, b in zip(borg, used)]
    print(f"{'Other (Borg glue)':48} " + " ".join(f"{v:>7g}" for v in other)
          + f"  {100 * other[0] / borg[0]:5.1f}")
    print(f"{'Borg total':48} " + " ".join(f"{v:>7g}" for v in borg) + "  100.0")


if __name__ == "__main__":
    main(sys.argv[1])
