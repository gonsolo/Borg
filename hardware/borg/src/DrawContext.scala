// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package borg

import chisel3._
import chisel3.util._

/** Pass 2's draw contexts (docs/07_tbr.md): `write` copies the registers into a context once a
  * state block has played, and while `held` each quad reads its own context's copy. */
class DrawContextIO(cfg: BorgConfig) extends Bundle {
  val write = Valid(UInt(cfg.ctxBits.W))
  val held  = Bool()
}

object DrawContext {
  /** `live` as context `c` holds it. One context is the registers themselves: a switch drains. */
  def apply[T <: Data](cfg: BorgConfig, live: T, ctl: DrawContextIO): UInt => T =
    if (cfg.contexts == 1) (_ => live) else {
      val r = Reg(Vec(cfg.contexts, chiselTypeOf(live)))
      when(ctl.write.valid) { r(ctl.write.bits) := live }
      c => Mux(ctl.held, r(c), live)
    }
}

/** What the dispatcher reads of a quad's draw state. */
class QuadDrawState(cfg: BorgConfig) extends Bundle {
  val fragPc         = UInt(cfg.pcBits.W)
  val depthCompareOp = UInt(3.W)
  val depthWriteEn   = Bool()
  val blend          = if (cfg.hasBlend) Some(new BlendConfig) else None
  val stencil        = if (cfg.hasStencil) Some(new StencilConfig) else None
  val sample         = new SampleMaskConfig(cfg.samples)
}
