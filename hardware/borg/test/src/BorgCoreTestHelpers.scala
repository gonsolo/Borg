// SPDX-FileCopyrightText: © 2025-2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package borg

import chisel3._
import chisel3.simulator.SharedSim._
import utest._

object BorgCoreTestHelpers {

  val config = BorgConfig.Default

  def floatToFp16Bits(f: Float): BigInt = {
    val bits = java.lang.Float.floatToRawIntBits(f)
    val sign = (bits >>> 31) << 15
    var exp = ((bits >>> 23) & 0xff) - 127 + 15
    var sig = (bits >>> 13) & 0x3ff
    if (exp <= 0) { exp = 0; sig = 0 }
    else if (exp >= 31) { exp = 31; sig = 0x3ff }
    BigInt(sign | (exp << 10) | sig)
  }

  def fp16BitsToFloat(b: BigInt): Float = {
    val bits = b.toInt
    val sign = (bits >>> 15) << 31
    var exp = ((bits >>> 10) & 0x1f)
    var sig = (bits & 0x3ff) << 13
    if (exp == 0) { /* subnormal or zero */ }
    else if (exp == 31) { exp = 255 }
    else { exp = exp - 15 + 127 }
    java.lang.Float.intBitsToFloat(sign | (exp << 23) | sig)
  }

  /** Signed integer -> its two's-complement pattern at the datapath width.
    *
    * The integer ALU is `config.totalBits` wide, so "-5" is 0xFFFB at FP16
    * and 0xFFFFFFFB at FP32 -- a literal 0xFFFB in an FP32 build is simply
    * +65531, which is why i2f_int16 read back 65531.0 instead of -5.0 when
    * the default moved.
    */
  def intBits(v: Int): BigInt = BigInt(v) & ((BigInt(1) << config.totalBits) - 1)

  /** Mask for reading a raw integer result back at the datapath width. */
  val intMask: BigInt = (BigInt(1) << config.totalBits) - 1

  /** Float -> the datapath's own bit pattern, `config.totalBits` wide.
    *
    * BorgCore's register file and regReadData are both
    * cfg.totalBits wide, so at FP32 a 16-bit FP16 pattern is simply a
    * different (tiny, denormal) number -- not a narrower version of the same
    * one. These tests fed FP16 patterns and compared decoded FP16, which is
    * why ~24 of them failed the moment BorgConfig.Default became FP32.
    *
    * The FP16 primitives above are kept and still used directly by
    * FrcpPrecisionTests, whose subject really is the FP16 rcpLut.
    */
  def floatToBits(f: Float): BigInt = config.fp match {
    case FloatConfig.FP32 => BigInt(java.lang.Float.floatToRawIntBits(f) & 0xffffffffL)
    case _                => floatToFp16Bits(f)
  }

  /** The inverse, masking to the datapath width itself. */
  def bitsToFloat(b: BigInt): Float = config.fp match {
    case FloatConfig.FP32 => java.lang.Float.intBitsToFloat((b & BigInt(0xffffffffL)).toInt)
    case _                => fp16BitsToFloat(b & BigInt(0xffff))
  }

  /** Perform a write to BorgCore (simulating the edge-detected is_writing pulse). */
  def writeCore(core: BorgCore, addr: Int, data: BigInt): Unit = {
    core.io.bus.address.poke(addr.U)
    core.io.bus.data_in.poke(data.U)
    core.io.bus.is_writing.poke(true.B)
    core.io.bus.is_reading.poke(false.B)
    core.clock.step(1)
    core.io.bus.is_writing.poke(false.B)
    core.clock.step(1)
  }

  /** Read a register from BorgCore via the regReadData output. */
  def readReg(core: BorgCore, regIdx: Int): BigInt = {
    val addr = 0 + regIdx * 4
    core.io.bus.address.poke(addr.U)
    core.io.bus.is_reading.poke(true.B)
    core.io.bus.is_writing.poke(false.B)
    core.clock.step(1)
    val result = core.io.regReadData.peek().litValue
    core.io.bus.is_reading.poke(false.B)
    result
  }

  /** Write a register via MMIO. */
  def writeReg(core: BorgCore, regIdx: Int, bits: BigInt): Unit =
    writeCore(core, 0 + regIdx * 4, bits)

  /** Write an instruction to IMEM. */
  def writeImem(core: BorgCore, slot: Int, instr: BigInt): Unit =
    writeCore(core, 128 + slot * 4, instr)

