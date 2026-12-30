// SPDX-FileCopyrightText: © 2025-2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package borg

import chisel3.*
import chisel3.util.*

class BorgCoreIO(val cfg: BorgConfig) extends Bundle {
  private val N = cfg.fragLanes
  val bus = Flipped(new BorgBusIO())

  // The quad the dispatcher shades: pixel coordinates, the framebuffer origin of the render window
  // (r30/r31 are framebuffer coordinates), the attachment (ATTIDX), each lane's destination word
  // (TLD), its covered samples (SMASK), and whether it must have no side effects (a helper lane,
  // discarded, or failed ZTEST: its stores are dropped).
  val iter         = Input(Vec(N, new Coord(cfg.coordWidth)))
  val pixelOrigin  = Input(new Coord(14))
  val frontFacing  = Input(Bool())      // the issuing quad's
  val attIndex     = Input(UInt(3.W))   // attachment + 4 * slice
  val laneDst      = Input(Vec(N, Vec(2, UInt(32.W))))
  val laneCoverage = Input(Vec(N, UInt(cfg.samples.W)))
  val laneHelper   = Input(Vec(N, Bool()))

  val coreTrigger = Flipped(new CoreTriggerIO)
  val uniformPage = Input(UInt(cfg.pageBits.W))   // the 32-word page triggered programs read
  val control     = Input(new CoreControlIO(cfg.pageBits))

  // DMA loads of programs and uniforms; they take priority over MMIO.
  val dmaImemWrite    = Flipped(new MemWritePort(7, 32))
  val dmaUniformWrite = Flipped(new MemWritePort(cfg.unifAddrBits, cfg.totalBits))

  val csrWrite    = Vec(N, new CsrWriteIO(cfg.totalBits))   // fragment outputs, rast_*, setup_*
  val csrSlot     = Output(UInt(cfg.slotBits.W))            // the quad slot csrWrite comes from
  val slotBusy    = Output(Vec(cfg.quadSlots, Bool()))       // a slot runs or is about to
  // The slot each per-quad input is for: iter the issuing one's, laneHelper the memory unit's,
  // laneCoverage and laneDst csrSlot's (the instruction in write-back).
  val iterSlot    = Output(UInt(cfg.slotBits.W))
  val helperSlot  = Output(UInt(cfg.slotBits.W))
  val triggerSlot = Input(UInt(cfg.slotBits.W))             // the slot coreTrigger starts
  val slotStatus  = Vec(cfg.quadSlots, new CoreStatusIO)
  val status      = new CoreStatusIO
  val regReadData = Output(UInt(cfg.totalBits.W))           // MMIO register read

  val seqBusy = Input(Bool())  // a sequencer's program: r30/r31 read 0 unless ids supply them
  val render  = Input(Bool())  // a render: page 0 holds the fragment constant window
  // compute's or the vertex stage's r30/r31 and lanes
  val ids     = Input(new InvocationIdsIO(cfg))

  val gpuMem  = new GpuMemIO
  val memBusy = Output(Bool())

  // Sticky: a branch condition differed between the active lanes, or the mask stack over- or
  // underflowed. Either program gives wrong results; these make that visible.
  val branchDivergent = Output(Bool())
  val execFault       = Output(Bool())

  val root = Input(UInt(32.W))          // CSR root
  // A triggered quad's draw context: its root and, in a render, its fragment constants' page.
  val ctx    = Input(UInt(cfg.ctxBits.W))
  val ctxCtl = Input(new DrawContextIO(cfg))
  // Valid from the cycle a compute invocation stops until the next starts: it stopped at a
  // BARRIER, and where it resumes.
  val barrier = if (cfg.hasCompute) Some(Output(Vec(cfg.quadSlots, new ComputeBarrierIO))) else None
  val idsSlot = Output(UInt(cfg.slotBits.W))   // the decoding slot, whose r30/r31 lanes read
  val gprCopy = Input(Valid(new GprCopyIO(cfg)))

  val zTestReq  = Output(Bool())        // held until the dispatcher has tested the quad
  val zTestSlot = Output(UInt(cfg.slotBits.W))
  val zTestDone = Input(Bool())

  // The running program's image in DRAM (word pc at codeBase + 4 pc), and a pulse when it changes.
  val codeBase    = Input(UInt(GpuMemIO.AddrBits.W))
  val icacheFlush = Input(Bool())

  val record      = Input(new CoreRecordIO)
  val drawMode    = Input(Bool())       // the raster ROM runs the draw front end's program
  val drawSingle  = Input(Bool())       // one sample: it stops before the per-sample depths
  val setupShort  = Input(Bool())       // one sample, no depth bias
  val setupBox    = Input(Bool())       // box cache mode 3: the setup ROM stops after the box
  val descWritten = Input(Bool())       // a list or dispatch: the caches forget
  val issueStats  = Output(new IssueStatsIO)
  val tileTest    = Flipped(new TileTestIO)   // the binner's, on the raster unit's FMA
}

/** The triangle record the running shader writes (SOUT) or reads (FATTR), from the sequencers
  * (docs/B1_geometry_front_end.md). */
class CoreRecordIO extends Bundle {
  val outBase       = UInt(GpuMemIO.AddrBits.W)   // output component 0
  // Vertex stage: component c of corner k at outBase + 4 (3c + k); the setup ROM: at outBase + 4c.
  val outInterleave = Bool()
  val outCorner     = UInt(2.W)                   // lane 0's corner; lane i is corner + i
  val attrBase      = UInt(GpuMemIO.AddrBits.W)   // component 0's three per-vertex values
  val attrFlush     = Bool()                      // Pass 2 starts: FATTR's cache forgets
}

/** One cycle's issue outcome, for the perf counters. */
class IssueStatsIO extends Bundle {
  val issued     = Bool()
  val waitReg    = Bool()
  val waitBranch = Bool()
  val waitDrain  = Bool()
  val waitEmpty  = Bool()
  val waitUnit   = Bool()
  val drains     = Bool()
  // the issuing slot's program: 0 fragment, 1 vertex or compute, 2 setup, 3 raster
  val kind       = UInt(2.W)
  val active     = Bool()      // the issuing slot runs
  val tex        = UInt(5.W)   // BorgSampler's prof
}

