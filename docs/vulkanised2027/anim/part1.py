"""Part 1, what Borg is: the stack from the gates to the applications."""
from style import *

X0, W = -6.75, 7.6         # the stack's left edge and width
CAP_X = 1.45               # captions' left edge
UPY = 0.85                 # the stack sits this much above the old layout


def at(m, x, y):
    return m.move_to([x, y + UPY, 0])


class Stack(Scene):
    def cap(self, old, lines, y):
        c = caption(lines)
        if c.width > 5.3:
            c.scale_to_fit_width(5.3)
        c.move_to([CAP_X + c.width / 2, y + UPY, 0])
        anims = [FadeIn(c, shift=RIGHT * 0.2)]
        if old is not None:
            anims.insert(0, FadeOut(old, shift=LEFT * 0.1))
        self.play(*anims, run_time=0.8)
        return c

    def construct(self):
        self.add(section_label("What Borg is"))

        # The GPU: a die with the shader core's quad and the fixed-function blocks.
        die = at(box(5.6, 2.6, RED_HI, "#1A1414", 0.08, 3), X0 + 2.0 + 2.8, -2.5)
        core = at(box(2.0, 2.15, LINE), die.get_left()[0] + 0.25 + 1.0, -2.5)
        lanes = VGroup(*[Square(0.62, stroke_color=RED_HI, stroke_width=2, fill_color=RED,
                                fill_opacity=0.35)
                         for _ in range(4)]).arrange_in_grid(2, 2, buff=0.12)
        lanes.move_to(core).shift(UP * 0.15)
        core_l = txt("shader core", 18, DIM).next_to(lanes, DOWN, buff=0.12)
        fx = VGroup(*[block(s, 1.55, 0.92, size=19) for s in
                      ("rasterizer", "texture unit", "tile buffer + Z", "draw front end")]
                   ).arrange_in_grid(2, 2, buff=0.16)
        fx.next_to(core, RIGHT, buff=0.22)
        gpu_l = txt("Borg", 20, RED_HI, BOLD).next_to(die, DOWN, buff=0.1) \
            .align_to(die, LEFT).shift(RIGHT * 0.1)

        self.play(Create(die), run_time=1.0)
        self.play(FadeIn(core), LaggedStart(*[GrowFromCenter(l) for l in lanes], lag_ratio=0.2),
                  FadeIn(core_l), FadeIn(gpu_l), run_time=1.2)
        c = self.cap(None, ["Borg, the GPU", "an FP32 shader core: four lanes,",
                            "one 2x2 pixel quad in lockstep"], -2.2)
        self.play(LaggedStart(*[l.animate.set_fill(AMBER, 0.8) for l in lanes], lag_ratio=0.0),
                  run_time=0.4)
        self.play(*[l.animate.set_fill(RED, 0.35) for l in lanes], run_time=0.5)
        self.play(LaggedStart(*[FadeIn(b, shift=UP * 0.15) for b in fx], lag_ratio=0.25),
                  run_time=1.4)
        c = self.cap(c, ["Fixed function where Vulkan needs it",
                         "rasterizer, texture unit, tile buffer,",
                         "draw front end; MSAA and compute"], -2.2)
        self.wait(2.2)
        c = self.cap(c, ["About 11,500 lines of Chisel", "one source for the FPGA and the ASIC"],
                     -2.2)
        self.wait(2.0)

        # Hutt, the CPU, on the bus beside it.
        hutt = at(block("Hutt\nRV64", 1.7, 2.6, STEEL, "#151A1D", 22, STEEL, BOLD), X0 + 0.85, -2.5)
        bus = Line(hutt.get_right(), die.get_left(), stroke_color=STEEL, stroke_width=4)
        self.play(FadeIn(hutt, shift=RIGHT * 0.3), Create(bus), run_time=1.0)
        dot = Dot(color=AMBER, radius=0.07).move_to(bus.get_start())
        self.add(dot)
        self.play(MoveAlongPath(dot, bus), run_time=0.7)
        self.remove(dot)
        c = self.cap(c, ["Hutt, the CPU", "a small RV64 core", "that boots Linux"], -2.2)
        self.wait(2.2)

        # The software, layer by layer.
        def layer(parts, y, stroke=LINE, color=TEXT):
            n = len(parts); gap = 0.16; w = (W - gap * (n - 1)) / n
            g = VGroup(*[block(p, w, 0.78, stroke, size=22, color=color)
                         for p in parts]).arrange(RIGHT, buff=gap)
            return at(g, X0 + W / 2, y)

        linux = layer(["Linux  ·  DRM/KMS driver in Rust"], -0.5)
        vk = layer(["Mesa runtime", "borgvk (Rust)", "borgc"], 0.53, RED_HI)
        apps = layer(["vkcube", "vkQuake", "Vulkan CTS"], 1.56, "#5A564F", DIM)

        self.play(FadeIn(linux, shift=DOWN * 0.3), run_time=0.8)
        c = self.cap(c, ["Linux on the board", "with Borg's DRM/KMS driver,", "written in Rust"],
                     -0.5)
        self.wait(2.2)
        self.play(LaggedStart(*[FadeIn(b, shift=DOWN * 0.3) for b in vk], lag_ratio=0.2),
                  run_time=1.0)
        c = self.cap(c, ["borgvk", "a native Mesa Vulkan driver in Rust",
                         "with its own shader compiler, borgc"], 0.53)
        self.wait(2.6)
        self.play(LaggedStart(*[FadeIn(b, shift=DOWN * 0.3) for b in apps], lag_ratio=0.2),
                  run_time=1.0)
        c = self.cap(c, ["Applications", "vkcube and the Vulkan CTS unmodified,",
                         "vkQuake with small patches"], 1.56)
        self.wait(1.6)

        # One draw, top to bottom.
        path = VMobject(stroke_color=AMBER, stroke_width=5).set_points_as_corners([
            apps[0].get_bottom() + UP * 0.05, vk[1].get_center(), linux.get_center() + RIGHT * 0.9,
            lanes.get_top() + UP * 0.05, lanes.get_center()])
        dot = Dot(color=AMBER, radius=0.09).move_to(path.get_start())
        self.play(Create(path), MoveAlongPath(dot, path), run_time=2.0, rate_func=smooth)
        self.play(*[l.animate.set_fill(AMBER, 0.85) for l in lanes], FadeOut(dot), run_time=0.4)
        self.play(*[l.animate.set_fill(RED, 0.35) for l in lanes], FadeOut(path), run_time=0.6)

        # The summary.
        end = VGroup(txt("Every layer is open source", 36, TEXT, BOLD),
                     txt("hardware, drivers, compiler, tests", 28, DIM),
                     txt("github.com/gonsolo/Borg", 28, RED_HI, BOLD)
                     ).arrange(DOWN, aligned_edge=LEFT, buff=0.25)
        end.scale_to_fit_width(min(end.width, 5.2))
        end.move_to([CAP_X + end.width / 2, -0.4 + UPY, 0])
        self.play(FadeOut(c, shift=LEFT * 0.1), FadeIn(end, shift=RIGHT * 0.2), run_time=0.9)
        self.wait(3.5)
