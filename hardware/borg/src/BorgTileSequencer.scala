// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package borg

import chisel3._
import chisel3.util._

/** Pass 2 of BorgSequencer: walks every tile, reads its bin list and the
  * per-triangle records Pass 1 wrote to DRAM (through a 2-way setup cache over
  * the uniform pages), rasterizes, and flushes. */
class BorgTileSequencerIO(val cfg: BorgConfig) extends Bundle {
  val start = Input(Bool())
  val fsm   = Output(UInt(5.W))
  val traceTile  = Output(UInt(32.W))   // tile y, x
  val traceState = Output(UInt(32.W))   // the draw whose state the registers hold
  val done  = Output(Bool())
  val busy  = Output(Bool())
  // Toggled by the wrapper once per frame; indexes the per-buffer dirty bits.

  val mmio    = new SeqMmioIO(cfg)
  val binner  = new SeqBinnerIO(cfg)  // only countReadAddr/countReadEn/countReadData used
  val flusher = new SeqFlusherIO
  val iter    = new SeqIteratorIO(cfg.coordWidth, cfg.uniformPages, cfg.contexts)
  val dma     = new SeqDmaIO(cfg)

  val covDelta = if (cfg.samples > 1)
    Some(Output(Vec(cfg.coveragePlanesStored, Vec(2, UInt(cfg.totalBits.W))))) else None
  val frontFacingOverride = Output(Bool())
  // Advances only once the triangle's pixels have drained, so it names the
  // triangle every tested fragment belongs to.
  val curTriIndex = Output(UInt(16.W))
  // The current triangle's varyings (record word 48), for FATTR; the dispatcher
  // drains before the next triangle is selected, so each fragment sees its own.
  val attrBase = Output(UInt(GpuMemIO.AddrBits.W))
  // Top or left edges (inward normal (a, b): a > 0, or a == 0 and b > 0) own
  // samples exactly on them, so a shared edge is covered once.
  val topLeft = Output(Vec(3, Bool()))
  // The tile renders once per colour attachment.
  val attPass = Output(UInt(3.W))

  val uniformWrite     = new MemWritePort(cfg.unifAddrBits, cfg.totalBits)
  val uniformWritePage = Output(UInt(cfg.pageBits.W))

  // Render lists: a triangle whose state block (record meta word) differs from
  // the registers' has it played before it is rasterized.
  val listMode = Input(Bool())
  // A partial render (docs/B11_partial_render.md) draws only the triangles below this.
  val triLimit = Input(UInt(17.W))
  val playReq  = Output(Bool())
  val playAddr = Output(UInt(GpuMemIO.AddrBits.W))
  val playDone = Input(Bool())
  // A list's fragment shaders run from DRAM through the I-cache: the code base, and setting it.
  val codeBase    = Input(UInt(GpuMemIO.AddrBits.W))
  val setCodeBase = Valid(UInt(GpuMemIO.AddrBits.W))
  // A list's draw contexts: the one new quads take, and the copy of the registers into one.
  val ctx    = Output(UInt(cfg.ctxBits.W))
  val ctxCtl = Output(new DrawContextIO(cfg))
}

class BorgTileSequencer(val cfg: BorgConfig = BorgConfig.Nexys) extends Module {
  val io = IO(new BorgTileSequencerIO(cfg))

  val nStates = 23
  val states = Enum(nStates)
  val (sIdle :: sWaitDMA :: sLoadRastShader :: sLoadFragShader :: sLoadFsConst :: sStartPass2 ::
       sReadBinCount :: sClearTile :: sLoadTile ::
       sReadBinEntry :: sWaitBinEntry :: sLoadTriSetup :: sLoadCovDelta ::
       sEnqueueTile :: sIteratePixels :: sWaitRast :: sWaitFlush :: sWaitFlushSync ::
       sNextBinTri :: sNextRenderTile :: _) = states
  // (A pattern binds at most 22 names.) Render lists: play a state block; back to the triangle.
  val sPlayState = states(20); val sResumeTri = states(21)
  val sEndPass = states(22)   // the last flush
  val state = RegInit(sIdle)
  io.fsm := state

