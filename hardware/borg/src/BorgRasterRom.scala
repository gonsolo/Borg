// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package borg

/** The edge-function rasterizer programs, in ROM so they do not take IMEM space.
  * The MMIO one reads uniforms 0-11 (dx_k, neg_dy_k, then neg_vx_k, neg_vy_k), leaves
  * E0..E2 in r1..r3 and the `rast_e*` CSRs, and clobbers r1..r5 on every pixel.
  */
private[borg] object BorgRasterRom {
  import Instructions._
  import Opcodes._
  import Instructions.{DDX, DDY, FATTR, SOUT, TLD}
  private def ld(rd: Int, k: Int): BigInt = CSRRS(rd, 0, Csr.Uniform0 + k)
  private def out(csr: Int, rs: Int): BigInt = CSRRW(0, rs, csr)

  /** The registers holding E0..E2, then the draw front end's Zn and Zf. */
  val planeRegs: Seq[Int] = Seq(1, 2, 3, 4, 10)

  /** Edge k: e = dx_k * (y + neg_vy_k) + neg_dy_k * (x + neg_vx_k). */
  val instructions: Seq[BigInt] = (0 until 3).flatMap { k =>
    val e = planeRegs(k)
    Seq(ld(e, 6 + 2 * k), FADD_S(4, 30, e), ld(e, 7 + 2 * k), FADD_S(5, 31, e),
        ld(e, 2 * k), FMUL_S(e, e, 5), ld(5, 2 * k + 1), FMADD_S(e, 5, 4, e))
  } ++ (0 until 3).map(k => out(Csr.RastE0 + k, planeRegs(k))) :+ BigInt(0)

  /** The draw front end's per-pixel program (docs/B1_geometry_front_end.md): [[RasterUnit]] writes
    * the registers from the pixel centre in r30/r31, or without one (`unit` false) the program
    * computes them from BorgSetupRom's Record and clobbers r9. It hands the coverage and depths to
    * the dispatcher through the `rast_*` CSRs. The per-sample depths last: a single-sample draw
    * fetches a HALT there. Returns the program and that first per-sample depth instruction.
    */
  def draw(unit: Boolean): (Seq[BigInt], Int) = {
    val p = Seq.newBuilder[BigInt]
    if (unit) p += RAST(30, 31) else p ++= planesOnCore
    for (k <- 0 until 3) p += out(Csr.RastE0 + k, planeRegs(k))
    p += out(Csr.RastZn, 4); p += out(Csr.RastZf, 10); p += out(Csr.RastFragZ, 29)
    val samplePc = p.result().length
    if (!unit) p ++= sampleDepthsOnCore
    for (s <- 0 until 4) p += out(Csr.RastSampleZ0 + s, 11 + s)
    p += BigInt(0)                               // HALT
    (p.result(), samplePc)
  }
  val drawInstructions: Seq[BigInt] = draw(true)._1

  /** The first per-sample depth instruction; one-sample draws fetch a HALT here instead. */
  val drawSampleDepthPc: Int = draw(true)._2

  /** RAST's work: E0..E2 in r1..r3, Zn in r4 and Zf = 1 - Zn in r10, the barycentrics Ek / sum(E)
    * in r5..r7, FragCoord.w = sum(E) / |det| in r8 and FragCoord.z in r29. */
  private def planesOnCore: Seq[BigInt] = {
    val px = 30; val py = 31; val t = 9; val t2 = 10
    val R = BorgSetupRom.Record
    val p = Seq.newBuilder[BigInt]
    // E0, E1, E2, Zn, the four interleaved for the pipeline, r5..r8 their operands.
    val e = planeRegs.take(4)
    for (k <- 0 until 4) p += ld(5 + k, R.plane(k) + 1)
    for (k <- 0 until 4) p += FMUL_S(e(k), py, 5 + k)
    for (k <- 0 until 4) p += ld(5 + k, R.plane(k) + 2)
    for (k <- 0 until 4) p += FADD_S(e(k), e(k), 5 + k)
    for (k <- 0 until 4) p += ld(5 + k, R.plane(k))
    for (k <- 0 until 4) p += FMADD_S(e(k), px, 5 + k, e(k))
    p += FADD_S(8, 1, 2)           // 1/w = E0 + E1 + E2
    p += FADD_S(8, 8, 3)
    p += FRCP(t, 8)                      // 1 / sum(E), plus one Newton step
    p += FNEG(rs1 = 8, rd = t2)
    p += ld(5, R.One); p += FMADD_S(t2, t2, t, 5)
    p += FMADD_S(t, t, t2, t)
    for (k <- 0 until 3) p += FMUL_S(5 + k, planeRegs(k), t)
    p += ld(t2, R.InvDet); p += FMUL_S(8, 8, t2)
    p += ld(t2, R.DepthScale); p += FMUL_S(29, 4, t2)
    p += ld(t2, R.DepthOffset); p += FADD_S(29, 29, t2)
    p += ld(t, R.One); p += FSUB_S(t2, t, 4)       // Zf, r10's last write
    p.result()
  }
  /** Each sample's own depth, r11..r14: FragCoord.z + {d0, d1, -d1, -d0}. */
  private def sampleDepthsOnCore: Seq[BigInt] = {
    val R = BorgSetupRom.Record
    Seq(ld(11, R.SampleDepth), FADD_S(11, 29, 11), ld(12, R.SampleDepth + 1), FADD_S(12, 29, 12),
        ld(13, R.SampleDepth + 1), FSUB_S(13, 29, 13), ld(14, R.SampleDepth), FSUB_S(14, 29, 14))
  }
}
