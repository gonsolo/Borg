"""Part 1, what Borg is: one driver, one command stream, three back ends."""
from style import *

DX, DW = -2.35, 8.6        # the diagram's centre and width
CAP_X = 2.55               # captions' left edge
CAP_W = 4.1


def arrow(a, b, color=DIM):
    return Arrow(a, b, buff=0.04, stroke_width=3, color=color, tip_length=0.16,
                 max_tip_length_to_length_ratio=0.5)


def packet(color=AMBER):
    return Square(0.2, stroke_width=0, fill_color=color, fill_opacity=1)


class Backends(Scene):
    def cap(self, old, lines, y):
        c = caption(lines)
        if c.width > CAP_W:
            c.scale_to_fit_width(CAP_W)
        c.move_to([CAP_X + c.width / 2, y, 0])
        anims = [FadeIn(c, shift=RIGHT * 0.2)]
        if old is not None:
            anims.insert(0, FadeOut(old, shift=LEFT * 0.1))
        self.play(*anims, run_time=0.8)
        return c

    def construct(self):
        self.add(section_label("What Borg is"))
        title = txt("One driver, three back ends", 40, TEXT, BOLD)
        title.next_to(section_label("x"), DOWN, buff=0.3, aligned_edge=LEFT)
        self.play(FadeIn(title, shift=UP * 0.1), run_time=0.8)

        app = block("Vulkan application  (cube.c, dEQP-VK)", DW, 0.62, "#5A564F", size=24,
                    color=DIM).move_to([DX, 1.9, 0])
        rt = block("Mesa Vulkan runtime and WSI", DW, 0.62, size=24).move_to([DX, 0.95, 0])
        hw = (DW - 0.3) / 2
        vk = block("borgvk (Rust)", hw, 0.62, RED_HI, size=24, weight=BOLD)
        cc = block("borgc: NIR → Borg ISA", hw, 0.62, RED_HI, size=24)
        VGroup(vk, cc).arrange(RIGHT, buff=0.3).move_to([DX, 0.0, 0])
        cs = block("command stream", DW, 0.9, AMBER, "#1F1A12", 22, AMBER, BOLD) \
            .move_to([DX, -1.15, 0])
        cs[1].shift(UP * 0.2)
        lane_y = cs.get_y() - 0.2
        tw = (DW - 0.5) / 3
        tg = VGroup(*[block(s, tw, 1.05, size=22) for s in
                      ("simulator\nof the RTL", "the board\nover USB (CTS)",
                       "Linux on the board\n(Rust DRM driver)")]).arrange(RIGHT, buff=0.25)
        tg.move_to([DX, -2.85, 0])

        a1 = arrow(app.get_bottom(), rt.get_top())
        a2 = arrow([vk.get_x(), rt.get_bottom()[1], 0], vk.get_top())
        a3 = arrow(vk.get_right(), cc.get_left())
        a4 = arrow(vk.get_bottom(), [vk.get_x(), cs.get_top()[1], 0], AMBER)
        a5 = VGroup(*[arrow([t.get_x(), cs.get_bottom()[1], 0], t.get_top(), AMBER)
                      for t in tg])

        self.play(FadeIn(app, shift=DOWN * 0.2), run_time=0.8)
        c = self.cap(None, ["A Vulkan application", "unmodified: cube.c,",
                            "the conformance tests (dEQP-VK)"], 1.4)
        self.wait(2.0)
        self.play(GrowArrow(a1), FadeIn(rt, shift=DOWN * 0.2), run_time=0.8)
        c = self.cap(c, ["Mesa's Vulkan runtime", "and its window system code (WSI)"], 0.8)
        self.wait(1.8)
        self.play(GrowArrow(a2), FadeIn(vk, shift=DOWN * 0.2), run_time=0.8)
        self.play(GrowArrow(a3), FadeIn(cc, shift=LEFT * 0.2), run_time=0.8)
        c = self.cap(c, ["borgvk, the driver in Rust", "borgc compiles NIR",
                         "to the Borg ISA"], 0.0)
        d = Dot(color=AMBER, radius=0.08).move_to(vk.get_right())
        self.play(FadeIn(d), d.animate.move_to(cc.get_left()), run_time=0.6)
        self.play(d.animate.move_to(vk.get_right()).set_color(RED_HI), run_time=0.6)
        self.play(FadeOut(d), run_time=0.3)
        self.wait(1.2)
        self.play(GrowArrow(a4), FadeIn(cs, shift=DOWN * 0.2), run_time=0.8)
        c = self.cap(c, ["One command stream", "what borgvk records",
                         "for the GPU"], -1.15)
        self.wait(2.2)
        self.play(LaggedStart(*[GrowArrow(a) for a in a5], lag_ratio=0.2),
                  LaggedStart(*[FadeIn(t, shift=DOWN * 0.2) for t in tg], lag_ratio=0.2),
                  run_time=1.4)
        c = self.cap(c, ["Three back ends", "the simulator of the RTL,",
                         "the board over USB,", "Linux on the board"], -2.7)

        # Packets: down from borgvk, along the stream, then split to the three targets.
        top = vk.get_bottom()
        entry = [vk.get_x(), lane_y, 0]

        def wave(n=4):
            for k in range(n):
                ps = [packet() for _ in range(3)]
                for p in ps:
                    p.move_to(top)
                self.add(*ps)
                self.play(*[p.animate.move_to(entry) for p in ps], run_time=0.35,
                          rate_func=linear)
                self.play(*[p.animate.move_to([t.get_x(), lane_y, 0])
                            for p, t in zip(ps, tg)], run_time=0.45, rate_func=linear)
                self.play(*[p.animate.move_to(t.get_top()).scale(0.6)
                            for p, t in zip(ps, tg)], run_time=0.35, rate_func=linear)
                self.play(*[FadeOut(p) for p in ps],
                          *[t[0].animate.set_stroke(AMBER) for t in tg], run_time=0.15)
                self.play(*[t[0].animate.set_stroke(LINE) for t in tg], run_time=0.15)

        wave()
        c = self.cap(c, ["The same stream for each", "one driver, three ways",
                         "to run the hardware"], -2.7)
        wave(3)
        self.wait(2.5)
