"""Part 4, running the CTS against the hardware: simulator, board, throughput, bugs."""
from style import *

SEC = "Running the CTS against the hardware"
CAP_X, CAP_Y = -6.6, -2.85


def check(c=AMBER, s=0.5):
    return VMobject(stroke_color=c, stroke_width=7).set_points_as_corners(
        [[-0.5, 0, 0], [-0.15, -0.35, 0], [0.5, 0.4, 0]]).scale(s)


def cross(c=RED_HI, s=0.22):
    return VGroup(Line([-1, -1, 0], [1, 1, 0]), Line([-1, 1, 0], [1, -1, 0])).set_stroke(c, 7) \
        .scale(s)


def pages(rows, cols, s=0.32, gap=0.08, stroke=LINE):
    return VGroup(*[Square(s, stroke_color=stroke, stroke_width=2, fill_color=PANEL,
                           fill_opacity=1) for _ in range(rows * cols)]
                  ).arrange_in_grid(rows, cols, buff=gap)


def image(k, n=8, s=0.17):
    """A small rendered frame: a triangle with a gradient, different for each k."""
    import numpy as np
    vs = [((0.1, 0.9), (0.9, 0.75), (0.4, 0.05)), ((0.85, 0.9), (0.15, 0.6), (0.7, 0.1)),
          ((0.2, 0.1), (0.9, 0.3), (0.3, 0.95))][k % 3]
    cs = [ManimColor(RED_HI), ManimColor(AMBER), ManimColor(STEEL)]
    sq = []
    for j in range(n):
        for i in range(n):
            p = ((i + 0.5) / n, 1 - (j + 0.5) / n)
            (x0, y0), (x1, y1), (x2, y2) = vs
            d = (y1 - y2) * (x0 - x2) + (x2 - x1) * (y0 - y2)
            a = ((y1 - y2) * (p[0] - x2) + (x2 - x1) * (p[1] - y2)) / d
            b = ((y2 - y0) * (p[0] - x2) + (x0 - x2) * (p[1] - y2)) / d
            c = 1 - a - b
            col = ManimColor(PANEL)
            if min(a, b, c) >= 0:
                rgb = a * cs[0].to_rgb() + b * cs[1].to_rgb() + c * cs[2].to_rgb()
                col = ManimColor(np.clip(rgb, 0, 1))
            sq.append(Square(s, stroke_width=0, fill_color=col, fill_opacity=1))
    return VGroup(*sq).arrange_in_grid(n, n, buff=0.02)


class P4(Paced):
    def setup_part(self):
        self.add(section_label(SEC))
        self.c = None

    def cap(self, lines, wait=None, size=30):
        c = caption(lines, size)
        if c.width > 12.8:
            c.scale_to_fit_width(12.8)
        c.move_to([CAP_X + c.width / 2, CAP_Y, 0])
        anims = [FadeIn(c, shift=UP * 0.15)]
        if self.c is not None:
            self.settle()
            anims.insert(0, FadeOut(self.c, shift=UP * 0.1))
        self.play(*anims, run_time=0.7)
        self.c = c
        self.shown(lines, c)
        if wait is None:
            self.settle()
        else:
            self.wait(wait)

    def flow(self, path, n=4, run_time=1.2, color=AMBER, r=0.07):
        dots = [Dot(color=color, radius=r).move_to(path.get_start()) for _ in range(n)]
        self.play(LaggedStart(*[MoveAlongPath(d, path) for d in dots], lag_ratio=0.25),
                  run_time=run_time)
        self.remove(*dots)


