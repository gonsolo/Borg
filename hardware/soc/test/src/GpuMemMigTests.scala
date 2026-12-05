// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package soc

import chisel3.{Bundle, Flipped, IO, Module, fromBooleanToLiteral, fromIntToLiteral, fromIntToWidth,
  fromLongToLiteral, fromBigIntToLiteral}
import chisel3.simulator.EphemeralSimulator._
import borg.GpuMemIO
import utest._

class GpuMemMigRigIO extends Bundle {
  val gpu = Flipped(new GpuMemIO)
  val mig = new MigUi
}

/** Both clocks the same: the protocol, not the crossing. */
class GpuMemMigRig extends Module {
  val io = IO(new GpuMemMigRigIO)
  val a  = Module(new GpuMemMig)
  a.io.uiClock := clock
  a.io.uiReset := reset.asBool
  a.io.gpu <> io.gpu
  io.mig <> a.io.mig
}

object GpuMemMigTests extends TestSuite {
  /** Random bursts and reads against a flat memory; `gaps` puts an idle cycle between requests,
    * without it each request follows its predecessor's `ready` at once. Each burst must reach the
    * MIG as exactly its lines, once.
    */
  def run(seed: Int, gaps: Boolean): Unit =
    simulate(new GpuMemMigRig) { dut =>
      val rnd   = new scala.util.Random(seed)
      // byte address -> byte
      val ref   = scala.collection.mutable.Map[Long, Int]().withDefaultValue(0)
      val lines = scala.collection.mutable.Map[Long, BigInt]().withDefaultValue(BigInt(0))
      val wq    = scala.collection.mutable.Queue[(BigInt, Int)]()
      val rq    = scala.collection.mutable.Queue[(Int, BigInt)]()  // cycle due, line
      def base = if (rnd.nextInt(4) == 0) 0x1FFFF000L else 0x1000L
      val g = dut.io.gpu
      val m = dut.io.mig
      dut.reset.poke(true.B); dut.clock.step(); dut.reset.poke(false.B)
      m.init_calib_complete.poke(true.B)
      var cycle = 0
      var checked = 0
      var wLines = 0
      var wantLines = 0
      var last = 0x1000L  // half of the accesses land next to the last read, on its line
      def step(): Unit = {
        val rdy = rnd.nextInt(3) != 0
        val wdfRdy = rnd.nextInt(3) != 0
        m.app_rdy.poke(rdy.B)
        m.app_wdf_rdy.poke(wdfRdy.B)
        val due = rq.headOption.exists(_._1 <= cycle)
        m.app_rd_data_valid.poke(due.B)
        m.app_rd_data.poke(if (due) rq.head._2.U(128.W) else 0.U(128.W))
        if (due) rq.dequeue()
        if (wdfRdy && m.app_wdf_wren.peek().litToBoolean)
          wq.enqueue((m.app_wdf_data.peek().litValue, m.app_wdf_mask.peek().litValue.toInt))
        if (rdy && m.app_en.peek().litToBoolean) {
          val a = m.app_addr.peek().litValue.toLong
          assert((a & 7) == 0)
          val l = a >> 3
          if (m.app_cmd.peek().litValue == 0) {
            wLines += 1
            val (d, mask) = wq.dequeue()
            var v = lines(l)
            for (b <- 0 until 16 if ((mask >> b) & 1) == 0) {
              v = v & ~(BigInt(0xff) << (8 * b)) | (((d >> (8 * b)) & 0xff) << (8 * b))
            }
            lines(l) = v
          } else rq.enqueue((cycle + 3 + rnd.nextInt(10), lines(l)))
        }
        dut.clock.step()
        cycle += 1
      }
      for (_ <- 0 until 400) {
        if (rnd.nextInt(3) == 0) {
          val n = 1 + rnd.nextInt(64)
          val a = if (rnd.nextBoolean()) (last & ~1L) - 2 * rnd.nextInt(16) else
            base + 2 * rnd.nextInt(256)
          val beats = Seq.fill(n)(rnd.nextInt(1 << 16))
          wantLines += ((a >> 1 & 7) + n + 7).toInt / 8
          for ((h, i) <- beats.zipWithIndex) {
            ref(a + 2 * i) = h & 0xff; ref(a + 2 * i + 1) = h >> 8 }
          var i = 0
          var busy = true
          while (busy) {
            g.wr.poke(true.B); g.req.poke(false.B)
            g.addr.poke(a.U); g.wlen.poke(n.U); g.wdata.poke(beats(i).U)
            val acc = g.waccept.peek().litToBoolean
            busy = !g.ready.peek().litToBoolean
            step()
            if (acc) i += 1
          }
          assert(i == n - 1)
        } else {
          val a = if (rnd.nextBoolean()) (last & ~15L) + 2 * rnd.nextInt(8) else
            base + 2 * rnd.nextInt(256)
          last = a
          // A burst of up to 16 words from a word address; a halfword address answers one.
          val n = if (rnd.nextInt(3) == 0) 2 + rnd.nextInt(15) else 1
          val got = if (n > 1 && (a & 2) == 0) n else 1
          var (busy, w) = (true, 0)
          while (busy) {
            g.wr.poke(false.B); g.req.poke(true.B); g.addr.poke(a.U); g.rlen.poke(n.U)
            val ready = g.ready.peek().litToBoolean
            if (ready || g.rvalid.peek().litToBoolean) {
              val at = a + 4 * w
              val want = (0 until 4).map(b => ref(at + b).toLong << (8 * b)).sum
              assert(g.data.peek().litValue.toLong == want)
              checked += 1
              w += 1
              busy = !ready
            }
            step()
          }
          assert(w == got)
        }
        g.wr.poke(false.B); g.req.poke(false.B); g.rlen.poke(0.U)
        if (gaps) step()
      }
      assert(checked > 200)
      assert(wLines == wantLines)
    }

  /** A read within the held line answers a cycle after the request, as before the request was
    * registered; the line's first read waits for the MIG. Returns the two reads' cycles. */
  def hitLatency(): (Int, Int) = {
    var res = (0, 0)
    simulate(new GpuMemMigRig) { dut =>
      val (g, m) = (dut.io.gpu, dut.io.mig)
      dut.reset.poke(true.B); dut.clock.step(); dut.reset.poke(false.B)
      m.init_calib_complete.poke(true.B); m.app_rdy.poke(true.B); m.app_wdf_rdy.poke(true.B)
      var due = -1
      def read(a: Int): Int = {
        var n = 0
        g.req.poke(true.B); g.addr.poke(a.U); g.rlen.poke(1.U)
        while (!g.ready.peek().litToBoolean) {
          if (m.app_en.peek().litToBoolean) due = 3
          m.app_rd_data_valid.poke((due == 0).B); m.app_rd_data.poke(BigInt(0x1234).U(128.W))
          due -= 1; dut.clock.step(); n += 1
        }
        dut.clock.step(); g.req.poke(false.B); dut.clock.step()
        n
      }
      res = (read(0x1000), read(0x1004))
    }
    res
  }

  val tests = Tests {
    test("a_read_within_the_line_answers_in_a_cycle") {
      val (miss, hit) = hitLatency()
      assert(miss > 3); assert(hit == 1)
    }
    test("bursts_and_reads_match_a_flat_memory") { run(11, gaps = true) }
    test("back_to_back_requests_are_served_once") { run(12, gaps = false) }
  }
}
