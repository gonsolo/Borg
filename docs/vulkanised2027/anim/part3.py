"""Part 3, a driver and compiler for 32 registers."""
import re

from style import *

SEC = "A driver and compiler for 32 registers"
MONO = "DejaVu Sans Mono"
CAP_X = 1.45
X0, W = -6.6, 7.4
XC = X0 + W / 2


def mono(s, size=24, color=TEXT):
    return Text(s, font=MONO, font_size=size, color=color)


def block2(title, sub, w, h, stroke=LINE, tcolor=TEXT, size=24):
    b = box(w, h, stroke)
    g = VGroup(txt(title, size, tcolor, BOLD), txt(sub, size, DIM)).arrange(DOWN, buff=0.1)
    if g.width > w - 0.3:
        g.scale_to_fit_width(w - 0.3)
    return VGroup(b, g.move_to(b))


def arrow(a, b, color=LINE):
    return Arrow(a, b, buff=0.06, stroke_width=3, color=color, tip_length=0.16,
                 max_tip_length_to_length_ratio=0.3)


def check(c, s=0.12, color=TEXT):
    return VMobject(stroke_color=color, stroke_width=4).set_points_as_corners(
        [c + [-s, 0, 0], c + [-s * 0.3, -s * 0.8, 0], c + [s * 1.1, s * 0.9, 0]])


class Part3(Paced):
    def cap(self, old, lines, y, x=CAP_X, maxw=5.3, hold=True):
        c = caption(lines)
        if c.width > maxw:
            c.scale_to_fit_width(maxw)
        c.move_to([x + c.width / 2, y, 0])
        anims = [FadeIn(c, shift=RIGHT * 0.2)]
        if old is not None:
            self.settle()
            anims.insert(0, FadeOut(old, shift=LEFT * 0.1))
        self.play(*anims, run_time=0.8)
        self.shown(lines, c)
        if hold:
            self.settle()
        return c

    def run_dot(self, path, t=0.8, color=AMBER):
        d = Dot(color=color, radius=0.08).move_to(path.get_start())
        self.add(d)
        self.play(MoveAlongPath(d, path), run_time=t)
        self.remove(d)