  val nextAfterDMA = RegInit(sIdle)
  // Depth, stencil and the occlusion count are the same every pass; Borg.scala
  // stores the former only in the last pass and counts the latter in the first.
  val attPass = RegInit(0.U(3.W))

  val tileX = RegInit(0.U(cfg.coordWidth.W))
  val tileY = RegInit(0.U(cfg.coordWidth.W))

  val binTriIdx    = RegInit(0.U(10.W))
  val binTriCount  = RegInit(0.U(10.W))
  val binEntryData = RegInit(0.U(16.W))  // triangle index read from the bin list
  val clearCounter = RegInit(0.U(5.W))

  // Word count of the record snoop, reused for the covDelta snoop.
  val setupLoadIdx = RegInit(0.U(6.W))

  // Setup cache: tagReg(p) is the triangle resident in uniform page p
  // (0xFFFF = invalid); a miss takes the first page from cacheVictim on that no quad in flight
  // reads, round robin.
  private val setupPages = cfg.uniformPages
  val tagReg      = RegInit(VecInit(Seq.fill(setupPages)("hFFFF".U(16.W))))
  private val covDeltaWords = 2 * cfg.coveragePlanesStored
  // Per-page facing flag (meta word bit 1), restored on a cache hit.
  val backFacingReg = RegInit(VecInit(Seq.fill(setupPages)(false.B)))
  // Render lists: state block word address per page, of the selected
  // triangle, and of what the registers hold now (0 = none yet).
  private val stateBits = GpuMemIO.AddrBits - 2
  val stateCache = Reg(Vec(setupPages, UInt(stateBits.W)))
  val triState   = RegInit(0.U(stateBits.W))
  val curState   = RegInit(0.U(stateBits.W))
  io.traceTile  := Cat(tileY, tileX)
  io.traceState := curState
  val resumeTri  = RegInit(false.B)      // the shader reload under way is a state switch
  val savedPage  = RegInit(0.U(cfg.pageBits.W))
  // The fragment shader in IMEM this pass: a state switch to the same one skips the reload.
  private val fsValid = RegInit(false.B)
  private val fsAddr  = Reg(chiselTypeOf(io.mmio.fragShaderAddr))
  private val fsLen   = Reg(chiselTypeOf(io.mmio.fragShaderLen))
  // Render lists: draw contexts (docs/07_tbr.md). Each holds a state block's registers, code base
  // and, in the uniform page of its number, constants; quads carry curCtx. A switch to a held
  // state is free, another loads the next context no quad carries, round robin.
  private val K = cfg.contexts
  private val ctxOk    = RegInit(VecInit(Seq.fill(K)(false.B)))
  private val ctxState = Reg(Vec(K, UInt(stateBits.W)))
  private val ctxBase  = Reg(Vec(K, UInt(GpuMemIO.AddrBits.W)))
  private val fcOk     = RegInit(VecInit(Seq.fill(K)(false.B)))   // the page's constants: fcBase's
  private val fcBase   = Reg(Vec(K, chiselTypeOf(io.mmio.fsConstBase)))
  private val curCtx   = RegInit(0.U(cfg.ctxBits.W))
  private val loadCtx  = RegInit(0.U(cfg.ctxBits.W))
  private val ctxNext  = RegInit(0.U(cfg.ctxBits.W))
  private def wrapCtx(c: UInt): UInt = if (K == 1) 0.U else c(log2Ceil(K) - 1, 0)
  val cacheVictim = RegInit(0.U(cfg.pageBits.W))
  val covDeltaCache = if (cfg.samples > 1)
    Some(RegInit(VecInit(Seq.fill(setupPages)(
      VecInit(Seq.fill(covDeltaWords)(0.U(cfg.totalBits.W))))))) else
      None
  // Pixels of the previous triangle still drain after uniformPage changes, so
  // the *Active registers are latched once per triangle selection instead of
  // read live from the per-page caches.
  val topLeftCache  = Reg(Vec(setupPages, Vec(3, Bool())))
  val topLeftActive = RegInit(VecInit(Seq.fill(3)(true.B)))
  val planeA = Reg(Vec(3, UInt(2.W)))   // a: {negative, zero}
  val covDeltaActive = if (cfg.samples > 1)
    Some(RegInit(VecInit(Seq.fill(covDeltaWords)(0.U(cfg.totalBits.W))))) else None

