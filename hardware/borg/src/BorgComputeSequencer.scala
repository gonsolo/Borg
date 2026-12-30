// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package borg

import chisel3._
import chisel3.util._

/** Dispatch parameters, latched at `start`: the MMIO registers may change mid-dispatch. */
class ComputeDispatchIO extends Bundle {
  val start      = Input(Bool())
  val pc         = Input(UInt(6.W))
  val groupsX    = Input(UInt(16.W))
  val groupsY    = Input(UInt(16.W))
  val groupsZ    = Input(UInt(16.W))
  val localX     = Input(UInt(8.W))
  val localY     = Input(UInt(8.W))
  // localX * localY * localZ: z is just what x and y carry into.
  val localCount = Input(UInt(8.W))
  // No shared memory and no BARRIER: a workgroup may start while the last one's quads run.
  val independent = Input(Bool())
}

/** Sequencer -> BorgCore: per-lane integer IDs for r30/r31 in place of the pixel centre
  * (invocation IDs, or VertexIndex/InstanceIndex), and the lanes a trigger starts with. */
class InvocationIdsIO(val cfg: BorgConfig) extends Bundle {
  val mode     = Bool()
  val laneMask = UInt(cfg.fragLanes.W)
  val r30      = Vec(cfg.fragLanes, UInt(cfg.totalBits.W))  // LocalInvocationIndex
  // LocalInvocationID, x | y << 10 | z << 20
  val r31      = Vec(cfg.fragLanes, UInt(cfg.totalBits.W))
  val depth    = UInt(8.W)   // exec-mask levels a BARRIER resume starts inside
}

/** BorgCore -> BorgComputeSequencer: why the invocation that just stopped did so. */
class ComputeBarrierIO extends Bundle {
  val hit      = Bool()      // stopped at BARRIER, not HALT
  val resumePC = UInt(CoreTriggerIO.PcBits.W)  // valid only when hit; may lie past IMEM
  val depth    = UInt(8.W)   // its exec-mask depth there
}

/** BorgComputeSequencer -> BorgCore: copy register `reg` of slot 0 to slot `slot`. */
class GprCopyIO(val cfg: BorgConfig) extends Bundle {
  val slot = UInt(cfg.slotBits.W)
  val reg  = UInt(5.W)
}

class BorgComputeSequencerIO(val cfg: BorgConfig) extends Bundle {
  val mmio         = new ComputeDispatchIO
  val busy         = Output(Bool())
  val done         = Output(Bool())
  val coreTrigger  = new CoreTriggerIO
  val triggerSlot  = Output(UInt(cfg.slotBits.W))
  val slotStatus   = Flipped(Vec(cfg.quadSlots, new CoreStatusIO))
  val barrier      = Input(Vec(cfg.quadSlots, new ComputeBarrierIO))
  // The slot whose r30/r31 the lanes read this cycle.
  val idsSlot      = Input(UInt(cfg.slotBits.W))
  val lanes        = Output(new InvocationIdsIO(cfg))
  val page         = Output(UInt(cfg.pageBits.W))   // the uniform page a trigger's quad reads
  val gprCopy      = Output(Valid(new GprCopyIO(cfg)))
  val uniformWrite = new MemWritePort(cfg.unifAddrBits, cfg.totalBits)
  // Sticky until the next start: quads of one workgroup disagreed about a BARRIER.
  val barrierFault = Output(Bool())
}

/** vkCmdDispatch on the shader core: a workgroup runs as quads through the graphics
  * `coreTrigger`, one in each free quad slot. r30/r31 hold LocalInvocationIndex/ID, u29-u31 of
  * page 0 hold WorkgroupID, and a partial last quad masks its missing lanes. A dispatch of more
  * than a quad per workgroup first copies slot 0's registers, where MMIO writes its presets, to
  * the other slots.
  *
  * BARRIER: run every quad up to the barrier, then every quad again from its resume PC
  * (a new segment). Quads that disagree about the barrier set `barrierFault` and end the
  * workgroup instead of hanging. A workgroup ends when its last quad does, unless the dispatch's
  * workgroups are independent: then the next one starts once its last quad is handed out, its
  * WorkgroupID in the next uniform page.
  */
class BorgComputeSequencer(val cfg: BorgConfig = BorgConfig.Nexys) extends Module {
  val io = IO(new BorgComputeSequencerIO(cfg))
  private val N = cfg.fragLanes
  private val S = cfg.quadSlots

  private val sIdle :: sCopy :: sWgIds :: sNext :: sLane :: sTrigger :: sDone :: Nil = Enum(7)
  private val state = RegInit(sIdle)