class DriverCompiler(Part3):
    def construct(self):
        self.add(section_label(SEC))

        apps = block("vkcube  ·  vkQuake  ·  Vulkan CTS", W, 0.7, "#5A564F", size=24,
                     color=DIM).move_to([XC, 2.55, 0])
        rt = block2("Mesa runtime", "objects · sync · WSI", 3.6, 1.05).move_to([X0 + 1.8, 1.35, 0])
        bv = block2("borgvk", "Rust", 3.6, 1.05, RED_HI, RED_HI).move_to([X0 + W - 1.8, 1.35, 0])
        self.play(FadeIn(apps, shift=DOWN * 0.2), run_time=0.8)
        self.play(LaggedStart(FadeIn(rt, shift=DOWN * 0.2), FadeIn(bv, shift=DOWN * 0.2),
                              lag_ratio=0.3), run_time=1.0)
        self.run_dot(Line(apps.get_bottom() + RIGHT * 1.85, bv.get_top()), 0.6)
        self.play(Indicate(rt[0], color=TEXT, scale_factor=1.03), run_time=0.7)
        c = self.cap(None, ["borgvk, a Vulkan driver in Rust",
                            "about 14,400 lines on Mesa's runtime:",
                            "objects, synchronization and WSI"], 1.6)

        nir = txt("NIR, after Mesa's lowering", 24, DIM)
        gfx = block("vertex · fragment", 2.5, 0.6, size=24).move_to([X0 + 1.25, -0.08, 0])
        comp = block("compute", 2.5, 0.6, size=24).move_to([X0 + 1.25, -0.82, 0])
        sel = block2("borgc", "one selector", 2.3, 1.3, RED_HI, RED_HI).move_to([-2.35, -0.45, 0])
        isa = block("Borg ISA", 1.5, 0.75, size=24).move_to([X0 + W - 0.75, -0.45, 0])
        nir.next_to(gfx, UP, buff=0.12).align_to(gfx, LEFT)
        a1, a2 = arrow(gfx.get_right(), sel.get_left() + UP * 0.25), \
            arrow(comp.get_right(), sel.get_left() + DOWN * 0.25)
        a3 = arrow(sel.get_right(), isa.get_left())
        down = arrow(bv.get_bottom(), sel.get_top() + RIGHT * 0.5)
        self.play(GrowArrow(down), FadeIn(nir), run_time=0.8)
        self.play(LaggedStart(FadeIn(gfx, shift=RIGHT * 0.2), FadeIn(comp, shift=RIGHT * 0.2),
                              lag_ratio=0.3), run_time=0.9)
        self.play(FadeIn(sel), GrowArrow(a1), GrowArrow(a2), run_time=0.9)
        c = self.cap(c, ["borgc, about 7,600 lines of Rust", "takes NIR after Mesa's lowering"],
                     -0.1)
        p1 = VMobject().set_points_as_corners([gfx.get_right(), sel.get_center(), isa.get_center()])
        p2 = VMobject().set_points_as_corners([comp.get_right(), sel.get_center(),
                                               isa.get_center()])
        self.play(GrowArrow(a3), FadeIn(isa), run_time=0.7)
        d1, d2 = Dot(color=AMBER, radius=0.08), Dot(color=AMBER, radius=0.08)
        self.add(d1, d2)
        self.play(MoveAlongPath(d1, p1), MoveAlongPath(d2, p2), run_time=1.4)
        self.remove(d1, d2)
        c = self.cap(c, ["One instruction selector", "for graphics and compute"], -0.1)

        cells = VGroup(*[Square(0.19, stroke_color=LINE, stroke_width=1.5, fill_color=PANEL,
                                fill_opacity=1) for _ in range(128)])
        cells.arrange_in_grid(4, 32, buff=0.03).move_to([XC, -2.15, 0])
        lanes_l = txt("4 lanes × 32 registers", 24, DIM).next_to(cells, DOWN, buff=0.22)
        a4 = arrow(isa.get_bottom(), [isa.get_x(), cells.get_top()[1], 0])
        self.play(GrowArrow(a4), LaggedStart(*[FadeIn(s) for s in cells], lag_ratio=0.004),
                  FadeIn(lanes_l), run_time=1.4)
        lit = VGroup(*[cells[r * 32 + i] for r in range(4) for i in (1, 5, 6, 9, 14, 20, 31)])
        self.play(lit.animate.set_fill(AMBER, 0.85), run_time=0.5)
        self.play(lit.animate.set_fill(PANEL, 1), run_time=0.6)
        c = self.cap(c, ["32 registers per lane", "the ISA: a RISC-V subset",
                         "plus GPU instructions"], -2.15)

        p3 = VMobject().set_points_as_corners([comp.get_right(), sel.get_center()])
        self.run_dot(p3, 0.7)
        cross = VGroup(Line(UL, DR), Line(UR, DL)).set_stroke(RED_HI, 7).scale(0.18) \
            .move_to(a3)
        refused = txt("refused", 26, RED_HI, BOLD).next_to(sel, DOWN, buff=0.15)
        self.play(sel[0].animate.set_fill("#2A1418"), Create(cross), FadeIn(refused),
                  run_time=0.7)
        c = self.cap(c, ["Refuse instead of guess", "a refused pipeline is an honest failure;",
                         "a miscompiled one can pass by luck"], -0.1)

        self.play(FadeOut(cells), FadeOut(lanes_l), FadeOut(a4), FadeOut(cross),
                  FadeOut(refused), sel[0].animate.set_fill(PANEL), run_time=0.7)
        cards = VGroup(*[box(0.36, 0.5, LINE, PANEL, 0.05) for _ in range(16)])
        cards.arrange(RIGHT, buff=0.1).move_to([XC, -2.0, 0])
        corpus_l = txt("recorded shaders", 24, DIM).next_to(cards, DOWN, buff=0.22)
        self.play(LaggedStart(*[FadeIn(k, shift=UP * 0.1) for k in cards], lag_ratio=0.05),
                  FadeIn(corpus_l), run_time=1.0)
        chg = txt("a change", 24, AMBER, BOLD).next_to(sel, DOWN, buff=0.15)
        self.play(FadeIn(chg, shift=UP * 0.1), Indicate(sel, color=AMBER, scale_factor=1.04),
                  run_time=0.9)
        ticks = VGroup(*[check(k.get_center(), 0.1) for k in cards])
        self.play(LaggedStart(*[AnimationGroup(k.animate.set_stroke(STEEL), Create(t))
                                for k, t in zip(cards, ticks)], lag_ratio=0.12), run_time=2.0)
        self.cap(c, ["A corpus of recorded shaders", "checks every compiler change"], -1.6)
        self.wait(1.0)


