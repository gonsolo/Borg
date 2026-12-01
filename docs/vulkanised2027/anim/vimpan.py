#!/usr/bin/env python3
"""A vim shot a bit close up, panned slowly from left to right.

usage: vimpan.py <shot.png> <out.mp4> <seconds> <y> [scale]
(y: the vertical centre in the shot's pixels; scale: shot pixels to screen pixels, default 2.3)
"""
import subprocess, sys

import numpy as np
from PIL import Image, ImageFilter

W, H, FPS = 1920, 1080, 30

shot_path, out, secs, cy = sys.argv[1], sys.argv[2], float(sys.argv[3]), float(sys.argv[4])
scale = float(sys.argv[5]) if len(sys.argv) > 5 else 2.3
shot = Image.open(shot_path).convert('RGB')
w, h = W / scale, H / scale                         # the window, in the shot's pixels
y0 = min(max(cy - h / 2, 0), shot.height - h)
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
    f = f.filter(ImageFilter.UnsharpMask(radius=1.6, percent=60, threshold=2))
    ff.stdin.write(np.asarray(f, np.uint8).tobytes())
ff.stdin.close(); ff.wait()
