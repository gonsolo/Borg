// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package borg

import chisel3._
import chisel3.simulator.SharedSim._
import utest._

/** Standalone tests for BorgDMA's uniform-buffer write path (`dest === 1.U`),
  * the width-mismatch bug fixed for the `feat/fp32-datapath` branch plan's
  * item 2: `io.uniformWrite.data := io.gpuMem.data(cfg.totalBits - 1, 0)`
  * used to be a hardcoded `(15, 0)`, silently dropping the top half of any
  * FP32 uniform word DMA'd in from DRAM. The fix is already in place; no
  * test exercised it directly before this file.
  */
object BorgDMATests extends TestSuite {

  def driveUniformDma(dma: BorgDMA, word: BigInt): (Boolean, BigInt) = {
    dma.reset.poke(true.B)
    dma.clock.step(1)
    dma.reset.poke(false.B)
    dma.io.gpuMem.ready.poke(false.B)
    dma.io.gpuMem.data.poke(0.U)
    dma.io.uniformWritePage.poke(0.U)
    dma.io.desc.baseAddr.poke(0.U)
    dma.io.desc.length.poke(1.U)
    dma.io.desc.dest.poke(1.U) // uniform page 0
    dma.io.desc.offset.poke(0.U)
    dma.clock.step(1)

    dma.io.start.poke(true.B)
    dma.clock.step(1)
    dma.io.start.poke(false.B)

    // sRead: assert ready + present the word on the same cycle the DMA reads it.
    dma.io.gpuMem.ready.poke(true.B)
    dma.io.gpuMem.data.poke((word & 0xffffffffL).U(32.W))
    val en   = dma.io.uniformWrite.en.peek().litToBoolean
    val data = dma.io.uniformWrite.data.peek().litValue
    dma.clock.step(1)
    dma.io.gpuMem.ready.poke(false.B)
    (en, data)
  }

  /** A 20-word snoop DMA from 0x100 against a memory that answers a request a cycle later, with
    * bursts or without: the words snooped in order and the requests' (address, rlen). */
  def burstDma(bursts: Boolean): (Seq[BigInt], Seq[(BigInt, Int)]) = {
    var words = Seq.empty[BigInt]; var reqs = Seq.empty[(BigInt, Int)]
    simulate(new BorgDMA(BorgConfig.Default)) { dma =>
      val g = dma.io.gpuMem
      dma.reset.poke(true.B); dma.clock.step(1); dma.reset.poke(false.B)
      g.ready.poke(false.B); g.rvalid.poke(false.B); dma.io.uniformWritePage.poke(0.U)
      dma.io.desc.baseAddr.poke(0x100.U); dma.io.desc.length.poke(20.U)
      dma.io.desc.dest.poke(2.U); dma.io.desc.offset.poke(0.U)
      dma.io.start.poke(true.B); dma.clock.step(1); dma.io.start.poke(false.B)
      var addr = BigInt(0); var rem = -1; var guard = 0
      while (dma.io.busy.peek().litToBoolean && guard < 500) {
        g.ready.poke(false.B); g.rvalid.poke(false.B)
        if (rem > 0) {
          g.data.poke(addr.U); if (rem == 1) g.ready.poke(true.B) else g.rvalid.poke(true.B)
          addr += 4; rem -= 1
        } else if (rem == 0) rem = -1
        else if (g.req.peek().litToBoolean) {
          addr = g.addr.peek().litValue; val n = g.rlen.peek().litValue.toInt
          reqs :+= ((addr, n)); rem = if (bursts) n else 1
        }
        if (dma.io.snoop.valid.peek().litToBoolean) words :+= dma.io.snoop.bits.peek().litValue
        dma.clock.step(1); guard += 1
      }
    }
    (words, reqs)
  }

  val tests = Tests {

    utest.test("reads_in_bursts_of_16") {
      val (words, reqs) = burstDma(bursts = true)
      utest.assert(words == (0 until 20).map(i => BigInt(0x100 + 4 * i)))
      utest.assert(reqs == Seq((BigInt(0x100), 16), (BigInt(0x140), 4)))
    }

    utest.test("reads_a_word_a_request_without_bursts") {
      val (words, reqs) = burstDma(bursts = false)
      utest.assert(words == (0 until 20).map(i => BigInt(0x100 + 4 * i)))
      utest.assert(reqs.length == 20)
    }

    utest.test("uniform_dma_carries_full_32_bits_at_fp32") {
      simulate(new BorgDMA(BorgConfig.Default)) { dma => // Default is FP32
        // both halves set -- a 16-bit truncation would lose 0x89AB
        val word = BigInt("89ABCDEF", 16)
        val (en, data) = driveUniformDma(dma, word)
        utest.assert(en)
        utest.assert(data == word)
      }
    }

  }
}