ISA_LINES = [
    "add      rd rs1 rs2       31..25=0 14..12=0 6..2=0x0C 1..0=3",
    "fmadd.s  rd rs1 rs2 rs3 rm         26..25=0 6..2=0x10 1..0=3",
    "texd     rd rs1 rs2 rs3   26..25=0 14..12=0 6..2=0x0A 1..0=3",
    "sout     rs2 index        31..25=0 14..12=0 6..2=0x16 1..0=3",
]
FMADD = [("rs3", 31, 27), ("0", 26, 25), ("rs2", 24, 20), ("rs1", 19, 15), ("rm", 14, 12),
         ("rd", 11, 7), ("0x10", 6, 2), ("3", 1, 0)]
FMADD_SRC = ["rs3", "26..25=0", "rs2", "rs1", "rm", "rd", "6..2=0x10", "1..0=3"]


class IsaSource(Part3):
    def line(self, s, x0, y, cw):
        toks = VGroup()
        for m in re.finditer(r"\S+", s):
            t = mono(m.group())
            t.move_to([x0 + m.start() * cw + t.width / 2, 0, 0])
            t.shift(UP * (y - t.get_bottom()[1]))
            t.name = m.group()
            toks.add(t)
        return toks

    def construct(self):
        self.add(section_label(SEC))
        fname = mono("hardware/borg/isa/rv_i", 24, DIM).to_corner(UR, buff=0.55)
        cw = mono("M" * 40).width / 40 * 1.02
        n = max(len(s) for s in ISA_LINES)
        panel = box(n * cw + 0.8, 2.05, LINE).move_to([0, 2.0, 0])
        x0 = panel.get_left()[0] + 0.4
        lines = [self.line(s, x0, 2.6 - i * 0.44, cw) for i, s in enumerate(ISA_LINES)]
        self.play(FadeIn(panel), FadeIn(fname), run_time=0.6)
        self.play(LaggedStart(*[FadeIn(l, shift=RIGHT * 0.2) for l in lines], lag_ratio=0.3),
                  run_time=1.6)

        def cap(old, ls):
            return self.cap(old, ls, -3.1, x=-6.3, maxw=12.6)

        c = cap(None, ["One opcode file, in RISC-V's riscv-opcodes format",
                       "RV32I, Zfinx, Zmmul, Zicond, some Zbb, and the GPU instructions"])

        hl = SurroundingRectangle(lines[1], color=AMBER, buff=0.08, corner_radius=0.06)
        self.play(Create(hl), *[l.animate.set_opacity(0.35) for i, l in enumerate(lines)
                                if i != 1], run_time=0.7)
        bw = 12.4 / 32
        bar_l = -6.2
        fields, nums = VGroup(), VGroup()
        for name, hi, lo in FMADD:
            r = Rectangle(width=(hi - lo + 1) * bw, height=0.62, stroke_color=LINE,
                          stroke_width=2, fill_color=PANEL, fill_opacity=1)
            r.move_to([bar_l + (31 - hi) * bw + r.width / 2, 0.0, 0])
            const = not name.startswith("r")
            t = mono(name, 24, DIM if const else TEXT).move_to(r)
            fields.add(VGroup(r, t))
            nums.add(mono(str(hi), 24, DIM).next_to(r, UP, buff=0.1).align_to(r, LEFT)
                     .shift(RIGHT * 0.05))
        nums.add(mono("0", 24, DIM).next_to(fields[-1][0], UP, buff=0.1)
                 .align_to(fields[-1][0], RIGHT).shift(LEFT * 0.05))
        self.play(LaggedStart(*[FadeIn(f[0]) for f in fields], lag_ratio=0.08),
                  FadeIn(nums), run_time=1.0)
        toks = {t.name: t for t in lines[1]}
        for f, src in zip(fields, FMADD_SRC):
            self.play(TransformFromCopy(toks[src], f[1]), f[0].animate.set_stroke(AMBER),
                      run_time=0.45)
        self.play(*[f[0].animate.set_stroke(LINE) for f in fields], run_time=0.4)
        c = cap(c, ["Each line is one encoding",
                    "operands and fixed bit ranges of a 32-bit instruction word"])

        self.play(Uncreate(hl), *[l.animate.set_opacity(1) for l in lines], run_time=0.6)
        gpu = [t for i in (2, 3) for t in lines[i] if t.name in ("texd", "sout") or "0x" in t.name]
        self.play(*[t.animate.set_color(RED_HI) for t in gpu], run_time=0.6)
        c = cap(c, ["The GPU instructions in RISC-V's custom opcode space",
                    "texd in custom-1, sout in custom-2"])

        outs = VGroup(block2("Scala decoder", "the hardware", 3.6, 1.0),
                      block2("C header", "simulator, driver, tests", 3.6, 1.0),
                      block2("Rust encoder", "borgc", 3.6, 1.0, RED_HI, RED_HI))
        outs.arrange(RIGHT, buff=0.9).move_to([0, -1.85, 0])
        src = fields.get_bottom()
        arrows = VGroup(*[arrow(src, o.get_top(), DIM) for o in outs])
        self.play(LaggedStart(*[GrowArrow(a) for a in arrows], lag_ratio=0.2),
                  LaggedStart(*[FadeIn(o, shift=DOWN * 0.15) for o in outs], lag_ratio=0.2),
                  run_time=1.3)
        ds = [Dot(color=AMBER, radius=0.08).move_to(src) for _ in outs]
        self.add(*ds)
        self.play(*[MoveAlongPath(d, Line(src, o.get_top())) for d, o in zip(ds, outs)],
                  run_time=0.9)
        self.play(*[FadeOut(d) for d in ds], *[o[0].animate.set_stroke(AMBER) for o in outs],
                  run_time=0.4)
        self.play(outs[0][0].animate.set_stroke(LINE), outs[1][0].animate.set_stroke(LINE),
                  outs[2][0].animate.set_stroke(RED_HI), run_time=0.5)
        cap(c, ["Generated, never written twice",
                "the hardware decoder, the C header and the compiler's encoder"])
        self.wait(1.0)


