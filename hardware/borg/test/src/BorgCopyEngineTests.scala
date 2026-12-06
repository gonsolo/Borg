// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package borg

import chisel3._
import chisel3.simulator.SharedSim._
import utest._

/** BorgCopyEngine against a Scala memory: every address mode, texel size, phase and edge, fills,
  * lists, with and without read bursts.
  */
object BorgCopyEngineTests extends TestSuite {
  val MemBytes = 1 << 16

  case class Side(base: Int, pitch: Int, slice: Int, tiled: Boolean = false, x0: Int = 0,
      y0: Int = 0) {
    def at(lbs: Int, x: Int, y: Int, z: Int, b: Int): Int = {
      val bs = 1 << lbs
      if (tiled) {
        val (u, v) = (x + x0, y + y0)
        base + z * slice + (v >> 2) * pitch + (u >> 2) * 16 * bs +
          ((u & 3) | (v & 3) << 2) * math.min(bs, 8) + b / 8 * 128 + b % 8
      } else base + z * slice + y * pitch + x * bs + b
    }
  }

  case class Copy(lbs: Int, src: Side, dst: Side, w: Int, h: Int, d: Int = 1,
      fill: Option[Seq[Int]] = None) {
    def words: Seq[Long] = {
      val ctrl = (1L << 31) | lbs | (if (src.tiled) 8 else 0) | (if (dst.tiled) 16 else 0) |
        (if (fill.isDefined) 32 else 0) | src.x0 << 8 | src.y0 << 10 | dst.x0 << 12 | dst.y0 << 14
      val f = fill.getOrElse(Seq.fill(16)(0)).grouped(4)
        .map(b => b.zipWithIndex.map { case (v, i) => (v.toLong & 0xff) << (8 * i) }.sum).toSeq
      Seq(ctrl, (h.toLong << 16) | w, d.toLong, src.base.toLong, src.pitch.toLong,
        src.slice.toLong, dst.base.toLong, dst.pitch.toLong, dst.slice.toLong) ++ f ++
        Seq(0L, 0L, 0L)
    }

    /** What the copy leaves in `m`. */
    def apply(m: Array[Byte]): Unit = {
      val bs = 1 << lbs
      val from = m.clone()
      for (z <- 0 until d; y <- 0 until h; x <- 0 until w; b <- 0 until bs)
        m(dst.at(lbs, x, y, z, b)) = fill.map(_(b).toByte).getOrElse(from(src.at(lbs, x, y, z, b)))
    }
  }

  /** The list at `at`, run with the memory answering bursts or single words after `lat` cycles;
    * the cycles it took.
    */
  def run(c: BorgCopyEngine, m: Array[Byte], list: Seq[Copy], burst: Boolean, lat: Int,
      at: Int = 0xF000): Int = {
    for ((w, i) <- (list.flatMap(_.words) ++ Seq.fill(16)(0L)).zipWithIndex; b <- 0 until 4)
      m(at + 4 * i + b) = (w >> (8 * b)).toByte
    def r32(a: Int): Long =
      (0 until 4).map(i => (m((a + i) & (MemBytes - 1)).toLong & 0xff) << (8 * i)).sum
    val io = c.io.mem
    c.io.start.valid.poke(true.B); c.io.start.bits.poke(at.U)
    io.ready.poke(false.B); io.rvalid.poke(false.B); io.waccept.poke(false.B)
    c.clock.step(1)
    c.io.start.valid.poke(false.B)
    var (st, a, rem, delay, read, cycles) = (0, 0, 0, 0, false, 0)
    while (c.io.busy.peek().litToBoolean) {
      io.ready.poke(false.B); io.rvalid.poke(false.B); io.waccept.poke(false.B)
      st match {
        case 0 =>
          if (io.wr.peek().litToBoolean) {
            a = io.addr.peek().litValue.toInt & (MemBytes - 1)
            val n = io.wlen.peek().litValue.toInt
            val v = io.wdata.peek().litValue.toInt
            m(a) = v.toByte; m(a + 1) = (v >> 8).toByte; a += 2
            read = false
            if (n > 1) { rem = n - 1; io.waccept.poke(true.B); st = 1 } else { delay = lat; st = 2 }
          } else if (io.req.peek().litToBoolean) {
            a = io.addr.peek().litValue.toInt & (MemBytes - 1)
            val n = io.rlen.peek().litValue.toInt
            rem = if (burst && n > 1) n - 1 else 0
            read = true; delay = lat; st = 2
          }
        case 1 =>
          val v = io.wdata.peek().litValue.toInt
          m(a) = v.toByte; m(a + 1) = (v >> 8).toByte; a += 2; rem -= 1
          if (rem > 0) io.waccept.poke(true.B) else { delay = lat; st = 2 }
        case _ =>
          if (delay > 0) delay -= 1
          else {
            if (read) io.data.poke(r32(a).U(32.W))
            if (read && rem > 0) { io.rvalid.poke(true.B); a += 4; rem -= 1 }
            else { io.ready.poke(true.B); st = 0 }
          }
      }
      c.clock.step(1)
      cycles += 1
      if (cycles >= 400000) throw new Exception("copy engine hangs")
    }
    cycles
  }

