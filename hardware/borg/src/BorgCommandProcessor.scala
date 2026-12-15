// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package borg

import chisel3._
import chisel3.util._

/** A register access of the command processor's, on its way to the register bus. */
class CpRegAccess extends Bundle {
  val addr  = UInt(10.W)
  val data  = UInt(32.W)
  val write = Bool()
}

/** The register bus as Borg decodes it, for the CP's own registers. */
class CpHostIO extends Bundle {
  val write = Input(Bool())
  val read  = Input(Bool())
  val addr  = Input(UInt(10.W))
  val data  = Input(UInt(32.W))
  val raddr = Input(UInt(10.W))     // the address a read answers this cycle
  val hit   = Output(Bool())
  val rdata = Output(UInt(32.W))
}

class BorgCommandProcessorIO extends Bundle {
  val host    = new CpHostIO
  val reg     = Decoupled(new CpRegAccess)
  val regData = Input(UInt(32.W))   // a read's answer, the cycle after it fires
  val mem     = new GpuMemIO
  val idle    = Input(Bool())       // nothing runs; registered
  val passDone    = Input(Bool())   // SEQ_TRIGGER's sticky done
  val computeDone = Input(Bool())   // COMPUTE_CTRL's
  val copy     = Valid(UInt(GpuMemIO.AddrBits.W))
  val copyBusy = Input(Bool())
  val flush   = Output(Bool())      // the core's caches forget
  val irq     = Output(Bool())
}

object CpOp {
  val Nop = 0; val Regs = 1; val Call = 2; val Ret = 3; val Jump = 4; val RunPass = 5
  val RunCompute = 6; val CopyList = 7; val MemToRegs = 8; val WriteMem = 9; val WaitMem = 10
  val Barrier = 11; val Fence = 12
}

object CpState extends ChiselEnum {
  val sHeader, sArgs, sExec, sSkip, sRegsOff, sRegsVal, sReg, sRegRd, sMemRd, sMemRdGo, sMemWr,
    sMemWrGo, sSwitch, sWin1, sWin2, sWin3, sWin4, sWinWait, sPassEnd, sComp1, sComp2, sComp3,
    sCompWait, sCopyWait, sM2r, sM2rW, sWm1, sWm2, sWm3, sFence, sWaitTest, sBackoff, sDone,
    sError = Value
}

/** Walks the command ring and the streams it calls (docs/B17_command_processor.md): one command
  * at a time, each once the one before it is done and the GPU is idle.
  */
class BorgCommandProcessor(hasCompute: Boolean = true, enabled: Boolean = true) extends Module {
  val io = IO(new BorgCommandProcessorIO)

  private val Depth = 4      // called levels below the ring
  private val Fifo  = 8
  private def R(off: UInt) = off(9, 0)

  // Registers.
  private val base, end, tail, fenceAddr = RegInit(0.U(32.W))
  private val head = RegInit(0.U(32.W))
  private val irqSt = RegInit(0.U(2.W))
  private val irqSet, irqClr = WireDefault(0.U(2.W))
  private val irqMask = RegInit(0.U(2.W))
  private val err = RegInit(0.U(4.W))
  private val ts = RegInit(0.U(64.W))
  private val tsHi = RegInit(0.U(32.W))
  private val tsLo = RegInit(0.U(32.W))
  ts := ts + 1.U

  // The streams: the ring's read pointer, the called stream's, and the callers'.
  private val level = RegInit(0.U(3.W))
  private val rptr  = RegInit(0.U(32.W))
  private val cptr, cleft = RegInit(0.U(32.W))
  private val stack = Reg(Vec(Depth - 1, Vec(2, UInt(32.W))))
  private def wrap(p: UInt): UInt = Mux(p + 4.U === end, base, p + 4.U)

  // The fetcher: bursts of the current stream into the buffer.
  private val q = Module(new Queue(UInt(32.W), Fifo, hasFlush = true))
  q.io.flush.get := false.B
  private val fptr, fleft = RegInit(0.U(32.W))
  private val inflight = RegInit(false.B)
  private val fn = Reg(UInt(4.W))

