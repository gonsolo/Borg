// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package borg.bounds

import borg.BorgBlendTests._
import chisel3.{test => _, _}
import chisel3.simulator.SharedSim._
import utest._

/** BlendPipe against the spec model of BorgBlendTests, random states and colours. */
object BlendPipeTests extends TestSuite {
  val tests = Tests {
    test("matches_the_reference_three_cycles_later") {
      simulate(new BlendPipe) { d =>
        val rnd = new scala.util.Random(7)
        def c() = C(rnd.nextInt(256), rnd.nextInt(256), rnd.nextInt(256), rnd.nextInt(256))
        val fs = ALL_FACTORS.map(_._2); val ops = ALL_OPS.map(_._2)
        for (_ <- 0 until 400) {
          val (cSf, cDf, aSf, aDf) = (fs(rnd.nextInt(15)), fs(rnd.nextInt(15)),
            fs(rnd.nextInt(15)), fs(rnd.nextInt(15)))
          val (cOp, aOp) = (ops(rnd.nextInt(5)), ops(rnd.nextInt(5)))
          val (src, dst, k, mask) = (c(), c(), c(), rnd.nextInt(16))
          val cfg = d.io.cfg
          cfg.enable.poke(true.B); cfg.srcColorFactor.poke(cSf.U); cfg.dstColorFactor.poke(cDf.U)
          cfg.colorOp.poke(cOp.U); cfg.srcAlphaFactor.poke(aSf.U); cfg.dstAlphaFactor.poke(aDf.U)
          cfg.alphaOp.poke(aOp.U); cfg.colorWriteMask.poke(mask.U); pokeC(cfg.constant, k)
          pokeC(d.io.in.bits.src, src); pokeC(d.io.in.bits.dst, dst); d.io.in.valid.poke(true.B)
          d.clock.step(3)
          d.io.out.valid.expect(true.B)
          val b = refBlend(cSf, cDf, cOp, aSf, aDf, aOp, src, dst, k)
          val exp = (0 until 4).map(ch => if ((mask >> ch & 1) == 1) b.comp(ch) else dst.comp(ch))
          val got = peekC(d.io.out.bits)
          Predef.assert((0 until 4).map(got.comp) == exp)
        }
      }
    }
  }
}
