// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package borg

import chisel3._
import chisel3.util._

/** One side of a copy, as its list entry gives it, and the terms its walk keeps. */
class CopySide extends Bundle {
  val base  = UInt(32.W)
  val pitch = UInt(32.W)
  val slice = UInt(32.W)
  val tiled = Bool()
  val x0    = UInt(2.W)
  val y0    = UInt(2.W)
}

class BorgCopyEngineIO extends Bundle {
  val start = Flipped(Valid(UInt(GpuMemIO.AddrBits.W)))   // a copy list's address
  val busy  = Output(Bool())
  val mem   = new GpuMemIO
}

/** Runs a copy list (docs/B16_copy_engine.md). Each copy walks its region a chunk of up to four
  * bytes a cycle, in 4x4 tiles when a side is tiled, through a cache of four 64-byte source
  * blocks read in bursts and four 64-byte destination blocks written in bursts.
  */
class BorgCopyEngine(enabled: Boolean = true) extends Module {
  val io = IO(new BorgCopyEngineIO)

  private val Ways = 4
  private val DescWords = 13
  private val (sIdle :: sDesc :: sSetup :: sRun :: sFetch :: sEvict :: sMerge :: sWrite :: sFlush ::
    Nil) = Enum(9)
  private val state = RegInit(sIdle)
  private val after = Reg(UInt(state.getWidth.W))
  private val listPtr = Reg(UInt(32.W))
  private val desc = Reg(Vec(DescWords, UInt(32.W)))
  private val got = RegInit(0.U(5.W))

  private val ctrl = desc(0)
  private val lbs = Mux(ctrl(2, 0) > 4.U, 4.U, ctrl(2, 0))
  private val fill = ctrl(5)
  private def side(t: Int, b: Int, x: Int): CopySide = {
    val s = Wire(new CopySide)
    s.base := desc(b); s.pitch := desc(b + 1); s.slice := desc(b + 2)
    s.tiled := ctrl(t); s.x0 := ctrl(x + 1, x); s.y0 := ctrl(x + 3, x + 2)
    s
  }
  private val src = side(3, 3, 8)
  private val dst = side(4, 6, 12)
  private val w = desc(1)(15, 0)
  private val h = desc(1)(31, 16)
  private val d = desc(2)(15, 0)

  // The walk: slice z, strip from row v0, column from u0, then row yy, texel xx and word k.
  private val z, v0, u0, xx = Reg(UInt(16.W))
  private val yy = Reg(UInt(2.W))
  private val k = Reg(UInt(2.W))
  private val walked = RegInit(true.B)
  private val tm = src.tiled || dst.tiled
  private val px = Mux(dst.tiled, dst.x0, src.x0)
  private val py = Mux(dst.tiled, dst.y0, src.y0)
  private val cw = {
    val nom = Mux(tm, Mux(u0 === 0.U, 4.U - px, 4.U), w)
    Mux(nom < w - u0, nom, w - u0)
  }
  private val sh = {
    val nom = Mux(tm, Mux(v0 === 0.U, 4.U - py, 4.U), 1.U)
    Mux(nom < h - v0, nom, h - v0)(2, 0)
  }
  private val kLast = Mux(lbs === 4.U, 3.U, Mux(lbs === 3.U, 1.U, 0.U))
  private val bytes = Mux(lbs >= 2.U, "b1111".U(4.W), Mux(lbs === 1.U, "b0011".U, "b0001".U))

  // Per side: the slice's and the strip's offsets, the strip's row within its tile, pitch x 2..4.
  private class Terms extends Bundle {
    val slice = UInt(32.W); val strip = UInt(32.W); val ph = UInt(2.W)
    val p2 = UInt(32.W); val p3 = UInt(32.W); val p4 = UInt(32.W)
  }
  private val terms = Reg(Vec(2, new Terms))
  private val sides = Seq(src, dst)

  private def address(s: CopySide, t: Terms): UInt = {
    val u = u0 + xx
    val lin = (Mux(yy(1), Mux(yy(0), t.p3, t.p2), Mux(yy(0), s.pitch, 0.U)) +
      (u << lbs) + (k << 2))(31, 0)
    val x = s.x0 +& u
    val y = t.ph +& yy
    val lcb = Mux(lbs > 3.U, 3.U, lbs)
    val til = (Mux(y(2), s.pitch, 0.U) + ((x >> 2) << (lbs +& 4.U)) +
      (Cat(y(1, 0), x(1, 0)) << lcb) + Cat(k(1), 0.U(4.W), k(0), 0.U(2.W)))(31, 0)
    s.base + t.slice + t.strip + Mux(s.tiled, til, lin)
  }

