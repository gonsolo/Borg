#!/usr/bin/env python3
"""board_frames.py run.log [skip=60] [frames.tsv]: vkQuake's frames on the board after SKIP
seconds, from the [perf] lines (GPU cycles of a pass = the first number in the bracket): the
cycles per 3-pass frame and per pass (world, HUD, post). frames.tsv gets
"<BOARD_FRAME, default spawn> <median cycles per frame> <frames>" for the cost model."""
import os
import re
import statistics
import sys


def secs(t):
    return sum(int(x) * m for x, m in zip(t.split(':'), (3600, 60, 1)))


def main(log, skip=60.0, tsv=None):
    t0, frames, cur = None, [], []
    for line in open(log):
        m = re.match(r'(\d\d:\d\d:\d\d) (.*)', line)
        if not m:
            continue
        t = secs(m.group(1))
        t0 = t if t0 is None else t0
        if t - t0 < skip:
            continue
        r = m.group(2)
        if r.startswith('[perf] win'):
            cur.append(int(re.search(r'\[(\d+),', r).group(1)))
        elif r.startswith('[frame]'):
            frames.append(cur)
            cur = []
    three = [f for f in frames if len(f) == 3]
    tot = [sum(f) for f in three]
    print(f'frames after {skip:.0f} s: {len(frames)}, of 3 passes: {len(three)}')
    print(f'GPU cycles per frame: mean {statistics.mean(tot):.0f}, median '
          f'{statistics.median(tot):.0f}, min {min(tot)}, max {max(tot)}')
    for k, n in enumerate(['world', 'HUD', 'post']):
        v = [f[k] for f in three]
        print(f'  {n:<6} median {statistics.median(v):.0f}  min {min(v)}  max {max(v)}')
    if tsv:
        with open(tsv, 'w') as f:
            f.write(f'{os.environ.get("BOARD_FRAME", "spawn")} {statistics.median(tot):.0f} '
                    f'{len(three)}\n')


if __name__ == '__main__':
    main(sys.argv[1], float(sys.argv[2]) if len(sys.argv) > 2 else 60.0, *sys.argv[3:4])