  // Two-sided stencil picks front or back ops with it.
  val triIsBackFacing = RegInit(false.B)

  val uniformPage = RegInit(0.U(cfg.pageBits.W))
  private val pageIdx = if (setupPages ==1) 0.U(0.W) else uniformPage

  // Registered tileComplete breaks the loop advance -> tileComplete ->
  // iteratePixels -> advance; a pixel takes many cycles, so the lag is harmless.
  val clearTileComplete = RegInit(false.B)
  val loadStarted = RegInit(false.B)
  val tileCompleteLatch = RegInit(false.B)
  when(clearTileComplete) {
    tileCompleteLatch := false.B
    clearTileComplete := false.B
  }.otherwise {
    tileCompleteLatch := io.iter.complete
  }

  private val tileBits = log2Ceil(cfg.maxBinTiles)

  // Tile banks: a tile renders into `bank` while the one before drains and flushes from the
  // other. One rendered tile waits at a time; its flush starts once its bank has no quads left.
  // One bank, or a tile that renders once per colour attachment, waits for its flush.
  val bank       = RegInit(0.U(1.W))
  val pend       = RegInit(false.B)
  val pendBank   = RegInit(0.U(1.W))
  val pendOffset = Reg(UInt(GpuMemIO.AddrBits.W))
  val flushBank  = RegInit(0.U(1.W))
  private val overlap = (cfg.tileBanks > 1).B && io.mmio.attCount === 1.U

  val dmaDescReg = RegInit(0.U.asTypeOf(new DMADescriptor))

  // Tile index * 32 bytes (16 RGB565/D16 pixels); Borg.scala adds the
  // attachment base and scales for 4-byte formats.
  private val tileOffset = ((((tileY >> 2) +& io.mmio.fbOriginY) * io.mmio.fbPitch) +
    ((tileX >> 2) +& io.mmio.fbOriginX)) << 5

  wireOutputDefaults()
  wireFsm()
  wireSnoops()
  wireFlush()

  /** Starts the waiting tile's flush; the loader's start has the tile offset that cycle. */
  private def wireFlush(): Unit = {
    val launch = pend && !io.iter.bankBusy(pendBank) && !io.flusher.busy && !io.flusher.loadStart
    when(launch) {
      pend      := false.B
      flushBank := pendBank
    }
    io.flusher.trigger    := launch
    io.flusher.tileOffset := Mux(launch, pendOffset, tileOffset)
    io.flusher.flushBank  := Mux(launch, pendBank, Mux(state === sIdle, bank, flushBank))
  }

  /** The bank is the tile's to clear once the flusher no longer reads it. */
  private def bankFree: Bool =
    !(pend && pendBank === bank) && !(io.flusher.busy && flushBank === bank)