  // The chunk in hand: its source and destination address and word of the fill pattern.
  private val curV = RegInit(false.B)
  private val curSrc, curDst = Reg(UInt(32.W))
  private val curK = Reg(UInt(2.W))
  private val consume = WireDefault(false.B)
  private val running = state === sRun

  when(running && (!curV || consume) && !walked) {
    curV := true.B
    curSrc := address(src, terms(0)); curDst := address(dst, terms(1)); curK := k
    when(k =/= kLast) { k := k + 1.U }
      .otherwise {
        k := 0.U
        when(xx +& 1.U < cw) { xx := xx + 1.U }
          .otherwise {
            xx := 0.U
            when(yy +& 1.U < sh) { yy := yy + 1.U }
              .otherwise {
                yy := 0.U
                when(u0 +& cw < w) { u0 := u0 + cw }
                  .otherwise {
                    u0 := 0.U
                    when(v0 +& sh < h) {
                      v0 := v0 + sh
                      for ((s, t) <- sides.zip(terms)) {
                        val y = t.ph +& sh
                        val lin = MuxLookup(sh, t.p4)(Seq(1.U -> s.pitch, 2.U -> t.p2, 3.U -> t.p3))
                        t.strip := t.strip + Mux(s.tiled, Mux(y(3, 2) =/= 0.U, s.pitch, 0.U), lin)
                        t.ph := y(1, 0)
                      }
                    }.otherwise {
                      v0 := 0.U
                      when(z +& 1.U < d) {
                        z := z + 1.U
                        for ((s, t) <- sides.zip(terms)) {
                          t.slice := t.slice + s.slice; t.strip := 0.U; t.ph := s.y0
                        }
                      }.otherwise { walked := true.B }
                    }
                  }
              }
          }
      }
  }.elsewhen(consume) { curV := false.B }

  // Source blocks.
  private val rMem = Mem(Ways * 16, UInt(32.W))
  private val rTag = Reg(Vec(Ways, UInt(26.W)))
  private val rOk  = RegInit(VecInit(Seq.fill(Ways)(false.B)))
  private val rPtr = RegInit(0.U(2.W))
  // Destination blocks: their bytes, which of them the copies wrote, round-robin allocation.
  private val wMem   = Mem(Ways * 16, Vec(4, UInt(8.W)))
  private val wTag   = Reg(Vec(Ways, UInt(26.W)))
  private val wUsed  = RegInit(VecInit(Seq.fill(Ways)(false.B)))
  private val wValid = Reg(Vec(Ways, UInt(64.W)))
  private val wPtr   = RegInit(0.U(2.W))
  private val blk    = Reg(UInt(26.W))
  private val e      = Reg(UInt(2.W))
  private val hs, he = Reg(UInt(5.W))
  private val beat   = Reg(UInt(5.W))

  private val rHits = VecInit((0 until Ways).map(i => rOk(i) && rTag(i) === curSrc(31, 6)))
  private val wHits = VecInit((0 until Ways).map(i => wUsed(i) && wTag(i) === curDst(31, 6)))
  private val rHit = fill || rHits.asUInt.orR
  private val wHit = wHits.asUInt.orR
  private val pattern = VecInit(desc.slice(9, 13))(Mux(lbs >= 2.U, curK, 0.U))
  private val word = Mux(fill, pattern, rMem(Cat(OHToUInt(rHits), curSrc(5, 2))))
  private val chunk = Mux(fill, pattern, word >> Cat(curSrc(1, 0), 0.U(3.W)))
  private val shifted = (chunk << Cat(curDst(1, 0), 0.U(3.W)))(31, 0)
  private val lanes = (bytes << curDst(1, 0))(3, 0)
  // One write port, so the destination blocks fit a LUT RAM.
  private val wAddr = WireDefault(0.U(6.W))
  private val wData = WireDefault(0.U(32.W))
  private val wMask = WireDefault(0.U(4.W))
  when(wMask =/= 0.U) {
    wMem.write(wAddr, VecInit((0 until 4).map(i => wData(8 * i + 7, 8 * i))), wMask.asBools)
  }

  io.mem.req   := false.B
  io.mem.wr    := false.B
  io.mem.addr  := 0.U
  io.mem.rlen  := 0.U
  io.mem.wlen  := 1.U
  io.mem.wdata := 0.U
  private val arrived = io.mem.rvalid || io.mem.ready
  // A read of `n` words from `at`, word `got` next: done once the last arrived.
  private def burst(at: UInt, n: Int)(put: UInt => Unit)(done: => Unit): Unit = {
    io.mem.req  := true.B
    io.mem.addr := at + Cat(got, 0.U(2.W))
    io.mem.rlen := n.U - got
    when(arrived) {
      put(got)
      got := got + 1.U
      when(io.mem.ready && got === (n - 1).U) { got := 0.U; done }
    }
  }

