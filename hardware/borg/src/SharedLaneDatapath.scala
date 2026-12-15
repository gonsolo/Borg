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
  * taken in turn from the operand stage; lane i's result comes fmaStages + 2 + i cycles later and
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
  private val cur0 = Mux(io.start, 0.U, next)
  private val any0 = Mux(io.start, io.execAny, RegEnable(io.execAny, false.B, io.start))

  // A register after the lane mux and one on the result: the lanes' wires end in flip-flops.
  private val cur = RegNext(cur0)
  private val valid = RegNext(io.start || busy, false.B)
  private val f = RegNext(io.flags)
  private def r(x: UInt): UInt = { val q = Reg(UInt(W.W)); q := x; q }
  private val (a, b, c) = (r(io.a(cur0)), r(io.b(cur0)), r(io.c(cur0)))
  private val (crossA, crossC) = (r(io.crossA(cur0)), r(io.crossC(cur0)))
  private val anyX = RegNext(any0)
  private val one = (((1 << (config.exp - 1)) - 1) << (config.sig - 1)).U(W.W)
  private val deriv = f.ddx || f.ddy
  private val fma = Module(new BorgFma(cfg))
  fma.io.a := Mux(deriv, crossA, Mux(f.mul || f.fma, a, one))
  fma.io.b := Mux(deriv, one, Mux(f.mul || f.fma, b, a))
  private val cc = Mux(deriv, crossC, Mux(f.fma, c, Mux(f.mul, 0.U(W.W), b)))
  fma.io.c := cc ^ Cat(f.negC, 0.U((W - 1).W))
  fma.io.negate  := f.negProd
  fma.io.pipeEn1 := true.B
  fma.io.pipeEn2 := true.B

  private def d[T <: Data](x: T, n: Int): T = ShiftRegister(x, n)
  private val flagsW = d(f, L)
  private val aW = d(a, L); private val bW = d(b, L)
  private val curW = d(cur, L)
  private val validW = ShiftRegister(valid, L, false.B, true.B)

  private val special = Module(new SpecialFn(cfg))
  special.io.lutIn   := d(a, L - 1)
  special.io.lutFrsq := d(f, L - 1).frsq
  special.io.in      := aW
  special.io.frcp    := flagsW.frcp
  special.io.frsq    := flagsW.frsq
  special.io.advance := true.B
  private val (intRes, isInt) =
    LaneIntAlu(flagsW, aW, bW, d(anyX, L), 0.U, VecInit(0.U(32.W), 0.U(32.W)), W)
  private val result = r(Mux(flagsW.csrw, aW, Mux(isInt, intRes,
    Mux(flagsW.frcp || flagsW.frsq, special.io.out, fma.io.out))))
  // SMASK and TLD read csrSlot's coverage and destination at write-back, past the register.
  private val (flagsR, curR) = (RegNext(flagsW), RegNext(curW))
  private val dst = io.dstWord(curR)
  private val late = MuxCase(result, Seq(
    flagsR.smask -> io.covMask(curR).pad(W),
    flagsR.tld   -> Mux(flagsR.funct3(0), dst(1), dst(0)).pad(W)))
  io.res.zipWithIndex.foreach { case (r, i) =>
    r.valid := RegNext(validW && curW === i.U, false.B); r.bits := late }
}
