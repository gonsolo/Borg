// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package soc

import chisel3._
import chisel3.util._
import hutt.HuttBus

/** A RISC-V PLIC with one level source (id 1) and one context (the hart's S mode), so Linux's
  * riscv,plic0 driver runs on it: priority 1 at 0x4, pending at 0x1000, the context's enable at
  * 0x2000, its threshold at 0x200000 and claim/complete at 0x200004. Priorities have 3 bits.
  */
class PlicIO extends Bundle {
  val mmio = Flipped(new HuttBus(24))
  val src  = Input(Bool())
  val irq  = Output(Bool())
}

class Plic extends Module {
  val io = IO(new PlicIO)

  val prio      = RegInit(0.U(3.W))
  val threshold = RegInit(0.U(3.W))
  val enable    = RegInit(false.B)
  val pending   = RegInit(false.B)
  val inFlight  = RegInit(false.B)
  val claimable = pending && enable && prio =/= 0.U

  io.irq := claimable && prio > threshold

  val respPending = RegInit(false.B)
  val respData    = Reg(UInt(32.W))
  io.mmio.req.ready  := !respPending
  io.mmio.resp.valid := respPending
  io.mmio.resp.bits  := respData
  when(io.mmio.resp.fire) { respPending := false.B }

  val a     = io.mmio.req.bits.addr(23, 2) ## 0.U(2.W)
  val wdata = io.mmio.req.bits.data(31, 0)
  val claim = io.mmio.req.fire && !io.mmio.req.bits.write && a === 0x200004.U && claimable

  // The gateway: a level source pends again only once its last claim is completed.
  when(io.src && !inFlight) { pending := true.B }
  when(claim) { pending := false.B; inFlight := true.B }

  when(io.mmio.req.fire) {
    respPending := true.B
    respData    := 0.U
    when(io.mmio.req.bits.write) {
      switch(a) {
        is(0x4.U)      { prio := wdata(2, 0) }
        is(0x2000.U)   { enable := wdata(1) }
        is(0x200000.U) { threshold := wdata(2, 0) }
        is(0x200004.U) { when(wdata === 1.U) { inFlight := false.B } }
      }
    }.otherwise {
      switch(a) {
        is(0x4.U)      { respData := prio }
        is(0x1000.U)   { respData := pending ## 0.U(1.W) }
        is(0x2000.U)   { respData := enable ## 0.U(1.W) }
        is(0x200000.U) { respData := threshold }
        is(0x200004.U) { respData := claimable }
      }
    }
  }
}