  import CpState._
  private val state = RegInit(sHeader)
  private val after = Reg(CpState())
  private val op    = Reg(UInt(8.W))
  private val flags = Reg(UInt(3.W))       // header bits 10:8; the rest are reserved
  private val left  = Reg(UInt(16.W))    // payload words not yet taken
  private val args  = Reg(Vec(4, UInt(32.W)))
  private val nargs = Reg(UInt(3.W))
  private val rq    = Reg(new CpRegAccess)
  private val rd    = Reg(UInt(32.W))
  private val v     = Reg(Vec(2, UInt(32.W)))
  private val maddr = Reg(UInt(32.W))
  private val wide  = Reg(Bool())
  private val beat  = Reg(UInt(2.W))
  private val k     = Reg(UInt(16.W))
  private val settle = RegInit(0.U(5.W))
  private val wx, wy = Reg(UInt(16.W))
  private val mode  = Reg(UInt(2.W))
  private val pop   = Reg(Bool())          // a stream switch returns (else calls or jumps)

  private def popWord(): Unit = {
    q.io.deq.ready := true.B
    when(level === 0.U) { rptr := wrap(rptr) }
      .otherwise { cptr := cptr + 4.U; cleft := cleft - 1.U }
  }
  private def regAccess(a: UInt, d: UInt, wr: Bool, next: CpState.Type): Unit = {
    rq.addr := R(a); rq.data := d; rq.write := wr; after := next; state := sReg
  }
  private def memRead(a: UInt, next: CpState.Type): Unit = {
    maddr := a; after := next; state := sMemRd
  }
  private def memWrite(a: UInt, w64: Bool, next: CpState.Type): Unit = {
    maddr := a; wide := w64; beat := 0.U; after := next; state := sMemWr
  }
  private def fail(code: Int): Unit = { err := code.U; irqSet := 2.U; state := sError }

  q.io.deq.ready := false.B
  io.copy.valid := false.B
  io.copy.bits  := args(0)
  io.flush := false.B
  when(settle =/= 0.U) { settle := settle - 1.U }

  // Fetch: only while the GPU is idle, never past CP_TAIL or the stream's end, a burst within
  // an aligned 32-byte block and the buffer's room.
  private val ringLeft = Mux(tail >= fptr, tail(31, 2) - fptr(31, 2), end(31, 2) - fptr(31, 2))
  private val avail = Mux(level === 0.U, ringLeft, fleft)
  private val room  = Fifo.U - q.io.count
  private val toBlk = 8.U - fptr(4, 2)
  private def min(a: UInt, b: UInt): UInt = Mux(a < b, a, b)
  private val n = Seq(min(avail, 8.U), toBlk, room).reduce(min)
  private val memState = state === sMemRd || state === sMemRdGo || state === sMemWr ||
    state === sMemWrGo || state === sSwitch
  private val fetchGo = !inflight && n =/= 0.U && io.idle && !memState && state =/= sError
  when(fetchGo) { inflight := true.B; fn := n(3, 0) }
  private val word = inflight && (io.mem.rvalid || io.mem.ready)
  q.io.enq.valid := word
  q.io.enq.bits  := io.mem.data
  when(word) {
    when(level === 0.U) { fptr := wrap(fptr) }
      .otherwise { fptr := fptr + 4.U; fleft := fleft - 1.U }
  }
  when(inflight && io.mem.ready) { inflight := false.B }

  // The port: the fetcher's burst, or a command's word.
  private val rdGo = state === sMemRdGo
  private val wrGo = state === sMemWrGo
  io.mem.req   := inflight || rdGo
  io.mem.addr  := Mux(inflight, fptr, maddr)
  io.mem.rlen  := Mux(inflight, fn, 1.U)
  io.mem.wr    := wrGo
  io.mem.wlen  := Mux(wide, 4.U, 2.U)
  io.mem.wdata := Mux(beat(0), v(beat(1))(31, 16), v(beat(1))(15, 0))

  io.reg.valid := state === sReg
  io.reg.bits  := rq

