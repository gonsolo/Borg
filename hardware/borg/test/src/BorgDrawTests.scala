// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package borg

import chisel3._
import chisel3.simulator.SharedSim._
import utest._

/** The draw front end end to end (docs/B1_geometry_front_end.md): draws
  * walked by hardware, a vertex shader that pulls its own vertices, the setup
  * and raster ROMs, and a fragment shader interpolating varyings with FATTR
  * and the perspective-correct barycentrics -- rendered by the whole Borg and
  * checked against a double-precision reference. */
object BorgDrawTests extends TestSuite {
  import BorgSequencerTests.{rawWrite, rawRead, suiteCfg}

  val Size = 8                                   // 8x8 framebuffer, 2x2 tiles
  val offsets = Seq((-0.125, -0.375), (0.375, -0.125), (-0.375, 0.125), (0.125, 0.375))

  /** A vertex: clip-space position and two varyings. */
  case class V(x: Double, y: Double, z: Double, w: Double, r: Double, g: Double)
  /** A vertex from its screen position (pixels), w, depth z_ndc and varyings. */
  /** Uniform word k, as the ROMs read the triangle's words. */
  def ldU(rd: Int, k: Int): BigInt = Opcodes.CSRRS(rd, 0, Csr.Uniform0 + k)
  def at(sx: Double, sy: Double, w: Double, z: Double = 0.5, r: Double = 0, g: Double = 0) =
    V((sx / (Size / 2.0) - 1) * w, (sy / (Size / 2.0) - 1) * w, z * w, w, r, g)

  /** Reference coverage and interpolation: planes E = M^-1 (px, py, 1). */
  def planes(t: Seq[V]): (Seq[Seq[Double]], Double) = {
    val h = Size / 2.0
    val v = t.map(c => Seq(c.x * h + c.w * h, c.y * h + c.w * h, c.w))
    def cross(a: Seq[Double], b: Seq[Double]) =
      Seq(a(1) * b(2) - a(2) * b(1), a(2) * b(0) - a(0) * b(2), a(0) * b(1) - a(1) * b(0))
    val rows = Seq(cross(v(1), v(2)), cross(v(2), v(0)), cross(v(0), v(1)))
    val det = (0 until 3).map(i => v(0)(i) * rows(0)(i)).sum
    (rows.map(_.map(_ / det)), det)
  }
  def eval(p: Seq[Double], x: Double, y: Double) = p(0) * x + p(1) * y + p(2)
  /** Is sample (x, y) inside: three edges and the near/far planes. */
  def inside(t: Seq[V], x: Double, y: Double): Boolean = {
    val (e, _) = planes(t)
    val ev = e.map(eval(_, x, y))
    val z = (0 until 3).map(k => ev(k) * t(k).z).sum
    ev.forall(_ >= 0) && z >= 0 && z <= 1
  }
  def samplesCovered(t: Seq[V]): Int =
    (for (py <- 0 until Size; px <- 0 until Size; (ox, oy) <- offsets
          if inside(t, px + 0.5 + ox, py + 0.5 + oy)) yield 1).sum

  /** `mirror` comes with a [[BorgDrawHarness]], whose memory is inside the
    * simulation; a plain [[BorgTestWrapper]]'s is the maps below, served by
    * `service()` every cycle. */
  class DrawRig(val borg: BorgTestWrapper, mirror: BorgDrawSim.Mirror = null) {
    private val harness = borg match { case h: BorgDrawHarness => Some(h); case _ => None }
    val vsAddr = 0x1000; val fsAddr = 0x5000; val binBase = 0x6000
    val vb = 0x9000; val ib = 0xA000; val vsConst = 0xB000; val fsConst = 0xB100
    val setupBase = 0x20000; var fbBase = 0x10000
    val texDesc = 0xB200; val sampDesc = 0xB400
    // Render window (tiles) and viewport; the defaults are the 8x8 screen.
    var window = (0, 0, Size / 4, Size / 4)          // origin x, y; width, height
    var pitch = Size / 4                             // framebuffer tiles per row
    var viewport = (Size / 2.0, Size / 2.0, Size / 2.0, Size / 2.0)
    val rom = scala.collection.mutable.Map[Int, BigInt]()
    /** What the GPU wrote, by (even) byte address, 16 bits each. */
    val half: scala.collection.mutable.Map[Int, Int] = harness match {
      case None => scala.collection.mutable.Map[Int, Int]()
      case Some(h) => new scala.collection.mutable.AbstractMap[Int, Int] {
        def get(a: Int): Option[Int] =
          if ((a & 1) != 0) None
          else {
            h.bd.addr.poke(a.U)
            if (h.bd.written.peek().litToBoolean) Some(h.bd.half.peek().litValue.toInt) else None
          }
        override def clear(): Unit = BorgDrawSim.forgetWrites(h, mirror)
        def iterator: Iterator[(Int, Int)] =
          throw new UnsupportedOperationException("the harness memory is not enumerable")
        def addOne(kv: (Int, Int)): this.type = throw new UnsupportedOperationException
        def subtractOne(k: Int): this.type = throw new UnsupportedOperationException
      }
    }
    half.clear()
    /** Bring the harness memory in line with `rom`: only what changed since the last time. */
    def syncRom(): Unit = harness.foreach { h =>
      for (a <- mirror.rom.keys.toSeq if !rom.contains(a)) {
        BorgDrawSim.put(h, mirror, a, 0); mirror.rom.remove(a) }
      for ((a, v) <- rom) BorgDrawSim.put(h, mirror, a, v)
    }
    def f32(d: Double): BigInt = BigInt(java.lang.Float.floatToRawIntBits(d.toFloat)) &
      BigInt(0xFFFFFFFFL)
    def read32(a: Int): BigInt = {
      val r = rom.getOrElse(a, BigInt(0))
      BigInt(half.getOrElse(a, (r & 0xFFFF).toInt)) |
        (BigInt(half.getOrElse(a + 2, ((r >> 16) & 0xFFFF).toInt)) << 16)
    }
    private var readSeen = false
    def service(): Unit = if (harness.isEmpty) {
      if (borg.io.gpuMem.wr.peek().litToBoolean) {
        val base = borg.io.gpuMem.addr.peek().litValue.toInt
        val wlen = borg.io.gpuMem.wlen.peek().litValue.toInt
        // One halfword per beat: a 32-bit word (SOUT, STORE, the walker's
        // meta store) is a two-beat burst, low half first.
        half(base) = (borg.io.gpuMem.wdata.peek().litValue & 0xFFFF).toInt
        for (i <- 1 until wlen) {
          borg.io.gpuMem.waccept.poke(true.B); borg.io.gpuMem.ready.poke(false.B)
          borg.clock.step(1)
          half(base + 2 * i) = (borg.io.gpuMem.wdata.peek().litValue & 0xFFFF).toInt
        }
        borg.io.gpuMem.waccept.poke(false.B); borg.io.gpuMem.ready.poke(true.B)
      } else if (borg.io.gpuMem.req.peek().litToBoolean && !readSeen) {
        // A read is answered from the cycle after it appears, one word a request.
        readSeen = true
        borg.io.gpuMem.waccept.poke(false.B); borg.io.gpuMem.ready.poke(false.B)
      } else if (borg.io.gpuMem.req.peek().litToBoolean) {
        readSeen = false
        if (sys.env.contains("BORG_DRAW_TRACE")) {
          val a = borg.io.gpuMem.addr.peek().litValue.toInt
          println(f"[rd] $a%07x = ${read32(a) & BigInt(0xFFFFFFFFL)}%08x")
        }
        borg.io.gpuMem.data.poke(
            (read32(borg.io.gpuMem.addr.peek().litValue.toInt) & BigInt(0xFFFFFFFFL)).U)
        borg.io.gpuMem.waccept.poke(false.B); borg.io.gpuMem.ready.poke(true.B)
      } else {
        borg.io.gpuMem.waccept.poke(false.B); borg.io.gpuMem.ready.poke(false.B)
      }
    }

    import Instructions._

    import Opcodes._
    import Instructions.{DDX, DDY, FATTR, SOUT, TLD}
    // Vertex pulling: vertex i is six words (X, Y, Z, W, r, g) at byte
    // u25 + 24*i; u26 = 24 and u27 = 4 are integers. Varyings r and g are
    // output components 0 and 1. The position goes out through out_pos0..3.
    val vs = Seq(
      ldU(9, 26), MUL(9, 30, 9),
      ldU(13, 25), ADD(9, 9, 13),
      ldU(14, 27)) ++
      (0 until 6).flatMap { c =>
        val dst = if (c < 4) 1 + c else 10 + c - 4
        Seq(Opcodes.LW(rd = dst, rs1 = 9)) ++ (if (c < 5) Seq(ADD(9, 9, 14)) else Nil)
      } ++ (0 until 4).map(c => Opcodes.CSRRW(rs1 = 1 + c, csr = Csr.OutPos0 + c)) ++
      Seq(SOUT(rs2 = 10, index = 0), SOUT(rs2 = 11, index = 1), BigInt(0))
    // v = l0*a0 + l1*a1 + l2*a2 for r and g; blue is 0 (u20 = 0.0, the
    // constant window's first word).
    val fs = Seq(
      FATTR(rd = 10, index = 0),
      FMUL_S(26, 5, 10), FMADD_S(26, 6, 11, 26), FMADD_S(26, 7, 12, 26),
      FATTR(rd = 10, index = 1),
      FMUL_S(27, 5, 10), FMADD_S(27, 6, 11, 27), FMADD_S(27, 7, 12, 27),
      ldU(28, 20),
      BigInt(0))
    rom ++= vs.zipWithIndex.map { case (w, i) => (vsAddr + 4 * i) -> w }
    rom ++= CsrOutputs(fs).zipWithIndex.map { case (w, i) => (fsAddr + 4 * i) -> w }
    rom ++= Seq(vsConst -> BigInt(vb), (vsConst + 4) -> BigInt(24), (vsConst + 8) -> BigInt(4))
    rom ++= Seq(fsConst -> BigInt(0))

