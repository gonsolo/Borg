"""Part 6, links: thank you, the repository and the book."""
import subprocess

from style import *

LINKS = [("https://github.com/gonsolo/Borg", "github.com/gonsolo/Borg", "the repository"),
         ("https://gonsolo.github.io/Borg/", "gonsolo.github.io/Borg", "the book")]


def qr(url, size=3.2):
    rows = subprocess.run(["qrencode", "-t", "ASCII", "-m", "0", url], capture_output=True,
                          text=True, check=True).stdout.splitlines()
    rows = [r[::2] for r in rows if r]
    n = len(rows)
    m = size / (n + 4)
    bg = Square(size, stroke_width=0, fill_color=TEXT, fill_opacity=1)
    mods = VGroup()
    for y, r in enumerate(rows):
        x = 0
        while x < n:
            if r[x] == "#":
                x1 = x
                while x1 < n and r[x1] == "#":
                    x1 += 1
                mods.add(Rectangle(width=(x1 - x) * m + 0.012, height=m + 0.012, stroke_width=0,
                                   fill_color=BG, fill_opacity=1)
                         .move_to(bg.get_corner(UL) + RIGHT * (2 + (x + x1) / 2) * m
                                  + DOWN * (2 + y + 0.5) * m))
                x = x1
            else:
                x += 1
    return VGroup(bg, mods)


class Links(Scene):
    def construct(self):
        ty = txt("Thank you", 80, TEXT, BOLD).move_to([0, 2.55, 0])
        bar = Line(LEFT * 1.2, RIGHT * 1.2, stroke_color=RED_HI, stroke_width=5) \
            .next_to(ty, DOWN, buff=0.3)
        self.play(FadeIn(ty, shift=UP * 0.15), run_time=1.2)
        self.play(Create(bar), run_time=0.6)

        cols = []
        for i, (url, short, what) in enumerate(LINKS):
            q = qr(url).move_to([-3.4 + 6.8 * i, -0.45, 0])
            u = txt(short, 36, RED_HI, BOLD).next_to(q, DOWN, buff=0.35)
            w = txt(what, 28, DIM).next_to(u, DOWN, buff=0.15)
            cols.append((q, u, w))
        for q, u, w in cols:
            self.play(FadeIn(q[0], scale=0.9), run_time=0.5)
            self.play(LaggedStart(*[FadeIn(r) for r in q[1]], lag_ratio=0.004),
                      FadeIn(u, shift=UP * 0.1), FadeIn(w), run_time=1.0)
        self.wait(6.0)
