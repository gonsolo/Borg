// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package soc

import chisel3._
import chisel3.util._
import borg.GpuMemIO
import hutt.HuttBus

/** The direct simulator's protocol (`simulation/direct/main.cpp`) in hardware: a byte stream from
  * the host drives Borg's register bus and the memory, so borgvk's device path (`BORGVK_HW`) runs
  * on a board as on `direct_sim`. Words are little-endian.
  *
  * {{{
  *   'W' n (off val)*n   register writes      'R' off -> val
  *   'M' off len data    memory write         'm' off len -> data
  *   'F' off len val     memory fill: `val` in every word
  *   'P' off mask val    -> val once (reg & mask) == val, or after 200M cycles
  * 'S' -> 1 'D' -> 2048 words: the 4 KB pages of the 256 MB window Borg wrote since the
  *                                  last 'D', a bit each (page p: word p / 32, bit p % 32), cleared
  * }}}
  */
class GpuWrite extends Bundle {
  val addr = UInt(32.W)
  val wlen = UInt(7.W)   // halfword beats
}

class HostLinkIO(mmioBits: Int) extends Bundle {
  val in   = Flipped(Decoupled(UInt(8.W)))
  val out  = Decoupled(UInt(8.W))
  val outEnd = Output(Bool())   // the byte on `out` ends a reply
  val mmio = new HuttBus(mmioBits)
  val mem  = new GpuMemIO
  val written = Flipped(Valid(new GpuWrite))   // a write of Borg's that completed
}

class HostLink(mmioBits: Int = 10) extends Module {
  val io = IO(new HostLinkIO(mmioBits))

  val (sCmd :: sArgs :: sExec :: sMmio :: sMmioResp :: sSend :: sData :: sBurstGo :: sBurst ::
       sRead :: sDirty :: sDirtyGot :: sFillGo :: sFill :: Nil) = Enum(14)
  val state = RegInit(sCmd)
  val cmd   = Reg(UInt(8.W))
  val args  = Reg(Vec(3, UInt(32.W)))
  val arg   = Reg(UInt(2.W))
  val nargs = Reg(UInt(2.W))
  val nbyte = RegInit(0.U(2.W))
  val word  = Reg(UInt(32.W))
  val count = Reg(UInt(32.W))
  val addr  = Reg(UInt(32.W))
  val base  = Reg(UInt(32.W))
  val tx    = Reg(UInt(32.W))
  val ntx   = Reg(UInt(3.W))
  val after = Reg(UInt(4.W))
  val timer = Reg(UInt(28.W))
  val wlen  = Reg(UInt(7.W))
  val half  = RegInit(false.B)
  val fbytes = Reg(UInt(8.W))

  val q = Module(new Queue(UInt(32.W), 32))

  // The dirty pages: a write marks the pages of its first and last byte, a read-modify-write each.
  val dirty  = SyncReadMem(2048, UInt(32.W))
  val marks  = Module(new Queue(Vec(2, UInt(16.W)), 8))
  val w      = io.written.bits
  marks.io.enq.valid := io.written.valid
  marks.io.enq.bits  := VecInit(w.addr(27, 12), (w.addr + (w.wlen << 1) - 1.U)(27, 12))
  // A write the full queue could not take: the next readout reports every page dirty.
  val lost     = RegInit(false.B)
  val allDirty = RegInit(false.B)
  val mIdle :: mFirst :: mSecondRead :: mSecond :: Nil = Enum(4)
  val m      = RegInit(mIdle)
  val pages  = Reg(Vec(2, UInt(16.W)))
  val ridx   = Reg(UInt(11.W))
  val rdAddr = WireDefault(pages(0)(15, 5))
  val rdData = dirty.read(rdAddr, true.B)
  def bit(p: UInt) = UIntToOH(p(4, 0), 32)
  val oneWord = pages(0)(15, 5) === pages(1)(15, 5)
  // One write port, so the bitmap stays a block RAM.
  val wrEn   = WireDefault(false.B)
  val wrAddr = WireDefault(pages(0)(15, 5))
  val wrData = WireDefault(0.U(32.W))
  when(wrEn) { dirty.write(wrAddr, wrData) }
  // Marks drain while 'D' waits for them: a pass that still writes must not hold it.
  marks.io.deq.ready := m === mIdle && state =/= sDirtyGot
  switch(m) {
    is(mIdle) {
      when(marks.io.deq.fire) {
        pages := marks.io.deq.bits
        rdAddr := marks.io.deq.bits(0)(15, 5)
        m := mFirst
      }
    }
    is(mFirst) {
      wrEn   := true.B
      wrData := rdData | bit(pages(0)) | Mux(oneWord, bit(pages(1)), 0.U)
      m := Mux(oneWord, mIdle, mSecondRead)
    }
    is(mSecondRead) {
      rdAddr := pages(1)(15, 5)
      m := mSecond
    }
    is(mSecond) {
      wrEn   := true.B
      wrAddr := pages(1)(15, 5)
      wrData := rdData | bit(pages(1))
      m := mIdle
    }
  }
  val full = Cat(io.in.bits, word(31, 8))
  def cmdIs(c: Char) = cmd === c.toInt.U
  def send(v: UInt, n: Int, next: UInt) = { tx := v; ntx := n.U; after := next; state := sSend }

