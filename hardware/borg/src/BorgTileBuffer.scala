// SPDX-FileCopyrightText: © 2025-2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package borg

import chisel3._
import chisel3.util._
import chisel3.experimental.BundleLiterals._

/** The 4x4 on-chip tile of RGB + Z, one SyncReadMem per sample, plus optional stencil, alpha and
  * extension planes on the same index. A clear takes 16 cycles. Index = x[1:0] | y[1:0] << 2.
  *
  * With two banks, each a whole tile, one tile renders into one bank while the flusher reads the
  * last tile from the other: every bank has its own read and write port. The clear and the
  * loader fill `fillBank`; render reads and writes name their bank, the flusher `flushBank`.
  * Each port's bank is the caller's to keep apart (BorgTileSequencer). With one bank the flusher
  * and the render side share the one read port, the flusher first.
  */
class BorgTileBufferIO(val dataBits: Int = 16, val samples: Int = 1,
                       val hasStencil: Boolean = false,
                       val hasAlpha: Boolean = false,
                       val zBits: Int = 16,
                       val hasExt: Boolean = false,
                       val banks: Int = 1) extends Bundle {
  val write = Flipped(new TileWriteIO(samples, zBits))
  val read  = Flipped(new TileReadIO(dataBits, samples, zBits))   // 2-cycle latency
  val clear = Flipped(new TileClearIO(zBits))
  val writeBank = Input(UInt(1.W))
  val readBank  = Input(UInt(1.W))
  val fillBank  = Input(UInt(1.W))   // the clear's and the loader's
  val load      = Input(new TileLoadWrite(zBits, samples))

  // The flusher's port and its planes, the same timing as `read`.
  val flush        = Flipped(new TileReadIO(dataBits, samples, zBits))
  val flushBank    = Input(UInt(1.W))
  val flushStencil = if (hasStencil) Some(Output(Vec(samples, UInt(8.W)))) else None
  val flushAlpha   = if (hasAlpha) Some(Output(Vec(samples, UInt(8.W)))) else None
  val flushExt     = if (hasExt) Some(Output(Vec(samples, UInt(32.W)))) else None

  // The extra planes stay off the shared Tile*IO bundles and reuse their index and clear.
  // Stencil has its own mask: it updates even for fragments the stencil or depth test discards.
  val stencilRead      = if (hasStencil) Some(Output(Vec(samples, UInt(8.W)))) else None
  val stencilWrite     = if (hasStencil) Some(Input(UInt(8.W))) else None
  val stencilWriteMask = if (hasStencil) Some(Input(UInt(samples.W))) else None
  val stencilClear     = if (hasStencil) Some(Input(UInt(8.W))) else None

  // UNORM8 destination alpha, written with colour; alphaWriteMask is colorWriteMask's A bit.
  val alphaRead      = if (hasAlpha) Some(Output(Vec(samples, UInt(8.W)))) else None
  val alphaWrite     = if (hasAlpha) Some(Input(UInt(8.W))) else None
  val alphaWriteMask = if (hasAlpha) Some(Input(Bool())) else None
  val alphaClear     = if (hasAlpha) Some(Input(UInt(8.W))) else None

  // RAW64's word 1 (word 0 rides colour and alpha): blending needs the whole pixel, so it cannot
  // split into two passes. Writes and clears reach it only while extActive.
  val extRead   = if (hasExt) Some(Output(Vec(samples, UInt(32.W)))) else None
  val extWrite  = if (hasExt) Some(Input(UInt(32.W))) else None
  val extActive = if (hasExt) Some(Input(Bool())) else None
  val extClear  = if (hasExt) Some(Input(UInt(32.W))) else None
}

