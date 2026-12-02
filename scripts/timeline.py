#!/usr/bin/env python3
"""Turn a DIRECT_TIMELINE recording into a Perfetto trace and a flame graph's folded stacks.

    scripts/timeline.py rec.bin [rec2.bin ...] [--mhz 25] [--bin 1024] \
[--last CYCLES] [--out PREFIX]

Several recordings (one per shadowed pass) follow each other on one time axis.

PREFIX.json opens in https://ui.perfetto.dev (the file stays local); PREFIX.folded feeds
flamegraph.pl or speedscope; a summary of where the cycles go is printed.
"""
import argparse, json, struct
from collections import defaultdict

REC = struct.Struct('<Q28H3I5H2x')  # quads, empty, vs, writes, blends; 80-byte records before 12-02
(BUSY, CORE, FLUSH, DMA, MEM, ISSUED, WREG, WBRANCH, WDRAIN, WEMPTY, WUNIT) = range(11)
ACT0, ISS0, TEXREQ, TEX1 = 11, 15, 19, 20
KINDS = ['fragment', 'vertex/compute', 'setup', 'raster']
WAITS = ['register', 'branch', 'drain', 'empty', 'unit']
# drain = empty + unit (BorgCore): the flame graph's exclusive causes leave it out.
CAUSES = [(WREG, 'register dependency'), (WBRANCH, 'branch'),
          (WEMPTY, 'unit busy, write-back gap or barrier'), (WUNIT, 'unit result pending')]
TEX = ['descriptors', 'LOD', 'lane setup', 'level offset', 'tap address', 'fetch', 'filter',
       'answer']
SEQ = {0: 'idle', 1: 'pass 1: shade, set up, bin', 2: 'pass 2: tiles', 3: 'done',
       10: 'pass 2: tiles', 13: 'clear', 11: 'pass 2: tiles'}