  private def wireOutputDefaults(): Unit = {
    io.busy := state =/= sIdle
    io.done := false.B

    io.covDelta.foreach { cd =>
      val active = covDeltaActive.get
      for (e <- 0 until cfg.coveragePlanesStored; k <- 0 until 2) {
        // setupShort leaves the depth plane's deltas unwritten in the record
        cd(e)(k) := Mux(io.mmio.singleSample, 0.U, active(2 * e + k))
      }
    }
    io.frontFacingOverride := !triIsBackFacing
    io.curTriIndex := binEntryData
    io.attPass := attPass
    io.attrBase := (io.mmio.setupBase +& (binEntryData << setupStrideShift) +& (48 * 4).U)(
        GpuMemIO.AddrBits - 1, 0)
    io.topLeft := topLeftActive

    io.dma.start := false.B
    io.dma.desc  := dmaDescReg
    io.setCodeBase.valid := false.B
    io.setCodeBase.bits  := io.mmio.fragShaderAddr - 4.U
    io.ctx := curCtx
    io.ctxCtl.write.valid := false.B
    io.ctxCtl.write.bits  := loadCtx
    io.ctxCtl.held        := io.listMode && state =/= sIdle

    io.uniformWrite.en   := false.B
    io.uniformWrite.addr := 0.U
    io.uniformWrite.data := 0.U
    io.uniformWritePage  := uniformPage

    io.playReq  := false.B
    io.playAddr := Cat(triState, 0.U(2.W))

    io.iter.clear         := false.B
    io.iter.enqueue.valid := false.B
    io.iter.enqueue.bits.x := tileX
    io.iter.enqueue.bits.y := tileY
    io.iter.iterate       := false.B
    io.flusher.loadStart  := false.B
    io.flusher.bank       := bank

    // BorgDrawWalker owns the write side of SeqBinnerIO.
    io.binner.start       := false.B
    io.binner.triIndex    := 0.U
    io.binner.bbox.min.x  := 0.U
    io.binner.bbox.min.y  := 0.U
    io.binner.bbox.max.x  := 0.U
    io.binner.bbox.max.y  := 0.U
    io.binner.test        := false.B
    io.binner.planes      := DontCare
    io.binner.clearCounts := false.B
    io.binner.countReadAddr := 0.U
    io.binner.countReadEn   := false.B
  }

  private def wireFsm(): Unit = {
    switch(state) {
      is(sIdle)            { handleIdle() }
      is(sWaitDMA)         { handleWaitDMA() }
      is(sLoadRastShader)  { handleLoadRastShader() }
      is(sLoadFragShader)  { handleLoadFragShader() }
      is(sLoadFsConst)     { handleLoadFsConst() }
      is(sStartPass2)      { handleStartPass2() }
      is(sReadBinCount)    { handleReadBinCount() }
      is(sClearTile)       { handleClearTile() }
      is(sLoadTile)        { handleLoadTile() }
      is(sReadBinEntry)    { handleReadBinEntry() }
      is(sWaitBinEntry)    { handleWaitBinEntry() }
      is(sLoadTriSetup)    { handleLoadTriSetup() }
      is(sLoadCovDelta)    { handleLoadCovDelta() }
      is(sEnqueueTile)     { handleEnqueueTile() }
      is(sIteratePixels)   { handleIteratePixels() }
      is(sWaitRast)        { handleWaitRast() }
      is(sNextBinTri)      { handleNextBinTri() }
      is(sWaitFlush)       { handleWaitFlush() }
      is(sWaitFlushSync)   { handleWaitFlushSync() }
      is(sNextRenderTile)  { handleNextRenderTile() }
      is(sPlayState)       {
        io.ctxCtl.write.valid := io.playDone
        when(io.playDone) { state := sLoadFragShader }
      }
      is(sResumeTri)       {
        uniformPage := savedPage; resumeTri := false.B
        ctxOk(loadCtx) := true.B; ctxState(loadCtx) := curState; curCtx := loadCtx
        state := sEnqueueTile
      }
      is(sEndPass)         { handleEndPass() }
    }
  }

  private def handleIdle(): Unit = {
    when(io.start) {
      tagReg.foreach(_ := "hFFFF".U)
      cacheVictim := 0.U
      curState    := 0.U
      resumeTri   := false.B
      fsValid     := false.B
      ctxOk.foreach(_ := false.B); fcOk.foreach(_ := false.B)
      curCtx := 0.U; loadCtx := 0.U; ctxNext := 0.U
      // A render list loads each state's fragment shader at its first triangle.
      state       := Mux(io.listMode, sStartPass2, sLoadRastShader)
    }
  }

  private def handleWaitDMA(): Unit = {
    when(!io.dma.busy) {
      state := nextAfterDMA
    }
  }

  private def handleLoadRastShader(): Unit = {
    // The raster shader is a ROM (BorgRasterRom); nothing to load.
    state := sLoadFragShader
  }

