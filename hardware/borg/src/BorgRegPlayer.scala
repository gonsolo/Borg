// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package borg

import chisel3._
import chisel3.util._

/** One register write of a state block, on its way to the MMIO bus. */
class RegWrite extends Bundle {
  val addr = UInt(10.W)
  val data = UInt(32.W)
}

class BorgRegPlayerIO extends Bundle {
  val start = Input(Bool())
  val addr  = Input(UInt(GpuMemIO.AddrBits.W))
  val busy  = Output(Bool())
  val done  = Output(Bool())                    // one cycle, after the last write has settled
  val dmaStart = Output(Bool())
  val dmaDesc  = Output(new DMADescriptor)
  val dmaBusy  = Input(Bool())
  val snoop    = Flipped(Valid(UInt(32.W)))
  val write    = Decoupled(new RegWrite)
}

/** Plays a state block from memory into the MMIO registers (docs/B1_geometry_front_end.md):
  * a count `n`, then `n` (register byte offset, value) pairs, each written as if over the bus.
  * The block is read in bursts of up to 8 pairs, the first with the count and 7 pairs.
  */
class BorgRegPlayer extends Module {
  val io = IO(new BorgRegPlayerIO)

  private val sIdle :: sRead :: sWaitRead :: sWrite :: sSettle :: Nil = Enum(5)
  private val state = RegInit(sIdle)
  private val cur   = Reg(UInt(GpuMemIO.AddrBits.W))   // the next word to read
  private val left  = Reg(UInt(16.W))                   // pairs not yet read
  private val first = Reg(Bool())                       // the burst starts with the count
  private val pairs = Reg(Vec(8, new RegWrite))
  private val n     = Reg(UInt(4.W))                    // pairs read, to write
  private val w     = Reg(UInt(4.W))                    // words of this burst so far
  private val k     = Reg(UInt(3.W))                    // the next pair to write
  private val settle = RegInit(0.U(2.W))
  private def upTo(x: UInt, m: Int): UInt = Mux(x > m.U, m.U, x)

  io.busy := state =/= sIdle
  io.done := false.B
  io.dmaStart := false.B
  io.dmaDesc.baseAddr := cur
  io.dmaDesc.length   := Mux(first, 15.U, upTo(left, 8) << 1)
  io.dmaDesc.dest     := 2.U      // snoop only
  io.dmaDesc.offset   := 0.U
  io.write.valid := state === sWrite
  io.write.bits  := pairs(k)

  switch(state) {
    is(sIdle) {
      when(io.start) { cur := io.addr; first := true.B; state := sRead }
    }
    is(sRead) {
      io.dmaStart := true.B
      w := 0.U
      state := sWaitRead
    }
    is(sWaitRead) {
      when(io.snoop.valid) {
        val j = w - first.asUInt
        w := w + 1.U
        when(first && w === 0.U) { left := io.snoop.bits(15, 0) }
          .elsewhen(!j(0)) { pairs(j >> 1).addr := io.snoop.bits(9, 0) }
          .otherwise { pairs(j >> 1).data := io.snoop.bits }
      }
      when(!io.dmaBusy) {
        val got = Mux(first, upTo(left, 7), upTo(left, 8))
        n := got
        k := 0.U
        cur := cur + Mux(first, 4.U, 0.U) + (got << 3)
        left := left - got
        first := false.B
        settle := 0.U
        state := Mux(got === 0.U, sSettle, sWrite)
      }
    }
    is(sWrite) {
      when(io.write.ready) {
        k := k + 1.U
        settle := 0.U
        when(k === n - 1.U) { state := Mux(left === 0.U, sSettle, sRead) }
      }
    }
    is(sSettle) {
      // The sequencer's configuration sits behind a register stage: let the last write arrive.
      settle := settle + 1.U
      when(settle === 2.U) { io.done := true.B; state := sIdle }
    }
  }
}