class Simulator(P4):
    def construct(self):
        self.setup_part()
        y = 1.0
        cts = block("Vulkan CTS", 2.3, 1.0, "#5A564F", size=26, color=DIM).move_to([-5.4, y, 0])
        drv = block("borgvk", 2.3, 1.0, RED_HI, size=26).move_to([-2.4, y, 0])
        a1 = Arrow(cts.get_right(), drv.get_left(), buff=0.08, stroke_color=DIM,
                   stroke_width=3, max_tip_length_to_length_ratio=0.3)
        sim = box(5.6, 3.4, RED_HI, "#1A1414", 0.08, 3).move_to([3.4, y, 0])
        sim_l = txt("the simulator", 24, RED_HI, BOLD).next_to(sim, UP, buff=0.12) \
            .align_to(sim, LEFT)
        rtl = block("Borg RTL\n(Chisel)", 1.8, 1.1, LINE, size=24).move_to([1.65, 1.9, 0])
        hutt = DashedVMobject(box(2.0, 0.8, STEEL, BG), num_dashes=30).move_to([1.65, 0.1, 0])
        hutt_l = txt("Hutt (CPU)", 24, STEEL).move_to(hutt)
        nat = block("native code", 1.9, 1.1, AMBER, size=24, color=AMBER).move_to([5.1, 1.9, 0])
        a2 = Arrow(rtl.get_right(), nat.get_left(), buff=0.08, stroke_color=AMBER,
                   stroke_width=3, max_tip_length_to_length_ratio=0.3)
        arc_l = txt("arcilator", 24, DIM).next_to(a2, DOWN, buff=0.15)
        stream = Line(drv.get_right(), [sim.get_left()[0], y, 0], stroke_color=AMBER,
                      stroke_width=4)
        st_l = txt("commands", 24, DIM).next_to(stream, DOWN, buff=0.15)

        self.play(FadeIn(sim), FadeIn(sim_l), run_time=0.8)
        self.play(FadeIn(rtl, shift=DOWN * 0.2), FadeIn(hutt), FadeIn(hutt_l), run_time=0.8)
        self.cap(["The simulator first", "the GPU's RTL, without the CPU"], wait=0.6)
        x = cross().next_to(hutt, RIGHT, buff=0.25)
        self.play(Create(x), hutt.animate.set_opacity(0.3), hutt_l.animate.set_opacity(0.3),
                  run_time=0.7)
        self.wait(1.2)
        self.play(GrowArrow(a2), FadeIn(arc_l), run_time=0.8)
        self.play(TransformFromCopy(rtl, nat), run_time=1.0)
        self.cap(["Compiled to native code", "by CIRCT's arcilator"])

        self.play(FadeIn(cts, shift=RIGHT * 0.2), GrowArrow(a1), FadeIn(drv, shift=RIGHT * 0.2),
                  Create(stream), FadeIn(st_l), run_time=1.0)
        self.flow(stream, 5, 1.4)
        self.cap(["The same command stream as the hardware", "borgvk cannot tell the difference"],
                 wait=0.3)
        self.flow(stream, 5, 1.4)
        self.wait(0.6)

        br = VGroup(Line([drv.get_left()[0], -1.05, 0], [sim.get_right()[0], -1.05, 0]),
                    Line([drv.get_left()[0], -0.9, 0], [drv.get_left()[0], -1.05, 0]),
                    Line([sim.get_right()[0], -0.9, 0], [sim.get_right()[0], -1.05, 0])
                    ).set_stroke(DIM, 2)
        br_l = txt("one Vulkan device", 24, DIM).next_to(br, DOWN, buff=0.12)
        self.play(Create(br), FadeIn(br_l), run_time=0.8)
        self.cap(["The CTS sees an ordinary Vulkan device", "and runs its tests unchanged"])

        self.play(FadeOut(br), FadeOut(br_l), run_time=0.5)
        tr = ValueTracker(0)
        num = always_redraw(lambda: txt(f"{int(tr.get_value()):,}", 32, AMBER, BOLD)
                            .move_to([4.75, 0.3, 0]))
        unit = txt("cycles per second", 24, DIM).move_to([4.75, -0.2, 0])
        self.add(num)
        self.play(FadeIn(unit), tr.animate.set_value(120000), run_time=2.0, rate_func=smooth)
        self.cap(["About 120,000 cycles per second", "where bring-up and debugging happen"],
                 wait=0.2)
        self.flow(stream, 6, 1.6)
        self.wait(2.5)


