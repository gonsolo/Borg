// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package borg

import chisel3._
import chisel3.util._

/** A sampler: [[BorgSampler]], or [[MiniSampler]] where cfg.miniSampler asks for one. */
trait SamplerUnit { def io: BorgSamplerIO }

/** The sampler for a chip that runs cube.c alone: RGBA8/BGRA8 UNORM/SRGB, nearest, level 0 and
  * layer 0, repeat or clamp. Lanes one after another, one multiplier. */
class MiniSampler(cfg: BorgConfig) extends Module with SamplerUnit {
  val io = IO(new BorgSamplerIO(cfg))
  private val N = cfg.fragLanes
  private val F = 24                                     // fraction bits of a coordinate

  private val sIdle :: sDesc :: sLane :: sMulX :: sMulY :: sRow :: sFetch :: sDec :: sResp :: Nil =
    Enum(9)
  private val st = RegInit(sIdle)
  private val req = Reg(new SamplerReq(N))
  private val lane = RegInit(0.U(log2Ceil(N).W))
  private val desc = Reg(Vec(5, UInt(32.W)))             // texture words 0-3, sampler word 0
  private val descOk = RegInit(false.B)
  private val descTex = Reg(UInt(32.W)); private val descSamp = Reg(UInt(32.W))
  private val k = RegInit(0.U(3.W))
  when(io.invalidate) { descOk := false.B }

  private val wM1 = desc(1)(15, 0); private val hM1 = desc(1)(27, 16)
  private val linear = desc(1)(30)
  private val fmt = desc(2)(19, 14)
  private val modeU = desc(4)(5, 3); private val modeV = desc(4)(8, 6)
  private def code(n: String) = TexFormat.byName(n).code.U
  private val isSrgb = fmt === code("R8G8B8A8_SRGB") || fmt === code("B8G8R8A8_SRGB")
  private val isBgra = fmt === code("B8G8R8A8_UNORM") || fmt === code("B8G8R8A8_SRGB")

  // u as signed fixed point with F fraction bits, saturated; then wrapped or clamped to [0, 1).
  private def fixed(u: UInt): UInt = {
    val e = u(30, 23); val m = Cat(1.U(1.W), u(22, 0))
    val sh = e.zext - (127 + 23 - F).S                   // m * 2^sh
    val mag = Mux(e === 0.U, 0.U, Mux(sh >= 8.S, ((BigInt(1) << (F + 8)) - 1).U,
      Mux(sh >= 0.S, (m.pad(F + 8) << sh(2, 0))(F + 7, 0),
        Mux(sh < -31.S, 0.U, (m.pad(F + 8) >> (-sh).asUInt(4, 0))(F + 7, 0)))))
    Mux(u(31), (0.U((F + 9).W) - mag), mag.pad(F + 9))   // F+9 bits two's complement
  }
  private def wrap(f: UInt, mode: UInt): UInt = {
    val neg = f(F + 8); val big = !neg && f(F + 7, F).orR
    Mux(mode === SamplerCtl.Repeat.U, f(F - 1, 0),
      Mux(neg, 0.U(F.W), Mux(big, ((BigInt(1) << F) - 1).U(F.W), f(F - 1, 0))))
  }

  private val mulA = Reg(UInt(32.W)); private val mulB = Reg(UInt(17.W))
  private val prod = mulA * mulB
  private val x = Reg(UInt(16.W)); private val y = Reg(UInt(16.W))
  private val rowOff = Reg(UInt(32.W))
  private val word = Reg(UInt(32.W))
  private val out = Reg(Vec(4, UInt(32.W)))
  private val c = RegInit(0.U(2.W))

  io.gpuMem.req := false.B; io.gpuMem.addr := 0.U; io.gpuMem.wr := false.B
  io.gpuMem.wdata := 0.U; io.gpuMem.wlen := 1.U; io.gpuMem.rlen := 0.U
  io.busy := st =/= sIdle
  io.prof := 0.U
  io.resp.valid := st === sResp
  io.resp.bits.lane := lane
  io.resp.bits.data := out
  io.done := st === sResp && io.respReady && lane === (N - 1).U

  private val la = req.lane(lane)
  private val srgbRom = VecInit(TexFormat.srgbToLinear.map(_.U(32.W)))
  switch(st) {
    is(sIdle) {
      when(io.req.valid) {
        req := io.req.bits; lane := 0.U; k := 0.U
        val hit = descOk && descTex === io.req.bits.texAddr && descSamp === io.req.bits.sampAddr
        st := Mux(hit, sLane, sDesc)
        descTex := io.req.bits.texAddr; descSamp := io.req.bits.sampAddr
      }
    }
    is(sDesc) {
      io.gpuMem.req := true.B
      io.gpuMem.addr := Mux(k === 4.U, descSamp, descTex + (k << 2))
      when(io.gpuMem.ready) {
        desc(k) := io.gpuMem.data; k := k + 1.U
        when(k === 4.U) { descOk := true.B; st := sLane }
      }
    }
    is(sLane) {
      when(!req.active(lane)) { out := VecInit(Seq.fill(4)(0.U(32.W))); st := sResp }
        .otherwise { mulA := wrap(fixed(la.u), modeU); mulB := wM1 +& 1.U; st := sMulX }
    }
    is(sMulX) {
      x := (prod >> F)(15, 0)
      mulA := wrap(fixed(la.v), modeV); mulB := hM1 +& 1.U; st := sMulY
    }
    is(sMulY) {
      val yy = (prod >> F)(15, 0); y := yy
      // tiled: tile row * tiles per row; linear: row * pitch
      mulA := Mux(linear, desc(3), (wM1 >> 2) +& 1.U)
      mulB := Mux(linear, yy, yy >> 2)
      st := sRow
    }
    is(sRow) { rowOff := prod(31, 0); st := sFetch }
    is(sFetch) {
      val tiled = desc(0) + (((rowOff + (x >> 2)) << 6) | (y(1, 0) << 4) | (x(1, 0) << 2))
      io.gpuMem.req := true.B
      io.gpuMem.addr := Mux(linear, desc(0) + rowOff + (x << 2), tiled)
      when(io.gpuMem.ready) { word := io.gpuMem.data; c := 0.U; st := sDec }
    }
    is(sDec) {
      val ch = Mux(isBgra && (c === 0.U || c === 2.U), 2.U - c, c)
      val b = (word >> (ch << 3))(7, 0)
      out(c) := Mux(isSrgb && c =/= 3.U, srgbRom(b), TexFormat.unormToFp32(b.pad(24), 8.U, Seq(8)))
      c := c + 1.U
      when(c === 3.U) { st := sResp }
    }
    is(sResp) {
      when(io.respReady) {
        lane := lane + 1.U
        st := Mux(lane === (N - 1).U, sIdle, sLane)
      }
    }
  }
}
