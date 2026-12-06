// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package borg

import chisel3._
import chisel3.simulator.SharedSim._
import utest._

/** The command processor (docs/B17_command_processor.md) on the whole Borg: rings of passes,
  * dispatches, copies, memory writes and waits, nested streams, and the interrupt. A pass through
  * the CP renders the same pixels as one the host starts register by register. */
object BorgCommandProcessorTests extends TestSuite {
  import BorgDrawTests._
  import BorgSequencerTests.{rawWrite, rawRead}

  /** Commands: a header (opcode, flags, payload words) and the payload. */
  object Cmd {
    def apply(op: Int, flags: Int, p: BigInt*): Seq[BigInt] =
      BigInt(op | (flags << 8) | (p.size << 16)) +: p
    def regs(rs: (UInt, Int)*): Seq[BigInt] =
      apply(CpOp.Regs, 0,
        (BigInt(rs.size) +: rs.flatMap { case (r, v) => Seq(r.litValue, BigInt(v)) }): _*)
    def call(a: Int, s: Seq[BigInt]): Seq[BigInt] = apply(CpOp.Call, 0, a, s.size)
    def jump(a: Int, s: Seq[BigInt]): Seq[BigInt] = apply(CpOp.Jump, 0, a, s.size)
    val ret: Seq[BigInt] = apply(CpOp.Ret, 0)
    def pass(list: Int, tw: Int, th: Int, x0: Int, y0: Int, x1: Int, y1: Int): Seq[BigInt] =
      apply(CpOp.RunPass, 0, list, tw | (th << 16), x0 | (y0 << 16), x1 | (y1 << 16))
    val compute: Seq[BigInt] = apply(CpOp.RunCompute, 0)
    def computeAt(a: Int): Seq[BigInt] = apply(CpOp.RunCompute, 1, a)
    def copy(a: Int): Seq[BigInt] = apply(CpOp.CopyList, 0, a)
    def memToRegs(a: Int, r: UInt, n: Int): Seq[BigInt] = apply(CpOp.MemToRegs, 0, a, r.litValue, n)
    def write(a: Int, v: BigInt): Seq[BigInt] = apply(CpOp.WriteMem, 0, a, v)
    def timestamp(a: Int): Seq[BigInt] = apply(CpOp.WriteMem, 1, a)
    def writeReg(a: Int, r: UInt, add: Boolean): Seq[BigInt] =
      apply(CpOp.WriteMem, 2 | (if (add) 4 else 0), a, r.litValue)
    def waitMem(a: Int, ref: BigInt, mask: BigInt, cmp: Int): Seq[BigInt] =
      apply(CpOp.WaitMem, cmp, a, ref, mask)
    val barrier: Seq[BigInt] = apply(CpOp.Barrier, 0)
    def fence(s: Int): Seq[BigInt] = apply(CpOp.Fence, 0, s)
  }
  import Cmd._

  val FenceAddr = 0x3FFF0
  val Busy = BigInt(1) << 31

  /** A ring of `words` words at `base`, on a rig the last draw reset. */
  class Ring(rig: DrawRig, val base: Int = 0x40000, words: Int = 256) {
    private def reg(r: UInt, v: BigInt): Unit = rawWrite(rig.borg, r.litValue.toInt, v)
    def read(r: UInt): BigInt = rawRead(rig.borg, r.litValue.toInt)
    var tail = base
    reg(BorgGpuRegs.cp_base_offset, base)
    reg(BorgGpuRegs.cp_end_offset, base + 4 * words)
    reg(BorgGpuRegs.cp_fence_addr_offset, FenceAddr)
    reg(BorgGpuRegs.irq_mask_offset, 3)
    def put(a: Int, s: Seq[BigInt]): Unit =
      for ((w, i) <- s.zipWithIndex) rig.rom(a + 4 * i) = w
    def submit(cmds: Seq[BigInt]*): Unit = {
      for (w <- cmds.flatten) {
        rig.rom(tail) = w; tail = if (tail + 4 == base + 4 * words) base else tail + 4 }
      rig.syncRom()
      reg(BorgGpuRegs.cp_tail_offset, tail)
    }
    /** Runs until the ring is done or stops; IRQ_STATUS. */
    def run(cycles: Int = 400000): BigInt = {
      var st = read(BorgGpuRegs.irq_status_offset); var n = 0
      while ((st & Busy) != 0 && (st & 2) == 0 && n < cycles) {
        step(64); n += 64; st = read(BorgGpuRegs.irq_status_offset)
      }
      Predef.assert((st & Busy) == 0 || (st & 2) != 0, f"ring still busy, IRQ_STATUS 0x$st%x")
      st
    }
    /** Cycles; the Scala memory rig serves the port itself. */
    def step(n: Int): Unit = for (_ <- 0 until n) { rig.service(); rig.borg.clock.step(1) }
    def head: BigInt = read(BorgGpuRegs.cp_head_offset)
  }