S = 4.6 / 320
BASE = -2.45


class Hoist(Part3):
    def bar(self, n, x, y0, stroke, fill, op):
        r = Rectangle(width=1.1, height=n * S, stroke_color=stroke, stroke_width=2,
                      fill_color=fill, fill_opacity=op)
        return r.move_to([x, y0 + n * S / 2, 0])

    def construct(self):
        self.add(section_label(SEC))
        fx, vx = -5.5, -3.5
        f_lo = self.bar(133, fx, BASE, RED_HI, RED, 0.35)
        f_hi = self.bar(187, fx, BASE + 133 * S, RED_HI, RED, 0.35)
        v = self.bar(87, vx, BASE, STEEL, STEEL, 0.25)
        f_lab = VGroup(txt("fragment", 24, TEXT, BOLD), txt("per pixel", 24, DIM)) \
            .arrange(DOWN, buff=0.08).next_to([fx, BASE, 0], DOWN, buff=0.15)
        v_lab = VGroup(txt("vertex", 24, TEXT, BOLD), txt("per triangle", 24, DIM)) \
            .arrange(DOWN, buff=0.08).next_to([vx, BASE, 0], DOWN, buff=0.15).align_to(f_lab, UP)
        f_n = txt("320", 28, TEXT, BOLD).next_to(f_hi, UP, buff=0.12)
        v_n = txt("87", 28, TEXT, BOLD).next_to(v, UP, buff=0.12)
        self.play(GrowFromEdge(VGroup(f_lo, f_hi), DOWN), GrowFromEdge(v, DOWN),
                  FadeIn(f_lab), FadeIn(v_lab), run_time=1.2)
        self.play(FadeIn(f_n), FadeIn(v_n), run_time=0.5)

        tri = Polygon([-2.3, -1.9, 0], [0.75, -1.4, 0], [-0.9, 1.7, 0], stroke_color=TEXT,
                      stroke_width=3, fill_color=PANEL, fill_opacity=1)
        px = VGroup(*[Dot([x, y, 0], radius=0.05, color=DIM)
                      for x in np.arange(-2.1, 0.8, 0.26) for y in np.arange(-1.75, 1.7, 0.26)
                      if self.inside(tri, x, y)])
        self.play(Create(tri), LaggedStart(*[FadeIn(p) for p in px], lag_ratio=0.01),
                  run_time=1.4)
        c = self.cap(None, ["Instructions per shader run", "the fragment shader runs per pixel,",
                            "the vertex shader per triangle"], 1.3)

        self.play(f_hi.animate.set_fill(AMBER, 0.75).set_stroke(AMBER),
                  px.animate.set_color(AMBER), run_time=0.8)
        self.play(px.animate.set_color(DIM), run_time=0.5)
        self.play(px.animate.set_color(AMBER), run_time=0.5)
        self.play(px.animate.set_color(DIM), run_time=0.5)
        c = self.cap(c, ["The same at every pixel", "what the fragment shader computes",
                         "from push constants alone"], 1.3)

        pre = mono("nir_opt_preamble", 24, AMBER).next_to(f_hi, UP, buff=0.12) \
            .align_to(f_hi, LEFT)
        self.play(FadeOut(f_n), FadeIn(pre, shift=DOWN * 0.1), run_time=0.6)
        c = self.cap(c, ["nir_opt_preamble finds it", "Mesa's pass, borgc uses it as is"], 1.3)

        v_add = self.bar(194, vx, BASE + 87 * S, AMBER, AMBER, 0.75)
        f_n2 = txt("133", 28, TEXT, BOLD).next_to(f_lo, UP, buff=0.12)
        v_n2 = txt("281", 28, TEXT, BOLD).next_to(v_add, UP, buff=0.12)
        self.play(FadeOut(pre), ReplacementTransform(f_hi, v_add), FadeOut(v_n),
                  run_time=1.4)
        self.play(FadeIn(f_n2, shift=DOWN * 0.1), FadeIn(v_n2, shift=DOWN * 0.1), run_time=0.6)
        c = self.cap(c, ["Moved to the vertex shader", "fragment: 320 → 133 per pixel",
                         "vertex: 87 → 281 per triangle"], 1.3)

        corner = Dot(tri.get_vertices()[2], radius=0.11, color=AMBER)
        self.play(FadeIn(corner, scale=2), run_time=0.5)
        rays = VGroup(*[Line(corner.get_center(), p.get_center(), stroke_width=1.5,
                             stroke_color=AMBER, stroke_opacity=0.5) for p in px[::3]])
        self.play(LaggedStart(*[Create(r) for r in rays], lag_ratio=0.02),
                  px.animate.set_color(AMBER), run_time=1.2)
        self.play(FadeOut(rays), run_time=0.5)
        c = self.cap(c, ["Once per triangle", "passed on to the pixels",
                         "as flat varyings"], 1.3)
        c = self.cap(c, ["Why not once per draw?", "other GPUs have a unit for that;",
                         "on Borg, the vertex shader is cheapest"],
                     1.3)
        self.wait(1.0)

    @staticmethod
    def inside(tri, x, y):
        a, b, cc = [p[:2] for p in tri.get_vertices()]

        def s(p, q, r):
            return (p[0] - r[0]) * (q[1] - r[1]) - (q[0] - r[0]) * (p[1] - r[1])
        pt = (x, y)
        d1, d2, d3 = s(pt, a, b), s(pt, b, cc), s(pt, cc, a)
        return (d1 > 0.4 and d2 > 0.4 and d3 > 0.4) or (d1 < -0.4 and d2 < -0.4
                                                      and d3 < -0.4)