  private def handleLoadFragShader(): Unit = {
    val desc = Wire(new DMADescriptor)
    desc.baseAddr := io.mmio.fragShaderAddr
    desc.length   := io.mmio.fragShaderLen
    desc.dest     := 0.U  // dest=0 -> IMEM
    desc.offset   := 1.U  // BORG_IMEM_FRAG_OFFSET

    // A list's shaders share one code base, each at its own FRAG_PC: only a new base flushes,
    // once no quad runs the old code.
    val base = io.mmio.fragShaderAddr - 4.U
    when(io.listMode) {
      val newBase = !fsValid || io.codeBase =/= base
      when(!newBase || io.iter.dispatcherIdle) {
        io.setCodeBase.valid := newBase
        ctxBase(loadCtx) := base
        fsValid := true.B
        state   := sLoadFsConst
      }
    }.elsewhen(fsValid && fsAddr === io.mmio.fragShaderAddr && fsLen === io.mmio.fragShaderLen) {
      state := sLoadFsConst
    }.otherwise {
      fsValid      := true.B
      fsAddr       := io.mmio.fragShaderAddr
      fsLen        := io.mmio.fragShaderLen
      dmaDescReg   := desc
      io.dma.desc  := desc
      io.dma.start := true.B
      nextAfterDMA := sLoadFsConst
      state        := sWaitDMA
    }
  }

  /** The fragment constant window, into the draw context's page, which the fragment shaders read
    * it from; the record DMA only writes the words below it. */
  private def handleLoadFsConst(): Unit = {
    val first = BorgSetupRom.Record.FsConstFirst
    val desc = Wire(new DMADescriptor)
    desc.baseAddr := io.mmio.fsConstBase
    desc.length   := (32 - first).U
    desc.dest     := 1.U                      // uniforms, page = uniformPage
    desc.offset   := first.U
    uniformPage   := loadCtx
    val afterFs = Mux(resumeTri, sResumeTri, sStartPass2)
    when(io.mmio.fsConstBase === 0.U || fcOk(loadCtx) && fcBase(loadCtx) === io.mmio.fsConstBase) {
      state := afterFs
    }.otherwise {
      fcOk(loadCtx)   := true.B
      fcBase(loadCtx) := io.mmio.fsConstBase
      dmaDescReg   := desc
      io.dma.desc  := desc
      io.dma.start := true.B
      nextAfterDMA := afterFs
      state        := sWaitDMA
    }
  }

  private def handleStartPass2(): Unit = {
    tileX := 0.U
    tileY := 0.U
    if (BorgDebug.trace) printf("[SEQ] Pass2 start\n")
    readTile(0.U)
    state := sReadBinCount
  }

  private def handleReadBinCount(): Unit = {
    attPass := 0.U
    // SyncReadMem data is valid only this cycle, while readEn was high.
    binTriCount := io.binner.countReadData
    // TILE_LOAD.keep: an empty tile keeps what its attachments hold, so it is skipped whole.
    val keepTile = io.mmio.tileKeep && io.binner.countReadData === 0.U
    if (BorgDebug.trace) printf("[SEQ] tile(%d,%d) binCount=%d\n",
      tileX >> 2, tileY >> 2, io.binner.countReadData)
    binTriIdx     := 0.U
    clearCounter  := 0.U
    state         := Mux(keepTile, sNextRenderTile, sClearTile)
  }

  /** Load the tile's attachments (BorgTileLoader), then continue as a clear. */
  private def handleLoadTile(): Unit = {
    clearTileComplete := true.B
    when(!loadStarted) {
      io.flusher.loadStart := true.B
      loadStarted := true.B
    }.elsewhen(!io.flusher.loadBusy && !io.flusher.loadStart) {
      clearTileComplete := false.B
      when(binTriCount === 0.U) {
        state := sWaitFlush
      }.otherwise {
        state := sReadBinEntry
      }
    }
  }

