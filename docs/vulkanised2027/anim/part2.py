"""Part 2, what Vulkan 1.0 asks of hardware."""
from style import *

LABEL = "What Vulkan asks of hardware"
CAP_X = 1.3


def fit(m, w):
    if m.width > w:
        m.scale_to_fit_width(w)
    return m


def quad(s=0.62, buff=0.12):
    return VGroup(*[Square(s, stroke_color=RED_HI, stroke_width=2, fill_color=RED,
                           fill_opacity=0.35) for _ in range(4)]).arrange_in_grid(2, 2, buff=buff)


def travel(scene, a, b, rt=0.6, color=AMBER, r=0.08):
    d = Dot(color=color, radius=r).move_to(a)
    scene.add(d)
    scene.play(d.animate.move_to(b), run_time=rt)
    scene.remove(d)


class Captioned(Paced):
    cap_pos = "right"

    def cap(self, old, lines, y=0.0, w=5.4):
        c = fit(caption(lines), w)
        if self.cap_pos == "right":
            c.move_to([CAP_X + c.width / 2, y, 0])
        else:
            c.move_to([-6.6 + c.width / 2, y, 0])
        anims = [FadeIn(c, shift=RIGHT * 0.2)]
        if old is not None:
            self.settle()
            anims.insert(0, FadeOut(old, shift=LEFT * 0.1))
        self.play(*anims, run_time=0.8)
        self.shown(lines, c)
        return c


REQS = [
    ("Compute next to graphics", "workgroup dispatch, barrier, atomics"),
    ("Derivatives, implicit LOD", "2x2 quad on four lanes"),
    ("Sampled images, samplers", "descriptor-table texture unit, 51 formats, mipmaps"),
    ("Colour attachment formats", "raw attachments, blending by read-back"),
    ("Depth, stencil, scissor, blend", "fixed function in the tile pipeline"),
    ("Occlusion queries", "exact passing-sample counts"),
    ("4x MSAA", "four samples kept per tile"),
    ("Vertex input, topologies", "hardware draw front end"),
]


class Requirements(Paced):
    def construct(self):
        self.add(section_label(LABEL))
        title = txt("Requirements that became hardware", 36, TEXT, BOLD)
        title.to_edge(UP, buff=1.05).align_to(section_label(LABEL), LEFT)
        self.play(FadeIn(title, shift=UP * 0.15), run_time=0.8)
        LX, LW, RX, RW = -4.0, 5.4, 3.1, 7.3
        hl = txt("Vulkan 1.0 requires", 24, DIM, BOLD).move_to([LX, 1.75, 0])
        hr = txt("Borg builds", 24, RED_HI, BOLD).move_to([RX, 1.75, 0])
        self.play(FadeIn(hl), FadeIn(hr), run_time=0.6)
        rows = []
        for i, (req, mech) in enumerate(REQS):
            y = 1.15 - i * 0.68
            l = block(req, LW, 0.56, size=24).move_to([LX, y, 0])
            r = block(mech, RW, 0.56, RED_HI, size=24).move_to([RX, y, 0])
            a = Arrow([LX + LW / 2 + 0.05, y, 0], [RX - RW / 2 - 0.05, y, 0], buff=0,
                      stroke_color=DIM, stroke_width=3, max_tip_length_to_length_ratio=0.25)
            self.play(FadeIn(l, shift=RIGHT * 0.2), run_time=0.5)
            d = Dot(color=AMBER, radius=0.08).move_to(a.get_start())
            self.add(d)
            self.play(GrowArrow(a), d.animate.move_to(a.get_end()), run_time=0.5)
            self.remove(d)
            self.play(FadeIn(r, shift=RIGHT * 0.2), run_time=0.5)
            self.wait(1.4)
            rows.append(VGroup(l, a, r))
        self.wait(1.0)
        keep = [0, 1, 2, 7]
        sub = txt("four of them, up close", 28, DIM).next_to(title, RIGHT, buff=0.5)
        self.play(*[rows[i].animate.set_opacity(0.3) for i in range(8) if i not in keep],
                  *[rows[i][2][0].animate.set_stroke(AMBER, 3) for i in keep],
                  FadeIn(sub), run_time=1.0)
        self.wait(3.0)