/** A quad the core keeps: where its program is and whether it runs. */
class QuadSlot(cfg: BorgConfig) extends Bundle {
  val pc           = UInt(cfg.pcBits.W)
  val running      = Bool()
  val startPending = Bool()   // triggered: running from the next cycle
  val byRasterizer = Bool()   // triggered, not started by MMIO: reads uniformPage
  // A quad's triangle: the uniform page and FATTR's record as its trigger saw them.
  val page         = UInt(cfg.pageBits.W)
  val ctx          = UInt(cfg.ctxBits.W)
  val attrBase     = UInt(GpuMemIO.AddrBits.W)
  // The vertex or setup run's record: where its SOUTs go, as its trigger saw them.
  val outBase      = UInt(GpuMemIO.AddrBits.W)
  val outInterleave = Bool()
  // The program a trigger started: the raster ROM's, the setup ROM's, or IMEM's.
  val fetchRast    = Bool()
  val fetchSetup   = Bool()
  val fragment     = Bool()
  // Where a compute invocation stopped; written on every stop, so never stale.
  val atBarrier    = Bool()
  val barrierPC    = UInt(cfg.pcBits.W)
  val barrierDepth = UInt(8.W)
}

/** What the issue logic knows about an instruction in flight. */
class StageInfo(slotBits: Int) extends Bundle {
  val slot   = UInt(slotBits.W)
  val writes = Bool()
  val rd     = UInt(5.W)
  val branch = Bool()
}

/** What the issue logic keeps of an instruction in a unit: its slot, the registers it writes
  * (rd until rd + n), whether it is a TEX or writes memory. */
class UnitHeld(slotBits: Int) extends Bundle {
  val slot  = UInt(slotBits.W)
  val rd    = UInt(5.W)
  val n     = UInt(3.W)
  val tex   = Bool()
  val memWr = Bool()
}

/** What the issue logic knows about a slot's word in hand: its registers read, the ones it writes
  * (rd until rd + n) and whether it writes memory. */
case class SlotView(flags: FpuOpFlags, hazard: Bool, behindBranch: Bool, unitWait: Bool,
                    emptyWait: Bool, unitBusy: Bool, reads: Seq[(Bool, UInt)],
                    dest: (UInt, UInt), memWr: Bool)

/** The shader core: one quad of [[BorgLane]]s behind a shared fetch, decode and issue, and the
  * multi-cycle units ([[MemUnit]], [[TexUnit]], [[ExpLogUnit]], [[ZTestUnit]]).
  *
  * Pipeline (docs/B9_pipeline.md): an instruction issues at decode, reading rs1, rs2 and rs3 from
  * the lanes' three register-file copies, then moves through stages cBusyLoad to 1: operands held
  * at cHoldC, valid at cOperands, the FMA until 2, write-back at 1. The next instruction issues
  * every cycle unless it reads a register an instruction in flight writes (the lanes bypass the one
  * in write-back), follows a branch, or waits for a unit. */
class BorgCore(val cfg: BorgConfig = BorgConfig.Nexys) extends Module {
  val io = IO(new BorgCoreIO(cfg))
  private val config = cfg.fp
  private val allLanes = ((1 << cfg.fragLanes) - 1).U(cfg.fragLanes.W)

  // @doc:storage
  val slots = RegInit(VecInit(Seq.fill(cfg.quadSlots)(0.U.asTypeOf(new QuadSlot(cfg)))))
  // The slot that issues: the first after the last one to issue whose next word is in hand and
  // can issue. Units write their result to the slot that issued them.
  val issueSlot = Wire(UInt(cfg.slotBits.W))
  private val lastSlot = RegInit(0.U(cfg.slotBits.W))
  private val startSlot = slots(0)   // MMIO's
  private val trigSlot  = slots(io.triggerSlot)
  // The vertex stage's slot: only its r30/r31 read the ids, a setup beside it reads 0.
  private val idsSlot =
    RegEnable(io.triggerSlot, 0.U(cfg.slotBits.W), io.coreTrigger.valid && io.ids.mode)
  private val slot = slots(issueSlot)
  val programCounter = slot.pc
  val running = slot.running
  val uniformMem = SyncReadMem(cfg.maxUniforms, UInt(config.totalBits.W))
  private val rasterUnit = Option.when(cfg.hasRasterUnit)(Module(new RasterUnit(cfg)))
  // @doc:end

  // Bit k - 1: an instruction in stage k.
  val stages = RegInit(0.U(cfg.cBusyLoad.W))
  def at(k: Int): Bool = stages(k - 1)
  val busy = stages.orR

  // A branch's decision, registered: newPC feeds the fetch whose word decodes the branch.
  val brTakenReg  = RegInit(false.B)
  val brTargetReg = RegInit(0.U(cfg.pcBits.W))
  val branchDivergent = RegInit(false.B)

  private val exec = Module(new ExecMask(cfg.fragLanes, cfg.quadSlots))

  // The PC advances at issue, a branch's one stage after its operands, in the branch's slot.
  private val redirect = cfg.cOperands - 1
  val redirSlot = Wire(UInt(cfg.slotBits.W))
  val pcAfterThis = Mux(brTakenReg, brTargetReg, slots(redirSlot).pc + 1.U)
  val newPC = Wire(Vec(cfg.quadSlots, UInt(cfg.pcBits.W)))
  private val S = cfg.quadSlots
  private def is(x: UInt, s: Int): Bool = if (S == 1) true.B else x === s.U
  private def after(last: UInt): Seq[UInt] = (1 to S).map(k => (last + k.U)(cfg.slotBits - 1, 0))

