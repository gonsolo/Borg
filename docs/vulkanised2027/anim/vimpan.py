#!/usr/bin/env python3
"""A camera move over a vim shot: from one window to another, eased.

usage: vimpan.py <shot.png> <out.mp4> <seconds> [col row cols  col row cols]
A window is its top-left cell and its width in columns (16:9); the cell size is the one vimshot.py
stores in the PNG. Default: 84 columns from the top-left, panned to the right edge.
"""
import subprocess, sys

import numpy as np
from PIL import Image

W, H, FPS = 1920, 1080, 30

shot_path, out, secs = sys.argv[1], sys.argv[2], float(sys.argv[3])
shot = Image.open(shot_path)
cw, ch = float(shot.info['cellw']), float(shot.info['cellh'])
shot = shot.convert('RGB')
mv = [float(a) for a in sys.argv[4:10]] or [0, 0, 84, (shot.width / cw) - 84, 0, 84]


def window(c, r, n):
    """A window in the shot's pixels, kept inside the shot."""
    w = min(n * cw, shot.width); h = w * H / W
    x = min(max(c * cw, 0), shot.width - w); y = min(max(r * ch, 0), shot.height - h)
    return x, y, w, h


a, b = window(*mv[:3]), window(*mv[3:])

ff = subprocess.Popen(['ffmpeg', '-hide_banner', '-loglevel', 'error', '-y', '-f', 'rawvideo',
                       '-pix_fmt', 'rgb24', '-s', f'{W}x{H}', '-r', str(FPS), '-i', '-',
                       '-c:v', 'libx264', '-crf', '16', '-preset', 'slow', '-pix_fmt', 'yuv420p',
                       out], stdin=subprocess.PIPE)
n = round(secs * FPS)
for i in range(n):
    u = i / (n - 1)
    u = u * u * (3 - 2 * u) * 0.6 + u * 0.4         # soft at both ends
    x, y, w, h = (p + (q - p) * u for p, q in zip(a, b))
    f = shot.resize((W, H), Image.LANCZOS, box=(x, y, x + w, y + h))
    ff.stdin.write(np.asarray(f, np.uint8).tobytes())
ff.stdin.close(); ff.wait()