class Board(P4):
    def construct(self):
        self.setup_part()
        y = 0.7
        host = box(3.4, 3.2, "#5A564F", PANEL).move_to([-4.9, y, 0])
        host_l = txt("host PC", 24, DIM, BOLD).next_to(host, UP, buff=0.12).align_to(host, LEFT)
        drv = block("CTS + borgvk", 2.8, 0.8, RED_HI, size=24).move_to([-4.9, y + 0.95, 0])
        hp = pages(3, 6).move_to([-4.9, y - 0.35, 0])
        hp_l = txt("memory copy", 24, DIM).next_to(hp, DOWN, buff=0.1)

        board = box(5.6, 3.2, LINE, "#161A17").move_to([3.8, y, 0])
        board_l = txt("Nexys Video", 24, TEXT, BOLD).next_to(board, UP, buff=0.12) \
            .align_to(board, LEFT)
        chip = block("Borg", 1.4, 1.4, RED_HI, "#2A1218", 26, TEXT, BOLD) \
            .move_to([1.9, y + 0.15, 0])
        mhz = txt("25 MHz", 24, RED_HI).next_to(chip, DOWN, buff=0.15)
        bp = pages(3, 6).move_to([3.75, y + 0.15, 0])
        bp_l = txt("memory", 24, DIM).next_to(bp, DOWN, buff=0.15)
        bits = pages(3, 6, 0.18, 0.06).move_to([5.65, y + 0.15, 0])
        bits_l = txt("dirty bits", 24, DIM).next_to(bits, DOWN, buff=0.15)

        usb = Line([host.get_right()[0], y + 0.5, 0], [board.get_left()[0], y + 0.5, 0],
                   stroke_color=AMBER, stroke_width=4)
        back = Line([board.get_left()[0], y - 0.55, 0], [host.get_right()[0], y - 0.55, 0],
                    stroke_color=AMBER, stroke_width=4, stroke_opacity=0.5)
        usb_l = txt("USB", 26, TEXT, BOLD).next_to(usb, UP, buff=0.15)
        mbs = txt("about 15 MB/s", 24, DIM).next_to(back, DOWN, buff=0.15)

        self.play(FadeIn(host), FadeIn(host_l), FadeIn(drv), run_time=0.7)
        self.play(FadeIn(board), FadeIn(board_l), FadeIn(chip), FadeIn(mhz), run_time=0.8)
        self.play(Create(usb), Create(back), FadeIn(usb_l), FadeIn(mbs), run_time=0.8)
        self.flow(usb, 5, 1.3)
        self.cap(["Then the board", "the same command stream over USB", "to the Nexys Video"],
                 wait=0.4)
        self.flow(usb, 5, 1.3)
        self.wait(0.8)

        bw = 8.2
        sim_b = Rectangle(width=bw * 120000 / 25e6 + 0.04, height=0.28, stroke_width=0,
                          fill_color=DIM, fill_opacity=1)
        hw_b = Rectangle(width=bw, height=0.28, stroke_width=0, fill_color=RED_HI,
                         fill_opacity=1)
        x0 = -3.4
        sim_b.move_to([x0 + sim_b.width / 2, -1.25, 0])
        hw_b.move_to([x0 + bw / 2, -1.75, 0])
        sim_t = txt("simulator", 24, DIM).next_to(sim_b, LEFT, buff=0.25).align_to(hw_b, LEFT) \
            .shift(LEFT * 1.9)
        hw_t = txt("board", 24, TEXT).move_to([sim_t.get_center()[0], -1.75, 0]) \
            .align_to(sim_t, LEFT)
        sim_v = txt("120,000 cycles/s", 24, DIM).next_to(sim_b, RIGHT, buff=0.2)
        self.play(FadeIn(sim_t), GrowFromEdge(sim_b, LEFT), FadeIn(sim_v), run_time=0.8)
        self.play(FadeIn(hw_t), GrowFromEdge(hw_b, LEFT), run_time=1.6, rate_func=linear)
        hw_v = txt("25,000,000 cycles/s", 24, BG, BOLD).move_to(hw_b).align_to(hw_b, RIGHT) \
            .shift(LEFT * 0.15)
        self.play(FadeIn(hw_v), run_time=0.4)
        self.cap(["Borg at 25 MHz", "about 200 times the simulator's speed"])
        bars = VGroup(sim_b, hw_b, sim_t, hw_t, sim_v, hw_v)
        self.play(FadeOut(bars), run_time=0.5)

        self.play(FadeIn(hp), FadeIn(hp_l), FadeIn(bp), FadeIn(bp_l), FadeIn(bits),
                  FadeIn(bits_l), run_time=0.8)
        self.cap(["The host keeps a copy of device memory", "one heap, the same addresses"],
                 wait=0.8)
        up = [1, 2, 8]
        self.play(*[hp[i].animate.set_fill(AMBER, 1) for i in up], run_time=0.5)
        flying = VGroup(*[hp[i].copy() for i in up])
        self.play(LaggedStart(*[f.animate.move_to(bp[i]) for f, i in zip(flying, up)],
                              lag_ratio=0.2), run_time=1.4)
        self.play(*[bp[i].animate.set_fill(AMBER, 1) for i in up], FadeOut(flying),
                  run_time=0.3)
        self.cap(["Only the changed pages go up", "not the whole heap"], wait=0.6)
        wr = [3, 4, 9, 10, 15]
        self.play(chip[0].animate.set_fill(RED, 1), run_time=0.3)
        self.play(LaggedStart(*[bp[i].animate.set_fill(RED_HI, 1) for i in wr], lag_ratio=0.2),
                  LaggedStart(*[bits[i].animate.set_fill(AMBER, 1) for i in wr], lag_ratio=0.2),
                  run_time=1.2)
        self.play(chip[0].animate.set_fill("#2A1218", 1), run_time=0.3)
        self.cap(["A dirty-page bitmap", "the board marks every page Borg wrote"], wait=0.6)
        flying = VGroup(*[bp[i].copy() for i in wr])
        self.play(LaggedStart(*[f.animate.move_to(hp[i]) for f, i in zip(flying, wr)],
                              lag_ratio=0.2), run_time=1.6)
        self.play(*[hp[i].animate.set_fill(RED_HI, 1) for i in wr], FadeOut(flying),
                  *[bits[i].animate.set_fill(PANEL, 1) for i in wr], run_time=0.4)
        self.cap(["Only those pages come back", "the bitmap keeps the link cheap"])

        everything = [m for m in self.mobjects if m is not self.c and m is not self.mobjects[0]]
        self.play(*[FadeOut(m) for m in everything], FadeOut(self.c), run_time=0.8)
        self.c = None

        sbox = box(4.6, 3.0, RED_HI, "#1A1414").move_to([-3.6, 0.6, 0])
        sbox_l = txt("simulator", 26, RED_HI, BOLD).next_to(sbox, UP, buff=0.12)
        hbox = box(4.6, 3.0, LINE, "#161A17").move_to([3.6, 0.6, 0])
        hbox_l = txt("Nexys Video", 26, TEXT, BOLD).next_to(hbox, UP, buff=0.12)
        eq = txt("=", 72, AMBER, BOLD).move_to([0, 0.95, 0])
        hashes = ["9f3c51e2", "04ab7d19", "c6e2083f"]

        def pair(k):
            a = image(k, 10, 0.18).move_to([-3.6, 0.95, 0])
            b = image(k, 10, 0.18).move_to([3.6, 0.95, 0])
            ha = txt(hashes[k], 26, DIM).move_to([-3.6, -0.45, 0])
            hb = txt(hashes[k], 26, DIM).move_to([3.6, -0.45, 0])
            return VGroup(a, b, ha, hb)

        n_cases, n_hash = ValueTracker(0), ValueTracker(0)
        cnt = always_redraw(lambda: VGroup(
            txt(f"{int(n_cases.get_value()):,} recorded driver cases", 30, TEXT, BOLD),
            txt(f"{int(n_hash.get_value()):,} image hashes", 30, TEXT, BOLD)
        ).arrange(RIGHT, buff=1.2).move_to([0, -1.5, 0]))
        self.play(FadeIn(sbox), FadeIn(sbox_l), FadeIn(hbox), FadeIn(hbox_l), run_time=0.8)
        p = pair(0)
        self.play(FadeIn(p[0]), FadeIn(p[1]), run_time=0.7)
        self.play(FadeIn(p[2]), FadeIn(p[3]), run_time=0.5)
        self.play(FadeIn(eq, scale=1.4), p[2].animate.set_color(AMBER),
                  p[3].animate.set_color(AMBER), run_time=0.6)
        self.add(cnt)
        self.cap(["Board and simulator agree byte for byte", "every image, hashed and compared"],
                 wait=0.2)
        self.play(n_cases.animate.set_value(300), n_hash.animate.set_value(950), run_time=1.5)
        for k in (1, 2):
            q = pair(k)
            q[2].set_color(AMBER)
            q[3].set_color(AMBER)
            self.play(FadeOut(p), FadeIn(q), run_time=0.5)
            self.play(n_cases.animate.set_value(300 + 262 * k),
                      n_hash.animate.set_value(950 + 840 * k), run_time=1.2)
            p = q
        self.play(n_cases.animate.set_value(825), n_hash.animate.set_value(2631), run_time=0.8)
        self.wait(1.5)

        t_h = txt("runs the CTS", 30, AMBER, BOLD).move_to([3.6, 0.95, 0])
        t_s = txt("the debugger", 30, AMBER, BOLD).move_to([-3.6, 0.95, 0])
        self.play(p.animate.set_opacity(0.15), FadeOut(eq), run_time=0.5)
        self.play(FadeIn(t_h, scale=1.2), run_time=0.6)
        self.play(FadeIn(t_s, scale=1.2), run_time=0.6)
        self.cap(["The board is where the CTS runs", "the simulator is the debugger"])
        self.wait(2.0)


