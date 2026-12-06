// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package borg.link

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import utest._

/** End-to-end protocol tests across [[BorgLinkMaster]] + [[BorgLinkSlave]].
  *
  * The test impersonates all four endpoints -- SoC, Borg's mmio port, Borg's gpuMem
  * master, and the SDRAM behind MemoryController -- and reproduces the interface
  * hazards exactly, including the ones a naive stub would paper over:
  *
  *   - withdrawing `mmio.req.ready` mid-flight (Borg does this via `autoRunStall`)
  *   - '''withdrawing an already-asserted `mmio.resp.valid`''', which is the case
  *     that motivated holding `resp.ready` unconditionally high in the adapter
  *   - `gpuMem.ready` as a one-cycle pulse with no backpressure
  *   - a burst write pulled one word at a time by `waccept`
  */
object BorgLinkProtocolTests extends TestSuite {

  val TIMEOUT = 4000

  def init(dut: LinkLoopbackHarness, narrow: Boolean = false): Unit = {
    dut.io.linkFast.poke(false.B)
    dut.io.narrow.poke(narrow.B)
    dut.io.socMmio.req.valid.poke(false.B)
    dut.io.socMmio.resp.ready.poke(true.B)
    dut.io.borgMmio.req.ready.poke(false.B)
    dut.io.borgMmio.resp.valid.poke(false.B)
    dut.io.borgMmio.resp.bits.poke(0.U)
    dut.io.borgGpu.req.poke(false.B)
    dut.io.borgGpu.wr.poke(false.B)
    dut.io.borgGpu.addr.poke(0.U)
    dut.io.borgGpu.wlen.poke(1.U)
    dut.io.borgGpu.rlen.poke(0.U)
    dut.io.borgGpu.wdata.poke(0.U)
    dut.io.memGpu.data.poke(0.U)
    dut.io.memGpu.ready.poke(false.B)
    dut.io.memGpu.waccept.poke(false.B)
    dut.io.memGpu.rvalid.poke(false.B)
    dut.reset.poke(true.B)
    dut.clock.step(6)
    dut.reset.poke(false.B)
  }

  def waitLinkUp(dut: LinkLoopbackHarness): Unit = {
    var c = 0
    while (c < 500 && !dut.io.linkUp.peek().litToBoolean) { dut.clock.step(1); c += 1 }
    utest.assert(dut.io.linkUp.peek().litToBoolean)
  }

  /** Step until `cond`, failing the test on timeout rather than hanging. */
  def stepUntil(dut: LinkLoopbackHarness, what: String)(cond: => Boolean): Int = {
    var c = 0
    while (c < TIMEOUT && !cond) { dut.clock.step(1); c += 1 }
    utest.assert(c < TIMEOUT)
    c
  }

  // -- Endpoint impersonation ------------------------------------------------

  /** Act as Borg's mmio port for one transaction.
    *
    * @param readyDelay cycles to withhold `req.ready` (models `autoRunStall`)
    * @param glitchValid assert `resp.valid` for one cycle, withdraw it, then
    *                    reassert -- the hazard that `resp.ready` held high absorbs
    */
  def serveBorgMmio(
      dut: LinkLoopbackHarness,
      respData: Long,
      readyDelay: Int = 0,
      glitchValid: Boolean = false
  ): (Int, Boolean, Long) = {
    stepUntil(dut, "borg req.valid") { dut.io.borgMmio.req.valid.peek().litToBoolean }

    val addr  = dut.io.borgMmio.req.bits.addr.peek().litValue.toInt
    val write = dut.io.borgMmio.req.bits.write.peek().litToBoolean
    val data  = dut.io.borgMmio.req.bits.data.peek().litValue.toLong

    // Withhold ready, as Borg does while the rasterizer is auto-running.
    for (_ <- 0 until readyDelay) dut.clock.step(1)

    if (glitchValid) {
      // Assert resp.valid on the *same* cycle req.ready is granted.  The adapter
      // is still in sMReq then, so its resp.ready is low and nothing can fire;
      // Borg then withdraws valid and reasserts later.  A correct adapter simply
      // waits for a fire and needs no state to recover.
      //
      // (Asserting the glitch any later would not be a hazard at all: resp.ready
      // is held unconditionally high in sMResp, so a "glitch" there is just a
      // legitimate response that fires immediately.)
      dut.io.borgMmio.resp.valid.poke(true.B)
      dut.io.borgMmio.resp.bits.poke(0xbadbad.U)
    }

    dut.io.borgMmio.req.ready.poke(true.B)
    dut.clock.step(1)
    dut.io.borgMmio.req.ready.poke(false.B)

    if (glitchValid) {
      dut.io.borgMmio.resp.valid.poke(false.B)
      dut.clock.step(3)
    }

    dut.io.borgMmio.resp.valid.poke(true.B)
    dut.io.borgMmio.resp.bits.poke(respData.U)
    stepUntil(dut, "borg resp fire") { dut.io.borgMmio.resp.ready.peek().litToBoolean }
    dut.clock.step(1)
    dut.io.borgMmio.resp.valid.poke(false.B)

    (addr, write, data)
  }

