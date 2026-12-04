#!/usr/bin/env python3
"""fig2.py <tl dir> [csv]: vkcube cycles per resolution from the vkcube*.tl timelines: frame
(sequencer busy), flusher busy and core running, split into the GPU clear passes (draw 0: borgvk
clears an attachment of at least 2^16 pixels on Borg, smaller ones on the CPU) and the draw pass;
flusher cycles per 4x4 tile (all, clear, draw) and core cycles per covered quad (quads to the edge
test less the empty ones)."""
import csv
import glob
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from tl import BUSY, CORE, DRAW, EMPTY, FLUSH, QUADS, records  # noqa: E402

HEAD = ['size', 'pixels', 'frame', 'flusher', 'core', 'clear', 'cl.flush', 'draw', 'dr.flush',
        'fl/tile', 'cl/tile', 'dr/tile', 'quads', 'empty', 'core/q']
WIDTH = [9, 8, 10, 10, 10, 10, 10, 10, 10, 8, 8, 8, 7, 6, 7]


def row(p):
    w, h = map(int, os.path.basename(p)[6:-3].split('x'))
    s = dict(busy=0, flush=0, core=0, cb=0, cf=0, db=0, df=0, q=0, e=0)
    for r in records(p):
        s['busy'] += r[BUSY]; s['flush'] += r[FLUSH]; s['core'] += r[CORE]
        s['q'] += r[QUADS]; s['e'] += r[EMPTY]
        clear = r[DRAW] == 0
        s['cb' if clear else 'db'] += r[BUSY]; s['cf' if clear else 'df'] += r[FLUSH]
    tiles = (w // 4) * ((h + 3) // 4)
    return [f'{w}x{h}', w * h, s['busy'], s['flush'], s['core'], s['cb'], s['cf'], s['db'],
            s['df'], round(s['flush'] / tiles, 1), round(s['cf'] / tiles, 1),
            round(s['df'] / tiles, 1), s['q'], s['e'], round(s['core'] / max(s['q'] - s['e'], 1))]


def main(d, csv_path=None):
    rows = sorted((row(p) for p in glob.glob(os.path.join(d, 'vkcube*.tl'))), key=lambda r: r[1])
    for r in [HEAD] + rows:
        print(str(r[0]).ljust(WIDTH[0])
              + ''.join(str(v).rjust(w) for v, w in zip(r[1:], WIDTH[1:])))
    if csv_path:
        with open(csv_path, 'w', newline='') as f:
            csv.writer(f).writerows([HEAD] + rows)


if __name__ == '__main__':
    main(*sys.argv[1:3])