class Compute(Captioned):
    def construct(self):
        self.add(section_label(LABEL))
        CX = -3.0
        fam = box(5.6, 1.3).move_to([CX, 1.9, 0])
        fam_l = txt("queue family", 24, DIM).next_to(fam, UP, buff=0.12)
        gfx = block("graphics", 2.3, 0.75, RED_HI, size=26).move_to([CX - 1.35, 1.9, 0])
        cmp = block("compute", 2.3, 0.75, AMBER, size=26, color=AMBER).move_to([CX + 1.35, 1.9, 0])
        self.play(FadeIn(fam), FadeIn(fam_l), FadeIn(gfx), run_time=0.8)
        c = self.cap(None, ["A graphics queue implies compute",
                            "a queue family with graphics", "must also offer compute"], 1.6)
        self.play(GrowFromCenter(cmp), run_time=0.6)
        self.wait(2.4)

        core = box(2.4, 2.4).move_to([CX, -1.2, 0])
        lanes = quad(0.7).move_to(core).shift(UP * 0.12)
        core_l = txt("shader core", 24, DIM).next_to(lanes, DOWN, buff=0.1)
        lg = Line(gfx.get_bottom(), core.get_top() + LEFT * 0.6, stroke_color=RED_HI,
                  stroke_width=3)
        lc = Line(cmp.get_bottom(), core.get_top() + RIGHT * 0.6, stroke_color=AMBER,
                  stroke_width=3)
        self.play(FadeIn(core), FadeIn(lanes), FadeIn(core_l), Create(lg), Create(lc),
                  run_time=1.0)
        c = self.cap(c, ["One shader core for both", "workgroups run on the four lanes",
                         "that shade pixels"], -0.6)
        for line, col, name in ((lg, RED_HI, "fragment quad"), (lc, AMBER, "workgroup")):
            tag = txt(name, 24, col).next_to(core, DOWN, buff=0.15)
            d = Dot(color=col, radius=0.1).move_to(line.get_start())
            self.add(d)
            self.play(MoveAlongPath(d, line), run_time=0.7)
            self.remove(d)
            self.play(*[l.animate.set_fill(col, 0.85) for l in lanes], FadeIn(tag), run_time=0.4)
            self.wait(0.9)
            self.play(*[l.animate.set_fill(RED, 0.35) for l in lanes], FadeOut(tag),
                      run_time=0.4)
        self.wait(1.0)
        left = VGroup(fam, fam_l, gfx, cmp, core, lanes, core_l, lg, lc)
        self.play(FadeOut(left), FadeOut(c), run_time=0.7)

        n = 8
        xs = [-6.0 + i * 0.82 for i in range(n)]
        wg_l = txt("one workgroup, eight invocations", 24, DIM).move_to([CX, 2.6, 0])
        dots = VGroup(*[Dot([x, 2.0, 0], radius=0.11, color=AMBER) for x in xs])
        tracks = VGroup(*[DashedLine([x, 2.0, 0], [x, -0.6, 0], stroke_color=LINE,
                                     stroke_width=2) for x in xs])
        bar = Line([xs[0] - 0.4, 0.6, 0], [xs[-1] + 0.4, 0.6, 0], stroke_color=RED_HI,
                   stroke_width=5)
        bar_l = txt("barrier()", 26, RED_HI, BOLD).next_to(bar, LEFT, buff=0.15)
        if bar_l.get_left()[0] < -6.9:
            bar_l.next_to(bar, UP, buff=0.1).align_to(bar, LEFT).shift(UP * 0.0)
        self.play(FadeIn(wg_l), FadeIn(tracks), FadeIn(dots), run_time=0.7)
        c = self.cap(None, ["barrier()", "every invocation waits",
                            "until the whole workgroup arrives"], 1.4)
        self.play(Create(bar), FadeIn(bar_l), run_time=0.6)
        fr = [0.35, 0.9, 0.55, 0.2, 0.75, 0.45, 1.0, 0.6]
        self.play(*[d.animate(rate_func=lambda t, f=f: smooth(min(1, t / f))).move_to(
            [d.get_x(), 0.84, 0]) for d, f in zip(dots, fr)], run_time=2.4)
        self.play(bar.animate.set_stroke(AMBER), run_time=0.3)
        self.play(*[d.animate.move_to([d.get_x(), -0.6, 0]) for d in dots],
                  bar.animate.set_stroke(RED_HI), run_time=0.8)

        shm = box(4.2, 1.15, AMBER).move_to([CX, -2.4, 0])
        shm_l = txt("shared memory", 24, DIM).next_to(shm, DOWN, buff=0.1)
        cnt_l = txt("counter =", 28).move_to(shm).shift(LEFT * 0.4)
        cnt = txt("0", 36, AMBER, BOLD).next_to(cnt_l, RIGHT, buff=0.2)
        self.play(FadeIn(shm), FadeIn(shm_l), FadeIn(cnt_l), FadeIn(cnt), run_time=0.6)
        c = self.cap(c, ["atomics and shared memory", "all eight add to one counter;",
                         "none of the adds is lost"], -1.6)
        for i, d in enumerate(dots):
            p = Dot(d.get_center(), radius=0.07, color=AMBER)
            self.add(p)
            self.play(p.animate.move_to(shm.get_top()), run_time=0.25)
            self.remove(p)
            nc = txt(str(i + 1), 36, AMBER, BOLD).move_to(cnt, aligned_edge=LEFT)
            self.remove(cnt)
            self.add(nc)
            cnt = nc
        self.wait(2.0)
        self.play(FadeOut(VGroup(wg_l, dots, tracks, bar, bar_l, shm, shm_l, cnt_l, cnt)),
                  FadeOut(c), run_time=0.7)

        hdr = txt("dEQP-VK.glsl.builtin.precision.*", 26, TEXT, BOLD).move_to([CX, 2.5, 0])
        cells = VGroup(*[Square(0.3, stroke_color=LINE, stroke_width=1.5, fill_color=PANEL,
                                fill_opacity=1) for _ in range(14 * 10)])
        cells.arrange_in_grid(10, 14, buff=0.08).move_to([CX, -0.4, 0])
        self.play(FadeIn(hdr), FadeIn(cells), run_time=0.7)
        c = self.cap(None, ["Beyond compute apps", "the CTS checks the precision",
                            "of every builtin function", "as compute dispatches"], 0.6)
        self.play(LaggedStart(*[cl.animate.set_fill(AMBER, 0.8).set_stroke(AMBER)
                                for cl in cells], lag_ratio=0.03), run_time=3.0)
        c = self.cap(c, ["Thousands of shader tests", "go through this one path"], 0.6)
        self.wait(3.0)


