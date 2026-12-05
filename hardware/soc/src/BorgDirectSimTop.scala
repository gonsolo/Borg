// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package soc

import chisel3._
import borg.{Borg, BorgConfig, GpuMemIO}

/** Borg alone, for the direct simulator (`simulation/direct`): the C++ harness drives `mmio`
  * and answers `gpuMem` from a flat byte array. Config `Default`, as in the SoC sims, so the
  * goldens stay comparable. Emit FIRRTL: `mill hardware.soc.runMain soc.BorgDirectSimMain`
  */
class BorgDirectSimTop(cfg: BorgConfig) extends RawModule {
  val clk   = IO(Input(Clock()))
  val rst_n = IO(Input(Bool()))

  // HuttBus(10) flattened; one outstanding transaction.
  val mmio_req_valid  = IO(Input(Bool()))
  val mmio_req_ready  = IO(Output(Bool()))
  val mmio_req_addr   = IO(Input(UInt(10.W)))
  val mmio_req_write  = IO(Input(Bool()))
  val mmio_req_size   = IO(Input(UInt(2.W)))
  val mmio_req_data   = IO(Input(UInt(32.W)))
  val mmio_resp_valid = IO(Output(Bool()))
  val mmio_resp_ready = IO(Input(Bool()))
  val mmio_resp_data  = IO(Output(UInt(32.W)))

  // GpuMemIO flattened; the harness is the slave.
  val gpu_addr    = IO(Output(UInt(GpuMemIO.AddrBits.W)))
  val gpu_req     = IO(Output(Bool()))
  val gpu_data    = IO(Input(UInt(32.W)))
  val gpu_ready   = IO(Input(Bool()))
  val gpu_wr      = IO(Output(Bool()))
  val gpu_wdata   = IO(Output(UInt(32.W)))
  val gpu_wlen    = IO(Output(UInt(7.W)))
  val gpu_waccept = IO(Input(Bool()))
  val gpu_rlen    = IO(Output(UInt(5.W)))
  val gpu_rvalid  = IO(Input(Bool()))

  // Borg's trace, for DIRECT_TIMELINE: IssueStatsIO packed (issued in bit 14 .. tex in 4..0).
  val trace_issue = IO(Output(UInt(15.W)))
  val trace_fsm   = IO(Output(UInt(23.W)))
  val trace_busy  = IO(Output(Bool()))
  val trace_tile  = IO(Output(UInt(32.W)))
  val trace_draw  = IO(Output(UInt(32.W)))
  val trace_quads = IO(Output(UInt(4.W)))
  val trace_empty = IO(Output(UInt(4.W)))
  val trace_vs    = IO(Output(Bool()))
  val trace_write = IO(Output(Bool()))
  val trace_blend = IO(Output(Bool()))

  val b = withClockAndReset(clk, !rst_n) { Module(new Borg(cfg)) }

  trace_issue := b.trace.issue.asUInt
  trace_fsm   := b.trace.fsm
  trace_busy  := b.trace.busy
  trace_tile  := b.trace.tile
  trace_draw  := b.trace.draw
  trace_quads := b.trace.quads
  trace_empty := b.trace.empty
  trace_vs    := b.trace.vs
  trace_write := b.trace.write
  trace_blend := b.trace.blend

  b.io.mmio.req.valid       := mmio_req_valid
  mmio_req_ready            := b.io.mmio.req.ready
  b.io.mmio.req.bits.addr   := mmio_req_addr
  b.io.mmio.req.bits.write  := mmio_req_write
  b.io.mmio.req.bits.size   := mmio_req_size
  b.io.mmio.req.bits.data   := mmio_req_data
  mmio_resp_valid           := b.io.mmio.resp.valid
  b.io.mmio.resp.ready      := mmio_resp_ready
  mmio_resp_data            := b.io.mmio.resp.bits

  gpu_addr  := b.io.gpuMem.addr
  gpu_req   := b.io.gpuMem.req
  b.io.gpuMem.data    := gpu_data
  b.io.gpuMem.ready   := gpu_ready
  gpu_wr    := b.io.gpuMem.wr
  gpu_wdata := b.io.gpuMem.wdata
  gpu_wlen  := b.io.gpuMem.wlen
  b.io.gpuMem.waccept := gpu_waccept
  gpu_rlen  := b.io.gpuMem.rlen
  b.io.gpuMem.rvalid  := gpu_rvalid
}
