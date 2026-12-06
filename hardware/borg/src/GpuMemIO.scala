// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package borg

import chisel3._
import chisel3.util._

/** The GPU's memory port, master side: hold [[req]] until [[ready]] pulses with the read [[data]]
  * or the write's completion. A write word is one halfword, wdata(15, 0): every memory behind the
  * port stores halfwords, so Borg sends a 32-bit word as a two-beat burst, low half first. A read
  * of [[rlen]] words returns them one a cycle at the earliest, each with [[rvalid]] and the last
  * with [[ready]]; a slave without bursts answers the first word alone, with [[ready]]. A read is
  * answered a cycle after its request first appears at the earliest.
  */
class GpuMemIO extends Bundle {
  val addr  = Output(UInt(GpuMemIO.AddrBits.W))  // byte address
  val req   = Output(Bool())
  val data  = Input(UInt(32.W))
  val ready = Input(Bool())
  val wr    = Output(Bool())
  val wdata = Output(UInt(32.W)) // the current burst beat: a halfword in the low 16 bits
  // A burst of `wlen` words advances on each `waccept`; `ready` pulses once at its end.
  val wlen    = Output(UInt(7.W))   // burst word count (1..64)
  val waccept = Input(Bool())       // controller pulled the current word; present next
  val rlen    = Output(UInt(5.W))   // read burst words (0 or 1: one)
  val rvalid  = Input(Bool())       // a burst word before the last on `data`
}

object GpuMemIO {

  /** Every GPU byte address; a board decodes only the memory it has. Vulkan's
    * maxStorageBufferRange (2^27) and a 4096^2 RGBA32F image need more than 25 bits.
    */
  val AddrBits = 32

  /** Shares `port` between `users`, the first first; a request keeps it until it is answered.
    * The answer goes to the user the register `owner` names: a read is never answered in the
    * cycle its request first appears, so `ready` does not depend on who asks now. With
    * `toGrant` the answer goes to the user granted now, as the CP's port needs.
    */
  def arbitrate(users: Seq[GpuMemIO], port: GpuMemIO, toGrant: Boolean = false): Unit = {
    val want  = VecInit(users.map(m => m.req || m.wr)).asUInt
    val owner = RegInit(0.U(users.length.W))
    val grant = Mux((owner & want).orR, owner, PriorityEncoderOH(want))
    owner := Mux(port.ready, 0.U, grant)
    val to = if (toGrant) grant else owner
    users.zip(grant.asBools).zip(to.asBools).foreach { case ((m, g), o) => m.data := port.data
      m.ready := port.ready && o; m.waccept := port.waccept && g; m.rvalid := port.rvalid && o }
    def pick[T <: Data](f: GpuMemIO => T): T = Mux1H(grant, users.map(f))
    port.req   := pick(_.req)
    port.addr  := pick(_.addr)
    port.wr    := pick(_.wr)
    port.wdata := pick(_.wdata)
    port.wlen  := pick(_.wlen)
    port.rlen  := pick(_.rlen)
  }
}