  // One slot's next word is read a cycle; with more than one slot it is kept until it issues.
  private val keep = S > 1
  val fetchSlot = Wire(UInt(cfg.slotBits.W))
  val fetchReq  = Wire(Bool())
  private val fetch = Module(new Fetch(cfg))
  private val fetchedSlot = RegNext(fetchSlot, 0.U(cfg.slotBits.W))
  // A trigger or reset moves the slot's PC: a word read in that cycle is not its.
  private def restart(s: Int): Bool =
    io.coreTrigger.valid && is(io.triggerSlot, s) || (if (s == 0) io.control.reset else false.B)
  private val fetchedReq =
    RegNext(fetchReq && !VecInit((0 until S).map(restart))(fetchSlot), false.B)
  // With slots to interleave, each reads ahead of its PC into two words and issues from them
  // ([[wireSlotChoice]]); the read address depends on registers only. One slot (Wafer): the word
  // issues as it arrives, read at the PC the issue moves to.
  private val bufWord  = Reg(Vec(S, Vec(2, UInt(32.W))))
  private val bufCnt   = RegInit(VecInit(Seq.fill(S)(0.U(2.W))))
  private val readPc   = Reg(Vec(S, UInt(cfg.pcBits.W)))          // the word after the last read
  private val resync   = RegInit(VecInit(Seq.fill(S)(true.B)))    // read at the slot's PC next
  private val squashed = RegInit(false.B)                         // the read in flight is void
  private val sent = fetchedReq && !squashed
  private def readAt(s: UInt): UInt = Mux(resync(s), slots(s).pc, readPc(s))
  fetch.io.pc         := (if (keep) readAt(fetchSlot) else newPC(fetchSlot))
  fetch.io.fromRast   := slots(fetchedSlot).fetchRast
  fetch.io.fromSetup  := slots(fetchedSlot).fetchSetup
  fetch.io.drawMode   := io.drawMode
  fetch.io.drawSingle := io.drawSingle
  fetch.io.setupShort := io.setupShort
  fetch.io.setupBox   := io.setupBox
  fetch.io.codeBase   := io.codeBase
  fetch.io.flush      := io.icacheFlush
  private val arrived = VecInit((0 until S).map(s => sent && is(fetchedSlot, s) && fetch.io.ready))
  private val missed  = VecInit((0 until S).map(s => sent && is(fetchedSlot, s) && !fetch.io.ready))
  // A halt read: nothing after it is read.
  private val haltIn = VecInit((0 until S).map(s =>
    (0 until 2).map(i => i.U < bufCnt(s) && bufWord(s)(i) === 0.U).reduce[Bool](_ || _)))
  val inHand   = if (keep) VecInit(bufCnt.map(_ =/= 0.U)) else arrived
  val handWord = if (keep) VecInit(bufWord.map(_(0))) else VecInit(Seq.fill(S)(fetch.io.word))
  val fetchedInstruction = handWord(issueSlot)
  val fetchReady = inHand(issueSlot)

  // Unit instructions in flight per slot: a halt, BARRIER, ZTEST, RAST or CSR write waits for none.
  val pending = RegInit(VecInit(Seq.fill(cfg.quadSlots)(0.U(3.W))))
  // each unit's finish and slot
  private val unitDone = scala.collection.mutable.ArrayBuffer[(Bool, UInt)]()
  // The memory port has no lock: no instruction-cache fill while a unit may use it.
  fetch.io.fillOk := !busy && !pending.map(_ =/= 0.U).reduce[Bool](_ || _)
  fetch.io.missOk := slots(fetchedSlot).running && sent && fetch.io.fillOk &&
    !(keep.B && haltIn(fetchedSlot))