  private def handleClearTile(): Unit = {
    // 1 pulse + 16 BRAM clear writes + 1 register = 18 cycles; clearTileComplete
    // stays high to mask the previous tile's stale tileComplete.
    clearTileComplete := true.B
    when(clearCounter === 0.U) {
      when(bankFree) {
        io.iter.clear := true.B
        clearCounter  := clearCounter + 1.U
      }
    }.elsewhen(clearCounter < 18.U) {
      clearCounter := clearCounter + 1.U
    }.elsewhen(io.mmio.tileLoad) {
      // loadOp = LOAD: the clear set every aspect; now load the ones that load.
      clearTileComplete := true.B
      loadStarted       := false.B
      state             := sLoadTile
    }.otherwise {
      clearTileComplete := false.B
      // An empty tile flushes its clear.
      state := Mux(binTriCount === 0.U, sWaitFlush, sReadBinEntry)
    }
  }

  private def handleReadBinEntry(): Unit = {
    val tileLinear = ((tileY >> 2) * io.mmio.tilesPerRow) + (tileX >> 2)
    // Firmware keeps the bin table inside the GPU address space.
    val entryAddr  = (io.mmio.binBase + (tileLinear * io.mmio.binRowBytes) + (binTriIdx << 1))(
        GpuMemIO.AddrBits - 1, 0)
    val desc = Wire(new DMADescriptor)
    desc.baseAddr := entryAddr
    desc.length   := 1.U  // uint16 entry in the low half
    desc.dest     := 2.U  // snoop only
    desc.offset   := 0.U

    dmaDescReg   := desc
    io.dma.desc  := desc
    io.dma.start := true.B
    nextAfterDMA := sWaitBinEntry
    state        := sWaitDMA
  }

  private def handleWaitBinEntry(): Unit = {
    // Bins are in triangle order: the first entry at the limit ends the tile's list.
    state := Mux(binEntryData >= io.triLimit, sWaitFlush, sLoadTriSetup)
  }

  private def handleLoadTriSetup(): Unit = {
    // A hit points the core's uniform read page at the resident setup and skips the DMA.
    val hits = VecInit(tagReg.map(_ === binEntryData))
    val hitPage = if (setupPages > 1) PriorityEncoder(hits) else 0.U
    // The victim: the first page from cacheVictim on that no quad in flight reads.
    val order =
      if (setupPages > 1) (0 until setupPages).map(k => (cacheVictim + k.U)(cfg.pageBits - 1, 0))
      else Seq(0.U)
    val free = order.map(p => !io.iter.pageBusy(p))
    when(hits.asUInt.orR) {
      if (BorgDebug.trace)
        printf("[SEQ] loadTriSetup HIT page%d triIdx=%d\n", hitPage, binEntryData)
      uniformPage := hitPage
      triState := stateCache(hitPage)
      triIsBackFacing := backFacingReg(hitPage)
      covDeltaActive.foreach(_ := covDeltaCache.get(hitPage))
      topLeftActive := topLeftCache(hitPage)
      state       := sEnqueueTile
    }.elsewhen(free.reduce[Bool](_ || _)) {
      val victim = if (setupPages > 1) PriorityMux(free, order) else 0.U
      // covDelta comes in a second snoop-only transfer: BorgDMA's uniform
      // destination is 5 bits, so appending it would alias the edge planes.
      val desc = Wire(new DMADescriptor)
      desc.baseAddr := io.mmio.setupBase + (binEntryData << setupStrideShift)
      // 16-word uniform image, meta last; the constant window is above it.
      desc.length   := BorgSetupRom.Record.Image.U
      desc.dest     := 1.U   // uniforms, page = uniformPage
      desc.offset   := 0.U

      if (BorgDebug.trace) printf("[SEQ] loadTriSetup MISS triIdx=%d -> page%d addr=0x%x\n",
        binEntryData, victim, io.mmio.setupBase + (binEntryData << setupStrideShift))

      tagReg(victim) := binEntryData
      uniformPage    := victim
      cacheVictim    := (if (setupPages > 1) victim + 1.U else 0.U)
      dmaDescReg     := desc
      io.dma.desc    := desc
      io.dma.start   := true.B
      // One sample has no sample deltas (covDelta is 0), so no second transfer.
      nextAfterDMA   := (if (cfg.samples > 1) Mux(io.mmio.singleSample, sEnqueueTile, sLoadCovDelta)
                         else sEnqueueTile)
      setupLoadIdx   := 0.U
      state          := sWaitDMA
    }
  }