    /** Render; returns the occlusion count. topology 0/1/2, indexType 0/1/2.
      * `frag` replaces the fragment shader; `keep` keeps what earlier
      * renders wrote to memory (a render that samples a previous one). */
    def draw(verts: Seq[V], topology: Int = 0, indices: Seq[Int] = Nil, restart: Boolean = false,
             instances: Int = 1, count: Int = -1, frag: Seq[BigInt] = fs, keep: Boolean = false,
             sampleMaskCfg: Int = 0xF, depthCfg: Int = 7 | (1 << 3), occ: (Int, Int) = (0, 0xFFFF),
             extra: Seq[(UInt, BigInt)] = Nil, recordShift: Int = 8,
             after: Seq[(UInt, BigInt)] = Nil, kick: Boolean = true): BigInt = {
      val fragW = CsrOutputs(frag)
      rom ++= fragW.zipWithIndex.map { case (w, i) => (fsAddr + 4 * i) -> w }
      borg.reset.poke(true.B)
      borg.io.data_write_n.poke(3.U); borg.io.data_read_n.poke(3.U)
      borg.io.gpuMem.ready.poke(false.B); borg.io.gpuMem.data.poke(0.U)
      borg.clock.step(4); borg.reset.poke(false.B); borg.clock.step(20)
      if (!keep) half.clear()
      for ((v, i) <- verts.zipWithIndex; (c, j) <- Seq(v.x, v.y, v.z, v.w, v.r, v.g).zipWithIndex)
        rom(vb + 4 * (6 * i + j)) = f32(c)
      for ((ix, i) <- indices.zipWithIndex) {               // 16-bit indices
        val w = ib + 4 * (i / 2); val old = rom.getOrElse(w, BigInt(0))
        rom(w) = if (i % 2 == 0) (old & BigInt(0xFFFF0000L)) | ix else
          (old & 0xFFFF) | (BigInt(ix) << 16)
      }
      def reg(r: UInt, v: BigInt): Unit = rawWrite(borg, r.litValue.toInt, v)
      rawWrite(borg, BorgGpuRegs.control_offset.litValue.toInt, 2)
      reg(BorgGpuRegs.seq_vert_addr_offset, vsAddr); reg(BorgGpuRegs.seq_vert_len_offset, vs.size)
      reg(BorgGpuRegs.seq_frag_addr_offset, fsAddr);
      reg(BorgGpuRegs.seq_frag_len_offset, math.min(fragW.size, 60))
      reg(BorgGpuRegs.seq_bin_base_offset, binBase); reg(BorgGpuRegs.seq_bin_row_bytes_offset, 32)
      reg(BorgGpuRegs.seq_setup_base_offset, setupBase)
      reg(BorgGpuRegs.seq_fb_base_offset, fbBase);
      reg(BorgGpuRegs.seq_tiles_per_row_offset, window._3)
      reg(BorgGpuRegs.seq_tile_rows_offset, window._4); reg(BorgGpuRegs.fb_pitch_offset, pitch)
      reg(BorgGpuRegs.fb_origin_offset, BigInt(window._1) | (BigInt(window._2) << 16))
      reg(BorgGpuRegs.seq_clear_lo_offset, 0x7BFF); reg(BorgGpuRegs.seq_clear_hi_offset, 0)
      reg(BorgGpuRegs.frag_pc_offset, 1)
      reg(BorgGpuRegs.flush_format_offset, FlushFormat.RGBA8)
      reg(BorgGpuRegs.depth_cfg_offset, depthCfg)          // default ALWAYS, writes on
      reg(BorgGpuRegs.occ_tri_range_offset, BigInt(occ._1) | (BigInt(occ._2) << 16))
      reg(BorgGpuRegs.cull_cfg_offset, 0)                  // cull nothing
      reg(BorgGpuRegs.occ_ctrl_offset, 3)
      val indexType = if (indices.isEmpty) 0 else 1
      reg(BorgGpuRegs.draw_cfg_offset, 1 | (topology << 1) | (indexType << 3) |
                                        ((if (restart) 1 else 0) << 5) | (recordShift << 6))
      reg(BorgGpuRegs.draw_vertex_count_offset,
          if (count >= 0) count else if (indices.nonEmpty) indices.size else verts.size)
      reg(BorgGpuRegs.draw_instance_count_offset, instances)
      reg(BorgGpuRegs.draw_first_vertex_offset, 0); reg(BorgGpuRegs.draw_first_instance_offset, 0)
      reg(BorgGpuRegs.draw_vertex_offset_offset, 0); reg(BorgGpuRegs.draw_index_base_offset, ib)
      for ((r, v) <- Seq(BorgGpuRegs.viewport_sx_offset -> viewport._1,
                         BorgGpuRegs.viewport_sy_offset -> viewport._2,
                         BorgGpuRegs.viewport_ox_offset -> viewport._3,
                         BorgGpuRegs.viewport_oy_offset -> viewport._4,
                         BorgGpuRegs.depth_scale_offset -> 1.0,
                         BorgGpuRegs.depth_offset_offset -> 0.0))
        reg(r, f32(v))
      reg(BorgGpuRegs.draw_vs_const_offset, vsConst); reg(BorgGpuRegs.draw_fs_const_offset, fsConst)
      reg(BorgGpuRegs.desc_flush_offset, 0)
      reg(BorgGpuRegs.sample_mask_cfg_offset, sampleMaskCfg)
      syncRom()
      for ((r, v) <- extra) reg(r, v)
      if (!kick) return 0                  // the caller starts the render
      reg(BorgGpuRegs.seq_trigger_offset, 1)
      for ((r, v) <- after) reg(r, v)
      var seen = false; var cleared = false
      // The harness serves memory itself: only the status poll crosses to the simulator.
      val trace = sys.env.contains("BORG_DRAW_TRACE")  // every GPU read, for comparing the two rigs
      val stride = if (harness.isDefined && !trace) 32 else 1
      for (cycle <- 0 until 400000 by stride if !cleared) {
        if (trace) harness.foreach { h =>
          if (h.bd.rdValid.peek().litToBoolean)
            println(f"[rd] ${h.bd.rdAddr.peek().litValue}%07x = ${h.bd.rdData.peek().litValue}%08x")
        }
        if (harness.isDefined) borg.clock.step(stride) else { service(); borg.clock.step(1) }
        if (harness.isDefined) {
          // SEQ_TRIGGER bit 0 is sticky until the next trigger: no render is too short to see.
          cleared = (rawRead(borg, BorgGpuRegs.seq_trigger_offset.litValue.toInt) & 1) == 1
        } else if (cycle % 10 == 5) {
          borg.io.address.poke(BorgGpuRegs.status_offset)
          borg.io.data_read_n.poke(2.U); borg.io.data_write_n.poke(3.U)
          service(); borg.clock.step(1)
          val st = borg.io.data_out.peek().litValue
          borg.io.data_read_n.poke(3.U)
          service(); borg.clock.step(1)
          if (((st >> 5) & 1) == 1) seen = true
          if (seen && ((st >> 5) & 1) == 0) cleared = true
        }
      }
      Predef.assert(cleared, "render never completed " +
        f"(STATUS 0x${rawRead(borg, BorgGpuRegs.status_offset.litValue.toInt)}%x, " +
        f"SEQ_TRIGGER 0x${rawRead(borg, BorgGpuRegs.seq_trigger_offset.litValue.toInt)}%x)")
      rawRead(borg, BorgGpuRegs.occ_count_offset.litValue.toInt)
    }
    /** Pixel (x, y)'s RGBA8 colour. */
    def pixel(x: Int, y: Int): (Int, Int, Int) = {
      val tile = (y / 4) * pitch + x / 4
      val a = fbBase + 64 * tile + 4 * ((y % 4) * 4 + x % 4)
      val lo = half.getOrElse(a, -1); val hi = half.getOrElse(a + 2, -1)
      (lo & 0xFF, (lo >> 8) & 0xFF, hi & 0xFF)
    }
  }

  /** A 2x2 quad build, whose vertex shader shades the three corners at once,
    * and the Wafer sizing: one uniform page. */
  val quadCfg  = suiteCfg
  val waferCfg = suiteCfg.copy(maxUniforms = 32)

  def run(name: String, cfg: BorgConfig = suiteCfg)(body: DrawRig => Unit): Unit =
    // BORG_DRAW_RIG=scala: the memory model in Scala and a simulator per scene, as a cross-check.
    if (sys.env.get("BORG_DRAW_RIG").contains("scala")) simulate(new BorgTestWrapper(cfg)) { borg =>
      println(s"\n--- BorgDrawTests: $name (Scala memory) ---")
      body(new DrawRig(borg))
      println("  PASSED")
    } else BorgDrawSim.run(cfg) { (borg, mirror) =>
      println(s"\n--- BorgDrawTests: $name ---")
      body(new DrawRig(borg, mirror))
      println("  PASSED")
    }

  /** Varyings that vary with w: screen-linear interpolation is far off. */
  def perspective(rig: DrawRig): Unit = {
    val t = Seq(at(0, 0, 1.0, r = 1), at(8, 0, 4.0, g = 1), at(0, 8, 2.0))
    val count = rig.draw(t)
    val expect = samplesCovered(t)
    println(s"  $count samples covered (expect $expect)")
    utest.assert(count == expect)
    val (e, _) = planes(t)
    var checked = 0; var worst = 0
    for (y <- 0 until Size; x <- 0 until Size
         if offsets.forall { case (ox, oy) => inside(t, x + 0.5 + ox, y + 0.5 + oy) }) {
      val ev = e.map(eval(_, x + 0.5, y + 0.5)); val q = ev.sum
      val (r, g) = (ev(0) / q, ev(1) / q)
      val (hr, hg, hb) = rig.pixel(x, y)
      val err = Seq(math.abs(hr - r * 255), math.abs(hg - g * 255)).max
      worst = math.max(worst, err.ceil.toInt)
      Predef.assert(err <= 2.0 && hb == 0,
                    f"pixel ($x,$y): ($hr,$hg,$hb) vs (${r * 255}%.1f, ${g * 255}%.1f, 0)")
      checked += 1
    }
    println(s"  $checked fully covered pixels match the perspective-correct " +
            s"reference (worst ${worst}/255)")
    utest.assert(checked >= 8)
  }

  /** Both depth planes cut a triangle; corners behind the eye. */
  def nearPlane(rig: DrawRig): Unit = {
    // z_ndc from -0.6 to 1.2 across the triangle.
    val zCut = Seq(at(0, 0, 1.0, z = -0.6), at(8, 0, 1.0, z = 0.3), at(0, 8, 1.5, z = 1.2))
    val c1 = rig.draw(zCut); val e1 = samplesCovered(zCut)
    println(s"  depth-clipped: $c1 samples " +
            s"(expect $e1 of ${samplesCovered(zCut.map(_.copy(z = 0.5)))})")
    utest.assert(c1 == e1)
    // One corner behind the eye (w < 0).
    val behind = Seq(V(-0.5, -0.5, 0.2, 1.0, 0, 0), V(0.6, -0.4, 0.3, 1.2, 0, 0),
                     V(0.2, 1.0, -0.2, -0.5, 0, 0))
    val c2 = rig.draw(behind); val e2 = samplesCovered(behind)
    println(s"  corner behind the eye: $c2 samples (expect $e2)")
    utest.assert(c2 == e2 && e2 > 0)
    // Every corner behind the eye: nothing.
    val allBehind = behind.map(v => v.copy(w = -math.abs(v.w) - 0.1))
    utest.assert(rig.draw(allBehind) == 0)
  }

  /** The 8x8 quad, split on its (0,0)-(8,8) diagonal, which no sample lies
    * on: every pixel's four samples exactly once, whatever the topology. */
  /** Cycles per triangle of a vertex-bound draw: 64 one-pixel triangles, so vertex shading, setup
    * and binning dominate. A measurement for running triangles on several slots (B9). */
  def vertexBound(rig: DrawRig): Unit = {
    val tri = Seq(at(1, 1, 1), at(2, 1, 1), at(1, 2, 1))
    val n = 64
    val covered = rig.draw(Seq.fill(n)(tri).flatten)
    def reg(r: UInt): BigInt = rawRead(rig.borg, r.litValue.toInt)
    val (total, shader) = (reg(BorgGpuRegs.perf_total_offset), reg(BorgGpuRegs.perf_frag_offset))
    val issue = (0 until 15).map { i =>
      rawWrite(rig.borg, BorgGpuRegs.perf_issue_offset.litValue.toInt, i);
      reg(BorgGpuRegs.perf_issue_offset) }
    println(f"  $n triangles: ${total / n} cycles each " +
      f"(shader ${shader / n}, issued ${issue(0) / n}, " +
      f"waits: register ${issue(1) / n}, drain ${issue(3) / n}, unit ${issue(5) / n})")
    println(Seq("frag", "vertex", "setup", "raster").zipWithIndex.map { case (k, i) =>
      s"$k ${issue(7 + 2 * i) / n}/${issue(8 + 2 * i) / n}" }.mkString(
          "  issued/cycles per triangle: ", ", ", ""))
    println(s"  setup ROM ${BorgSetupRom.shortPc} instructions (single sample, no bias), " +
            s"raster ROM ${BorgRasterRom.instructions.size}")
    utest.assert(covered > 0)
  }

  /** The setup ROM stores each record word once (lane 0 alone), and a vertex shader's loads go
    * through the load cache, which no SOUT evicts: eight triangles on the same three vertices
    * read the first vertex's X once. */
  def recordAndVertexTraffic(rig: DrawRig): Unit = rig.borg match {
    case h: BorgDrawHarness =>
      h.bd.watch.poke(rig.setupBase.U); h.bd.rdWatch.poke(rig.vb.U)
      val n = 8
      utest.assert(rig.draw(Seq(at(1, 1, 1), at(4, 1, 1), at(1, 4, 1)),
                            indices = Seq.fill(n)(Seq(0, 1, 2)).flatten) > 0)
      val (stores, reads) = (BorgDrawSim.stores(h).size, h.bd.rdCount.peek().litValue)
      println(s"  record 0 word 0 stored $stores times, vertex 0 X read $reads times")
      utest.assert(stores == 1 && reads == 1)
    case _ => println("  (the Scala memory counts nothing)")
  }

  /** Quads in flight branch close together, with different offsets. */
  def branchesPerSlot(rig: DrawRig): Unit = {
    import Opcodes._
    // Two inner loops of different lengths inside an outer one: the quads' branches drift apart.
    val (outer, inner) = (7, 3)
    val frag = Seq(
      // A delay by the quad's position, floor(x / 2) + 1 rounds: its lanes agree.
      FCVT_W_S(13, 30), SRLI(13, 13, 1), ADDI(13, 13, 1), ADDI(13, 13, -1),
      Instructions.BRNZ(rs1 = 13, offset = -1),
      ADDI(12, 0, outer), ADDI(10, 0, 0),
      ADDI(8, 0, inner),
      ADDI(10, 10, 1), ADDI(8, 8, -1), Instructions.BRNZ(rs1 = 8, offset = -2),
      ADDI(9, 0, inner),
      ADDI(10, 10, 1), ADDI(9, 9, -1), ADDI(0, 0, 0), Instructions.BRNZ(rs1 = 9, offset = -3),
      ADDI(12, 12, -1), Instructions.BRNZ(rs1 = 12, offset = -10),
      ADDI(11, 10, -2 * outer * inner), SLTIU(11, 11, 1), FCVT_S_W(26, 11), BigInt(0))
    rig.draw(Seq(at(Size, 0, 1), at(0, 0, 1), at(Size, Size, 1), at(0, Size, 1)),
             topology = 1, frag = frag)
    val wrong =
      (for (y <- 0 until Size; x <- 0 until Size) yield rig.pixel(x, y)._1).count(_ != 255)
    println(s"  $wrong pixels with a wrong loop count")
    utest.assert(wrong == 0)
  }