  // Each slot's word is decoded, then picked: issueSlot comes late.
  private val decoded = handWord.map(Decode(_, cfg))
  val regs    = VecInit(decoded.map(_._1))(issueSlot)
  val opFlags = VecInit(decoded.map(_._2))(issueSlot)
  private val halts = VecInit(handWord.map(_ === 0.U))
  val halting = halts(issueSlot)
  // A BARRIER with every lane masked is one the workgroup skipped (barriers are in uniform control
  // flow): it steps over, since a resume would restart those lanes unmasked.
  val barrierStop = opFlags.barrier && VecInit(exec.io.mask.map(_ =/= 0.U))(issueSlot)
  val next = RvInt(fetchedInstruction)
  val issued = Wire(new StageInfo(cfg.slotBits))
  issued.slot   := issueSlot
  issued.writes := pipeWrites(opFlags)
  issued.rd     := regs.rd
  issued.branch := opFlags.branch
  val canIssue = Wire(Bool())
  val decoding = running && canIssue
  val issuing = decoding && fetchReady && !halting
  // The lanes resolve r30/r31 a cycle after decode, for the slot that decoded.
  private val idsHere = RegEnable(issueSlot === idsSlot, false.B, decoding)
  val redirecting = Wire(Bool())   // the PC goes to pcAfterThis
  val wbBusy = Wire(Bool())        // the pipeline writes back this cycle
  // A unit result waiting for write-back two cycles gets a free one: no instruction that writes
  // back issues for a cycle, and not again until that gap has reached write-back.
  val wbWants = scala.collection.mutable.ArrayBuffer[Bool]()
  private val wbUnits = scala.collection.mutable.ArrayBuffer[CoreUnitIO]()
  val wbBubble = Wire(Bool())
  io.issueStats.issued := issuing && !opFlags.barrier
  // info(k): the instruction in stage k, valid while at(k).
  private val infos = Seq.iterate(RegEnable(issued, issuing), cfg.cBusyLoad)(r => RegNext(r))
  private def info(k: Int): StageInfo = infos(cfg.cBusyLoad - k)
  private def mine(s: Int)(ks: Seq[Int])(p: StageInfo => Bool): Bool =
    ks.map(k => at(k) && is(info(k).slot, s) && p(info(k))).reduce[Bool](_ || _)
  wbBusy := at(1) && info(1).writes
  // Each slot's word in hand, checked as if it issued; attach sets unitBusy.
  private val views = (0 until S).map { s =>
    val w = handWord(s)
    val (r, f) = decoded(s)
    val rv = RvInt(w)
    val reads = Seq(rv.readsRs1 -> r.rs1, rv.readsRs2 -> r.rs2, rv.readsRs3 -> r.rs3)
    // A source waits until its writer is in write-back; the lane's bypass gives it that word.
    val hazard = mine(s)(2 to cfg.cBusyLoad)(i => i.writes && i.rd =/= 0.U &&
      reads.map { case (used, rs) => used && rs === i.rd }.reduce[Bool](_ || _))
    // A halt, BARRIER or ZTEST waits until its slot's instructions before it are out of the stages.
    val stops = halts(s) || f.barrier || f.ztest
    // attach adds the waits on the slot's units in flight
    val unitWait = WireDefault((stops || f.rast || f.csrw) && pending(s) =/= 0.U)
    SlotView(f, hazard, mine(s)(redirect to cfg.cBusyLoad)(_.branch), unitWait,
             stops && mine(s)(2 to cfg.cBusyLoad)(_ => true.B), WireDefault(false.B), reads,
             dest(f, r), rv.amo || f.store && !rv.sws)
  }
  private def pick(f: SlotView => Bool): Bool = VecInit(views.map(f))(issueSlot)
  // A cache fill holds every slot: the memory port has no lock.
  private val ok = VecInit(views.map(v => !v.hazard && !v.behindBranch && !v.unitWait &&
    !v.emptyWait && !v.unitBusy && !(wbBubble && pipeWrites(v.flags)) && !fetch.io.stall))
  // One shared datapath (cfg.laneSerial) takes the quad's lanes in turn: a word every 4 cycles.
  if (cfg.laneSerial) {
    val gap = RegInit(0.U(2.W))
    when(issuing) { gap := (cfg.fragLanes - 1).U }.elsewhen(gap =/= 0.U) { gap := gap - 1.U }
    canIssue := ok(issueSlot) && gap === 0.U
  } else canIssue := ok(issueSlot)
  locally {
    val (hazard, behindBranch, unitWait) = (pick(_.hazard), pick(_.behindBranch), pick(_.unitWait))
    val waiting = running && fetchReady && !canIssue && !fetch.io.stall
    io.issueStats.waitReg    := waiting && hazard
    io.issueStats.waitBranch := waiting && !hazard && behindBranch
    io.issueStats.waitDrain  := waiting && !hazard && !behindBranch
    io.issueStats.waitEmpty  := waiting && !hazard && !behindBranch && !unitWait
    io.issueStats.waitUnit   := waiting && !hazard && !behindBranch && unitWait
    io.issueStats.drains     := issuing && opFlags.unit
    io.issueStats.kind       :=
      Mux(slot.fetchRast, 3.U, Mux(slot.fetchSetup, 2.U, Mux(slot.fragment, 0.U, 1.U)))
    io.issueStats.active     := running
    val step = issuing && !opFlags.branch && !barrierStop
    redirecting := at(redirect) && info(redirect).branch
    redirSlot   := info(redirect).slot
    newPC.zip(slots).zipWithIndex.foreach { case ((n, q), s) =>
      n := Mux(redirecting && redirSlot === s.U, pcAfterThis,
               Mux(step && issueSlot === s.U, q.pc + 1.U, q.pc))
    }
  }
  wireSlotChoice()
  runPipeline()
  // The flags and slot of the instruction at its operands (stage cOperands), and its exec mask.
  val flagsX = BorgLane.later(true.B)(RegEnable(opFlags, 0.U.asTypeOf(opFlags), issuing),
                                      cfg.cBusyLoad - cfg.cOperands)
  val slotX = BorgLane.later(true.B)(RegEnable(issueSlot, issuing), cfg.cBusyLoad - cfg.cOperands)
  val execMask = exec.io.mask(slotX)
  io.csrSlot := BorgLane.later(true.B)(slotX, cfg.cOperands - 1)
  io.slotBusy := VecInit(slots.map(q => q.running || q.startPending))

  // cfg.laneSerial: kept past the operand stage for the shared datapath's turns.
  private def keep[T <: Data](x: T): T = if (!cfg.laneSerial) x else {
    val first = RegNext(issuing, false.B); Mux(first, x, RegEnable(x, first)) }
  val (uniformData, funct3Del) = { val (u, f) = wireUniformRead(); (keep(u), keep(f)) }
  val ovs = { val (a, b) = wireRvOperands(); (keep(a), keep(b)) }

  val lanes = Seq.fill(cfg.fragLanes)(Module(new BorgLane(cfg)))
  lanes.zipWithIndex.foreach { case (lane, i) =>
    lane.io.regs        := regs
    lane.io.slot        := issueSlot
    lane.io.opFlags     := opFlags
    lane.io.stages      := stages
    lane.io.running     := io.status.running
    lane.io.fmaStart    := issuing
    lane.io.decode      := decoding
    lane.io.advance     := true.B
    lane.io.seqBusy     := io.seqBusy
    lane.io.idsHere     := idsHere
    lane.io.gprCopy     := io.gprCopy
    lane.io.uniformData := uniformData
    lane.io.funct3Del   := funct3Del
    lane.io.ovA         := ovs._1
    lane.io.ovB         := ovs._2
    lane.io.bus.address    := io.bus.address
    lane.io.bus.data_in    := io.bus.data_in
    lane.io.bus.is_writing := io.bus.is_writing
    lane.io.bus.is_reading := io.bus.is_reading
    lane.io.execActive  := execMask(i)
    lane.io.execAny     := execMask.orR   // EXANY's answer: stable while it executes
    lane.io.covMask     := io.laneCoverage(i)
    lane.io.dstWord     := io.laneDst(i)
    lane.io.ids.mode    := io.ids.mode
    lane.io.ids.r30     := io.ids.r30(i)
    lane.io.ids.r31     := io.ids.r31(i)
    lane.io.iter        := io.iter(i)
    lane.io.pixelOrigin := io.pixelOrigin
    io.csrWrite(i)      := lane.io.csrWrite
  }
  io.regReadData := lanes(0).io.regReadData
  io.status.running := slots.map(_.running).reduce[Bool](_ || _)
  io.status.autoRunPending := slots.map(_.startPending).reduce[Bool](_ || _)
  io.slotStatus.zip(slots).foreach {
    case (st, q) => st.running := q.running; st.autoRunPending := q.startPending }
  io.iterSlot := issueSlot
  io.branchDivergent := branchDivergent
  io.execFault       := exec.io.fault
  io.barrier.foreach(_.zip(slots).foreach { case (b, q) =>
    b.hit      := q.atBarrier
    b.resumePC := q.barrierPC
    b.depth    := q.barrierDepth
  })
  io.idsSlot := issueSlot