class Throughput(P4):
    def construct(self):
        self.setup_part()
        quad = VGroup(*[Square(0.9, stroke_color=RED_HI, stroke_width=3, fill_color=RED,
                               fill_opacity=0.25) for _ in range(4)]
                      ).arrange_in_grid(2, 2, buff=0.15).move_to([-3.8, 1.2, 0])
        q_l = txt("one quad, four lanes", 24, DIM).next_to(quad, DOWN, buff=0.2)
        self.play(LaggedStart(*[GrowFromCenter(s) for s in quad], lag_ratio=0.15),
                  FadeIn(q_l), run_time=1.0)
        self.cap(["Compute precision cases", "one invocation per workgroup"], wait=0.3)

        wgs = VGroup(*[Dot(radius=0.16, color=AMBER) for _ in range(4)]
                     ).arrange(DOWN, buff=0.25).move_to([-6.0, 1.0, 0])
        wg_l = txt("workgroups", 24, DIM).next_to(wgs, UP, buff=0.2)
        self.play(FadeIn(wgs), FadeIn(wg_l), run_time=0.5)
        self.wait(0.3)

        bx0, bw = -1.6, 7.6
        def tbar(minutes, y, color):
            return Rectangle(width=max(bw * minutes / 42, 0.06), height=0.4, stroke_width=0,
                             fill_color=color, fill_opacity=1).move_to(
                [bx0 + max(bw * minutes / 42, 0.06) / 2, y, 0])
        t_name = txt("atan2 vec4", 28, TEXT, BOLD).move_to([bx0, 2.35, 0]).align_to(
            [bx0, 0, 0], LEFT)
        before = tbar(40.5, 1.55, DIM)
        before_l = txt("over 40 minutes", 24, DIM).next_to(before, DOWN, buff=0.12) \
            .align_to(before, LEFT)
        self.play(FadeIn(t_name), run_time=0.4)
        self.add(before.stretch(0.001, 0, about_edge=LEFT))
        for i, d in enumerate(wgs):
            lane = quad[0]
            self.play(d.animate.move_to(lane), run_time=0.35)
            self.play(lane.animate.set_fill(AMBER, 0.85),
                      *[quad[j].animate.set_fill(LINE, 0.6) for j in (1, 2, 3)],
                      before.animate.stretch_to_fit_width(bw * 40.5 / 42 * (i + 1) / 4)
                      .align_to([bx0, 0, 0], LEFT), run_time=0.45)
            self.play(FadeOut(d), lane.animate.set_fill(RED, 0.25), run_time=0.3)
        self.play(FadeIn(before_l), run_time=0.4)
        self.cap(["Three of four quad lanes idle", "four quad runs for four workgroups"])

        wgs2 = VGroup(*[Dot(radius=0.16, color=AMBER) for _ in range(4)]
                      ).arrange(DOWN, buff=0.25).move_to(wgs)
        self.play(FadeIn(wgs2), *[quad[j].animate.set_fill(RED, 0.25) for j in (1, 2, 3)],
                  run_time=0.4)
        after = tbar(2, 0.35, AMBER)
        after_l = txt("about 2 minutes", 24, AMBER).next_to(after, RIGHT, buff=0.2)
        self.play(*[d.animate.move_to(quad[i]) for i, d in enumerate(wgs2)], run_time=0.6)
        self.play(*[q.animate.set_fill(AMBER, 0.85) for q in quad], GrowFromEdge(after, LEFT),
                  run_time=0.5)
        self.play(FadeOut(wgs2), *[q.animate.set_fill(RED, 0.25) for q in quad],
                  FadeIn(after_l), run_time=0.5)
        self.cap(["Pack four workgroups into one quad,", "split dispatches into small parts:",
                  "atan2 vec4 from over 40 minutes to about two"])
        self.play(*[FadeOut(m) for m in (quad, q_l, wg_l, t_name, before, before_l, after,
                                         after_l)], FadeOut(self.c), run_time=0.7)
        self.c = None

        ax0, aw = -1.4, 7.0
        def xm(m):
            return ax0 + aw * m / 60
        axis = Line([ax0, -1.1, 0], [xm(60) + 0.2, -1.1, 0], stroke_color=LINE, stroke_width=2)
        ticks = VGroup(*[VGroup(Line([xm(m), -1.1, 0], [xm(m), -1.2, 0], stroke_color=LINE,
                                     stroke_width=2),
                                txt(f"{m} min", 24, DIM).move_to([xm(m), -1.5, 0]))
                         for m in (0, 20, 40, 60)])
        rows = [("explicit LOD, 128x128", 4, "about 4 minutes"),
                ("1 MiB storage buffer", 20, "20 minutes"),
                ("1 MiB uniform buffer", 60, "about an hour")]
        self.play(Create(axis), FadeIn(ticks), run_time=0.7)
        self.cap(["The slowest known cases", "pass on the board"], wait=0.3)
        for k, (name, m, lab) in enumerate(rows):
            yy = 1.9 - k * 1.0
            n = txt(name, 26, TEXT).move_to([0, yy, 0]).align_to([-6.6, 0, 0], LEFT)
            bar = Rectangle(width=xm(m) - ax0, height=0.45, stroke_width=0, fill_color=RED_HI,
                            fill_opacity=1).move_to([(ax0 + xm(m)) / 2, yy, 0])
            self.play(FadeIn(n, shift=RIGHT * 0.2), run_time=0.4)
            self.play(GrowFromEdge(bar, LEFT), run_time=0.6 + m / 30, rate_func=linear)
            if m < 50:
                v = txt(lab, 24, DIM).next_to(bar, RIGHT, buff=0.2)
                ck = check().next_to(v, RIGHT, buff=0.25)
            else:
                v = txt(lab, 24, BG, BOLD).move_to(bar).align_to(bar, RIGHT).shift(LEFT * 0.2)
                ck = check().next_to(bar, RIGHT, buff=0.25)
            self.play(FadeIn(v), Create(ck), run_time=0.5)
            self.wait(1.0)
        self.cap(["Minutes to an hour each", "on the board, at 25 MHz"])
        self.wait(2.0)