  private def setupStrideShift: UInt = io.mmio.recordShift

  /** MSAA only: the missed triangle's covDelta, snooped (dest=2) past the
    * uniform buffer. */
  private def handleLoadCovDelta(): Unit = {
    val desc = Wire(new DMADescriptor)
    // word 32 = byte 128
    desc.baseAddr := io.mmio.setupBase + (binEntryData << setupStrideShift) + 128.U
    desc.length   := covDeltaWords.U
    desc.dest     := 2.U  // snoop only
    desc.offset   := 0.U

    dmaDescReg   := desc
    io.dma.desc  := desc
    io.dma.start := true.B
    nextAfterDMA := sEnqueueTile
    setupLoadIdx := 0.U
    state        := sWaitDMA
  }

  private def handleEnqueueTile(): Unit = {
    when(io.listMode && triState =/= curState) {
      // Another draw's state: a context holding it, else play its block into a free one, load its
      // code base and constants, come back. Older quads run on with theirs.
      // One context only ever holds the current state.
      val hits = VecInit((0 until K).map(c => (K > 1).B && ctxOk(c) && ctxState(c) === triState))
      val hit  = PriorityEncoder(hits)
      val order = (0 until K).map(k => wrapCtx(ctxNext + k.U))
      val free  = order.map(c => !io.iter.ctxBusy(c))
      val victim = PriorityMux(free, order)
      when(hits.asUInt.orR) {
        val newBase = ctxBase(hit) =/= io.codeBase
        when(!newBase || io.iter.dispatcherIdle) {
          io.setCodeBase.valid := newBase
          io.setCodeBase.bits  := ctxBase(hit)
          curCtx   := hit
          curState := triState
        }
      }.elsewhen(free.reduce[Bool](_ || _)) {
        io.playReq := true.B
        curState   := triState
        savedPage  := uniformPage
        resumeTri  := true.B
        loadCtx    := victim
        ctxOk(victim) := false.B
        ctxNext    := wrapCtx(victim + 1.U)
        state      := sPlayState
      }
    }.otherwise {
      io.iter.enqueue.valid := true.B
      if (BorgDebug.trace) printf("[SEQ] sEnqueueTile tileX=%d tileY=%d\n", tileX, tileY)
      state := sIteratePixels
    }
  }

  private def handleIteratePixels(): Unit = {
    io.iter.iterate := true.B
    state := sWaitRast
  }

  private def handleWaitRast(): Unit = {
    when(!io.iter.stall && !tileCompleteLatch) {
      io.iter.iterate := true.B
    }
    when(tileCompleteLatch) {
      state := sNextBinTri
    }
  }

  private def handleNextBinTri(): Unit = {
    // One slot drains here; with more, a quad keeps its triangle state and the setup load waits
    // only for the page it overwrites.
    when(io.iter.dispatcherIdle || (cfg.quadSlots > 1).B) {
      val nextBinIdx = binTriIdx + 1.U
      when(nextBinIdx < binTriCount) {
        binTriIdx := nextBinIdx
        clearTileComplete := true.B
        state := sReadBinEntry
      }.otherwise {
        state := sWaitFlush
      }
    }
  }

  private def handleWaitFlush(): Unit = {
    when(!pend) {
      pend       := true.B
      pendBank   := bank
      pendOffset := tileOffset
      when(overlap) {
        bank  := ~bank
        state := sNextRenderTile
      }.otherwise {
        state := sWaitFlushSync
      }
    }
  }

  /** Done once the last flush is: MMIO tile reads then see the last tile's bank. */
  private def handleEndPass(): Unit = {
    when(!pend && !io.flusher.busy) {
      io.done := true.B
      bank    := pendBank
      state   := sIdle
    }
  }

  private def handleWaitFlushSync(): Unit = {
    // The tile again for the next colour attachment.
    when(!pend && !io.flusher.busy) {
      when(attPass =/= io.mmio.attCount - 1.U) {
        attPass := attPass + 1.U
        binTriIdx    := 0.U
        clearCounter := 0.U
        state        := sClearTile
      }.otherwise {
        state := sNextRenderTile
      }
    }
  }