  // The units' register writes; at most one unit runs at a time.
  lanes.map(_.io.memWrite).foreach { mw => mw.en := false.B; mw.addr := 0.U; mw.data := 0.U }

  private val zTestUnit = Module(new ZTestUnit(cfg))
  io.zTestSlot := attach(zTestUnit.io, _.ztest, fence = true)
  io.zTestReq := zTestUnit.io.req
  zTestUnit.io.done := io.zTestDone

  private val memUnit = Module(new MemUnit(cfg))
  private val memSlot = attach(memUnit.io, f => f.load || f.store || f.sout || f.fattr, depth = 2)
  io.helperSlot := memSlot
  memUnit.io.record     := io.record
  memUnit.io.record.attrBase :=
    Mux(slots(memSlot).byRasterizer, slots(memSlot).attrBase, io.record.attrBase)
  memUnit.io.record.outBase  :=
    Mux(slots(memSlot).byRasterizer, slots(memSlot).outBase, io.record.outBase)
  memUnit.io.record.outInterleave :=
    Mux(slots(memSlot).byRasterizer, slots(memSlot).outInterleave, io.record.outInterleave)
  memUnit.io.laneHelper := io.laneHelper
  memUnit.io.seqBusy    := io.seqBusy
  memUnit.io.cacheOk    := !slots(slotX).fetchRast && !slots(slotX).fetchSetup   // at its operands
  memUnit.io.flush      := io.descWritten || io.control.start

  private val texUnit = Module(new TexUnit(cfg))
  attach(texUnit.io, f => f.tex || f.texa || f.texs)
  // a dispatch may sample what the last wrote
  texUnit.io.descWritten := io.descWritten || io.control.start
  io.issueStats.tex := texUnit.io.prof

  attach(Module(new ExpLogUnit(cfg)).io, _.explog)
  rasterUnit.foreach { rasterUnit =>
    val rastSlot = attach(rasterUnit.io, _.rast, fence = true)
    rasterUnit.io.single := io.drawSingle
    rasterUnit.io.tileTest <> io.tileTest
    rasterUnit.io.page := slots(rastSlot).page
    rasterUnit.io.unifData := uniformMem.read(
      if (cfg.maxUniforms > 32) Cat(slots(rastSlot).page, rasterUnit.io.unifIdx) else
        rasterUnit.io.unifIdx,
      rasterUnit.io.unifEn)
  }
  if (!cfg.hasRasterUnit) Module(new TileTestUnit(cfg)).io <> io.tileTest
  // The lanes' write port, when write-back leaves it free, to one unit at a time.
  locally {
    val grant = PriorityEncoderOH(wbWants.toSeq)
    wbUnits.zip(grant).foreach { case (u, g) => u.wbReady := !wbBusy && g }
  }
  locally {
    val starved  = RegInit(0.U(2.W))
    val holdOff  = RegInit(0.U(log2Ceil(cfg.cBusyLoad + 1).W))
    val starving = wbWants.reduce[Bool](_ || _) && wbBusy
    starved := Mux(starving, Mux(starved === 3.U, 3.U, starved + 1.U), 0.U)
    wbBubble := starved >= 2.U && holdOff === 0.U
    holdOff := Mux(wbBubble, (cfg.cBusyLoad - 1).U, Mux(holdOff === 0.U, 0.U, holdOff - 1.U))
  }
  locally {
    val issue = Mux(issuing && opFlags.unit, UIntToOH(issueSlot, cfg.quadSlots), 0.U)
    pending.zipWithIndex.foreach { case (p, s) =>
      p := (p + issue(s).asUInt -
            PopCount(unitDone.map { case (done, sl) => done && sl === s.U }.toSeq))(2, 0)
    }
  }

  // The memory port: the sampler, the instruction cache, the memory unit, in that order; a request
  // keeps the port until it is answered.
  locally {
    GpuMemIO.arbitrate(Seq(texUnit.io.mem, fetch.io.mem, memUnit.io.mem), io.gpuMem)
    io.memBusy := texUnit.io.busy || fetch.io.filling || memUnit.io.busy
  }

  wireBranch()
  locally {
    val ex = at(cfg.cOperands) && flagsX.execOp
    exec.io.slot := slotX
    exec.io.startSlot := Mux(io.coreTrigger.valid, io.triggerSlot, 0.U(cfg.slotBits.W))
    exec.io.push := ex && flagsX.expush; exec.io.els := ex && flagsX.exelse;
    exec.io.pop := ex && flagsX.expop
    exec.io.cond := VecInit(lanes.map(_.io.recARaw))
    // A compute quad starts with only its real invocations: a workgroup may not fill the quad.
    exec.io.start.valid := io.control.start || io.coreTrigger.valid
    // The setup ROM is scalar: lane 0 alone, so each of its SOUTs stores once.
    exec.io.start.bits  := Mux(io.coreTrigger.valid && io.coreTrigger.isSetup, 1.U,
      Mux(io.ids.mode && io.coreTrigger.valid, io.ids.laneMask, allLanes))
    exec.io.startDepth  := Mux(io.ids.mode && io.coreTrigger.valid, io.ids.depth, 0.U)
  }

