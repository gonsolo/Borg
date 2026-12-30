// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package borg

import chisel3._
import chisel3.util._

/** A memory instruction in the unit: decoded, with its lanes' operands and mask. */
class MemOp(cfg: BorgConfig) extends Bundle {
  val isLoad  = Bool()                // a load or AMO
  val isStore = Bool()                // STORE and SOUT both write rs2 per lane
  val isSout  = Bool(); val isSws = Bool(); val isFattr = Bool()
  val rvMem   = Bool(); val rvWidth = UInt(3.W); val rvImm = UInt(32.W)
  val isAmo   = Bool(); val amoOp = UInt(5.W)
  val regs    = new RegIndices
  val a    = Vec(cfg.fragLanes, UInt(cfg.totalBits.W))
  val b    = Vec(cfg.fragLanes, UInt(cfg.totalBits.W))
  val c    = Vec(cfg.fragLanes, UInt(cfg.totalBits.W))
  val mask = UInt(cfg.fragLanes.W)
  val uniform = Bool()                // a load whose active lanes share one address
  val cacheOk = Bool()
}

class MemUnitIO(cfg: BorgConfig) extends CoreUnitIO(cfg) {
  val record     = Input(new CoreRecordIO)
  val laneHelper = Input(Vec(cfg.fragLanes, Bool()))
  val seqBusy    = Input(Bool())
  val cacheOk    = Input(Bool())   // a shader's load (not a ROM's) may go through the load cache
  val flush      = Input(Bool())   // a draw's descriptors or a dispatch: the load cache forgets
  val mem  = new GpuMemIO
  val busy = Output(Bool())
}

/** Loads, stores and AMOs (byte address rs1 + imm), SOUT and FATTR (docs/B1_geometry_front_end.md),
  * one lane after another: each lane computes its own address. A cached load serves every lane
  * whose address lies in the same 4-word line at once, from one lookup or one fill; word stores
  * of consecutive lanes to consecutive words of a line go out as one burst. A masked
  * lane makes no access; a helper lane (no covered sample, discarded, failed ZTEST) makes no store
  * or AMO, but loads, and stores its own spill slots (SWS). Accesses complete in program order. */
class MemUnit(cfg: BorgConfig) extends Module {
  val io = IO(new MemUnitIO(cfg))
  private val N = cfg.fragLanes
  private val W = cfg.totalBits
  io.idle()

  // The instruction at its operands, as the core's stages carry its flags there.
  private val incoming = Wire(new MemOp(cfg))
  locally {
    val at = BorgLane.later(true.B)(RegEnable(io.issue.bits, io.issue.valid),
                                    cfg.cBusyLoad - cfg.cOperands)
    val rv = RvInt(at.word)
    incoming.rvMem := rv.load || rv.store || rv.amo; incoming.rvWidth := Mux(rv.amo, 2.U, rv.width)
    incoming.rvImm := rv.memImm
    incoming.isAmo := rv.amo; incoming.amoOp := rv.amoOp
    incoming.isLoad := rv.load || rv.amo; incoming.isStore := rv.store || rv.sout
    incoming.isSout := rv.sout; incoming.isSws := rv.sws; incoming.isFattr := rv.fattr
    incoming.regs := at.regs
    incoming.a := io.a; incoming.b := io.b; incoming.c := io.c; incoming.mask := io.mask
    incoming.uniform := rv.load && {
      val first = Mux1H(PriorityEncoderOH(io.mask), io.a)
      (0 until N).map(i => !io.mask(i) || io.a(i) === first).reduce[Bool](_ && _)
    }
    incoming.cacheOk := io.cacheOk
  }
  // The core keeps two instructions in the unit: one runs, the next waits here with its operands.
  private val act    = Reg(new MemOp(cfg))
  private val queued = Reg(new MemOp(cfg))
  private val qValid = RegInit(false.B)
  private val isLoad = act.isLoad; private val isStore = act.isStore
  private val isSout = act.isSout; private val isSws = act.isSws; private val isFattr = act.isFattr
  private val rvMem = act.rvMem; private val rvWidth = act.rvWidth; private val rvImm = act.rvImm
  private val isAmo = act.isAmo; private val amoOp = act.amoOp
  private val amoNew = Reg(UInt(32.W))