  io.busy := state =/= sIdle
  switch(state) {
    is(sIdle) {
      when(io.start.valid) { listPtr := io.start.bits; got := 0.U; state := sDesc }
    }
    is(sDesc) {
      burst(listPtr, DescWords)(i => desc(i) := io.mem.data)(state := sSetup)
    }
    is(sSetup) {
      for ((s, t) <- sides.zip(terms)) {
        t.slice := 0.U; t.strip := 0.U; t.ph := s.y0
        t.p2 := s.pitch << 1; t.p3 := s.pitch + (s.pitch << 1); t.p4 := s.pitch << 2
      }
      z := 0.U; v0 := 0.U; u0 := 0.U; xx := 0.U; yy := 0.U; k := 0.U
      walked := w === 0.U || h === 0.U || d === 0.U
      state := Mux(ctrl(31), sRun, sIdle)
    }
    is(sRun) {
      when(curV) {
        when(rHit && (wHit || !wUsed(wPtr))) {
          val at = Mux(wHit, OHToUInt(wHits), wPtr)
          wAddr := Cat(at, curDst(5, 2)); wData := shifted; wMask := lanes
          val mask = (lanes << Cat(curDst(5, 2), 0.U(2.W)))(63, 0)
          when(wHit) { wValid(at) := wValid(at) | mask }.otherwise {
            wTag(at) := curDst(31, 6); wUsed(at) := true.B; wValid(at) := mask; wPtr := wPtr + 1.U
          }
          consume := true.B
        }.elsewhen(!rHit) {
          blk := curSrc(31, 6); rOk(rPtr) := false.B; state := sFetch
        }.otherwise {
          e := wPtr; after := sRun; state := sEvict
        }
      }.elsewhen(walked) { state := sFlush }
    }
    is(sFetch) {
      burst(Cat(blk, 0.U(6.W)), 16)(i => rMem.write(Cat(rPtr, i(3, 0)), io.mem.data)) {
        rTag(rPtr) := blk; rOk(rPtr) := true.B; rPtr := rPtr + 1.U; state := sRun
      }
    }
    is(sEvict) {
      // The halfwords from the first byte written to the last; a gap is read in first.
      val v = wValid(e)
      val first = PriorityEncoder(v)
      val last = 63.U - PriorityEncoder(Reverse(v))
      val span = VecInit((0 until 64).map(i => i.U(6.W) >= Cat(first(5, 1), 0.U(1.W)) &&
        i.U(6.W) <= Cat(last(5, 1), 1.U(1.W)))).asUInt
      hs := first(5, 1); he := last(5, 1); beat := 0.U; got := 0.U
      state := Mux((span & ~v) =/= 0.U, sMerge, sWrite)
    }
    is(sMerge) {
      burst(Cat(wTag(e), 0.U(6.W)), 16) { i =>
        val keep = (wValid(e) >> Cat(i(3, 0), 0.U(2.W)))(3, 0)
        wAddr := Cat(e, i(3, 0)); wData := io.mem.data; wMask := ~keep
      }(state := sWrite)
    }
    is(sWrite) {
      val hw = hs + beat
      val wd = wMem(Cat(e, hw(4, 1)))
      io.mem.wr    := true.B
      io.mem.addr  := Cat(wTag(e), hs, 0.U(1.W))
      io.mem.wlen  := he -& hs +& 1.U
      io.mem.wdata := Mux(hw(0), Cat(wd(3), wd(2)), Cat(wd(1), wd(0)))
      when(io.mem.waccept) { beat := beat + 1.U }
      when(io.mem.ready) { wUsed(e) := false.B; state := after }
    }
    is(sFlush) {
      // Every block written out and the source blocks forgotten: the next copy may read them.
      when(wUsed.asUInt.orR) {
        e := PriorityEncoder(wUsed.asUInt); after := sFlush; state := sEvict
      }.otherwise {
        rOk.foreach(_ := false.B); wPtr := 0.U; rPtr := 0.U
        listPtr := listPtr + 64.U; got := 0.U; state := sDesc
      }
    }
  }
  // Without one: never busy, off the memory port; the logic above goes unused.
  if (!enabled) { io.busy := false.B; io.mem.req := false.B; io.mem.wr := false.B }
}