  /** Issue one MMIO transaction from the SoC side and return the response. */
  def socMmio(dut: LinkLoopbackHarness, addr: Int, write: Boolean, data: Long): Long = {
    dut.io.socMmio.req.valid.poke(true.B)
    dut.io.socMmio.req.bits.addr.poke(addr.U)
    dut.io.socMmio.req.bits.write.poke(write.B)
    dut.io.socMmio.req.bits.data.poke(data.U)
    dut.io.socMmio.req.bits.size.poke(2.U)
    stepUntil(dut, "soc req.ready") { dut.io.socMmio.req.ready.peek().litToBoolean }
    dut.clock.step(1)
    dut.io.socMmio.req.valid.poke(false.B)

    stepUntil(dut, "soc resp.valid") { dut.io.socMmio.resp.valid.peek().litToBoolean }
    val r = dut.io.socMmio.resp.bits.peek().litValue.toLong
    dut.clock.step(1)
    r
  }

  val tests = Tests {

    utest.test("bring_up_is_clean_at_every_wire_delay") {
      // Where training stops relative to the slave's beat depends on the
      // round-trip latency of the pins. The inverting training word decodes as
      // a 1-flit header and a 3-flit M.A write header in turn, so some latencies
      // leave the slave's receiver mid-packet when training ends. Before the
      // resynchronization fix that showed up (first on the gate-level netlist)
      // as a sticky link_err and as a training "write" that swallowed the first
      // real request. Every latency must bring the link up cleanly and carry a
      // round trip.
      for (delay <- 0 to 5; fast <- Seq(false, true)) {
        simulate(new LinkLoopbackHarness(LinkParams(), wireDelay = delay)) { dut =>
          init(dut)
          dut.io.linkFast.poke(fast.B)
          waitLinkUp(dut)
          for (_ <- 0 until 40) dut.clock.step(1)
          val errAfterTraining = dut.io.linkErr.peek().litToBoolean

          val addr = 0x123
          val data = 0xC0490FDBL
          dut.io.socMmio.req.valid.poke(true.B)
          dut.io.socMmio.req.bits.addr.poke(addr.U)
          dut.io.socMmio.req.bits.data.poke(data.U)
          dut.io.socMmio.req.bits.write.poke(true.B)
          dut.io.socMmio.req.bits.size.poke(2.U)
          var c = 0
          while (c < TIMEOUT && !dut.io.socMmio.req.ready.peek().litToBoolean) {
            dut.clock.step(1); c += 1 }
          dut.clock.step(1)
          dut.io.socMmio.req.valid.poke(false.B)

          var got: Option[(Int, Boolean, Long)] = None
          c = 0
          while (c < TIMEOUT && got.isEmpty) {
            if (dut.io.borgMmio.req.valid.peek().litToBoolean) {
              got = Some((dut.io.borgMmio.req.bits.addr.peek().litValue.toInt,
                          dut.io.borgMmio.req.bits.write.peek().litToBoolean,
                          dut.io.borgMmio.req.bits.data.peek().litValue.toLong))
            }
            dut.clock.step(1); c += 1
          }
          println(f"  delay=$delay fast=$fast: link_err after training=$errAfterTraining, " +
                  f"first request at Borg=$got")
          utest.assert(!errAfterTraining)
          utest.assert(got == Some((addr, true, data)))
        }
      }
    }

    utest.test("link_comes_up") {
      simulate(new LinkLoopbackHarness(LinkParams(trainBeats = 8))) { dut =>
        init(dut)
        waitLinkUp(dut)
        utest.assert(!dut.io.linkErr.peek().litToBoolean)
      }
    }

    utest.test("mmio_write_round_trip") {
      simulate(new LinkLoopbackHarness(LinkParams(trainBeats = 8))) { dut =>
        init(dut)
        waitLinkUp(dut)

        // Drive the SoC request, then service it from the Borg side.
        dut.io.socMmio.req.valid.poke(true.B)
        dut.io.socMmio.req.bits.addr.poke(0x155.U)
        dut.io.socMmio.req.bits.write.poke(true.B)
        dut.io.socMmio.req.bits.data.poke(0xdeadbeefL.U)
        dut.io.socMmio.req.bits.size.poke(2.U)
        stepUntil(dut, "soc req.ready") { dut.io.socMmio.req.ready.peek().litToBoolean }
        dut.clock.step(1)
        dut.io.socMmio.req.valid.poke(false.B)

        val seen = serveBorgMmio(dut, 0L)
        utest.assert(seen._1 == 0x155)
        utest.assert(seen._2)
        utest.assert(seen._3 == 0xdeadbeefL)

        stepUntil(dut, "soc resp.valid") { dut.io.socMmio.resp.valid.peek().litToBoolean }
        dut.clock.step(1)
        utest.assert(!dut.io.linkErr.peek().litToBoolean)
      }
    }

    utest.test("mmio_read_returns_data") {
      simulate(new LinkLoopbackHarness(LinkParams(trainBeats = 8))) { dut =>
        init(dut)
        waitLinkUp(dut)

        dut.io.socMmio.req.valid.poke(true.B)
        dut.io.socMmio.req.bits.addr.poke(0x2ac.U)
        dut.io.socMmio.req.bits.write.poke(false.B)
        dut.io.socMmio.req.bits.data.poke(0.U)
        dut.io.socMmio.req.bits.size.poke(2.U)
        stepUntil(dut, "soc req.ready") { dut.io.socMmio.req.ready.peek().litToBoolean }
        dut.clock.step(1)
        dut.io.socMmio.req.valid.poke(false.B)

        val seen = serveBorgMmio(dut, 0x12345678L)
        utest.assert(seen._1 == 0x2ac)
        utest.assert(!seen._2)

        stepUntil(dut, "soc resp.valid") { dut.io.socMmio.resp.valid.peek().litToBoolean }
        utest.assert(dut.io.socMmio.resp.bits.peek().litValue.toLong == 0x12345678L)
        dut.clock.step(1)
        utest.assert(!dut.io.linkErr.peek().litToBoolean)
      }
    }

    // -- Runtime narrow (link_narrow strap) ---------------------------------
    // The point of narrowCapable is that ONE build works in both strap
    // positions: an elaboration-time w=8 would be a different bitstream, which
    // is useless as post-silicon recovery since pins cannot be re-synthesized.
    // So both directions are asserted against the same narrowCapable DUT.
    val narrowP = LinkParams(trainBeats = 8, narrowCapable = true)

    utest.test("narrowCapable_write_round_trip_when_strapped_narrow") {
      simulate(new LinkLoopbackHarness(narrowP)) { dut =>
        init(dut, narrow = true)
        waitLinkUp(dut)

        dut.io.socMmio.req.valid.poke(true.B)
        dut.io.socMmio.req.bits.addr.poke(0x155.U)
        dut.io.socMmio.req.bits.write.poke(true.B)
        dut.io.socMmio.req.bits.data.poke(0xdeadbeefL.U)
        dut.io.socMmio.req.bits.size.poke(2.U)
        stepUntil(dut, "soc req.ready") { dut.io.socMmio.req.ready.peek().litToBoolean }
        dut.clock.step(1)
        dut.io.socMmio.req.valid.poke(false.B)

        val seen = serveBorgMmio(dut, 0L)
        utest.assert(seen._1 == 0x155)
        utest.assert(seen._2)
        // The payload crossed as two 8-bit beats per flit and must reassemble
        // bit-exactly -- a swapped slice order would corrupt exactly this.
        utest.assert(seen._3 == 0xdeadbeefL)

        stepUntil(dut, "soc resp.valid") { dut.io.socMmio.resp.valid.peek().litToBoolean }
        dut.clock.step(1)
        utest.assert(!dut.io.linkErr.peek().litToBoolean)
      }
    }

    utest.test("narrowCapable_read_round_trip_when_strapped_narrow") {
      simulate(new LinkLoopbackHarness(narrowP)) { dut =>
        init(dut, narrow = true)
        waitLinkUp(dut)

        dut.io.socMmio.req.valid.poke(true.B)
        dut.io.socMmio.req.bits.addr.poke(0x2ac.U)
        dut.io.socMmio.req.bits.write.poke(false.B)
        dut.io.socMmio.req.bits.size.poke(2.U)
        stepUntil(dut, "soc req.ready") { dut.io.socMmio.req.ready.peek().litToBoolean }
        dut.clock.step(1)
        dut.io.socMmio.req.valid.poke(false.B)

        val seen = serveBorgMmio(dut, 0x12345678L)
        utest.assert(seen._1 == 0x2ac)
        utest.assert(!seen._2)

        stepUntil(dut, "soc resp.valid") { dut.io.socMmio.resp.valid.peek().litToBoolean }
        utest.assert(dut.io.socMmio.resp.bits.peek().litValue.toLong == 0x12345678L)
        dut.clock.step(1)
        utest.assert(!dut.io.linkErr.peek().litToBoolean)
      }
    }

    utest.test("narrowCapable_still_works_when_strapped_wide") {
      // Same build, strap low: the runtime mux must not have broken the normal
      // full-width path, which is the mode the chip is expected to run in.
      simulate(new LinkLoopbackHarness(narrowP)) { dut =>
        init(dut, narrow = false)
        waitLinkUp(dut)

        dut.io.socMmio.req.valid.poke(true.B)
        dut.io.socMmio.req.bits.addr.poke(0x0aa.U)
        dut.io.socMmio.req.bits.write.poke(true.B)
        dut.io.socMmio.req.bits.data.poke(0xa5a55a5aL.U)
        dut.io.socMmio.req.bits.size.poke(2.U)
        stepUntil(dut, "soc req.ready") { dut.io.socMmio.req.ready.peek().litToBoolean }
        dut.clock.step(1)
        dut.io.socMmio.req.valid.poke(false.B)

        val seen = serveBorgMmio(dut, 0L)
        utest.assert(seen._1 == 0x0aa)
        utest.assert(seen._3 == 0xa5a55a5aL)
        utest.assert(!dut.io.linkErr.peek().litToBoolean)
      }
    }

    utest.test("mmio_survives_stalled_ready_and_withdrawn_valid") {
      // Hazard 3, in full: Borg withholds req.ready for a while (autoRunStall),
      // then asserts resp.valid, withdraws it, and reasserts.
      simulate(new LinkLoopbackHarness(LinkParams(trainBeats = 8))) { dut =>
        init(dut)
        waitLinkUp(dut)

        dut.io.socMmio.req.valid.poke(true.B)
        dut.io.socMmio.req.bits.addr.poke(0x0aa.U)
        dut.io.socMmio.req.bits.write.poke(false.B)
        dut.io.socMmio.req.bits.data.poke(0.U)
        dut.io.socMmio.req.bits.size.poke(2.U)
        stepUntil(dut, "soc req.ready") { dut.io.socMmio.req.ready.peek().litToBoolean }
        dut.clock.step(1)
        dut.io.socMmio.req.valid.poke(false.B)

        serveBorgMmio(dut, 0xcafebabeL, readyDelay = 7, glitchValid = true)

        stepUntil(dut, "soc resp.valid") { dut.io.socMmio.resp.valid.peek().litToBoolean }
        utest.assert(dut.io.socMmio.resp.bits.peek().litValue.toLong == 0xcafebabeL)
        dut.clock.step(1)
        utest.assert(!dut.io.linkErr.peek().litToBoolean)
      }
    }

    utest.test("gpumem_read_round_trip") {
      simulate(new LinkLoopbackHarness(LinkParams(trainBeats = 8))) { dut =>
        init(dut)
        waitLinkUp(dut)

        // Borg raises req and holds it: level-held, no accept handshake.
        dut.io.borgGpu.addr.poke(0xc1a2b3c4L.U)  // above 2^31: every address bit crosses
        dut.io.borgGpu.req.poke(true.B)

        // The memory side sees the replayed request.
        stepUntil(dut, "mem req") { dut.io.memGpu.req.peek().litToBoolean }
        utest.assert(dut.io.memGpu.addr.peek().litValue.toLong == 0xc1a2b3c4L)

        dut.io.memGpu.data.poke(0x89abcdefL.U)
        dut.io.memGpu.ready.poke(true.B)
        dut.clock.step(1)
        dut.io.memGpu.ready.poke(false.B)
        dut.io.memGpu.data.poke(0.U)

        // Hazard 1: ready comes back as a locally generated one-cycle pulse.
        stepUntil(dut, "borg gpuMem.ready") { dut.io.borgGpu.ready.peek().litToBoolean }
        utest.assert(dut.io.borgGpu.data.peek().litValue.toLong == 0x89abcdefL)
        dut.io.borgGpu.req.poke(false.B)
        dut.clock.step(1)
        utest.assert(!dut.io.borgGpu.ready.peek().litToBoolean) // exactly one cycle
        utest.assert(!dut.io.linkErr.peek().litToBoolean)
      }
    }

    utest.test("gpumem_sequential_reads_are_not_duplicated") {
      // The hazard the round-trip test above papers over by dropping `req` in
      // the very cycle it observes `ready`.  BorgDMA (and BorgBinner, and the
      // rasterizer) do NOT do that: `req` is a pure function of the FSM state,
      // so it stays asserted *through* the ready cycle -- with the old address
      // still on the bus -- and only changes on the following cycle.
      //
      // MemoryController tolerates that because it pulses `ready` from
      // `sRespond` and only re-arbitrates in `sIdle`, i.e. one cycle later.
      // The link slave must give the same one-cycle grace, otherwise it
      // re-samples the still-asserted request and issues a duplicate read of
      // the previous address -- which then answers the *next* request with
      // stale data and shifts every subsequent word by one.
      simulate(new LinkLoopbackHarness(LinkParams(trainBeats = 8))) { dut =>
        init(dut)
        waitLinkUp(dut)

        val addrs = Seq(0x001000, 0x001004, 0x001008, 0x00100c)

        val seenReqs = scala.collection.mutable.ArrayBuffer.empty[Int]
        val gotData  = scala.collection.mutable.ArrayBuffer.empty[Long]

        // Borg side: level-held req, address advanced one cycle after ready
        // (exactly BorgDMA's `addrReg := addrReg + 4.U` under `when(ready)`).
        var idx = 0
        dut.io.borgGpu.addr.poke(addrs(0).U)
        dut.io.borgGpu.req.poke(true.B)

        // Memory side: MemoryController's shape -- latch on req, respond a few
        // cycles later with a single-cycle `ready`, never while responding.
        var memBusy    = 0
        var memAddr    = 0
        var c          = 0
        while (idx < addrs.length && c < TIMEOUT) {
          if (memBusy == 0 && dut.io.memGpu.req.peek().litToBoolean) {
            memAddr = dut.io.memGpu.addr.peek().litValue.toInt
            seenReqs += memAddr
            memBusy = 4
          } else if (memBusy > 1) {
            memBusy -= 1
          } else if (memBusy == 1) {
            dut.io.memGpu.data.poke(memAddr.U)
            dut.io.memGpu.ready.poke(true.B)
            memBusy = 0
          }

          val borgReady = dut.io.borgGpu.ready.peek().litToBoolean
          val borgData  = dut.io.borgGpu.data.peek().litValue.toLong
          dut.clock.step(1)
          dut.io.memGpu.ready.poke(false.B)

          if (borgReady) {
            gotData += borgData
            idx += 1
            if (idx < addrs.length) dut.io.borgGpu.addr.poke(addrs(idx).U)
            else dut.io.borgGpu.req.poke(false.B)
          }
          c += 1
        }
        dut.io.borgGpu.req.poke(false.B)
        utest.assert(idx == addrs.length)

        // Let any spurious extra request the slave may have launched reach the
        // memory side before we judge the count.
        for (_ <- 0 until 200) dut.clock.step(1)
        if (dut.io.memGpu.req.peek().litToBoolean)
          seenReqs += dut.io.memGpu.addr.peek().litValue.toInt

        utest.assert(gotData.toSeq == addrs.map(_.toLong))
        utest.assert(seenReqs.toSeq == addrs)
        utest.assert(!dut.io.linkErr.peek().litToBoolean)
      }
    }

    utest.test("gpumem_req_before_link_up_is_ignored_not_wedged") {
      // Reproduces the bug behind BorgGpuMemWordTests.fp32_store_load_over_link:
      // a unit's undefined pre-reset state can glitch gpuMem.req/wr high for a
      // cycle before the link has trained. Before the fix in BorgLinkSlave's
      // sVIdle, the adapter forwarded it anyway and then waited in sVWait
      // forever for a V.D reply the far side -- still decoding training, not
      // listening for packets -- could never send, wedging every later gpuMem
      // request behind it (the shader's own STORE included).
      simulate(new LinkLoopbackHarness(LinkParams(trainBeats = 8))) { dut =>
        init(dut)
        // Glitch req/wr for one cycle, immediately out of reset, well before
        // training completes.
        dut.io.borgGpu.addr.poke(0xbad.U)
        dut.io.borgGpu.wr.poke(true.B)
        dut.io.borgGpu.wlen.poke(1.U)
        dut.io.borgGpu.wdata.poke(0xdead.U)
        dut.clock.step(1)
        dut.io.borgGpu.wr.poke(false.B)

        // Must not have reached the far side: no memGpu write anywhere before
        // link-up, and it must not still be pending once the link comes up.
        for (_ <- 0 until 200) {
          utest.assert(!dut.io.memGpu.req.peek().litToBoolean)
          dut.clock.step(1)
        }
        waitLinkUp(dut)
        for (_ <- 0 until 40) {
          utest.assert(!dut.io.memGpu.req.peek().litToBoolean)
          dut.clock.step(1)
        }
        utest.assert(!dut.io.linkErr.peek().litToBoolean)

        // The adapter is not wedged: a real request afterward completes normally.
        dut.io.borgGpu.addr.poke(0x1a2b3c.U)
        dut.io.borgGpu.req.poke(true.B)
        stepUntil(dut, "mem req") { dut.io.memGpu.req.peek().litToBoolean }
        utest.assert(dut.io.memGpu.addr.peek().litValue.toInt == 0x1a2b3c)
        dut.io.memGpu.data.poke(0x89abcdefL.U)
        dut.io.memGpu.ready.poke(true.B)
        dut.clock.step(1)
        dut.io.memGpu.ready.poke(false.B)
        stepUntil(dut, "borg gpuMem.ready") { dut.io.borgGpu.ready.peek().litToBoolean }
        utest.assert(dut.io.borgGpu.data.peek().litValue.toLong == 0x89abcdefL)
        dut.io.borgGpu.req.poke(false.B)
        utest.assert(!dut.io.linkErr.peek().litToBoolean)
      }
    }

    // Hazard 4: the slave drains all words locally via waccept before it transmits anything,
    // which is also what keeps the packet atomic on the wire. Any length up to maxBurst: the
    // copy engine writes the bytes of a block from the first to the last written.
    utest.test("gpumem_burst_write_round_trip") { burstWrite(16) }
    utest.test("gpumem_burst_write_any_length") { burstWrite(13); burstWrite(32) }

    // A read burst crosses as one packet; the slave hands each word to Borg as it arrives.
    utest.test("gpumem_burst_read_round_trip") { burstRead(4, memBursts = true) }
    utest.test("gpumem_burst_read_word_memory") { burstRead(3, memBursts = false) }
  }