  private val (sIdle :: sReq :: sWB :: sAttrReq :: sAttrLook :: sAttrMem :: sAttrWB :: sAmoWr ::
               sLook :: sFill :: Nil) = Enum(10)
  private val state = RegInit(sIdle)
  private val lane = RegInit(0.U(log2Up(N).W))
  private val rd   = RegInit(0.U(5.W))
  private val data = RegInit(0.U(W.W))

  private val (opA, opB, opC, mask) = (act.a, act.b, act.c, act.mask)
  private val curIndex = opA(lane); private val curData = opB(lane); private val curCmp = opC(lane)
  private val uniform = act.uniform

  private val lcLoad  = isLoad && !isAmo && rvMem && act.cacheOk && cfg.hasMemCaches.B
  private val lcStore = WireDefault(false.B)   // a store or AMO: its word in the load cache changes
  private val lcKeep  = WireDefault(false.B)   // the store wrote a whole word: keep it

  // Word accesses are aligned: the low address bits select within the word.
  private val rvAddr = (curIndex.pad(32) + rvImm)(31, 0)
  private val lsAddr = Cat(rvAddr(GpuMemIO.AddrBits - 1, 2), 0.U(2.W))
  private def loadAt(w: UInt, a: UInt): UInt = {
    val sh = (w >> Cat(a(1, 0), 0.U(3.W)))(31, 0)
    riscv.Rv.loadExtend(rvWidth, sh, 32, full = Some(w))
  }
  private def rvLoadData(w: UInt): UInt = loadAt(w, rvAddr)
  // Cached loads: every lane's address, the lanes served so far, those the write-back serves now.
  private val laneAddr = VecInit(opA.map(a => (a.pad(32) + rvImm)(31, 0)))
  private val served   = RegInit(0.U(N.W))
  private val wbLanes  = RegInit(0.U(N.W))
  private val ldata    = Reg(Vec(N, UInt(W.W)))
  private val sameLine = VecInit(laneAddr.zipWithIndex.map { case (a, i) =>
    mask(i) && !served(i) && a(31, 4) === rvAddr(31, 4) }).asUInt
  /** Every lane of the line `l` (4 words) gets its word; then the next lane not served. */
  private def serveLine(l: Vec[UInt]): Unit = {
    for (i <- 0 until N) ldata(i) := loadAt(l(laneAddr(i)(3, 2)), laneAddr(i))(W - 1, 0)
    wbLanes := sameLine; served := served | sameLine
  }

  // SOUT and FATTR take a component index from the instruction's register fields.
  private val compIdx = RegInit(0.U(10.W))
  private val attrK   = RegInit(0.U(2.W))          // FATTR: which of the three words
  // A vertex shader's SOUT index: bits 7:0 the component, bits 9:8 = k + 1 to store corner k's
  // lane only (0 = every corner), so a varying can go out as a0, a1 - a0, a2 - a0.
  private val soutSel = compIdx(9, 8)
  private val rec = io.record
  private def soutLaneOk(l: UInt): Bool =
    !(isSout && rec.outInterleave && soutSel =/= 0.U && (rec.outCorner +& l) =/= soutSel - 1.U)
  // FATTR: the component's first word.
  private val attrHead =
    (rec.attrBase +& (((compIdx << 1) +& compIdx) << 2))(GpuMemIO.AddrBits - 1, 0)
  private def soutAddr(l: UInt): UInt = {
    val comp = compIdx(7, 0)
    val word = Mux(rec.outInterleave, ((comp << 1) +& comp) +& (rec.outCorner +& l), compIdx)
    (rec.outBase +& (word << 2))(GpuMemIO.AddrBits - 1, 0)
  }
  private val byteAddr = {
    val attrAddr = (attrHead +& (attrK << 2))(GpuMemIO.AddrBits - 1, 0)
    Mux(isFattr, attrAddr, Mux(isSout, soutAddr(lane), lsAddr))
  }

