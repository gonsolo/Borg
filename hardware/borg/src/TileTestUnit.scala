// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package borg

import chisel3._
import chisel3.util._

/** The binner's tile test without a raster unit to share: one FMA of its own. */
class TileTestUnit(cfg: BorgConfig) extends Module {
  val io = IO(Flipped(new TileTestIO))
  private val W = cfg.totalBits
  private val L = cfg.fmaStages + 1 // operands in fA-fC to fma.io.out
  private val fma = Module(new BorgFma(cfg))
  private val fA = RegInit(0.U(W.W)); private val fB = RegInit(0.U(W.W))
  private val fC = RegInit(0.U(W.W))
  fma.io.a := fA; fma.io.b := fB; fma.io.c := fC
  fma.io.negate := false.B; fma.io.pipeEn1 := true.B; fma.io.pipeEn2 := true.B
  // y*b + c, then x*a + that, for E0..E2.
  private val tc = RegInit(0.U(4.W))   // cycle + 1 of the test, 0 = none
  private val tReject = RegInit(false.B)
  private val tt = io
  private val testing = tc =/= 0.U
  tt.done := false.B; tt.reject := false.B
  when(tc === 0.U && tt.start) { tc := 1.U; tReject := false.B }
  when(testing) { tc := tc + 1.U }
  private val tk = tc - 1.U
  private def negative(x: UInt): Bool =
    x(W - 1) && x(W - 2, cfg.sig - 1) =/= 0.U && x(W - 2, cfg.sig - 1) =/= ((1 << cfg.exp) - 1).U
  when(testing && tk >= (2 * L).U && (W == 32).B) {
    val rej = tReject || negative(fma.io.out)
    tReject := rej
    when(tk === (2 * L + 2).U) { tt.done := true.B; tt.reject := rej; tc := 0.U }
  }
  if (W == 32) for (e <- 0 until 3) {
    when(testing && tk === e.U) {
      fA := tt.y; fB := tt.planes(3 * e + 1); fC := tt.planes(3 * e + 2) }
    when(testing && tk === (e + L).U) { fA := tt.x; fB := tt.planes(3 * e); fC := fma.io.out }
  }
}
