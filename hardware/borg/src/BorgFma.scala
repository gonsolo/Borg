// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package borg

import chisel3._
import chisel3.util._

/** Fused multiply-add: round_RNE((negate ? -(a*b) : a*b) + c) with one rounding, IEEE Inf/NaN.
  * Stage 1 (regs at pipeEn1): unpack, multiply, special cases; stage 2 (pipeEn2): align and
  * signed sum; with cfg.fmaStages = 4 a stage (pipeEn2 too) for the leading one and the shift;
  * last: normalize, round, pack into a free-running output register, which is stable because
  * the earlier stages hold while idle.
  *
  */
class BorgFmaIO(val cfg: BorgConfig) extends Bundle {
  val a      = Input(UInt(cfg.totalBits.W))
  val b      = Input(UInt(cfg.totalBits.W))
  val c      = Input(UInt(cfg.totalBits.W))
  val negate = Input(Bool())   // negate the a*b product (FNEG)
  val pipeEn1 = Input(Bool())  // regA enable (counter==4): hold during non-busy
  val pipeEn2 = Input(Bool())  // regB enable (counter==3): hold during non-busy
  val out    = Output(UInt(cfg.totalBits.W))   // registered, cfg.fmaStages cycles late
}

class BorgFma(val cfg: BorgConfig = BorgConfig.Default) extends Module {
  val io = IO(new BorgFmaIO(cfg))
  // Its own registered reset (as Borg.resetCopy): the shared one reached every FMA register.
  private val rst = RegNext(reset.asBool, true.B)
  dontTouch(rst)
  private val pipe = withReset(rst) { Module(new BorgFmaPipe(cfg)) }
  pipe.io <> io
}

private class BorgFmaPipe(val cfg: BorgConfig) extends Module {
  val io = IO(new BorgFmaIO(cfg))

  private val EXP    = cfg.exp
  private val SIG    = cfg.sig                 // stored fraction + implicit 1
  private val MANT   = SIG - 1
  private val BIAS   = (1 << (EXP - 1)) - 1
  private val EXPMAX = (1 << EXP) - 1          // Inf/NaN exponent field

  private val F  = 2 * SIG + 18                // alignment field
  private val FE = F + 1                       // + appended per-operand sticky bit
  private val EW = EXP + 8                     // signed exponent arithmetic width

  // value = sig * 2^(eVal - MANT)
  private case class Unpacked(sign: Bool, sig: UInt, eVal: SInt, isZero: Bool,
                              isInf: Bool, isNaN: Bool)
  private def unpack(x: UInt): Unpacked = {
    val expF = x(EXP + MANT - 1, MANT)
    val frac = x(MANT - 1, 0)
    val impl = (expF =/= 0.U)
    val eVal = Mux(expF === 0.U, 1.S(EW.W), expF.zext.asTypeOf(SInt(EW.W))) - BIAS.S(EW.W)
    Unpacked(
      sign   = x(EXP + MANT),
      sig    = Cat(impl, frac),
      eVal   = eVal,
      isZero = (expF === 0.U) && (frac === 0.U),
      isInf  = (expF === EXPMAX.U) && (frac === 0.U),
      isNaN  = (expF === EXPMAX.U) && (frac =/= 0.U)
    )
  }

  // Stage 1: unpack, multiply, exponents, Inf/NaN class.
  private val ua = unpack(io.a)
  private val ub = unpack(io.b)
  private val uc = unpack(io.c)

  private val s1_prodSign   = ua.sign ^ ub.sign ^ io.negate
  private val s1_prodZero   = ua.isZero || ub.isZero
  private val s1_prodSig    = ua.sig * ub.sig                       // 2*SIG bits
  private val s1_prodLowExp = (ua.eVal +& ub.eVal) - (2 * MANT).S
  private val s1_cSign      = uc.sign
  private val s1_cZero      = uc.isZero
  private val s1_cSig       = uc.sig
  private val s1_cLowExp    = uc.eVal - MANT.S