  def burstRead(n: Int, memBursts: Boolean): Unit =
    simulate(new LinkLoopbackHarness(LinkParams(trainBeats = 8))) { dut =>
      init(dut)
      waitLinkUp(dut)
      val base = 0x9e004000L
      def word(a: Long): Long = (a * 0x9e3779b1L) & 0xffffffffL
      dut.io.borgGpu.addr.poke(base.U)
      dut.io.borgGpu.rlen.poke(n.U)
      dut.io.borgGpu.req.poke(true.B)
      // The far memory: a burst answers rlen words, the last with ready; else one word.
      var served = 0
      while (served < n) {
        stepUntil(dut, "mem req") { dut.io.memGpu.req.peek().litToBoolean }
        val a = dut.io.memGpu.addr.peek().litValue.toLong
        utest.assert(a == base + 4 * served)
        val k = if (memBursts) dut.io.memGpu.rlen.peek().litValue.toInt else 1
        utest.assert(k == n - served || !memBursts)
        for (i <- 0 until k) {
          dut.io.memGpu.data.poke(word(a + 4 * i).U)
          if (i == k - 1) dut.io.memGpu.ready.poke(true.B) else dut.io.memGpu.rvalid.poke(true.B)
          dut.clock.step(1)
          dut.io.memGpu.ready.poke(false.B); dut.io.memGpu.rvalid.poke(false.B)
        }
        served += k
      }
      val got = scala.collection.mutable.ArrayBuffer.empty[Long]
      var c = 0
      while (got.length < n && c < TIMEOUT) {
        if (dut.io.borgGpu.rvalid.peek().litToBoolean || dut.io.borgGpu.ready.peek().litToBoolean) {
          got += dut.io.borgGpu.data.peek().litValue.toLong
          utest.assert(dut.io.borgGpu.ready.peek().litToBoolean == (got.length == n))
        }
        dut.clock.step(1); c += 1
      }
      dut.io.borgGpu.req.poke(false.B)
      utest.assert(got.toSeq == (0 until n).map(i => word(base + 4 * i)))
      utest.assert(!dut.io.linkErr.peek().litToBoolean)
    }

