// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package borg

import chisel3._
import chisel3.simulator.SharedSim._
import utest._
import BorgCoreTestHelpers._

/** The pipeline (docs/B9_pipeline.md, steps 1 and 2): an instruction issues every cycle unless it
  * reads a register an instruction in flight writes, or its slot waits for a unit. */
object BorgPipelineTests extends TestSuite {

  private val piped   = BorgConfig.Test
  // Both FMA depths: the stage constants, and with them the issue timing, follow fmaStages.
  private val depths  = Seq(piped, piped.copy(fmaStages = 3))
  // And one slot (Wafer's fetch) beside several (read ahead).
  private val shapes  = depths.flatMap(c => Seq(c, c.copy(quadSlots = 1)))
  // Several slots: a program's first word issues from its register, a cycle after it arrives.
  private def start(cfg: BorgConfig): Int = if (cfg.quadSlots > 1) 1 else 0
  private def label(cfg: BorgConfig): String = s"FMA ${cfg.fmaStages}, ${cfg.quadSlots} slots"

  /** (cycles from start until the core stops, the registers in `readBack`) */
  private def run(cfg: BorgConfig, operands: Seq[(Int, BigInt)], prog: Seq[BigInt],
                  readBack: Seq[Int], quad: Boolean = false): (Int, Seq[BigInt]) = {
    var result = (0, Seq.empty[BigInt])
    simulate(new BorgCore(cfg)) { core =>
      idleInputs(core)
      if (quad) pokeQuad(core)
      resetCore(core)
      operands.foreach { case (i, b) => writeReg(core, i, b) }
      (prog :+ BigInt(0)).zipWithIndex.foreach {
        case (instr, slot) => writeImem(core, slot, instr) }
      core.io.control.start.poke(true.B)
      core.clock.step(1)
      core.io.control.start.poke(false.B)
      var cycles = 0
      while (core.io.status.running.peek().litToBoolean && cycles < 2000) {
        core.clock.step(1); cycles += 1 }
      result = (cycles, readBack.map(readReg(core, _)))
    }
    result
  }

  private def check(name: String, operands: Seq[(Int, BigInt)], prog: Seq[BigInt],
                    readBack: Seq[Int], cfg: BorgConfig = piped): (Int, Seq[BigInt]) = {
    val (cycles, r) = run(cfg, operands, prog, readBack)
    println(f"  $name%-34s cycles $cycles, ${r.map(b => f"0x$b%x").mkString(",")}")
    (cycles, r)
  }

  private def withMem(cfg: BorgConfig, prog: Seq[BigInt], readBack: Seq[Int],
                      mem: scala.collection.mutable.Map[BigInt, BigInt]): Seq[BigInt] = {
    var result = Seq.empty[BigInt]
    simulate(new BorgCore(cfg)) { core =>
      idleInputs(core)
      resetCore(core)
      (prog :+ BigInt(0)).zipWithIndex.foreach {
        case (instr, slot) => writeImem(core, slot, instr) }
      startAndWaitWithMem(core, mem)
      result = readBack.map(readReg(core, _))
    }
    result
  }

  private val ints = Seq(1 -> BigInt(5), 2 -> BigInt(3))