  private val anyNaN       = ua.isNaN || ub.isNaN || uc.isNaN
  private val infTimesZero = (ua.isInf && ub.isZero) || (ua.isZero && ub.isInf)
  private val prodInf      = (ua.isInf || ub.isInf) && !infTimesZero
  private val cInf         = uc.isInf
  private val infMinusInf  = prodInf && cInf && (s1_prodSign =/= s1_cSign)
  private val s1_specialNaN   = anyNaN || infTimesZero || infMinusInf
  private val s1_specialInf   = !s1_specialNaN && (prodInf || cInf)
  private val s1_specialSign  = Mux(prodInf, s1_prodSign, s1_cSign)

  // Reset-initialised: arcilator starts resetless regs as X and hangs on it.
  private val m_prodSig    = RegEnable(s1_prodSig,    0.U, io.pipeEn1)
  private val m_cSig       = RegEnable(s1_cSig,       0.U, io.pipeEn1)
  private val m_prodSign   = RegEnable(s1_prodSign,   false.B, io.pipeEn1)
  private val m_cSign      = RegEnable(s1_cSign,      false.B, io.pipeEn1)
  private val m_prodZero   = RegEnable(s1_prodZero,   false.B, io.pipeEn1)
  private val m_cZero      = RegEnable(s1_cZero,      false.B, io.pipeEn1)
  // The alignment exponents too, beside the multiplier: off stage 2's adder chain.
  private val MINEXP  = (-128).S(EW.W)
  // EW already has headroom; the extra bit is only Chisel's +& width growth.
  private val s1_pLow  = s1_prodLowExp(EW - 1, 0).asSInt
  private val s1_pTop  = Mux(s1_prodZero, MINEXP, s1_pLow + (2 * SIG - 1).S)
  private val s1_cTop  = Mux(s1_cZero,    MINEXP, s1_cLowExp + (SIG - 1).S)
  private val s1_top   = Mux(s1_pTop > s1_cTop, s1_pTop, s1_cTop) + 2.S
  private def downBy(downS: SInt): UInt =
    Mux(downS < 0.S, 0.U, Mux(downS > F.S, F.U, downS.asUInt))(log2Ceil(F + 1) - 1, 0)
  private val DW = log2Ceil(F + 1)
  private val m_topExp   = RegEnable(s1_top, 0.S(EW.W), io.pipeEn1)
  private val m_prodDown =
    RegEnable(downBy(s1_top - (s1_pLow + (2 * SIG - 1).S)), 0.U(DW.W), io.pipeEn1)
  private val m_cDown    =
    RegEnable(downBy(s1_top - (s1_cLowExp + (SIG - 1).S)), 0.U(DW.W), io.pipeEn1)
  private val m_specialNaN = RegEnable(s1_specialNaN, false.B, io.pipeEn1)
  private val m_specialInf = RegEnable(s1_specialInf, false.B, io.pipeEn1)
  private val m_specialSign= RegEnable(s1_specialSign,false.B, io.pipeEn1)

  // Stage 2: align and signed sum.
  private val topExp  = m_topExp

  private def place(sig: UInt, sigBits: Int, down: UInt): (UInt, Bool) = {
    val topAligned = (sig << (F - sigBits)).asUInt
    val shifted = (topAligned >> down)(F - 1, 0)
    val mask = ((1.U << down) - 1.U)(F - 1, 0)
    val sticky = (topAligned & mask).orR
    (shifted, sticky)
  }

  private val (prodFieldRaw, prodStk) = place(m_prodSig, 2 * SIG, m_prodDown)
  private val (cFieldRaw, cStk)        = place(m_cSig, SIG, m_cDown)
  private val prodField = Mux(m_prodZero, 0.U(F.W), prodFieldRaw)
  private val cField    = Mux(m_cZero,    0.U(F.W), cFieldRaw)
  private val prodExt   = Cat(prodField, Mux(m_prodZero, false.B, prodStk))
  private val cExt      = Cat(cField,    Mux(m_cZero,    false.B, cStk))

  private val prodSigned = Mux(m_prodSign, -(prodExt.zext), prodExt.zext)
  private val cSignedV   = Mux(m_cSign,    -(cExt.zext),    cExt.zext)
  private val sumSigned  = prodSigned +& cSignedV
  private val s2_sign    = sumSigned < 0.S
  private val magW       = FE + 1
  private val s2_mag     = Mux(s2_sign, (-sumSigned).asUInt, sumSigned.asUInt)(magW - 1, 0)

