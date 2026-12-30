// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package borg

import chisel3.{test => _, _}
import chisel3.simulator.SharedSim._
import utest._

/** FLT.S, FLE.S, FEQ.S, FMIN.S and FMAX.S of the lane ALU (RvInt.exec) against the JVM's
  * IEEE-754 floats, on every pair of edge values: NaNs, signed zeros, subnormals, infinities. */
object FloatCompareTests extends TestSuite {
  class WrapIO extends Bundle {
    val op = Input(UInt(6.W)); val a = Input(UInt(32.W)); val b = Input(UInt(32.W))
    val out = Output(UInt(32.W))
  }
  class Wrap extends Module {
    val io = IO(new WrapIO)
    io.out := RvInt.exec(io.op, io.a, io.b, 32)
  }

  private val values = Seq(0x00000000, 0x80000000, 0x00000001, 0x80000001, 0x007fffff,
    0x00800000, 0x80800000, 0x3f800000, 0xbf800000, 0x3f800001, 0x3f7fffff, 0x7f7fffff,
    0xff7fffff, 0x7f800000, 0xff800000, 0x7fc00000, 0xffc00000, 0x7f800001, 0xff800001,
    0x7fffffff, 0x3f2a7efa, 0xc0490fdb)

  private def f(b: Int) = java.lang.Float.intBitsToFloat(b)
  private def bit(c: Boolean) = if (c) 1L else 0L
  private def minMax(a: Int, b: Int, max: Boolean): Long = {
    val (x, y) = (f(a), f(b))
    val r: Int = if (x.isNaN && y.isNaN) 0x7fc00000 else if (x.isNaN) b else if (y.isNaN) a
      else if (x == y) { if ((a < 0) == max) b else a }   // -0 below +0
      else if ((x < y) != max) a else b
    r.toLong & 0xffffffffL
  }

  val tests = Tests {
    test("ieee_compares") {
      val ops = Seq[(Int, (Int, Int) => Long)](
        RvInt.Flt -> ((a, b) => bit(f(a) < f(b))), RvInt.Fle -> ((a, b) => bit(f(a) <= f(b))),
        RvInt.Feq -> ((a, b) => bit(f(a) == f(b))), RvInt.Fmin -> ((a, b) => minMax(a, b, false)),
        RvInt.Fmax -> ((a, b) => minMax(a, b, true)))
      simulate(new Wrap) { d =>
        val bad = for ((op, ref) <- ops; a <- values; b <- values) yield {
          d.io.op.poke(op.U); d.io.a.poke((a.toLong & 0xffffffffL).U)
          d.io.b.poke((b.toLong & 0xffffffffL).U)
          val got = d.io.out.peek().litValue.toLong
          if (got != ref(a, b)) Some(f"op $op a $a%08x b $b%08x got $got%x want ${ref(a, b)}%x")
          else None
        }
        val fails = bad.flatten
        fails.take(10).foreach(println)
        utest.assert(fails.isEmpty)
      }
    }
  }
}