  // DDX/DDY: lane 1 - lane 0 and lane 2 - lane 0 of rs1 (TL, TR, BL, BR, see BorgIterator); fine
  // (rs2 = 1) takes each lane's own row for x (1-0 or 3-2) and column for y (2-0 or 3-1). The
  // lane's FMA adds crossA and crossC = -lo.
  locally {
    val a = VecInit(lanes.map(_.io.recARaw))
    def neg(x: UInt): UInt = Cat(~x(cfg.totalBits - 1), x(cfg.totalBits - 2, 0))
    lanes.zipWithIndex.foreach { case (lane, i) =>
      val (xHi, xLo) = if ((i & 2) != 0) (3, 2) else (1, 0)
      val (yHi, yLo) = if ((i & 1) != 0) (3, 1) else (2, 0)
      val hi = Mux(flagsX.fine, Mux(flagsX.ddy, a(yHi), a(xHi)), Mux(flagsX.ddy, a(2), a(1)))
      val lo = Mux(flagsX.fine, Mux(flagsX.ddy, a(yLo), a(xLo)), a(0))
      lane.io.crossA := hi
      lane.io.crossC := neg(lo)
    }
    if (cfg.laneSerial) {
      val sh = Module(new SharedLaneDatapath(cfg))
      sh.io.start   := at(cfg.cOperands)
      sh.io.flags   := flagsX
      sh.io.a       := a
      sh.io.b       := VecInit(lanes.map(_.io.recBRaw))
      sh.io.c       := VecInit(lanes.map(_.io.recCRaw))
      sh.io.crossA  := VecInit(lanes.map(_.io.crossA))
      sh.io.crossC  := VecInit(lanes.map(_.io.crossC))
      sh.io.execAny := execMask.orR
      sh.io.covMask := io.laneCoverage
      sh.io.dstWord := io.laneDst
      lanes.zip(sh.io.res).foreach { case (l, r) => l.io.serialRes.get := r }
    }
  }

  /** Issue into the stages, advance them and the PC; start, stop and trigger programs; the DMA
    * and MMIO writes of IMEM and the uniforms. */
  private def runPipeline(): Unit = {
    // @doc:fetch-execute
    stages := Cat(issuing && !opFlags.barrier, stages(cfg.cBusyLoad - 1, 1))
    slots.zip(newPC).foreach { case (q, n) => q.pc := n }
    when(decoding && fetchReady) {
      when(halting) {
        running        := false.B
        slot.atBarrier := false.B
      }.elsewhen(barrierStop) {
        // The compute sequencer resumes the invocation one word past the BARRIER.
        running        := false.B
        slot.atBarrier := true.B
        slot.barrierPC := (programCounter + 1.U)(cfg.pcBits - 1, 0)
        slot.barrierDepth := exec.io.depth(issueSlot)
      }
    }

    when(io.control.start) {
      startSlot.running := true.B
      startSlot.byRasterizer := false.B
      startSlot.fetchRast := false.B
      startSlot.fetchSetup := false.B
      startSlot.fragment := false.B
    }
    when(io.control.reset) {
      startSlot.pc := io.control.startPC
      startSlot.running := false.B
      stages := 0.U
    }
    // @doc:end

    when(io.coreTrigger.valid) {
      trigSlot.pc := io.coreTrigger.pc(cfg.pcBits - 1, 0)
      trigSlot.startPending := true.B
      trigSlot.byRasterizer := true.B
      trigSlot.fetchRast := io.coreTrigger.isRast
      trigSlot.fetchSetup := io.coreTrigger.isSetup
      trigSlot.fragment := io.coreTrigger.fragment
      when(!io.coreTrigger.fragment) {
        trigSlot.page := io.uniformPage; trigSlot.ctx := io.ctx
        trigSlot.attrBase := io.record.attrBase
        trigSlot.outBase := io.record.outBase; trigSlot.outInterleave := io.record.outInterleave
      }
      if (BorgDebug.trace) printf("[CORE] coreTrigger pc=%d isRast=%d\n",
        io.coreTrigger.pc, io.coreTrigger.isRast)
    }
    slots.foreach { q =>
      when(q.startPending) {
        q.running := true.B
        q.startPending := false.B
      }
    }

    val mmioImemWrite =
        // 128 + 72*4
        io.bus.is_writing && io.bus.address >= BorgGpuRegs.imem_offset && io.bus.address < 416.U
    fetch.io.load.valid := io.dmaImemWrite.en || mmioImemWrite
    fetch.io.load.bits.addr :=
      Mux(io.dmaImemWrite.en, io.dmaImemWrite.addr, (io.bus.address - BorgGpuRegs.imem_offset) >> 2)
    fetch.io.load.bits.data := Mux(io.dmaImemWrite.en, io.dmaImemWrite.data, io.bus.data_in)

    val mmioUnifWrite =
        // 432 + 128
        io.bus.is_writing && io.bus.address >= BorgGpuRegs.uniform_offset && io.bus.address < 560.U
    val unifIdx = (io.bus.address - BorgGpuRegs.uniform_offset) >> 2
    val unifWen  = io.dmaUniformWrite.en || mmioUnifWrite
    val unifAddr = if (cfg.maxUniforms > 32)
      Mux(io.dmaUniformWrite.en, io.dmaUniformWrite.addr,
          Cat(io.control.uniformWritePage, unifIdx(4, 0)))
    else
      Mux(io.dmaUniformWrite.en, io.dmaUniformWrite.addr(4, 0), unifIdx(4, 0))
    val unifData = Mux(io.dmaUniformWrite.en, io.dmaUniformWrite.data,
                       io.bus.data_in(config.totalBits - 1, 0))
    when(unifWen) { uniformMem.write(unifAddr, unifData) }
    rasterUnit.foreach { r =>
      r.io.pageWritten.valid := unifWen
      r.io.pageWritten.bits  := (if (cfg.maxUniforms > 32) unifAddr >> 5 else 0.U) }
  }