  val tests = Tests {
    utest.test("independent_instructions_issue_every_cycle") {
      val prog = (3 to 10).map(rd => Opcodes.ADD(rd, 1, 2))
      for (cfg <- shapes) {
        val (cp, r) = check(s"8 independent IADDs, ${label(cfg)}", ints, prog, 3 to 10, cfg)
        utest.assert(r.forall(_ == 8))
        // One instruction per cycle, then the last one's way to write-back.
        utest.assert(cp == start(cfg) + prog.length + cfg.cBusyLoad)
      }
    }

    utest.test("dependent_instruction_issues_at_write_back") {
      val prog = (3 to 10).map(rd => Opcodes.ADD(rd, rd - 1, 2))
      for (cfg <- shapes) {
        val (cp, r) =
          check(s"8 chained IADDs, ${label(cfg)}", Seq(2 -> BigInt(3)), prog, Seq(10), cfg)
        utest.assert(r == Seq(BigInt(27)))   // r3 = r2 + r2, then + r2 per step
        // Each IADD issues while the one it reads is in write-back.
        utest.assert(cp == start(cfg) + prog.length * cfg.cBusyLoad + 1)
      }
    }

    utest.test("immediate_is_no_hazard") {
      // Each ADDI's immediate (the rs2 field) equals the rd of the IADD before it.
      val prog =
        (3 to 9 by 2).flatMap(rd => Seq(Opcodes.ADD(rd, 1, 2), Opcodes.ADDI(rd + 1, 1, rd)))
      for (cfg <- shapes) {
        val (cp, r) = check(s"IADD, ADDI imm = rd, ${label(cfg)}", ints, prog, 3 to 10, cfg)
        utest.assert(r == (3 to 10).map(rd => BigInt(if (rd % 2 == 1) 8 else 4 + rd)))
        utest.assert(cp == start(cfg) + prog.length + cfg.cBusyLoad)
      }
    }

    utest.test("branch_redirects_the_fetch") {
      // r5 counts the iterations of a loop over r1 = 5 .. 1.
      val minusOne = (BigInt(1) << 32) - 1
      val prog = Seq(
        Opcodes.ADD(5, 5, 6),   // r5 += 1
        Opcodes.ADD(1, 1, 2),   // r1 -= 1
        Instructions.BRNZ(1, -2))
      val (_, r) = check("loop of 5",
          Seq(1 -> BigInt(5), 2 -> minusOne, 5 -> BigInt(0), 6 -> BigInt(1)), prog, Seq(1, 5))
      utest.assert(r == Seq(BigInt(0), BigInt(5)))
    }

    utest.test("write_after_write_keeps_program_order") {
      // An FP result and an integer one to the same register, both orders.
      val prog = Seq(Opcodes.FADD_S(3, 7, 7), Opcodes.ADD(3, 1, 2),
                     Opcodes.ADD(4, 1, 2), Opcodes.FADD_S(4, 7, 7))
      val (_, r) = check("FADD/IADD to one register",
                         ints :+ (7 -> floatToBits(1.0f)), prog, Seq(3, 4))
      utest.assert(r == Seq(BigInt(8), floatToBits(2.0f)))
    }

    utest.test("taken_branch_right_after_an_independent_instruction") {
      val prog = Seq(Opcodes.ADDI(3, 0, 7), Opcodes.BEQ(8, 0, 0), Opcodes.ADDI(4, 0, 99),
                     Opcodes.ADDI(5, 0, 5))
      val (_, r) = check("ADDI, taken BEQ", Seq(4 -> BigInt(0), 5 -> BigInt(0)), prog, Seq(3, 4, 5))
      utest.assert(r == Seq(BigInt(7), BigInt(0), BigInt(5)))
    }

    utest.test("load_feeds_the_next_instruction") {
      val prog = Seq(Opcodes.ADDI(1, 0, 0x100), Opcodes.LW(2, 1, 0), Opcodes.ADD(3, 2, 2),
                     Opcodes.SW(4, 1, 3), Opcodes.ADDI(5, 0, 1))
      val mem = scala.collection.mutable.Map(BigInt(0x100) -> BigInt(21))
      val r = withMem(piped, prog, Seq(2, 3, 5), mem)
      println(s"  LW, dependent IADD, SW: $r, ${mem.get(0x104)}")
      utest.assert(r == Seq(BigInt(21), BigInt(42), BigInt(1)) &&
                   mem.get(0x104) == Some(BigInt(42)))
    }

    utest.test("unit_result_waits_for_write_back") {
      // FEXP2 issues right behind IADDs still in flight; its result needs a free write-back cycle.
      val prog = Seq(Opcodes.ADD(3, 1, 2), Opcodes.ADD(4, 1, 2), Opcodes.ADD(5, 1, 2),
                     Opcodes.FEXP2(7, 9), Opcodes.ADD(6, 1, 2))
      val (_, r) = check("IADDs, FEXP2, IADD", ints :+ (9 -> floatToBits(3.0f)), prog, 3 to 7)
      utest.assert(r == Seq.fill(4)(BigInt(8)) :+ floatToBits(8.0f))
    }

    utest.test("independent_instructions_run_past_a_unit") {
      val ops = ints :+ (9 -> floatToBits(3.0f))
      for (cfg <- shapes) {
        val (alone, _) = run(cfg, ops, Seq(Opcodes.FEXP2(7, 9)), Seq(7))
        val prog = Opcodes.FEXP2(7, 9) +: (3 to 6).map(Opcodes.ADD(_, 1, 2))
        val (c, r) = run(cfg, ops, prog, 3 to 7)
        println(s"  FEXP2 alone $alone cycles, with 4 IADDs behind it $c, ${label(cfg)}")
        // The IADDs' write-backs hold FEXP2's a cycle; with the fourth FMA stage they end a
        // stage later, two.
        utest.assert(r == Seq.fill(4)(BigInt(8)) :+ floatToBits(8.0f) &&
                     c <= alone + cfg.fmaStages - 2)
      }
    }

    utest.test("unit_destination_orders_reads_and_writes") {
      // RAW on r7, WAW on r10, WAR on r9: the unit reads its operand before the ADDI writes it.
      val prog = Seq(Opcodes.FEXP2(7, 9), Opcodes.FADD_S(8, 7, 7), Opcodes.FEXP2(10, 9),
                     Opcodes.ADDI(10, 0, 5), Opcodes.ADDI(9, 0, 0))
      for (cfg <- Seq(piped, piped.copy(quadSlots = 1))) {
        val (_, r) = run(cfg, Seq(9 -> floatToBits(3.0f)), prog, Seq(7, 8, 10, 9))
        utest.assert(r == Seq(floatToBits(8.0f), floatToBits(16.0f), BigInt(5), BigInt(0)))
      }
    }

    utest.test("load_destination_written_after_the_load") {
      val prog = Seq(Opcodes.ADDI(1, 0, 0x100), Opcodes.LW(2, 1, 0), Opcodes.ADDI(2, 0, 9),
                     Opcodes.LW(3, 1, 0), Opcodes.ADDI(1, 0, 0), Opcodes.ADD(4, 3, 3))
      val mem = scala.collection.mutable.Map(BigInt(0x100) -> BigInt(21))
      utest.assert(
        withMem(piped, prog, Seq(2, 3, 4), mem) == Seq(BigInt(9), BigInt(21), BigInt(42)))
    }

    utest.test("store_then_load_of_the_same_word") {
      val prog = Seq(Opcodes.ADDI(1, 0, 0x100), Opcodes.ADDI(3, 0, 77), Opcodes.SW(0, 1, 3),
                     Opcodes.LW(4, 1, 0))
      val mem = scala.collection.mutable.Map(BigInt(0x100) -> BigInt(5))
      val r = withMem(piped, prog, Seq(4), mem)
      utest.assert(r == Seq(BigInt(77)) && mem.get(0x100) == Some(BigInt(77)))
    }

    utest.test("expush_leaves_the_instruction_before_it_unmasked") {
      // r5 = 0, 1, 0, 1 across the quad: EXPUSH masks lane 0, the only one readable. r8's ADD is
      // still in flight when EXPUSH changes the mask; r6's issues after it.
      val prog = Seq(Opcodes.FCVT_W_S(5, 30, 1)) ++ (10 to 14).map(Opcodes.FADD_S(_, 7, 7)) ++
        Seq(Opcodes.FADD_S(8, 7, 7), Opcodes.EXPUSH(5), Opcodes.FADD_S(6, 7, 7), Opcodes.EXPOP())
      val ops = Seq(6 -> floatToBits(9.0f), 8 -> floatToBits(9.0f), 7 -> floatToBits(1.0f))
      val (cycles, r) = run(SIMT, ops, prog, Seq(6, 8), quad = true)
      println(s"  lane 0 r6, r8 = ${r.map(b => bitsToFloat(b))}, cycles $cycles")
      utest.assert(r == Seq(floatToBits(9.0f), floatToBits(2.0f)))
    }
  }
}