  def topologies(rig: DrawRig): Unit = {
    val quad = Seq(at(8, 0, 1), at(0, 0, 1), at(8, 8, 1), at(0, 8, 1))
    val full = Size * Size * 4
    val list  = rig.draw(Seq(quad(0), quad(1), quad(2), quad(2), quad(1), quad(3)))
    val strip = rig.draw(quad, topology = 1)
    val fan   = rig.draw(Seq(quad(1), quad(0), quad(2), quad(3)), topology = 2)
    val restartStrip =
      rig.draw(quad, topology = 1, indices = Seq(0, 1, 2, 0xFFFF, 2, 1, 3), restart = true)
    val instanced = rig.draw(quad, topology = 1, instances = 2)
    println(s"  list $list, strip $strip, fan $fan, restart $restartStrip, " +
            s"2 instances $instanced (expect $full, x2 for instances)")
    utest.assert(list == full && strip == full && fan == full && restartStrip == full)
    utest.assert(instanced == 2 * full)
  }

  /** Render to a texture, then sample it: the second draw's fragment shader
    * reads the first draw's framebuffer through TEX (R8G8B8A8_UNORM in the
    * flusher's 4x4-tiled layout, nearest, at texel centres), so the second
    * framebuffer must equal the first exactly. */
  def renderToTexture(rig: DrawRig): Unit = {
    import Instructions._
    import Opcodes._
    import Instructions.{DDX, DDY, FATTR, SOUT, TLD}
    val fbA = 0x10000; val fbB = 0x14000
    rig.fbBase = fbA
    val t = Seq(at(0, 0, 1.0, r = 1), at(8, 0, 4.0, g = 1), at(0, 8, 2.0))
    rig.draw(t)
    val a = for (y <- 0 until Size; x <- 0 until Size) yield rig.pixel(x, y)
    // The texture descriptor: fbA, 8x8, R8G8B8A8_UNORM, tiled, 2D; nearest sampler.
    val fm = TexFormat.byName("R8G8B8A8_UNORM")
    val desc = SamplerCtl.descHeader(fbA, Size, Size, 1, 1, fm.code, SamplerCtl.Tiled,
                                     SamplerCtl.T2D, 0).map(BigInt(_)) ++ Seq.fill(12)(BigInt(0))
    for ((w, i) <- desc.zipWithIndex) rig.rom(rig.texDesc + 4 * i) = w
    for ((w, i) <- Seq[BigInt](2 << 3 | 2 << 6, 0, 0, 0).zipWithIndex)
      rig.rom(rig.sampDesc + 4 * i) = w
    // u = varying 0, v = varying 1, both screen / 8: texel centres at pixel centres.
    rig.rom(rig.fsConst + 4) = BigInt(SamplerCtl.LodExplicit) << 21         // u21: TEX control word
    rig.rom(rig.fsConst + 20) = BigInt(rig.texDesc);
    rig.rom(rig.fsConst + 24) = BigInt(rig.sampDesc)  // u25, u26
    val fs2 = Seq(
      FATTR(rd = 10, index = 0),
      FMUL_S(13, 5, 10), FMADD_S(13, 6, 11, 13), FMADD_S(13, 7, 12, 13),
      FATTR(rd = 10, index = 1),
      FMUL_S(14, 5, 10), FMADD_S(14, 6, 11, 14), FMADD_S(14, 7, 12, 14),
      ldU(15, 21),
      ldU(16, 26),
      ldU(17, 25),
      Opcodes.TEXS(16, 15), Opcodes.TEXD(20, 13, 14, 17),
      ldU(26, 20), FADD_S(26, 20, 26), ldU(27, 20), FADD_S(27, 21, 27),
      ldU(28, 20), FADD_S(28, 22, 28), ldU(24, 20), FADD_S(24, 23, 24),
      BigInt(0))
    rig.fbBase = fbB
    val quad = Seq(at(8, 0, 1, r = 1, g = 0), at(0, 0, 1, r = 0, g = 0), at(8, 8, 1, r = 1, g = 1),
                   at(0, 8, 1, r = 0, g = 1))
    rig.draw(quad, topology = 1, frag = fs2, keep = true)
    val b = for (y <- 0 until Size; x <- 0 until Size) yield rig.pixel(x, y)
    val diff = a.zip(b).count { case (p, q) => p != q }
    for (((p, q), i) <- a.zip(b).zipWithIndex if p != q)
      println(s"  pixel (${i % Size},${i / Size}): rendered $p, sampled $q")
    println(s"  sampled render target: ${Size * Size - diff} of ${Size * Size} pixels identical")
    utest.assert(diff == 0)
    rig.fbBase = 0x10000
  }

  /** ISA v2 (B8 step 8): the same colours through CSR writes instead of r26-r28. */
  def csrOutputs(rig: DrawRig): Unit = {
    import Instructions._
    import Opcodes._
    import Instructions.{DDX, DDY, FATTR, SOUT, TLD}
    val t = Seq(at(0, 0, 1.0, r = 1), at(8, 0, 4.0, g = 1), at(0, 8, 2.0))
    rig.draw(t)
    val a = for (y <- 0 until Size; x <- 0 until Size) yield rig.pixel(x, y)
    val fsCsr = Seq(
      FATTR(rd = 10, index = 0),
      FMUL_S(13, 5, 10), FMADD_S(13, 6, 11, 13), FMADD_S(13, 7, 12, 13),
      FATTR(rd = 10, index = 1),
      FMUL_S(14, 5, 10), FMADD_S(14, 6, 11, 14), FMADD_S(14, 7, 12, 14),
      ldU(15, 20),
      Opcodes.CSRRW(rs1 = 13, csr = Csr.OutC0), Opcodes.CSRRW(rs1 = 14, csr = Csr.OutC1),
      Opcodes.CSRRW(rs1 = 15, csr = Csr.OutC2),
      BigInt(0))
    rig.draw(t, frag = fsCsr)
    val b = for (y <- 0 until Size; x <- 0 until Size) yield rig.pixel(x, y)
    val diff = a.zip(b).count { case (p, q) => p != q }
    val lit = a.count(_ != (0, 0, 0))
    println(s"  CSR outputs: ${Size * Size - diff} of ${Size * Size} pixels identical, $lit lit")
    utest.assert(diff == 0 && lit > 10)
  }

  /** Shared edges are covered exactly once: every sample of the 8x8
    * screen counted once, not twice, never zero times. */
  def watertight(rig: DrawRig): Unit = {
    val full = Size * Size * 4
    // An edge exactly through a sample: x - y = 0.5 holds the standard
    // offset (0.375, -0.125) of every pixel on the diagonal.
    val p0 = at(-8, -8.5, 1); val p1 = at(16, 15.5, 1)
    val split = rig.draw(Seq(p0, p1, at(16, -8.5, 1), p0, at(-8, 16, 1), p1))
    // A fan of random perspective triangles around a random centre, whose
    // rim encloses the screen: every sample lies in exactly one.
    val rnd = new scala.util.Random(3)
    val centre = at(1 + 6 * rnd.nextFloat(), 1 + 6 * rnd.nextFloat(), 0.5 + rnd.nextFloat())
    val angles = (0 until 12).map(i => (i + 0.2 + 0.6 * rnd.nextDouble()) * 2 * math.Pi / 12)
    val rim =
      angles.map(a => at(4 + 16 * math.cos(a), 4 + 16 * math.sin(a), 0.5 + 2 * rnd.nextDouble()))
    val fan = rig.draw(centre +: rim :+ rim.head, topology = 2)
    println(
        s"  edge through samples: $split, 12-triangle perspective fan: $fan (each expect $full)")
    utest.assert(split == full && fan == full)
  }

  /** The sample mask test, alpha to coverage, the shader's sample mask and
    * SMASK, counted with the occlusion query. */
  def masks(rig: DrawRig): Unit = {
    import Instructions._
    import Opcodes._
    import Instructions.{DDX, DDY, FATTR, SOUT, TLD}
    val quad = Seq(at(8, 0, 1), at(0, 0, 1), at(8, 8, 1), at(0, 8, 1))
    val tri = Seq(at(0, 0, 1.0, r = 1), at(8, 0, 4.0, g = 1), at(0, 8, 2.0))
    def samplesIn(t: Seq[V], mask: Int) =
      (for (py <- 0 until Size; px <- 0 until Size; ((ox, oy), s) <- offsets.zipWithIndex
      if ((mask >> s) & 1) == 1 && inside(t, px + 0.5 + ox, py + 0.5 + oy)) yield 1).sum
    // u22 = alpha (float), u23 = a mask (integer); r24 = alpha, r19 = mask.
    val zero = ldU(24, 20)
    def withAlpha(a: Float) = {
      rig.rom(rig.fsConst + 8) = BigInt(java.lang.Float.floatToRawIntBits(a)) & 0xFFFFFFFFL
      rig.fs.init ++ Seq(zero, ldU(9, 22), FADD_S(24, 24, 9), BigInt(0)) }
    val shaderMask = rig.fs.init ++ Seq( ldU(19, 23), BigInt(0))
    val smaskId  = rig.fs.init ++ Seq(SMASK(rd = 19), BigInt(0))
    val smaskNot = rig.fs.init ++ Seq(SMASK(rd = 19), 
                                      ldU(18, 23), XOR(19, 19, 18), BigInt(0))
    val static = rig.draw(quad, topology = 1, sampleMaskCfg = 0x5)
    val a50 = rig.draw(quad, topology = 1, frag = withAlpha(0.5f), sampleMaskCfg = 0xF | 0x10)
    val a30 = rig.draw(quad, topology = 1, frag = withAlpha(0.3f), sampleMaskCfg = 0xF | 0x10)
    rig.rom(rig.fsConst + 12) = BigInt(0x9)
    val sm = rig.draw(quad, topology = 1, frag = shaderMask, sampleMaskCfg = 0xF | 0x20)
    val id = rig.draw(tri, frag = smaskId, sampleMaskCfg = 0x7 | 0x20)
    rig.rom(rig.fsConst + 12) = BigInt(0xF)
    val none = rig.draw(tri, frag = smaskNot, sampleMaskCfg = 0xF | 0x20)
    println(s"  static 0101: $static, alpha 0.5: $a50, alpha 0.3: $a30, shader 1001: $sm, " +
            s"SMASK as mask: $id (expect ${samplesIn(tri, 0x7)}), ~SMASK: $none")
    utest.assert(static == 128 && a50 == 128 && a30 == 64 && sm == 128)
    utest.assert(id == samplesIn(tri, 0x7) && none == 0)
  }

  /** Depth is tested at each sample's own position: a flat quad at z 0.5,
    * then a steep triangle crossing z 0.5 at x = 4.25 -- inside pixel 4,
    * whose centre (4.5) is behind but whose sample at x 4.125 is in front. */
  def perSampleDepth(rig: DrawRig): Unit = {
    val quad = Seq(at(0, 0, 1, z = 0.5), at(8, 0, 1, z = 0.5), at(0, 8, 1, z = 0.5),
                   at(8, 0, 1, z = 0.5), at(8, 8, 1, z = 0.5), at(0, 8, 1, z = 0.5))
    val z1 = 0.1 + 0.4 * 8 / 4.25
    val steep = Seq(at(0, 0, 1, z = 0.1), at(0, 8, 1, z = 0.1), at(8, 0, 1, z = z1))
    // LESS, writes; count the steep one
    val got = rig.draw(quad ++ steep, depthCfg = 1 | (1 << 3), occ = (2, 3))
    def zAt(x: Double) = 0.1 + (z1 - 0.1) * x / 8
    val perSample = (for (py <- 0 until Size; px <- 0 until Size; (ox, oy) <- offsets
      if inside(steep, px + 0.5 + ox, py + 0.5 + oy) && zAt(px + 0.5 + ox) < 0.5) yield 1).sum
    val atCentre = (for (py <- 0 until Size; px <- 0 until Size; (ox, oy) <- offsets
      if inside(steep, px + 0.5 + ox, py + 0.5 + oy) && zAt(px + 0.5) < 0.5) yield 1).sum
    println("  steep triangle in front: " +
            s"$got samples (per-sample depth $perSample, depth at the centre would give $atCentre)")
    utest.assert(got == perSample && perSample != atCentre)
  }