  /** Operands that are no register: x0, LUI's zero, AUIPC's address, immediates, CSRs. Latched
    * with the uniform read. */
  private def wireRvOperands(): (Valid[UInt], Valid[UInt]) = {
    val opEn = decoding || stages(cfg.cBusyLoad - 1, 1).orR
    val rv = RvInt(fetchedInstruction)
    val w = cfg.totalBits
    def latch(valid: Bool, bits: UInt) = {
      val v = Wire(Valid(UInt(w.W)))
      v.valid := RegEnable(valid, false.B, opEn); v.bits := RegEnable(bits(w - 1, 0), opEn)
      v
    }
    val root = DrawContext(cfg, io.root, io.ctxCtl)(slot.ctx)
    val csrValue = MuxLookup(rv.csr, 0.U(w.W))(Seq(Csr.Root.U -> root,
      Csr.Attachment.U -> io.attIndex.pad(w), Csr.Slot.U -> issueSlot.pad(w),
      Csr.FrontFacing.U -> Mux(io.frontFacing, 1.U(w.W), 0.U(w.W))))
    (latch(rv.aZero || rv.auipc || rv.csrrs && !rv.csrReg && !rv.csrWin,
           Mux(rv.csrrs, csrValue, Mux(rv.auipc, (programCounter << 2).pad(32), 0.U(32.W)))),
     latch(rv.bZero || rv.bImm || rv.csrrs, Mux(rv.bImm, rv.imm, 0.U(32.W))))
  }

  /** The uniform window's word at rs1, one read for every lane, and funct3 to pick it. */
  private def wireUniformRead(): (UInt, UInt) = {
    val opEn = decoding || stages(cfg.cBusyLoad - 1, 1).orR
    val funct3 = RegEnable(opFlags.funct3, opEn)
    val addr = if (cfg.maxUniforms > 32) {
      // In a render, the fragment constant window is the draw context's page, whatever page the
      // triangle is in. Each slot's address, then the pick: issueSlot comes late.
      VecInit((0 until S).map { q =>
        val (st, rs1) = (slots(q), decoded(q)._1.rs1(4, 0))
        val window = st.fragment && io.render && rs1 >= BorgSetupRom.Record.FsConstFirst.U
        Cat(Mux(st.byRasterizer, Mux(window, st.ctx, st.page), io.control.uniformWritePage), rs1)
      })(issueSlot)
    } else {
      regs.rs1(4, 0)
    }
    val data = uniformMem.read(addr, opEn)
    (Mux(RegNext(opEn, false.B), data, 0.U), funct3)
  }

  private def pipeWrites(f: FpuOpFlags): Bool = !f.branch && !f.execOp && !f.rvNoWrite && !f.unit
  /** The registers an instruction writes: rd until rd + n, modulo 32. */
  private def dest(f: FpuOpFlags, r: RegIndices): (UInt, UInt) = (r.rd,
    Mux(f.tex, 4.U(3.W), Mux(f.fattr, 3.U, Mux(f.load || f.explog || pipeWrites(f), 1.U, 0.U))))
  private def within(x: UInt, d: (UInt, UInt)): Bool = (x - d._1)(4, 0) < d._2
  private def overlap(a: (UInt, UInt), b: (UInt, UInt)): Bool =
    a._2 =/= 0.U && within(a._1, b) || b._2 =/= 0.U && within(b._1, a)

  /** Connects a multi-cycle unit, which takes the instructions `mine` picks, up to `depth` at a
    * time in order. It runs beside the pipeline; its slot counts it in `pending` and goes on
    * issuing, except an instruction that reads or writes the destinations of one in the unit,
    * orders memory against it, or follows a `fence` one. Returns the slot of the oldest. */
  private def attach(u: CoreUnitIO, mine: FpuOpFlags => Bool, fence: Boolean = false,
                     depth: Int = 1): UInt = {
    val issue = issuing && mine(opFlags)
    u.issue.valid := issue
    u.issue.bits.word := fetchedInstruction
    u.issue.bits.regs := regs
    u.atOps := at(cfg.cOperands) && mine(flagsX)
    u.mask  := execMask
    u.a := VecInit(lanes.map(_.io.recARaw)); u.b := VecInit(lanes.map(_.io.recBRaw));
    u.c := VecInit(lanes.map(_.io.recCRaw))
    // The instructions in the unit, oldest first; another one waits while they fill it.
    // full(i): at least i + 1 in the unit
    val full = RegInit(VecInit(Seq.fill(depth)(false.B)))
    when(issue && !u.finish) { full := VecInit(true.B +: full.init) }
      .elsewhen(u.finish && !issue) { full := VecInit(full.tail :+ false.B) }
    val held = Reg(Vec(depth, new UnitHeld(cfg.slotBits)))
    when(u.finish) { (1 until depth).foreach(i => held(i - 1) := held(i)) }
    when(issue) {
      val at = PopCount(full) - u.finish.asUInt
      val h = held(if (depth == 1) 0.U(0.W) else at(log2Ceil(depth) - 1, 0))
      h.slot := issueSlot; h.rd := regs.rd; h.n := dest(opFlags, regs)._2; h.tex := opFlags.tex
      h.memWr := VecInit(views.map(_.memWr))(issueSlot)
    }
    val unitSlot = held(0).slot
    unitDone += (u.finish -> unitSlot)
    u.slot := slotX
    wbWants += u.wbWant
    wbUnits += u
    views.foreach(v => when(mine(v.flags) && full.last) { v.unitBusy := true.B })
    for ((e, i) <- held.zipWithIndex) {
      val d = (e.rd, e.n)
      views.zipWithIndex.foreach { case (v, s) =>
        val raw = v.reads.map { case (used, rs) => used && within(rs, d) }.reduce[Bool](_ || _)
        // A store may not overtake a TEX, nor a TEX a store; spills and SOUT never meet textures.
        val order = e.memWr && v.flags.tex || e.tex && v.memWr
        when(full(i) && is(e.slot, s) && (fence.B || raw || overlap(v.dest, d) || order)) {
          v.unitWait := true.B }
      }
    }
    lanes.zip(u.wb).foreach { case (l, w) =>
      when(w.en) {
        l.io.memWrite.en := true.B; l.io.memWrite.addr := LaneRegFile.addr(cfg, unitSlot, w.addr);
        l.io.memWrite.data := w.data }
    }
    unitSlot
  }

