#!/usr/bin/env python3
"""A vim shot without a screen: the user's vim in a hidden tmux window, its screen read back with
its colours and drawn with the terminal's font and palette (GNOME's, Adwaita Mono).

usage: vimshot.py <file> <line> <out.png> [cols rows size]
The line is put at the top (zt) with its folds opened (zv). Default 100 x 48 cells, 48 px font.
The PNG carries the cell size as text chunks "cellw" and "cellh" for vimpan.py.
"""
import os, re, subprocess, sys, time

from PIL import Image, ImageDraw, ImageFont
from PIL.PngImagePlugin import PngInfo

FONTS = '/usr/share/fonts/Adwaita/AdwaitaMono-'
BG, FG = (0x1c, 0x1c, 0x1f), (0xff, 0xff, 0xff)
ANSI = ['241f31', 'c01c28', '2ec27e', 'f5c211', '1e78e4', '9841bb', '0ab9dc', 'c0bfbc',
        '5e5c64', 'ed333b', '57e389', 'f8e45c', '51a1ff', 'c061cb', '4fd2fd', 'f6f5f4']


def xterm(n):
    if n < 16:
        return tuple(int(ANSI[n][i:i + 2], 16) for i in (0, 2, 4))
    if n < 232:
        n -= 16; lv = [0, 95, 135, 175, 215, 255]
        return lv[n // 36], lv[n // 6 % 6], lv[n % 6]
    v = 8 + 10 * (n - 232); return v, v, v


def capture(path, line, cols, rows):
    sock = f'vimshot{os.getpid()}'
    tm = ['tmux', '-L', sock, '-f', '/dev/null']
    cmd = (f"vim -c 'set background=dark' -c {line} -c 'normal zvzt' "
           f"'{os.path.abspath(path)}'")
    subprocess.run(tm + ['new-session', '-d', '-x', str(cols), '-y', str(rows + 1),
                         '-e', 'TERM=tmux-256color', '-e', 'LANG=de_DE.UTF-8', cmd], check=True)
    last, same = None, 0
    for _ in range(60):          # until the screen has not changed for half a second
        time.sleep(0.1)
        cap = subprocess.run(tm + ['capture-pane', '-p', '-e', '-t', '0'], capture_output=True,
                             text=True).stdout
        same = same + 1 if cap == last else 0; last = cap
        if same >= 5:
            break
    subprocess.run(tm + ['kill-server'])
    return last.split('\n')[:rows]  # the command line below is left out


def cells(lines, cols):
    """Each line as [(char, fg, bg, bold)], from tmux's SGR escapes."""
    out, fg, bg, bold = [], FG, BG, False   # tmux carries attributes across lines
    for l in lines:
        row = []
        for tok in re.split(r'(\x1b\[[0-9;]*m)', l):
            if tok.startswith('\x1b['):
                ps = [int(p) if p else 0 for p in tok[2:-1].split(';')]; i = 0
                while i < len(ps):
                    p = ps[i]
                    if p == 0: fg, bg, bold = FG, BG, False
                    elif p == 1: bold = True
                    elif p == 22: bold = False
                    elif p == 7: fg, bg = bg, fg
                    elif 30 <= p <= 37: fg = xterm(p - 30)
                    elif 90 <= p <= 97: fg = xterm(p - 82)
                    elif 40 <= p <= 47: bg = xterm(p - 40)
                    elif 100 <= p <= 107: bg = xterm(p - 92)
                    elif p == 39: fg = FG
                    elif p == 49: bg = BG
                    elif p in (38, 48) and ps[i + 1] == 5:
                        c = xterm(ps[i + 2]); fg, bg = (c, bg) if p == 38 else (fg, c); i += 2
                    elif p in (38, 48) and ps[i + 1] == 2:
                        c = tuple(ps[i + 2:i + 5]); fg, bg = (c, bg) if p == 38 else (fg, c); i += 4
                    i += 1
            else:
                row += [(ch, fg, bg, bold) for ch in tok]
        out.append((row + [(' ', FG, BG, False)] * cols)[:cols])
    return out


def draw(grid, size, out):
    reg, bld = (ImageFont.truetype(FONTS + w + '.ttf', size) for w in ('Regular', 'Bold'))
    cw, ch = reg.getlength('M'), round(size * 1.225)
    im = Image.new('RGB', (round(cw * len(grid[0])), ch * len(grid)), BG)
    d = ImageDraw.Draw(im)
    for y, row in enumerate(grid):
        for x, (c, fg, bg, b) in enumerate(row):
            x0 = round(x * cw)
            if bg != BG:
                d.rectangle([x0, y * ch, round((x + 1) * cw) - 1, (y + 1) * ch - 1], fill=bg)
            if c != ' ':
                d.text((x0, y * ch + (ch - size) // 2), c, font=bld if b else reg, fill=fg)
    info = PngInfo(); info.add_text('cellw', f'{cw:.3f}'); info.add_text('cellh', str(ch))
    im.save(out, pnginfo=info)


path, line, out = sys.argv[1], int(sys.argv[2]), sys.argv[3]
cols, rows, size = (int(a) for a in (sys.argv[4:7] if len(sys.argv) > 6 else (100, 48, 48)))
draw(cells(capture(path, line, cols, rows), cols), size, out)