  /** Render windows: a 16x8 framebuffer drawn as one non-square window, and
    * again as two 8x8 windows at different origins. Both must give the same
    * image, and the coverage the reference predicts. */
  def windows(rig: DrawRig): Unit = {
    val (fw, fh) = (16, 8)
    def at16(sx: Double, sy: Double, w: Double, r: Double = 0, g: Double = 0) =
      V((sx / (fw / 2.0) - 1) * w, (sy / (fh / 2.0) - 1) * w, 0.5 * w, w, r, g)
    val t = Seq(at16(0, 0, 1.0, r = 1), at16(16, 0, 3.0, g = 1), at16(0, 8, 2.0))
    rig.viewport = (fw / 2.0, fh / 2.0, fw / 2.0, fh / 2.0); rig.pitch = fw / 4
    rig.fbBase = 0x10000; rig.window = (0, 0, 4, 2)
    val one = rig.draw(t)
    val a = for (y <- 0 until fh; x <- 0 until fw) yield rig.pixel(x, y)
    rig.fbBase = 0x14000; rig.window = (0, 0, 2, 2)
    val left = rig.draw(t)
    rig.window = (2, 0, 2, 2)
    val right = rig.draw(t, keep = true)
    val b = for (y <- 0 until fh; x <- 0 until fw) yield rig.pixel(x, y)
    // Screen-linear edges (x/16 + y/8 <= 1): no sample lies exactly on one.
    val expect = (for (py <- 0 until fh; px <- 0 until fw; (ox, oy) <- offsets
      if (px + 0.5 + ox) / 16 + (py + 0.5 + oy) / 8 <= 1) yield 1).sum
    val diff = a.zip(b).count { case (p, q) => p != q }
    println(s"  16x8 as one 4x2-tile window: $one samples; as two windows: " +
            s"$left + $right (expect $expect); " +
            s"${a.size - diff} of ${a.size} pixels identical")
    utest.assert(one == expect && left + right == expect && diff == 0)
    rig.viewport = (Size / 2.0, Size / 2.0, Size / 2.0, Size / 2.0); rig.pitch = Size / 4
    rig.window = (0, 0, Size / 4, Size / 4); rig.fbBase = 0x10000
  }

  /** The box cache (SEQ_TILE_ROWS[13:12]): the left window's draw writes each triangle's box,
    * the right window's skips the two that miss it; the pixels are those without the cache. */
  def boxCache(rig: DrawRig): Unit = {
    val (fw, fh) = (64, 16)
    def p(sx: Double, sy: Double, r: Double = 0, g: Double = 0) =
      V(sx / (fw / 2.0) - 1, sy / (fh / 2.0) - 1, 0.5, 1.0, r, g)
    // Two triangles inside the left window (x < 32), one inside the right.
    val t = Seq(p(1, 1, r = 1), p(14, 1), p(1, 14), p(2, 2, g = 1), p(15, 2), p(2, 15), p(40, 1),
                p(60, 1), p(40, 14, r = 1))
    rig.viewport = (fw / 2.0, fh / 2.0, fw / 2.0, fh / 2.0); rig.pitch = fw / 4;
    rig.fbBase = 0x14000
    def vsIssued(): BigInt = {
      rawWrite(rig.borg, BorgGpuRegs.perf_issue_offset.litValue.toInt, 9)
      rawRead(rig.borg, BorgGpuRegs.perf_issue_offset.litValue.toInt)
    }
    def both(left: Int, right: Int): (Seq[(Int, Int, Int)], BigInt) = {
      rig.window = (0, 0, 8, 4 | left << 12); rig.draw(t)
      rig.window = (8, 0, 8, 4 | right << 12); rig.draw(t, keep = true)
      ((for (y <- 0 until fh; x <- 0 until fw) yield rig.pixel(x, y)), vsIssued())
    }
    val (plain, vsPlain) = both(0, 0)
    val (cached, vsCached) = both(1, 2)
    println(s"  right window: $vsPlain vertex instructions without the cache, $vsCached with it; " +
            s"${plain.zip(cached).count { case (a, b) => a == b }} of " +
            s"${plain.size} pixels identical")
    utest.assert(plain == cached && vsCached * 2 < vsPlain)
    rig.viewport = (Size / 2.0, Size / 2.0, Size / 2.0, Size / 2.0); rig.pitch = Size / 4
    rig.window = (0, 0, Size / 4, Size / 4); rig.fbBase = 0x10000
  }

  /** Mode 3: two slices of the triangles (t = k mod 2) write the boxes without binning; the right
    * window then skips what misses it and draws what it draws without the cache. */
  def boxSlices(rig: DrawRig): Unit = {
    val (fw, fh) = (64, 16)
    def p(sx: Double, sy: Double, r: Double = 0, g: Double = 0) =
      V(sx / (fw / 2.0) - 1, sy / (fh / 2.0) - 1, 0.5, 1.0, r, g)
    val t = Seq(p(1, 1, r = 1), p(14, 1), p(1, 14), p(2, 2, g = 1), p(15, 2), p(2, 15), p(40, 1),
                p(60, 1), p(40, 14, r = 1))
    rig.viewport = (fw / 2.0, fh / 2.0, fw / 2.0, fh / 2.0); rig.pitch = fw / 4;
    rig.fbBase = 0x14000
    def vsIssued(): BigInt = {
      rawWrite(rig.borg, BorgGpuRegs.perf_issue_offset.litValue.toInt, 9)
      rawRead(rig.borg, BorgGpuRegs.perf_issue_offset.litValue.toInt)
    }
    def right(): Seq[(Int, Int, Int)] = for (y <- 0 until fh; x <- fw / 2 until fw)
      yield rig.pixel(x, y)
    rig.window = (8, 0, 8, 4); rig.draw(t)
    val (plain, vsPlain) = (right(), vsIssued())
    rig.window = (0, 0, 8, 1 | 3 << 12 | 0 << 16 | 2 << 21); rig.draw(t)
    rig.window = (0, 0, 8, 1 | 3 << 12 | 1 << 16 | 2 << 21); rig.draw(t, keep = true)
    val vsSlice = vsIssued()
    rig.window = (8, 0, 8, 4 | 2 << 12); rig.draw(t, keep = true)
    val sliced = right()
    println(
        s"  one slice of two: $vsSlice vertex instructions, a window without the cache $vsPlain; " +
            s"${plain.zip(sliced).count { case (a, b) => a == b }} of " +
            s"${plain.size} pixels identical")
    utest.assert(plain == sliced && vsSlice * 2 < vsPlain)
    rig.viewport = (Size / 2.0, Size / 2.0, Size / 2.0, Size / 2.0); rig.pitch = Size / 4
    rig.window = (0, 0, Size / 4, Size / 4); rig.fbBase = 0x10000
  }

  /** Several colour attachments: the tile is rendered once per attachment,
    * the fragment shader writing the one CSR attachment names. Attachment 0 RGBA8
    * cleared, 1 BGRA8 cleared to its own colour, 2 RGBA8 loaded; depth LESS,
    * which only works if every pass starts from the same depth. */
  def attachments(rig: DrawRig): Unit = {
    import Instructions._
    import Opcodes._
    import Instructions.{DDX, DDY, FATTR, SOUT, TLD}
    val bases = Seq(0x10000, 0x14000, 0x18000)
    val t = Seq(at(0, 0, 1.0, r = 1), at(8, 0, 4.0, g = 1), at(0, 8, 2.0))
    // Attachment 2's previous content: every pixel (10, 20, 30, 40).
    for (i <- 0 until Size * Size) { rig.rom(bases(2) + 4 * i) = BigInt(0x281E140AL) }
    rig.rom(rig.fsConst + 8) = BigInt(java.lang.Float.floatToRawIntBits(0.25f))   // u22
    val frag = rig.fs.init ++ Seq(Opcodes.CSRRS(10, 0, Csr.Attachment), FCVT_S_W(10, 10),
                                  ldU(26, 22), FMUL_S(26, 10, 26), BigInt(0))
    def fp16(f: Float) = java.lang.Float.floatToFloat16(f).toInt & 0xFFFF
    rig.fbBase = bases(0)
    val count = rig.draw(t, frag = frag, depthCfg = 1 | (1 << 3), extra = Seq(
      BorgGpuRegs.att_cfg_offset -> BigInt(2 | (1 << 3)),                 // 3 attachments, 2 loads
      BorgGpuRegs.att_format_offset -> BigInt(FlushFormat.BGRA8 | (FlushFormat.RGBA8 << 3)),
      BorgGpuRegs.att_base1_offset -> BigInt(bases(1)),
      BorgGpuRegs.att_base2_offset -> BigInt(bases(2)),
      BorgGpuRegs.att_clear_rg1_offset -> BigInt((fp16(1.0f) << 16) | fp16(0.5f)),  // R 1.0, G 0.5
      BorgGpuRegs.att_clear_ba1_offset -> BigInt((fp16(0.25f) << 16) | 200)))     // B 0.25, A 200
    def px(k: Int, x: Int, y: Int): Seq[Int] = {
      val a = bases(k) + 64 * ((y / 4) * (Size / 4) + x / 4) + 4 * ((y % 4) * 4 + x % 4)
      val w = rig.read32(a); val b = (0 until 4).map(i => ((w >> (8 * i)) & 0xFF).toInt)
      if (k == 1) Seq(b(2), b(1), b(0), b(3)) else b                      // BGRA8 -> RGBA
    }
    val (e, _) = planes(t)
    var checked = 0
    for (y <- 0 until Size; x <- 0 until Size) {
      val cov = offsets.count { case (ox, oy) => inside(t, x + 0.5 + ox, y + 0.5 + oy) }
      for (k <- 0 until 3) {
        val p = px(k, x, y)
        if (cov == 4) {
          val ev = e.map(eval(_, x + 0.5, y + 0.5)); val g = ev(1) / ev.sum * 255
          val r = math.round(k * 0.25 * 255 + 0.001).toInt
          Predef.assert(math.abs(p(0) - r) <= 1 && math.abs(p(1) - g) <= 2,
                        s"attachment $k pixel ($x,$y): $p, red $r green $g")
          checked += 1
        } else if (cov == 0) {
          val clear = Seq(Seq(0, 0, 0), Seq(255, 128, 64), Seq(10, 20, 30))(k)
          Predef.assert(p.take(3) == clear,
                        s"attachment $k uncovered pixel ($x,$y): $p, expected $clear")
        }
      }
    }
    println("  3 attachments (RGBA8 cleared, BGRA8 cleared, RGBA8 loaded), " +
            s"depth LESS: $count samples " +
            s"(expect ${samplesCovered(t)}), $checked covered pixels and every uncovered one right")
    utest.assert(count == samplesCovered(t))
  }

  /** A bin that overflows is never written past its row: the render is
    * abandoned whole -- nothing flushed, nothing counted -- and SEQ_TRIGGER's
    * bit 1 says so. With room for both triangles the same draw renders. */
  /** Render lists: four draws with two fragment states in one render must leave what the
    * same draws leave one render at a time (each loading the colour the last one stored). */
  /** A render list without a draw and no TILE_LOAD bit clears every tile, also the ones no
    * triangle of the render before reached. */
  def emptyListClears(rig: DrawRig): Unit = {
    rig.draw(Seq(at(0.25, 0.25, 1.0, r = 1), at(8, 0.5, 4.0, g = 1), at(0.5, 8, 2.0)))
    val list = 0xD000
    rig.rom(list) = BigInt(0); rig.rom(list + 4) = BigInt(0)
    rig.draw(Nil, keep = true, extra = Seq(BorgGpuRegs.render_list_offset -> BigInt(list),
      BorgGpuRegs.seq_clear_hi_offset -> BigInt(0x38003400L),
      BorgGpuRegs.seq_clear_lo_offset -> BigInt(0x3A007BFFL)))
    for (y <- 0 until Size; x <- 0 until Size)
      Predef.assert(rig.pixel(x, y) == ((128, 64, 191)), s"pixel ($x,$y): ${rig.pixel(x, y)}")
    println(s"  an empty render list cleared all ${Size * Size} pixels")
  }