  def pixels(rig: DrawRig): Seq[(Int, Int, Int)] =
    for (y <- 0 until Size; x <- 0 until Size) yield rig.pixel(x, y)

  val tri = Seq(at(0.25, 0.25, 1.0, r = 1), at(8, 0.5, 4.0, g = 1), at(0.5, 8, 2.0))
  val out = 0x30000; val prog = 0x38000; val copyList = 0x3A000; val buf = 0x3B000

  /** BorgComputeTests' flat IDs over 3x2 groups of 5, from DRAM. */
  def computeSetup(ring: Ring): Seq[BigInt] = {
    ring.put(prog, BorgComputeTests.flatIdsProgram :+ BigInt(0))
    def gpr(i: Int) = (BorgGpuRegs.gpr_offset.litValue + 4 * i).U
    regs(BorgGpuRegs.control_offset -> 2, gpr(28) -> out, gpr(10) -> 0, gpr(11) -> 3,
      gpr(12) -> 5, BorgGpuRegs.code_base_offset -> prog, BorgGpuRegs.compute_pc_offset -> 0,
      BorgGpuRegs.compute_groups_xy_offset -> (3 | (2 << 16)),
      BorgGpuRegs.compute_groups_z_offset -> 1,
      BorgGpuRegs.compute_local_offset -> (5 | (1 << 8) | (5 << 16)))
  }
  def checkFlatIds(rig: DrawRig): Unit =
    for (g <- 0 until 6; l <- 0 until 5)
      Predef.assert(rig.read32(out + 4 * (g * 5 + l)) == BorgComputeTests.packed(l, 0, 0),
        s"compute word ${g * 5 + l}: ${rig.read32(out + 4 * (g * 5 + l))}")

  /** A pass, a dispatch, a copy of what the pass rendered and a fence, in one submit. */
  def passComputeCopyFence(rig: DrawRig): Unit = {
    rig.draw(tri); val ref = pixels(rig)
    rig.draw(tri, kick = false)
    val ring = new Ring(rig)
    val tileRow = 64 * rig.pitch
    // The tiled RGBA8 framebuffer into a linear buffer, 8 texels a row.
    ring.put(copyList, Seq[BigInt]((1L << 31) | 8 | 2, (8L << 16) | 8, 1, rig.fbBase,
      tileRow, 0, buf, 32, 0) ++ Seq.fill(8)(BigInt(0)))
    ring.submit(pass(0, 2, 2, 0, 0, 2, 2), computeSetup(ring), compute, copy(copyList), fence(7))
    Predef.assert(!rig.borg.io.user_interrupt.peek().litToBoolean, "interrupt before the run")
    val st = ring.run()
    Predef.assert(pixels(rig) == ref, "the CP's pass differs from the host's")
    checkFlatIds(rig)
    for (y <- 0 until Size; x <- 0 until Size) {
      val (r, g, b) = rig.pixel(x, y); val w = rig.read32(buf + 32 * y + 4 * x)
      Predef.assert((w & 0xFFFFFF) == (r | (g << 8) | (b << 16)), s"copy ($x,$y)")
    }
    Predef.assert(rig.read32(FenceAddr) == 7 && (st & 3) == 1, f"fence, IRQ_STATUS 0x$st%x")
    Predef.assert(ring.head == ring.tail)
    rig.borg.clock.step(2)
    Predef.assert(rig.borg.io.user_interrupt.peek().litToBoolean, "no interrupt")
    rawWrite(rig.borg, BorgGpuRegs.irq_status_offset.litValue.toInt, 1)
    rig.borg.clock.step(2)
    Predef.assert(!rig.borg.io.user_interrupt.peek().litToBoolean, "interrupt not cleared")
    println(s"  pass, dispatch, copy and fence: ${ref.count(_._1 >= 0)} pixels as the host's")
  }