  private val magR        = RegEnable(s2_mag,                       0.U(magW.W), io.pipeEn2)
  private val signR0      = RegEnable(s2_sign,                      false.B, io.pipeEn2)
  private val topExpR     = RegEnable(topExp,                       0.S(EW.W), io.pipeEn2)
  private val useSpecial0 = RegEnable(m_specialNaN || m_specialInf, false.B, io.pipeEn2)
  private val specNaN0    = RegEnable(m_specialNaN,                 false.B, io.pipeEn2)
  private val specSign0   = RegEnable(m_specialSign,                false.B, io.pipeEn2)

  // The leading one and the shift it sets; with four stages a stage of their own.
  private val dropW       = log2Ceil(magW + 1)
  private val msbPos      = Log2(magR)
  private val expBiased0  = msbPos.zext.asTypeOf(SInt(EW.W)) + topExpR - F.S + BIAS.S
  private val effExp      = Mux(expBiased0 < 1.S, 1.S(EW.W), expBiased0)
  private val dropAmtS    = effExp - (BIAS + MANT).S + F.S - topExpR
  private val dropAmt0    = Mux(dropAmtS < 0.S, 0.U, dropAmtS.asUInt)(dropW - 1, 0)
  private def norm[T <: Data](t: T, x: T): T = if (cfg.fmaStages == 3) x else {
    val r = Reg(t); when(io.pipeEn2) { r := x }; r }
  private val mag          = norm(UInt(magW.W), magR)
  private val expBiased    = norm(SInt(EW.W), expBiased0)
  private val dropAmt      = norm(UInt(dropW.W), dropAmt0)
  private val isZeroResult = norm(Bool(), magR === 0.U)
  private val signR        = norm(Bool(), signR0)
  private val useSpecialR  = norm(Bool(), useSpecial0)
  private val specNaNR     = norm(Bool(), specNaN0)
  private val specSignR    = norm(Bool(), specSign0)

  // Last stage: shift, round to nearest even, pack.
  private val keep      = (mag >> dropAmt)
  private val guardMask = Mux(dropAmt === 0.U, 0.U, (1.U << (dropAmt - 1.U)))(magW - 1, 0)
  private val stkMask   = Mux(dropAmt <= 1.U, 0.U, ((1.U << (dropAmt - 1.U)) - 1.U))(magW - 1, 0)
  private val guard     = (mag & guardMask).orR
  private val sticky    = (mag & stkMask).orR
  private val lsb       = keep(0)
  private val roundUp   = guard && (sticky || lsb)
  private val sigRounded = keep(MANT, 0) +& roundUp

  private val subnorm      = expBiased < 1.S
  private val carry        = sigRounded(SIG)
  private val becameNormal = subnorm && sigRounded(MANT)
  private val baseExp      = Mux(subnorm, 0.S(EW.W), expBiased)
  private val finalExpS    = Mux(carry, baseExp + 1.S, Mux(becameNormal, 1.S(EW.W), baseExp))
  private val finalFrac    = Mux(carry, 0.U(MANT.W), sigRounded(MANT - 1, 0))

  private val overflow  = finalExpS >= EXPMAX.S
  private val expField  = Mux(overflow, EXPMAX.U(EXP.W),
                          Mux(finalExpS < 0.S, 0.U(EXP.W), finalExpS.asUInt(EXP - 1, 0)))
  private val fracField = Mux(overflow, 0.U(MANT.W), finalFrac)

  private val normalOut  = Cat(signR, expField, fracField)
  private val zeroOut    = Cat(false.B, 0.U((EXP + MANT).W))
  private val nanOut     = Cat(false.B, EXPMAX.U(EXP.W), (1 << (MANT - 1)).U(MANT.W))
  private val infOut     = Cat(specSignR, EXPMAX.U(EXP.W), 0.U(MANT.W))
  private val specialOut = Mux(specNaNR, nanOut, infOut)
  private val s3_out     = Mux(useSpecialR, specialOut, Mux(isZeroResult, zeroOut, normalOut))

  io.out := RegNext(s3_out, 0.U(cfg.totalBits.W))
}
