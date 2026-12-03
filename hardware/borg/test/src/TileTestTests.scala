// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package borg

import chisel3._
import chisel3.simulator.SharedSim._
import utest._

/** The binner's tile test on the raster unit's FMA, against the core's exact coverage
  * (RasterProgram's rounding, the setup ROM's sample deltas): a rejected tile has no pixel or
  * sample inside or on an edge, and the rejects are the ones the setup ROM's and the unit's FP32
  * arithmetic give. */
object TileTestTests extends TestSuite {
  private def bits(f: Float): BigInt =
    BigInt(java.lang.Float.floatToRawIntBits(f).toLong & 0xffffffffL)
  private def neg(f: Float): Boolean = java.lang.Float.floatToRawIntBits(f) < 0
  // RISC-V fmax: the other operand when one is NaN, +0 above -0.
  private def fmax(a: Float, b: Float): Float =
    if (a.isNaN) b else if (b.isNaN) a else if (a == b) (if (neg(a)) b else a) else math.max(a, b)

  private def coreE(a: Float, b: Float, c: Float, px: Float, py: Float): Float =
    Math.fma(px, a, 1f * (py * b) + c)
  private def deltas(a: Float, b: Float): Seq[Float] = {
    val d0 = Math.fma(-0.125f, a, -0.375f * b); val d1 = Math.fma(0.375f, a, -0.125f * b)
    Seq(d0, d1, -d1, -d0)
  }
  /** Some pixel or sample of the tile is inside or exactly on all three edges. */
  private def coreKeeps(p: Seq[Float], x0: Int, y0: Int, msaa: Boolean): Boolean =
    (for (dx <- 0 until 4; dy <- 0 until 4) yield (x0 + dx + 0.5f, y0 + dy + 0.5f)).exists {
      case (px, py) =>
        val es = (0 until 3).map(k => (coreE(p(3 * k), p(3 * k + 1), p(3 * k + 2), px, py), k))
        (0 until (if (msaa) 4 else 1)).exists { s =>
          es.forall { case (e, k) =>
            val th = if (msaa) -deltas(p(3 * k), p(3 * k + 1))(s) else 0f
            !e.isNaN && e >= th
          }
        }
    }
  /** setup_tile0..8 as the setup ROM computes them. */
  private def tilePlanes(p: Seq[Float], msaa: Boolean): Seq[Float] = {
    val lo = 0.375f + (if (msaa) -0.375f else 0f); val hi = 3.625f + (if (msaa) 0.375f else 0f)
    (0 until 3).flatMap { k =>
      val (a, b, c) = (p(3 * k), p(3 * k + 1), p(3 * k + 2))
      Seq(a, b, (c + fmax(a * lo, a * hi)) + fmax(b * lo, b * hi))
    }
  }
  private def modelRejects(t: Seq[Float], x0: Int, y0: Int): Boolean = (0 until 3).exists { k =>
    val e = Math.fma(x0.toFloat, t(3 * k), Math.fma(y0.toFloat, t(3 * k + 1), t(3 * k + 2)))
    neg(e) && !e.isNaN && !e.isInfinite && java.lang.Math.getExponent(e) >= -126
  }

  private def run(dut: RasterUnit, t: Seq[Float], x0: Int, y0: Int): Boolean = {
    t.zipWithIndex.foreach { case (f, i) => dut.io.tileTest.planes(i).poke(bits(f).U) }
    dut.io.tileTest.x.poke(bits(x0.toFloat).U); dut.io.tileTest.y.poke(bits(y0.toFloat).U)
    dut.io.tileTest.start.poke(true.B)
    var n = 0
    while (!dut.io.tileTest.done.peek().litToBoolean) {
      dut.clock.step(); n += 1; Predef.assert(n < 32) }
    val r = dut.io.tileTest.reject.peek().litToBoolean
    dut.clock.step(); dut.io.tileTest.start.poke(false.B); dut.clock.step()
    r
  }
  private def check(dut: RasterUnit, p: Seq[Float], x0: Int, y0: Int, msaa: Boolean,
                    what: String): Boolean = {
    val t = tilePlanes(p, msaa)
    val r = run(dut, t, x0, y0)
    val keeps = coreKeeps(p, x0, y0, msaa)
    if ((r && keeps) || r != modelRejects(t, x0, y0))
      println(s"  $what: tile ($x0,$y0) reject=$r core keeps=$keeps planes=$p msaa=$msaa")
    utest.assert(!(r && keeps))
    utest.assert(r == modelRejects(t, x0, y0))
    r
  }
  private def idle(dut: RasterUnit): Unit = {
    dut.io.issue.valid.poke(false.B); dut.io.atOps.poke(false.B); dut.io.wbReady.poke(true.B)
    dut.io.pageWritten.valid.poke(false.B); dut.io.tileTest.start.poke(false.B)
    dut.reset.poke(true.B); dut.clock.step(); dut.reset.poke(false.B)
  }