class BorgTileBuffer(val dataBits: Int = 16, val samples: Int = 1,
                     val hasStencil: Boolean = false, val hasAlpha: Boolean = false,
                     val zBits: Int = 16, val hasExt: Boolean = false,
                     val banks: Int = 1) extends Module {
  require(banks == 1 || banks == 2)
  val io = IO(new BorgTileBufferIO(dataBits, samples, hasStencil, hasAlpha, zBits, hasExt, banks))

  // The far-plane clear value, 65504 (FP16 max) in either depth width.
  val FP16_MAX_DEPTH_VAL = 0x7BFF
  val FP16_MAX_DEPTH = (if (zBits == 32) 0x477FE000L else FP16_MAX_DEPTH_VAL.toLong).U(zBits.W)
  val TILE_SIZE = 16  // 4×4
  val SAMPLE_BITS = new ColorZ(dataBits, zBits).getWidth   // per sample, at the ports

  def decodeStored(bits: UInt): ColorZ = bits.asTypeOf(new ColorZ(dataBits, zBits))

  // Starts at 0, so the memories are cleared in the 16 cycles after reset; the reset clear
  // covers every bank.
  val clearCounter = RegInit(0.U(5.W))
  val clearing = clearCounter < TILE_SIZE.U
  val clearBank = RegInit(0.U(1.W))
  val clearAll  = RegInit(true.B)

  io.clear.busy := clearing

  // Latched at clear start: io.clear.color is valid only during the one-cycle request.
  // Reset to the far plane, so the reset clear does not reject every fragment.
  val clearInit = (new ColorZ(dataBits, zBits)).Lit(
    _.r -> 0.U, _.g -> 0.U, _.b -> 0.U, _.z -> FP16_MAX_DEPTH
  )
  val clearWord = RegInit(clearInit.asUInt)

  when(io.clear.en && !clearing) {
    clearCounter := 0.U
    clearWord    := io.clear.color.asUInt
    clearBank    := io.fillBank
    clearAll     := false.B
    if (BorgDebug.trace) printf("[TBUF] CLEAR-START bank=%d R=0x%x G=0x%x B=0x%x Z=0x%x\n",
      io.fillBank, io.clear.color.r, io.clear.color.g, io.clear.color.b, io.clear.color.z)
  }
  when(clearing) { clearCounter := clearCounter + 1.U }

  when(io.write.en && !clearing) {
    if (BorgDebug.trace) printf("[TBUF] WRITE bank=%d slot=%d cov=0x%x R=0x%x G=0x%x B=0x%x " +
      "Z=0x%x\n", io.writeBank, io.write.idx, io.write.coverage, io.write.data.r,
      io.write.data.g, io.write.data.b, io.write.data.z)
  }

  private def bankIs(sel: UInt, b: Int): Bool = if (banks == 1) true.B else sel === b.U

  /** One bank's memories; returns its held read data per plane. */
  private class Bank(b: Int) {
    val clearHere = clearing && (clearAll || clearBank === b.U)
    val loadHere  = io.load.en && bankIs(io.fillBank, b)
    val writeHere = bankIs(io.writeBank, b)
    // With one bank the flusher takes the shared port; with two it never reads the render bank.
    val flushHere = io.flush.en && bankIs(io.flushBank, b)
    val readHere  = io.read.en && bankIs(io.readBank, b)
    val rdEn   = (flushHere || readHere) && !clearHere
    val rdAddr = Mux(flushHere, io.flush.idx, io.read.idx)
    val rdDel  = RegNext(rdEn, false.B)
    val idx    = Mux(loadHere, io.load.idx, io.write.idx)
    def cov(s: Int): Bool = Mux(loadHere, io.load.coverage(s), io.write.coverage(s))
    val early = scala.collection.mutable.Map[String, UInt]()   // per plane: sample 0's next

    // One .write per memory, so it gets one write port and Vivado can build it from LUT RAM.
    // The clear wins over a write.
    def plane(name: String, width: Int, clearOn: Bool, clearData: UInt, wen: Int => Bool,
              data: UInt, init: UInt): Vec[UInt] = {
      val held = RegInit(VecInit(Seq.fill(samples)(init.pad(width))))
      val raw = VecInit((0 until samples).map { s =>
        val mem = SyncReadMem(TILE_SIZE, UInt(width.W))
        mem.suggestName(s"${name}Mems_${b}_$s")
        val doClear = clearHere && clearOn
        when(doClear || wen(s)) {
          mem.write(Mux(doClear, clearCounter(3, 0), idx), Mux(doClear, clearData, data))
        }
        mem.read(rdAddr, rdEn)
      })
      when(rdDel) { held := raw }
      early(name) = Mux(rdDel, raw(0), held(0))
      held
    }

    // One memory per sample, read together in one cycle. Not one Vec memory with a write mask:
    // CIRCT lowers that to an unmasked full-width write that clobbers uncovered samples.
    val rgbz = plane("rgbz", SAMPLE_BITS, true.B, clearWord,
      s => (loadHere || io.write.en && writeHere) && cov(s),
      Mux(loadHere, io.load.data.asUInt, io.write.data.asUInt), 0.U(SAMPLE_BITS.W))

    // Destination alpha for DST_ALPHA blend factors; RGBA8/BGRA8 flush it as the A channel.
    // The reset clear leaves an opaque destination.
    val alpha = Option.when(hasAlpha)(plane("alpha", 8, true.B, alphaClearReg.get,
      s => loadHere && cov(s) ||
        io.write.en && writeHere && cov(s) && io.alphaWriteMask.get,
      Mux(loadHere, io.load.alpha, io.alphaWrite.get), 0xFF.U(8.W)))

    // Stencil arrives with the colour/Z read the depth test already waits for.
    val stencil = Option.when(hasStencil)(plane("stencil", 8, true.B, stencilClearReg.get,
      s => loadHere && cov(s) || writeHere && !loadHere && io.stencilWriteMask.get(s),
      Mux(loadHere, io.load.stencil, io.stencilWrite.get), 0.U(8.W)))

    val ext = Option.when(hasExt)(plane("ext", 32, extClearOn, extClearReg,
      s => io.extActive.get && (loadHere && cov(s) ||
        io.write.en && writeHere && cov(s)),
      Mux(loadHere, io.load.ext, io.extWrite.get), 0.U(32.W)))
  }

  val alphaClearReg = Option.when(hasAlpha)(RegInit(0xFF.U(8.W)))
  val stencilClearReg = Option.when(hasStencil)(RegInit(0.U(8.W)))
  val extClearReg = RegInit(0.U(32.W))
  val extClearOn  = RegInit(false.B)
  when(io.clear.en && !clearing) {
    alphaClearReg.foreach(_ := io.alphaClear.get)
    stencilClearReg.foreach(_ := io.stencilClear.get)
    if (hasExt) {
      extClearReg := io.extClear.get
      extClearOn  := io.extActive.get
    }
  }

  private val bank = (0 until banks).map(new Bank(_))

  // Each port's data stays with the bank it last read.
  private val readSel  = RegEnable(io.readBank, io.read.en)
  private val flushSel = RegEnable(io.flushBank, io.flush.en)
  private def pick[T <: Data](sel: UInt, f: Bank => T): T =
    if (banks == 1) f(bank(0)) else Mux(sel.asBool, f(bank(1)), f(bank(0)))

  io.read.data  := pick(readSel, _.rgbz).map(decodeStored)
  io.flush.data := pick(flushSel, _.rgbz).map(decodeStored)
  io.read.early  := decodeStored(pick(readSel, _.early("rgbz")))
  io.flush.early := decodeStored(pick(flushSel, _.early("rgbz")))
  io.alphaRead.foreach(_ := pick(readSel, _.alpha.get))
  io.flushAlpha.foreach(_ := pick(flushSel, _.alpha.get))
  io.stencilRead.foreach(_ := pick(readSel, _.stencil.get))
  io.flushStencil.foreach(_ := pick(flushSel, _.stencil.get))
  io.extRead.foreach(_ := pick(readSel, _.ext.get))
  io.flushExt.foreach(_ := pick(flushSel, _.ext.get))

  when(io.read.en) {
    if (BorgDebug.trace) printf("[TBUF] READ-REQ bank=%d slot=%d\n", io.readBank, io.read.idx)
  }
}