  /** Windows of one tile: four windows, box modes 1 then 2, the same pixels. */
  def windows(rig: DrawRig): Unit = {
    rig.draw(tri); val ref = pixels(rig)
    rig.draw(tri, kick = false)
    val ring = new Ring(rig)
    ring.submit(pass(0, 1, 1, 0, 0, 2, 2), fence(1))
    ring.run()
    Predef.assert(pixels(rig) == ref, "four windows differ from one")
    Predef.assert(rig.read32(FenceAddr) == 1)
  }

  /** Occlusion: WRITE_MEM ADD of OCC_COUNT after each of two passes, as the host counts them. */
  def occlusion(rig: DrawRig): Unit = {
    val t1 = tri; val t2 = Seq(at(8, 8, 1.0), at(2, 8, 1.0), at(8, 1, 1.0))
    val (c1, c2) = (rig.draw(t1), rig.draw(t2))      // the host's passes
    rig.draw(t1 ++ t2, count = 3, kick = false)
    val ring = new Ring(rig)
    val slot = 0x3E000; rig.rom(slot) = 1000
    val occ = BorgGpuRegs.occ_count_offset
    ring.submit(regs(BorgGpuRegs.occ_ctrl_offset -> 3), pass(0, 2, 2, 0, 0, 2, 2),
      writeReg(slot, occ, add = true),
      regs(BorgGpuRegs.occ_ctrl_offset -> 3, BorgGpuRegs.draw_first_vertex_offset -> 3),
      pass(0, 2, 2, 0, 0, 2, 2), writeReg(slot, occ, add = true), writeReg(slot + 4, occ, false),
      fence(2))
    ring.run()
    val got = rig.read32(slot)
    println(s"  occlusion over two passes: $got (expect 1000 + $c1 + $c2)")
    Predef.assert(got == 1000 + c1 + c2 && rig.read32(slot + 4) == c2 && c1 > 0 && c2 > 0)
  }

  /** Indirect dispatches: group counts from memory, the local size by MEM_TO_REGS, and a count
    * of zero, which dispatches nothing. */
  def indirect(rig: DrawRig): Unit = {
    rig.draw(tri, kick = false)
    val ring = new Ring(rig)
    val args = 0x3C000
    ring.put(args, Seq(3, 2, 1, 0, 9, 9, 5 | (1 << 8) | (5 << 16)).map(BigInt(_)))
    ring.submit(computeSetup(ring), regs(BorgGpuRegs.compute_local_offset -> 0),
      memToRegs(args + 24, BorgGpuRegs.compute_local_offset, 1), computeAt(args),
      computeAt(args + 12), fence(3))
    ring.run()
    checkFlatIds(rig)
    Predef.assert(rig.read32(out + 4 * 30) == 0 && rig.read32(FenceAddr) == 3)
  }

  /** A 12-word ring: submits whose commands wrap past its end. */
  def wrapAround(rig: DrawRig): Unit = {
    rig.draw(tri, kick = false)
    val ring = new Ring(rig, words = 12)
    for (k <- 1 to 4) {
      ring.submit(write(out + 8 * k, 100 + k), write(out + 8 * k + 4, 200 + k), fence(k))
      val st = ring.run()
      Predef.assert(rig.read32(out + 8 * k) == 100 + k && rig.read32(out + 8 * k + 4) == 200 + k &&
        rig.read32(FenceAddr) == k && (st & 2) == 0, s"submit $k")
      Predef.assert(ring.head == ring.tail && ring.tail == ring.base + (32 * k) % 48)
    }
  }