  def burstWrite(n: Int): Unit =
    simulate(new LinkLoopbackHarness(LinkParams(trainBeats = 8))) { dut =>
      init(dut)
      waitLinkUp(dut)

      val words = (0 until n).map(i => 0xb000 + i)

      dut.io.borgGpu.addr.poke(0x9e004000L.U)
      dut.io.borgGpu.wlen.poke(n.U)
      dut.io.borgGpu.wdata.poke(words(0).U)
      dut.io.borgGpu.wr.poke(true.B)

      // Feed words as the slave pulls them.  Note the step *precedes* presenting
      // the next word: Borg advances its burst counter on the clock edge, so
      // poking a new value in the same cycle waccept is observed would have it
      // latched by that very edge and silently drop word 0.
      var idx = 0
      var c = 0
      while (idx < n && c < TIMEOUT) {
        val accepted = dut.io.borgGpu.waccept.peek().litToBoolean
        dut.clock.step(1)
        if (accepted) {
          idx += 1
          if (idx < n) dut.io.borgGpu.wdata.poke(words(idx).U)
        }
        c += 1
      }
      utest.assert(idx == n)

      // The memory side must see the same burst, in order.
      stepUntil(dut, "mem wr") { dut.io.memGpu.wr.peek().litToBoolean }
      utest.assert(dut.io.memGpu.addr.peek().litValue.toLong == 0x9e004000L)
      utest.assert(dut.io.memGpu.wlen.peek().litValue.toInt == n)

      val got = scala.collection.mutable.ArrayBuffer.empty[Int]
      c = 0
      while (got.length < n && c < TIMEOUT) {
        got += dut.io.memGpu.wdata.peek().litValue.toInt
        dut.io.memGpu.waccept.poke(true.B)
        dut.clock.step(1)
        c += 1
      }
      dut.io.memGpu.waccept.poke(false.B)
      utest.assert(got.toSeq == words)

      dut.io.memGpu.ready.poke(true.B)
      dut.clock.step(1)
      dut.io.memGpu.ready.poke(false.B)

      stepUntil(dut, "borg gpuMem.ready") { dut.io.borgGpu.ready.peek().litToBoolean }
      dut.io.borgGpu.wr.poke(false.B)
      dut.clock.step(1)
      utest.assert(!dut.io.linkErr.peek().litToBoolean)
    }
}