class Quads(Captioned):
    def construct(self):
        self.add(section_label(LABEL))
        n_c, n_r, s = 8, 6, 0.6
        grid = VGroup(*[Square(s, stroke_color=LINE, stroke_width=1.5, fill_color=PANEL,
                               fill_opacity=1) for _ in range(n_c * n_r)])
        grid.arrange_in_grid(n_r, n_c, buff=0).move_to([-3.4, 0.0, 0])
        tri = Polygon(grid.get_corner(UL) + RIGHT * 0.5 + DOWN * 0.3,
                      grid.get_corner(UR) + LEFT * 0.2 + DOWN * 1.2,
                      grid.get_corner(DL) + RIGHT * 1.6 + UP * 0.2,
                      stroke_color=RED_HI, stroke_width=3)
        A, B, C = [v[:2] for v in tri.get_vertices()]

        def inside(p):
            def e(a, b):
                return (b[0] - a[0]) * (p[1] - a[1]) - (b[1] - a[1]) * (p[0] - a[0])
            w = (e(A, B), e(B, C), e(C, A))
            return all(x >= 0 for x in w) or all(x <= 0 for x in w)
        cov = [sq for sq in grid if inside(sq.get_center()[:2])]
        self.play(FadeIn(grid), Create(tri), run_time=1.0)
        self.play(LaggedStart(*[sq.animate.set_fill(RED, 0.35) for sq in cov], lag_ratio=0.03),
                  run_time=1.2)
        self.bring_to_front(tri)
        c = self.cap(None, ["dFdx, dFdy", "how fast a value changes",
                            "from one pixel to the next"], 0.0)
        self.wait(2.0)
        qi = [2 * n_c + 3, 2 * n_c + 4, 3 * n_c + 3, 3 * n_c + 4]
        qsq = VGroup(*[grid[i] for i in qi])
        frame = SurroundingRectangle(qsq, color=AMBER, buff=0.02, stroke_width=4)
        self.play(Create(frame), run_time=0.6)
        c = self.cap(c, ["The fragment core shades a 2x2 quad",
                         "four pixels on four lanes,", "in lockstep"], 0.0)
        self.wait(1.6)

        lanes = quad(1.5, 0.9).move_to([-3.6, 0.75, 0])
        self.play(FadeOut(grid), FadeOut(tri), ReplacementTransform(frame, lanes), run_time=1.0)
        us = ["0.20", "0.26", "0.22", "0.28"]
        vals = VGroup(*[VGroup(txt(f"lane {i}", 24, DIM), txt(f"u = {u}", 28))
                        .arrange(DOWN, buff=0.12).move_to(l) for i, (l, u) in
                        enumerate(zip(lanes, us))])
        self.play(LaggedStart(*[FadeIn(v) for v in vals], lag_ratio=0.2), run_time=1.0)
        self.wait(1.2)

        ax = VGroup(*[Arrow(lanes[a].get_right(), lanes[b].get_left(), buff=0.1, color=AMBER,
                            stroke_width=5) for a, b in ((0, 1), (2, 3))])
        fx = txt("dFdx = 0.26 − 0.20 = 0.06", 30, AMBER).move_to([-3.6, -1.75, 0])
        self.play(*[GrowArrow(a) for a in ax], FadeIn(fx), run_time=0.8)
        c = self.cap(c, ["Differences between neighbours", "right minus left for dFdx,",
                         "bottom minus top for dFdy"], 0.0)
        ay = VGroup(*[Arrow(lanes[a].get_bottom(), lanes[b].get_top(), buff=0.1, color=STEEL,
                            stroke_width=5) for a, b in ((0, 2), (1, 3))])
        fy = txt("dFdy = 0.22 − 0.20 = 0.02", 30, STEEL).next_to(fx, DOWN, buff=0.25)
        self.play(*[GrowArrow(a) for a in ay], FadeIn(fy), run_time=0.8)
        self.wait(2.6)

        mips = VGroup(*[Square(sz, stroke_color=LINE, stroke_width=2, fill_color=PANEL,
                               fill_opacity=1) for sz in (1.0, 0.75, 0.55, 0.4, 0.3, 0.22)])
        mips.arrange(RIGHT, buff=0.2, aligned_edge=DOWN).move_to([-3.6, -3.0, 0])
        ml = VGroup(*[txt(str(i), 24, DIM).next_to(m, DOWN, buff=0.08)
                      for i, m in enumerate(mips)])
        lod = txt("0.06 × 256 texels = 15  →  LOD ≈ 3.9", 28, TEXT)
        lod.move_to([-3.6, -1.75, 0])
        self.play(FadeOut(fy), FadeOut(fx), FadeOut(ay), FadeIn(mips), FadeIn(ml), run_time=0.8)
        self.play(FadeIn(lod), run_time=0.6)
        c = self.cap(c, ["Implicit LOD from the same quad", "the texture unit picks the mip",
                         "level from the quad's derivatives"], 0.0)
        self.play(mips[4].animate.set_fill(AMBER, 0.85).set_stroke(AMBER), run_time=0.6)
        self.wait(2.8)

        self.play(FadeOut(mips), FadeOut(ml), FadeOut(lod), FadeOut(ax),
                  *[lanes[i].animate.set_fill(PANEL, 0).set_stroke(LINE) for i in (1, 2, 3)],
                  *[FadeOut(vals[i]) for i in (1, 2, 3)], run_time=0.8)
        zero = txt("dFdx = dFdy = 0", 32, RED_HI, BOLD).move_to([-3.6, -1.75, 0])
        self.play(FadeIn(zero), run_time=0.6)
        c = self.cap(c, ["A one-lane core is smaller", "but has no neighbours:",
                         "its derivatives are zero"], 0.0)
        self.wait(3.0)


