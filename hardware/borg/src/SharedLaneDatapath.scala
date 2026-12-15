// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package borg

import chisel3._
import chisel3.util._

class SharedLaneDatapathIO(cfg: BorgConfig) extends Bundle {
  private val N = cfg.fragLanes
  private val W = cfg.totalBits
    val start   = Input(Bool())   // an instruction at its operands: lane 0 now
    val flags   = Input(new FpuOpFlags())
    val a       = Input(Vec(N, UInt(W.W)))
    val b       = Input(Vec(N, UInt(W.W)))
    val c       = Input(Vec(N, UInt(W.W)))
    val crossA  = Input(Vec(N, UInt(W.W)))
    val crossC  = Input(Vec(N, UInt(W.W)))
    val execAny = Input(Bool())
    val covMask = Input(Vec(N, UInt(cfg.samples.W)))
    val dstWord = Input(Vec(N, Vec(2, UInt(32.W))))
    val res     = Output(Vec(N, Valid(UInt(W.W))))
}

/** cfg.laneSerial: one FMA, special-function unit and integer ALU for the quad's four lanes,
  * taken in turn from the operand stage; lane i's result comes fmaStages + i cycles later and
  * the lanes hold it for write-back (docs/B9_pipeline.md). */
class SharedLaneDatapath(cfg: BorgConfig) extends Module {
  private val N = cfg.fragLanes
  private val W = cfg.totalBits
  val io = IO(new SharedLaneDatapathIO(cfg))
  private val config = cfg.fp
  private val L = cfg.fmaStages

  private val busy = RegInit(false.B)
  private val next = RegInit(0.U(log2Ceil(N).W))
  when(io.start) { busy := true.B; next := 1.U }
    .elsewhen(busy) { next := next + 1.U; when(next === (N - 1).U) { busy := false.B } }
  private val cur = Mux(io.start, 0.U, next)
  private val valid = io.start || busy

  private val f = io.flags
  private val (a, b, c) = (io.a(cur), io.b(cur), io.c(cur))
  private val one = (((1 << (config.exp - 1)) - 1) << (config.sig - 1)).U(W.W)
  private val deriv = f.ddx || f.ddy
  private val fma = Module(new BorgFma(cfg))
  fma.io.a := Mux(deriv, io.crossA(cur), Mux(f.mul || f.fma, a, one))
  fma.io.b := Mux(deriv, one, Mux(f.mul || f.fma, b, a))
  private val cc = Mux(deriv, io.crossC(cur), Mux(f.fma, c, Mux(f.mul, 0.U(W.W), b)))
  fma.io.c := cc ^ Cat(f.negC, 0.U((W - 1).W))
  fma.io.negate  := f.negProd
  fma.io.pipeEn1 := true.B
  fma.io.pipeEn2 := true.B

  private def d[T <: Data](x: T, n: Int): T = ShiftRegister(x, n)
  private val flagsW = d(f, L)
  private val aW = d(a, L); private val bW = d(b, L)
  private val curW = d(cur, L)
  private val validW = ShiftRegister(valid, L, false.B, true.B)
  private val anyX = Mux(io.start, io.execAny, RegEnable(io.execAny, false.B, io.start))

  private val special = Module(new SpecialFn(cfg))
  special.io.lutIn   := d(a, L - 1)
  special.io.lutFrsq := d(f, L - 1).frsq
  special.io.in      := aW
  special.io.frcp    := flagsW.frcp
  special.io.frsq    := flagsW.frsq
  special.io.advance := true.B
  private val (intRes, isInt) =
    LaneIntAlu(flagsW, aW, bW, d(anyX, L), io.covMask(curW), io.dstWord(curW), W)
  private val result = Mux(flagsW.csrw, aW, Mux(isInt, intRes,
    Mux(flagsW.frcp || flagsW.frsq, special.io.out, fma.io.out)))
  io.res.zipWithIndex.foreach { case (r, i) =>
    r.valid := validW && curW === i.U; r.bits := result }
}
