"""Part 5, lessons and what is next."""
from style import *

CAP_X, CAP_W = 2.3, 4.6
SX = -2.4                  # the stage's centre
MONO = "DejaVu Sans Mono"


def arrow(a, b, color=DIM, sw=3):
    return Arrow(a, b, buff=0.06, stroke_width=sw, color=color, tip_length=0.18,
                 max_tip_length_to_length_ratio=0.4)


def title_under_label(s, label):
    t = txt(s, 40, TEXT, BOLD)
    return t.next_to(label, DOWN, buff=0.3, aligned_edge=LEFT)


class Lessons(Paced):
    def cap(self, old, lines, y=-0.4, nb=1):
        c = VGroup(*[txt(l, 30, TEXT if i < nb else DIM, BOLD if i < nb else NORMAL)
                     for i, l in enumerate(lines)]).arrange(DOWN, aligned_edge=LEFT, buff=0.18)
        if c.width > CAP_W:
            c.scale_to_fit_width(CAP_W)
        c.move_to([CAP_X + c.width / 2, y, 0])
        anims = [FadeIn(c, shift=RIGHT * 0.2)]
        if old is not None:
            anims.insert(0, FadeOut(old, shift=LEFT * 0.1))
        self.play(*anims, run_time=0.8)
        return c

    def construct(self):
        lab = section_label("Lessons and what is next")
        self.add(lab)
        title = title_under_label("Lessons for a new implementation", lab)
        self.play(FadeIn(title, shift=UP * 0.1), run_time=0.8)
        c = None

        # 1. api first, compute early.
        names = ["api", "compute", "pipeline", "texture", "glsl", "spirv_assembly"]
        rows = VGroup()
        for i, n in enumerate(names):
            l = txt(n, 24, DIM)
            bar = Rectangle(width=3.6, height=0.36, stroke_color=LINE, stroke_width=2,
                            fill_color=PANEL, fill_opacity=1)
            y = 0.9 - i * 0.62
            bar.move_to([SX + 1.0, y, 0])
            l.next_to(bar, LEFT, buff=0.25)
            rows.add(VGroup(l, bar))
        self.play(LaggedStart(*[FadeIn(r) for r in rows], lag_ratio=0.1), run_time=1.0)

        def fill(row, color=AMBER):
            bar = row[1]
            f = Rectangle(width=bar.width, height=bar.height, stroke_width=0,
                          fill_color=color, fill_opacity=0.85).move_to(bar)
            f.stretch_to_fit_width(0.01).align_to(bar, LEFT)
            row.add(f)
            return f.animate.stretch_to_fit_width(bar.width).align_to(bar, LEFT)

        c = self.cap(c, ["1  Bring up the api", "group first",
                         "the API basics that every", "other test group stands on"], nb=2)
        self.play(fill(rows[0]), rows[0][0].animate.set_color(TEXT), run_time=1.2)
        self.wait(1.0)
        c = self.cap(c, ["... and compute early", "many shader tests run",
                         "as compute shaders"])
        self.play(fill(rows[1]), rows[1][0].animate.set_color(TEXT), run_time=1.2)
        paths = [ArcBetweenPoints(rows[k][1].get_right() + RIGHT * 0.1,
                                  rows[1][1].get_right() + RIGHT * 0.1, angle=PI / 2)
                 for k in (4, 5)]
        trails = VGroup(*[DashedVMobject(p.copy().set_stroke(DIM, 2), num_dashes=10)
                          for p in paths])
        self.play(Create(trails), run_time=0.5)
        for _ in range(2):
            ds = [Dot(color=AMBER, radius=0.07).move_to(p.get_start()) for p in paths]
            self.play(*[MoveAlongPath(d, p) for d, p in zip(ds, paths)], run_time=0.9)
            self.remove(*ds)
        self.wait(1.4)
        self.play(FadeOut(rows), FadeOut(trails), run_time=0.5)

        # 2. FPGA early, byte for byte.
        bytes_ = ["1f", "a6", "e2", "5a", "00", "c4", "33", "ff"]
        sim = block("simulator", 2.0, 0.6, size=24)
        fpga = block("FPGA", 2.0, 0.6, STEEL, size=24, color=STEEL)
        sim.move_to([SX - 2.5, 0.5, 0])
        fpga.move_to([SX - 2.5, -1.4, 0])

        def byte_row(ref):
            cells = VGroup(*[VGroup(Square(0.5, stroke_color=LINE, stroke_width=2),
                                    Text(b, font=MONO, font_size=24, color=TEXT))
                             for b in bytes_]).arrange(RIGHT, buff=0.06)
            for cl in cells:
                cl[1].move_to(cl[0])
            return cells.next_to(ref, RIGHT, buff=0.35)

        r1, r2 = byte_row(sim), byte_row(fpga)
        self.play(FadeIn(sim), FadeIn(fpga), run_time=0.6)
        c = self.cap(c, ["2  Get onto an FPGA early", "and check it byte for byte",
                         "against the simulator"])
        self.play(LaggedStart(*[FadeIn(x) for x in r1], lag_ratio=0.15),
                  LaggedStart(*[FadeIn(x) for x in r2], lag_ratio=0.15), run_time=1.6)
        eqs = VGroup(*[Line(a.get_bottom(), b.get_top(), stroke_color=AMBER, stroke_width=3)
                       for a, b in zip(r1, r2)])
        self.play(LaggedStart(*[Create(e) for e in eqs], lag_ratio=0.15),
                  LaggedStart(*[AnimationGroup(a[0].animate.set_stroke(AMBER),
                                               b[0].animate.set_stroke(AMBER))
                                for a, b in zip(r1, r2)], lag_ratio=0.15), run_time=1.6)
        c = self.cap(c, ["The fast loop and the", "visible one agree"], nb=2)
        self.wait(1.8)
        self.play(FadeOut(VGroup(sim, fpga, r1, r2, eqs)), run_time=0.5)

        # 3. Refuse what the compiler cannot do.
        sh = block("shader", 1.7, 0.7, size=24).move_to([SX - 2.9, 0.2, 0])
        bc = block("borgc", 1.7, 0.7, RED_HI, size=26, weight=BOLD).move_to([SX - 0.4, 0.2, 0])
        ok = block("Borg ISA", 2.0, 0.7, AMBER, size=24, color=AMBER).move_to([SX + 2.6, 1.3, 0])
        no = block("refused:\npipeline fails", 2.3, 0.95, RED_HI, size=24) \
            .move_to([SX + 2.6, -0.2, 0])
        bad = block("wrong code,\npass by luck", 2.3, 0.95, LINE, size=24, color=DIM) \
            .move_to([SX + 2.6, -1.7, 0])
        a_in = arrow(sh.get_right(), bc.get_left())
        a_ok = arrow(bc.get_right(), ok.get_left(), AMBER)
        a_no = arrow(bc.get_right(), no.get_left(), RED_HI)
        a_bad = DashedVMobject(arrow(bc.get_right(), bad.get_left()), num_dashes=12)
        self.play(FadeIn(sh), GrowArrow(a_in), FadeIn(bc), run_time=0.8)
        c = self.cap(c, ["3  Refuse what the", "compiler cannot do"], nb=2)
        d = Dot(color=AMBER, radius=0.09).move_to(sh.get_right())
        self.play(d.animate.move_to(bc.get_center()), run_time=0.5)
        self.play(GrowArrow(a_ok), FadeIn(ok), d.animate.move_to(ok.get_left()), run_time=0.7)
        self.play(FadeOut(d), run_time=0.2)
        d = Dot(color=RED_HI, radius=0.09).move_to(sh.get_right())
        self.play(d.animate.move_to(bc.get_center()), run_time=0.5)
        self.play(bc[0].animate.set_fill(RED, 0.5), run_time=0.3)
        self.play(GrowArrow(a_no), FadeIn(no), d.animate.move_to(no.get_left()),
                  bc[0].animate.set_fill(PANEL, 1), run_time=0.7)
        self.play(FadeOut(d), run_time=0.2)
        c = self.cap(c, ["An honest failure", "if borgc cannot compile it",
                         "correctly, it says so"])
        self.wait(1.4)
        x = Cross(Square(0.4), stroke_color=RED_HI, stroke_width=5).next_to(bad, RIGHT, buff=0.2)
        self.play(Create(a_bad), FadeIn(bad), run_time=0.7)
        self.play(Create(x), run_time=0.5)
        c = self.cap(c, ["Never a lucky pass", "a wrongly compiled shader",
                         "can pass, and the bug hides"])
        self.wait(2.0)
        self.play(FadeOut(VGroup(sh, bc, ok, no, bad, a_in, a_ok, a_no, a_bad, x)),
                  run_time=0.5)

        # 4. One source of truth for the ISA.
        f = block("isa/rv_i", 2.6, 0.8, AMBER, "#1F1A12", 26, AMBER, BOLD) \
            .move_to([SX - 2.2, -0.1, 0])
        outs = VGroup(*[block(s, 2.8, 0.7, size=24) for s in
                        ("hardware decoder", "C header", "compiler encoder")]
                      ).arrange(DOWN, buff=0.45).move_to([SX + 2.0, -0.1, 0])
        arrs = VGroup(*[arrow(f.get_right(), o.get_left()) for o in outs])
        self.play(FadeIn(f, shift=RIGHT * 0.2), run_time=0.6)
        c = self.cap(c, ["4  One source of truth", "for the ISA",
                         "one file, riscv-opcodes format"], nb=2)
        self.play(LaggedStart(*[GrowArrow(a) for a in arrs], lag_ratio=0.2),
                  LaggedStart(*[FadeIn(o, shift=RIGHT * 0.2) for o in outs], lag_ratio=0.2),
                  run_time=1.2)
        for _ in range(2):
            ds = [Dot(color=AMBER, radius=0.08).move_to(f.get_right()) for _ in outs]
            self.play(*[d.animate.move_to(o.get_left()) for d, o in zip(ds, outs)],
                      run_time=0.7)
            self.play(*[FadeOut(d) for d in ds],
                      *[o[0].animate.set_stroke(AMBER) for o in outs], run_time=0.25)
            self.play(*[o[0].animate.set_stroke(LINE) for o in outs], run_time=0.25)
        c = self.cap(c, ["They can never disagree", "adding an instruction",
                         "is one line"])
        self.wait(2.0)
        self.play(FadeOut(VGroup(f, outs, arrs)), run_time=0.5)

        # 5. Distrust a pass that comes too fast.
        n = 6
        grid = VGroup(*[Square(0.42, stroke_color=LINE, stroke_width=1.5, fill_color=PANEL,
                               fill_opacity=1) for _ in range(n * n)]
                      ).arrange_in_grid(n, n, buff=0.04).move_to([SX - 1.2, -0.5, 0])
        frame = SurroundingRectangle(grid, buff=0.1, stroke_color=LINE, stroke_width=2)
        self.play(FadeIn(grid), Create(frame), run_time=0.7)
        c = self.cap(c, ["5  Distrust a pass", "that comes too fast"], nb=2)
        half = [grid[i] for i in range(n * n // 2)]
        self.play(LaggedStart(*[s.animate.set_fill(RED, 0.7) for s in half], lag_ratio=0.08),
                  run_time=1.6)
        ps = txt("Pass", 40, AMBER, BOLD).next_to(frame, RIGHT, buff=0.6)
        tm = txt("too soon", 26, DIM).next_to(ps, DOWN, buff=0.2)
        self.play(FadeIn(ps, scale=1.3), FadeIn(tm), run_time=0.5)
        self.wait(0.8)
        q = SurroundingRectangle(VGroup(*grid[n * n // 2:]), buff=0.06, stroke_color=RED_HI,
                                 stroke_width=4)
        self.play(Create(q), ps.animate.set_color(RED_HI), run_time=0.7)
        c = self.cap(c, ["A simulator read", "gave up early",
                         "slow cases passed", "with a half-drawn image"], nb=2)
        self.wait(2.4)
        self.play(FadeOut(VGroup(grid, frame, ps, tm, q)), run_time=0.5)

        # 6. Record what the driver sends; check refactorings against it.
        drv = block("borgvk", 1.9, 0.7, RED_HI, size=24).move_to([SX - 3.0, 0.7, 0])
        rec = block("recording", 2.2, 0.7, AMBER, "#1F1A12", 24, AMBER, BOLD) \
            .move_to([SX + 2.4, 0.7, 0])
        drv2 = block("borgvk,\nrefactored", 1.9, 0.95, RED_HI, size=24) \
            .move_to([SX - 3.0, -1.6, 0])
        cmp_ = block("compare", 2.2, 0.7, size=24).move_to([SX + 2.4, -1.6, 0])
        a1 = arrow(drv.get_right(), rec.get_left(), AMBER)
        a2 = arrow(drv2.get_right(), cmp_.get_left(), AMBER)
        a3 = arrow(rec.get_bottom(), cmp_.get_top(), AMBER)
        self.play(FadeIn(drv), GrowArrow(a1), FadeIn(rec), run_time=0.8)
        c = self.cap(c, ["6  Record what", "the driver sends",
                         "the command streams", "of the test runs"], nb=2)

        def stream(a, n=5):
            ps = [packet().move_to(a.get_start()) for _ in range(n)]
            self.play(LaggedStart(*[MoveAlongPath(p, a.copy()) for p in ps], lag_ratio=0.25),
                      run_time=1.6, rate_func=linear)
            self.remove(*ps)

        stream(a1)
        self.play(FadeIn(drv2), GrowArrow(a2), FadeIn(cmp_), GrowArrow(a3), run_time=0.8)
        stream(a2)
        chk = txt("same bytes", 28, AMBER, BOLD).next_to(cmp_, DOWN, buff=0.3)
        self.play(cmp_[0].animate.set_stroke(AMBER), FadeIn(chk, shift=UP * 0.1),
                  run_time=0.6)
        c = self.cap(c, ["Check a refactoring", "in minutes, not with",
                         "a full test run"])
        self.wait(2.6)
        self.play(FadeOut(VGroup(drv, rec, drv2, cmp_, a1, a2, a3, chk)), FadeOut(c),
                  run_time=0.6)

        recap = VGroup(*[txt(s, 34) for s in [
            "1  api first, compute early",
            "2  an FPGA early, byte for byte",
            "3  refuse what the compiler cannot do",
            "4  one source of truth for the ISA",
            "5  distrust a pass that comes too fast",
            "6  record what the driver sends"]]).arrange(DOWN, aligned_edge=LEFT, buff=0.3)
        recap.move_to([0, -0.5, 0])
        self.play(LaggedStart(*[FadeIn(r, shift=RIGHT * 0.2) for r in recap], lag_ratio=0.25),
                  run_time=2.0)
        self.wait(4.0)


def packet(color=AMBER):
    return Square(0.18, stroke_width=0, fill_color=color, fill_opacity=1)


class Next(Paced):
    def construct(self):
        lab = section_label("Lessons and what is next")
        self.add(lab)
        title = title_under_label("Next", lab)
        self.play(FadeIn(title, shift=UP * 0.1), run_time=0.8)
        xs = [-4.5, 0.0, 4.5]
        py, pw, ph = 0.45, 4.1, 3.1
        panels = [box(pw, ph).move_to([x, py, 0]) for x in xs]

        def cap(i, lines):
            g = caption(lines, 28)
            if g.width > pw:
                g.scale_to_fit_width(pw)
            g.next_to(panels[i], DOWN, buff=0.35)
            g.align_to(panels[i], LEFT)
            return g

        # 1. The two CTS test fixes the board run needed, upstream.
        p = panels[0]
        self.play(FadeIn(p), run_time=0.5)
        prs = VGroup(*[block(n, 1.3, 0.55, AMBER, "#1F1A12", 22, AMBER, BOLD)
                       for n in ("#664", "#665")]).arrange(RIGHT, buff=0.3)
        prs.move_to(p.get_top() + DOWN * 0.75)
        cts = block("VK-GL-CTS", 2.6, 0.7, LINE, size=24).move_to(p.get_center() + DOWN * 0.7)
        self.play(FadeIn(prs), FadeIn(cts), run_time=0.6)
        c1 = cap(0, ["The two CTS test fixes", "merged upstream"])
        self.play(FadeIn(c1, shift=UP * 0.1), run_time=0.6)
        self.play(*[pr.animate.move_to(cts.get_center()).scale(0.5).set_opacity(0) for pr in prs],
                  run_time=1.6)
        c = cts.get_center()
        tick = VMobject(stroke_color=AMBER, stroke_width=7).set_points_as_corners(
            [c + [-0.25, 0.75, 0], c + [-0.05, 0.55, 0], c + [0.3, 1.0, 0]])
        self.play(Create(tick), run_time=0.6)
        self.wait(1.8)

        # 2. The fastest vkcube under Linux on Hutt, all on the board.
        p = panels[1]
        self.play(FadeIn(p), run_time=0.5)
        scr = box(2.3, 1.6, LINE, "#0C0C0C", 0.05).move_to(p.get_top() + DOWN * 1.05)
        hutt = block("Hutt · Linux", 1.8, 0.55, STEEL, "#151A1D", 22, STEEL, BOLD)
        borg = block("Borg", 1.5, 0.55, RED_HI, size=22, color=RED_HI, weight=BOLD)
        VGroup(hutt, borg).arrange(RIGHT, buff=0.2).move_to(p.get_bottom() + UP * 0.5)
        ang = ValueTracker(0.0)
        verts = [np.array([x, y, z]) for x in (-1, 1) for y in (-1, 1) for z in (-1, 1)]
        edges = [(i, j) for i in range(8) for j in range(i + 1, 8)
                 if np.sum(np.abs(verts[i] - verts[j])) == 2]
        ctr = scr.get_center()

        def cube():
            a = ang.get_value()
            ry = np.array([[np.cos(a), 0, np.sin(a)], [0, 1, 0], [-np.sin(a), 0, np.cos(a)]])
            b = 0.45
            rx = np.array([[1, 0, 0], [0, np.cos(b), -np.sin(b)], [0, np.sin(b), np.cos(b)]])
            pts = [rx @ ry @ v * 0.42 for v in verts]
            return VGroup(*[Line(ctr + [pts[i][0], pts[i][1], 0],
                                 ctr + [pts[j][0], pts[j][1], 0],
                                 stroke_color=AMBER, stroke_width=3) for i, j in edges])

        cb = always_redraw(cube)
        self.play(FadeIn(scr), FadeIn(hutt), FadeIn(borg), FadeIn(cb), run_time=0.6)
        c2 = cap(1, ["The fastest vkcube", "under Linux on Hutt,", "all on the board"])
        self.play(FadeIn(c2, shift=UP * 0.1), ang.animate.set_value(0.6), run_time=0.6,
                  rate_func=linear)
        self.play(ang.animate.set_value(4.6), run_time=4.0, rate_func=linear)

        # 3. The ASIC flow again, and the early chip from Tiny Tapeout.
        p = panels[2]
        self.play(FadeIn(p), ang.animate.set_value(5.1), run_time=0.5, rate_func=linear)
        die = Square(1.3, stroke_color=RED_HI, stroke_width=3, fill_color="#1A1414",
                     fill_opacity=1).move_to(p.get_center() + LEFT * 0.75 + UP * 0.05)
        pins = VGroup()
        for k in range(6):
            t = -0.5 + k * 0.2
            for v, h in ((UP, False), (DOWN, False), (LEFT, True), (RIGHT, True)):
                ln = Line(ORIGIN, v * 0.16, stroke_color=DIM, stroke_width=3)
                off = UP * t if h else RIGHT * t
                pins.add(ln.move_to(die.get_center() + v * 0.73 + off))
        rows = VGroup(*[Rectangle(width=1.05, height=0.09, stroke_width=0, fill_color=RED,
                                  fill_opacity=0.6) for _ in range(6)]
                      ).arrange(DOWN, buff=0.07).move_to(die)
        dl = txt("LibreLane\nGF180", 22, DIM).next_to(die, DOWN, buff=0.25)
        tt = Square(0.75, stroke_color=AMBER, stroke_width=3, fill_color="#1F1A12",
                    fill_opacity=1).move_to(p.get_center() + RIGHT * 1.2 + UP * 0.05)
        tl = txt("Tiny\nTapeout", 22, DIM).next_to(tt, DOWN, buff=0.25)
        self.play(Create(die), LaggedStart(*[GrowFromCenter(x) for x in pins], lag_ratio=0.02),
                  ang.animate.set_value(5.8), run_time=1.0, rate_func=linear)
        self.play(LaggedStart(*[GrowFromEdge(r, LEFT) for r in rows], lag_ratio=0.15),
                  FadeIn(dl), ang.animate.set_value(6.8), run_time=1.2, rate_func=linear)
        c3 = cap(2, ["The ASIC flow again", "and an early Borg on a", "Tiny Tapeout chip"])
        self.play(FadeIn(c3, shift=UP * 0.1), FadeIn(tt, scale=0.6), FadeIn(tl),
                  ang.animate.set_value(7.6), run_time=0.8, rate_func=linear)
        due = txt("due back in February", 24, AMBER, BOLD).move_to(p.get_top() + DOWN * 0.3)
        self.play(FadeIn(due, shift=DOWN * 0.1), tt.animate.set_fill(AMBER, 0.35),
                  ang.animate.set_value(8.6), run_time=1.0, rate_func=linear)
        self.play(ang.animate.set_value(8.6 + 6.0), run_time=6.0, rate_func=linear)