  def resetCore(core: BorgCore): Unit = {
    core.io.control.reset.poke(true.B)
    core.clock.step(1)
    core.io.control.reset.poke(false.B)
    core.clock.step(1)
  }

  /** Start execution and poll status until idle. */
  def startAndWait(core: BorgCore): Unit = {
    core.io.control.start.poke(true.B)
    core.clock.step(1)
    core.io.control.start.poke(false.B)
    // Poll running output
    var idle = false
    var watchdog = 0
    while (!idle && watchdog < 200) {
      core.clock.step(1)
      val running = core.io.status.running.peek().litToBoolean
      idle = !running
      watchdog += 1
    }
    utest.assert(idle)
  }

  def idleInputs(core: BorgCore): Unit = {
    // Ensure module is properly reset (EphemeralSimulator may not auto-reset)
    core.reset.poke(true.B)
    core.clock.step(1)
    core.reset.poke(false.B)

    core.io.bus.address.poke(0.U)
    core.io.bus.data_in.poke(0.U)
    core.io.bus.is_writing.poke(false.B)
    core.io.bus.is_reading.poke(false.B)
    for (i <- 0 until core.cfg.fragLanes) {
      core.io.iter(i).x.poke(0.U)
      core.io.iter(i).y.poke(0.U)
    }
    core.io.coreTrigger.valid.poke(false.B)
    core.io.coreTrigger.pc.poke(0.U)
    core.io.coreTrigger.isRast.poke(false.B)
    core.io.coreTrigger.isSetup.poke(false.B)
    core.io.uniformPage.poke(0.U)
    core.io.render.poke(false.B)
    core.io.control.uniformWritePage.poke(0.U)
    core.io.control.start.poke(false.B)
    core.io.control.reset.poke(false.B)
    core.io.control.startPC.poke(0.U)
    // ZTEST response and side-effect suppression: idle / no lane suppressed.
    core.io.zTestDone.poke(false.B)
    core.io.laneHelper.foreach(_.poke(false.B))
    core.io.seqBusy.poke(false.B)
    // LOAD/STORE DRAM port -- driven idle so nothing X-propagates for the
    // tests that never execute a memory instruction.
    core.io.gpuMem.data.poke(0.U)
    core.io.gpuMem.ready.poke(false.B)
    core.io.gpuMem.rvalid.poke(false.B)
    core.io.ids.mode.poke(false.B)
    core.io.ids.laneMask.poke(0.U)
    core.io.ids.depth.poke(0.U)
    core.io.ids.r30.foreach(_.poke(0.U))
    core.io.ids.r31.foreach(_.poke(0.U))
    core.io.gpuMem.waccept.poke(false.B)
    core.io.drawMode.poke(false.B)
    core.io.drawSingle.poke(false.B)
    core.io.setupShort.poke(false.B)
    core.io.setupBox.poke(false.B)
    core.io.descWritten.poke(false.B)
    core.io.laneCoverage.foreach(_.poke(0.U))
    val r = core.io.record
    r.outBase.poke(0.U); r.outInterleave.poke(false.B); r.outCorner.poke(0.U); r.attrBase.poke(0.U)
    core.clock.step(1)
  }

  /** A memory on the core's port, as direct_sim's: a request is answered from the cycle after it
    * appears, a read burst's words one a cycle (one word a request without `bursts`), a write's
    * halfword beats pulled with `waccept`. Call `cycle()` once a cycle before the clock steps;
    * `reads` and `writes` count the requests, `bursts` the write bursts of more than one word. */
  class PortMem(core: BorgCore, read: BigInt => BigInt,
                write: (BigInt, BigInt) => Unit = (_, _) => (), bursts: Boolean = true) {
    private var words = Seq.empty[BigInt]
    private var wrAt = BigInt(0); private var beats = Seq.empty[BigInt]; private var left = -1
    var reads = 0; var writes = 0; var wrBursts = 0
    def cycle(): Unit = {
      val g = core.io.gpuMem
      g.ready.poke(false.B); g.rvalid.poke(false.B); g.waccept.poke(false.B)
      if (words.nonEmpty) {
        g.data.poke((words.head & BigInt("ffffffff", 16)).U)
        (if (words.length == 1) g.ready else g.rvalid).poke(true.B)
        words = words.tail
      } else if (left > 0) {
        beats :+= g.wdata.peek().litValue & 0xffff; left -= 1
        if (left > 0) g.waccept.poke(true.B)
      } else if (left == 0) {
        beats.grouped(2).zipWithIndex.foreach { case (h, i) =>
          write(wrAt + 4 * i, h(0) | (h.lift(1).getOrElse(BigInt(0)) << 16)) }
        g.ready.poke(true.B); left = -1
      } else if (g.req.peek().litToBoolean) {
        val a = g.addr.peek().litValue
        val n = if (bursts) g.rlen.peek().litValue.toInt max 1 else 1
        words = (0 until n).map(i => read(a + 4 * i)); reads += 1
      } else if (g.wr.peek().litToBoolean) {
        wrAt = g.addr.peek().litValue; writes += 1
        val n = g.wlen.peek().litValue.toInt max 1
        if (n > 2) wrBursts += 1
        beats = Seq(g.wdata.peek().litValue & 0xffff); left = n - 1
        if (left > 0) g.waccept.poke(true.B)
      }
    }
    def idle(): Unit = { core.io.gpuMem.ready.poke(false.B); core.io.gpuMem.rvalid.poke(false.B)
      core.io.gpuMem.waccept.poke(false.B) }
  }