  private val hdr = q.io.deq.bits
  private val ready = io.idle && settle === 0.U
  private val tw = args(1)(15, 0); private val th = args(1)(31, 16)
  private val x0 = args(2)(15, 0); private val y0 = args(2)(31, 16)
  private val x1 = args(3)(15, 0); private val y1 = args(3)(31, 16)

  switch(state) {
    is(sHeader) {
      when(level === 0.U) { head := rptr }
      when(level =/= 0.U && cleft === 0.U) {
        pop := true.B; state := sSwitch
      }.elsewhen(q.io.deq.valid && ready && (level =/= 0.U || rptr =/= tail)) {
        popWord()
        op := hdr(7, 0); flags := hdr(10, 8); left := hdr(31, 16); nargs := 0.U
        when(level =/= 0.U && hdr(31, 16) >= cleft) { fail(3) }
          .otherwise { state := sArgs }
      }
    }
    is(sArgs) {
      // A REGS command's pairs stream; every other command takes up to four payload words.
      when(left === 0.U || (op === CpOp.Regs.U && nargs === 1.U)) {
        state := sExec
      }.elsewhen(q.io.deq.valid) {
        popWord()
        when(nargs < 4.U) { args(nargs) := hdr; nargs := nargs + 1.U }
        left := left - 1.U
      }
    }
    is(sSkip) {
      when(left === 0.U) { state := sDone }.elsewhen(q.io.deq.valid) {
        popWord(); left := left - 1.U }
    }
    is(sExec) {
      val a = args(0)
      switch(op) {
        is(CpOp.Nop.U)  { state := sDone }
        is(CpOp.Regs.U) { k := a(15, 0); state := Mux(nargs === 0.U, sDone, sRegsOff) }
        is(CpOp.Call.U) {
          when(level === Depth.U) { fail(2) }.otherwise { pop := false.B; state := sSwitch }
        }
        is(CpOp.Ret.U)  {
          when(level === 0.U) { fail(2) }.otherwise { pop := true.B; state := sSwitch } }
        is(CpOp.Jump.U) {
          when(level === 0.U) { fail(2) }.otherwise { pop := false.B; state := sSwitch } }
        is(CpOp.RunPass.U) {
          wx := x0; wy := y0
          val many = x1 - x0 > tw || y1 - y0 > th
          mode := Mux(many, 1.U, 0.U)
          val empty = x1 <= x0 || y1 <= y0
          regAccess(BorgGpuRegs.render_list_offset, a, true.B, Mux(empty, sPassEnd, sWin1))
        }
        is(CpOp.RunCompute.U) {
          if (!hasCompute) fail(5)
          else {
            k := 0.U
            when(flags(0)) { memRead(a, sComp1) }.otherwise { state := sComp3 }
          }
        }
        is(CpOp.CopyList.U) { io.copy.valid := true.B; state := sCopyWait }
        is(CpOp.MemToRegs.U) { state := sM2r }
        is(CpOp.WriteMem.U) {
          when(flags(1, 0) === 3.U || (flags(1, 0) === 1.U && flags(2))) { fail(4) }
            .otherwise {
              v(0) := Mux(flags(1, 0) === 1.U, ts(31, 0), args(1)); v(1) := ts(63, 32)
              when(flags(1, 0) === 2.U) { regAccess(args(1), 0.U, false.B, sWm1) }
                .otherwise { state := sWm2 }
            }
        }
        is(CpOp.WaitMem.U) { memRead(a, sWaitTest) }
        is(CpOp.Barrier.U) { io.flush := true.B; state := sDone }
        is(CpOp.Fence.U)   { v(0) := a; memWrite(fenceAddr, false.B, sFence) }
      }
      when(op > CpOp.Fence.U) { fail(1) }
    }
    is(sRegsOff) {
      when(k === 0.U) { state := sSkip }.elsewhen(q.io.deq.valid && left =/= 0.U) {
        popWord(); rq.addr := R(hdr); rq.write := true.B; left := left - 1.U; state := sRegsVal
      }.elsewhen(left === 0.U) { state := sSkip }
    }
    is(sRegsVal) {
      when(q.io.deq.valid && left =/= 0.U) {
        popWord(); rq.data := hdr; left := left - 1.U; k := k - 1.U
        after := sRegsOff; state := sReg
      }.elsewhen(left === 0.U) { state := sSkip }
    }
    is(sReg) {
      when(io.reg.fire) { state := Mux(rq.write, after, sRegRd) }
    }
    is(sRegRd) { rd := io.regData; state := after }
    is(sMemRd) { when(io.idle && !inflight && !fetchGo) { state := sMemRdGo } }
    is(sMemRdGo) { when(io.mem.ready) { rd := io.mem.data; state := after } }
    is(sMemWr) { when(io.idle && !inflight && !fetchGo) { state := sMemWrGo } }
    is(sMemWrGo) {
      when(io.mem.waccept) { beat := beat + 1.U }
      when(io.mem.ready) { state := after }
    }
    is(sSwitch) {
      // Wait for a burst in flight, drop what was read ahead, then fetch the new stream.
      when(!inflight) {
        q.io.flush.get := true.B
        val lv = WireDefault(level)
        val p = WireDefault(cptr); val l = WireDefault(cleft)
        when(pop) {
          lv := level - 1.U
          val top = stack((level - 2.U)(1, 0))
          when(level > 1.U) { p := top(0); l := top(1) }
        }.elsewhen(op === CpOp.Call.U) {
          lv := level + 1.U
          when(level =/= 0.U) { stack((level - 1.U)(1, 0)) := VecInit(cptr, cleft) }
          p := args(0); l := args(1)
        }.otherwise { p := args(0); l := args(1) }
        level := lv; cptr := p; cleft := l
        fptr := Mux(lv === 0.U, rptr, p); fleft := l
        state := sHeader
      }
    }
    // RUN_PASS: per window its size, rows and box mode, origin, then the trigger.
    is(sWin1) {
      regAccess(BorgGpuRegs.seq_tiles_per_row_offset, min(tw, x1 - wx), true.B, sWin2) }
    is(sWin2) {
      regAccess(BorgGpuRegs.seq_tile_rows_offset, min(th, y1 - wy) | mode << 12, true.B, sWin3)
      mode := Mux(mode =/= 0.U, 2.U, 0.U)
    }
    is(sWin3) { regAccess(BorgGpuRegs.fb_origin_offset, Cat(wy, wx), true.B, sWin4) }
    is(sWin4) { regAccess(BorgGpuRegs.seq_trigger_offset, 1.U, true.B, sWinWait) }
    is(sWinWait) {
      when(io.passDone) {
        val nx = wx + tw
        when(nx < x1) { wx := nx; state := sWin1 }.otherwise {
          wx := x0; wy := wy + th
          state := Mux(wy + th < y1, sWin1, sPassEnd)
        }
      }
    }
    is(sPassEnd) {
      when(io.idle) { regAccess(BorgGpuRegs.render_list_offset, 0.U, true.B, sSkip) } }
    // RUN_COMPUTE: an indirect one's x, y, z, then the start.
    is(sComp1) {
      when(k =/= 2.U) { v(k(0)) := rd }
      when(k === 2.U) {
        val zero = v(0) === 0.U || v(1) === 0.U || rd === 0.U
        when(zero) { state := sSkip }.otherwise {
          regAccess(BorgGpuRegs.compute_groups_xy_offset, Cat(v(1)(15, 0), v(0)(15, 0)), true.B,
            sComp2)
        }
      }.otherwise { k := k + 1.U; memRead(args(0) + ((k + 1.U) << 2), sComp1) }
    }
    is(sComp2) { regAccess(BorgGpuRegs.compute_groups_z_offset, rd, true.B, sComp3) }
    is(sComp3) { regAccess(BorgGpuRegs.compute_ctrl_offset, 1.U, true.B, sCompWait) }
    is(sCompWait) { when(io.computeDone && io.idle) { state := sSkip } }
    is(sCopyWait) { when(!io.copyBusy) { state := sSkip } }
    // MEM_TO_REGS: a word at a time.
    is(sM2r) {
      when(args(2) === 0.U) { state := sSkip }.otherwise { memRead(args(0), sM2rW) } }
    is(sM2rW) {
      args(0) := args(0) + 4.U; args(2) := args(2) - 1.U
      regAccess(args(1), rd, true.B, sM2r)
      args(1) := args(1) + 4.U
    }
    // WRITE_MEM: the register's value, then with ADD the word in memory, then the write.
    is(sWm1) { v(0) := rd; state := sWm2 }
    is(sWm2) {
      when(flags(2)) { memRead(args(0), sWm3) }
        .otherwise { memWrite(args(0), flags(1, 0) === 1.U, sSkip) }
    }
    is(sWm3) { v(0) := v(0) + rd; memWrite(args(0), false.B, sSkip) }
    is(sFence) { irqSet := 1.U; state := sSkip }
    is(sWaitTest) {
      val w = rd & args(2)
      val diff = (w - args(1)).asSInt
      val ok = MuxLookup(flags(1, 0), false.B)(Seq(0.U -> (w === args(1)),
        1.U -> (w =/= args(1)), 2.U -> (diff >= 0.S), 3.U -> (diff < 0.S)))
      when(ok) { state := sSkip }.otherwise { k := 31.U; state := sBackoff }
    }
    is(sBackoff) {
      k := k - 1.U
      when(k === 0.U) { memRead(args(0), sWaitTest) }
    }
    is(sDone) { settle := 3.U; state := sHeader }
    is(sError) { }
  }