  def renderList(rig: DrawRig): Unit = renderListWith(rig, 32)
  def renderListParts(rig: DrawRig): Unit = renderListWith(rig, 2)
  def renderListOneShader(rig: DrawRig): Unit = renderListWith(rig, 32, oneShader = true)
  def renderListWith(rig: DrawRig, rowBytes: Int, oneShader: Boolean = false): Unit = {
    import Instructions._
    import Opcodes._
    import Instructions.{DDX, DDY, FATTR, SOUT, TLD}
    val one = 0x40                               // one sample: a load is then exact
    val tris = Seq(
      Seq(at(0, 0, 1, r = 1.0, g = 0.25), at(8, 0, 1, r = 0.5, g = 0.25),
          at(0, 8, 1, r = 0.25, g = 1.0)),
      Seq(at(1, 1, 1, r = 0.25, g = 1.0), at(7, 2, 1, r = 1.0, g = 0.5),
          at(2, 7, 1, r = 0.5, g = 0.5)),
      Seq(at(8, 8, 1, r = 0.75, g = 0.0), at(0, 8, 1, r = 0.0, g = 0.75),
          at(8, 0, 1, r = 0.5, g = 0.5)),
      Seq(at(3, 3, 1, r = 1.0, g = 1.0), at(6, 3, 1, r = 0.0, g = 1.0),
          at(3, 6, 1, r = 1.0, g = 0.0)))
    // State B: the varyings swapped, and its own constant window (blue = l0 * 1.0).
    val fsB = Seq(
      FATTR(rd = 10, index = 1),
      FMUL_S(26, 5, 10), FMADD_S(26, 6, 11, 26), FMADD_S(26, 7, 12, 26),
      FATTR(rd = 10, index = 0),
      FMUL_S(27, 5, 10), FMADD_S(27, 6, 11, 27), FMADD_S(27, 7, 12, 27),
      ldU(28, 20),
      BigInt(0))
    val fsConstB = 0xB180; val fsAddrB = if (oneShader) rig.fsAddr else 0x5400
    val fsOfB = if (oneShader) rig.fs else fsB
    // State B moves the viewport a pixel: the walker's registers differ between the states too.
    val viewportB = BorgGpuRegs.viewport_ox_offset -> rig.f32(rig.viewport._3 + 1)
    rig.rom(fsConstB) = rig.f32(1.0)
    val stateOf = Seq(0, 1, 0, 0)  // draws 2 and 3 share a state: no switch between them
    def all = for (y <- 0 until Size; x <- 0 until Size) yield rig.pixel(x, y)

    // Reference: one render per draw.
    for ((t, i) <- tris.zipWithIndex) {
      val b = stateOf(i) == 1
      rig.draw(t, frag = if (b) fsOfB else rig.fs, keep = i > 0, sampleMaskCfg = 0xF | one,
               extra = (if (i > 0) Seq(BorgGpuRegs.tile_load_offset -> BigInt(1)) else Nil) ++
                       (if (b) Seq(BorgGpuRegs.draw_fs_const_offset -> BigInt(fsConstB),
                                   viewportB) else Nil))
    }
    val ref = all
    Predef.assert(ref.distinct.size > 8, "the reference image is degenerate")

    // The same four draws as one render list. Vertices 0..11 in one buffer.
    rig.rom ++= CsrOutputs(fsOfB).zipWithIndex.map { case (w, i) => (fsAddrB + 4 * i) -> w }
    val list = 0xD000; val blocks = 0xD100
    def block(a: Int, regs: Seq[(UInt, BigInt)]): Unit = {
      rig.rom(a) = BigInt(regs.size)
      for (((r, v), i) <- regs.zipWithIndex) {
        rig.rom(a + 4 + 8 * i) = r.litValue; rig.rom(a + 8 + 8 * i) = v }
    }
    val stateAddr = Seq(blocks, blocks + 0x100)
    block(stateAddr(0), Seq(BorgGpuRegs.seq_frag_addr_offset -> BigInt(rig.fsAddr),
                            BorgGpuRegs.seq_frag_len_offset -> BigInt(CsrOutputs(rig.fs).size),
                            BorgGpuRegs.draw_fs_const_offset -> BigInt(rig.fsConst),
                            BorgGpuRegs.viewport_ox_offset -> rig.f32(rig.viewport._3)))
    block(stateAddr(1), Seq(BorgGpuRegs.seq_frag_addr_offset -> BigInt(fsAddrB),
                            BorgGpuRegs.seq_frag_len_offset -> BigInt(CsrOutputs(fsOfB).size),
                            BorgGpuRegs.draw_fs_const_offset -> BigInt(fsConstB), viewportB))
    for (i <- tris.indices) {
      val params = blocks + 0x200 + 0x40 * i
      block(params, Seq(BorgGpuRegs.draw_first_vertex_offset -> BigInt(3 * i),
                        BorgGpuRegs.draw_vertex_count_offset -> BigInt(3)))
      rig.rom(list + 8 * i) = BigInt(stateAddr(stateOf(i)));
      rig.rom(list + 8 * i + 4) = BigInt(params)
    }
    rig.rom(list + 8 * tris.size) = BigInt(0); rig.rom(list + 8 * tris.size + 4) = BigInt(0)
    rig.draw(tris.flatten, sampleMaskCfg = 0xF | one,
             extra = Seq(BorgGpuRegs.render_list_offset -> BigInt(list),
                         BorgGpuRegs.seq_bin_row_bytes_offset -> BigInt(rowBytes)))
    val got = all
    for (y <- 0 until Size; x <- 0 until Size)
      Predef.assert(got(y * Size + x) == ref(y * Size + x),
                    s"pixel ($x,$y): list ${got(y * Size + x)}, " +
                    s"one render per draw ${ref(y * Size + x)}")
    println(s"  4 draws, 2 fragment states, 1 render: all ${Size * Size} pixels equal the " +
            s"draw-by-draw image (${ref.distinct.size} colours)")
  }

  /** Draw contexts (docs/07_tbr.md): a list whose draws switch state at every triangle of every
    * tile -- fragment PC, constants, root, blend, depth, scissor and sample mask. The image and
    * the occlusion count are those of one context (a switch drains), in fewer cycles. */
  def contextScene(rig: DrawRig, msaa: Boolean): (Seq[(Int, Int, Int)], BigInt, BigInt) = {
    import Opcodes._
    import Instructions.FATTR
    def interp(rd: Int, k: Int) = Seq(FATTR(rd = 10, index = k), FMUL_S(rd, 5, 10),
      FMADD_S(rd, 6, 11, rd), FMADD_S(rd, 7, 12, rd))
    // r, g: a varying or the constant u21; b: the word at the root.
    val blue = Seq(CSRRS(9, 0, Csr.Root), LW(rd = 28, rs1 = 9), BigInt(0))
    // Both in one image, as CsrOutputs leaves them: draw() only appends to the last.
    val fsX = CsrOutputs(interp(26, 0) ++ Seq(ldU(27, 21)) ++ blue)
    val fsY = CsrOutputs(Seq(ldU(26, 21)) ++ interp(27, 1) ++ blue)
    val pcY = 1 + fsX.size
    val one = if (msaa) 0 else 0x40
    val add = 1 | 1 << 1 | 1 << 6 | 1 << 14 | 1 << 19   // ONE + ONE, both equations
    val mask = BigInt(0xF) << 27
    case class St(pc: Int, u21: Double, root: Double, blend: BigInt, depth: Int, scissor: Boolean,
                  samples: Int)
    val states = Seq(St(1, 0.25, 0.5, mask, 7 | 8, false, 0xF),
                     St(pcY, 0.125, 0.25, mask | add, 1 | 8, true, 0x5),
                     St(1, 0.75, 0.125, mask, 1, false, 0xA))
    val list = 0xD000; val blocks = 0xD100; val consts = 0xB180; val roots = 0xB300
    def block(a: Int, regs: Seq[(UInt, BigInt)]): Unit = {
      rig.rom(a) = BigInt(regs.size)
      for (((r, v), i) <- regs.zipWithIndex) {
        rig.rom(a + 4 + 8 * i) = r.litValue; rig.rom(a + 8 + 8 * i) = v }
    }
    for ((st, k) <- states.zipWithIndex) {
      val c = consts + 0x40 * k
      rig.rom(c) = rig.f32(0); rig.rom(c + 4) = rig.f32(st.u21)
      rig.rom(roots + 4 * k) = rig.f32(st.root)
      block(blocks + 0x100 * k, Seq(
        BorgGpuRegs.seq_frag_addr_offset -> BigInt(rig.fsAddr),
        BorgGpuRegs.frag_pc_offset -> BigInt(st.pc),
        BorgGpuRegs.draw_fs_const_offset -> BigInt(c),
        BorgGpuRegs.desc_flush_offset -> BigInt(0),
        BorgGpuRegs.root_offset -> BigInt(roots + 4 * k),
        BorgGpuRegs.blend_cfg_offset -> st.blend,
        BorgGpuRegs.depth_cfg_offset -> BigInt(st.depth),
        BorgGpuRegs.scissor_x_offset -> BigInt(6 << 13),
        BorgGpuRegs.scissor_y_offset -> (BigInt(1) | BigInt(8 << 13) |
                                         BigInt(if (st.scissor) 1 << 26 else 0)),
        BorgGpuRegs.sample_mask_cfg_offset -> BigInt(st.samples | one)))
    }
    val rnd = new scala.util.Random(13)
    def v() = at(rnd.nextDouble() * 8, rnd.nextDouble() * 8, 1, z = 0.1 + 0.8 * rnd.nextDouble(),
                 r = rnd.nextDouble(), g = rnd.nextDouble())
    // Big triangles, so both tiles hold every draw's quads.
    val tris = Seq.fill(9)(Seq(at(-4, -4, 1, z = 0.1 + 0.8 * rnd.nextDouble()), v(), v()))
    for (i <- tris.indices) {
      val params = blocks + 0x400 + 0x40 * i
      block(params, Seq(BorgGpuRegs.draw_first_vertex_offset -> BigInt(3 * i),
                        BorgGpuRegs.draw_vertex_count_offset -> BigInt(3)))
      rig.rom(list + 8 * i) = BigInt(blocks + 0x100 * (i % 3))
      rig.rom(list + 8 * i + 4) = BigInt(params)
    }
    rig.rom(list + 8 * tris.size) = BigInt(0); rig.rom(list + 8 * tris.size + 4) = BigInt(0)
    val occ = rig.draw(tris.flatten, frag = fsX ++ fsY, sampleMaskCfg = 0xF | one,
                       extra = Seq(BorgGpuRegs.render_list_offset -> BigInt(list)))
    val cycles = rawRead(rig.borg, BorgGpuRegs.perf_total_offset.litValue.toInt)
    (for (y <- 0 until Size; x <- 0 until Size) yield rig.pixel(x, y), occ, cycles)
  }

  def contextsMatchOne(msaa: Boolean): Unit = {
    var one: (Seq[(Int, Int, Int)], BigInt, BigInt) = null
    run("draw contexts: one", suiteCfg.copy(drawContexts = 1)) { rig =>
      one = contextScene(rig, msaa) }
    run("draw contexts: four", suiteCfg) { rig =>
      val (img, occ, cycles) = contextScene(rig, msaa)
      for (i <- img.indices) Predef.assert(img(i) == one._1(i),
        s"pixel (${i % Size},${i / Size}): ${img(i)}, one context ${one._1(i)}")
      Predef.assert(occ == one._2, s"occlusion count $occ, one context ${one._2}")
      Predef.assert(img.distinct.size > 6, "the image is degenerate")
      println(s"  9 draws, 3 states, a switch at every triangle: ${img.distinct.size} colours, " +
              s"$occ samples, $cycles cycles (one context ${one._3})")
      Predef.assert(cycles < one._3, "the contexts saved nothing")
    }
  }

  /** docs/B11_partial_render.md: with one entry per bin every triangle is a part of its own,
    * and the render must equal the one whose bins hold them all -- colour, depth and the
    * occlusion count, which sees a triangle drawn twice even where depth hides it. */
  def partialRender(rig: DrawRig): Unit = {
    val rnd = new scala.util.Random(11)
    def v() = at(rnd.nextDouble() * 8, rnd.nextDouble() * 8, 1, z = 0.1 + 0.8 * rnd.nextDouble(),
                 r = rnd.nextDouble(), g = rnd.nextDouble())
    val zb = 0x30000
    val scenes = Seq(
      ("list", Seq.fill(18)(v()), 0, Seq[Int](), 1),
      ("strip", Seq.fill(8)(v()), 1, Seq[Int](), 1),
      ("fan", Seq.fill(8)(v()), 2, Seq[Int](), 1),
      ("fan, restart", Seq.fill(10)(v()), 2, Seq(0, 1, 2, 3, 4, 0xFFFF, 5, 6, 7, 8, 9), 1),
      ("list, 2 instances", Seq.fill(15)(v()), 0, Seq[Int](), 2))
    for ((name, verts, topology, indices, instances) <- scenes;
         (depth, dname) <- Seq((7 | (1 << 3), "ALWAYS"), (1 | (1 << 3), "LESS"));
         (mask, ms) <- Seq((0xF | 0x40, 1), (0xF, 4)) if ms == 1 || name == "list") {
      def shot(rowBytes: Int) = {
        val occ = rig.draw(verts, topology = topology, indices = indices,
          restart = indices.nonEmpty, instances = instances,
          sampleMaskCfg = mask, depthCfg = depth,
          extra = Seq(BorgGpuRegs.seq_bin_row_bytes_offset -> BigInt(rowBytes),
            BorgGpuRegs.flush_zb_base_offset -> BigInt(zb),
            BorgGpuRegs.attach_ms_offset -> BigInt(if (ms == 4) 1 else 0)))
        val mem = (rig.fbBase until rig.fbBase + 256 * ms by 2) ++ (zb until zb + 128 * ms by 2)
        (occ, mem.map(rig.half.get))
      }
      val (refOcc, ref) = shot(32)
      val (occ, got) = shot(2)
      val diff = ref.zip(got).count { case (a, b) => a != b }
      println(s"  $name, $dname, ${ms}x: occlusion $occ (one render $refOcc), " +
              s"$diff of ${ref.size} halfwords differ")
      utest.assert(refOcc > 0 && ref.distinct.size > 8 && occ == refOcc && diff == 0)
    }
  }