  io.mem.req   := false.B
  io.mem.addr  := 0.U
  io.mem.wr    := false.B
  io.mem.wdata := 0.U
  io.mem.wlen  := 1.U
  io.mem.rlen  := 0.U
  io.busy      := state =/= sIdle || qValid
  io.wbWant    := state === sWB || state === sAttrWB

  // An instruction begins from the queue, or straight from its operands into an idle unit.
  private val fromQ = state === sIdle && qValid
  private val begin = state === sIdle && (qValid || io.atOps)
  private val op    = Mux(fromQ, queued, incoming)
  when(io.atOps && !(state === sIdle && !qValid)) { queued := incoming }
  qValid := Mux(io.atOps, !(state === sIdle && !qValid), qValid && !fromQ)
  when(begin) {
    act := op
    served := 0.U; wbLanes := 0.U; attrK := 0.U
    rd := op.regs.rd; lane := Mux(op.isLoad && !op.isAmo, PriorityEncoder(op.mask), 0.U)
    // FATTR is one access for the whole quad: the three per-vertex values are the same for every
    // fragment of the triangle. Its index is in rs2:rs1, SOUT's in rs1:rd.
    state := Mux(op.isFattr, sAttrReq, sReq)
    compIdx := Mux(op.isFattr, Cat(op.regs.rs2, op.regs.rs1), Cat(op.regs.rs1, op.regs.rd))
  }

  private def finishInstr(): Unit = {
    state := sIdle
    io.finish := true.B
  }
  private def finishLane(): Unit = {
    when(lane === (N - 1).U) { finishInstr() }
      .otherwise { lane := lane + 1.U; state := sReq }
  }

  // The helper bits describe the quad the dispatcher shades, never a sequencer's program. A cycle
  // old: the unit's slot is set from issue on, and the request must not wait on the dispatcher.
  private val helper = RegNext(io.laneHelper)
  private val laneOk = VecInit((0 until N).map(i => mask(i) && soutLaneOk(i.U) &&
    !((isStore && !isSws || isAmo) && !io.seqBusy && helper(i))))
  private val laneActive = laneOk(lane)

  // Word stores of consecutive lanes to consecutive words of one line go out as one burst of 1, 2
  // or 4 words (a power of two: the ASIC link's packets), in halfword beats, low half first.
  private val stWord = VecInit((0 until N).map(i =>
    Mux(isSout, soutAddr(i.U), laneAddr(i))(GpuMemIO.AddrBits - 1, 2)))
  private val linked = VecInit(false.B +: (1 until N).map(i => laneOk(i) && laneOk(i - 1) &&
    stWord(i) === stWord(i - 1) + 1.U && stWord(i)(1, 0) =/= 0.U))
  private val coalOk = isStore && (isSout || rvWidth === 2.U)
  private def runFrom(k: Int): Bool = coalOk && lane +& (k - 1).U < N.U &&
    (1 until k).map(j => linked((lane +& j.U)(log2Up(N) - 1, 0))).reduce[Bool](_ && _)
  private val runSizes = Iterator.iterate(N)(_ / 2).takeWhile(_ > 1).toSeq
  private val wBurst = RegInit(false.B)                       // a write burst has started
  private val wRun   = Reg(UInt(log2Up(N + 1).W))
  private val runLen = Mux(wBurst, wRun, runSizes.foldRight(1.U(log2Up(N + 1).W))(
    (k, r) => Mux(runFrom(k), k.U, r)))
  private val wBeat  = RegInit(0.U(log2Up(2 * N).W))
  private val beatWord =
    VecInit(opB.map(_.pad(32)(31, 0)))((lane +& (wBeat >> 1))(log2Up(N) - 1, 0))
  private def half(w: UInt): UInt = Mux(wBeat(0), w(31, 16), w(15, 0))

