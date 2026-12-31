// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package soc

import chisel3._
import chisel3.util._
import borg.GpuMemIO

/** The Xilinx 7-series MIG's user interface: 16-byte lines, `app_addr` in halfwords. */
class MigUi extends Bundle {
  val app_addr            = Output(UInt(29.W))
  val app_cmd             = Output(UInt(3.W))
  val app_en              = Output(Bool())
  val app_wdf_data        = Output(UInt(128.W))
  val app_wdf_mask        = Output(UInt(16.W))
  val app_wdf_wren        = Output(Bool())
  val app_wdf_end         = Output(Bool())
  val app_rdy             = Input(Bool())
  val app_wdf_rdy         = Input(Bool())
  val app_rd_data         = Input(UInt(128.W))
  val app_rd_data_valid   = Input(Bool())
  val init_calib_complete = Input(Bool())
}

class GpuMemMigIO extends Bundle {
  val gpu     = Flipped(new GpuMemIO)
  val uiClock = Input(Clock())
  val uiReset = Input(Bool())
  val mig     = new MigUi
}

/** [[GpuMemIO]] on the MIG's DDR3 (512 MB). A write burst is gathered on this side, then crosses
  * whole: its lines go out with byte masks. A read (any halfword address, so it may span two
  * lines) fetches its line, which stays for the next read until a write touches it. A read burst
  * from a word address fetches its lines back to back and returns a word a cycle. One request
  * crosses at a time, by toggles through two flops; the data beside them is stable meanwhile.
  * The request is registered before it is decided on, a cycle later, so the long wire from Borg
  * ends at a flop; the copy taken while `ready` pulses is dropped, so no request is served twice.
  * A read within the held line is answered in that cycle, a cycle after the request.
  */
class GpuMemMig extends Module {
  val io = IO(new GpuMemMigIO)
  val g  = io.gpu

  val sIdle :: sBeat :: sWait :: sHit :: sWords :: Nil = Enum(5)
  val state = RegInit(sIdle)
  val write = Reg(Bool())
  val addr  = Reg(UInt(32.W))
  val buf   = Reg(Vec(72, UInt(16.W)))
  val en    = Reg(Vec(72, Bool()))
  val pos   = Reg(UInt(7.W))
  val left  = Reg(UInt(7.W))
  val lines = Reg(UInt(4.W))
  val line  = Reg(UInt(128.W))
  val tag   = Reg(UInt(28.W))
  val fetch = Reg(UInt(28.W))
  val cross = Reg(Bool())
  val lo    = Reg(UInt(16.W))
  val valid = RegInit(false.B)
  val reqT  = RegInit(false.B)
  val doneT = Wire(Bool())
  val uiLine = Wire(UInt(128.W))
  val gReq  = RegNext(g.req && !g.ready, false.B)
  val gWr   = RegNext(g.wr && !g.ready, false.B)
  val gAddr = RegNext(g.addr)
  val gWlen = RegNext(g.wlen)
  val gRlen = RegNext(g.rlen)
  val burst = RegInit(false.B)
  val words = Reg(UInt(5.W))       // a burst's words, then the next to return
  val next  = Reg(UInt(5.W))
  val rbuf  = Wire(Vec(5, UInt(128.W)))

  val d    = ShiftRegister(doneT, 2, false.B, true.B)
  val done = d =/= RegNext(d, false.B)

  g.ready   := false.B
  g.waccept := false.B
  g.rvalid  := false.B
  // In sIdle a hit within the line, which never crosses into the next one.
  val from  = Mux(state === sIdle, gAddr, addr)
  g.data    := Mux(cross && state =/= sIdle, Cat(line(15, 0), lo),
    (line >> Cat(from(3, 1), 0.U(4.W)))(31, 0))
  g.rvalid  := false.B
  val at = addr(3, 2) +& next
  when(state === sWords) { g.data := (rbuf((at >> 2)(2, 0)) >> Cat(at(1, 0), 0.U(5.W)))(31, 0) }