  /** Start the read of a tile's bin count (BorgBinner's count RAM), valid in sReadBinCount. */
  private def readTile(tileLinear: UInt): Unit = {
    io.binner.countReadAddr := tileLinear.pad(tileBits)(tileBits - 1, 0)
    io.binner.countReadEn   := true.B
  }

  private def handleNextRenderTile(): Unit = {
    val nextTileX = (tileX >> 2) +& 1.U
    when(nextTileX >= io.mmio.fbWidthTiles) {
      tileX := 0.U
      val nextTileY = (tileY >> 2) +& 1.U
      when(nextTileY >= io.mmio.fbHeightTiles) {
        state := sEndPass
      }.otherwise {
        tileY := nextTileY << 2
        readTile(nextTileY * io.mmio.tilesPerRow)
        state := sReadBinCount
      }
    }.otherwise {
      tileX := nextTileX << 2
      readTile(((tileY >> 2) * io.mmio.tilesPerRow) + nextTileX)
      state := sReadBinCount
    }
  }

  private def wireSnoops(): Unit = {
    when(io.dma.snoop.valid && state === sWaitDMA && nextAfterDMA === sWaitBinEntry) {
      binEntryData := io.dma.snoop.bits(15, 0)
    }

    // The record's uniform image: top-left flags, facing and state block.
    // Only the record image goes on to these (the constant window to others).
    val image = nextAfterDMA === sEnqueueTile || nextAfterDMA === sLoadCovDelta
    when(io.dma.uniformSnoop.en && state === sWaitDMA && image) {
      setupLoadIdx := setupLoadIdx + 1.U
      // Edge plane k's a (word 3k) and b (3k + 1): the top-left flags.
      val d = io.dma.uniformSnoop.data
      val neg = d(cfg.totalBits - 1); val zero = d(cfg.totalBits - 2, 0) === 0.U
      for (k <- 0 until 3) {
        when(setupLoadIdx === (3 * k).U) { planeA(k) := Cat(neg, zero) }
        when(setupLoadIdx === (3 * k + 1).U) {
          val aNeg = planeA(k)(1); val aZero = planeA(k)(0)
          val tl = (!aNeg && !aZero) || (aZero && !neg && !zero)
          topLeftCache(pageIdx)(k) := tl
          topLeftActive(k) := tl
        }
      }
      when(setupLoadIdx === BorgSetupRom.Record.Meta.U) {
        triIsBackFacing := io.dma.uniformSnoop.data(1)
        triState := io.dma.uniformSnoop.data(GpuMemIO.AddrBits - 1, 2)
        stateCache(pageIdx) := io.dma.uniformSnoop.data(GpuMemIO.AddrBits - 1, 2)
        backFacingReg(pageIdx) := io.dma.uniformSnoop.data(1)
        if (BorgDebug.trace) printf("[SEQ] pass2 meta triIdx=%d backFacing=%d\n",
          binEntryData, io.dma.uniformSnoop.data(1))
      }
    }

    // covDelta: dest=2 never drives uniformSnoop, so read the general snoop tap.
    covDeltaCache.foreach { cache =>
      when(io.dma.snoop.valid && !io.dma.uniformSnoop.en && state === sWaitDMA &&
           nextAfterDMA === sEnqueueTile && setupLoadIdx < covDeltaWords.U) {
        // Full datapath width: a 16-bit slice zeroes FP32 sample thresholds.
        val data = io.dma.snoop.bits(cfg.totalBits - 1, 0)
        val idx  = setupLoadIdx(2, 0)
        cache(uniformPage)(idx) := data
        covDeltaActive.get(idx) := data
        setupLoadIdx := setupLoadIdx + 1.U
        if (BorgDebug.trace) printf("[SEQ] pass2 covDelta triIdx=%d word=%d data=0x%x\n",
          binEntryData, setupLoadIdx, data)
      }
    }
  }
}