  when(state === sReq && (!laneActive || lcLoad && served(lane))) {
    finishLane()
  }
  when(state === sReq && laneActive && lcLoad && !served(lane)) { state := sLook }
  when(state === sReq && laneActive && !lcLoad) {
    io.mem.addr  := byteAddr
    io.mem.req   := isLoad
    io.mem.wr    := isStore
    io.mem.wdata := half(beatWord)
    io.mem.wlen  := runLen << 1
    when(isStore) { wBurst := true.B; wRun := runLen }
    when(io.mem.waccept) { wBeat := wBeat + 1.U }
    when(io.mem.ready) {
      if (BorgDebug.trace) printf("[MEM] load=%d lane=%d addr=0x%x data=0x%x\n",
        isLoad, lane, byteAddr, Mux(isLoad, io.mem.data, curData))
      when(isLoad) {
        data   := Mux(rvMem, rvLoadData(io.mem.data.pad(32)), io.mem.data)(W - 1, 0)
        state  := Mux(isAmo, sAmoWr, sWB)
        amoNew := riscv.Rv.amoResult(amoOp, io.mem.data.pad(32)(31, 0), curData.pad(32),
                                     other = curData.pad(32), cmp = Some(curCmp.pad(32)))
      }.otherwise {
        lcStore := !isSout; lcKeep := rvMem && rvWidth === 2.U
        wBurst := false.B; wBeat := 0.U
        when(lane +& runLen >= N.U) { finishInstr() }
          .otherwise { lane := lane + runLen; state := sReq }
      }
    }
  }
  // AMO: the new value goes to the same word, then rd gets the old one.
  when(state === sAmoWr) {
    io.mem.addr  := byteAddr
    io.mem.wr    := true.B
    io.mem.wdata := half(amoNew)
    io.mem.wlen  := 2.U
    when(io.mem.waccept) { wBeat := wBeat + 1.U }
    when(io.mem.ready) { lcStore := true.B; wBeat := 0.U; state := sWB }
  }
  when(state === sWB) {
    val coal = wbLanes.orR
    io.wb.zipWithIndex.foreach { case (w, i) =>
      w.en := io.wbReady && Mux(coal, wbLanes(i), Mux(uniform, mask(i), i.U === lane)) &&
        !(rvMem && rd === 0.U)
      w.addr := rd; w.data := Mux(coal, ldata(i), data)
    }
    when(io.wbReady) {
      wbLanes := 0.U
      val left = mask & ~served
      when(uniform || coal && !left.orR) { finishInstr() }
        .elsewhen(coal) { lane := PriorityEncoder(left); state := sReq }
        .otherwise { finishLane() }
    }
  }