  // Host side. A CP_BASE write empties the ring and restarts the CP; an error waits for it.
  private def hostWrites(off: UInt) = io.host.write && io.host.addr === off
  when(hostWrites(BorgGpuRegs.cp_end_offset))        { end := io.host.data }
  when(hostWrites(BorgGpuRegs.cp_tail_offset))       { tail := io.host.data }
  when(hostWrites(BorgGpuRegs.cp_fence_addr_offset)) { fenceAddr := io.host.data }
  when(hostWrites(BorgGpuRegs.irq_mask_offset))      { irqMask := io.host.data(1, 0) }
  when(hostWrites(BorgGpuRegs.irq_status_offset)) { irqClr := io.host.data(1, 0) }
  when(hostWrites(BorgGpuRegs.cp_base_offset)) {
    base := io.host.data; tail := io.host.data; rptr := io.host.data; head := io.host.data
    fptr := io.host.data; level := 0.U; err := 0.U; irqClr := 2.U; state := sHeader
    q.io.flush.get := true.B
  }
  irqSt := (irqSt & ~irqClr) | irqSet
  when(io.host.read && io.host.addr === BorgGpuRegs.timestamp_lo_offset) {
    tsLo := ts(31, 0); tsHi := ts(63, 32) }
  private val busy = state =/= sHeader || head =/= tail || settle =/= 0.U
  private val regs = Seq(
    BorgGpuRegs.timestamp_lo_offset -> tsLo, BorgGpuRegs.timestamp_hi_offset -> tsHi,
    BorgGpuRegs.cp_fence_addr_offset -> fenceAddr, BorgGpuRegs.cp_base_offset -> base,
    BorgGpuRegs.cp_end_offset -> end, BorgGpuRegs.cp_head_offset -> head,
    BorgGpuRegs.cp_tail_offset -> tail,
    BorgGpuRegs.irq_status_offset -> Cat(busy, 0.U(19.W), err, 0.U(6.W), irqSt),
    BorgGpuRegs.irq_mask_offset -> irqMask)
  io.host.hit   := regs.map(_._1 === io.host.raddr).reduce(_ || _)
  io.host.rdata := Mux1H(regs.map { case (o, r) => (o === io.host.raddr) -> r.pad(32) })
  io.irq := RegNext((irqSt & irqMask).orR, false.B)
  // Without one: no registers, no requests; the logic above goes unused.
  if (!enabled) {
    io.host.hit := false.B; io.reg.valid := false.B; io.mem.req := false.B; io.mem.wr := false.B
    io.copy.valid := false.B; io.flush := false.B; io.irq := false.B
  }
}
