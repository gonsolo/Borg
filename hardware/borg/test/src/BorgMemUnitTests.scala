// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package borg

import chisel3._
import chisel3.simulator.SharedSim._
import utest._
import BorgCoreTestHelpers._

/** The memory unit: a quad's word stores to consecutive words of one line go out as one burst
  * the load cache keeps, stores to one word stay in lane order, and a second access waits in the
  * unit while the first runs. */
object BorgMemUnitTests extends TestSuite {

  private val cfg = BorgConfig.Test

  /** r9 = base + 4 * lane, r10 = 40 + lane, then `body`; the memory and the port's counts. */
  private def run(base: Int, body: Seq[BigInt], mem: scala.collection.mutable.Map[BigInt, BigInt],
                  helpers: Seq[Boolean] = Seq.fill(4)(false),
                  readBack: Seq[Int] = Nil): (PortMem, Seq[BigInt]) = {
    val prog = Seq(Opcodes.ADDI(1, 0, base), Opcodes.FCVT_W_S(5, 30, 1),
      Opcodes.FCVT_W_S(6, 31, 1), Opcodes.SLLI(7, 6, 1), Opcodes.ADD(7, 7, 5),
      Opcodes.SLLI(8, 7, 2), Opcodes.ADD(9, 1, 8), Opcodes.ADDI(10, 7, 40)) ++ body
    var out: (PortMem, Seq[BigInt]) = null
    simulate(new BorgCore(cfg)) { core =>
      idleInputs(core)
      pokeQuad(core)
      core.io.laneHelper.zip(helpers).foreach { case (p, h) => p.poke(h.B) }
      resetCore(core)
      (prog :+ BigInt(0)).zipWithIndex.foreach { case (w, i) => writeImem(core, i, w) }
      core.io.control.start.poke(true.B); core.clock.step(1); core.io.control.start.poke(false.B)
      val port = new PortMem(core, a => mem.getOrElse(a, BigInt(0)), (a, d) => mem(a) = d)
      var wd = 0
      while (core.io.status.running.peek().litToBoolean && wd < 2000) {
        port.cycle(); core.clock.step(1); wd += 1 }
      port.idle()
      utest.assert(wd < 2000)
      out = (port, readBack.map(readReg(core, _)))
    }
    out
  }
  private def words(mem: scala.collection.mutable.Map[BigInt, BigInt], a: Int, n: Int) =
    (0 until n).map(i => mem.getOrElse(BigInt(a + 4 * i), BigInt(0)))
  private def seeded(a: Int, n: Int) =
    scala.collection.mutable.Map((0 until n).map(i => BigInt(a + 4 * i) -> BigInt(7)): _*)

  val tests = Tests {
    utest.test("a_line_of_stores_is_one_burst_the_cache_keeps") {
      val mem = seeded(0x100, 4)
      val (p, r) = run(0x100, Seq(Opcodes.LW(11, 9, 0), Opcodes.SW(0, 9, 10),
        Opcodes.LW(12, 9, 0)), mem, readBack = Seq(11, 12))
      println(s"  writes ${p.writes} (bursts ${p.wrBursts}), reads ${p.reads}, r11/r12 $r")
      utest.assert(words(mem, 0x100, 4) == (40 to 43).map(BigInt(_)))
      utest.assert(p.writes == 1 && p.wrBursts == 1 && p.reads == 1)
      utest.assert(r == Seq(BigInt(7), BigInt(40)))
    }
    utest.test("a_run_stops_at_the_line_end") {
      val mem = seeded(0x104, 4)
      val (p, r) = run(0x104, Seq(Opcodes.LW(11, 9, 0), Opcodes.SW(0, 9, 10),
        Opcodes.LW(12, 9, 0)), mem, readBack = Seq(12))
      println(s"  writes ${p.writes} (bursts ${p.wrBursts}), reads ${p.reads}")
      utest.assert(words(mem, 0x104, 4) == (40 to 43).map(BigInt(_)))
      utest.assert(p.writes == 3 && p.wrBursts == 1 && p.reads == 2 && r == Seq(BigInt(40)))
    }
    utest.test("stores_to_one_word_keep_lane_order") {
      val mem = seeded(0x200, 1)
      val (p, _) = run(0x200, Seq(Opcodes.SW(0, 1, 10), Opcodes.LW(12, 1, 0), Opcodes.SW(4, 1, 12)),
        mem)
      utest.assert(p.writes == 8 && words(mem, 0x200, 2) == Seq(BigInt(43), BigInt(43)))
    }
    utest.test("a_helper_lane_splits_the_run") {
      val mem = seeded(0x300, 4)
      val (p, _) = run(0x300, Seq(Opcodes.SW(0, 9, 10)), mem,
        helpers = Seq(false, false, true, false))
      utest.assert(words(mem, 0x300, 4) == Seq(40, 41, 7, 43).map(BigInt(_)))
      utest.assert(p.writes == 2 && p.wrBursts == 1)
    }
    utest.test("a_second_access_waits_in_the_unit") {
      // Six loads of one cached word, each into its own register: the next issues while the last
      // is in the unit; a dependent ADD still waits for its load.
      val mem = seeded(0x500, 1)
      val loads = (11 to 16).map(rd => Opcodes.LW(rd, 1, 0))
      val (p, r) = run(0x500, loads :+ Opcodes.ADD(17, 16, 11), mem, readBack = Seq(17))
      println(s"  reads ${p.reads}, r17 $r")
      utest.assert(r == Seq(BigInt(14)) && p.reads == 1)
    }
    utest.test("amo_after_a_burst_reads_the_stored_words") {
      val mem = seeded(0x400, 4)
      val (p, r) = run(0x400, Seq(Opcodes.SW(0, 9, 10), Opcodes.AMOADD_W(11, 9, 10),
        Opcodes.LW(12, 9, 0)), mem, readBack = Seq(11, 12))
      utest.assert(words(mem, 0x400, 4) == (80 to 86 by 2).map(BigInt(_)))
      utest.assert(r == Seq(BigInt(40), BigInt(80)) && p.wrBursts == 1)
    }
  }
}
