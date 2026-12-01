#!/usr/bin/env python3
"""A vim shot out of Matrix rain: glyphs of the source fall, the shot resolves behind them, then
the camera zooms to one spot and back.

usage: vimrain.py <shot.png> <source file> <out.mp4> <x> <y> <zoom>
(x, y: the zoom's centre in the shot's pixels; zoom: relative to the whole shot on screen)
"""
import random, subprocess, sys

import numpy as np
from PIL import Image, ImageDraw, ImageFont

W, H, FPS = 1920, 1080, 30
FONT = '/usr/share/fonts/Adwaita/AdwaitaMono-Regular.ttf'
CW, CH, SIZE, TRAIL = 14, 24, 21, 16
HEAD, GREEN = np.array([215, 255, 215.0]), np.array([0, 255, 65.0])
RAIN, REVEAL, HOLD, ZIN, ZHOLD, ZOUT, END = 2.2, 1.0, 0.8, 2.0, 2.5, 1.6, 1.0

shot_path, src_path, out, fx, fy, zoom = sys.argv[1:7]
fx, fy, zoom = float(fx), float(fy), float(zoom)
random.seed(7)

# The shot, fitted to the screen, on a canvas twice the screen size so the zoom stays sharp.
shot = Image.open(shot_path).convert('RGB')
s = min(W / shot.width, H / shot.height)
big = Image.new('RGB', (2 * W, 2 * H))
sw, sh = round(2 * s * shot.width), round(2 * s * shot.height)
ox, oy = (2 * W - sw) // 2, (2 * H - sh) // 2
big.paste(shot.resize((sw, sh), Image.LANCZOS), (ox, oy))
full = np.asarray(big.resize((W, H), Image.LANCZOS), dtype=np.float32)

# Glyph masks of the source's own characters.
text = ''.join(c for c in open(src_path).read() if c.isprintable() and not c.isspace())
font = ImageFont.truetype(FONT, SIZE)
glyphs = {}
for c in set(text):
    im = Image.new('L', (CW, CH)); ImageDraw.Draw(im).text((0, 0), c, font=font, fill=255)
    glyphs[c] = np.asarray(im, dtype=np.float32)[..., None] / 255
cols, rows = W // CW, H // CH + 1


class Drop:
    def __init__(self, t0, reveal=False):
        self.t0, self.v = t0, random.uniform(14, 30)   # rows per second
        self.y0 = -random.uniform(0, 25) if not reveal else -random.uniform(0, 4)
        self.chars = [random.choice(text) for _ in range(rows + TRAIL + 40)]
        self.reveal = reveal

    def head(self, t):
        return self.y0 + (t - self.t0) * self.v


drops = [[Drop(random.uniform(-1.5, RAIN - 0.8))] for _ in range(cols)]
reveal = [Drop(RAIN - REVEAL + random.uniform(0, REVEAL), True) for _ in range(cols)]
for r in reveal:
    r.v = random.uniform(30, 48)


def put(f, c, r, ch, a, col):
    y, x = r * CH, c * CW
    if 0 <= y < H - CH and x < W - CW:
        m = glyphs[ch] * a
        f[y:y + CH, x:x + CW] = f[y:y + CH, x:x + CW] * (1 - m) + col * m


def rain_frame(t):
    f = np.zeros((H, W, 3), np.float32)
    for c in range(cols):
        rv = reveal[c]
        hy = rv.head(t) if t >= rv.t0 else -1e9
        if hy > 0:   # the shot shows above the reveal drop's head
            y = int(min(H, hy * CH)); f[:y, c * CW:(c + 1) * CW] = full[:y, c * CW:(c + 1) * CW]
        trails = [d for d in drops[c] if t >= d.t0] + ([rv] if t >= rv.t0 else [])
        for d in trails:
            h = int(d.head(t))
            for k in range(TRAIL if not d.reveal else 6):
                r = h - k
                if 0 <= r < rows and (d.reveal or r > hy):
                    a = 1.0 if k == 0 else (1 - k / TRAIL) ** 1.5 * 0.85
                    put(f, c, r, d.chars[r % len(d.chars)], a, HEAD if k == 0 else GREEN)
        if t < RAIN - 0.6 and drops[c][-1].head(t) > rows * 0.6 and random.random() < 0.08:
            drops[c].append(Drop(t))
    return f


def ease(u):
    return u * u * (3 - 2 * u)


def zoom_frame(z):
    """The shot at zoom z (1 = whole), centred between the screen centre and the focus."""
    u = (z - 1) / (zoom - 1)
    cx = W + u * (ox + fx * 2 * s - W); cy = H + u * (oy + fy * 2 * s - H)
    w, h = 2 * W / z, 2 * H / z
    x0 = min(max(cx - w / 2, 0), 2 * W - w); y0 = min(max(cy - h / 2, 0), 2 * H - h)
    return np.asarray(big.resize((W, H), Image.LANCZOS, box=(x0, y0, x0 + w, y0 + h)), np.float32)


ff = subprocess.Popen(['ffmpeg', '-hide_banner', '-loglevel', 'error', '-y', '-f', 'rawvideo',
                       '-pix_fmt', 'rgb24', '-s', f'{W}x{H}', '-r', str(FPS), '-i', '-',
                       '-c:v', 'libx264', '-crf', '16', '-preset', 'slow', '-pix_fmt', 'yuv420p',
                       out], stdin=subprocess.PIPE)
t_rev = max(r.t0 + (rows + 6) / r.v for r in reveal)
plan = [(t_rev + HOLD, None), (ZIN, 'in'), (ZHOLD, 'hold'), (ZOUT, 'out'), (END, 'end')]
t = 0.0
for dur, kind in plan:
    n = round(dur * FPS) if kind else round(dur * FPS)
    for i in range(n):
        u = ease(i / max(n - 1, 1))
        if kind is None:
            f = rain_frame(i / FPS)
        elif kind == 'in':
            f = zoom_frame(1 + (zoom - 1) * u)
        elif kind == 'hold':
            f = zoom_frame(zoom)
        elif kind == 'out':
            f = zoom_frame(zoom - (zoom - 1) * u)
        else:
            f = full
        ff.stdin.write(np.clip(f, 0, 255).astype(np.uint8).tobytes())
ff.stdin.close(); ff.wait()