  switch(state) {
    is(sIdle) {
      val off = gAddr(3, 1)
      when(gWr) {
        write := true.B
        burst := false.B
        addr := gAddr
        en := VecInit(Seq.fill(72)(false.B))
        buf(off.pad(7)) := g.wdata(15, 0)
        en(off.pad(7)) := true.B
        pos := off +& 1.U
        left := gWlen - 1.U
        lines := (off +& gWlen + 7.U) >> 3
        g.waccept := gWlen > 1.U
        when(gWlen > 1.U) { state := sBeat }.otherwise { reqT := !reqT; state := sWait }
      }.elsewhen(gReq) {
        val l = gAddr(31, 4)
        val c = gAddr(3, 1) === 7.U
        val hit = valid && tag === l
        write := false.B
        addr := gAddr
        cross := c
        lo := line(127, 112)
        fetch := Mux(hit, l + 1.U, l)
        val b = gRlen > 1.U && gRlen <= 16.U && !gAddr(1)
        burst := b
        words := gRlen
        next := 0.U
        lines := (gAddr(3, 2) +& gRlen + 3.U) >> 2
        when(b) { reqT := !reqT; state := sWait }
          .elsewhen(hit && !c) { g.ready := true.B }.otherwise { reqT := !reqT; state := sWait }
      }
    }
    is(sBeat) {
      buf(pos) := g.wdata(15, 0)
      en(pos) := true.B
      pos := pos + 1.U
      left := left - 1.U
      g.waccept := left > 1.U
      when(left === 1.U) { reqT := !reqT; state := sWait }
    }
    is(sWait) {
      when(done) {
        when(burst) {
          state := sWords
        }.elsewhen(write) {
          when(tag - addr(31, 4) < lines) { valid := false.B }
          g.ready := true.B
          state := sIdle
        }.otherwise {
          line := uiLine
          tag := fetch
          valid := true.B
          // A read across two lines keeps the first one's top halfword and fetches the second.
          when(cross && fetch === addr(31, 4)) {
            lo := uiLine(127, 112)
            fetch := fetch + 1.U
            reqT := !reqT
          }.otherwise { state := sHit }
        }
      }
    }
    is(sHit) {
      g.ready := true.B
      state := sIdle
    }
    is(sWords) {
      val last = next === words - 1.U
      g.rvalid := !last
      g.ready  := last
      next := next + 1.U
      when(last) { state := sIdle }
    }
  }

  withClockAndReset(io.uiClock, io.uiReset) {
    val uIdle :: uData :: uCmd :: uRead :: uBurst :: Nil = Enum(5)
    val u     = RegInit(uIdle)
    val r     = ShiftRegister(reqT, 2, false.B, true.B)
    val taken = RegInit(false.B)
    val k     = Reg(UInt(4.W))
    val dT    = RegInit(false.B)
    val rd    = Reg(UInt(128.W))
    val rb    = Reg(Vec(5, UInt(128.W)))
    val sent  = Reg(UInt(4.W))
    doneT := dT
    uiLine := rd
    rbuf := rb

    val lineData = VecInit((0 until 9).map(i => Cat((7 to 0 by -1).map(j => buf(8 * i + j)))))
    val lineMask =
      VecInit((0 until 9).map(i => ~Cat((7 to 0 by -1).map(j => Fill(2, en(8 * i + j))))))
    val m = io.mig
    m.app_addr     := Cat(Mux(write, addr(31, 4) + k, Mux(burst, addr(31, 4) + sent, fetch))(24, 0),
      0.U(3.W))
    m.app_cmd      := Mux(write, 0.U, 1.U)
    m.app_en       := u === uCmd || u === uBurst && sent =/= lines
    m.app_wdf_data := lineData(k)
    m.app_wdf_mask := lineMask(k)
    m.app_wdf_wren := u === uData
    m.app_wdf_end  := u === uData

    switch(u) {
      is(uIdle) {
        when(r =/= taken && m.init_calib_complete) {
          taken := r
          k := 0.U
          sent := 0.U
          u := Mux(write, uData, Mux(burst, uBurst, uCmd))
        }
      }
      is(uData) {
        when(m.app_wdf_rdy) { u := uCmd }
      }
      is(uCmd) {
        when(m.app_rdy) {
          when(!write) { u := uRead }
            .elsewhen(k + 1.U === lines) { dT := !dT; u := uIdle }
            .otherwise { k := k + 1.U; u := uData }
        }
      }
      is(uRead) {
        when(m.app_rd_data_valid) { rd := m.app_rd_data; dT := !dT; u := uIdle }
      }
      is(uBurst) {
        when(m.app_en && m.app_rdy) { sent := sent + 1.U }
        when(m.app_rd_data_valid) {
          rb(k(2, 0)) := m.app_rd_data
          k := k + 1.U
          when(k + 1.U === lines) { dT := !dT; u := uIdle }
        }
      }
    }
  }
}