  private val pc      = RegInit(0.U(6.W))  // dispatch entry point (segment 0 of every workgroup)
  private val groupsX = RegInit(0.U(16.W))
  private val groupsY = RegInit(0.U(16.W))
  private val groupsZ = RegInit(0.U(16.W))
  private val sizeX   = RegInit(0.U(8.W))
  private val sizeY   = RegInit(0.U(8.W))
  private val count   = RegInit(0.U(8.W))
  private val indep   = RegInit(false.B)

  private val wgX = RegInit(0.U(16.W))
  private val wgY = RegInit(0.U(16.W))
  private val wgZ = RegInit(0.U(16.W))

  private val segStartPC    = RegInit(0.U(CoreTriggerIO.PcBits.W))
  private val segSawBarrier = RegInit(false.B)  // some quad this segment stopped at BARRIER
  private val segSawHalt    = RegInit(false.B)  // some quad this segment stopped at HALT
  private val segResumePC   = RegInit(0.U(CoreTriggerIO.PcBits.W)) // valid once segSawBarrier
  private val segResumeDepth = RegInit(0.U(8.W))
  private val segDepth      = RegInit(0.U(8.W))
  private val barrierFault  = RegInit(false.B)

  // The next invocation to hand out, as a linear index and as (x, y, z).
  private val lin = RegInit(0.U(8.W))
  private val lx  = RegInit(0.U(8.W))
  private val ly  = RegInit(0.U(8.W))
  private val lz  = RegInit(0.U(8.W))

  private val lane    = RegInit(0.U(log2Up(N).W))
  private val laneSel: UInt = lane
  private val uniIdx  = RegInit(0.U(2.W))
  // Each slot's quad: its lanes' LocalInvocationIndex and ID; the quad being filled, its lanes.
  private val laneIdx = RegInit(VecInit(Seq.fill(S)(VecInit(Seq.fill(N)(0.U(8.W))))))
  private val laneId  = RegInit(VecInit(Seq.fill(S)(VecInit(Seq.fill(N)(0.U(30.W))))))
  private val laneOn  = RegInit(VecInit(Seq.fill(N)(false.B)))
  private val fill    = RegInit(0.U(cfg.slotBits.W))
  // The workgroup's uniform page, and the page of each slot's quad.
  private val page     = RegInit(0.U(cfg.pageBits.W))
  private val slotPage = RegInit(VecInit(Seq.fill(S)(0.U(cfg.pageBits.W))))
  private val nextPage = if (cfg.uniformPages > 1) page + 1.U else page
  private val copyAt  = RegInit(0.U((cfg.slotBits + 5).W))

  // Slots running a quad of this segment; a slot finishes when it stops running.
  private val ours = RegInit(VecInit(Seq.fill(S)(false.B)))
  private val active = VecInit(io.slotStatus.map(st => st.running || st.autoRunPending))
  private val finished = VecInit((0 until S).map(k => ours(k) && RegNext(active(k), false.B) &&
    !active(k)))
  private val free = VecInit((0 until S).map(k => !ours(k) && !active(k)))

  io.busy := state =/= sIdle
  io.done := state === sDone
  io.barrierFault := barrierFault

  io.coreTrigger.valid  := state === sTrigger
  io.coreTrigger.pc     := segStartPC
  io.coreTrigger.isRast := false.B
  io.coreTrigger.isSetup := false.B
  io.coreTrigger.fragment := false.B
  io.triggerSlot := fill
  io.page := page

  io.lanes.mode     := state =/= sIdle
  io.lanes.laneMask := laneOn.asUInt
  io.lanes.depth    := segDepth
  for (i <- 0 until N) {
    io.lanes.r30(i) := laneIdx(io.idsSlot)(i)
    io.lanes.r31(i) := laneId(io.idsSlot)(i)
  }

  io.gprCopy.valid     := state === sCopy
  io.gprCopy.bits.slot := (copyAt >> 5) + 1.U
  io.gprCopy.bits.reg  := copyAt(4, 0)

  io.uniformWrite.en   := state === sWgIds
  io.uniformWrite.addr := Cat(page, 29.U(5.W) + uniIdx)
  io.uniformWrite.data := MuxLookup(uniIdx, wgZ)(Seq(0.U -> wgX, 1.U -> wgY))

  // Restart the quad walk and rewrite the workgroup IDs (harmless for a new segment).
  private def beginSegment(startPC: UInt, depth: UInt = 0.U): Unit = {
    segStartPC    := startPC
    segDepth      := depth
    segSawBarrier := false.B
    segSawHalt    := false.B
    uniIdx := 0.U
    state  := sWgIds
  }