  /** Edge planes of a triangle given in clip-space x, y, w (screen = x/w): the rows of the
    * adjugate, sign-flipped so inside is >= 0, as the setup ROM builds them. */
  private def planes(v: Seq[(Double, Double, Double)]): Seq[Float] = {
    def cross(i: Int, j: Int) = {
      val (xi, yi, wi) = v(i); val (xj, yj, wj) = v(j)
      (yi * wj - wi * yj, wi * xj - xi * wj, xi * yj - yi * xj)
    }
    val e = Seq(cross(1, 2), cross(2, 0), cross(0, 1))
    val det = v(0)._1 * e(0)._1 + v(0)._2 * e(0)._2 + v(0)._3 * e(0)._3
    val s = if (det < 0) -1.0 else 1.0
    e.flatMap { case (a, b, c) => Seq((s * a).toFloat, (s * b).toFloat, (s * c).toFloat) }
  }
  private def oneEdge(a: Float, b: Float, c: Float): Seq[Float] =
    Seq(a, b, c, 0f, 0f, 1f, 0f, 0f, 1f)

  val tests = Tests {
    utest.test("edges_through_pixel_centres_samples_and_the_tile_corner") {
      simulate(new RasterUnit(BorgConfig.Default)) { dut =>
        idle(dut)
        for (msaa <- Seq(false, true); (ox, oy) <- Seq((0, 0), (96, 100), (16380, 16380));
             off <- Seq(-0.125f, 0f, 0.125f, 0.375f, 0.5f, 0.625f, 3.375f, 3.5f, 3.625f, 3.875f,
                        4f, 4.125f);
             d <- Seq(-1, 0, 1)) {
          val x = ox + off + d * Math.ulp(ox + off)
          val y = oy + off + d * Math.ulp(oy + off)
          check(dut, oneEdge(-1f, 0f, x), ox, oy, msaa, s"x <= $x")
          check(dut, oneEdge(1f, 0f, -x), ox, oy, msaa, s"x >= $x")
          check(dut, oneEdge(0f, -1f, y), ox, oy, msaa, s"y <= $y")
          check(dut, oneEdge(-0f, 1f, -y), ox, oy, msaa, s"y >= $y")
          check(dut, oneEdge(-1f, -1f, x + oy + 1), ox, oy, msaa, s"x + y <= ${x + oy + 1}")
        }
        // Exactly zero at the corner is kept: x <= 0.375 touches the single-sample corner.
        utest.assert(!run(dut, tilePlanes(oneEdge(-1f, 0f, 0.375f), false), 0, 0))
        utest.assert(run(dut, tilePlanes(oneEdge(-1f, 0f, 0.375f - Math.ulp(0.375f)), false), 0, 0))
        // Degenerate planes: constant negative, zero, NaN, infinities, subnormal.
        utest.assert(run(dut, oneEdge(0f, 0f, -1f), 4, 4))
        utest.assert(!run(dut, oneEdge(0f, 0f, -0f), 4, 4))
        utest.assert(!run(dut, oneEdge(Float.NaN, 0f, 1f), 4, 4))
        utest.assert(!run(dut, oneEdge(0f, 0f, Float.NegativeInfinity), 4, 4))
        utest.assert(!run(dut, oneEdge(0f, 0f, -Float.MinPositiveValue), 4, 4))
      }
    }

    utest.test("random_triangles_slivers_and_corners_behind_the_eye") {
      simulate(new RasterUnit(BorgConfig.Default)) { dut =>
        idle(dut)
        val rnd = new scala.util.Random(17)
        var (tiles, rejected) = (0, 0)
        for (i <- 0 until 3000) {
          val msaa = (i & 1) == 1
          val (ox, oy) = (4 * rnd.nextInt(2048), 4 * rnd.nextInt(2048))
          def near(o: Int, r: Double) = o + 2 + (rnd.nextDouble() - 0.5) * r
          val r = Seq(6.0, 16.0, 200.0)(i % 3)
          val corners = i % 5 match {
            case 0 =>
              val (x, y) = (near(ox, 8), near(oy, 8)); val ang = rnd.nextDouble() * 2 * math.Pi
              val (dx, dy) = (math.cos(ang), math.sin(ang)); val w = rnd.nextDouble() * 0.5
              Seq((x - 50 * dx, y - 50 * dy, 1.0), (x + 50 * dx, y + 50 * dy, 1.0),
                  (x + w * dy, y - w * dx, 1.0))
            case 1 | 2 => Seq.tabulate(3) { k =>
                val w = (0.2 + rnd.nextDouble() * 3) * (if (k < i % 5) -1 else 1)
                (near(ox, r) * w, near(oy, r) * w, w)
              }
            case _ => Seq.fill(3)((near(ox, r), near(oy, r), 1.0))
          }
          val p = planes(corners)
          if (p.forall(f => !f.isNaN && !f.isInfinite)) {
            if (check(dut, p, ox, oy, msaa, s"triangle $i $corners")) rejected += 1
            tiles += 1
          }
        }
        println(s"  $tiles tiles, $rejected rejected")
        utest.assert(rejected > tiles / 10)
      }
    }
  }
}