class Bugs(P4):
    def bug(self, i):
        t = txt(f"Bug {i} of 5", 26, RED_HI, BOLD).move_to([0, 2.75, 0])
        self.play(FadeIn(t), run_time=0.4)
        return t

    def clear(self, *ms):
        self.play(*[FadeOut(m) for m in ms], FadeOut(self.c), run_time=0.6)
        self.c = None

    def construct(self):
        self.setup_part()
        self.cap(["Bugs found before silicon", "five found on the simulator, with the CTS"])

        # 1: textureGather at a cube corner.
        t = self.bug(1)
        O = [-3.2, 0.5, 0]
        a, b, c = [1.35, 0.78, 0], [-1.35, 0.78, 0], [0, -1.56, 0]
        o = np.array(O)
        def face(u, v, col):
            return Polygon(o, o + u, o + np.array(u) + v, o + v, stroke_color=BG,
                           stroke_width=3, fill_color=col, fill_opacity=0.85)
        cols = [RED, STEEL, "#B0803F"]
        faces = VGroup(face(a, b, cols[0]), face(b, c, cols[1]), face(a, c, cols[2]))
        taps = VGroup(*[Dot(o + np.array(d) * 0.28, radius=0.09, color=TEXT)
                        for d in ([0, 1.0, 0], [-0.9, -0.5, 0], [0.9, -0.5, 0])])
        miss = Circle(0.13, stroke_color=AMBER, stroke_width=3).move_to(
            o + np.array([-0.95, 1.25, 0]))
        miss_l = txt("4th tap: off the cube", 24, AMBER).next_to(miss, UP, buff=0.15)
        sw = Square(1.3, stroke_color=LINE, stroke_width=2, fill_color=cols[1], fill_opacity=0.85) \
            .move_to([3.2, 0.6, 0])
        sw_l = txt("4th tap returns", 24, DIM).next_to(sw, UP, buff=0.2)
        arr = Arrow([o[0] + a[0] + 0.2, sw.get_center()[1], 0], sw.get_left(), buff=0.1,
                    stroke_color=DIM,
                    stroke_width=3)
        self.play(FadeIn(faces), run_time=0.8)
        self.play(LaggedStart(*[GrowFromCenter(d) for d in taps], lag_ratio=0.2),
                  Create(miss), FadeIn(miss_l), run_time=1.0)
        self.cap(["textureGather at cube corners",
                  "three texels exist, the fourth must be made up"], wait=0.5)
        self.play(GrowArrow(arr), FadeIn(sw), FadeIn(sw_l), run_time=0.8)
        x = cross().next_to(sw, RIGHT, buff=0.3)
        one = txt("one subtap", 24, RED_HI).next_to(sw, DOWN, buff=0.2)
        self.play(Create(x), FadeIn(one), run_time=0.5)
        self.cap(["It returned one subtap", "instead of the average of the three"], wait=1.0)
        avg = average_color(*[ManimColor(cc) for cc in cols])
        ck = check().move_to(x)
        avg_l = txt("the average", 24, AMBER).next_to(sw, DOWN, buff=0.2)
        self.play(sw.animate.set_fill(avg, 0.95), ReplacementTransform(x, ck),
                  ReplacementTransform(one, avg_l), run_time=0.9)
        self.wait(2.0)
        self.clear(t, faces, taps, miss, miss_l, sw, sw_l, arr, ck, avg_l)

        # 2: integer bits through a float move.
        t = self.bug(2)
        val = 0x00000005
        bits = [(val >> (31 - i)) & 1 for i in range(32)]
        def row(bs, y, color=TEXT):
            g = VGroup()
            for i, bit in enumerate(bs):
                fld = RED_HI if i == 0 else (STEEL if i < 9 else LINE)
                s = Square(0.32, stroke_color=fld, stroke_width=2, fill_color=PANEL,
                           fill_opacity=1)
                g.add(VGroup(s, txt(str(bit), 24, AMBER if bit else color).move_to(s)))
            return g.arrange(RIGHT, buff=0.04).move_to([0.6, y, 0])
        r1 = row(bits, 1.5)
        r1_l = txt("integer 5", 24, DIM).next_to(r1, LEFT, buff=0.25)
        f_s = txt("sign", 24, RED_HI).next_to(r1[0], UP, buff=0.15)
        f_e = txt("exponent", 24, STEEL).next_to(VGroup(*r1[1:9]), UP, buff=0.15)
        f_m = txt("mantissa", 24, DIM).next_to(VGroup(*r1[9:]), UP, buff=0.15)
        self.play(LaggedStart(*[FadeIn(b) for b in r1], lag_ratio=0.03), FadeIn(r1_l),
                  run_time=1.2)
        self.play(FadeIn(f_s), FadeIn(f_e), FadeIn(f_m), run_time=0.6)
        self.cap(["Integer bits copied through a float move", "a small integer, read as a float"],
                 wait=0.4)
        eb = SurroundingRectangle(VGroup(*r1[1:9]), color=AMBER, buff=0.06)
        e_l = txt("exponent 0, mantissa not 0: a denormal", 24, AMBER) \
            .next_to(r1, DOWN, buff=0.3)
        self.play(Create(eb), FadeIn(e_l), run_time=0.7)
        self.wait(2.2)
        r2 = row([0] * 32, -0.9, DIM)
        mv = txt("float move", 24, DIM).next_to(r2, LEFT, buff=0.25)
        self.play(FadeOut(e_l), TransformFromCopy(r1, r2), FadeIn(mv), run_time=1.0)
        x = cross().next_to(r2, RIGHT, buff=0.25)
        self.play(Create(x), run_time=0.4)
        self.cap(["The move flushed it to zero", "a move must copy bits, not round them"],
                 wait=1.0)
        r3 = row(bits, -0.9)
        ck = check().move_to(x)
        self.play(Transform(r2, r3), ReplacementTransform(x, ck), run_time=0.9)
        self.wait(2.0)
        self.clear(t, r1, r1_l, f_s, f_e, f_m, eb, r2, mv, ck)

        # 3: branch targets one word early.
        t = self.bug(3)
        code = ["fmul  r4, r2, r3", "beq   r5, r0, skip", "fadd  r6, r4, r1", "fsub  r7, r6, r2",
                "fmax  r6, r6, r0", "skip:  tex  r20, r8, r9, r0", "sout  r20"]
        words = VGroup()
        for k, s in enumerate(code):
            bx = box(5.2, 0.5, LINE, PANEL, 0.06)
            ln = txt(s, 24, AMBER if k == 1 else TEXT)
            ln.move_to(bx).align_to(bx, LEFT).shift(RIGHT * 0.2)
            adr = txt(f"{4 * k:02x}", 24, DIM).next_to(bx, LEFT, buff=0.2)
            words.add(VGroup(bx, ln, adr))
        words.arrange(DOWN, buff=0.06).move_to([0.2, 0.55, 0])
        self.play(LaggedStart(*[FadeIn(w, shift=RIGHT * 0.1) for w in words], lag_ratio=0.1),
                  run_time=1.0)
        self.cap(["Branch targets in fragment programs", "a branch over three instructions"],
                 wait=0.4)
        def jump(dst, col):
            return CurvedArrow(words[1][0].get_right() + RIGHT * 0.05,
                               words[dst][0].get_right() + RIGHT * 0.05, angle=-PI * 0.8,
                               color=col, stroke_width=4)
        bad = jump(4, RED_HI)
        self.play(Create(bad), words[4][0].animate.set_stroke(RED_HI, 3), run_time=0.9)
        x = cross().next_to(words[4], RIGHT, buff=1.3)
        self.play(Create(x), run_time=0.3)
        self.cap(["They landed one word early", "and ran an instruction they should skip"],
                 wait=1.0)
        good = jump(5, AMBER)
        ck = check().next_to(words[5], RIGHT, buff=1.3)
        self.play(ReplacementTransform(bad, good), words[4][0].animate.set_stroke(LINE, 2),
                  words[5][0].animate.set_stroke(AMBER, 3), ReplacementTransform(x, ck),
                  run_time=0.9)
        self.wait(2.0)
        self.clear(t, words, good, ck)

        # 4: a constant built after its use.
        t = self.bug(4)
        lines = ["fmul  r6, r4, r9", "fadd  r7, r6, r2", "lui   r9, 0x3f000", "sout  r7"]
        prog = VGroup()
        for s in lines:
            bx = box(5.2, 0.55, LINE, PANEL, 0.06)
            ln = txt(s, 26, TEXT, t2c={"r9": AMBER}).move_to(bx).align_to(bx, LEFT) \
                .shift(RIGHT * 0.2)
            prog.add(VGroup(bx, ln))
        prog.arrange(DOWN, buff=0.08).move_to([-0.8, 0.8, 0])
        tags = [txt("reads r9", 24, AMBER), None, txt("builds r9 = 0.5", 24, AMBER), None]
        self.play(LaggedStart(*[FadeIn(p, shift=RIGHT * 0.1) for p in prog], lag_ratio=0.1),
                  run_time=0.9)
        tg0 = tags[0].next_to(prog[0], RIGHT, buff=0.3)
        tg2 = tags[2].next_to(prog[2], RIGHT, buff=0.3)
        self.play(FadeIn(tg0), FadeIn(tg2), run_time=0.5)
        self.cap(["A constant was built", "after the instructions that read it"], wait=0.5)
        x = cross().next_to(tg0, RIGHT, buff=0.3)
        self.play(prog[0][0].animate.set_stroke(RED_HI, 3), Create(x), run_time=0.5)
        self.wait(1.5)
        p2 = prog[2]
        tgt = prog[0].get_center()
        self.play(p2.animate.move_to(tgt), tg2.animate.move_to(
            [tg2.get_center()[0], tgt[1], 0]),
                  prog[0].animate.shift(DOWN * 0.63), tg0.animate.shift(DOWN * 0.63),
                  x.animate.shift(DOWN * 0.63),
                  prog[1].animate.shift(DOWN * 0.63), run_time=1.0)
        ck = check().move_to(x)
        self.play(ReplacementTransform(x, ck), prog[0][0].animate.set_stroke(LINE, 2),
                  run_time=0.5)
        self.cap(["Now it is placed before its first use", "r9 holds 0.5 when fmul reads it"])
        self.clear(t, prog, tg0, tg2, ck)

        # 5: a simulator read that gave up early.
        t = self.bug(5)
        full = image(0, 10, 0.22).move_to([-3.2, 0.6, 0])
        full_l = txt("Borg drawing", 24, DIM).next_to(full, UP, buff=0.2)
        frame = SurroundingRectangle(full, color=LINE, buff=0.08)
        for sq in full:
            sq.save_state()
            sq.set_opacity(0)
        self.play(FadeIn(frame), FadeIn(full_l), run_time=0.4)
        self.cap(["A simulator read gave up early", "while a slow case was still drawing"],
                 wait=0.2)
        self.play(LaggedStart(*[Restore(sq) for sq in full[:50]], lag_ratio=0.02),
                  run_time=2.0)
        snap = full.copy().move_to([3.2, 0.6, 0])
        snap_l = txt("what the test read", 24, DIM).next_to(snap, UP, buff=0.2)
        snap_f = SurroundingRectangle(snap, color=LINE, buff=0.08)
        self.play(TransformFromCopy(full, snap), FadeIn(snap_l), FadeIn(snap_f), run_time=0.8)
        stamp = txt("passed", 30, RED_HI, BOLD).next_to(snap_f, DOWN, buff=0.25)
        x = cross().next_to(stamp, RIGHT, buff=0.3)
        self.play(FadeIn(stamp, scale=1.3), run_time=0.4)
        self.play(LaggedStart(*[Restore(sq) for sq in full[50:]], lag_ratio=0.02),
                  Create(x), run_time=1.6)
        self.cap(["The slow case passed", "with a half-drawn image"], wait=1.0)
        snap2 = full.copy().move_to(snap)
        st2 = txt("compared in full", 30, AMBER, BOLD).move_to(stamp)
        ck = check().next_to(st2, RIGHT, buff=0.3)
        self.play(Transform(snap, snap2), ReplacementTransform(x, ck),
                  ReplacementTransform(stamp, st2), run_time=0.9)
        self.cap(["Now the read waits", "until Borg is done"])
        self.clear(t, full, full_l, frame, snap, snap_l, snap_f, st2, ck)

        names = ["textureGather\ncorners", "float move\nbits", "branch\ntargets",
                 "constant\norder", "early\nread"]
        tiles = VGroup(*[VGroup(box(2.3, 1.5, RED_HI, PANEL),
                                txt(n, 26, TEXT, BOLD)) for n in names])
        for tl in tiles:
            if tl[1].width > 2.0:
                tl[1].scale_to_fit_width(2.0)
            tl[1].move_to(tl[0])
        tiles.arrange(RIGHT, buff=0.25).move_to([0, 0.8, 0])
        self.play(LaggedStart(*[FadeIn(tl, shift=UP * 0.2) for tl in tiles], lag_ratio=0.15),
                  run_time=1.2)
        self.cap(["All found before silicon", "on the simulator, with the CTS"])
        self.wait(2.0)