  def check(list: Seq[Copy], burst: Boolean = true, lat: Int = 3, seed: Int = 1): Int = {
    val rnd = new scala.util.Random(seed)
    val m = Array.fill(MemBytes)(rnd.nextInt(256).toByte)
    var cycles = 0
    simulate(new BorgCopyEngine) { c =>
      c.reset.poke(true.B); c.clock.step(1); c.reset.poke(false.B)
      val want = m.clone()
      cycles = run(c, m, list, burst, lat)
      list.foreach(_.apply(want))
      for ((x, i) <- want.zipWithIndex.take(0xF000))
        utest.assert(m(i) == x || { println(f"byte $i%#x: ${m(i)}%x, want $x%x"); false })
    }
    cycles
  }

  def tiled(base: Int, w: Int, lbs: Int, x0: Int = 0, y0: Int = 0, slice: Int = 0): Side =
    Side(base, (w + 3) / 4 * 16 << lbs, slice, tiled = true, x0, y0)

  val tests = Tests {
    utest.test("linear_rows_in_bursts") {
      val n = check(Seq(Copy(2, Side(0x104, 160, 0), Side(0x2010, 128, 0), w = 29, h = 5)))
      println(s"linear 29x5 words: $n cycles")
    }
    utest.test("single_word_memory") {
      check(Seq(Copy(2, Side(0x104, 160, 0), Side(0x2010, 128, 0), w = 29, h = 5)), burst = false)
    }
    utest.test("buffer_to_tiled_and_back") {
      for (lbs <- 0 to 4; (x0, y0) <- Seq((0, 0), (3, 1), (1, 2))) {
        val bs = 1 << lbs
        val img = tiled(0x4000, 16, lbs, x0, y0, slice = 0x1000)
        val buf = Side(0x200 + 4 * lbs, 11 * bs + 4, 7 * (11 * bs + 4))
        check(Seq(Copy(lbs, buf, img, w = 11, h = 7, d = 2)), seed = lbs + 3 * x0)
        check(Seq(Copy(lbs, img, buf, w = 11, h = 7, d = 2)), lat = 0, seed = lbs + 5 * y0)
      }
    }
    utest.test("tiled_to_tiled_phases") {
      for (lbs <- Seq(0, 2, 4)) {
        check(Seq(Copy(lbs, tiled(0x4000, 16, lbs, 2, 1), tiled(0x8000, 16, lbs, 1, 3),
          w = 9, h = 6)), seed = lbs)
      }
    }
    utest.test("odd_bytes_merge") {
      check(Seq(Copy(0, Side(0x101, 37, 0), Side(0x2003, 41, 0), w = 23, h = 3),
        Copy(0, Side(0x401, 0, 0), Side(0x3045, 0, 0), w = 1, h = 1)))
    }
    utest.test("fills") {
      check(Seq(Copy(2, Side(0, 0, 0), Side(0x1004, 400, 0), w = 97, h = 1,
          fill = Some(Seq(1, 2, 3, 4) ++ Seq.fill(12)(0))),
        Copy(4, Side(0, 0, 0), tiled(0x4000, 8, 4, 1, 1), w = 6, h = 5,
          fill = Some((0 until 16).map(_ * 17)))))
    }
    utest.test("one_texel_columns") {
      // Query results: one texel a row, pitches of 8 and 16 bytes, and 0 (every row the same).
      for (lbs <- Seq(1, 2, 3); burst <- Seq(true, false); lat <- Seq(0, 3)) {
        val bs = 1 << lbs
        check(Seq(Copy(lbs, Side(0x100, 16, 0), Side(0x2000, 2 * bs max 8, 0), w = 1, h = 9),
          Copy(lbs, Side(0x108, 16, 0), Side(0x2000 + bs, 16, 0), w = 1, h = 9),
          Copy(lbs, Side(0x300, 16, 0), Side(0x2400, 0, 0), w = 1, h = 7),
          Copy(lbs, Side(0x400, 0, 0), Side(0x2800, 16, 0), w = 1, h = 7),
          Copy(lbs, Side(0x500, 8, 0), Side(0x2C00 + bs, 64, 0), w = 1, h = 5)),
          burst = burst, lat = lat, seed = lbs + 7 * lat)
      }
    }
    utest.test("list_in_order") {
      // The second copy reads what the first wrote.
      check(Seq(Copy(2, Side(0x100, 64, 0), Side(0x1000, 64, 0), w = 16, h = 4),
        Copy(2, Side(0x1000, 64, 0), tiled(0x4000, 16, 2), w = 16, h = 4),
        Copy(2, Side(0, 0, 0), Side(0x1000, 64, 0), w = 0, h = 4)))
    }
  }
}