def phase(fsm):
    return SEQ.get(fsm & 15, 'list walk')


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('rec', nargs='+')
    ap.add_argument('--mhz', type=float, default=25.0)
    ap.add_argument('--bin', type=int, default=1024, help='cycles per counter sample')
    ap.add_argument('--last', type=float, help='only the last CYCLES of the recording (e.g. 25e6)')
    ap.add_argument('--out')
    a = ap.parse_args()
    out = a.out or a.rec[0].rsplit('.', 1)[0]
    recs, base = [], 0
    for path in a.rec:
        data = open(path, 'rb').read()
        part = [REC.unpack_from(data, i) for i in range(0, len(data) - REC.size + 1, REC.size)]
        if part:
            shift = base - part[0][0] + 1000
            recs += [(r[0] + shift,) + r[1:] for r in part]
            base = recs[-1][0]
    if a.last:
        recs = [r for r in recs if r[0] >= recs[-1][0] - a.last]
    if not recs:
        raise SystemExit('no records')
    # Idle windows are not recorded: the window is the smallest step between records.
    win = min((y[0] - x[0] for x, y in zip(recs[:2000], recs[1:2001])), default=64)
    us = lambda c: c / a.mhz
    ev, folded, tot = [], defaultdict(int), defaultdict(int)
    meta = lambda tid, name: ev.append({'ph': 'M', 'pid': 1, 'tid': tid, 'name': 'thread_name',
                                        'args': {'name': name}})
    ev.append({'ph': 'M', 'pid': 1, 'name': 'process_name', 'args': {'name': 'Borg'}})
    for tid, name in enumerate(['pass', 'draw', 'tile'], 1):
        meta(tid, name)

    open_slices = {}

    def slice_to(tid, key, label, c0, c1):
        cur = open_slices.get(tid)
        if cur and cur[0] == key and cur[2] == c0:
            open_slices[tid] = (key, cur[1], c1, label)
            return
        if cur:
            ev.append({'ph': 'X', 'pid': 1, 'tid': tid, 'name': cur[3], 'ts': us(cur[1]),
                       'dur': us(cur[2] - cur[1])})
        open_slices[tid] = (key, c0, c1, label)

    acc, acc_start, acc_n = None, None, 0

    def flush_counters(c_end):
        nonlocal acc, acc_start, acc_n
        if acc is None:
            return
        span = max(1, acc_n)
        ts = us(acc_start)
        pct = lambda x: round(100.0 * x / span, 1)
        ev.append({'ph': 'C', 'pid': 1, 'name': 'core active by program', 'ts': ts,
                   'args': {k: pct(acc[ACT0 + i]) for i, k in enumerate(KINDS)}})
        ev.append({'ph': 'C', 'pid': 1, 'name': 'core issue and waits', 'ts': ts,
                   'args': dict({'issue': pct(acc[ISSUED])},
                                **{w: pct(acc[WREG + i]) for i, w in enumerate(WAITS)})})
        ev.append({'ph': 'C', 'pid': 1, 'name': 'texture unit phase', 'ts': ts,
                   'args': {t: pct(acc[TEX1 + i]) for i, t in enumerate(TEX)}})
        ev.append({'ph': 'C', 'pid': 1, 'name': 'flusher, DMA, memory', 'ts': ts,
                   'args': {'flusher': pct(acc[FLUSH]), 'DMA': pct(acc[DMA]),
                            'memory busy': pct(acc[MEM])}})
        acc = None

    prev_end = None
    for r in recs:
        c1 = r[0]
        n = r[1:29]
        fsm, tile, draw = r[29], r[30], r[31]
        c0 = c1 - win
        ph = phase(fsm)
        dlabel = f'draw {draw:#x}' if draw else 'no draw'
        slice_to(1, ph, ph, c0, c1)
        slice_to(2, (ph, draw), dlabel, c0, c1)
        if ph.startswith('pass 2'):
            slice_to(3, tile, f'tile {tile & 0xFFFF},{tile >> 16}', c0, c1)
        if acc is not None and (c0 != prev_end or c1 - acc_start > a.bin):
            flush_counters(c0)
        if acc is None:
            acc, acc_start, acc_n = [0] * 28, c0, 0
        acc = [x + y for x, y in zip(acc, n)]
        acc_n += win
        prev_end = c1
        # Flame graph: each window's cycles split exclusively by what the core does.
        stack = f'{ph};{dlabel}'
        rest = win
        for i, k in enumerate(KINDS):
            if n[ISS0 + i]:
                folded[f'{stack};core issues;{k}'] += n[ISS0 + i]
                rest -= n[ISS0 + i]
        for idx, w in CAUSES:
            if n[idx]:
                folded[f'{stack};core waits;{w}'] += n[idx]
                rest -= n[idx]
        for unit, idx in (('flusher', FLUSH), ('DMA', DMA), ('memory', MEM)):
            take = min(max(rest, 0), n[idx])
            if take:
                folded[f'{stack};core idle;{unit} busy'] += take
                rest -= take
        if rest > 0:
            folded[f'{stack};core idle;other'] += rest
        for i, t in enumerate(TEX):
            tot['texture: ' + t] += n[TEX1 + i]
        for name, idx in (('sequencer busy', BUSY), ('core running', CORE), ('flusher', FLUSH),
                          ('DMA', DMA), ('memory busy', MEM), ('issued', ISSUED)):
            tot[name] += n[idx]
        for i, k in enumerate(KINDS):
            tot['active ' + k] += n[ACT0 + i]
        tot['windows'] += win
    flush_counters(prev_end)
    for tid in list(open_slices):
        slice_to(tid, None, '', 0, 0)
    json.dump({'traceEvents': ev, 'displayTimeUnit': 'ns'}, open(out + '.json', 'w'))
    with open(out + '.folded', 'w') as f:
        for k, v in sorted(folded.items()):
            f.write(f'{k} {v}\n')
    span = recs[-1][0] - recs[0][0] + win
    print(f'{len(recs)} windows of {win} cycles, '
          f'recorded {tot["windows"] / 1e6:.2f}M of {span / 1e6:.2f}M cycles')
    for k, v in sorted(tot.items(), key=lambda kv: -kv[1]):
        if k != 'windows' and v:
            print(f'  {k:28} {v / 1e6:8.2f}M  {100.0 * v / tot["windows"]:5.1f}%')
    quads, empty = sum(r[32] for r in recs), sum(r[33] for r in recs)
    if quads:
        print(f'  quads to the edge test {quads:,}, left empty {empty:,} '
              f'({100.0 * empty / quads:.1f}%)')
    print(f'wrote {out}.json ({len(ev)} events) and {out}.folded ({len(folded)} stacks)')


if __name__ == '__main__':
    main()