  // FATTR: word k to rd+k of every active lane, three times, through a direct-mapped cache of
  // whole components: one lookup, three write-backs.
  // Nothing writes records during Pass 2, so instead of snooping writes each Pass 2 start moves to
  // a new epoch and an entry hits only in its own. Epoch 0 is never current; on wrap and out of
  // reset a sweep zeroes every entry's epoch, and nothing hits until it ends.
  private val fcLog2    = cfg.fattrCacheLog2
  private val fcTagBits = GpuMemIO.AddrBits - 2
  private val fcWidth   = fcTagBits + 8 + 3 * W              // tag, epoch, words 2..0
  private val fcMem     = SyncReadMem(1 << fcLog2, UInt(fcWidth.W))
  private val fcEpoch    = RegInit(1.U(8.W))
  private val fcSweeping = RegInit(true.B)
  private val fcSweepIdx = RegInit(0.U(math.max(fcLog2, 1).W))
  private val fcAddr     = RegInit(0.U(fcTagBits.W))
  private val attrWords  = Reg(Vec(3, UInt(W.W)))
  /** The entry of a byte address: the word address XOR-folded, so records a power of two apart
    * do not all collide. */
  private def fcIndex(addr: UInt): UInt = {
    val w = addr(GpuMemIO.AddrBits - 1, 2)
    (0 until (fcTagBits + fcLog2 - 1) / fcLog2)
      .map(i => w(math.min((i + 1) * fcLog2, fcTagBits) - 1, i * fcLog2).pad(fcLog2))
      .reduce(_ ^ _)
  }
  private val fcRead    = fcMem.read(fcIndex(attrHead), state === sAttrReq)
  private val fcFill    = WireDefault(false.B)
  private val memWord   = io.mem.data(W - 1, 0)
  when(fcSweeping) {
    fcSweepIdx := fcSweepIdx + 1.U
    when(fcSweepIdx === ((1 << fcLog2) - 1).U) { fcSweeping := false.B }
  }
  when(io.record.attrFlush) {
    when(fcEpoch === 255.U) { fcEpoch := 1.U; fcSweeping := true.B; fcSweepIdx := 0.U }
      .otherwise { fcEpoch := fcEpoch + 1.U }
  }
  // One write call, so one write port (Block RAM): the sweep wins
  // over a fill, which only costs a hit.
  when(fcSweeping || fcFill) {
    fcMem.write(Mux(fcSweeping, fcSweepIdx, fcIndex(attrHead)),
      Mux(fcSweeping, 0.U(fcWidth.W), Cat(fcAddr, fcEpoch, memWord, attrWords(1), attrWords(0))))
  }

  when(state === sAttrReq) {
    fcAddr := attrHead(GpuMemIO.AddrBits - 1, 2)
    state  := sAttrLook
  }
  when(state === sAttrLook) {
    val eTag   = fcRead(fcWidth - 1, 8 + 3 * W)
    val eEpoch = fcRead(8 + 3 * W - 1, 3 * W)
    when(cfg.hasMemCaches.B && !fcSweeping && eEpoch === fcEpoch && eTag === fcAddr) {
      attrWords := VecInit.tabulate(3)(k => fcRead((k + 1) * W - 1, k * W)); state := sAttrWB
    }.otherwise { state := sAttrMem }
  }
  // The three words as one burst; a memory without bursts answers one and the rest follow.
  private val attrReqK = RegInit(0.U(2.W))
  when(state === sAttrLook) { attrReqK := 0.U }
  when(state === sAttrMem) {
    io.mem.addr := (attrHead +& (attrReqK << 2))(GpuMemIO.AddrBits - 1, 0)
    io.mem.req  := true.B
    io.mem.rlen := 3.U - attrReqK
    when(io.mem.ready || io.mem.rvalid) {
      attrWords(attrK) := memWord
      when(io.mem.ready) { attrReqK := attrK + 1.U }
      when(attrK === 2.U) { fcFill := true.B; attrK := 0.U; state := sAttrWB }.otherwise {
        attrK := attrK + 1.U }
    }
  }
  when(state === sAttrWB) {
    io.wb.zipWithIndex.foreach { case (w, i) =>
      w.en := io.wbReady && mask(i); w.addr := rd + attrK; w.data := attrWords(attrK)
    }
    when(io.wbReady) {
      when(attrK === 2.U) { finishInstr() }.otherwise { attrK := attrK + 1.U }
    }
  }