  /** The issuing slot, the slot the fetch reads for, and the words kept. */
  private def wireSlotChoice(): Unit = {
    val live = slots.map(q => q.running || q.startPending)
    // Idle, slot 0: MMIO reads it, and a constant slot in the read address would keep the
    // register file out of block RAM.
    val idle = !live.reduce[Bool](_ || _)
    val can  = VecInit((0 until S).map(s => slots(s).running && inHand(s) && ok(s)))
    // None can issue: the first with a word, else the first running, for the wait counters.
    val held = VecInit((0 until S).map(s => slots(s).running && inHand(s)))
    issueSlot := (if (S == 1) 0.U else {
      val order = after(lastSlot)
      PriorityMux(order.map(can(_)) ++ order.map(held(_)) ++ order.map(slots(_).running) :+
                    true.B, order ++ order ++ order :+ Mux(idle, 0.U, lastSlot))
    })
    val used = decoding && fetchReady
    val stops = used && (halting || barrierStop)
    when(used) { lastSlot := issueSlot }
    val imemChange = fetch.io.load.valid || io.icacheFlush
    val flushNow = WireDefault(VecInit(Seq.fill(S)(false.B)))
    // A branch's slot reads again once it redirects.
    val branchAhead = (0 until S).map(s => mine(s)(redirect + 1 to cfg.cBusyLoad)(_.branch) ||
      issuing && opFlags.branch && is(issueSlot, s))
    val need = VecInit((0 until S).map { s =>
      if (!keep) {
        (live(s) || (if (s == 0) io.control.start else false.B)) && !restart(s) &&
          !branchAhead(s) && !(stops && is(issueSlot, s))
      } else {
        // The words read ahead go on a redirect, (re)start, halt or BARRIER, IMEM change or miss;
        // the slot then reads at its PC. A word past the two is dropped and read again.
        val use = used && is(issueSlot, s)
        val flush = redirecting && is(redirSlot, s) || restart(s) || imemChange ||
          stops && is(issueSlot, s) || missed(s) ||
          (if (s == 0) io.control.start && (slots(0).fetchRast || slots(0).fetchSetup) else false.B)
        val left = bufCnt(s) - use.asUInt
        val over = arrived(s) && left === 2.U
        when(use) { bufWord(s)(0) := bufWord(s)(1) }
        when(arrived(s) && !over) { bufWord(s)(left(0)) := fetch.io.word }
        bufCnt(s) := Mux(flush, 0.U, left + (arrived(s) && !over).asUInt)
        when(over) { readPc(s) := readPc(s) - 1.U }
        val inFlight = fetchedReq && is(fetchedSlot, s)
        // A read in a restart's cycle is void (squashed): the trigger stays off the address.
        val n = (live(s) || (if (s == 0) io.control.start else false.B)) && !haltIn(s) &&
          !mine(s)(redirect + 1 to cfg.cBusyLoad)(_.branch) &&
          bufCnt(s) <= 1.U && bufCnt(s) +& inFlight.asUInt <= 2.U
        when(fetchReq && is(fetchSlot, s)) { readPc(s) := readAt(s.U) + 1.U; resync(s) := false.B }
        when(flush) { resync(s) := true.B }
        flushNow(s) := flush
        n
      }
    })
    squashed := fetchReq && flushNow(fetchSlot)
    fetchReq  := need.asUInt.orR
    // The slot whose miss was filled reads first, until its word arrives: another's miss could
    // evict the line before it, and a read squashed after the fill does not count.
    val owner = RegEnable(RegNext(fetchedSlot), fetch.io.missing && !RegNext(fetch.io.missing))
    val first = RegInit(false.B)
    when(fetch.io.missing) { first := true.B }
      .elsewhen(!need(owner) || arrived(owner)) { first := false.B }
    fetchSlot := (if (S == 1) 0.U else {
      val order = after(fetchedSlot)
      val next  = PriorityMux(order.map(need(_)) :+ true.B, order :+ fetchedSlot)
      Mux(first && need(owner), owner, next)
    })
  }

  /** BEQ..BGEU decide on the lowest active lane at the operands, JAL always jumps; the PC
    * redirects a stage later. A condition that differs between active lanes sets the sticky
    * branchDivergent: the quad has one PC, so such a branch cannot be right for every lane. */
  private def wireBranch(): Unit = {
    // Delayed as flagsX: another slot's branch can issue before this one reaches its operands.
    val rv = RvInt(BorgLane.later(true.B)(RegEnable(fetchedInstruction, issuing && opFlags.branch),
                                          cfg.cBusyLoad - cfg.cOperands))
    val conds = lanes.map(l => rv.cond(l.io.recARaw, l.io.recBRaw))
    val lead  = PriorityMux(execMask.asBools, conds)
    val taken = (rv.br && lead) || rv.jal
    val offset = Mux(rv.jal, rv.jalOff, rv.brOff)
    when(at(cfg.cOperands)) {
      brTakenReg  := flagsX.branch && taken
      brTargetReg := (slots(slotX).pc.zext + offset).asUInt(cfg.pcBits - 1, 0)
      val split = conds.zip(execMask.asBools).map {
        case (c, on) => on && c =/= lead }.reduce[Bool](_ || _)
      when(flagsX.branch && rv.br && split) {
        branchDivergent := true.B
        if (BorgDebug.trace) printf("[BR] DIVERGENT pc=%d\n", slots(slotX).pc)
      }
      if (BorgDebug.trace) when(flagsX.branch) {
        printf("[BR] pc=%d taken=%d target=%d\n", slots(slotX).pc, taken, offset) }
    }
  }
}