class Descriptors(Captioned):
    def construct(self):
        self.add(section_label(LABEL))
        CY = -2.6
        vk = block("borgvk", 2.0, 0.85, RED_HI, size=28, weight=BOLD).move_to([-5.7, 1.3, 0])

        def table(name, fields, n):
            rows = VGroup(*[VGroup(*[box(1.05, 0.48, r=0.05) for _ in fields])
                            .arrange(RIGHT, buff=0.06) for _ in range(n)]).arrange(DOWN, buff=0.06)
            lab = txt(name, 24, DIM)
            return rows, lab

        tex, tex_l = table("texture table", [0] * 4, 3)
        smp, smp_l = table("sampler table", [0] * 4, 2)
        tf = ["addr", "size", "format", "mips"]
        sf = ["filter", "wrap", "border", "cmp"]
        img = VGroup(*[Square(0.42, stroke_color=LINE, stroke_width=1.5, fill_color=PANEL,
                              fill_opacity=1) for _ in range(16)]).arrange_in_grid(2, 8, buff=0.04)
        img_l = txt("image (tiled)", 24, DIM)
        col = VGroup(tex_l, tex, smp_l, smp, img_l, img).arrange(DOWN, buff=0.12,
                                                               aligned_edge=LEFT)
        col[2].shift(DOWN * 0.15)
        col[3].shift(DOWN * 0.15)
        col[4].shift(DOWN * 0.3)
        col[5].shift(DOWN * 0.3)
        col.move_to([-1.75, 0, 0]).align_to([0, 2.45, 0], UP)
        mem = SurroundingRectangle(col, color=LINE, buff=0.2, stroke_width=2, corner_radius=0.1)
        mem_l = txt("memory", 24, DIM).next_to(mem, UP, buff=0.08)
        self.play(FadeIn(vk), Create(mem), FadeIn(mem_l), FadeIn(col), run_time=1.0)
        c = self.cap(None, ["Vulkan's descriptors,", "as plain tables in memory",
                            "borgvk writes image and", "sampler state straight in"], CY)
        for rows, fields in ((tex, tf), (smp, sf)):
            for r in rows:
                travel(self, vk.get_right(), r.get_left(), 0.35)
                self.play(*[FadeIn(txt(f, 22, AMBER).move_to(cell)) for f, cell in
                            zip(fields, r)], run_time=0.3)
        self.wait(1.5)

        tu = block("texture unit", 2.7, 1.1, RED_HI, size=28, weight=BOLD).move_to([4.4, 1.85, 0])
        ins = txt("texd r20, u, v, desc", 28, TEXT).next_to(tu, UP, buff=0.2)
        res = txt("r20–r23: colour", 24, AMBER).next_to(tu, DOWN, buff=0.25)
        self.play(FadeIn(tu), FadeIn(ins, shift=DOWN * 0.2), run_time=0.8)
        c = self.cap(c, ["The texture unit reads them", "texd names a descriptor;",
                         "the unit fetches the state,", "then the texels"], CY)
        for src in (tex[1], smp[0]):
            self.play(src.animate.set_stroke(AMBER, 3), run_time=0.25)
            travel(self, src.get_right(), tu.get_left(), 0.5)
        hit = VGroup(*[img[i] for i in (2, 3, 10, 11)])
        self.play(*[q.animate.set_fill(AMBER, 0.7) for q in hit], run_time=0.3)
        travel(self, img.get_right(), tu.get_left(), 0.5)
        self.play(FadeIn(res, shift=DOWN * 0.15), run_time=0.5)
        self.wait(2.0)

        feats = ["51 formats", "mipmaps", "address modes", "border colours",
                 "gather", "compare", "offsets", "trilinear"]
        chips = VGroup(*[block(f, 2.4, 0.5, AMBER, size=24, color=AMBER) for f in feats])
        chips.arrange_in_grid(4, 2, buff=(0.2, 0.12)).move_to([4.4, -0.15, 0])
        self.play(FadeOut(res), run_time=0.3)
        c = self.cap(c, ["Everything Vulkan samples with", "every address mode and",
                         "border colour, gather,", "compare, offsets"], CY)
        for ch in chips:
            self.play(FadeIn(ch, scale=0.8), tu[0].animate.set_stroke(AMBER), run_time=0.3)
            self.play(tu[0].animate.set_stroke(RED_HI), run_time=0.15)
        self.wait(1.8)

        fc = VGroup(box(2.0, 1.6), quad(0.45, 0.08)).move_to([-5.7, -1.3, 0])
        fc[1].move_to(fc[0]).shift(UP * 0.1)
        fc_l = txt("fragment core", 24, DIM).next_to(fc, DOWN, buff=0.08)
        self.play(FadeOut(chips), FadeIn(fc), FadeIn(fc_l),
                  *[q.animate.set_fill(PANEL, 1) for q in img],
                  tex[1].animate.set_stroke(LINE, 2), smp[0].animate.set_stroke(LINE, 2),
                  run_time=0.7)
        rt_l = txt("render target", 24, AMBER).move_to(img_l, aligned_edge=LEFT)
        self.play(ReplacementTransform(img_l, rt_l), run_time=0.5)
        c = self.cap(c, ["Render targets, same tiled layout", "a rendered image is a texture",
                         "as it lies: no copy"], CY)
        travel(self, fc.get_right(), img.get_left(), 0.5)
        self.play(LaggedStart(*[q.animate.set_fill(RED_HI, 0.75) for q in img], lag_ratio=0.12),
                  run_time=1.8)
        tx_l = txt("texture", 24, AMBER).move_to(rt_l, aligned_edge=LEFT)
        self.play(ReplacementTransform(rt_l, tx_l), run_time=0.5)
        travel(self, img.get_right(), tu.get_left(), 0.6)
        self.play(tu[0].animate.set_stroke(AMBER), run_time=0.3)
        self.wait(3.0)