  io.in.ready := state === sCmd || state === sArgs ||
    (state === sData && (nbyte =/= 3.U || q.io.enq.ready))
  io.out.valid := state === sSend
  io.out.bits := tx(7, 0)
  io.outEnd := ntx === 1.U && after === sCmd

  io.mmio.req.valid      := state === sMmio
  io.mmio.req.bits.addr  := Mux(cmdIs('W'), args(1), args(0))
  io.mmio.req.bits.write := cmdIs('W')
  io.mmio.req.bits.size  := 2.U
  io.mmio.req.bits.data  := args(2)
  io.mmio.resp.ready     := state === sMmioResp

  io.mem.addr  := Mux(state === sRead, addr, base)
  io.mem.req   := state === sRead
  io.mem.wr    := state === sBurst || state === sFill
  io.mem.wlen  := wlen
  io.mem.rlen  := 0.U
  val wword = Mux(state === sFill, args(2), q.io.deq.bits)
  io.mem.wdata := Mux(half, wword(31, 16), wword(15, 0))
  q.io.enq.valid := state === sData && io.in.valid && nbyte === 3.U
  q.io.enq.bits  := full
  q.io.deq.ready := state === sBurst && ((io.mem.waccept && half) || io.mem.ready)

  switch(state) {
    is(sCmd) {
      when(io.in.fire) {
        cmd := io.in.bits
        arg := 0.U
        nargs := MuxLookup(io.in.bits, 0.U)(Seq('W'.toInt.U -> 1.U, 'R'.toInt.U -> 1.U,
          'M'.toInt.U -> 2.U, 'm'.toInt.U -> 2.U, 'P'.toInt.U -> 3.U, 'F'.toInt.U -> 3.U))
        state := MuxLookup(io.in.bits, sCmd)(Seq('W'.toInt.U -> sArgs, 'R'.toInt.U -> sArgs,
          'M'.toInt.U -> sArgs, 'm'.toInt.U -> sArgs, 'P'.toInt.U -> sArgs, 'F'.toInt.U -> sArgs,
          'S'.toInt.U -> sExec, 'D'.toInt.U -> sExec))
        ridx := 0.U
      }
    }
    is(sArgs) {
      when(io.in.fire) {
        word := full
        nbyte := nbyte + 1.U
        when(nbyte === 3.U) {
          args(arg) := full
          arg := arg + 1.U
          // W's pairs arrive as args(1), args(2).
          when(arg + 1.U === nargs) { state := Mux(cmdIs('W') && nargs === 3.U, sMmio, sExec) }
        }
      }
    }
    is(sExec) {
      timer := 0.U
      when(cmdIs('W')) {
        count := args(0)
        arg := 1.U
        nargs := 3.U
        state := Mux(args(0) === 0.U, sCmd, sArgs)
      }.elsewhen(cmdIs('R') || cmdIs('P')) {
        state := sMmio
      }.elsewhen(cmdIs('M')) {
        addr := args(0); base := args(0); count := args(1)
        state := Mux(args(1) === 0.U, sCmd, sData)
      }.elsewhen(cmdIs('F')) {
        addr := args(0); count := args(1)
        state := Mux(args(1) === 0.U, sCmd, sFillGo)
      }.elsewhen(cmdIs('m')) {
        addr := args(0); count := args(1)
        state := Mux(args(1) === 0.U, sCmd, sRead)
      }.elsewhen(cmdIs('S')) {
        send(1.U, 1, sCmd)
      }.otherwise {
        allDirty := lost
        lost := false.B
        state := sDirty
      }
    }
    is(sMmio) {
      timer := timer + 1.U
      when(io.mmio.req.fire) { state := sMmioResp }
    }
    is(sMmioResp) {
      timer := timer + 1.U
      when(io.mmio.resp.fire) {
        val v = io.mmio.resp.bits
        when(cmdIs('W')) {
          count := count - 1.U
          arg := 1.U
          state := Mux(count === 1.U, sCmd, sArgs)
        }.elsewhen(cmdIs('R') || (v & args(1)) === args(2) || timer >= 200000000.U) {
          send(v, 4, sCmd)
        }.otherwise {
          state := sMmio
        }
      }
    }
    is(sSend) {
      when(io.out.fire) {
        tx := tx >> 8
        ntx := ntx - 1.U
        when(ntx === 1.U) { state := after }
      }
    }
    is(sData) {
      when(io.in.fire) {
        word := full
        nbyte := nbyte + 1.U
        when(nbyte === 3.U) {
          count := count - 4.U
          addr := addr + 4.U
          // A burst never crosses 128 bytes, the queue's size.
          when(count === 4.U || (addr + 4.U)(6, 0) === 0.U) { state := sBurstGo }
        }
      }
    }
    is(sBurstGo) {
      wlen := q.io.count << 1
      state := sBurst
    }
    is(sBurst) {
      when(io.mem.waccept) { half := !half }
      when(io.mem.ready) {
        half := false.B
        base := addr
        state := Mux(count === 0.U, sCmd, sData)
      }
    }
    // Bursts of `val` up to each 128-byte boundary, as 'M' writes them.
    is(sFillGo) {
      val toEdge = 128.U(8.W) - addr(6, 0)
      val n = Mux(count < toEdge, count(7, 0), toEdge)
      fbytes := n
      wlen := n >> 1
      base := addr
      state := sFill
    }
    is(sFill) {
      when(io.mem.waccept) { half := !half }
      when(io.mem.ready) {
        half := false.B
        addr := addr + fbytes
        count := count - fbytes
        state := Mux(count === fbytes, sCmd, sFillGo)
      }
    }
    // Once the marks are in: each word out, then cleared.
    is(sDirty) {
      when(m === mIdle && !marks.io.deq.valid) {
        rdAddr := ridx
        state := sDirtyGot
      }
    }
    is(sDirtyGot) {
      wrEn   := true.B
      wrAddr := ridx
      ridx := ridx + 1.U
      send(Mux(allDirty, ~0.U(32.W), rdData), 4, Mux(ridx.andR, sCmd, sDirty))
    }
    is(sRead) {
      when(io.mem.ready) {
        addr := addr + 4.U
        count := count - 4.U
        send(io.mem.data, 4, Mux(count === 4.U, sCmd, sRead))
      }
    }
  }
  when(marks.io.enq.valid && !marks.io.enq.ready) { lost := true.B }   // after the readout's clear
}

