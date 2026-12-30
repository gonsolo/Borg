// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package borg.bounds

import borg.{BlendConfig, BorgBlend, Rgba8}
import chisel3._
import chisel3.util._
import _root_.circt.stage.ChiselStage

class SrcDst extends Bundle { val src = new Rgba8; val dst = new Rgba8 }

class BlendPipeIO extends Bundle {
  val cfg = Input(new BlendConfig)
  val in  = Flipped(Valid(new SrcDst))
  val out = Valid(new Rgba8)
}

class PostTransformCacheIO(words: Int) extends Bundle {
  val lookup = Input(Valid(UInt(32.W)))               // vertex index
  val hit    = Output(Bool())
  val data   = Output(Vec(words, UInt(32.W)))         // the hit's outputs, a cycle later
  val fill   = Input(Valid(Vec(words, UInt(32.W))))   // the missed vertex's outputs
  val clear  = Input(Bool())                          // a new draw or instance
}

/** A fixed RGBA8 blender at one pixel per cycle, three stages: Vulkan's factors and ops in UNORM8,
  * as BorgBlend, and the write mask. Only for its area; Borg does not instantiate it. */
class BlendPipe extends Module {
  val io = IO(new BlendPipeIO)
  private def comp(c: Rgba8) = Seq(c.r, c.g, c.b, c.a)
  private val cfg = RegNext(io.cfg)
  private val s0  = RegNext(io.in.bits)
  private val v0  = RegNext(io.in.valid, false.B)
  // Stage 1: factors and products, t = x * f + 128.
  private val src = comp(s0.src); private val dst = comp(s0.dst)
  private def terms(ch: Int) = {
    val (sf, df) = if (ch == 3) (cfg.srcAlphaFactor, cfg.dstAlphaFactor)
      else (cfg.srcColorFactor, cfg.dstColorFactor)
    val f = (sel: UInt) => BorgBlend.factor(sel, ch, s0.src, s0.dst, cfg.constant)
    Seq(src(ch) * f(sf) +& 128.U, dst(ch) * f(df) +& 128.U)
  }
  private val t  = RegNext(VecInit((0 until 4).map(ch => VecInit(terms(ch)))))
  private val s1 = RegNext(s0); private val v1 = RegNext(v0, false.B)
  // Stage 2: round, the op, enable and write mask.
  private def round(x: UInt) = ((x +& (x >> 8)) >> 8)(7, 0)
  private val out = (0 until 4).map { ch =>
    val op = if (ch == 3) cfg.alphaOp else cfg.colorOp
    val s = comp(s1.src)(ch); val d = comp(s1.dst)(ch)
    val b = Mux(cfg.enable, BorgBlend.applyOp(op, round(t(ch)(0)), round(t(ch)(1)), s, d), s)
    Mux(cfg.colorWriteMask(ch), b, d)
  }
  io.out.valid := RegNext(v1, false.B)
  io.out.bits  := RegNext(Cat(out).asTypeOf(new Rgba8))
}

/** A post-transform vertex cache: `entries` vertices of `words` 32-bit outputs (clip position and
  * varyings), tagged by vertex index, FIFO replacement, cleared per instance. For its area. */
class PostTransformCache(entries: Int, words: Int) extends Module {
  val io = IO(new PostTransformCacheIO(words))
  private val tags  = Reg(Vec(entries, UInt(32.W)))
  private val valid = RegInit(VecInit(Seq.fill(entries)(false.B)))
  private val mem   = SyncReadMem(entries, Vec(words, UInt(32.W)))
  private val next  = RegInit(0.U(log2Ceil(entries).W))
  private val pend  = RegInit(0.U(32.W))
  private val hits = (0 until entries).map(i => valid(i) && tags(i) === io.lookup.bits)
  io.hit  := io.lookup.valid && hits.reduce[Bool](_ || _)
  io.data := mem.read(OHToUInt(hits), io.lookup.valid)
  when(io.lookup.valid && !io.hit) { pend := io.lookup.bits }
  when(io.fill.valid) {
    mem.write(next, io.fill.bits)
    tags(next) := pend; valid(next) := true.B; next := next + 1.U
  }
  when(io.clear) { valid.foreach(_ := false.B); next := 0.U }
}

/** mill hardware.borg.test.runMain borg.bounds.BoundUnitsMain <out dir> */
object BoundUnitsMain {
  def main(args: Array[String]): Unit = {
    val out = args.headOption.getOrElse("out/bounds")
    val opts = Array("-O=release", "--disable-all-randomization",
      "--lowering-options=disallowLocalVariables,disallowPackedArrays,noAlwaysComb")
    def emit(name: String, gen: => RawModule): Unit =
      ChiselStage.emitSystemVerilogFile(gen, Array("--target-dir", s"$out/$name"), opts)
    emit("BlendPipe", new BlendPipe)
    emit("BorgBlendUnit", new borg.BorgBlendUnit)
    for (n <- Seq(16, 32); w <- Seq(12, 16)) emit(s"PtCache${n}x$w", new PostTransformCache(n, w))
  }
}