class DrawFrontEnd(Captioned):
    cap_pos = "left"

    def construct(self):
        self.add(section_label(LABEL))
        names = ["primitive\nassembly", "vertex\nshader", "setup", "raster", "fragment\nquads",
                 "tiles"]
        stages = VGroup(*[block(n, 1.95, 1.0, size=24) for n in names]).arrange(RIGHT, buff=0.28)
        stages.move_to([0, 2.15, 0])
        arrows = VGroup(*[Arrow(stages[i].get_right(), stages[i + 1].get_left(), buff=0.02,
                                stroke_width=3, color=DIM, max_tip_length_to_length_ratio=0.5)
                          for i in range(5)])
        reg = block("SEQ_TRIGGER", 2.6, 0.6, AMBER, size=24, color=AMBER).move_to([4.9, 3.4, 0])
        self.play(LaggedStart(*[FadeIn(s, shift=UP * 0.15) for s in stages], lag_ratio=0.15),
                  FadeIn(arrows), run_time=1.2)
        c = self.cap(None, ["One register write renders a whole draw",
                            "the driver writes SEQ_TRIGGER;", "the hardware does the rest"],
                     -2.9, 8.0)
        self.play(FadeIn(reg, shift=DOWN * 0.15), run_time=0.5)
        path = VMobject().set_points_as_corners([reg.get_left(), [stages[0].get_x(), 3.4, 0],
                                                 stages[0].get_top()])
        d = Dot(color=AMBER, radius=0.1).move_to(path.get_start())
        self.add(d)
        self.play(MoveAlongPath(d, path), run_time=0.6)
        for i, s in enumerate(stages):
            self.play(s[0].animate.set_stroke(AMBER, 3), d.animate.move_to(s.get_center()),
                      run_time=0.3)
        self.remove(d)
        self.wait(1.5)
        self.play(*[s[0].animate.set_stroke(LINE, 2) for s in stages], run_time=0.4)

        def focus(i):
            return [s[0].animate.set_stroke(RED_HI if j == i else LINE, 3 if j == i else 2)
                    for j, s in enumerate(stages)]

        # Primitive assembly: list, strip, fan.
        def pts(coords, x0):
            return [np.array([x0 + x, y, 0]) for x, y in coords]
        topo = [
            ("list", pts([(0, 0), (0.9, 0), (0.45, 0.8), (1.3, 0.8), (2.2, 0.8), (1.75, 0)], -6.3),
             [(0, 1, 2), (3, 4, 5)]),
            ("strip", pts([(0, 0), (0.45, 0.8), (0.9, 0), (1.35, 0.8), (1.8, 0), (2.25, 0.8)],
                          -2.5), [(0, 1, 2), (1, 2, 3), (2, 3, 4), (3, 4, 5)]),
            ("fan", pts([(1.1, 0), (0, 0.2), (0.4, 0.95), (1.2, 1.15), (2.0, 0.85), (2.3, 0.15)],
                        1.4), [(0, 1, 2), (0, 2, 3), (0, 3, 4), (0, 4, 5)]),
        ]
        self.play(*focus(0), run_time=0.4)
        c = self.cap(c, ["Primitive assembly",
                         "lists, strips, fans, indices,", "restart, instancing"], -2.9, 8.0)
        pa = VGroup()
        for name, P, tris in topo:
            vs = VGroup(*[Dot(p, radius=0.07, color=TEXT) for p in P])
            nums = VGroup(*[txt(str(k), 22, DIM).next_to(p, DOWN if p[1] < 0.5 else UP,
                                                         buff=0.08) for k, p in enumerate(P)])
            g = VGroup(vs, nums).shift(DOWN * 0.7)
            g.add(txt(name, 26, TEXT, BOLD).next_to(g, DOWN, buff=0.15))
            self.play(FadeIn(g), run_time=0.4)
            for t in tris:
                tr = Polygon(*[vs[k].get_center() for k in t], stroke_color=RED_HI,
                             stroke_width=2, fill_color=RED, fill_opacity=0.35)
                self.play(FadeIn(tr), run_time=0.3)
                g.add(tr)
            pa.add(g)
        chips = VGroup(*[block(s, 1.8, 0.55, AMBER, size=24, color=AMBER)
                         for s in ("indices", "restart", "instancing")]).arrange(RIGHT, buff=0.12)
        chips.move_to([4.0, -2.9, 0])
        self.play(LaggedStart(*[FadeIn(ch, shift=UP * 0.1) for ch in chips], lag_ratio=0.3),
                  run_time=0.9)
        self.wait(2.0)
        self.play(FadeOut(pa), FadeOut(chips), *focus(1), run_time=0.6)

        # Vertex shader per triangle; varyings out and back.
        tri = Polygon([-6.3, -1.5, 0], [-4.5, -1.3, 0], [-5.5, 0.6, 0], stroke_color=RED_HI,
                      stroke_width=3, fill_color=RED, fill_opacity=0.3)
        vsb = VGroup(box(2.4, 1.6), quad(0.4, 0.07)).move_to([-2.0, -0.5, 0])
        vsb[1].move_to(vsb[0]).shift(UP * 0.15)
        vs_l = txt("vertex shader", 24, DIM).next_to(vsb[1], DOWN, buff=0.1)
        idx = txt("r30, r31: vertex, instance", 24, DIM).next_to(vsb, DOWN, buff=0.12)
        var = block("varyings", 2.0, 0.9, AMBER, size=26, color=AMBER).move_to([1.6, -0.5, 0])
        fs = VGroup(box(2.6, 1.6), quad(0.4, 0.07)).move_to([5.3, -0.5, 0])
        fs[1].move_to(fs[0]).shift(UP * 0.15)
        fs_l = txt("fragment shader", 24, DIM).next_to(fs[1], DOWN, buff=0.1)
        a1 = Arrow(vsb.get_right(), var.get_left(), buff=0.1, color=AMBER, stroke_width=4)
        a2 = Arrow(var.get_right(), fs.get_left(), buff=0.1, color=AMBER, stroke_width=4)
        so = txt("SOUT", 26, AMBER, BOLD).next_to(a1, UP, buff=0.1)
        fa = txt("FATTR", 26, AMBER, BOLD).next_to(a2, UP, buff=0.1)
        self.play(FadeIn(tri), FadeIn(vsb), FadeIn(vs_l), run_time=0.6)
        c = self.cap(c, ["One vertex shader run per triangle",
                         "its three vertices on the lanes; varyings",
                         "out with SOUT, back with FATTR"], -2.9, 8.0)
        for v in tri.get_vertices():
            travel(self, v, vsb[1].get_center(), 0.35)
        self.play(FadeIn(idx), *[l.animate.set_fill(AMBER, 0.8) for l in vsb[1][:3]],
                  run_time=0.5)
        self.play(GrowArrow(a1), FadeIn(so), FadeIn(var), run_time=0.6)
        self.play(GrowArrow(a2), FadeIn(fa), FadeIn(fs), FadeIn(fs_l), run_time=0.6)
        travel(self, var.get_right(), fs.get_center(), 0.5)
        self.play(*[l.animate.set_fill(AMBER, 0.8) for l in fs[1]], run_time=0.4)
        self.wait(2.2)
        self.play(FadeOut(VGroup(tri, vsb, vs_l, idx, var, fs, fs_l, a1, a2, so, fa)),
                  *focus(2), run_time=0.6)

        # Setup: clipping versus homogeneous edge functions.
        def scr(x):
            return Rectangle(width=4.2, height=2.4, stroke_color=DIM, stroke_width=2).move_to(
                [x, -0.4, 0])
        s1, s2 = scr(-4.3), scr(2.6)
        t1 = txt("clip, split, set up", 26, DIM).next_to(s1, UP, buff=0.12)
        t2 = txt("homogeneous 2D setup", 26, TEXT, BOLD).next_to(s2, UP, buff=0.12)
        P, Q = np.array([1.2, -1.2, 0]), np.array([4.0, -0.9, 0])
        Rq, Rp = np.array([4.7, 0.5, 0]), np.array([0.6, 0.8, 0])
        ring = [P, Q, Rq, np.array([4.7, 0.8, 0]), Rp]
        sh = LEFT * 6.9
        clip = VGroup(
            Polygon(*[v + sh for v in ring], stroke_color=DIM, stroke_width=2, fill_color=DIM,
                    fill_opacity=0.2),
            *[DashedLine(P + sh, v + sh, stroke_color=DIM, stroke_width=2)
              for v in ring[2:4]])
        cross = VGroup(Line(s1.get_corner(UL), s1.get_corner(DR)),
                       Line(s1.get_corner(DL), s1.get_corner(UR))).set_stroke(RED_HI, 4)
        reg2 = Polygon(*ring, stroke_width=0, fill_color=RED, fill_opacity=0.5)
        edges = VGroup(Line(P, Q), Arrow(Q, Rq, buff=0, max_tip_length_to_length_ratio=0.15),
                       Arrow(P, Rp, buff=0, max_tip_length_to_length_ratio=0.12),
                       Dot(P, radius=0.08), Dot(Q, radius=0.08)).set_color(AMBER)
        eye = txt("third vertex behind the eye: w < 0", 24, AMBER).next_to(s2, DOWN, buff=0.15)
        self.play(Create(s1), Create(s2), FadeIn(t1), FadeIn(t2), run_time=0.7)
        c = self.cap(c, ["Homogeneous 2D setup", "no clipping needed: vertices behind",
                         "the eye are exact"], -2.9, 8.0)
        self.play(FadeIn(clip), run_time=0.6)
        self.play(Create(cross), run_time=0.5)
        self.play(Create(edges), run_time=1.0)
        self.play(FadeIn(reg2), FadeIn(eye), run_time=0.6)
        self.bring_to_front(edges)
        self.wait(2.6)
        self.play(FadeOut(VGroup(s1, s2, t1, t2, clip, cross, reg2, edges, eye)),
                  *focus(3), run_time=0.6)

        # Raster, quads, tiles.
        tiles = VGroup(*[Square(1.4, stroke_color=DIM, stroke_width=2) for _ in range(8)])
        tiles.arrange_in_grid(2, 4, buff=0).move_to([-2.6, -0.45, 0])
        A, B, C = np.array([-5.0, -1.75, 0]), np.array([-0.1, -1.2, 0]), np.array([-2.6, 0.9, 0])
        tr = Polygon(A, B, C, stroke_color=RED_HI, stroke_width=3)
        self.play(FadeIn(tiles), Create(tr), run_time=0.6)
        c = self.cap(c, ["Raster, fragment quads, tiles",
                         "2x2 quads fill each tile on chip;",
                         "a finished tile goes out to memory"], -2.9, 8.0)

        def inside(p):
            def e(a, b):
                return (b[0] - a[0]) * (p[1] - a[1]) - (b[1] - a[1]) * (p[0] - a[0])
            return min(e(A, B), e(B, C), e(C, A)) >= 0
        qs = 0.35
        out = block("memory", 2.2, 0.8, size=26).move_to([4.5, -0.45, 0])
        self.play(FadeIn(out), run_time=0.4)
        for k, t in enumerate(tiles):
            ql = VGroup()
            x0, y0 = t.get_corner(UL)[:2]
            for qy in range(2):
                for qx in range(2):
                    cx, cy = x0 + qs * (2 * qx + 1), y0 - qs * (2 * qy + 1)
                    if any(inside([cx + dx, cy + dy]) for dx in (-qs, qs) for dy in (-qs, qs)):
                        ql.add(quad(qs - 0.04, 0.04).move_to([cx, cy, 0]))
            if not len(ql):
                continue
            self.play(*focus(4), t.animate.set_stroke(AMBER, 4),
                      LaggedStart(*[FadeIn(q) for q in ql], lag_ratio=0.2), run_time=0.5)
            d = Dot(t.get_center(), radius=0.09, color=AMBER)
            self.add(d)
            self.play(*focus(5), d.animate.move_to(out.get_left()), t.animate.set_stroke(DIM, 2),
                      run_time=0.4)
            self.remove(d)
            self.bring_to_front(tr)
        self.wait(1.0)
        c = self.cap(c, ["The whole draw in hardware", "from the index buffer",
                         "to pixels in memory"], -2.9, 8.0)
        self.play(*[s[0].animate.set_stroke(AMBER, 3) for s in stages], run_time=0.6)
        self.wait(3.0)