  /** CALL four levels deep, RET, JUMP, a stream's end, then a fifth level: an error that stops
    * the CP on the ring's CALL until CP_BASE restarts it. */
  def nesting(rig: DrawRig): Unit = {
    rig.draw(tri, kick = false)
    val ring = new Ring(rig)
    val (a, b, c, d, e) = (0x41000, 0x41100, 0x41200, 0x41300, 0x41400)
    val bad = out + 0x100
    val se = write(out + 12, 4)
    val sd = write(out + 16, 5) ++ barrier ++ Cmd(CpOp.Nop, 0, 1, 2)
    val sc = write(out + 8, 3) ++ call(e, se) ++ ret ++ write(bad, 9)
    val sb = call(c, sc) ++ jump(d, sd) ++ write(bad, 9)
    val sa = write(out, 1) ++ call(b, sb) ++ write(out + 4, 2)
    for ((at, s) <- Seq(a -> sa, b -> sb, c -> sc, d -> sd, e -> se)) ring.put(at, s)
    ring.submit(call(a, sa), fence(1))
    ring.run()
    for (k <- 0 until 5) Predef.assert(rig.read32(out + 4 * k) == k + 1, s"step ${k + 1}")
    Predef.assert(rig.read32(bad) == 0 && rig.read32(FenceAddr) == 1)
    // Five levels: e calls f.
    val f = 0x41500
    ring.put(f, write(bad, 9))
    ring.put(e, call(f, write(bad, 9)))
    val at = ring.tail
    ring.submit(call(a, sa), fence(2))
    val st = ring.run()
    Predef.assert((st & 2) != 0 && ((st >> 8) & 15) == 2 && ring.head == at,
      f"no level error: IRQ_STATUS 0x$st%x, head ${ring.head}%x")
    Predef.assert(rig.read32(bad) == 0 && rig.read32(FenceAddr) == 1)
    rawWrite(rig.borg, BorgGpuRegs.cp_base_offset.litValue.toInt, ring.base)
    ring.tail = ring.base
    ring.submit(Cmd(0x55, 0))
    val st2 = ring.run()
    Predef.assert((st2 >> 8 & 15) == 1, f"no opcode error: 0x$st2%x")
    rawWrite(rig.borg, BorgGpuRegs.cp_base_offset.litValue.toInt, ring.base)
    ring.tail = ring.base
    ring.submit(fence(3))
    Predef.assert((ring.run() & 2) == 0 && rig.read32(FenceAddr) == 3)
  }

  /** WAIT_MEM holds the ring until the host writes the word; timestamps around it. */
  def waitAndTimestamps(rig: DrawRig): Unit = {
    rig.draw(tri, kick = false)
    val ring = new Ring(rig)
    val flag = 0x3D000; val ts = 0x3D100
    rig.rom(flag) = 4
    val waitAt = ring.tail + 4 * timestamp(ts).size
    ring.submit(timestamp(ts), waitMem(flag, 5, 0xFF, 0), waitMem(flag, 5, 0xFF, 2),
      timestamp(ts + 8), write(flag + 4, 1), fence(4))
    ring.step(3000)
    Predef.assert(rig.read32(flag + 4) == 0 && ring.head == waitAt, "WAIT_MEM did not wait")
    rig.rom(flag) = 0x105
    rig.syncRom()
    ring.run()
    val (t0, t1) = (rig.read32(ts), rig.read32(ts + 8))
    println(s"  waited ${t1 - t0} cycles")
    Predef.assert(rig.read32(flag + 4) == 1 && t1 - t0 > 3000 && rig.read32(ts + 4) == 0 &&
      rig.read32(ts + 12) == 0)
    val lo = ring.read(BorgGpuRegs.timestamp_lo_offset)
    Predef.assert(lo > t1 && ring.read(BorgGpuRegs.timestamp_hi_offset) == 0)
  }

  /** A copy list entry, linear on both sides (docs/B16_copy_engine.md). */
  def entry(lbs: Int, src: Int, sp: Int, dst: Int, dp: Int, w: Int, h: Int): Seq[BigInt] =
    Seq[BigInt]((1L << 31) | lbs, (h.toLong << 16) | w, 1, src, sp, 0, dst, dp, 0) ++
      Seq.fill(7)(BigInt(0))