/** Masters in priority order onto one memory port; a grant lasts until the port's `ready`, which
  * goes to the master granted in an earlier cycle (the port never answers a request at once). */
class GpuMemArbiterIO(n: Int) extends Bundle {
  val in  = Vec(n, Flipped(new GpuMemIO))
  val out = new GpuMemIO
}

class GpuMemArbiter(n: Int) extends Module {
  val io = IO(new GpuMemArbiterIO(n))
  val busy  = RegInit(false.B)
  val sel   = Reg(UInt(log2Ceil(n).W))
  val wants = VecInit(io.in.map(m => m.req || m.wr))
  val cur   = Mux(busy, sel, PriorityEncoder(wants))
  when(!busy && wants.asUInt.orR) { busy := true.B; sel := cur }
  when(io.out.ready) { busy := false.B }

  val m = io.in(cur)
  io.out.addr  := m.addr
  io.out.req   := m.req
  io.out.wr    := m.wr
  io.out.wdata := m.wdata
  io.out.wlen  := m.wlen
  io.out.rlen  := m.rlen
  for ((s, i) <- io.in.zipWithIndex) {
    s.data    := io.out.data
    s.ready   := io.out.ready && busy && sel === i.U
    s.waccept := io.out.waccept && cur === i.U
    s.rvalid  := io.out.rvalid && busy && sel === i.U
  }
}
