#!/usr/bin/env python3
"""A vim shot a bit close up, panned slowly from left to right.

usage: vimpan.py <shot.png> <out.mp4> <seconds> [top row] [columns]
The window shows that many columns (default 84) from the top row (default 0), using the cell size
vimshot.py stores in the PNG.
"""
import subprocess, sys

import numpy as np
from PIL import Image

W, H, FPS = 1920, 1080, 30

shot_path, out, secs = sys.argv[1], sys.argv[2], float(sys.argv[3])
row, cols = (float(a) for a in (sys.argv[4:6] + ['0', '84'][len(sys.argv[4:6]):]))
shot = Image.open(shot_path)
cw, ch = float(shot.info['cellw']), float(shot.info['cellh'])
shot = shot.convert('RGB')
w = cols * cw; h = w * H / W                        # the window, in the shot's pixels
y0 = min(row * ch, shot.height - h)
x_end = shot.width - w

ff = subprocess.Popen(['ffmpeg', '-hide_banner', '-loglevel', 'error', '-y', '-f', 'rawvideo',
                       '-pix_fmt', 'rgb24', '-s', f'{W}x{H}', '-r', str(FPS), '-i', '-',
                       '-c:v', 'libx264', '-crf', '16', '-preset', 'slow', '-pix_fmt', 'yuv420p',
                       out], stdin=subprocess.PIPE)
n = round(secs * FPS)
for i in range(n):
    u = i / (n - 1)
    u = u * u * (3 - 2 * u) * 0.3 + u * 0.7         # mostly even, soft at both ends
    x0 = u * x_end
    f = shot.resize((W, H), Image.LANCZOS, box=(x0, y0, x0 + w, y0 + h))
    ff.stdin.write(np.asarray(f, np.uint8).tobytes())
ff.stdin.close(); ff.wait()