  /** Run the shader with a model DRAM attached to the core's gpuMem port ([[PortMem]]). `mem` is
    * keyed by byte address and is read/written in place, so a test can seed it, run, and inspect
    * it.
    */
  def startAndWaitWithMem(core: BorgCore,
                          mem: scala.collection.mutable.Map[BigInt, BigInt]): Unit = {
    core.io.control.start.poke(true.B)
    core.clock.step(1)
    core.io.control.start.poke(false.B)
    val port = new PortMem(core, a => mem.getOrElse(a, BigInt(0)), (a, d) => mem(a) = d)
    var idle = false
    var watchdog = 0
    while (!idle && watchdog < 500) {
      port.cycle()
      core.clock.step(1)
      idle = !core.io.status.running.peek().litToBoolean
      watchdog += 1
    }
    port.idle()
    utest.assert(idle)
  }


    // FP32 datapath plan item 3: the shift amount was hardcoded to 4 bits

    // (shamt = recB_raw(3,0), correct only for a 16-bit width) and is now

    // log2Ceil(w) -- 5 bits at w=32. Shift by 20 is the discriminating value:

    // a still-4-bit shamt truncates 20 to 20 mod 16 = 4, so this fails

    // loudly (1048576 vs the broken 16) if the width fix ever regresses.

    // --- Uniform Buffer Tests (Step 10.6.4.1) ---

    /** Write a uniform entry via MMIO. */

    def writeUniform(core: BorgCore, idx: Int, bits: BigInt): Unit =
      writeCore(core, 432 + idx * 4, bits)

    // --- FRCP via BorgCore (with rcpLut BRAM initialization) ---

    // End-to-end validation of the borgc-compiled cube.c vertex shader: load the

    // EXACT 25-word program borgc emits (BORGC_DUMP_ISA) and confirm it computes a

    // column-major MVP·position + perspective divide, landing screen coords in

    // r0/r1/r2. This catches data-flow bugs that structural checks miss.

    // =========================================================================

    // LOAD / STORE -- the first instructions that touch an address the shader

    // computes itself. Everything else reaches memory only through a

    // fixed-function path (TEX, the uniform bank, the tile-buffer ABI).

    // =========================================================================

    val LS_BASE = 0x1000

    // =========================================================================

    // Control flow -- until BRZ/BRNZ every shader was straight-line, the

    // program counter only ever advancing by one.

    // =========================================================================

    // =========================================================================

    // Execution mask -- divergent control flow for the 2x2 quad.

    //

    // BRZ/BRNZ redirect one shared program counter and so can only express

    // control flow whose condition is uniform. EXPUSH/EXELSE/EXPOP express the

    // other case by predication: both arms run, masked lanes write nothing.

    //

    // These need genuinely different per-lane values, which the MMIO register

    // path cannot produce (the bus is broadcast to every lane). They come from

    // the only real source of per-lane difference: the pixel coordinate

    // pseudo-register r30, fanned out per lane by the iterator -- which is

    // where divergence comes from in a real shader too.

    // =========================================================================

    val SIMT = BorgConfig.Default

    /** Give each lane of the quad its own pixel coordinate. */

    def pokeQuad(core: BorgCore): Unit =
      for ((x, y, i) <- Seq((0, 0, 0), (1, 0, 1), (0, 1, 2), (1, 1, 3))) {
        core.io.iter(i).x.poke(x.U)
        core.io.iter(i).y.poke(y.U)
      }

    /** Only lane 0's registers are readable (regReadData), so tests below check lane 0
      * and infer the others from the masked/unmasked contrast. */

}