  /** rasterizationSamples = 1 (SAMPLE_MASK_CFG bit 6): coverage and depth
    * at the pixel centre, one count per pixel, every mask on sample 0, and a
    * pixel that is either wholly the triangle's or untouched -- no partial
    * edge pixels, so the four identical copies resolve exactly. */
  def singleSample(rig: DrawRig): Unit = {
    import Instructions._
    import Opcodes._
    import Instructions.{DDX, DDY, FATTR, SOUT, TLD}
    val one = 0x40
    val quad = Seq(at(8, 0, 1), at(0, 0, 1), at(8, 8, 1), at(0, 8, 1))
    // No edge through a pixel centre (x + y = 8.5 on the long one), so the
    // reference needs no tie rule.
    val tri = Seq(at(0.25, 0.25, 1.0, r = 1), at(8, 0.5, 4.0, g = 1), at(0.5, 8, 2.0))
    def centres(t: Seq[V]) =
      for (py <- 0 until Size; px <- 0 until Size if inside(t, px + 0.5, py + 0.5)) yield (px, py)
    val count = rig.draw(tri, sampleMaskCfg = 0xF | one)
    val (e, _) = planes(tri)
    val in = centres(tri).toSet
    for (y <- 0 until Size; x <- 0 until Size) {
      val (hr, hg, hb) = rig.pixel(x, y)
      if (in((x, y))) {
        val ev = e.map(eval(_, x + 0.5, y + 0.5)); val q = ev.sum
        Predef.assert(math.abs(hr - ev(0) / q * 255) <= 2 && math.abs(hg - ev(1) / q * 255) <= 2 &&
                      hb == 0,
                      s"pixel ($x,$y) centre inside: ($hr,$hg,$hb)")
      } else Predef.assert((hr, hg, hb) == (0, 0, 0),
                           s"pixel ($x,$y) centre outside: ($hr,$hg,$hb)")
    }
    println(
        s"  one sample: $count pixels counted (expect ${in.size}), each wholly shaded or untouched")
    utest.assert(count == in.size && in.size > 8)
    // Depth at the centre: the steep triangle of perSampleDepth.
    val flat = Seq(at(0, 0, 1, z = 0.5), at(8, 0, 1, z = 0.5), at(0, 8, 1, z = 0.5),
                   at(8, 0, 1, z = 0.5), at(8, 8, 1, z = 0.5), at(0, 8, 1, z = 0.5))
    val z1 = 0.1 + 0.4 * 8 / 4.25
    val steep = Seq(at(0, 0, 1, z = 0.1), at(0, 8, 1, z = 0.1), at(8, 0, 1, z = z1))
    val front = rig.draw(flat ++ steep, depthCfg = 1 | (1 << 3), occ = (2, 3),
                         sampleMaskCfg = 0xF | one)
    // Its long edge x + y = 8 runs through pixel centres; it is a bottom-right
    // edge, so the tie rule leaves those out: strictly inside.
    val (es, _) = planes(steep)
    val expFront = centres(steep).count { case (px, py) =>
      es.forall(eval(_, px + 0.5, py + 0.5) > 0) && 0.1 + (z1 - 0.1) * (px + 0.5) / 8 < 0.5 }
    // Masks act on the one sample.
    val zero = ldU(24, 20)
    def withAlpha(a: Float) = {
      rig.rom(rig.fsConst + 8) = BigInt(java.lang.Float.floatToRawIntBits(a)) & 0xFFFFFFFFL
      rig.fs.init ++ Seq(zero, ldU(9, 22), FADD_S(24, 24, 9), BigInt(0)) }
    val staticOff = rig.draw(quad, topology = 1, sampleMaskCfg = 0xE | one)
    val staticOn  = rig.draw(quad, topology = 1, sampleMaskCfg = 0x1 | one)
    val a60 = rig.draw(quad, topology = 1, frag = withAlpha(0.6f), sampleMaskCfg = 0xF | 0x10 | one)
    val a40 = rig.draw(quad, topology = 1, frag = withAlpha(0.4f), sampleMaskCfg = 0xF | 0x10 | one)
    val smaskId = rig.fs.init ++ Seq(SMASK(rd = 19), BigInt(0))
    val smaskNot = rig.fs.init ++ Seq(SMASK(rd = 19), 
                                      ldU(18, 23), XOR(19, 19, 18), BigInt(0))
    rig.rom(rig.fsConst + 12) = BigInt(0x1)
    val id = rig.draw(quad, topology = 1, frag = smaskId, sampleMaskCfg = 0xF | 0x20 | one)
    val not = rig.draw(quad, topology = 1, frag = smaskNot, sampleMaskCfg = 0xF | 0x20 | one)
    println(s"  depth at the centre: $front (expect $expFront); " +
            s"static mask bit 0 off $staticOff, on $staticOn; " +
            s"alpha 0.6 $a60, 0.4 $a40; SMASK as mask $id, ~SMASK $not")
    utest.assert(front == expFront && staticOff == 0 && staticOn == 64 && a60 == 64 && a40 == 0 &&
                 id == 64 && not == 0)
  }

  /** Depth bias, o = m * slope + r * constant added to the triangle's depth.
    * Constant: against a full-precision clear depth half an r below the
    * triangle's 0.5, a bias of -1 passes LESS and -0.4 does not -- r = 2^-15
    * for D16, 2^-23 for D24, ulp(0.5) = 2^-24 for D32_SFLOAT. Slope: a ramp of 0.1 per
    * pixel over a flat 0.5 quad; slope factor -2.5 moves the crossing 2.5
    * pixels, sample for sample. */
  def depthBias(rig: DrawRig): Unit = {
    val quad = Seq(at(0, 0, 1, z = 0.5), at(8, 0, 1, z = 0.5), at(0, 8, 1, z = 0.5),
                   at(8, 0, 1, z = 0.5), at(8, 8, 1, z = 0.5), at(0, 8, 1, z = 0.5))
    val less = 1 | (1 << 3)
    def run(clear: Double, const: Double, fmt: Int) = rig.draw(quad, depthCfg = less, extra = Seq(
      BorgGpuRegs.depth_format_offset -> BigInt(fmt),
      BorgGpuRegs.clear_depth_offset -> rig.f32(clear),
      BorgGpuRegs.depth_bias_const_offset -> rig.f32(const)))
    val full = Size * Size * 4
    val formats = Seq(("D16_UNORM ", 0, -15), ("D24_UNORM ", 3, -23), ("D32_SFLOAT", 1, -24))
    val results = for ((name, fmt, e) <- formats) yield {
      val r = math.pow(2, e)
      val none = run(0.5, 0, fmt); val below = run(0.5 - r / 2, -1, fmt)
      val short = run(0.5 - r / 2, -0.4, fmt); val up = run(0.5, 1, fmt)
      println(f"  $name (r = $r%.3g): no bias $none, -1 $below, -0.4 $short, +1 $up")
      (none, below, short, up)
    }
    utest.assert(results.forall(_ == ((0, full, 0, 0))))
    val ramp = Seq(at(0, 0, 1, z = 0.1), at(8, 0, 1, z = 0.9), at(0, 8, 1, z = 0.1),
                   at(8, 0, 1, z = 0.9), at(8, 8, 1, z = 0.9), at(0, 8, 1, z = 0.1))
    def front(bias: Double) = (for (py <- 0 until Size; px <- 0 until Size; (ox, _) <- offsets
      if 0.1 + 0.1 * (px + 0.5 + ox) + bias < 0.5) yield 1).sum
    // Bias -0.25 takes the ramp's left end below 0: D16 clamps it to 0,
    // D32_SFLOAT keeps it, and both must still count it in front.
    val flat0 = rig.draw(quad ++ ramp, depthCfg = less, occ = (2, 4))
    val biased = for (d32 <- Seq(false, true)) yield
      rig.draw(quad ++ ramp, depthCfg = less, occ = (2, 4), extra = Seq(
        BorgGpuRegs.depth_format_offset -> BigInt(if (d32) 1 else 0),
        BorgGpuRegs.depth_bias_slope_offset -> rig.f32(-2.5)))
    println(s"  ramp in front of the flat quad: no bias $flat0 (expect ${front(0)}), " +
            s"slope -2.5: D16 ${biased(0)}, D32_SFLOAT ${biased(1)} (expect ${front(-0.25)})")
    utest.assert(flat0 == front(0) && biased.forall(_ == front(-0.25)) && front(-0.25) > flat0)
  }

  /** An sRGB RGBA8 attachment: the flusher encodes the shader's linear colour, the loader decodes
    * it again, and TLD reads the destination as linear FP16, so reading it and writing it back
    * stores the same bytes. Edge pixels resolve in linear. */
  def srgbAttachment(rig: DrawRig): Unit = {
    import Instructions._
    import Opcodes._
    import Instructions.{DDX, DDY, FATTR, SOUT, TLD}
    val tri = Seq(at(0.25, 0.25, 1.0), at(8, 0.5, 4.0), at(0.5, 8, 2.0))
    val in = (for (py <- 0 until Size; px <- 0 until Size if inside(tri, px + 0.5, py + 0.5))
              yield (px, py)).toSet
    def u(k: Int, v: Float): Unit = rig.rom(rig.fsConst + 4 * k) =
      BigInt(java.lang.Float.floatToRawIntBits(v)) & 0xFFFFFFFFL
    val g = java.lang.Float.float16ToFloat(SrgbCodec.decodeTable(128).toShort)
    u(1, 0.5f); u(2, g); u(3, 1.0f)
    val write = rig.fs.init ++ Seq(ldU(9, 20),
      ldU(26, 21), FADD_S(26, 9, 26), ldU(27, 22), FADD_S(27, 9, 27),
      ldU(28, 23), FADD_S(28, 9, 28), ldU(24, 23), FADD_S(24, 9, 24), BigInt(0))
    val copy = Seq(TLD(rd = 20), FCVT_S_H(26, 20), Opcodes.SRLI(rd = 21, rs1 = 20, shamtw = 16),
      FCVT_S_H(27, 21), TLD(rd = 22, word = 1), FCVT_S_H(28, 22),
      Opcodes.SRLI(rd = 23, rs1 = 22, shamtw = 16), FCVT_S_H(24, 23), BigInt(0))
    val cfg = Seq(BorgGpuRegs.flush_format_offset -> BigInt(FlushFormat.RGBA8 | 16))
    val c1 = rig.draw(tri, frag = write, extra = cfg)
    val first = in.toSeq.map { case (x, y) => rig.pixel(x, y) }.distinct
    val c2 = rig.draw(tri, frag = copy, keep = true,
                      extra = cfg :+ (BorgGpuRegs.tile_load_offset -> BigInt(1)))
    val second = in.toSeq.map { case (x, y) => rig.pixel(x, y) }.distinct
    // Edge pixels resolve k of 4 samples against the black clear, averaged in linear.
    def enc(l: Double) = math.round(
        (if (l <= 0.0031308) 12.92 * l else 1.055 * math.pow(l, 1 / 2.4) - 0.055) * 255).toInt
    val resolved = (1 to 4).map(k => (enc(0.5 * k / 4), enc(g * k / 4.0), enc(k / 4.0))).toSet
    println(s"  sRGB RGBA8: $c1 pixels stored as $first " +
            s"(expect (188,128,255) and edge resolves); loaded, TLD, stored: $second")
    utest.assert(first.contains((188, 128, 255)) && first.forall(resolved) &&
                 second == first && c2 == c1)
  }