  // Shader loads (vertex, fragment, compute) through a direct-mapped cache of 4-word lines, each
  // one 16-byte burst, epochs as FATTR's: a draw's descriptors or a dispatch move to a new one. A
  // store writes its word through and keeps it in a present line if it is a whole one, else drops
  // the line, as an AMO does. A SOUT writes a record, which no load reads. The setup and raster
  // ROMs bypass it.
  private val lcLog2     = cfg.loadCacheLog2                   // lines
  private val lcTagBits  = GpuMemIO.AddrBits - 4 - lcLog2
  private val lcMeta     = SyncReadMem(1 << lcLog2, UInt((lcTagBits + 8).W))   // tag, epoch
  private val lcData     = SyncReadMem(1 << lcLog2, Vec(4, UInt(32.W)))
  private val lcEpoch    = RegInit(1.U(8.W))
  private val lcSweeping = RegInit(true.B)
  private val lcSweepIdx = RegInit(0.U(lcLog2.W))
  private def lcLine(a: UInt): UInt = a(lcLog2 + 3, 4)
  private def lcTag(a: UInt): UInt  = a(GpuMemIO.AddrBits - 1, lcLog2 + 4)
  // Looked up for a store too: memory answers it a cycle later at the earliest, by then the
  // line's state is out.
  private val lcLookup = state === sReq && laneActive && (lcLoad || isStore && !isSout)
  private val lcRead  = lcMeta.read(lcLine(byteAddr), lcLookup)
  private val lcWords = lcData.read(lcLine(byteAddr), lcLookup && lcLoad)
  private val lcHit   = cfg.hasMemCaches.B && !lcSweeping && lcRead(7, 0) === lcEpoch &&
    lcRead(lcTagBits + 7, 8) === lcTag(byteAddr)
  private val lcFill  = WireDefault(false.B)
  when(lcSweeping) {
    lcSweepIdx := lcSweepIdx + 1.U
    when(lcSweepIdx === ((1 << lcLog2) - 1).U) { lcSweeping := false.B }
  }
  when(io.flush) {
    when(lcEpoch === 255.U) { lcEpoch := 1.U; lcSweeping := true.B; lcSweepIdx := 0.U }
      .otherwise { lcEpoch := lcEpoch + 1.U }
  }
  // One write port: the sweep wins, a lost fill only costs a hit
  // and a lost store meets a swept entry.
  private val lcKept = lcStore && lcKeep && lcHit   // a store's run lies in one line
  when(lcSweeping || lcFill || lcStore && !lcKept) {
    lcMeta.write(Mux(lcSweeping, lcSweepIdx, lcLine(byteAddr)),
      Mux(lcSweeping || !lcFill, 0.U, Cat(lcTag(byteAddr), lcEpoch)))
  }
  // One write port for the data too: a fill's words, or a kept store's.
  private val lcFillWord = state === sFill && (io.mem.ready || io.mem.rvalid)
  private val lcK    = RegInit(0.U(2.W))
  when(lcKept || lcFillWord) {
    val off = byteAddr(3, 2)
    val runLane = VecInit.tabulate(4)(k => (lane +& (k.U - off)(1, 0))(log2Up(N) - 1, 0))
    lcData.write(lcLine(byteAddr), VecInit.tabulate(4)(k => Mux(lcKept,
      opB(runLane(k)).pad(32)(31, 0), io.mem.data(31, 0))),
      VecInit.tabulate(4)(k => Mux(lcKept, k.U >= off && k.U < off +& runLen, k.U === lcK)))
  }
  when(state === sLook) {
    when(lcHit) { serveLine(lcWords); state := sWB }.otherwise { state := sFill }
  }
  // A miss reads the line as one burst; a memory without bursts answers a word a request.
  private val lcReqK = RegInit(0.U(2.W))
  private val lcBuf  = Reg(Vec(3, UInt(32.W)))   // a fill's first words
  when(state === sFill) {
    io.mem.addr := Cat(byteAddr(GpuMemIO.AddrBits - 1, 4), lcReqK, 0.U(2.W))
    io.mem.req  := true.B
    io.mem.rlen := 4.U - lcReqK
    when(io.mem.ready || io.mem.rvalid) {
      when(lcK =/= 3.U) { lcBuf(lcK(1, 0)) := io.mem.data(31, 0) }
      lcK := lcK + 1.U
    }
    when(io.mem.ready) { lcReqK := lcK + 1.U }
    when(io.mem.ready && lcK === 3.U) {
      lcFill := true.B; lcReqK := 0.U; state := sWB
      serveLine(VecInit(lcBuf :+ io.mem.data(31, 0)))
    }
  }
}