ROWS = [("Simulator", "shared memory", "shared memory"),
        ("Board over USB", "changed pages, before a job", "dirty pages, after a job"),
        ("Linux on the board", "GEM objects, no copy", "write-through cache, flushed")]


class OneHeap(Part3):
    def construct(self):
        self.add(section_label(SEC))
        pages = VGroup(*[box(0.48, 0.6, LINE, PANEL, 0.04) for _ in range(24)])
        pages.arrange(RIGHT, buff=0.045).move_to([0, 1.95, 0])
        head = VGroup(txt("device heap at GPU address", 24, DIM), mono("0x0840_0000", 24, AMBER)) \
            .arrange(RIGHT, buff=0.2).next_to(pages, UP, buff=0.2).align_to(pages, LEFT)
        regs = [("vertex buffer", 0, 5, STEEL), ("texture", 6, 12, STEEL),
                ("render target", 14, 22, RED_HI)]
        reg_l = VGroup()
        for name, a, b, col in regs:
            g = VGroup(*pages[a:b])
            reg_l.add(txt(name, 24, DIM).next_to(g, DOWN, buff=0.15))
        self.play(LaggedStart(*[FadeIn(p, shift=UP * 0.1) for p in pages], lag_ratio=0.03),
                  FadeIn(head), run_time=1.2)
        self.play(*[VGroup(*pages[a:b]).animate.set_fill(col, 0.3).set_stroke(col)
                    for _, a, b, col in regs], FadeIn(reg_l), run_time=0.9)
        c = self.cap(None, ["One device heap", "buffers, images and render targets live in it"],
                     -2.8, x=-6.3, maxw=12.6)

        cx = [-6.3, -2.6, 2.05]
        cwid = [3.5, 4.4, 4.6]
        hdr = VGroup(txt("Target", 24, DIM, BOLD), txt("CPU writes reach the GPU", 24, AMBER, BOLD),
                     txt("GPU writes reach the CPU", 24, RED_HI, BOLD))
        hy = 0.6
        for t, x in zip(hdr, cx):
            t.move_to([x + t.width / 2, 0, 0]).align_to([0, hy + 0.13, 0], UP)
        rule = Line([-6.3, hy - 0.32, 0], [6.65, hy - 0.32, 0], stroke_color=LINE, stroke_width=2)
        self.play(FadeIn(hdr), Create(rule), run_time=0.8)

        def row(i):
            y = hy - 0.8 - i * 0.72
            g = VGroup()
            for s, x, w, j in zip(ROWS[i], cx, cwid, range(3)):
                t = txt(s, 26, TEXT, BOLD if j == 0 else NORMAL)
                if t.width > w - 0.15:
                    t.scale_to_fit_width(w - 0.15)
                g.add(t.move_to([x + t.width / 2, 0, 0]).align_to([0, y + 0.15, 0], UP))
            return g

        def flash(idx, col, t=0.5):
            g = VGroup(*[pages[k] for k in idx])
            self.play(g.animate.set_fill(col, 0.9), run_time=t)
            return g

        def restore(t=0.5):
            self.play(*[VGroup(*pages[a:b]).animate.set_fill(col, 0.3) for _, a, b, col in regs],
                      *[pages[k].animate.set_fill(PANEL, 1) for k in (5, 12, 13, 22, 23)],
                      run_time=t)

        r0 = row(0)
        self.play(LaggedStart(*[FadeIn(t, shift=RIGHT * 0.15) for t in r0], lag_ratio=0.2),
                  run_time=0.9)
        flash(range(24), AMBER, 0.6)
        restore()
        c = self.cap(c, ["The simulator", "driver and GPU share one memory"], -2.8, x=-6.3,
                     maxw=12.6)

        r1 = row(1)
        self.play(FadeIn(r1[0], shift=RIGHT * 0.15), run_time=0.5)
        self.play(FadeIn(r1[1], shift=RIGHT * 0.15), run_time=0.5)
        flash((1, 2, 8, 9), AMBER)
        restore(0.4)
        self.play(FadeIn(r1[2], shift=RIGHT * 0.15), run_time=0.5)
        flash((15, 16, 17, 20), RED_HI)
        restore(0.4)
        c = self.cap(c, ["The board over USB", "only the pages that changed cross the wire"],
                     -2.8, x=-6.3, maxw=12.6)

        r2 = row(2)
        self.play(LaggedStart(*[FadeIn(t, shift=RIGHT * 0.15) for t in r2], lag_ratio=0.2),
                  run_time=0.9)
        objs = VGroup(*[SurroundingRectangle(VGroup(*pages[a:b]), color=TEXT, buff=0.06,
                                             corner_radius=0.06) for _, a, b, _ in regs])
        self.play(LaggedStart(*[Create(o) for o in objs], lag_ratio=0.2), run_time=1.0)
        flash(range(14, 22), RED_HI, 0.6)
        restore()
        c = self.cap(c, ["Linux on the board", "the heap's buffers are GEM objects, used in place"],
                     -2.8, x=-6.3, maxw=12.6)
        self.play(FadeOut(objs), Indicate(head[1], color=AMBER, scale_factor=1.15), run_time=0.8)
        self.cap(c, ["One heap at the same GPU address everywhere",
                     "buffers, images and render targets are used in place"], -2.8, x=-6.3,
                 maxw=12.6)
        self.wait(1.0)
