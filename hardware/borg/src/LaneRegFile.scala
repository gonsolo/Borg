// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package borg

import chisel3.*
import chisel3.util.*

class LaneRegFileIO(width: Int, entries: Int, reads: Int) extends Bundle {
  val rd = Vec(reads, Flipped(new MemReadPort(log2Ceil(entries), width)))
  val wr = Flipped(new MemWritePort(log2Ceil(entries), width))
}

/** A lane's registers, 32 per quad slot: one array with a read port per operand. FPGA tools
  * replicate it per read port; in flip-flops the copies would triple the storage.
  */
class LaneRegFile(width: Int, slots: Int = 1, reads: Int = 3) extends Module {
  val io = IO(new LaneRegFileIO(width, 32 * slots, reads))

  val mem = SyncReadMem(32 * slots, UInt(width.W))
  io.rd.foreach(r => r.data := mem.read(r.addr, r.en))

  when(io.wr.en) {
    mem.write(io.wr.addr, io.wr.data)
  }
}

object LaneRegFile {
  /** Register `reg` of quad slot `slot`. */
  def addr(cfg: BorgConfig, slot: UInt, reg: UInt): UInt =
    if (cfg.quadSlots == 1) reg else Cat(slot, reg)
}