  /** RAW colour formats: the fragment shader's r26 as raw bytes (1, 2 or 4
    * per pixel), loaded back, read in the shader with TLD and written again
    * -- the path every format the compiler packs takes. Single-sample, so
    * nothing is resolved. Then R32_SFLOAT blending done in the shader: two
    * overlapping triangles each add 0.375 to the destination, in FP32. */
  def rawFormats(rig: DrawRig): Unit = {
    import Instructions._
    import Opcodes._
    import Instructions.{DDX, DDY, FATTR, SOUT, TLD}
    val one = 0x40
    val tri = Seq(at(0.25, 0.25, 1.0), at(8, 0.5, 4.0), at(0.5, 8, 2.0))
    val in = (for (py <- 0 until Size; px <- 0 until Size if inside(tri, px + 0.5, py + 0.5))
              yield (px, py)).toSet
    def u(k: Int, v: BigInt): Unit = rig.rom(rig.fsConst + 4 * k) = v
    def f32(f: Float) = BigInt(java.lang.Float.floatToRawIntBits(f)) & 0xFFFFFFFFL
    // u21 = word 0, u22 = 1, u23 = word 1, u24 = 2.
    u(1, BigInt(0xA1B2C3D4L)); u(2, BigInt(1)); u(3, BigInt(0x11223344L)); u(4, BigInt(2))
    val store = Seq(ldU(26, 21),
                    ldU(27, 23), BigInt(0))
    val addOne = Seq(TLD(rd = 20), ldU(26, 22),
                     ADD(26, 20, 26), TLD(rd = 21, word = 1), 
                     ldU(27, 24), ADD(27, 21, 27), BigInt(0))
    val bytes = Map(FlushFormat.RAW32 -> 4, FlushFormat.RAW16 -> 2, FlushFormat.RAW8 -> 1,
                    FlushFormat.RAW64 -> 8)
    def bytesAt(fmt: Int, x: Int, y: Int): BigInt = {
      val n = bytes(fmt)
      val a = rig.fbBase + 16 * n * ((y / 4) * rig.pitch + x / 4) + n * ((y % 4) * 4 + x % 4)
      (0 until n).map { i =>
        val h = rig.half.getOrElse((a + i) & ~1, -1)
        BigInt(if (((a + i) & 1) == 1) (h >> 8) & 0xFF else h & 0xFF) << (8 * i)
      }.sum
    }
    val w1Clear = BigInt(0x0BADF00DL)
    // byte 3 of the clear word
    val clear = Seq(BorgGpuRegs.plane_clear_offset -> BigInt(0x5A << 8),
                    BorgGpuRegs.att_clear_ext0_offset -> w1Clear)              // word 1 (RAW64)
    val stored = (BigInt(0x11223344L) << 32) | 0xA1B2C3D4L
    val added  = (BigInt(0x11223346L) << 32) | 0xA1B2C3D5L
    val cleared = (w1Clear << 32) | 0x5A000000L
    for (fmt <- Seq(FlushFormat.RAW32, FlushFormat.RAW16, FlushFormat.RAW8, FlushFormat.RAW64)) {
      val mask = (BigInt(1) << (8 * bytes(fmt))) - 1
      val cfg = Seq(BorgGpuRegs.flush_format_offset -> BigInt(fmt)) ++ clear
      val c1 = rig.draw(tri, frag = store, sampleMaskCfg = 0xF | one, extra = cfg)
      for (y <- 0 until Size; x <- 0 until Size)
        Predef.assert(bytesAt(fmt, x, y) == ((if (in((x, y))) stored else cleared) & mask),
                      f"format $fmt pixel ($x,$y): 0x${bytesAt(fmt, x, y)}%x")
      // TILE_LOAD.keep (bit 3) on RAW32: the same result, the empty tiles not touched.
      val c2 = rig.draw(tri, frag = addOne, sampleMaskCfg = 0xF | one, keep = true,
                        extra = cfg :+ (BorgGpuRegs.tile_load_offset ->
                                        BigInt(if (fmt == FlushFormat.RAW32) 9 else 1)))
      // Word 0 + 1 in whatever bytes the format keeps; RAW64's word 1 + 2.
      val exp1 = if (fmt == FlushFormat.RAW64) added else ((stored & mask) + 1) & mask
      for (y <- 0 until Size; x <- 0 until Size)
        Predef.assert(bytesAt(fmt, x, y) == (if (in((x, y))) exp1 else cleared & mask),
                      f"format $fmt loaded pixel ($x,$y): 0x${bytesAt(fmt, x, y)}%x")
      println(f"  format $fmt: $c1 pixels stored as 0x${stored & mask}%x, loaded, " +
              f"TLD + 1 -> 0x$exp1%x; ${Size * Size - in.size} untouched")
      utest.assert(c1 == in.size && c2 == in.size)
    }
    // R32_SFLOAT, blend ONE/ONE in the shader: dst + 0.375, twice.
    u(2, f32(0.375f))
    val blend = Seq(TLD(rd = 20), ldU(26, 22), FADD_S(26, 20, 26), BigInt(0))
    rig.draw(tri ++ tri, frag = blend, sampleMaskCfg = 0xF | one, extra = Seq(
      BorgGpuRegs.flush_format_offset -> BigInt(FlushFormat.RAW32),
      BorgGpuRegs.plane_clear_offset -> BigInt(0)))
    for (y <- 0 until Size; x <- 0 until Size) {
      val f = java.lang.Float.intBitsToFloat(bytesAt(FlushFormat.RAW32, x, y).toInt)
      Predef.assert(f == (if (in((x, y))) 0.75f else 0f), s"R32_SFLOAT pixel ($x,$y): $f")
    }
    println("  R32_SFLOAT: 0 + 0.375 + 0.375 = 0.75 exactly on every covered " +
            "pixel, blended in the shader")
    // R32G32_SFLOAT, a blend that needs the whole pixel: x' = 0.5 + x*y,
    // y' = y + 1, from (0, 2) twice -> (0.5, 3) -> (2, 4).
    u(2, f32(0.5f)); u(3, f32(1.0f))
    val blend64 = Seq(TLD(rd = 20), TLD(rd = 21, word = 1), FMUL_S(18, 20, 21),
                      ldU(26, 22), FADD_S(26, 18, 26), ldU(27, 23), FADD_S(27, 21, 27), BigInt(0))
    rig.draw(tri ++ tri, frag = blend64, sampleMaskCfg = 0xF | one, extra = Seq(
      BorgGpuRegs.flush_format_offset -> BigInt(FlushFormat.RAW64),
      BorgGpuRegs.plane_clear_offset -> BigInt(0),
      BorgGpuRegs.att_clear_ext0_offset -> f32(2.0f)))
    for (y <- 0 until Size; x <- 0 until Size) {
      val v = bytesAt(FlushFormat.RAW64, x, y)
      val (fx, fy) = (java.lang.Float.intBitsToFloat((v & 0xFFFFFFFFL).toInt),
                      java.lang.Float.intBitsToFloat((v >> 32).toInt))
      Predef.assert((fx, fy) == (if (in((x, y))) (2f, 4f) else (0f, 2f)),
                    s"R32G32_SFLOAT pixel ($x,$y): ($fx, $fy)")
    }
    println("  R32G32_SFLOAT: (0, 2) -> x + x*y ... -> (2, 4) exactly: " +
            "both words of the pixel resident")
    // RAW128: two slices, CSR attachment = 4 * slice. u21, u23 = words 0, 1 and
    // u24, u25 = words 2, 3; u26 = 2 (the slice's shift).
    u(3, BigInt(0x11223344L)); u(4, BigInt(0x55667788L)); u(5, BigInt(0x99AABBCCL)); u(6, BigInt(2))
    def pick(dst: Int, lo: Int, hi: Int) = Seq(
      ldU(dst, lo),
      ldU(19, hi),
      XOR(19, dst, 19), AND(19, 19, 20), XOR(dst, dst, 19))
    val store128 = Seq(Opcodes.CSRRS(20, 0, Csr.Attachment), 
                       ldU(18, 26), SRL(20, 20, 18),
                       XOR(18, 0, 0), SUB(20, 18, 20)) ++
                   pick(26, 21, 24) ++ pick(27, 23, 25) :+ BigInt(0)
    val w23Clear = Seq(BorgGpuRegs.att_clear_w2_0_offset -> BigInt(0x0C0FFEE0L),
                       BorgGpuRegs.att_clear_w3_0_offset -> BigInt(0x0FACADE0L))
    def at128(x: Int, y: Int): BigInt = {
      val t = rig.fbBase + 256 * ((y / 4) * rig.pitch + x / 4) + 8 * ((y % 4) * 4 + x % 4)
      def w(a: Int) = BigInt(rig.half.getOrElse(a, -1) & 0xFFFF) |
        (BigInt(rig.half.getOrElse(a + 2, -1) & 0xFFFF) << 16)
      w(t) | (w(t + 4) << 32) | (w(t + 128) << 64) | (w(t + 132) << 96)
    }
    val words128 = Seq(BigInt(0xA1B2C3D4L), BigInt(0x11223344L), BigInt(0x55667788L),
                       BigInt(0x99AABBCCL))
    def join(ws: Seq[BigInt]) = ws.zipWithIndex.map { case (v, i) => v << (32 * i) }.sum
    val cfg128 = Seq(BorgGpuRegs.flush_format_offset -> BigInt(FlushFormat.RAW128)) ++
      clear ++ w23Clear
    val c128 = rig.draw(tri, frag = store128, sampleMaskCfg = 0xF | one, extra = cfg128)
    val clear128 = join(Seq(BigInt(0x5A000000L), w1Clear, BigInt(0x0C0FFEE0L), BigInt(0x0FACADE0L)))
    for (y <- 0 until Size; x <- 0 until Size)
      Predef.assert(at128(x, y) == (if (in((x, y))) join(words128) else clear128),
                    f"RAW128 pixel ($x,$y): 0x${at128(x, y)}%x")
    u(2, BigInt(1)); u(4, BigInt(2))                                   // addOne's u22, u24
    rig.draw(tri, frag = addOne, sampleMaskCfg = 0xF | one, keep = true,
             extra = cfg128 :+ (BorgGpuRegs.tile_load_offset -> BigInt(1)))
    val added128 = join(words128.zip(Seq(1, 2, 1, 2)).map { case (v, d) => v + d })
    for (y <- 0 until Size; x <- 0 until Size)
      Predef.assert(at128(x, y) == (if (in((x, y))) added128 else clear128),
                    f"RAW128 loaded pixel ($x,$y): 0x${at128(x, y)}%x")
    println(f"  RAW128: $c128 pixels in two slices (0x${join(words128)}%x), cleared per slice, " +
            "loaded, TLD + 1/2 per word")
    // 4x, stored per sample (ATTACH_MS): each sample's own tile region holds
    // the word where that sample is covered and the clear value elsewhere.
    u(1, BigInt(0xA1B2C3D4L)); u(3, BigInt(0x11223344L))
    // no sample on an edge
    val triMs = Seq(at(0.3, 0.2, 1.0), at(7.9, 0.45, 4.0), at(0.35, 7.7, 2.0))
    rig.draw(triMs, frag = store,
             extra = Seq(BorgGpuRegs.flush_format_offset -> BigInt(FlushFormat.RAW64),
      BorgGpuRegs.attach_ms_offset -> BigInt(1)) ++ clear)
    var hits = 0
    for (y <- 0 until Size; x <- 0 until Size; ((ox, oy), smp) <- offsets.zipWithIndex) {
      val a = rig.fbBase + 128 * (4 * ((y / 4) * rig.pitch + x / 4) + smp) +
        8 * ((y % 4) * 4 + x % 4)
      val v = (0 until 8).map { i => val h = rig.half.getOrElse((a + i) & ~1, -1)
        BigInt(if (((a + i) & 1) == 1) (h >> 8) & 0xFF else h & 0xFF) << (8 * i) }.sum
      val cov = inside(triMs, x + 0.5 + ox, y + 0.5 + oy)
      if (cov) hits += 1
      Predef.assert(v == (if (cov) stored else cleared),
                    f"4x RAW64 pixel ($x,$y) sample $smp: 0x$v%x")
    }
    println(s"  4x RAW64 per sample: $hits covered samples hold the word, the rest the clear value")
  }

  /** D16 invariance at 4x: depth stored per sample, reloaded, and the same
    * triangle drawn again with EQUAL passes at every covered sample -- the
    * fragment depth is rounded to D16 before the test, as the stored one is. */
  def depthInvariance(rig: DrawRig): Unit = {
    val tri = Seq(at(0.3, 0.2, 1.0, z = 0.1), at(7.9, 0.45, 2.0, z = 0.8),
                  at(0.35, 7.7, 1.5, z = 0.37))
    val zb = BigInt(0x30000)
    val store = Seq(BorgGpuRegs.flush_zb_base_offset -> zb,
                    BorgGpuRegs.attach_ms_offset -> BigInt(1))
    val first = rig.draw(tri, depthCfg = 1 | (1 << 3), extra = store)  // LESS, write
    val again = rig.draw(tri, depthCfg = 2, keep = true,  // EQUAL, no write
                         // load depth
                         extra = store :+ (BorgGpuRegs.tile_load_offset -> BigInt(2)))
    val exp = samplesCovered(tri)
    println(s"  4x D16: $first samples stored (expect $exp), " +
            s"$again pass EQUAL after the reload (expect $exp)")
    utest.assert(first == exp && again == exp)
  }

