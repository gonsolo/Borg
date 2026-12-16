// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package borg

/** Build-time configuration for the Borg GPU: sizes, plus the features the
  * 1x1 slot leaves out to fit.
  *
  * @param coordWidth           Pixel coordinate bits: framebuffer up to 2^coordWidth.
  * @param maxBinTiles          4x4-pixel tiles the binner tracks: 1024 = 128x128, 4096 = 256x256.
  * @param maxInstructions      Shader I-cache words; programs run from memory through it.
  * @param maxUniforms          Uniform words, 32 per page; pass 2's setup cache keeps a triangle
  *                             per page.
  * @param samples              1 or 4 (Vulkan requires 4x MSAA).
  * @param hasDepthFlush        Tile depth written to memory: the only way a depth image exists.
  * @param hasBlend             Colour blending, RAW formats and the tile's extension plane.
  * @param hasStencil           Stencil plane and test.
  * @param hasCompute           Compute dispatch and its invocation IDs in r30/r31.
  * @param quadSlots            Quads the core keeps in flight (docs/B9_pipeline.md, step 2).
  * @param drawContexts         Draw states quads may carry in pass 2, each with its constants in a
  *                             uniform page (docs/07_tbr.md), so at most one per page.
  * @param fattrCacheLog2       FATTR's varying cache, 2^n components.
  * @param loadCacheLog2        The load cache, 2^n lines of 4 words.
  * @param texCacheLog2         The sampler's texel cache, 2^n lines of 4 words in two ways.
  * @param fmaStages            The FMA's pipeline stages, 3 or 4 (docs/B9_pipeline.md).
  * @param hasRasterUnit        RAST in hardware; without it the draw raster program computes the
  *                             planes on the core and the tile test has an FMA of its own.
  * @param hasMemCaches         The load and varying caches; without, every access goes to memory.
  * @param hasCopyEngine        The copy engine (docs/B16_copy_engine.md).
  * @param hasCommandProcessor  The command ring (docs/B17_command_processor.md).
  * @param miniSampler          [[MiniSampler]] in place of [[BorgSampler]]: enough for cube.c.
  * @param laneSerial           One datapath for the quad's lanes ([[SharedLaneDatapath]]): a word
  *                             issues every 4 cycles and the pipeline is 5 stages longer.
  * @param memCapture           Each unit takes memory answers from its own register, a cycle late.
  * The fixed-function features are gated at run time by their enable bits too,
  * so a build with them behaves like one without until the driver turns them on.
  */
case class BorgConfig(
    coordWidth: Int = 9,
    maxBinTiles: Int = 4096,
    maxInstructions: Int = 512,
    maxUniforms: Int = 256,
    samples: Int = 4,
    hasDepthFlush: Boolean = true,
    hasBlend: Boolean = true,
    hasStencil: Boolean = true,
    hasCompute: Boolean = true,
    quadSlots: Int = 4,
    drawContexts: Int = 4,
    fattrCacheLog2: Int = 7,
    loadCacheLog2: Int = 6,
    texCacheLog2: Int = 4,
    fmaStages: Int = 4,
    hasRasterUnit: Boolean = true,
    hasMemCaches: Boolean = true,
    hasCopyEngine: Boolean = true,
    hasCommandProcessor: Boolean = true,
    miniSampler: Boolean = false,
    laneSerial: Boolean = false,
    memCapture: Boolean = false
) {
  require(fmaStages == 3 || fmaStages == 4, s"fmaStages must be 3 or 4, got $fmaStages")
  require(samples == 1 || samples == 4, s"samples must be 1 or 4, got $samples")
  require(Integer.bitCount(quadSlots) == 1, s"quadSlots must be a power of two, got $quadSlots")
  require(maxUniforms >= 32 && Integer.bitCount(maxUniforms) == 1,
          s"maxUniforms must be 32 times a power of two, got $maxUniforms")
  def uniformPages: Int = maxUniforms / 32
  require(Integer.bitCount(drawContexts) == 1, s"drawContexts must be a power of two")
  require(texCacheLog2 >= 2, s"texCacheLog2 must be at least 2, got $texCacheLog2")
  def contexts: Int = math.min(drawContexts, uniformPages)
  def ctxBits: Int = math.max(1, chisel3.util.log2Ceil(contexts))
  def pageBits: Int = math.max(1, chisel3.util.log2Ceil(uniformPages))
  def unifAddrBits: Int = 5 + pageBits
  def slotBits: Int = chisel3.util.log2Ceil(quadSlots)
  // Tiles in the tile buffer: with several quad slots the next tile renders while the last drains.
  def tileBanks: Int = if (quadSlots > 1) 2 else 1
  def fifoDepth: Int = 2
  def texDescCacheLog2: Int = 2
  def maxTrianglesPerTile: Int = 256    // at least SEQ_MAX_TRI in hardware/rdl/layout.txt
  // The three edges and Zn; the far plane's sample deltas are Zn's, negated.
  def coveragePlanesStored: Int = 4
  def tileDepthBits: Int = 32           // holds every D16/D24 value and D32_SFLOAT exactly
  def pcBits: Int = 14                  // branches reach their 1024-word page, JAL anywhere
  // The largest power of two within IMEM; lines at and above it are never replaced.
  def icacheLinesLog2: Int = chisel3.util.log2Floor(maxInstructions)
  // Line state in a RAM instead of flops once flops would cost more than a RAM.
  def icacheMetaInRam: Boolean = maxInstructions > 128
  def fp: FloatConfig = FloatConfig.FP32 // Vulkan's minimum
  def totalBits: Int = fp.totalBits
  def fragLanes: Int = 4                // a 2x2 quad: DDX/DDY need it
  def exp: Int = fp.exp
  def sig: Int = fp.sig

  // Pipeline stages (BorgCore's "Pipeline" doc), counted down to write-back at 1.
  // All three operands valid; BorgCore also starts TEX/TEXA, LOAD/STORE and branches here.
  def cOperands: Int = fmaStages + 1 + (if (laneSerial) fragLanes + 1 else 0)
  def cHoldC: Int = cOperands + 1       // issue: rs1, rs2 and rs3 read
  def cBusyLoad: Int = cHoldC
  def busyCounterWidth: Int = chisel3.util.log2Ceil(cBusyLoad + 1)
}

object BorgConfig {
  // What Vulkan 1.0 needs: the simulators, and the base of every other config.
  val Nexys = BorgConfig()

  // The ASIC (BorgOnlyTop, QspiSocTop too): Nexys sized down; cube.frag is 59 words.
  val Wafer = Nexys.copy(
    coordWidth       = 7,
    maxBinTiles      = 16,
    maxInstructions  = 64,
    maxUniforms      = 32,
    quadSlots        = 1,   // its register files are flops
    fmaStages        = 3,   // 8 MHz needs no fourth
    fattrCacheLog2   = 5,
    loadCacheLog2    = 4,
    // What cube.c needs, so the GPU fits the 1x1 slot: no Vulkan conformance.
    samples = 1, hasBlend = false, hasStencil = false, hasCompute = false, hasDepthFlush = false,
    hasRasterUnit = false, hasMemCaches = false, hasCopyEngine = false,
    hasCommandProcessor = false, miniSampler = true, laneSerial = true,
    memCapture = true
  )

  // Unit tests: the tile dirty bits dominate elaboration time.
  val Test = Nexys.copy(maxBinTiles = 64)
}