class WhereItStands(P4):
    def construct(self):
        self.setup_part()
        run = txt("Vulkan CTS 1.4.7.1  ·  the full mustpass", 30, TEXT, BOLD)
        where = txt("Borg on the Nexys Video board  ·  27 November 2026  ·  3,215,469 cases", 24,
                    DIM)
        head = VGroup(run, where).arrange(DOWN, buff=0.2).move_to([0, 2.35, 0])
        self.play(FadeIn(head, shift=DOWN * 0.15), run_time=0.8)
        self.cap(["Where it stands", "the full mustpass on the board, from one commit"], wait=1.0)

        tiles = [("Fail", 0, RED_HI, AMBER), ("Pass", 194155, AMBER, AMBER),
                 ("NotSupported", 3021310, LINE, DIM), ("QualityWarning", 4, STEEL, STEEL)]
        trs, grp = [], VGroup()
        for name, n, stroke, col in tiles:
            b = box(3.0, 1.75, stroke, PANEL)
            lab = txt(name, 24, DIM).move_to(b)
            lab.shift(UP * (b.get_y() - 0.26 - lab.get_top()[1]))
            tr = ValueTracker(0)
            num = always_redraw(lambda tr=tr, b=b, col=col: txt(
                f"{int(tr.get_value()):,}", 44, col, BOLD).move_to(b).shift(UP * 0.2))
            trs.append((tr, n))
            grp.add(VGroup(b, lab, num))
        grp.arrange(RIGHT, buff=0.3).move_to([0, 0.35, 0])
        grp[0][2].clear_updaters()
        fail = grp[0]
        home = fail.get_center()
        fail.scale(1.5).move_to([0, 0.35, 0])
        self.play(FadeIn(fail[:2], scale=0.9), FadeIn(fail[2]), run_time=0.6)
        self.cap(["0 Fail", "none fail, crash or time out"], wait=1.2)
        self.play(fail.animate.scale(1 / 1.5).move_to(home),
                  LaggedStart(*[FadeIn(g[:2], shift=UP * 0.2) for g in grp[1:]], lag_ratio=0.15),
                  run_time=0.9)
        self.add(*[g[2] for g in grp[1:]])
        self.play(*[tr.animate.set_value(n) for tr, n in trs[1:]], run_time=2.0,
                  rate_func=smooth)
        self.cap(["NotSupported is not a pass",
                  "features beyond Vulkan 1.0 that Borg does not offer"])
        fixes = txt("two CTS test fixes pending upstream", 24, DIM).move_to([0, -0.9, 0])
        self.play(FadeIn(fixes, shift=UP * 0.1), run_time=0.5)
        self.cap(["Two CTS test fixes pending upstream",
                  "found because Borg exposes plain Vulkan 1.0"], wait=2.6)

        small = txt("CTS 1.4.7.1  ·  full mustpass  ·  Nexys Video board  ·  2026-11-27", 24, DIM) \
            .move_to([0, 2.75, 0])
        for g in grp[1:]:
            g[2].clear_updaters()
        self.play(FadeOut(grp), FadeOut(fixes), FadeOut(head), FadeIn(small), run_time=0.8)
        rows = [("pipeline", 85099), ("api", 53936), ("glsl", 15139), ("image", 7978),
                ("binding_model", 7290), ("texture", 5529), ("renderpasses", 4740),
                ("ssbo", 3661), ("ubo", 2726), ("synchronization", 2249),
                ("spirv_assembly", 2244), ("memory", 1118), ("graphicsfuzz", 677)]
        ax0, aw, y0, dy = -2.4, 7.0, 2.25, 0.29
        axis = Line([ax0, y0 + 0.22, 0], [ax0, y0 - dy * 12 - 0.22, 0], stroke_color=LINE,
                    stroke_width=2)
        self.play(Create(axis), run_time=0.4)
        self.cap(["Pass by test group", "no group has a failure"], wait=0.2)
        for k, (name, n) in enumerate(rows):
            yy = y0 - k * dy
            lab = txt(name, 22, TEXT).move_to([0, yy, 0]).align_to([ax0 - 0.25, 0, 0], RIGHT)
            w = max(aw * n / 85099, 0.02)
            bar = Rectangle(width=w, height=0.22, stroke_width=0, fill_color=AMBER,
                            fill_opacity=1).move_to([ax0 + w / 2, yy, 0])
            v = txt(f"{n:,}", 22, DIM).next_to(bar, RIGHT, buff=0.15)
            self.play(FadeIn(lab, shift=RIGHT * 0.1), GrowFromEdge(bar, LEFT), run_time=0.35)
            self.add(v)
        also = txt("also passing: draw, query_pool, info, robustness, rasterization, compute,"
                   " fragment_operations,\nmemory_model, dynamic_state, wsi, clipping, ycbcr", 20,
                   DIM).move_to([0, y0 - dy * 13 - 0.3, 0])
        self.play(FadeIn(also), run_time=0.5)
        self.wait(2.5)

        self.play(*[FadeOut(m) for m in list(self.mobjects) if m is not self.c
                    and m.get_top()[1] < 3.0], run_time=0.7)
        done = block("Vulkan 1.0", 2.9, 1.1, AMBER, size=26, color=AMBER).move_to([-2.2, 0.6, 0])
        ck = check().next_to(done, UP, buff=0.2)
        more = DashedVMobject(box(2.9, 1.1, LINE, BG), num_dashes=40).move_to([2.2, 0.6, 0])
        more_l = txt("more of Vulkan", 26, DIM).move_to(more)
        arrow = Arrow(done.get_right(), more.get_left(), buff=0.1, stroke_color=DIM,
                      stroke_width=3, max_tip_length_to_length_ratio=0.2)
        self.play(FadeIn(done), Create(ck), run_time=0.7)
        self.play(GrowArrow(arrow), Create(more), FadeIn(more_l), run_time=0.9)
        self.cap(["Next: more of Vulkan", "the features that report NotSupported today"])
        self.wait(1.5)
