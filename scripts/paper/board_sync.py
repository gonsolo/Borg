#!/usr/bin/env python3
"""board_sync.py run.log [skip=60]: the host-board sync cost per frame and the board's perf
counters per pass, from board-quake's time-stamped vkQuake log (BORGVK_PERF), the frames after
SKIP seconds counted from the start of the log (as board_frames.py)."""
import re
import statistics as S
import sys


def t(s):
    return int(s[:2]) * 3600 + int(s[3:5]) * 60 + int(s[6:8])


def field(line, k):
    m = re.search(rf'{k} (\d+)(?: \((\d+)\+(\d+) KB, (\d+) trips\))?', line)
    return [int(x) if x else 0 for x in m.groups()]


def main(path, skip=60.0):
    lines = open(path, errors='replace').read().splitlines()
    t0 = t(next(l for l in lines if l[:2].isdigit()))
    fr = [l for l in lines if '[frame]' in l and t(l) - t0 >= skip]
    print('frames', len(fr))
    for k in ['host', 'driver', 'up', 'run', 'wait', 'fetch', 'present', 'perf']:
        v = [field(l, k) for l in fr]
        print(f'{k:8s} ms median {S.median(x[0] for x in v):5.1f} mean '
              f'{S.mean(x[0] for x in v):6.2f}  KB up/down mean {S.mean(x[1] for x in v):6.1f}/'
              f'{S.mean(x[2] for x in v):5.1f}  trips mean {S.mean(x[3] for x in v):4.1f}')
    wall = [int(re.search(r'\[frame\] (\d+) ms', l).group(1)) for l in fr]
    jobs = [int(re.search(r'; (\d+) jobs', l).group(1)) for l in fr]
    up = [field(l, 'up')[0] for l in fr]
    print(f'wall median {S.median(wall)} mean {S.mean(wall):.1f} jobs/frame {S.median(jobs)} '
          f'frames with upload {sum(1 for u in up if u > 0)}')
    rows = []
    for l in lines:
        if '[perf] win' not in l or t(l) - t0 < skip:
            continue
        m = re.search(r'\[(\d+), (\d+), (\d+), (\d+), (\d+)\] ms (\d+) issue \[([\d, ]+)\]', l)
        rows.append([int(x) for x in m.groups()[:6]] + [int(x) for x in m.group(7).split(', ')])
    # passes by their GPU cycles: world > 3M, post 0.5-3M, HUD < 0.5M
    for name, sel in [('world', lambda r: r[0] > 3e6), ('post', lambda r: 5e5 < r[0] < 3e6),
                      ('HUD', lambda r: r[0] < 5e5)]:
        R = [r for r in rows if sel(r)]
        if not R:
            continue
        md = [S.median(r[i] for r in R) for i in range(len(R[0]))]
        tot, frag, flush, stall, dma, ms = md[:6]
        q = md[6:]
        issued, wreg, wbr, _, wempty, wunit = q[:6]
        tex = q[16:25]
        print(f'{name}: n {len(R)} total {tot:.0f} core {frag / tot:.1%} flush {flush / tot:.1%} '
              f'stall {stall / tot:.1%} dma {dma / tot:.1%} link ms {ms}')
        print(f'   of core cycles: issue {issued / frag:.1%} reg {wreg / frag:.1%} branch '
              f'{wbr / frag:.1%} unit {wunit / frag:.1%} other drain {wempty / frag:.1%}; IPC '
              f'{issued / frag:.3f}')
        req, ph = tex[0], tex[1:]
        if req:
            print(f'   sampler: requests {req:.0f}, busy {sum(ph):.0f} = {sum(ph) / tot:.1%} of '
                  f'pass, {sum(ph) / req:.0f} per request; phases ' + ' '.join(
                      f'{n} {p / sum(ph):.0%}' for n, p in zip(
                          ['desc', 'lod', 'lane', 'level', 'tap', 'fetch', 'filter', 'answer'],
                          ph)))


if __name__ == '__main__':
    main(sys.argv[1], float(sys.argv[2]) if len(sys.argv) > 2 else 60.0)
