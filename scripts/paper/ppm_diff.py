#!/usr/bin/env python3
"""ppm_diff.py <base dir> <dir>: each P6 PPM of the base dir against the one of the same name in
dir: the largest and the mean channel difference and the number of differing pixels."""
import glob
import os
import sys


def read(path):
    b = open(path, 'rb').read()
    parts, i = [], 0
    while len(parts) < 4:
        while b[i:i + 1].isspace():
            i += 1
        if b[i:i + 1] == b'#':
            while b[i:i + 1] != b'\n':
                i += 1
            continue
        j = i
        while not b[j:j + 1].isspace():
            j += 1
        parts.append(b[i:j])
        i = j
    return int(parts[1]), int(parts[2]), b[i + 1:]


def main(base, other):
    for p in sorted(glob.glob(os.path.join(base, '*.ppm'))):
        n = os.path.basename(p)
        q = os.path.join(other, n)
        if not os.path.exists(q):
            print(f'{n}: missing')
            continue
        (w, h, a), (w2, h2, b) = read(p), read(q)
        if (w, h) != (w2, h2) or len(a) != len(b):
            print(f'{n}: size {w2}x{h2} against {w}x{h}')
            continue
        d = [abs(x - y) for x, y in zip(a, b)]
        px = sum(1 for k in range(0, len(d), 3) if max(d[k:k + 3]))
        print(f'{n}: max {max(d)} mean {sum(d) / len(d):.4f} differing pixels {px}/{w * h}')


if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2])