  /** Copy lists between other commands and back to back, with the memory answering bursts as
    * direct_sim does and as the Nexys Video's DDR3 bridge does, after 1 to 13 cycles: wherever a
    * copy starts within the CP's read-ahead, the CP reads only its own words. Then query results
    * as borgvk copied them: one texel a row, pitches of 8 and 16, and a first list that patches
    * the second's widths. */
  def copiesUnderMemoryTiming(rig: DrawRig): Unit = rig.borg match {
    case h: BorgDrawHarness => try for (lat <- Seq(0, 1, 2, 3, 5, 8, 13)) {
      rig.draw(tri, kick = false)
      h.bd.bursts.poke(true.B); h.bd.lat.poke(lat.U)
      val ring = new Ring(rig)
      val n = 12
      def list(j: Int) = 0x42000 + 0x80 * j
      def src(j: Int) = 0x44000 + 0x100 * j
      def dst(j: Int) = 0x48000 + 0x100 * j
      def value(j: Int, i: Int) = lat << 16 | j << 8 | i
      for (j <- 0 until n) {
        ring.put(list(j), entry(2, src(j), 64, dst(j), 64, 16, 1) ++ Seq.fill(16)(BigInt(0)))
        for (i <- 0 until 16) rig.rom(src(j) + 4 * i) = value(j, i)
      }
      // Copies 2 and 3, 5 and 6, 8 and 9 back to back.
      def wrote(j: Int) = j % 3 != 2
      ring.submit((0 until n).map(j => (if (j % 3 == 0) Nil else Seq.fill(j % 4)(BigInt(0))) ++
        copy(list(j)) ++ (if (wrote(j)) write(out + 4 * j, j + 1) else Nil)) :+ fence(9): _*)
      val st = ring.run()
      Predef.assert((st & 2) == 0 && rig.read32(FenceAddr) == 9,
        f"latency $lat: IRQ_STATUS 0x$st%x, head 0x${ring.head}%x")
      for (j <- 0 until n; i <- 0 until 16)
        Predef.assert(rig.read32(dst(j) + 4 * i) == value(j, i) &&
          rig.read32(out + 4 * j) == (if (wrote(j)) j + 1 else 0), s"latency $lat: copy $j")
      // Query results: 32-bit values with availability, stride 8, no partial results.
      val (pool, res, la, lv, q) = (0x4C000, 0x4D000, 0x4E000, 0x4E800, 6)
      for (i <- 0 until q) {
        rig.rom(pool + 16 * i) = 100 * lat + i; rig.rom(pool + 16 * i + 8) = (i + lat) % 2
        rig.rom(res + 8 * i) = 0xEEEE; rig.rom(res + 8 * i + 4) = 0xEEEE
      }
      ring.put(lv, (0 until q).flatMap(i => entry(2, pool + 16 * i, 16, res + 8 * i, 8, 1, 1)) ++
        Seq.fill(16)(BigInt(0)))
      ring.put(la, entry(1, pool + 8, 16, lv + 4, 64, 1, q) ++
        entry(2, pool + 8, 16, res + 4, 8, 1, q) ++ Seq.fill(16)(BigInt(0)))
      ring.submit(copy(la), copy(lv), fence(10))
      val st2 = ring.run()
      Predef.assert((st2 & 2) == 0 && rig.read32(FenceAddr) == 10,
        f"latency $lat: IRQ_STATUS 0x$st2%x after the query copies")
      for (i <- 0 until q) {
        val a = (i + lat) % 2
        Predef.assert(rig.read32(res + 8 * i) == (if (a == 1) 100 * lat + i else 0xEEEE) &&
          rig.read32(res + 8 * i + 4) == a, s"latency $lat: query $i")
      }
      println(s"  latency $lat: ${n + 2} copy lists")
    } finally { h.bd.bursts.poke(false.B); h.bd.lat.poke(0.U) }
    case _ => println("  needs the harness memory")
  }

  /** The CP alone against a Scala memory answering after `lat` cycles, bursts or single words,
    * and units that finish a few cycles after they start. Returns the register writes. */
  def alone(ring: Seq[BigInt], lat: Int, bursts: Boolean,
            mem: scala.collection.mutable.Map[Int, BigInt]): Seq[(Int, BigInt)] = {
    val log = scala.collection.mutable.ArrayBuffer[(Int, BigInt)]()
    simulate(new BorgCommandProcessor) { c =>
      def host(r: UInt, v: BigInt): Unit = {
        c.io.host.write.poke(true.B); c.io.host.addr.poke(r); c.io.host.data.poke(v.U)
        c.clock.step(1); c.io.host.write.poke(false.B)
      }
      c.reset.poke(true.B); c.clock.step(2); c.reset.poke(false.B)
      c.io.idle.poke(true.B); c.io.reg.ready.poke(true.B); c.io.copyBusy.poke(false.B)
      c.io.host.read.poke(false.B); c.io.host.raddr.poke(0.U)
      for ((w, i) <- ring.zipWithIndex) mem(0x1000 + 4 * i) = w
      host(BorgGpuRegs.cp_base_offset, 0x1000); host(BorgGpuRegs.cp_end_offset, 0x1400)
      host(BorgGpuRegs.cp_tail_offset, 0x1000 + 4 * ring.size)
      var wait = -1; var passDone = false; var rd: Option[(Int, Int)] = None; var left = 0
      var addr = 0; var beat = 0; var wbuf = 0L
      for (_ <- 0 until 20000) {
        c.io.passDone.poke(passDone.B); c.io.computeDone.poke(passDone.B)
        c.io.mem.ready.poke(false.B); c.io.mem.rvalid.poke(false.B); c.io.mem.waccept.poke(false.B)
        if (rd.isEmpty && c.io.mem.req.peek().litToBoolean) {
          rd = Some((c.io.mem.addr.peek().litValue.toInt, lat))
          left = if (bursts) math.max(1, c.io.mem.rlen.peek().litValue.toInt) else 1
        }
        if (c.io.mem.wr.peek().litToBoolean) {
          val a = c.io.mem.addr.peek().litValue.toInt; val n = c.io.mem.wlen.peek().litValue.toInt
          val h = c.io.mem.wdata.peek().litValue & 0xFFFF
          val w = a + 2 * beat
          val old = mem.getOrElse(w & ~3, BigInt(0))
          mem(w & ~3) = if ((w & 2) == 0) (old & 0xFFFF0000L) | h else (old & 0xFFFF) | (h << 16)
          beat += 1
          if (beat == n) { c.io.mem.ready.poke(true.B); beat = 0 }
          else c.io.mem.waccept.poke(true.B)
        }
        rd.foreach { case (a, d) =>
          if (d > 0) rd = Some((a, d - 1)) else {
            c.io.mem.data.poke(mem.getOrElse(a, BigInt(0)).U)
            left -= 1
            if (left == 0) { c.io.mem.ready.poke(true.B); rd = None }
            else { c.io.mem.rvalid.poke(true.B); rd = Some((a + 4, 0)) }
          }
        }
        if (c.io.reg.valid.peek().litToBoolean && c.io.reg.bits.write.peek().litToBoolean) {
          val a = c.io.reg.bits.addr.peek().litValue.toInt
          val v = c.io.reg.bits.data.peek().litValue
          log += ((a, v))
          if (a == BorgGpuRegs.seq_trigger_offset.litValue || a ==
              BorgGpuRegs.compute_ctrl_offset.litValue) { passDone = false; wait = 5 }
        }
        if (wait == 0) passDone = true
        if (wait >= 0) wait -= 1
        c.clock.step(1)
      }
    }
    log.toSeq
  }

