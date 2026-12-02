"""The video's look: Vulkanised red on a dark ground, Lato, the warm white of the BORG title."""
from pathlib import Path

import manimpango
from manim import *

FONTS = Path(__file__).resolve().parent.parent / "fonts"
for f in FONTS.glob("Lato-*.ttf"):
    manimpango.register_font(str(f))

BG = "#121212"
PANEL = "#1D1C1B"
LINE = "#3B3936"
TEXT = "#EDE7DC"
DIM = "#8E8880"
RED = "#A71C33"      # Vulkanised 2027
RED_HI = "#D8435A"   # the red as a line on the dark ground
STEEL = "#8FA6B4"    # the CPU
AMBER = "#E2A65A"    # data moving

config.background_color = BG
FONT = "Lato"


def txt(s, size=28, color=TEXT, weight=NORMAL, **kw):
    return Text(s, font=FONT, font_size=size, color=color, weight=weight, **kw)


def box(w, h, stroke=LINE, fill=PANEL, r=0.12, sw=2):
    return RoundedRectangle(width=w, height=h, corner_radius=r, stroke_color=stroke,
                            stroke_width=sw, fill_color=fill, fill_opacity=1)


def block(label, w, h, stroke=LINE, fill=PANEL, size=24, color=TEXT, weight=NORMAL):
    b = box(w, h, stroke, fill)
    t = txt(label, size, color, weight)
    if t.width > w - 0.3:
        t.scale_to_fit_width(w - 0.3)
    return VGroup(b, t.move_to(b))


def section_label(s):
    return txt(s.upper(), 22, RED_HI, BOLD).to_corner(UL, buff=0.55)


def caption(lines, size=30):
    """A caption of one to three short lines, left-aligned."""
    g = VGroup(*[txt(l, size, TEXT if i == 0 else DIM, BOLD if i == 0 else NORMAL)
                 for i, l in enumerate(lines)]).arrange(DOWN, aligned_edge=LEFT, buff=0.18)
    return g


PACE = 1.5   # every fixed hold: the first cut was too quick to read and think along


def read_time(words):
    """Two words a second, then a second to think."""
    return max(2.5, words / 2.0 + 1.0)


class Paced(Scene):
    """Fixed holds stretched by PACE; a caption stays up at least its reading time."""
    _cap = None

    def wait(self, duration=DEFAULT_WAIT_TIME, *args, **kw):
        super().wait(duration * PACE, *args, **kw)

    def shown(self, lines, mob):
        self._cap = (self.time, sum(len(l.split()) for l in lines), mob)

    def play(self, *anims, **kw):
        if self._cap is not None and any(
                isinstance(a, FadeOut) and self._cap[2] in a.mobject.get_family() for a in anims):
            self.settle()
        super().play(*anims, **kw)

    def settle(self):
        if self._cap is None:
            return
        t, words, _ = self._cap
        self._cap = None
        left = read_time(words) - (self.time - t)
        if left > 0:
            Scene.wait(self, left)

    def tear_down(self):
        self.settle()