  /** A primitive exactly on the far plane (z = w, the skybox) is inside the
    * clip volume and loses no sample -- with w = 1 and with a different w
    * at each corner, at 4x and at one sample. */
  def farPlane(rig: DrawRig): Unit = {
    for ((ws, name) <- Seq((Seq(1.0, 1.0, 1.0, 1.0), "w = 1"),
                           (Seq(1.0, 2.5, 0.7, 1.9), "w varies"))) {
      val q = Seq(at(8, 0, ws(0), z = 1.0), at(0, 0, ws(1), z = 1.0), at(8, 8, ws(2), z = 1.0),
                  at(0, 8, ws(3), z = 1.0))
      val tris = Seq(q(0), q(1), q(2), q(2), q(1), q(3))
      val four = rig.draw(tris)
      val one = rig.draw(tris, sampleMaskCfg = 0xF | 0x40)
      val z0 = rig.draw(tris.map(v => v.copy(z = 0.0)))                        // and the near plane
      println(s"  z = w, $name: $four of ${Size * Size * 4} samples at 4x, " +
              s"$one of ${Size * Size} pixels at 1x; z = 0: $z0")
      utest.assert(four == Size * Size * 4 && one == Size * Size && z0 == Size * Size * 4)
    }
  }

  /** A NaN or infinite position covers nothing, whatever its
    * sign, and leaves the other triangles. */
  def nonFinite(rig: DrawRig): Unit = {
    val good = Seq(at(8, 0, 1), at(0, 0, 1), at(8, 8, 1))
    val whole = rig.draw(good, sampleMaskCfg = 0xF | 0x40)
    for (bad <- Seq(Double.NaN, -Double.NaN, Double.PositiveInfinity); c <- Seq("x", "w")) {
      val v = if (c == "x") at(bad, 4, 1) else at(4, 4, bad)
      val n = rig.draw(Seq(at(0, 8, 1), v, at(8, 8, 1)) ++ good, sampleMaskCfg = 0xF | 0x40)
      println(s"  $c = $bad: $n pixels, the good triangle alone $whole")
      utest.assert(n == whole)
    }
  }

  /** Flat shading takes the provoking vertex, corner 0: v_p for strip
    * primitive p, odd ones included (Vulkan's {v_p, v_p+2, v_p+1}). */
  def flatStrip(rig: DrawRig): Unit = {
    import Instructions._
    import Opcodes._
    import Instructions.{DDX, DDY, FATTR, SOUT, TLD}
    val q = Seq(at(8, 0, 1, r = 0.2), at(0, 0, 1, r = 0.6), at(8, 8, 1, r = 0.4),
                at(0, 8, 1, r = 0.8))
    val flat = Seq(FATTR(rd = 10, index = 0), XOR(26, 0, 0), OR(26, 26, 10),
                   XOR(27, 0, 0), XOR(28, 0, 0), BigInt(0))
    val tris = Seq(Seq(q(0), q(1), q(2)), Seq(q(1), q(3), q(2)))  // the strip's primitives
    for (indexed <- Seq(false, true)) {
      rig.draw(q, topology = 1, frag = flat, sampleMaskCfg = 0xF | 0x40,
               indices = if (indexed) Seq(0, 1, 2, 3) else Nil)
      var checked = 0
      for (y <- 0 until Size; x <- 0 until Size; (t, p) <- tris.zipWithIndex) {
        val (e, _) = planes(t)
        if (e.forall(eval(_, x + 0.5, y + 0.5) > 1e-9)) {                        // strictly inside
          val want = math.round(q(p).r * 255).toInt
          Predef.assert(math.abs(rig.pixel(x, y)._1 - want) <= 1,
            s"indexed $indexed pixel ($x,$y) of primitive $p: " +
            s"red ${rig.pixel(x, y)._1}, provoking $want")
          checked += 1
        }
      }
      println(s"  strip${if (indexed) ", indexed" else ""}: $checked pixels, " +
              "each primitive flat in its provoking vertex's colour")
      utest.assert(checked > 40)
    }
  }

  /** A copy list written just before SEQ_TRIGGER runs before the pass, one written while the
    * pass renders runs after it. */
  def copiesAroundPasses(rig: DrawRig): Unit = {
    rig.draw(Seq(at(0.25, 0.25, 1.0, r = 1), at(8, 0.5, 4.0, g = 1), at(0.5, 8, 2.0)))
    val list = 0xD000; val buf = 0xC000; val tileRow = 64 * rig.pitch
    def copy(a: Int, w: Seq[Long]): Unit =
      for ((v, i) <- (w ++ Seq.fill(16 - w.size)(0L) :+ 0L).zipWithIndex) rig.rom(a + 4 * i) = v
    // RGBA8 (10, 20, 30, 255) into every texel of the tiled framebuffer.
    copy(list, Seq((1L << 31) | 32 | 16 | 2, (8L << 16) | 8, 1, 0, 0, 0, rig.fbBase, tileRow, 0,
      0xFF1E140AL))
    val tri = Seq(at(0, 0, 1, r = 1, g = 1), at(4, 0, 1, r = 1, g = 1), at(0, 4, 1, r = 1, g = 1))
    rig.draw(tri, keep = true, sampleMaskCfg = 0x4F,
      extra = Seq(BorgGpuRegs.tile_load_offset -> BigInt(1), BorgGpuRegs.copy_list_offset -> list))
    Predef.assert(rig.pixel(0, 0) == ((255, 255, 0)), s"pixel (0,0): ${rig.pixel(0, 0)}")
    for (y <- 0 until Size; x <- 0 until Size if x + y >= 5)
      Predef.assert(rig.pixel(x, y) == ((10, 20, 30)), s"pixel ($x,$y): ${rig.pixel(x, y)}")
    // The framebuffer into a linear buffer, 8 texels a row.
    copy(list, Seq((1L << 31) | 8 | 2, (8L << 16) | 8, 1, rig.fbBase, tileRow, 0, buf, 32, 0))
    rig.draw(Seq(at(8, 8, 1, g = 1), at(4, 8, 1, g = 1), at(8, 4, 1, g = 1)), keep = true,
      sampleMaskCfg = 0x4F, extra = Seq(BorgGpuRegs.tile_load_offset -> BigInt(1)),
      after = Seq(BorgGpuRegs.copy_list_offset -> BigInt(list)))
    Predef.assert(rig.pixel(7, 7) == ((0, 255, 0)), s"pixel (7,7): ${rig.pixel(7, 7)}")
    for (y <- 0 until Size; x <- 0 until Size) {
      val a = buf + 32 * y + 4 * x
      val got = (rig.half.getOrElse(a, -1) & 0xFF, (rig.half.getOrElse(a, -1) >> 8) & 0xFF,
        rig.half.getOrElse(a + 2, -1) & 0xFF)
      Predef.assert(got == rig.pixel(x, y), s"copy of ($x,$y): $got, pixel ${rig.pixel(x, y)}")
    }
    println("  copies ran before and after the passes they were written around")
  }

  val tests = Tests {
    utest.test("copies_are_ordered_with_passes") {
      run("copies around passes", suiteCfg)(copiesAroundPasses)
    }
    utest.test("several_colour_attachments") {
      run("colour attachments", suiteCfg)(attachments)
    }
    utest.test("render_windows_and_non_square_framebuffers") {
      run("render windows", suiteCfg)(windows)
    }
    utest.test("the_box_cache_skips_triangles_outside_the_window") {
      run("box cache", suiteCfg)(boxCache)
    }
    utest.test("box_slices_fill_the_cache_without_binning") {
      run("box slices", suiteCfg)(boxSlices)
    }
    utest.test("depth_is_tested_per_sample") {
      run("per-sample depth", suiteCfg)(perSampleDepth)
    }
    utest.test("sample_mask_alpha_to_coverage_and_smask") {
      run("sample masks", suiteCfg)(masks)
    }
    utest.test("shared_edges_are_covered_exactly_once") {
      run("watertight shared edges", suiteCfg)(watertight)
    }
    utest.test("varyings_are_perspective_correct") {
      run("perspective-correct varyings", suiteCfg)(perspective)
    }
    utest.test("near_plane_and_corners_behind_the_eye_clip_without_clipping") {
      run("near plane, w <= 0", suiteCfg)(nearPlane)
    }
    utest.test("single_sample_rasterization") {
      run("one sample", suiteCfg)(singleSample)
    }
    utest.test("depth_bias_constant_and_slope") {
      run("depth bias", suiteCfg)(depthBias)
    }
    utest.test("far_and_near_plane_primitives_are_inside") {
      run("far plane", suiteCfg)(farPlane)
    }
    utest.test("flat_shading_uses_the_provoking_vertex") {
      run("flat strip", suiteCfg)(flatStrip)
    }
    utest.test("non_finite_positions_cover_nothing") {
      run("non-finite", suiteCfg)(nonFinite)
    }
    utest.test("an_empty_render_list_clears_every_tile") {
      run("empty list", suiteCfg)(emptyListClears)
    }
    utest.test("render_list_of_draws_with_two_states") {
      run("render list", suiteCfg)(renderList)
    }
    utest.test("a_full_bin_renders_in_parts") {
      run("partial render", suiteCfg)(partialRender)
    }
    utest.test("a_render_list_renders_in_parts") {
      run("render list in parts", suiteCfg)(renderListParts)
    }
    utest.test("render_list_states_with_one_fragment_shader") {
      run("render list, one shader", suiteCfg)(renderListOneShader)
    }
    utest.test("strips_fans_indices_restart_and_instances") {
      run("topologies", suiteCfg)(topologies)
    }
    utest.test("branches_of_quads_in_flight_keep_their_offsets") {
      run("branches per slot", suiteCfg)(branchesPerSlot)
    }
    utest.test("vertex_bound_draw_cycles") {
      run("vertex-bound draw", suiteCfg)(vertexBound)
    }
    utest.test("setup_stores_once_and_vertex_loads_hit_the_cache") {
      run("record and vertex traffic", suiteCfg)(recordAndVertexTraffic)
    }
  }
}

/** The scenes that need, or are worth repeating on, a 2x2 quad build (the
  * vertex shader shades three corners at once). A suite per configuration:
  * mill runs the suites side by side, and each builds its simulator once. */
object BorgDrawQuadTests extends TestSuite {
  import BorgDrawTests._
  val tests = Tests {
    utest.test("render_to_texture_and_sample_it") {
      run("render to texture, 4 lanes", quadCfg)(renderToTexture)
    }
    utest.test("raw_colour_formats_and_tld") {
      run("RAW colour formats, 4 lanes", quadCfg)(rawFormats)
    }
    utest.test("srgb_attachment_in_the_tile_path") {
      run("sRGB attachment, 4 lanes", quadCfg)(srgbAttachment(_))
    }
    utest.test("fragment_outputs_through_csrs") {
      run("CSR outputs, 4 lanes", quadCfg)(csrOutputs)
    }
    utest.test("d16_depth_is_invariant_across_store_and_reload") {
      run("D16 invariance, 4 lanes", quadCfg)(depthInvariance)
    }
    utest.test("render_list_of_draws_with_two_states") {
      run("render list, 4 lanes", quadCfg)(renderList)
    }
    utest.test("simt_corners_one_per_lane") {
      run("4 lanes, 4 lanes", quadCfg){ rig => perspective(rig); nearPlane(rig); topologies(rig) }
    }
  }
}

/** Draw contexts against one context (docs/07_tbr.md): two simulators per test. */
object BorgDrawContextTests extends TestSuite {
  import BorgDrawTests._
  val tests = Tests {
    utest.test("interleaved_draws_switch_without_a_drain") { contextsMatchOne(msaa = false) }
    utest.test("interleaved_draws_switch_without_a_drain_at_msaa") { contextsMatchOne(msaa = true) }
  }
}

/** The Wafer sizing: one uniform page. */
object BorgDrawWaferTests extends TestSuite {
  import BorgDrawTests._
  val tests = Tests {
    utest.test("single_sample_rasterization") {
      run("one sample, Wafer sizing", waferCfg)(singleSample)
    }
    utest.test("raw_colour_formats_and_tld") {
      run("RAW colour formats, Wafer sizing", waferCfg)(rawFormats)
    }
    utest.test("srgb_attachment_in_the_tile_path") {
      run("sRGB attachment, Wafer sizing", waferCfg)(srgbAttachment(_))
    }
    utest.test("d16_depth_is_invariant_across_store_and_reload") {
      run("D16 invariance, Wafer sizing", waferCfg)(depthInvariance)
    }
    utest.test("far_and_near_plane_primitives_are_inside") {
      run("far plane, Wafer sizing", waferCfg)(farPlane)
    }
    utest.test("render_list_of_draws_with_two_states") {
      run("render list, Wafer sizing", waferCfg)(renderList)
    }
    utest.test("wafer_sizing") {
      run("Wafer sizing, Wafer sizing", waferCfg){
        rig => perspective(rig); nearPlane(rig); topologies(rig) }
    }
  }
}