  /** Per command, as a unit: REGS straddling bursts, RUN_PASS's window writes. */
  def unitCommands(): Unit = for (lat <- Seq(0, 1, 3); bursts <- Seq(false, true)) {
    val mem = scala.collection.mutable.Map[Int, BigInt]()
    val ring = regs((0x10.U, 1), (0x14.U, 2), (0x18.U, 3)) ++ pass(0x777, 1, 1, 0, 0, 2, 2) ++
      write(0x2000, 0xABCD1234L) ++ fence(5)
    val log = alone(ring, lat, bursts, mem)
    val o = (r: UInt) => r.litValue.toInt
    val win = for (y <- 0 until 2; x <- 0 until 2) yield Seq(
      o(BorgGpuRegs.seq_tiles_per_row_offset) -> BigInt(1),
      o(BorgGpuRegs.seq_tile_rows_offset) -> BigInt(1 | ((if (x + y == 0) 1 else 2) << 12)),
      o(BorgGpuRegs.fb_origin_offset) -> BigInt(x | (y << 16)),
      o(BorgGpuRegs.seq_trigger_offset) -> BigInt(1))
    val want = Seq(0x10 -> BigInt(1), 0x14 -> BigInt(2), 0x18 -> BigInt(3),
      o(BorgGpuRegs.render_list_offset) -> BigInt(0x777)) ++ win.flatten ++
      Seq(o(BorgGpuRegs.render_list_offset) -> BigInt(0))
    Predef.assert(log == want, s"latency $lat bursts $bursts: $log")
    Predef.assert(mem.get(0x2000).contains(BigInt(0xABCD1234L)), s"WRITE_MEM ${mem.get(0x2000)}")
  }

  val tests = Tests {
    utest.test("unit_commands") { unitCommands() }
    utest.test("pass_compute_copy_fence") {
      run("CP: pass, dispatch, copy, fence")(passComputeCopyFence) }
    utest.test("windows") { run("CP: four windows")(windows) }
    utest.test("occlusion_add") { run("CP: occlusion over two passes")(occlusion) }
    utest.test("indirect_dispatch") { run("CP: indirect dispatch")(indirect) }
    utest.test("wrap_around") { run("CP: ring wrap")(wrapAround) }
    utest.test("nesting") { run("CP: CALL, RET, JUMP, errors")(nesting) }
    utest.test("wait_and_timestamps") { run("CP: WAIT_MEM, timestamps")(waitAndTimestamps) }
    utest.test("copies_under_memory_timing") {
      run("CP: copies under memory timing")(copiesUnderMemoryTiming) }
  }
}