  // The quads that stopped this cycle; segSaw* hold the earlier ones.
  private val hits = VecInit((0 until S).map(k => finished(k) && io.barrier(k).hit))
  private val halts = VecInit((0 until S).map(k => finished(k) && !io.barrier(k).hit))
  private val firstHit = PriorityEncoder(hits)
  private val hitPC = io.barrier(firstHit).resumePC
  private val sawBarrierNext = segSawBarrier || hits.asUInt.orR
  private val sawHaltNext    = segSawHalt || halts.asUInt.orR
  private val resumePCNext = Mux(segSawBarrier, segResumePC, hitPC)
  private val resumeDepthNext = Mux(segSawBarrier, segResumeDepth, io.barrier(firstHit).depth)
  when(hits.asUInt.orR || halts.asUInt.orR) {
    when(sawBarrierNext && sawHaltNext) { barrierFault := true.B }
    when((0 until S).map(k => hits(k) && io.barrier(k).resumePC =/= resumePCNext)
      .reduce[Bool](_ || _)) { barrierFault := true.B }
    when(!segSawBarrier && hits.asUInt.orR) {
      segResumePC := hitPC
      segResumeDepth := io.barrier(firstHit).depth
    }
    segSawBarrier := sawBarrierNext
    segSawHalt    := sawHaltNext
  }
  (0 until S).foreach(k => when(finished(k)) { ours(k) := false.B })
  private val left = (ours.asUInt & ~finished.asUInt).orR
  private val pageBusy = (0 until S).map(k => ours(k) && !finished(k) && slotPage(k) === nextPage)
    .reduce[Bool](_ || _)
  private val more = wgX +& 1.U < groupsX || wgY +& 1.U < groupsY || wgZ +& 1.U < groupsZ
  // The next workgroup's IDs.
  private def advance(): Unit = {
    when(wgX +& 1.U < groupsX) {
      wgX := wgX + 1.U
    }.elsewhen(wgY +& 1.U < groupsY) {
      wgX := 0.U
      wgY := wgY + 1.U
    }.otherwise {
      wgX := 0.U
      wgY := 0.U
      wgZ := wgZ + 1.U
    }
    page := nextPage
    beginSegment(pc)
  }

  switch(state) {
    is(sIdle) {
      when(io.mmio.start) {
        pc      := io.mmio.pc
        groupsX := io.mmio.groupsX
        groupsY := io.mmio.groupsY
        groupsZ := io.mmio.groupsZ
        sizeX   := io.mmio.localX
        sizeY   := io.mmio.localY
        count   := io.mmio.localCount
        indep   := io.mmio.independent
        page    := 0.U
        wgX := 0.U; wgY := 0.U; wgZ := 0.U
        barrierFault := false.B
        copyAt := 0.U
        val empty = io.mmio.groupsX === 0.U || io.mmio.groupsY === 0.U || io.mmio.groupsZ === 0.U ||
                    io.mmio.localX === 0.U || io.mmio.localY === 0.U || io.mmio.localCount === 0.U
        // A workgroup of one quad runs in slot 0 alone.
        when(empty) { state := sDone }
          .elsewhen((io.mmio.localCount > N.U || io.mmio.independent) && (S > 1).B) {
            state := sCopy
          }
          .otherwise { beginSegment(io.mmio.pc) }
      }
    }

    // Every register of slot 0 to slots 1 until S, one a cycle.
    is(sCopy) {
      copyAt := copyAt + 1.U
      if (S > 1) when(copyAt === ((S - 1) * 32 - 1).U) { beginSegment(pc) }
    }

    is(sWgIds) {
      uniIdx := uniIdx + 1.U
      when(uniIdx === 2.U) {
        lin := 0.U; lx := 0.U; ly := 0.U; lz := 0.U
        state := sNext
      }
    }

    // The next quad into a free slot; once every quad has run, the segment's end.
    is(sNext) {
      when(lin < count) {
        when(free.asUInt.orR) {
          fill := PriorityEncoder(free)
          lane := 0.U
          state := sLane
        }
      }.elsewhen(indep && more) {
        when(!pageBusy) { advance() }
      }.elsewhen(!left) {
        when(sawBarrierNext && !sawHaltNext) {
          beginSegment(resumePCNext, resumeDepthNext)
        }.elsewhen(more) {
          advance()
        }.otherwise {
          state := sDone
        }
      }
    }

    // One lane per cycle needs one wrap-incrementer instead of a chain.
    is(sLane) {
      val valid = lin < count
      laneIdx(fill)(laneSel) := lin
      laneId(fill)(laneSel)  := Cat(lz, 0.U(2.W), ly, 0.U(2.W), lx)
      laneOn(laneSel)  := valid
      when(valid) {
        lin := lin + 1.U
        when(lx + 1.U === sizeX) {
          lx := 0.U
          when(ly + 1.U === sizeY) {
            ly := 0.U
            lz := lz + 1.U
          }.otherwise { ly := ly + 1.U }
        }.otherwise { lx := lx + 1.U }
      }
      lane := lane + 1.U
      when(lane === (N - 1).U) { state := sTrigger }
    }

    is(sTrigger) {
      ours(fill) := true.B
      slotPage(fill) := page
      state := sNext
    }

    is(sDone) { state := sIdle }
  }
}
