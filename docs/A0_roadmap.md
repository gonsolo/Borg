# Borg GPU — Development Roadmap

> This roadmap is kept as a log of how the project got here; many of its phases
> predate the FP32 datapath, the draw front end, the texture unit and the Vulkan
> driver. For the current state see the [introduction](00_introduction.md) and the
> [conformance status](conformance/STATUS.md).

## Phase 1: Foundation & First Silicon

Target: March 2026 — TTIHP26a shuttle

- [x] Borg FP16 shader processor (ADD, MUL, FMA, FNEG, FSTEP)
- [x] RV32I CPU (Chisel rewrite) — original TinyQV-derived core, **since replaced by the Hutt core**
- [x] Triangle rendering pipeline (vertex/rasterize/fragment)
- [x] SPIR-B runtime shader loading
- [x] Per-vertex color interpolation
- [x] Dynamic framebuffer resolution
- [x] Z-buffer (firmware, per-pixel depth testing)
- [x] Texture mapping (firmware, UV interpolation + DRAM sampling)
- [x] FPGA validation on pico-ice
- [x] GDS submission (4×2 tiles, IHP SG13G2) — [TinyTapeout
  (tt06)](https://app.tinytapeout.com/projects/3645)
- [x] 32-bit RISC-V instructions & 32-entry register file

## Phase 2: GPU Autonomy & Fidelity ✅ (largely complete)

Target: **~June 2026** — move the rendering inner loop from firmware into
hardware, step by step. Each step produces a measurable speed-up, can be
tested against the existing `triangle.py` golden image, and fits on iCE40.

### Current Architecture

The CPU drives every pixel: ~7–9 `borg_run()` MMIO round-trips per pixel
(3 edge tests + 3–6 fragment channels). Dominated by MMIO overhead, not
compute.

### DRAM Access by Step

| Step | CPU → DRAM | GPU → DRAM | Contention |
| ---- | ----------- | ----------- | ---------- |
| Current | R/W every pixel | None | Low (CPU is sole user) |
| 0–10 | R/W every pixel (unchanged) | None | Low |
| **11 (tile buffer)** | **Between tiles only** | **Write** (tile flush) | **Low** |
| 12–13 | Between tiles/triangles | Write (flush) | Low |
| **19 (texel fetch)** | Between triangles | **Read + Write** | **None** — CPU out of loop |
| 20–25 | Submit + wait only | Full owner | None |

### Step 0: ~~Nibble-Serial FMA~~ (removed 2026-03-23)

Replaced the combinational 11×11 HardFloat `MulAddRecFN` with a multi-cycle
nibble-serial implementation. Saved ~215 LUTs but added pipeline complexity
(fma_inflight/ready handshake, timing issues with register file expansion).
**Removed** in favour of the simpler combinational FMA — the 4% LUT savings
was not worth the ongoing complexity. See [A4_experiments.md](A4_experiments.md).

### Step 1: Hardware Edge Function Unit ✅ (2026-03-19)

Batch all 3 edge functions (`e = dx·dpy − (−dy)·dpx`) into a single trigger,
reusing the FMA sequentially. Eliminates 2 of 3 `borg_run()` MMIO round-trips
per pixel. Widened register file (8→16), IMEM (6→8), and address bus (6→7 bits).

### Step 2: Multiple Triangles (Firmware) ✅ (2026-03-20)

Loop over a multi-triangle mesh in firmware (e.g. 12-triangle cube via
repeated `borg_cmd_draw()` calls). Already works for 2 triangles in
`borg_triangle.c`; extending to N is trivial.

### Step 3: 32-bit RISC-V Hardware Expansion ✅ (2026-03-23)

Expanded the register file from 16 to 32 entries and instruction memory
from 8 to 32 slots.  Transitioned the instruction format from custom 16-bit
to standard 32-bit RISC-V (R-type / R4-type).  This expansion provides
enough capacity to run the full `vkcube` perspective projection vertex
shader in a single pass.

### Step 4: Larger Register File + IMEM ✅ (2026-03-23)

Expanded to 32 registers and 32 IMEM slots.

### Step 5: Perspective Projection (Hardware Shader) ✅ (2026-03-24)

4×4 MVP matrix multiply per vertex (~16 FMA per vertex). Transforms from
model space to clip space natively. Thanks to the expanded
32-entry register file, this entire operation is now loaded and executed
natively as a single shader program on the Borg GPU. (Perspective divide is
currently mapped to a fast firmware soft-float via `borg_fp16_rcp`).

### Step 6: Hardware Reciprocal (RCP) Unit ✅ (2026-03-24)

Combinational FP16 reciprocal using a 17-entry VecInit LUT with linear
interpolation (~0.05% accuracy).  Mapped to `FRCP` instruction (funct7=0x0A).
Eliminated the firmware Newton-Raphson loop, replacing 4 MMIO round-trips per
W-divide with a single instruction.  Also fixed vkcube bottom-face rendering:
added explicit back-face culling (positive-area skip) and negative-Z pixel
discard to prevent FP16 edge-test precision leaks from corrupting the Z-buffer.

### Step 7: Triangle Clipping (Hardware Shader) ✅ (2026-03-27)

Near/far plane Sutherland–Hodgman clipping in firmware: vertices classified
against near (z ≥ 0) and far (z ≤ w) planes, intersection computed via
hardware FRCP + FMUL, clipped polygon fan-triangulated and rasterized.
Verified with vkcube at Z=0.0 (near-clipped), Z=0.5 (visible), Z=1.5
(far-clipped).  Also refactored vkcube: compact indexed geometry, mat4
helpers, fp16_from_float(), and Vulkan-style BorgShaderModule API.

### Step 8: Hardware Fragment Interpolation ✅ (2026-03-27)

Batch up to 6 fragment channel computations
(`channel = (e0·c0 + e1·c1 + e2·c2) · inv_area` for R, G, B, Z, U, V) through
the FMA with a single trigger. Eliminates 3–6 more round-trips per pixel.

### Step 9: Arcilator and Verilator ✅ (2026-03-29)

Added cycle-accurate C++ simulation models via arcilator and verilator.

### Step 10: Pixel Iterator (Hardware Rasterizer) ✅ (2026-04-05)

Counter-based x/y walker that evaluates edge functions (Step 1) and triggers
fragment interpolation (Step 9) for each inside pixel. CPU submits one triangle
instead of driving every pixel. **This is the key transition from
"ALU co-processor" to "rasterizer."** Estimate: 1–2 weeks.

- **Step 10.1: Dual Shader IMEM Residency** ✅ (2026-03-27)
- **Step 10.2: Bounding Box Early-Out** ✅ (2026-03-27)
- **Step 10.3: Hardware Counter Iterator** ✅ (2026-03-27)
- **Step 10.4: Hardware Edge Bounding Box Evaluation**
  - **10.4.1: Edge Sign Evaluation & Inside Flag** ✅ (2026-03-30): Snoop FPU writes to `r0/1/2` to
    latch edge function signs and expose a unified `inside_flag` via the `BORG_ITER` MMR.
  - **10.4.2: Rasterizer Auto-Execution** ✅ (2026-03-31): Auto-trigger the shader at `PC=0` on
    iterator advance, stalling the CPU until completion.
- **Step 10.5: Hardware Coordinate Expansion (int-to-fp16)** ✅ (2026-04-01)
  - **10.5.1: Hardware `coordLut` and MMIO Verification** ✅ (2026-03-31): Convert 6-bit int iterator
    coords into FP16 pixel centers mapped to `r30` and `r31`. Verify via MMIO reads against software
    computations without altering the running edge shader.
  - **10.5.2: FPU Coordinate Expansion Pipeline** ✅ (2026-04-01): Pass negative vertex coordinates
    (`-v.x`, `-v.y`) as uniforms into `rasterize.s`. Rewrite the shader to compute `dpx = px - vx`
    natively using `fadd.s` with `r30/r31`, keeping pixel accuracy.
  - **10.5.3: Software Delta Decommissioning** ✅ (2026-04-01): Remove legacy firmware
    `compute_pixel_deltas`. Validate `make triangle` produces the pixel-perfect rendering using
    strictly hardware coordinate expansion.
- **Step 10.6: CPU-Drawn Pixel Dispatch**
  - **10.6.1: Fragment Shader Register Alignment** ✅ (2026-04-01): Recompile `frag.s` so it reads
    edge values directly from r0/r1/r2 (rasterizer output slots) instead of separate attribute
    registers. Remove the firmware register copy. No hardware changes.
  - **10.6.2: Chained Shader Trigger (Hardware)** ✅ (2026-04-01): Add `frag_start_pc` register and
    phase FSM (`IDLE→RAST→FRAG`) to BorgRasterizer/BorgCore. Fix edge-sign snooping convention
    (positive=inside, negative=outside). Add attribute copy from rasterizer output regs to fragment
    attribute regs.
  - **10.6.3: Linear Scan Register Allocation** ✅ (2026-04-01)
    - `rasterize.s`: 18 → 17 registers (dpx/dpy reused across edges).
    - `vert.s`: 29 → 24 registers.
    - `shader.frag`: 29/30 registers (28 I/O vregs must be live simultaneously; uniforms persist).
    - Verified pixel-perfect against `golden.ppm`.

  - **10.6.4: Uniform Buffer (Replaces 64-GPR Expansion)**: Add a separate 32-entry × 16-bit
    read-only uniform buffer to solve rasterizer/fragment shader state clobbering. This follows the
    universal GPU pattern (PowerVR shared registers, VideoCore IV streaming FIFO, Mali Bifrost fast
    constant storage, Adreno constant RAM) rather than doubling the GPR file. Adds ~512 flip-flops
    on ASIC (+11%) vs. ~1,536 for 64 GPRs (+21%), preserves RISC-V 5-bit register encoding, and maps
    naturally to Vulkan UBOs/push constants. See
    [A5_register_architecture.md](A5_register_architecture.md) for the full design rationale, GPU
    architecture survey, and area analysis.
    - **10.6.4.1: Hardware Uniform Buffer** ✅ (2026-04-04): Add 32-entry register-based uniform
      buffer (~512 FFs). Decode `funct3[1:0]` to select which operand reads from the uniform buffer
      (`00`=all GPR, `01`=rs1, `10`=rs2, `11`=rs3). Integrate the read mux into the
      operand-resolution stage alongside the existing `coordLut` injection. Add MMIO write path
      (4-byte addressed, 32 entries). To fit in the 9-bit address space, shrink IMEM from 64→56
      slots (shaders total ~50 instructions, no functional impact). MMIO loading is scaffolding —
      Step 21 (DMA) replaces it.
    - **10.6.4.2: Compiler Uniform Support** ✅ (2026-04-05): Update `borg_backend.py` to distinguish
      uniform vs. GPR virtual registers and emit the appropriate `funct3` bits. Update
      `Instructions.scala` encoding functions to accept the uniform operand flag. The register
      allocator assigns uniforms to the uniform buffer and temporaries/I/O to GPRs separately.
    - **10.6.4.3: Shader Reallocation** ✅ (2026-04-05): Rebuild `rasterize.s` (12 uniforms → buffer,
      ~8 GPRs) and `shader.frag` (19 uniforms → buffer, ~13 GPRs). Combined: 31 of 32 uniform slots
      used, ~16 of 30 GPRs used. Verify pixel-perfect against `golden.ppm`.
  - **10.6.5: Firmware Auto-Chain Integration** ✅ (2026-04-05): Rewrote `shade_tiles()` to load all
    31 uniforms once per triangle (rast u0–u11 + frag u12–u30) and rely on the hardware FSM for
    autonomous RAST→FRAG chaining via `BORG_FRAG_PC`. Eliminated the per-pixel `borg_run_fragment()`
    call and per-pixel uniform reloading (~34 MMIO round-trips per inside pixel → ~8). Key changes:
    - **Compiler**: Added `--uniform-base N` flag to `borg_backend.py` for non-overlapping uniform
      allocation across shader stages. Fragment shader compiled with `--uniform-base 12`.

    - **Register-level ABI**: `spirv_compiler.py` emits `@borg bind` for fragment Input variables
      (e0→r0, e1→r1, e2→r2), matching rasterizer output slots. User writes GLSL; the system compiler
      enforces the convention — analogous to GPU varying linkage.

    - **Firmware**: Uniform setup moved from per-pixel to per-triangle. Inner loop reduced to
      iterator advance + result readback. `borg_run_fragment()` retained for debug/fallback only.

    - **Verified** pixel-perfect triangle rendering in Verilator (11.1M cycles).

  - **10.6.6: Debug Rendering Regression (Mostly Black with few pixels)**
    - *10.6.6.1: Verify rasterizer edge calculations and vertex mapping differences between software
      and hardware.*
    - *10.6.6.2: Ensure the fragment shader temporaries do not corrupt the edge signs monitored by
      `BorgRasterizer.scala` via `io.pipeWriteEn` snooping.*
    - *10.6.6.3: Resolve rendering issues caused by negation mismatches (`BORG_FP16_NEG`) in
      software versus hardware shader `fadd.s` operations.*
    - *10.6.6.4: Clean up unused logging code and legacy tile pixel writers.*
  - **10.6.7: Cross-Language Structural Reflection** ✅ (2026-04-06)

  - *Step 10 (now)*: CPU → MMIO writes → on-chip buffer (32 entries, scaffolding)
  - *Step 21 (GPU DMA)*: GPU fetches uniforms, IMEM, and registers from DRAM autonomously

### Step 11: On-Chip Tile Buffer (BRAM)

4×4 pixel tile buffer in Block RAM (RGB + Z). Rasterizer writes on-chip; a
burst flush writes the completed tile to DRAM. Eliminates per-pixel DRAM
round-trips. Tile-based approach matches mobile GPU architecture (Mali,
PowerVR, Adreno). Estimate: 1–2 weeks.

- **Step 11.1: Standalone `BorgTileBuffer` Module** ✅ (2026-04-06)
- **Step 11.2: MMIO Wiring** ✅ (2026-04-06)
- **Step 11.2.5: Hardware Types & Decoupled Bus Reflection** ✅ (2026-04-06)
  - **`ColorZ` Bundle**: Replaced 8 discrete RGBZ ports inside `BorgTileBuffer` with a cleanly
    casted 64-bit `.asUInt()` unified structure.
  - **Instruction Bundling**: Stripped primitive tuple decodes inside `BorgCore` in favor of
    `FpuOpFlags` and `RegIndices` bundles cleanly routing down into the pipelined FSM execution
    blocks.
  - **`BorgBusIO` Layer**: Substituted ad-hoc MMIO wires (`address`, `data_in`, `is_writing`,
    `is_reading`) with a unified internal `BorgBusIO`, cleanly bridging dependencies into cleanly
    typed abstractions over standard sub-modules.
- **Step 11.3: Auto-Write from Fragment Shader** ✅ (2026-04-06)

- **Step 11.4: Firmware Tile-Loop Restructuring** ✅ (2026-04-06)

### Step 12: Hardware Z-Buffer Unit ✅ (2026-04-07)

FP16 comparator at the tile buffer write port — depth test in hardware instead
of firmware. 2-cycle read→compare→conditional-write state machine inside
`BorgTileBuffer`. Unsigned integer comparison (valid for positive FP16).
Rasterizer's `sTileWrite` phase asserts `zTestEn` and waits for `zTestBusy`.
Firmware `shade_and_write_pixel` no longer does per-pixel negative-Z guard
(hardware handles it). DRAM Z-buffer write retained for cross-triangle ordering.
Verified: all Chisel tests, Verilator + Arcilator triangle rendering.

### Step 13: Command FIFO ✅ (2026-04-08)

2–4 entry FIFO between CPU and pixel iterator. CPU submits the next triangle
while GPU rasterizes the current one. Embryonic command buffer. Each FIFO entry
includes the uniform buffer snapshot (~64 bytes), bbox (3 bytes), and
frag_pc — roughly 68 bytes per entry, fitting in 1–2 BRAMs for a 4-entry FIFO.
Estimate: 3–5 days.

- **Step 13.1: Standalone `BorgCommandFIFO` Module** ✅ (2026-04-08)
- **Step 13.2: Dual-Page Uniform Buffer** ✅ (2026-04-08)
- **Step 13.3: Hardware FIFO Integration** ✅ (2026-04-08)
- **Step 13.4: Firmware Integration & Synchronization** ✅ (2026-04-08)

### Step 14: SystemRDL Register Description ✅ (2026-04-08)

Replace the hand-maintained `MmioMap.scala` constants and `MmioGenerator.scala`
C header emission with a machine-parsable [SystemRDL](https://github.com/SystemRDL)
register description. SystemRDL is an Accellera standard that serves as a
single source of truth for register maps, automatically generating RTL decode
logic, C/C++ firmware headers, documentation, and verification models from one
specification. This eliminates the recurring class of bugs where hardware MMIO
offsets drift out of sync with firmware `#define`s.
Estimate: 1 week.

- **Step 14.1: RDL Specification** ✅ (2026-04-08): Wrote `hardware/rdl/borg.rdl`
- **Step 14.2: PeakRDL-chisel Exporter** ✅ (2026-04-08): Developed the custom Scala/Chisel backend
  publisher plugin for `PeakRDL` (<https://github.com/gonsolo/PeakRDL-chisel>) to directly emit
  synthesizable Chisel `Module` register blocks from the `.rdl`.
- **Step 14.3: RTL Integration** ✅ (2026-04-08): Wired the generated Chisel module block
  (`BorgGpuRegs`) into the `BorgBusIO` interface, replacing all manual address decoders and manual
  Flip-Flops in `Borg.scala` with PeakRDL's register nodes.
- **Step 14.4: Firmware/Backend Integration** ✅ (2026-04-08): Integrated `PeakRDL-cheader` to emit
  `borg_regs.h` (C headers) and a custom Python emit for `borg_mmio.py`. Completely deleted
  `MmioMap.scala`. Validated SystemRDL outputs against FPGA LC constraints (5113 LCs) via tied-off
  read-ports and verified the complete cocotb/Verilator/Arcilator/FPGA software stack.

### Step 15: Interactive Viewer ✅ (2026-04-10)

Implement a workstation-side UI runner that embeds the C++ Verilator simulation. Bridges the
simulation's DRAM output securely to an SDL2/Pygame window, enabling instantaneous visualization and
WASD/mouse manipulation of the hardware engine in real-time.

- **Step 15.1: Pygame Binding & UI Rotation** ✅ (2026-04-09): Setup zero-copy nanobind bridge,
  cleared SPI deadlocks, and successfully bound mouse movement to dynamic hardware rotation
  rendering.
- **Step 15.2: Fast Memory Simulation** ✅ (2026-04-10): Bypass the QSPI serialization in the
  simulator by directly hooking the C++ memory models onto the TinyQV memory bus using a fast
  `TinyQVMemCtrlSim`, accelerating simulation cycles by ~11x (from >20M to 1.75M cycles per frame)
  for smoother interactive UI framerates.

### Step 16: Texture Fetch Unit ✅ (2026-04-13)

UV-to-texel conversion, Morton addressing, and DRAM texel read inside the
pixel iterator. By this step the CPU is out of the inner loop, so there is no
bus contention — the failure mode of the earlier texture cache experiment.

- **Step 16.1: rcpLut → BRAM** ✅ (2026-04-11): Migrated `Fp16Rcp` VecInit ROM

- **Step 16.2: Peripheral Bus Widening (11→12 bit)** ✅ (2026-04-11): Widened

- **Step 16.3: FP16→uint6 + Morton Encoding Hardware** ✅ (2026-04-11): Added

### Step 17: LUT Recovery ✅ (2026-04-13)

Before adding any new infrastructure, recover LC headroom from three
low-risk structural changes identified in [A7_lc_savings.md](A7_lc_savings.md).
Target: free ~165–250 LUTs, bringing running total from 5420 to ~5170–5255.

- **Step 17.1: S4 — Remove RDL shadow registers** ✅ (2026-04-12) (~15–20 LUTs)

- **Step 17.2: A4 — Nibble-serial barrel shifter** ❌ abandoned (2026-04-12) (actual: −3 LCs)

- **Step 17.3: Remove C Extension** ✅ (2026-04-12)

- **Step 17.4: Verify all targets** ✅ (2026-04-13)

### Step 18: SoC Project Restructure ✅ (2026-04-13)

Reorganize the Mill build so `soc` is the parent module of both `borg` (GPU)
and `tinyqv` (CPU). This must happen before Step 19 adds new SoC-level files.

- **Step 18.1: Create `hardware/soc/` Mill module** ✅ (2026-04-13)

- **Step 18.2: Verify all targets** ✅ (2026-04-13)

### Step 19: Shared Memory Controller ✅ (2026-04-14)

Extract `TinyQVMemCtrl` to SoC level and add a GPU read port, making Borg an
autonomous bus master for DRAM reads. This follows the universal GPU memory
architecture pattern: every GPU that shares memory with a CPU is a bus master
issuing its own read/write transactions through a shared interconnect with an
arbiter. The closest existing architecture is Broadcom VideoCore IV (RPi):
VideoCore's TMU = our `sTexFetch`, VPM = our `BorgTileBuffer`, shared SDRAM =
our shared QSPI PSRAM, central bus arbiter = our 2:1 mux.

- **Step 19.1: Extract MemCtrl to SoC level** ✅ *(2026-04-13)*

- **Step 19.2: Wire GPU port to BorgRasterizer** ✅ *(2026-04-14)*

### Step 20: IO Bundle Refactor (Code Quality) ✅ (2026-04-14)

Grouped flat signal clusters into 7 named Chisel Bundles across the hardware
hierarchy: `MemBusIO` (CPU↔MemCtrl data bus, 7 signals), `QspiPinsIO`
(physical QSPI pins, 7 signals), `PipeWriteIO` (pipeline write-back snoop),
`CoreTriggerIO` (rasterizer→core shader trigger), `CoreStatusIO` (core
execution status), `TexConfigIO` (texture fetch configuration), and
`TileWriteIO` (rasterizer→tile buffer writes). Pure refactor — no RTL
behaviour change, no new logic, no LC impact. Replaced dozens of manual
`a := b` wiring assignments with `<>` bulk-connects. Updated all Chisel
tests, C++ simulation harnesses, and `FlatIO`-based ExtModule port names.
Verified: all Chisel tests pass, Verilator/Arcilator triangle OK.

### Step 21: Area Optimizations + Tex Fetch Enable ✅ (2026-04-18)

**Do area optimizations first** to create headroom before adding new features.
The iCE40 is at 5280/5280 (100%) after Step 20. The root cause: 4019 LUTs
use 5280 LCs because ~1261 DFFs can't share cells with their LUTs. DFF
reduction is more effective than LUT reduction.

- **Step 21.0: Area Optimizations** (prerequisite for all new features)
  - ✅ **O1: RDL tile shadow registers → `hw=r`** (~40 LCs saved) *(2026-04-15)*
  - ✅ **O5: Command FIFO 2→1 entries** (~20 LCs saved) *(2026-04-18)*
  - **O6: Fp16Rcp NaN/Inf removal** (~8 LCs saved) — *deferred*
  - ✅ **O7: Remove dead `peekZ` tile buffer port** (~15 LCs saved) *(2026-04-15)*
  - ✅ **O8: Remove duplicate `read_addr_del`** (~6 LCs saved) *(2026-04-15)*
  - Target: **−89 LCs** → running total ~5191

- **Step 21.0.1: Parallel Test Runner** ✅ *(2026-04-15)*

- **Step 21.1: sTexFetch FSM Integration** ✅ *(completed during Step 19.2)*

- **Step 21.2: Tex Config MMIO + Firmware Integration** ✅ *(2026-04-15)* (+10 LCs)

### Dev Infrastructure ✅ (2026-04-18)

Continuous housekeeping work done alongside Steps 21–22. Not a numbered GPU
feature step, but recorded here for traceability.

- **BorgConfig centralized parameterization**: New `BorgConfig` case class
- **`.verilog_stamp` incremental build**: Root `Makefile` skips `generate_verilog`
- **Hardware architecture diagram generator** (`scripts/gen_hw_diagram.py`):
- **nextpnr `--seed 0`**: Pinned the placement RNG seed in `fpga/picoice/Makefile` for
- **CI tool-version diagnostics**: Added "Print tool versions" step to
- **Memory package modularization**: `TinyQVMemCtrl` extracted into a standalone
- **Miscellaneous**: Dead code removal (`LatchReg*`), Chisel test fixes

### Step 22: GPU DMA Engine ✅ (partial, 2026-04-18)

Generalize the GPU read port for bulk transfers. The DMA engine drives the
**same** `gpu_read` port built in Step 19 — `SoCMemCtrl` is unchanged, only
the driver changes.

- **Step 22.1: DMA controller FSM** ✅ (`BorgDMA.scala`, +25 LCs) *(2026-04-18)*
  - Full 2-state FSM (sIdle → sRead) that drives `GpuMemIO` and writes to IMEM or Uniform buffer.
  - Hardware complete; `hasDMA=false` on FPGA until firmware integration (see Step 25.5).

### Step 23: Cross-Target Parity (Arcilator / Verilator / FPGA + Software) ✅ (2026-04-20)

Establish a systematic quality gate that ensures Arcilator, Verilator, and FPGA
always produce identical results to the software reference — so that bugs like
the RP2040 texture heap exhaustion (which was invisible in simulation) are caught
automatically before they can reach hardware. The root cause of such bugs is a
discrepancy between what the software stack does and what each target exercises.
This step closes that gap structurally. Estimate: 3–5 days.

- **Step 23.1: Unified `make` run targets** ✅

- **Step 23.2: Pixel-exact golden comparison on all targets** ✅

- **Step 23.3: Shared software path for texture upload** ✅

- **Step 23.4: `make test-all` target parity enforcement** ✅

### Step 24: Memory Controller Rearchitecture ✅ (2026-04-23)

Unified the memory subsystem by removing the unreliable `MemoryControllerSim` and adopting a single,
cycle-accurate `MemoryController` for both FPGA and simulation.

- **Step 24.1: Unified Logic ✅** — SoC uses one `MemoryController` with a clean byte-addressed
  interface (no base offsets).
- **Step 24.2: QSPI Parity ✅** — Simulators (Verilator/Arcilator) now use high-fidelity QSPI pin
  simulation, ensuring 100% hardware parity for Flash and DRAM.
- **Step 24.3: Verification ✅** — Verified pixel-perfect rendering using the new unified path.

### Step 25: DRAM Write Path + Architecture Decoupling ✅ (2026-04-29)

- **Step 25.1: `GpuMemIO` write signals ✅** (rename done 2026-04-23)

- **Step 25.2: GPU write path + smoke test — one red pixel at (0,0) ✅** (2026-04-23)
  - **Hardware:** Add `wr`/`wdata` to `GpuMemIO`. Update `MemoryController` with QSPI write command
    (0x02) and priority arbitration (CPU > GPU Write > GPU Read).
  - **Test:** Add one-shot `sGpuWriteTest` to `BorgRasterizer` to write 3 RGB words (1.0, 0.0, 0.0)
    at the framebuffer base on the first command.
  - **Gate:** `make triangle` shows a red pixel at (0,0) with normal rendering otherwise.

- **Step 25.3: Architecture Decoupling (Rasterizer & Tile Buffer)**

  - **Step 25.3.1: Integration-Level Tile Buffer Regression Test ✅** (2026-04-26)

  - **Step 25.3.2: Remove `sGpuWriteTest` State ✅** (2026-04-26)

  - **Step 25.3.3: Extract `BorgIterator` Module ✅** (2026-04-27)

    - Pop commands from `BorgCommandFIFO` via `Flipped(Decoupled(BorgCommand))`
    - Own `iter_reg`, `shader_iter_reg`, `tile_origin_reg`, `tile_max_reg`
    - Compute `iter_valid` (`iter_reg.y < tile_max_reg.y`)
    - On `advance` pulse: latch `shader_iter_reg`, step `iter_reg.x/y`,

  - **Step 25.3.4: Extract `BorgShaderDispatcher` Logic ✅** (2026-04-27)

    - Phase FSM: `sIdle :: sRast :: sFrag :: sTexFetch :: sTileWrite`
    - `auto_run_stall` register (set on advance, cleared on FSM→sIdle)
    - Edge-sign snooping: `e0/e1/e2_outside` from `PipeWriteIO` when
    - `core_just_finished` detection from `CoreStatusIO`
    - On RAST finish: check `inside_flag` → trigger FRAG or release
    - On FRAG finish: route to `sTexFetch` (if `texConfig.en`) or
    - Fragment output snooping: `frag_r/g/b/z` from `PipeWriteIO` when
    - `coreTrigger` output (valid + pc) to `BorgCore`

  - **Step 25.3.5: Extract `BorgTextureUnit` ✅** (2026-04-28)

  - **Step 25.3.6: Inside-Flag Guard on Tile Write ✅** (2026-04-28)

  - **Step 25.3.7: Isolate `BorgTileFlusher` Module** ✅
    - Activates after all 16 pixels are processed.
    - Shared `GpuMemIO` mux (CPU > DMA > Flusher > TexFetch).
    - Scaffold FSM (sIdle → sBusy → sIdle) for handshake verification.
    - Gated by `cfg.hasFlusher` to save FPGA LCs.

  - **Step 25.3.8: Software/Hardware Flush Toggle ✅** (2026-04-28)
    - `BorgIterator` emits `tileComplete` pulse when the last pixel's advance steps
      `iter_reg.y ≥ tile_max_reg.y`.
    - `BorgRasterizer` exposes `tileComplete` at its IO boundary.
    - `Borg.scala` `wireFlusher()`: wires `f.io.start := rast.io.tileComplete`; decodes three nogen
      shadow registers (`FLUSH_FB_BASE`, `FLUSH_ZB_BASE`, `FLUSH_WIDTH`) from the raw bus; connects
      `f.io.busy → STATUS.flush_busy` (bit 4).
    - `borg.rdl`: added `flush_busy` field to `status_reg_t` and three `nogen` registers
      (`flush_fb_base`, `flush_zb_base`, `flush_width`) at 0x218–0x220.
    - Firmware: polls `BORG_GPU->status & STATUS_REG_T__FLUSH_BUSY_bm` before the CPU tile-write
      loop; CPU tile-write path retained as fallback until Step 27.
    - Verified: 195/195 Chisel tests pass; Verilator triangle pixel-perfect against golden (11M
      cycles).

- **Step 25.4: Autonomous Tile Flushing (Sim/Verilator/Arcilator) ✅** (2026-04-29)

  - **Step 25.4.1: Single-Pixel Hardware Flush ✅** (2026-04-29)
    - Integrated `BorgTileFlusher` hardware path with read-before-write depth-test logic.
    - Unified address arithmetic for hardware and software paths using `DRAM_OUT_SPI`.
    - Resolved firmware build issues (assert.h stub, header include paths).
    - Validated rendering parity across Verilator and FPGA targets.

  - **Step 25.4.2: Full 16-Pixel Tile Flush ✅** (2026-04-29)
    - `BorgTileFlusher` flushes all 16 tile pixels to DRAM per tile-complete signal
      (Sim/Verilator/Arcilator).
    - FPGA CPU-fallback path: firmware reads all 16 pixels via `TILE_CTRL`/`TILE_BZ`/`TILE_RG` MMIO
      and writes to DRAM when `FLUSH_BUSY=0` (HW flusher absent).
    - Fixed `generate.py` to parse `borg_layout.h` for `DRAM_OUT_OFFSET` and `TEX_DRAM_BYTE_OFFSET`
      instead of hardcoded stale values (was `0x80100`/`0x80`, now `0x84000`/`0x4000`).
    - Updated `fpga/common/host/render.py` and `scripts/postprocess.py` to decode TBR tiled layout
      (2 words/pixel, 4×4 tile addressing, `lo={B,Z}` / `hi={R,G}`).
    - Fixed arcilator `marker_offset_word` to use tiled layout (2 words/pixel vs old 4).
    - All 12/12 test suites pass including `render › fpga (hw)`. ✓

### Step 26: DMA Firmware Integration + LUT Recovery ✅ (2026-04-30)

Complete the firmware side of Step 22 and reclaim LC headroom to unblock the
hardware tile flusher. The DMA hardware (`BorgDMA.scala`) is already built
(Step 22.1); only firmware and FPGA config changes remain.

- **Step 26.1: Remove `entry_lo`/`entry_hi` latch registers** ✅ (~64 LCs saved, 2026-04-29)\
  `BorgTileFlusher`: `BorgTileBuffer.readDataHeld` already holds SRAM output stable; removed
  7→6-state FSM and 64 FFs. All 195/195 tests pass.

- **Step 26.2: Replace `tileBase_reg + (word_idx << 2)` adder with running `addrReg`** ✅ (~18 LCs
  saved, 2026-04-29)\
  `BorgTileFlusher`: removed `tileBase_reg` (20 FFs) and combinational adder; `addrReg`
  initializes to `io.tileBase` and increments +4 per write. All 195/195 tests pass.

- **Step 26.3: Don't latch full `descReg`** ✅ (~34 LCs saved, 2026-04-29)\
  `BorgDMA`: removed `descReg` (34 FFs: baseAddr+length+dest+offset); `io.desc` fields
  wired directly in `sRead` — firmware holds them stable during transfer. All 195/195 tests pass.

- **Step 26.4: Firmware DMA wrapper** ✅ (2026-04-29) — `dma_load_shader()` and
  `dma_load_uniforms()` added to `borg_fpu.c`/`borg_fpu.h`. Programs `DMA_DRAM` +
  `DMA_CONFIG` (START|LENGTH|DEST|OFFSET) and polls `STATUS_REG_T__DMA_BUSY_bm`.

- **Step 26.5: Remove duplicate tile_bz shadow registers** ✅ (2026-04-30) — `tileShadowB`/
  `tileShadowZ` in `Borg.scala` duplicated `tile_bz_b_reg`/`tile_bz_z_reg` already in the RDL.
  Replaced with direct reads from `rdlRegs.io.hw.tile_bz_b/.tile_bz_z`. Saves ~35 LCs.

- **Step 26.5b: Remove dead `tex_uv` registers** ✅ (2026-04-30) — `tex_uv_u_reg`/`tex_uv_v_reg`
  had no hw output ports, no read-mux arm, firmware never writes them (hardware uses rasterizer UV
  snoop). Removed from `BorgGpuRegs.scala` and `borg.rdl`. Saves ~36 LCs at nextpnr.
  **Budget result: 5255 / 5280 LCs (99%), 25 under budget ✓**

### Step 27: Multi-Target FPGA Directory Restructuring ✅ (2026-04-30)

Reorganized `fpga/` from a flat pico-ice-only layout into a multi-target
hierarchy supporting both pico-ice (iCE40 UP5K) and ULX3S (ECP5-85K).

- **Step 27.1: Subdirectory-based target separation** ✅ — Split `fpga/` into
  `fpga/picoice/` (board-specific build: Makefile, host scripts, PCF, firmware
  cache), `fpga/ulx3s/` (stub for ECP5), and `fpga/common/` (shared host
  scripts: `render.py`, `run_hutt.py`, `usb_recover.sh`, etc.). Top-level
  `fpga/Makefile` is now a dispatcher that forwards `triangle`, `vkcube`,
  `burn`, `borg.bin`, and `clean` to the appropriate board subdirectory.
- **Step 27.2: `BorgConfig.ULX3S` stub** ✅ — `hardware/borg/src/BorgConfig.scala`: new config
  with `coordWidth=9`, `hasDMA=true`, `hasFlusher=true`, `hasImemMmio=false` (ECP5 has no LC
  budget pressure).
- **Step 27.3: `BorgConfig.FPGA` → `BorgConfig.PicoIce` rename** ✅ — Updated in
  `BorgConfig.scala` and `fpga/picoice/soc/src/PicoIce.scala`.
- **Step 27.4: `ulx3s_top` Chisel stub** ✅ — `fpga/ulx3s/soc/src/ULX3S.scala`: compiles and
  emits Verilog via `ULX3SMain` (`make generate_verilog_ulx3s`). Uses plain IO ports (not SB_IO);
  ECP5 TRELLIS_IO/BB primitives and LPF constraints deferred until hardware arrives.
- **Step 27.5: `generate_verilog_ulx3s` target in root `Makefile`** ✅ — Runs `ULX3SMain` at
  `CLOCK_MHZ=25` (ECP5 PLL output); emits Verilog to `out/ulx3s/verilog/`.
- **Step 27.6: Fix mpremote path resolution** ✅ — `render.py` texture and output
  `.bin` paths were relative to the old `fpga/` mount root but now live under
  `fpga/picoice/`. Fixed by deriving paths from the `firmware_bin` argument.
  Updated `fpga_render_test.sh` candidate PPM path to `fpga/picoice/`.
  All 12/12 test suites pass including `render › fpga (hw)`. ✓

### Step 28: Fully Autonomous Hardware Iteration ✅ (2026-05-01)

`BorgConfig.Sim` already has `hasFlusher=true` — development and validation fully possible in
Verilator today. ULX3S provides final hardware confirmation only.

With the hardware flusher active, the CPU no longer touches the tile buffer or DRAM write path
during rendering. Full autonomy milestone.

- **Step 28.1: `hw_flusher_autonomous` Chisel integration test** ✅ — Added to `BorgTests.scala`.
  Writes a known 16-pixel pattern via MMIO, runs a rast shader through all 16 tile pixels so
  `tileComplete` fires autonomously, drives `io.gpuMem.ready`, and verifies: `FLUSH_BUSY` goes
  high then clears, exactly 32 DRAM writes issued at correct byte addresses (`tileBase + i*8`
  stride), and all lo/hi word data matches `{B,Z}` / `{R,G}` packing. Tests: 1/1 ✓.

### Step 29: Integrated Vertex + Triangle Setup Sequencer ✅ (2026-05-01)

Pure Chisel RTL — no platform-specific IO. Fully developable and testable in Verilator before
the ULX3S arrives. `hasSequencer=true` on Sim and ULX3S; `false` on PicoIce (LC budget).

`BorgSequencer` FSM replaces what the CPU currently does in `run_vertex_shader()`,
`triangle_setup()`, and `compute_edge_vectors()` / `setup_tile_uniforms()`.
Reuses the existing `BorgDMA` engine and `BorgCore` FPU pipeline — no new arithmetic hardware.
Triangle setup is shader-based (per `docs/A1_bibliography.md`).

**DRAM descriptor layout (Option A — 25 FP16 words = 50 bytes):**
`pos[3×3] | color[3×3] | uv[3×2] | flags` — post-clip, post-perspective-divide screen triangles.
Clipping remains on CPU (variable-length polygon output is not FSM-friendly).
Evolution path: Option B (VBO + stride) in Step 31; Option C (index buffer) in Phase 2.

- **Step 29.0: Config + MMIO scaffolding** ✅ (2026-05-01) — `hasSequencer` flag
  (`PicoIce=false`, `ULX3S/Sim=true`), `SEQ_DESC_BASE` (0x220 nogen),
  `SEQ_TRIGGER` (0x224 nogen), `STATUS.seq_busy` (bit 5). `BorgSequencer` stub wired
  into `Borg.scala`. `borg_regs.h` struct size → 0x230. All 12/12 suites pass. ✓

- **Step 29.1: BorgSequencer FSM — vertex shader sequencing** ✅ (2026-05-01) —
  7-state FSM: `sIdle → sLoadShader → sWaitDMA → sLoadVert → sWaitDMA →
  sRunVert → sWaitVert → (×3 vertices) → sDone → sIdle`.
  Uses `vertIdx` counter (0–2) and `nextAfterDMA` register to avoid state explosion.
  DMA loads shader into IMEM; for each vertex, DMA loads 3 position words into
  uniform buffer page 0, then `CoreTriggerIO` fires the core at PC=0; `PipeWriteIO`
  snoops clip-space outputs (r0–r3) into 12 shadow registers (`clipRegs`).
  Latched `dmaDescReg` holds descriptor stable for BorgDMA's direct-wire protocol
  (Step 26.3). New MMIO nogen registers: `SEQ_VERT_ADDR` (0x228), `SEQ_VERT_LEN`
  (0x22C). CoreTrigger mux (sequencer > rasterizer) in `wireCore()`.
  DMA mux (sequencer > MMIO) in `wireDMA()`.
  Gate: `BorgSequencerTests.vertex_shader_run` — 196/196 tests pass. ✓

- **Step 29.2: Triangle setup shader** ✅ (2026-05-01) — 23-instruction setup shader
  reads 6 screen-space coords from uniform buffer (u0–u5, loaded by sequencer from
  clipRegs), computes edge vectors via FNEG+ADD pairs, signed area via MUL+FMA,
  and inv_area via FRCP.  Outputs: r0–r5 = 6 edge components, r6 = area, r7 = inv_area.
  FSM extended to 11 states: added `sWriteSetupInputs` (writes 6 clipReg values to
  uniform buffer via new `uniformWrite` port, 6 cycles), `sLoadSetupShader` (DMA loads
  setup shader into IMEM), `sRunSetup`/`sWaitSetup` (runs shader, snoops r0–r7 into
  8-element `setupRegs`).  Uniform write port muxed between DMA and sequencer in
  `wireCore()`.  New MMIO nogen registers: `SEQ_SETUP_ADDR` (0x230), `SEQ_SETUP_LEN`
  (0x234).  `borg_regs.h` struct size → 0x238.
  Gate: `BorgSequencerTests.triangle_setup` — 197/197 tests pass. ✓

- **Step 29.3: Uniform staging** ✅ (2026-05-01) — FSM extended to 12 states:
  `sStageUniforms` writes all 31 physical uniform registers in 31 sequential cycles.
  Physical layout fixed from SPIRB blob parse (`shader_blobs.h`):
    u0–u5 = edge components (from `setupRegs[0–5]`, setup shader outputs);
    u6–u11 = negated vertex positions (FNEG of `clipRegs[v][c]`);
    u12 = inv_area (`setupRegs[7]`);
    u13–u21 = RGB colors in barycentric order (v1,v0,v2) × 3 channels;
    u22–u24 = z_vals (v1,v0,v2);  u25–u30 = 0 (UVs, future).
  Descriptor stride updated to 32 bytes/vertex (`borg_vertex_t` layout: x,y,z,r,g,b,u,v).
  DMA per vertex loads 8 words; `colorRegs[3][4]` (r,g,b,z) populated by snooping
  DMA uniform write stream (`dmaUniformSnoop` port, wired in `wireCore()`).
  `uniformWritePage` ping-pong: sequencer toggles `uniformPage` in `sWaitSetup`;
  page output muxed (sequencer > MMIO) in `wireCore()`.
  Gate: `BorgSequencerTests.sequencer_uniform_staging` — 198/198 tests pass. ✓

- **Step 29.4: Integration test** ✅ (2026-05-01) — `sequencer_full_triangle` verifies
  the complete pipeline: DRAM descriptor → vertex shader → setup shader → sStageUniforms
  → rasterizer (trivial "always inside") → fragment shader reads staged uniform u14
  (color[0].r = 1.0) → tile buffer pixel RGBZ all match expected values.
  Bug fix: sStageUniforms uniform write address must include `uniformPage` bit
  (`Cat(uniformPage, writeIdx(4,0))`) — without this, staging always wrote to page 0,
  breaking ping-pong.
  Gate: `BorgSequencerTests.sequencer_full_triangle` — 199/199 tests pass. ✓

- **Step 29.5: Firmware auto-detection + golden image** ✅ (2026-05-01) — `borgCmdDraw()`
  auto-detects sequencer via `STATUS.seq_busy` (trigger dummy run during
  `borgCreateGraphicsPipeline()`). When detected, `borgBinRender()` replaces `setup_tile_uniforms()`
  with sequencer trigger: writes vertex descriptor to DRAM per draw call, triggers `SEQ_TRIGGER`,
  polls `seq_busy`, reloads rast+frag shaders to IMEM (sequencer overwrites with setup shader). New
  DRAM layout: `SEQ_VERT_SHADER_ADDR` (0x4800), `SEQ_SETUP_SHADER_ADDR` (0x4880),
  `SEQ_DESC_BASE_ADDR` (0x4900, 96-byte stride per draw call). Added `DRAM_OUT_RAW(spi_addr)` macro
  for raw SPI byte address access. PicoIce path unchanged (`has_sequencer=0` → CPU
  `setup_tile_uniforms()` fallback). Gate: `make triangle` + `make vkcube` golden images match
  baseline; 199/199 Chisel tests pass. ✓

### Step 30: Full Autonomous Triangle Pipeline ✅ (2026-05-02)

Integration of Steps 21–29. CPU submits a triangle descriptor; GPU runs vertex
shader, triangle setup, and uniform staging autonomously. CPU then tiles and
fragment-shades as before. Developable and testable in Verilator (`BorgConfig.Sim`).

The firmware sequencer path is scaffolded (Step 29.5) but blocked on the setup
shader not being embedded in firmware ROM.  The hardware path is fully verified
via `BorgSequencerTests.sequencer_full_triangle`.

- **Step 30.1: Embed setup shader + enable sequencer path** ✅ (2026-05-02) — Hard-coded the
  22-instruction triangle-setup shader in `borg_driver.c`, embedded identity vert
  shader in DRAM, enabled the sequencer auto-detection path.  The sequencer FSM
  and DMA pipeline are now exercised on every draw call; uniforms are still
  overwritten by the CPU path pending edge normalization.
  Gate: `m test-all` 12/12 green with `has_sequencer=1` active. ✅

- **Step 30.2: Edge normalization + autonomous uniform staging** ✅ (2026-05-02) — Extended
  the setup shader with `inv_width` normalization (31 instructions).  Added
  `sStageUniforms` FSM in `BorgSequencer` to compute and stage all 31 rasterizer
  uniforms autonomously.  Fixed root cause of black screen: `BorgCore` mapped
  r30/r31 → coordX/coordY unconditionally; sequencer's vertex/setup shaders used
  r31 as zero, contaminating vertex positions.  Fix: `seqBusy` signal gates the
  coord mux (r30/r31 return 0 during sequencer shader runs).
  Gate: `m test-all` 12/12 green. ✅

- **Step 30.3: Rename `coordOverride` → `seqBusy`** ✅ (2026-05-02) — Minimal cleanup:
  renamed the external coord-mux gating signal to describe what it *is* rather
  than what it *does*.  No functional change.

- **Step 30.4: Fix textured back-triangle regression** ✅ (2026-05-02) — Firmware-side UV
  staging: render loop explicitly writes u13–u18 (UV interpolation uniforms) and
  enables `tex_config` for textured draw calls, since `sStageUniforms` only stages
  vertex colors.  Eliminated all-red rendering of the back triangle.

- **Step 30.5: Fix uniform page desync (ping-pong disabled)** ✅ (2026-05-02) — Disabling
  `uniformPage` ping-pong in `BorgSequencer.sWaitSetup` eliminated a systematic
  checkerboard rendering failure (every other tile black).  Root cause: the
  alternating page write caused desync with the rasterizer's read page because the
  two sides of the ping-pong never ran concurrently (sequencer completes before
  rasterizer starts — no overlap).  Fix: sequencer always uses page 0; CPU sets
  `current_uniform_page = 0` unconditionally.  Updated `BorgSequencerTests` to
  match.  Fixed two Chisel W005 index-width warnings in `BorgSequencer`.
  Gate: `m test-all` 12/12 green; both triangles pixel-perfect (max_diff=0). ✅

- **Step 30.6: Sequencer path is primary; CPU fallback retained for pico-ice**
  ✅ (2026-05-02) — The sequencer path (`has_sequencer=1`) is now the primary
  render path for Sim/ULX3S. `setup_tile_uniforms()` is retained as a CPU fallback
  for pico-ice (`hasSequencer=false`). Runtime auto-detection selects the correct
  path. Uniform ping-pong page is local to the CPU fallback only.
  Gate: `m test-all` 12/12 green (Sim + FPGA). ✅

### Step 31: Multi-Triangle Autonomous Rendering ✅ (2026-05-03)

Extend Step 30 to process a list of triangle descriptors from DRAM without
CPU involvement. The GPU reads the next descriptor, runs the full pipeline
(Vertex -> Setup -> Fragment), and signals DONE after the last triangle.
The CPU submits a draw call (base pointer + count) and waits.

- **Step 31.1: Infrastructure** ✅ — 128-byte descriptor layout (96B vertex +
  32B metadata with tile-aligned bbox) + BBox storage registers in sequencer.

- **Step 31.2: Shader Reload** ✅ — Hardware-driven IMEM staging: sequencer
  DMA-loads rast/frag shaders from pre-staged DRAM between setup and tile
  iteration. Firmware stages shaders via `DRAM_OUT_RAW` in
  `borgCreateGraphicsPipeline()`.

- **Step 31.3: Multi-Triangle Loop** ✅ — Sequential triangle processing via
  `sNextTriangle`. `triCount=0` guard in `sIdle` prevents the firmware's
  sequencer detection probe from running the full pipeline with garbage data
  (which corrupted the DRAM firmware binary via tile flushing to `fbBase=0`).

- **Step 31.4: Autonomous Tile Iteration** ✅ (2026-05-03) — Hardware-driven
  bounding box walk with `sClearTile → sEnqueueTile → sIteratePixels →
  sWaitRast → sWaitFlush → sNextTile` loop. Three critical bugs fixed:
  1. **coreTrigger mux deadlock**: Mux select changed from `s.io.busy` to
     `s.io.coreTrigger.valid` so the dispatcher's trigger passes through
     during tile iteration.
  2. **writeIdx collision**: Dedicated `bboxWordIdx` counter for bbox DMA
     snoop, preventing `sStageUniforms` from starting at offset 2.
  3. **seqBusy coord gating**: New `seqShaderActive` output restricts
     `r30/r31=0` to vertex/setup phases only, preserving pixel coordinates
     during tile iteration rast/frag shaders.

Gate: `m test-all` 12/12 green; both triangles pixel-perfect (max_diff=0). ✅

---

### ✅ Step 32: True TBR — Two-Pass Hardware Binning — 2026-05-04

> **Motivation**: `vk_cube` renders 12 triangles with heavy face overlap. In the current
> single-pass sequencer a tile in the centre of the screen is rasterised and flushed to
> DRAM once per triangle that covers it — up to 8×. A true TBR replaces this with a
> geometry pass that bins all triangles to tiles, then a tile-render pass that flushes
> each tile **exactly once per frame**, eliminating overdraw write bandwidth.

#### 32.0 DRAM memory layout ✅ (2026-05-04)

Define the two new regions that live after the existing framebuffer:

| Region | Entry size | Total (runtime) | Notes |
|---|---|---|---|
| Per-tile bin lists | **2 B** (`uint16_t` index) | `numTiles × SEQ_MAX_TRI × 2` | triangle indices; fixed-size rows |
| Per-triangle setup store | 64 B | `SEQ_MAX_TRI × 64` | precomputed edge equations (u0–u11, 24 B) + 40 B reserved for future fields |

> **Scalability notes (applied before hardware):**
>
> - Triangle indices are `uint16_t` (not `uint8_t`) — cap is 65 535, not 255.
> - `SEQ_MAX_TRI = 1024` in `borg_layout.h` is the **DRAM layout constant** (bin list + setup store
>   sizing). It does **not** allocate RAM.
> - `BORG_MAX_DRAWS = 12` in `borg_driver.c` is the **in-RAM draw-call buffer**; it stays at 12
>   (constrained by the 0x600-byte DRAM descriptor window). These two constants are intentionally
>   decoupled.
> - Base addresses (`tbr_bin_base`, `tbr_setup_base`) are computed at runtime in
>   `borgCreateDevice()` after the framebuffer size is known, so they automatically adjust to any
>   resolution.
> - Setup store stride is 64 B (power of 2) → address = `tbr_setup_base + (tri << 6)`, no multiplier
>   needed in hardware.

For vk_cube (12 tri, 10×8 tiles): 80 × 12 × 2 = 1.9 KB bin lists + 768 B setup store.\
For 1 000 tri, 80 tiles: 160 KB bin lists + 64 KB setup store — well within 8 MB DRAM.

Add constants to `borg_layout.h`; update `borg_driver.c` (`borgCreateDevice` computes bases).

#### 32.1 BorgBinner — bin list writer ✅ (2026-05-04)

New Chisel module `BorgBinner` (`BorgBinner.scala`):

- Inputs: triangle index (`uint16`), setup-phase bbox `{y0,x0,y1,x1}` (tiled), trigger.
- For each tile in bbox: DMA-write triangle index to `binList[tile][count[tile]++]`
  in DRAM. Per-tile count lives in a `SyncReadMem` SRAM (maxTiles entries × 10 bits).
- FSM: `sIdle → sReadCount → sWaitCount → sWriteDram → sStoreCount → sNextTile → ...`
- Output: `done` strobe when all tiles written.
- Gated behind `hasBinner: Boolean` in `BorgConfig`; disabled on iCE40 (`PicoIce`).
- Wired in `Borg.scala` (`wireBinner()`): sequencer drives all inputs (Step 32.2);
  binner GpuMem added to arb mux at lowest priority (DMA > Flusher > Binner > Rast).
- Unit tests: 5/5 green (idle, single tile, 2×2 bbox, count increment, clear counts).

#### ✅ 32.2 BorgSequencer: geometry pass (Pass 1) — 2026-05-04

Extended `BorgSequencer` FSM with per-triangle geometry pass:

- New states `sBinTri` / `sWaitBinner` inserted after bbox DMA
  (`sLoadBBox → sWaitDMA → sBinTri → sWaitBinner → sStageUniforms`).
- `clearCounts` pulse fired on `triIdx==0` (frame start) in `sIdle` — runs in parallel
  with the first vertex-shader DMA, adding zero latency.
- New `BorgSequencerIO` ports: `binnerStart`, `binnerTriIndex`, `binnerBbox`,
  `binnerClearCounts` (outputs); `binnerBusy`, `binBase`, `binRowBytes` (inputs).
- Two new MMIO registers: `SEQ_BIN_BASE` (0x260), `SEQ_BIN_ROW_BYTES` (0x264).
- FSM state count: 24 → 26.
- `make test-all` green; lint clean (added `countMem*.sv` suppression).

#### ✅ 32.3 BorgSequencer: tile render pass (Pass 2) — 2026-05-04

Restructured the sequencer into a true two-pass TBR (26 → 33 FSM states):

**Pass 1 (geometry)**: for each triangle: vert+setup+bin → `sStageUniforms` → **`sStoreSetup`**
(writes all 31 uniforms to DRAM at `setupBase + triIdx*128`) → `sNextTriangle`.

**Pass 2 (tile render)**: once after all triangles binned — rast+frag shaders loaded once →
`sStartPass2` iterates ALL framebuffer tiles:

- `sReadBinCount` / `sWaitBinCount`: query per-tile triangle count from binner's on-chip SRAM via
  new `countRead` port.
- `sClearTile` → if count=0: `sWaitFlush` directly (empty tile, only clear color flushed).
- Otherwise: `sReadBinEntry` (DMA 1 word, snoop) → `sWaitBinEntry` → `sLoadTriSetup` (DMA 31
  uniforms from setupBase+tri*128) → `sEnqueueTile` → `sIteratePixels` → `sWaitRast` → `sNextBinTri`
  loop.
- `sWaitFlush` / `sWaitFlushSync` → `sNextRenderTile` → `sDone`.

**New IO**: `setupBase`, `storeActive/Req/Addr/Wdata/Ready`, `countReadAddr/En/Data`,
`fbWidthTiles`, `fbHeightTiles`.  
**New MMIO**: `SEQ_SETUP_BASE` (0x268).  
**BorgBinner**: added external `countRead` port (SyncReadMem shared between internal binning and
sequencer queries).  
**Arb mux**: binner + seq store unified as "geo engine" (DMA > Flusher > Geo > Rast).  
`make test-all` green (23/23 Chisel tests).

#### ✅ 32.4 Driver integration — 2026-05-04

- **`borgBinRenderAutonomous()`** updated:
  - Removed CPU full-framebuffer clear-fill loop (~16K DRAM writes eliminated).
  - Added three new MMIO writes before `seq_trigger`: `seq_bin_base`, `seq_bin_row_bytes`,
    `seq_setup_base`.
  - Function now writes 7 MMIO regs + 1 trigger; both passes run fully autonomously.
- **`TBR_SETUP_ENTRY_BYTES`**: `64` → `128` (31 uniforms × 4B = 124B, padded to 128B power-of-2;
  stride = `tri << 7`).
- **Documentation**: Added `docs/07_tbr.md` — full TBR architecture chapter covering two-pass
  design, BorgBinner, FSM state table, DRAM layout, hardware component diagram, driver API, and
  performance characteristics.
- `make test-all` green (Verilator triangle + vkcube pixel-perfect); vk_cube renders correctly.

#### ✅ 32.5 vkcube Lighting Fix & PicoIce Updates — 2026-05-06

- **`vkcube` Lighting Fix**: Negated the light direction constants in `borg_vkcube.c` so the light
  correctly illuminates camera-facing faces instead of back-facing ones.
- **PicoIce Excluded from CI**: Temporarily disabled PicoIce tests in `make test-all` and removed
  its `HAND_CHISEL` inclusion since `BorgTextureUnit` overflows the iCE40 5280 LCs limit. The
  primary target is now `BorgConfig.Large` (Sim/ULX3S).

#### ✅ 32.6 Rendering Pipeline Synchronization & Simulator Parity — 2026-05-06

- **Pipeline Drain Gating**: Wired `BorgRasterizer.io.dispatcherPhase` (idle state) back to
  `BorgSequencer` to fix race conditions. The flusher and DMA uniform loader now wait for
  `dispatcherIdle` to ensure in-flight shader writes finish before context switching.
- **Lint Cleanups**: Fixed a Verilator `UNUSEDSIGNAL` in `BorgDMA.sv` (forced explicit 6-bit slice)
  and a Chisel `W004` index width mismatch in `BorgSequencer.scala`.
- **Simulator Parity**: Extracted shared app settings into `simulation/common/sim_app_config.h`.
  Both Verilator and Arcilator now use identical camera rotation angles for `vkcube`, resulting in a
  100% pixel-perfect output match between the two simulators and the golden reference.

---

### Step 36 — ASIC Area Reduction & Tapeout (Target: TTIHP26b, September 2026)

> **Shuttle decision**: TTSKY26b closes 2026-05-11 (5 days). The design at 161%
> utilisation on 8×4 cannot be fixed in time — Phase 1+2 reach ~79% (routing gamble)
> and Phase 3 (custom FMA) alone takes 4–5 days. **Target TTIHP26b (Sep 2026)**
> instead: 4 months to implement all phases, validate gate-level simulation, and
> submit with confidence. IHP also provides silicon-proven 1024×8 SRAM macros.
> The Phase 1+2 work begun now is 100% reusable for IHP.

#### Background: Root Cause Analysis (2026-05-06)

Post-synthesis area: **1,104,576 µm²** (GPL placement). 8×4 usable: 685,137 µm².
Current utilisation: **161%** — fails at global placement.

**73% of the design is `SyncReadMem` synthesised as DFF arrays** by LibreLane's
`memory_map` pass. Sky130 TT has no SRAM macros; IHP has confirmed 1024×8 macros.

| Memory | Bits | DFF Area | % of design |
| --- | --- | --- | --- |
| `coordLutX` (BorgCore) | 8,192 | 174K µm² | 15.8% |
| `coordLutY` (BorgCore) | 8,192 | 174K µm² | 15.8% |
| `countMem` (BorgBinner) | 10,240 | 218K µm² | 19.7% |
| `instructionMemory` | 1,792 | 38K µm² | 3.5% |
| `uniformMem`, `rgbzMem`, regFiles, rcp, etc. | 4,398 | 94K µm² | 8.5% |
| **TOTAL memory** | **32,814** | **698K µm²** | **63.2%** |

> **Die sizes**: IHP and Sky130 use **identical** 8×4 block dimensions on TT
> (1724.16 × 710.64 µm, confirmed from `tt/tech/ihp-sg13g2/def/tt_block_8x4_pgvdd.def`).
> IHP's advantage is SRAM macros and more relaxed timing, not a larger die.

#### Utilisation Projections

| Step | Est. Area | 8×4 Util (Sky/IHP) |
| --- | --- | --- |
| Current | 1,104,576 µm² | 161% ✗ |
| +OPT-1: coordLut → arithmetic | 756,424 µm² | 110% ✗ |
| +OPT-2: countMem → DRAM | 538,517 µm² | **79%** ✓ |
| +OPT-3: custom FP16 FMA | 458,517 µm² | **67%** ✓ |
| +OPT-4: ASIC config + cleanup | 438,517 µm² | **64%** ✓✓ |
| +OPT-5: shrink IMEM/uniforms/regs/rcp | ~388,000 µm² | **57%** ✓✓ |

---

- **OPT-1: Replace `coordLutX`/`coordLutY` with combinational arithmetic** ✅ (2026-06-01, `0e1519b`)
  *(`pixelToFP16Half` in `BorgCore.scala`; −31.5% area)*

  Both 512×16 `SyncReadMem` tables map pixel index `x` → FP16 pixel centre `x + 0.5`.
  They were added to save ~100 FPGA LUTs but cost 348,152 µm² as DFFs on ASIC.
  Replace with a 10-bit CLZ (count-leading-zeros) + 10-bit barrel shifter (verified
  correct for all 512 entries):

  ```scala
  val = 2*x + 1            // odd integer 1..1023
  msb = leading_one_pos(val)
  fp16 = ((msb + 14) << 10) | ((val << (10 - msb)) & 0x3FF)
  ```

  New module `IntToFp16Coord` replaces both LUT instances; remove `lutInit` coord
  write port from `BorgCore` IO (already tied off in `Borg.scala`).
  Gate: `m test-all` green; `coordX`/`coordY` match LUT output for x ∈ 0..511.

- **OPT-2: Move `countMem` write-pointers to DRAM** *(−15 to −20% area, medium risk, ~1–2 days)*

  `countMem` (1024×10 DFF array, 218K µm²) tracks how many triangle indices have
  been written to each tile's DRAM bin list. It acts as a write-pointer array for Pass 1.

  **Universal approach:** Instead of storing the write-pointers on-chip as DFFs or
  SRAM macros, allocate a 2 KB region at the start of the DRAM binning area to
  store the 1024 counts. When binning a triangle:
  1. Read the tile's current count from DRAM.
  2. Write the triangle ID to the tile's bin list in DRAM.
  3. Write `count + 1` back to the DRAM count region.

  Pass 2 then reads the final counts from this exact same DRAM region. This triples
  the DRAM bandwidth used by the binner, but completely eliminates the 218K µm²
  array from the chip on *both* Sky130 and IHP PDKs.

  Gate: `m test-all` green; binner integration test passes with correct per-tile counts.

- **OPT-3: Custom FP16 FMA — strip IEEE-754 special cases** *(−7% area, medium risk, ~4–5 days)*

  HardFloat `MulAddRecFN_e5_s11` implements full IEEE-754 (NaN, ±∞, subnormals,
  all rounding modes). The GPU never generates these — all values are bounded
  screen-space coordinates. A stripped FMA (normal numbers only, round-to-nearest,
  flush-to-zero on underflow) should be 2–3× smaller.
  New `BorgFp16Fma` Chisel module; keep HardFloat behind a config flag.
  Gate: `m test-all` 100% green; pixel-perfect parity with `BorgCoreTests`.

- **OPT-4: `BorgConfig.ASIC` + ASIC-specific cleanup** *(−2% area, low risk, ~2–3 hours)*

  Add `BorgConfig.ASIC` (`hasImemMmio=false`, `hasCoordLutArith=true`,
  `hasExplicitSRAM=true` for IHP). Wire `gds-sky130` / `gds-ihp` Makefile targets
  to use it. Gate: GDS build uses `BorgConfig.ASIC` without regression.

- **OPT-5: Shrink remaining small memories** *(−5% area, low risk, ~1 day)*

  | Memory | Change | Savings |
  | --- | --- | --- |
  | `instructionMemory` (56×32) | Reduce to 32 entries | −16K µm² |
  | `uniformMem` (64×16) | Reduce to 32 entries | −11K µm² |
  | Register files A/B/C (32×16 each) | Reduce to 16 registers | −16K µm² |
  | `rcpLutA/B` (33×10 each) | Replace with Newton-Raphson combinational | −7K µm² |

  Gate: `m test-all` green; shaders using registers 0–15 unaffected.

#### Utilisation After Each Step

> Both PDKs (IHP and Sky130) have identical 8×4 die dimensions on TT. Because OPT-2 now moves
> `countMem` to DRAM completely, the area footprints and savings are identical for both PDKs. ✓ =
> routable (≤80%), ✓✓ = safe (≤65%), ✗ = fails placement.

| Step | Est. Area | 8×4 Util (Sky/IHP) |
| --- | --- | --- |
| Current | 1,104,576 µm² | 161% ✗ |
| +OPT-1: coordLut → arithmetic | 756,424 µm² | 110% ✗ |
| +OPT-2: countMem → DRAM | 538,517 µm² | **79%** ✓ |
| +OPT-3: custom FP16 FMA | 458,517 µm² | **67%** ✓ |
| +OPT-4: ASIC config + cleanup | 438,517 µm² | **64%** ✓✓ |
| +OPT-5: shrink IMEM/uniforms/regs/rcp | ~388,000 µm² | **57%** ✓✓ |

Both PDKs reach the safe 8×4 threshold after OPT-4.

#### Implementation Schedule

```text
Now (before May 11):  OPT-1 + OPT-2  →  m test-all  →  synth check
                      (work reusable for IHP regardless of submission)

Jun–Aug 2026:         OPT-3 (custom FMA)  →  m test-all  →  make gds-ihp
                      OPT-4 (ASIC config) →  make gds-ihp  →  check util
                      OPT-5 (shrink mems) →  m test-all  →  make gds-ihp

Sep 2026:             Gate-level simulation  →  submit TTIHP26b 🚀
```

---

## Step 35 — BorgTextureUnit L2 Cache

**Motivation**: The Step 34 FTEX implementation uses an `en` gate in
`BorgShaderDispatcher` to return `(1.0, 1.0, 1.0)` for non-textured draws
instead of fetching from DRAM. This works but is architecturally unclean: it
conflates a software binding policy with hardware fetch logic.

The correct long-term design (standard for all real GPUs) is a **tiny L2 texture
cache** in `BorgTextureUnit`. This makes even a "white default texture" approach
free (100% hit rate for any constant-address access), and improves real texture
fetch performance via Morton-locality hits. The `en` gate can then be retired.

### Step 35.0 — Cache Design

- **Direct-mapped, 4-entry** cache: 4 × (16-bit tag + 3 × 16-bit RGB) = 28 bytes
  per entry → ~112 bytes total. Fits in FPGA logic (no dedicated BRAM needed).
- Tag = Morton index bits [15:2] (4 entries indexed by bits [1:0]).
- On hit: return cached RGB in 1 cycle (zero DRAM overhead).
- On miss: fetch from DRAM, fill cache line.
- Invalidate on `io.texConfig` change (new texture bound).

### Step 35.1 — White Default Texture

- Reserve `TEX_WHITE_ADDR` in DRAM layout (4 bytes, initialized in `borgCreateDevice`).
- `borg_clear_texture()`: points `tex_config` to `TEX_WHITE_ADDR` (en=true, 1×1).
- Remove `en` gate from `BorgShaderDispatcher` — FTEX always goes through cache.
- Non-textured draws: UV=0 → Morton=0 → cache hit → white → `vertexColor`.

Gate: all hardware tests pass; `vkcube` and `triangle` render correctly;
      Verilator shows ≥50% reduction in DRAM reads for non-textured frames.

---

### ⏳ ULX3S Hardware Bringup

- **ECP5 synthesis flow** ✅ — `.lpf` pin constraints, `nextpnr-ecp5` Makefile target,
  Yosys elaboration clean for ECP5.

- **~~Enable DMA~~** ✅ — `hasDMA=true` + `hasImemMmio=false` already set in `BorgConfig.ULX3S`
  (Step 27.2). Firmware DMA wrappers (`dma_load_shader`/`dma_load_uniforms`) ready (Step 26.4).

- **~~Enable HW Flusher~~** ✅ — `hasFlusher=true` already set in `BorgConfig.ULX3S` (Step 27.2).
  Firmware auto-detects via `FLUSH_BUSY` bit — no code change needed.

- **Hardware validation of Steps 28–31** on ECP5.

---

### Step ULX3S-1: Onboard SDRAM Verification ✅ (2026-05-08)

The ULX3S v3.1.8 carries an **IS42S16160G-7TL** (32 MB, 16-bit wide, −7 speed grade).
Verified using the `sdram_pnru` controller from `ulx3s-misc` with the `ecp5pll` wrapper
(25 MHz in → 125 MHz core / 125 MHz @90° for SDRAM clock).

- **PLL + UART baseline** ✅ — 125 MHz PLL lock confirmed; `HELLO` printed over FTDI UART.
- **SDRAM init** ✅ — `sdram_pnru` completes 100 µs init sequence; `READY` confirmed over UART.
- **Single write/read** ✅ — Write `0xA5C3` to addr 4, read back: `PASS` confirmed over UART.
- Test source: `fpga/ulx3s/sdram_test/`

---

### Step ULX3S-2: SDRAM Stress Test

Walking-1s pattern across all 16 data bits and multiple row/bank addresses.
Verify that the SDRAM is reliable enough to serve as a GPU framebuffer.

- 16-address walking-1s write pass, then read-verify pass
- Report per-address `PASS` / `FAIL exp=XXXX got=XXXX` over UART
- Repeat continuously; zero errors required across 1 million cycles

---

### Step ULX3S-3: SDRAM Framebuffer Integration ✅ (2026-05-21)

Replace the QSPI PMOD memory path with onboard SDRAM for the ULX3S demo.
The tapeout design retains QSPI; this affects only `BorgConfig.ULX3S`.

> **As built** (diverged from the plan below): onboard SDRAM is driven by
> `SdramBackend` behind the existing `MemoryController` (no separate `sdram_pnru`
> module); the GPU/scanout arbiter is **priority-based** (`scanoutOwns`, GPU
> first) rather than round-robin; boot uses `FlashBootLoader` (flash 0x400000 →
> SDRAM 0x0), not a BRAM ROM; the framebuffer is **128×128 FP16, double-buffered**
> (bufs at SPI 0x85000 / 0xA5004), not 640×480 RGB565. `vkcube` renders correctly
> from SDRAM on hardware — proven by the live HDMI demo (Phase 3).

**Memory map (SDRAM, 32 MB):**

| Region | Size | Notes |
| --- | --- | --- |
| Framebuffer (640×480 RGB565) | 614 KB | 2 bytes/pixel |
| Tile lists (TBR binner) | 2 MB | bin_base |
| Triangle setup store | 128 KB | setup_base |
| Shader / descriptor area | 64 KB | vert/frag/setup shaders |
| Free | ~29 MB | — |

**CPU boot code:** embedded in BRAM as a hardcoded ROM (no QSPI needed at boot).
Small enough for demo firmware; full Linux boot still uses flash (Step 44).

- Update `BorgConfig.ULX3S` memory base addresses to point at SDRAM
- Replace `MemoryController` QSPI path with `sdram_pnru` arbiter
- SDRAM arbiter: round-robin between GPU write port and scanout read port
- Gate: `make vkcube` renders correctly in Verilator; SDRAM stress test passes on hardware

---

### Step ULX3S-4: HDMI/DVI Scanout via GPDI ✅ (2026-05-21)

Drive the ULX3S GPDI connector (HDMI-pinout DVI-D output) with a
TMDS scanout engine reading the SDRAM framebuffer.

**Pixel clock:** 25.175 MHz for 640×480@60Hz (standard VGA timing).
**TMDS:** 10× pixel clock = 251.75 MHz via ECP5 ODDRX2 LVDS DDR output.
**Source:** adapt proven ECP5 HDMI core (e.g. `hdmi.v` from `ulx3s-misc`).

> **As built:** `HdmiScanoutFp16` drives GPDI TMDS at a 25 MHz pixel clock
> (sysClock, 640×480 timing), with the 125 MHz TMDS clock from the PLL. The
> framebuffer is read via a free-running **full-frame BRAM fill** from SDRAM
> rather than the planned "scanout-priority-during-scan / GPU-fills-in-blanking"
> arbiter (that scheme was superseded; the GPU/scanout arbiter is GPU-priority).

- SDRAM arbiter: scanout gets priority during active scan; GPU fills during blanking
- Display timing: standard 640×480@60Hz (800×525 total, 25.175 MHz pixel clock)
- TMDS encoder: 8b/10b + differential output on 4 ECP5 LVDS pairs (3 data + clock)
- Gate: solid-color test pattern visible on monitor before wiring to framebuffer

---

### Step ULX3S-5: Borg GPU Live Demo on Monitor ✅ (2026-05-22)

Full end-to-end: Borg GPU renders `vkcube` → SDRAM framebuffer → HDMI → monitor.
No host PC required after flashing the bitstream.

- GPU renders autonomously (Steps 30–32 sequencer)
- Scanout engine streams framebuffer to HDMI at 60 Hz
- `vkcube` spins in real time on the monitor

> Live cube on HDMI landed 2026-05-22 (`41c314f`); interactive **mouse** control
> was added 2026-06-02 (`1ea9ad4`) — see Phase 3 (HPG demo).

### Step Dependencies

### FPGA LC Budget (pico-ice, iCE40 UP5K — 5280 LCs)

| Step | Change | Est. LCs | Running total | Fits? |
| --- | --- | --- | --- | --- |
| Current (16.3) | — | — | 5268 | ⚠ |
| 17.1 (S4 RDL shadows) | Remove redundant FFs | **−15–20** | ~5250 | ⚠ |
| 17.2 (A4 nibble shifter) | ❌ abandoned | **−3** | ~5265 | ⚠ |
| 17.3 (remove C ext) | Delete RVC decoder | **−84** (actual) | **5184** | ✅ |
| 18 (SoC restructure) | Package move only | +0 | ~5184 | ✅ |
| 19.1 (MemCtrl extract) | GPU port mux | +5–8 | ~5192 | ✅ |
| 19.2 (sTexFetch FSM) | 1 FSM state + addr calc | **+64** (actual) | **5256** | ⚠ |
| 20 (IO bundle refactor) | Pure rename | +0 | **5280** | ⚠ |
| **21.0 (area opts)** | **O1+O5+O6+O7+O8** | **−89** | **5191** | ✅ |
| 21.2 (tex config MMIO) | RDL register | +10 | 5201 | ✅ |
| 22.0 (LUT recovery) | Remove MMIO paths | **−44** | 5157 | ✅ |
| 22.1 (DMA FSM) ✅ | FSM + addr counter | +25 | 5182 | ✅ |
| 23 (unified runtime + tex) | Makefile + tex unification | +0 | 5182 | |
| 24 (MemCtrl rearch) | Unified arbiter logic | +0 | 5197 | ✅ |
| 25 (write path + decoupling) | GPU write + architecture | +15 | 5212 | ✅ |
| 26 (DMA firmware + LUT) | Remove MMIO paths | **−44** | 5168 | ✅ |
| 27 (multi-target dir) | Directory restructure | +0 | 5168 | ✅ |
| 29 (vert seq + tri setup) | Unified FSM | +45 | 5257 | ✅ |
| 30 (pipeline integration) | Wiring + control | +15 | 5272 | ✅ |
| 31 (multi-triangle) | Descriptor reader | +10 | **5282** | ⚠ |
| **Margin** | | | **−2 LCs** | |

- O4: Direct tile buffer write (−40 LCs, medium risk)
- ~~O2: Remove `tex_uv` registers after Step 25 (−20 LCs)~~ — done in Step 26.5b (−36 LCs actual)

### BRAM Budget

| BRAM | Contents | Size | Count |
| --- | --- | --- | --- |
| regFileA/B/C | GPR copies (rs1/rs2/rs3) | 32×16-bit | 3 |
| instructionMemory | Shader IMEM | 56×32-bit | 1 |
| uniformMem | Uniform buffer (2 pages) | 64×16-bit | 1 |
| rcpLutA/B | Reciprocal LUT | 33×10-bit | 2 |
| rgbzMem | Tile buffer | 16×64-bit | 1 |
| **Total** | | | **8 / 30** |

### Development Platform Strategy

| Phase | Platform | Reason |
|---|---|---|
| Phase 2 (Steps 21–27) | **ULX3S** (ECP5-85K) | pico-ice removed 2026-06-16; ULX3S is sole active FPGA target |
| Phase 3 (Steps 28–31) | **ULX3S** (ECP5-85K) | Full design with GPU enabled |
| Phase 4–5 (Steps 32–41) | **ULX3S** or **Nitefury II** (Artix-7) | FP32 GPU, Vulkan conformance, DDR3/PCIe |
| Tapeout | **Tiny Tapeout** (IHP SG13G2, 32 tiles) | Full SoC fits in ~14 tiles |

| Resource | pico-ice | ULX3S (ECP5-85K) | Nitefury II (XC7A200T) | TT (32 tiles, IHP) |
| --- | --- | --- | --- | --- |
| Logic | 5,280 LCs | 84,480 LUT4s | 134,600 LUT6s | ~96K std cells |
| BRAM | 120 Kbit | 3,744 Kbit | 13,140 Kbit | SRAM macros |
| DSP | 8 | 56 | 740 | None (synth) |
| RAM | 8 MB QSPI | 32 MB SDRAM | 1 GB DDR3 | External QSPI |
| Toolchain | Yosys+nextpnr | Yosys+nextpnr | Yosys+nextpnr (F4PGA) | OpenLane |
| TT pin-compat | ✅ | Adapter needed | ❌ | N/A (is TT) |
| Phase 2 fits? | ✅ (99%) | ✅ (6%) | ✅ (2%) | ✅ (~8 tiles) |
| Full Vulkan? | ❌ | ✅ | ✅ | ✅ (~14 tiles) |

### ULX3S / ECP5 Integration

The ULX3S (Lattice ECP5-85K) is the natural stepping stone between pico-ice
and Nitefury. It uses the **same open-source toolchain** (Yosys + nextpnr)
and has 16× the logic, with 32 MB SDRAM on board.

| pico-ice (iCE40) | ULX3S (ECP5) | Function |
| --- | --- | --- |
| `SB_IO` (pin_type=0x29) | `BB` / `TRELLIS_IO` | Bidirectional QSPI data |
| `SB_HFOSC` (48 MHz / div) | `EHXPLLL` (25 MHz → 24 MHz) | Clock generation |
| Direct pin assignment | Direct pin assignment | QSPI control (CS, SCK) |
| PCF constraints | LPF constraints | Pin mapping |

| Scenario | Platform |
| --- | --- |
| Phase 2 (Steps 21–27), area-constrained dev | pico-ice |
| Phase 3 (Steps 30–34), CPU grows past iCE40 | **ULX3S** |
| Phase 3 with GPU enabled (doesn't fit iCE40) | **ULX3S** |
| Phase 4–5, PCIe host access, DDR3 framebuffer | Nitefury II |
| ASIC validation, nightly CI | OpenLane |
| Tapeout | Tiny Tapeout (32 tiles) |

### Nitefury II / LiteX Integration

The Nitefury II (Artix-7 XC7A200T) has 40× the logic of the pico-ice, 1 GB
DDR3, and PCIe Gen2 x4. LiteX provides the outer shell (clocks, DDR3
controller, PCIe bridge) while the Borg SoC runs inside unchanged.

| TT Pin | Nitefury Mapping |
| --- | --- |
| `ui_in[7]` (UART RX) | PCIe UART bridge RX |
| `uo_out[0]` (UART TX) | PCIe UART bridge TX |
| `uio[0]` (Flash CS) | QSPI flash on PMOD or emulated |
| `uio[1:2,4:5]` (SD0–SD3) | QSPI PSRAM emulator data |
| `uio[3]` (SCK) | QSPI PSRAM emulator clock |
| `uio[6]` (RAM A CS) | QSPI PSRAM emulator select A |
| `uio[7]` (RAM B CS) | QSPI PSRAM emulator select B |
| `clk` | LiteX system clock (24 MHz) |
| `rst_n` | LiteX reset controller |

- `SoCLogic` trait (Project.scala:71) — all SoC wiring is platform-independent
- `tt_um_gonsolo_borg` (Project.scala:338) — standardized 8+8+8 pin interface
- `HuttTop` — shows how to wrap `SoCLogic` for a

### Step 33: Fragment Interpolation (Hardware-Assisted)

Optimize shader interpolation path to utilize the hardware edge-equation signals for
perspective-correct barycentric weights.

### Step 33.5: 2×2 Quad Execution (dFdx / dFdy support)

Real mobile GPUs (Mali, Adreno, PowerVR) run the fragment shader on **2×2 pixel
quads** simultaneously, enabling screen-space derivative instructions (`dFdx`,
`dFdy`). The Khronos `vkcube` demo uses these to compute flat face normals from
position derivatives without storing per-vertex normals.

Borg currently processes one pixel at a time. Supporting quads requires:

- **Pixel iterator**: emit 4 pixels per step (2×2 Morton-aligned block)
- **Fragment shader**: run 4 instances per quad, share outputs between neighbours
- **Derivative instruction**: new `FDFDX`/`DFDY` ISA opcode = subtract adjacent
  GPR output across the quad boundary
- **Helper invocations**: pixels outside the triangle still run (for derivative
  correctness at edges), with their tile-buffer write suppressed

Area impact: approximately 4× the register file width, or a 4-lane SIMD
fragment path. Feasible on ECP5-85K (`BorgSize.Large`); out of budget on iCE40.

Gate: `dFdx(frag_pos)` produces the same result as the CPU-precomputed face
normal in the vkcube lighting test.

## Phase 3: HPG 2026 Demo

Target: **June – July 14, 2026** — High Performance Graphics 2026 runs July 17;
the flight departs July 14, so all demo work must land by **July 14, 2026**.

**Deliverable:** the Borg GPU rendering an interactive `vkcube` on a monitor over
HDMI from the ULX3S, rotation driven live by mouse, no host PC in the render
loop. ✅ *Working* — mouse-controlled rotating textured cube, committed
2026-06-02 (`scripts/mouse_rotation.py` → UART → ULX3S).

**Goal:** take the demo from a 2.8 fps proof-of-life to a smooth, presentable
real-time demo, and bank the CPU memory-subsystem groundwork the roadmap was
missing (it doubles as Linux-arc prerequisite work for Phase 4).

### Measured baseline (2026-06-02, ULX3S @ 25 MHz, 128×128 fb)

Per-frame phase breakdown via UART markers (`scripts/measure_fps.py`):

| Phase | Time | Cause |
| ----- | ---- | ----- |
| matrix (2 rotate + 3× `mat4_mul`) | ~140 ms | scalar FP16 via per-op GPU round-trip |
| clear + texture + lighting | ~74 ms | same |
| `draw_cube` (12 tris, CPU transform) | ~155 ms | vertex shader + perspective divide per vertex |
| present (GPU autonomous render) | ~66 ms | the only well-optimized stage |
| **frame total** | **~355 ms → 2.8 fps** | **CPU FP16 is ~82% of the frame** |

Root cause: every scalar FP16 op (`borg_fp16_mul/add/fmadd`) is a full GPU launch
(IMEM rewrite + pipeline reset + double busy-poll + ~6 MMIO round-trips). The
RV32I Hutt CPU has no hardware multiply and no cache, so it is *also* instruction-
starved by the free-running scanout fill on the shared SDRAM port. Phase 2 moved
the *per-pixel* loop into hardware; the bottleneck has since moved to the **CPU
geometry/transform** stage, which no earlier roadmap step covered.

### Step H1 — Firmware op-count reduction ✅ DONE

Specialize the constant scale (`s`) and translate (`tz`) matrix multiplies
(sparse: ~12 and ~4 ops vs 64 each); precompute `tz·s` once outside the loop.
Transform the 8 unique cube vertices once per frame instead of 36 (12 tris × 3).
Implemented in `borg_vkcube.c`: `mat4_mul_ts()` (sparse 16-op path), `cube_verts[8]`
dedup, and `ts` precomputed once at startup.

### Step H2 — FPU call optimization (touches shared `borg_fpu.c`) — SUPERSEDED

Preload FADD/FMUL/FMADD/FRCP once into the free IMEM region (offset 40+), one PC
per op; the per-op path becomes write-operands → START → poll → read, dropping
the per-op `RESET_PIPELINE`.
**Status:** not implemented — `borg_fpu.c` still rewrites the IMEM slot on every
call. However H5 (GPU vertex transform) eliminated the vast majority of scalar FPU
calls; the remaining matrix work is the sparse 16-op `mat4_mul_ts`. Impact is now
small (~1–2 ms), so this step is superseded and not worth the risk.

### Step H3 — CPU L1 instruction cache ✅ DONE

Small direct-mapped I-cache in the Hutt fetch path / `MemoryController`.
Removes the CPU as a per-cycle SDRAM requester → fixes instruction starvation and
decouples it from the scanout fill. Prerequisite for the Linux arc (Phase 4).
**Implemented:** `InstrCache.scala` (512-line direct-mapped cache), wired in
`Project.scala` and `MinimalSoC.scala`. `BorgConfig.Default` sets `icacheLines=512`.

### Step H4 — Scanout QoS / rate-limiter ❌ ABANDONED

Replace the full-frame BRAM fill's continuous `gpuMem.req` with a credit/budget so
it consumes *bounded* SDRAM bandwidth and yields to CPU + GPU.
**Abandoned:** ~6 attempts all deadlock the `gpuMem→Borg mmio.req.ready→CPU` path,
and the upside is zero: the priority arbiter already keeps scanout off the GPU's
SDRAM port. The stall is the GPU waiting on its *own* flush traffic, not scanout.

### Step H5 — GPU vertex-transform offload ✅ DONE

Move the MVP × vertex transform from the CPU into the sequencer's vertex shader so
the CPU only uploads the matrix uniform + raw vertices (the mobile-GPU approach).
**Implemented:** all 4 phases + depth fix committed; sequencer runs `seq_vert_shader`
per vertex, depth uses projected z in `clipRegs[v][2]`. Sim: 5.8 M cycles, correct
3-face silhouette. HW-verified on ULX3S.

### Stretch / nice-to-have for the talk

- [ ] Larger or higher-res framebuffer once bandwidth allows
- [ ] Bilinear texture filtering ([Step 34](#step-34-bilinear-texture-filtering)) if time permits

**Fallback:** the demo already works at 2.8 fps. H1 + H2 are firmware-only (no
bitstream risk) and alone should reach a presentable frame rate, so the demo is
safe to show even if the hardware steps (H3–H5) slip.

### Status update (2026-06-05) — burst-SDRAM done, H4 abandoned, reprioritized for Vulkan

- **H5 (GPU vertex-transform offload): DONE.** The MVP×vertex transform now runs in
  the sequencer; the CPU only uploads the matrix + raw vertices.
- **H4 (Scanout QoS): ABANDONED.** Gating the scanout fill deadlocks the gpuMem
  handshake (→ Borg `mmio.req.ready` sticks → CPU freezes) **and** has ~zero upside:
  the priority arbiter already grants the scanout SDRAM only when the GPU isn't
  requesting, so it never causes the stall. The "stall" is the GPU waiting on its
  **own** flush + dma SDRAM traffic, not scanout contention.
- **Burst-SDRAM (new, the real lever): DONE & HW-verified.** The flusher now streams a
  whole tile as one burst write instead of 48 single-word writes that each paid a full
  `req→ready` round-trip. Result on the board: **flush 62→30 ms, stall 103→44 ms,
  present 207→150 ms, 3.93→5.06 fps (+29%)**, zero pin-timing risk.

### Status update (2026-06-16) — borgvk working end-to-end, 8.1 fps measured

- **4-lane SIMT: DONE & HW-verified.** 2×2 quad fragment core (`fragLanes=4`),
  Phases 1–6 on `feat/custom-fp16-fma`; verilator-validated (triangle + vkcube
  goldens). ULX3S synth + flash confirmed working. Was 2.8 fps pre-SIMT.
- **Setup cache: DONE & HW-verified.** +17% fps by caching per-frame setup that
  doesn't change between frames.
- **borgc (nir_to_borg compiler): DONE.** 1028-line Rust compiler lowering Mesa NIR
  to Borg ISA: instruction selection, linear-scan register allocation, SPIR-B blob
  serialization. Wired into `borgvk_pipeline.c` at `vkCreateGraphicsPipeline`.
  vkcube shaders are compiled from SPIR-V at pipeline-create time — not hand-coded.
- **borgvk Phase A+B: DONE.** Unmodified `cube.c` (Khronos Vulkan-Tools) renders
  real geometry + LunarG texture + world-fixed lighting + gray background on ULX3S
  HDMI via the Mesa native ICD. Mouse rotation works via `scripts/run-vkcube.sh`.
- **H3 (I-cache): DONE.** `InstrCache.scala` wired into `Project.scala`; 512-line
  direct-mapped cache active in `BorgConfig.Default`.
- **H1 (sparse matrix + 8-unique verts): DONE.** See above.
- **pico-ice target: REMOVED** (2026-06-16). ULX3S is the sole active FPGA target;
  pico-ice scripts preserved in git history at tag `TinyTapeoutIHP26a`.
- **Measured: 8.1 fps** (2026-06-13, borgvk Vulkan path, ULX3S @ 25 MHz, 128×128).

#### Realistic ULX3S fps ceiling: ~10–15 fps @ 128×128

Stacking the full optimization set: command-buffer record-once + I-cache + M (CPU
47→~14 ms) → burst-reads + back-to-back flush → ~2 frag cores (frag 81→~50 ms) →
clock 25→~33 MHz → H5/double-buffer overlap ≈ **~13 fps**. Three hard walls cap it:

1. **Area** — each frag core is an FP16 FMA + HardFloat; the single-core GDS was ~107k
   instances vs the ECP5-85K's ~84k LUTs, so **~2 frag cores is the practical max**.
   That caps the biggest lever (frag is 54 % of present).
2. **Clock** — FPU Fmax ≈ 34 MHz post the FMA-pipeline fix; ~30–33 MHz is nearly free,
   but going higher needs deeper FPU pipelining.
3. **Per-pixel work is fixed** — only parallelism (cores) and clock move it.

**800×480 is display-only**, not an fps target: ~23× the pixels of 128×128 → frag ~23× →
fractions of an fps for shaded content. The smooth rotating-cube demo lives at 128×128.
Past ~15 fps needs a bigger FPGA / pipelined FPU / host CPU — a different board.

#### Vulkan-aligned next steps (each an fps win **and** a roadmap step)

The target is **Vulkan** Mesa + Linux, which reorders the levers:

1. ✅ **I-cache (H3): DONE.** 512-line direct-mapped cache in `BorgConfig.Default`.
2. ✅ **`nir_to_borg` backend (borgc): DONE.** Rust compiler wired into borgvk pipeline;
   compiles vkcube SPIR-V at `vkCreateGraphicsPipeline` time.
3. ✅ **borgvk end-to-end: DONE.** Unmodified `cube.c` renders via Mesa ICD on ULX3S HDMI.
4. **GPU command-buffer record-once** ⭐ — `draw_cube()` still re-records the full
   descriptor list every frame (~29 ms). Geometry is static; only the MVP uniform changes
   per frame. **Record once at startup, kick with updated uniform only** → `draw_cube`
   ~29→~5 ms. This is also the literal shape of `vkQueueSubmit` / DRM submit. Firmware-only,
   no bitstream change. (~1–2 days)
5. **RGB565 framebuffer** — halve SDRAM flush bandwidth (2 bytes/pixel instead of 4).
   Present is the bottleneck (SDRAM stall ~41 ms/frame); RGB565 directly attacks it.
   Requires bitstream + firmware change. (~1–2 days, ~10–15% fps gain)
6. **~2 frag cores** — the fps ceiling lever (frag is ~54% of present); area-limited,
   large effort, SDRAM contention. Post-HPG.
7. **M ext → D-cache → pipeline → CSRs → Sv32 MMU** — the Linux-boot ladder (Phase 4).

**Skip:** back-to-back-flush controller change (only ~+7% now that flush isn't the
bottleneck) and H2 FPU preload (superseded by H5 GPU vertex transform).

**Reality check:** Mesa-Vulkan on a soft RV32 @ ~30 MHz is slow regardless — the Linux/Mesa
milestone is "runs standard Vulkan," not an fps number. But Vulkan's explicit command-buffer
model is far lighter per-frame than OpenGL, so it's more viable on a soft CPU. The fps demo
stays bare-metal; both goals share the same command-buffer + CPU investments.

## Phase 4: Linux-Capable CPU

Target: **~Sept 2026** — expand the Hutt CPU to RV32IMA. Sequential after the HPG demo (Phase 3).

*Velocity note: Steps 1–20 completed in 27 days (Mar 19 – Apr 14). Phase 2
adds ~7 steps of medium-hard complexity (FPGA at 99%). Phase 4's bottleneck
is the Sv32 MMU (3–4 weeks alone). Dates assume current solo-dev pace.*

**2026-07-04 update — plan diverged from what was actually built.** Steps
40–44 below describe the *original* plan (RV32IMA + Sv32). What's actually
on `main` today is different: Hutt gained `xlen=64` support instead of the
M/A extensions — M-mode traps/CLINT, S-mode privilege, and an **Sv39** MMU
(not Sv32), all on RV64I (no M or A extension yet; see `docs/A3_hutt_cpu.md`
for the exact CSR/trap inventory). OpenSBI platform files + a Linux
defconfig + `make linux`/`make opensbi`/`make flash-linux` build targets
also landed. No boot had actually been attempted, though — first real
attempt started on branch `feat/linux-boot-attempt` (worktree
`Borg-linux`), which surfaced (and fixed) several from-scratch build bugs
in the existing OpenSBI/Linux scaffolding that nobody had hit yet.

**2026-07-13 update — Linux boots.** `feat/linux-boot-attempt` reached an
interactive shell prompt on real ULX3S hardware and in the Verilator
simulator (cross-validated at matching cycle counts), closing out the
original goal of Step 44 without ever needing the RV32IMA/Sv32 path Steps
40–43 below describe (RV64IA + Sv39, already on `main`, turned out to be
sufficient). Root cause of the boot hang: no hardware RNG on this
platform means the kernel's CSPRNG had no entropy source and stalled
indefinitely; fixed by seeding it from a device-tree `rng-seed` property
(`software/linux/borg.dts`), which the kernel already trusts by default —
no kernel config change needed. See `docs/A3_hutt_cpu.md` for the fix
mechanism and a related performance characteristic (`execve()` is slow on
this platform — VMA/page-table management under real SDRAM latency, not a
bug — while steady-state syscalls like `getpid()`/`mmap()` are cheap
enough for interactive use). This directly unblocks the "(4, later) a real
DRM/KMS kernel driver + Linux on the upgraded Hutt for on-device vkcube"
item noted in Phase 5's strategic reorder below — the Linux-capable SoC
build used for this boot is currently Hutt-only (no Borg/HDMI, an
isolation build for bring-up); merging Borg + HDMI into the same
Linux-capable SoC config is the next concrete step toward that driver
work, not yet started.

### Step 40: M Extension (Integer Multiply/Divide)

Add dedicated integer multiplier for MUL/MULH/DIV/REM.
Estimate: 1 week.

### Step 41: A Extension (Atomics)

LR.W / SC.W for Linux `futex` and spinlocks. Reservation register (32-bit
address + valid bit). ~100 LUTs. Reference KianV implementation.
Estimate: 3–5 days.

### Step 42: Boot no-MMU Linux

Intermediate milestone before full MMU. Estimate: 1 week.

### Step 43: MMU (Sv32)

Two-level page table walker, 4–8 entry TLB, `satp`/`mstatus` CSRs.
Intermediate milestone: boot no-MMU Linux first (~1 week).
~800–1200 LUTs — the most expensive single addition.
Estimate: 3–4 weeks.

### Step 44: Boot Full Linux

Kernel, device tree, rootfs on QSPI PSRAM (8 MB). Estimate: 1–2 weeks.

## Phase 5: Mesa Vulkan Driver

Target: **~Nov–Dec 2026** (~8–10 weeks). Write a Mesa Vulkan ICD for the
Borg GPU. This is a domain shift — Mesa/NIR/SPIR-V are a new codebase.
Expect 2–3 weeks ramp-up on top of implementation time.

### Implementation notes (2026-06-05, from a Mesa source study)

Mesa checked out at `/home/gonsolo/src/mesa/src`. Three findings shape the work:

1. **You write ~10 % of a Vulkan driver.** `vulkan/runtime` (~52k LOC) is free: all the
   `vk_*` base objects (instance/device/queue/command_buffer/pipeline/image/render_pass),
   entrypoint dispatch, sync (`vk_sync`/fence/semaphore/drm_syncobj), WSI swapchain/present,
   and **`vk_meta`** (generic clears/copies/blits via shaders). You subclass ~15 `vk_`
   objects + fill hardware hooks. Driver-specific surface ≈ **2–4k LOC** C + the shader
   backend.

2. **Model on `v3dv` (Broadcom/RPi V3D), not `panvk` or `nvk`.** v3dv is small (~17k LOC TBR
   core), single-generation, and tile-based: it serializes a Binning Control List + Render
   Control List at driver time and submits with one ioctl, then the GPU runs per-tile and
   stores the tile buffer. **Borg already does exactly this** (sequencer descriptors →
   autonomous TBR → tile flush), so the GPU command-buffer model is the literal `borgvk`
   submit path. Key files to mirror: `broadcom/vulkan/v3dvx_cmd_buffer.c`
   (`job_emit_binning_prolog` + per-tile RCL), `v3dv_cmd_buffer.h`, `v3dv_pass.h`,
   `v3dv_cl.h`, `v3dv_queue.c`. Avoid panvk (multi-gen genxml + CSF GPU-firmware command
   streams — antithetical to Borg's CPU-canned model) and nvk (NVIDIA immediate-mode).

3. **`nir_to_borg` (Step 46) is the long pole, ~5–7k LOC.** `spirv_to_nir` is free
   (`compiler/spirv` via `vulkan/runtime/vk_nir.c`). Reuse ~90 common `nir_lower_*` passes
   (`nir_lower_to_scalar` is key for the scalar FP16 ISA) + 2–4 custom; then isel (NIR-walk)
   + linear-scan RA (32 regs, trivial) + a simple scheduler + emit. Model on
   `src/broadcom/compiler` (scalar; simpler than asahi). `software/borg/compiler/borg_backend.py`
   is a head start. The target is `nir_to_borg`, not the hand-written SPIR-B.

**Strategic reorder — no Linux-on-Borg needed for first Vulkan.** Don't gate Vulkan on
booting Linux on the soft Hutt CPU. Run Mesa + `borgvk` on the **host PC** and submit command
buffers to the FPGA over **USB** (ULX3S is USB-connected, like the pico-ice RP2040 host) —
Borg as an external Vulkan accelerator. Mesa's in-tree **`drm-shim`** runs a driver with no
kernel; point it at a USB transport (or the Verilator/Arcilator sim first). Milestones:
(1) `nir_to_borg` compiles vkcube's SPIR-V; (2) `borgvk` + drm-shim → simulator renders
vkcube; (3) drm-shim → FPGA over USB → **Vulkan vkcube on the board with Mesa on the host**
— the real demo, needing none of the Phase 4 Linux CPU work; (4, later) a real DRM/KMS
kernel driver + Linux on the upgraded Hutt for on-device vkcube. So Steps 45–49 below are
better done host-side first, with the kernel/on-device path as a separate later arc.

### Step 45: Minimal `vk_device` + `wsi_headless` ✅ (2026-06-16)

Headless rendering via `wsi_device_init()` + `force_headless_swapchain = true`
(`borgvk_wsi.c`). `vk_device_init()` real (`borgvk_device.c`).

### Step 46: Shader Compiler (NIR → SPIR-B) ✅ (2026-06-16)

`borgc` — 1028-line Rust compiler (`isel.rs`/`opt.rs`/`regalloc.rs`/`encode.rs`)
lowering NIR to Borg ISA: instruction selection, linear-scan RA, SPIR-B blob
serialization. Wired into `borgvk_pipeline.c` at `vkCreateGraphicsPipeline`.

### Step 47: Draw Path (`vkCmdDraw`) ✅ (2026-06-16)

Unmodified `cube.c` (Khronos Vulkan-Tools) renders real geometry + LunarG
texture + lighting via the Mesa native ICD on ULX3S HDMI. `borgvk_queue.c`
handles `VK_CMD_DRAW` via Mesa's generic `vk_cmd_enqueue_*` recording.

### Step 48: Texture Sampling (Software) ✅ (2026-06-16)

Verified against `borgvk`'s real source (2026-08-24) — see the Conformance +
Scale-Out phase below for what's still open beyond this baseline.

### Step 49: Vulkan CTS Subset — baseline only, real scope much larger than estimated

The 1–2 week estimate here significantly undersold the actual work. See the
**Vulkan Conformance + Scale-Out** phase below (added 2026-08-25) for the
real, spec-grounded scope: `dEQP-VK` category breakdown, confirmed hardware
gaps, and the 113-day tapeout-deadline framing this now has to fit inside.

## Phase 6: Mobile GPU Fidelity (Steps 34–39)

Target: **~Jan–Feb 2027**. Transition from "Autonomous Renderer" to a feature-complete
"Mobile-Class GPU" (Bilinear, Z-Buffer, Blending).

> **Not re-verified 2026-08-25**: Step 35 below ("Hardware Z-Buffer & Atomic
> Depth Test") appears to duplicate work already done in Step 12 ("Hardware
> Z-Buffer Unit ✅ 2026-04-07") much earlier in this document — this whole
> phase looks like it accumulated some drift/duplication over time and
> would benefit from a dedicated pass to reconcile against what's actually
> in the RTL today, which was out of scope for this update (see Phase 7
> below for what *was* re-verified against real source this session).

### Step 34: Bilinear Texture Filtering

Upgrade `BorgTextureUnit` and `TextureCache` to fetch 4 neighboring texels in a single
burst and perform hardware-weighted average. Eliminates pixelated "aliasing"
on magnified textures.

### Step 35: Hardware Z-Buffer & Atomic Depth Test

Expand `BorgTileBuffer` from 64-bit to 80-bit per pixel (RGBA + Z). Implement
hardware "Depth Pass" logic: fragments are only written to the tile buffer
if `fragment_z < buffer_z`. Eliminates the need for CPU-side triangle sorting.

### Step 36: Framebuffer Alpha Blending

Implement Read-Modify-Write (RMW) logic in `BorgTileBuffer`. Fragments can be
linearly blended with existing background pixels based on Alpha. Enables
smoke, glass, and transparency effects.

### Step 37: Integer ALU & Bitwise Ops

Add `IADD`, `ISUB`, `AND`, `OR`, `XOR`, `SLL`, `SRL` to the `BorgCore` pipeline.
Necessary for Vulkan integer address math and bit-packed data structures.

### Step 38: Multi-Lane SIMD (2–4 FMA Units) ✅ (2026-06-16, partial — quad only)

Implemented as `BorgConfig.fragLanes` (1 or 4, `Simt` config): a 2×2 pixel
quad executes the fragment shader in lockstep (`BorgLane` × `fragLanes`
instances in `BorgCore`), laying the architecture for `dFdx`/`dFdy`. ASIC
stays at `fragLanes=1` for area. HW-verified on ULX3S ("4-lane SIMT: DONE").
**Not done**: widening past 4, warp-level multithreading (multiple resident
lane-groups for latency hiding), or multi-**core** scale-out (independent
`BorgCore` instances) — those are real, separate, larger pieces of work; see
the Conformance + Scale-Out phase below for the current scale-out plan and
an honest sizing of each.

### Step 39: Second/Final Tapeout Submission

**Status (2026-08-25): active track is wafer.space (GF180MCU), not Tiny
Tapeout.** The `asic/wafer.space/` directory (vendored from wafer.space's
own `gf180mcu-project-template`) currently reuses the same
`generate_verilog` → `TTTop.scala` → `BorgConfig.Asic` RTL path as the
original Tiny Tapeout target — same core design, different shuttle/PDK.
**Real deadlines**: early-bird 2026-09-30, purchase 2026-12-09, submission
**2026-12-16**. The signoff flow (LibreLane/OpenROAD, GF180MCU) is
currently green: run
[`32849867662`](https://github.com/gonsolo/Borg/actions/runs/32849867662)
(2026-08-25) passed Antenna/LVS/DRC cleanly — 9.92 mm² die, 4.45 mm² core,
61.4% utilization, 0 setup/hold timing violations at any PVT corner, 2.76 mW
total power. See `docs/orconf2026/talk.tex` for the toolchain bugs (OpenROAD
GRT-0183, KLayout `.separation()` regression) hit and fixed along the way.
This is the near-term tapeout referenced by the Conformance + Scale-Out
phase below — whether a separate TTIHP26b submission is still planned is
not reflected in this document; treat wafer.space as the authoritative
near-term target until noted otherwise.

## Phase 7: Vulkan Conformance + Scale-Out

**This replaces the old estimate below wholesale.** "Full CTS pass in
3–4 weeks, Mesa handles most complexity" significantly undersold the real
scope — established 2026-08-25 by actually reading the Vulkan spec's
Required Limits table and vkQuake's real source, not by guessing. Kept the
original two lines as a `> superseded` note for the historical record:

> Superseded (was the whole of Phase 7): Target ~Mar–Apr 2027. Full CTS pass
> (~3–4 weeks); Mesa handles most complexity. Khronos conformance
> submission (~2 weeks): documentation + test results.

Deadline that shapes near-term sequencing: wafer.space tapeout submission
**2026-12-16** (see Step 39 above).

### Step 50: Hardware prerequisites for Vulkan conformance + vkQuake (do first)

Both Step 51 (conformance) and Step 52 (vkQuake) need the same underlying
hardware — pulled out as its own leading step so it's the first thing
worked on, not buried inside either narrative. Confirmed 2026-08-25 by
reading the Vulkan spec's Required Limits table
(`Vulkan-Docs` `chapters/limits.adoc`, no "unsupported" fallback listed,
i.e. not behind an optional feature bit) and vkQuake's actual source
(`~/src/vkQuake`), not by guessing.

**Reprioritized 2026-09-08 for the 99-day tapeout window** (today ->
2026-12-16 is exactly 99 days -- not a coincidence, that's the wafer.space
submission deadline below). Goal: spend the scarce RTL/verification days
only where a software path would either be infeasible or tank real
performance; leave everything else in firmware/driver/compiler, where it
can proceed in parallel without competing for tapeout time. "Software"
here always means *real Borg-hardware execution* via `borgc`/firmware/
`borgvk` -- never host-CPU offload (see item 7's `llvmpipe` rejection
above). The full per-item reasoning (including software-viability and
performance analysis) is below each item; this is the triage summary.

**Real hardware, competes for the 99-day RTL budget** (priority order):
1. **Item 6, FP32 shader arithmetic** (in progress, `feat/fp32-datapath`).
   No viable software alternative: Borg's ISA has no branches and no call/
   return, so soft-float would need full inline expansion at every
   operation site -- not just slow, likely infeasible within the
   instruction-memory budget (item 4) for any real shader. If FP32 FMA
   area ever threatens the 1x1 slot budget, time-multiplexing the
   existing FP16 FMA hardware across multiple cycles (trade latency for
   area, avoiding a full wide second FMA) is the fallback -- not needed
   today, Phase 0 already measures the current approach fitting at
   58-62% utilization.
2. **New: tile-buffer shader read-back port.** Not yet its own item below
   -- added here because it's the single highest-leverage piece of new
   hardware on this list. Exposing the *current* tile-buffer contents
   (color, Z, eventually stencil) as a shader-readable operand, alongside
   the existing Kill (r25) mechanism item 1 already built, turns three
   separate items -- 9 (alpha blending math), 10 (stencil op logic), 11
   (configurable depth compare) -- from fixed-function hardware into
   `borgc`-compiled shader code. Cheap: it's one more read path into
   memory the tile buffer already has to arbitrate reads for (the
   existing Z-test already reads Z every pixel); the incremental
   per-pixel cost of exposing color/Z as a read is small, not a new
   per-sample multiplier like MSAA's real cost driver.
3. **Item 3, multi-texture binding** — a small array of `baseAddr`
   registers plus a binding-index field on the FTEX instruction, not a
   second sampler. Cheap real hardware beats the software alternative
   (multi-pass: re-bin and re-rasterize the same geometry once per bound
   texture), which is a real, scene-complexity-scaling cost on a
   TBR architecture, not a bounded one.
4. **Item 7, graphics+compute queue** — real hardware per the explicit
   rejection of host-CPU dispatch above. Scoped as a `BorgSequencer`
   dispatch-indexing extension driving the *existing* ALU/register-file/
   uniform-bank by work-group ID instead of by rasterized pixel, not a
   second execution unit -- most of the actual compute work reuses
   hardware Borg already has.
5. **Item 8, framebuffer/image resolution ceiling** — real hardware, but
   the lever is just **more `maxBinTiles` SRAM** (area), not a redesign.
   The software alternative (multi-pass tiling: re-run the whole
   geometry/binning pass once per tile-batch) scales with scene
   complexity too catastrophically to call "real" performance, even
   though it would likely still clear CTS's generous per-test timeout on
   simple conformance content.
6. **Items 9 and 10's storage halves** — an alpha channel and a stencil
   plane in `BorgTileBuffer`/`ColorZ`/`ColorQuantize`. Unavoidably real
   regardless of where the blend/stencil-op *arithmetic* ends up (item
   2's read-back port), since there's nowhere to put the data otherwise.
7. **Item 14, depth/sampled-image format quantizers** — bounded, real,
   and cheap: the `D16_UNORM` depth quantizer follows the exact pattern
   `ColorQuantize.scala` already proved out for color; the texture-side
   `R8G8B8A8_UNORM` quantizer is a second, small, structurally identical
   unit (`ColorQuantize` itself doesn't cover it -- that's the tile-
   buffer/render-target side, not the texture-sampling side).

**Software/firmware, off the RTL critical path** (can proceed in parallel,
or after 2026-12-16 -- nothing here requires re-taping silicon):
- **Item 1's remaining half** (discard `borgc`/NIR lowering) — hardware
  primitive already shipped, only the compiler side is left.
- **Items 9/10's arithmetic halves** (blend math, stencil compare+op
  logic) and **item 11** (configurable depth compare) — all become
  `borgc`-compiled shader code once the read-back port above exists.
  Item 11 in particular is close to free: the hardware already reads Z
  every pixel for today's hardcoded compare, so moving the comparison
  into the shader doesn't add a read, just relocates where it happens.
  Vulkan bakes this state into the pipeline object at creation (not
  per-draw dynamic branching in core 1.0), so `borgc` can emit a
  different flattened epilogue per PSO -- no runtime branch hardware
  needed.
- **Item 12, indexed + instanced draw** — **reclassified 2026-09-08**:
  `borgvk` already flattens indexed/instanced geometry into flat triangle
  lists before upload *today* (not hypothetically -- this is the doc's
  own prior text, confirmed still true). Real index-buffer-read hardware
  in `BorgSequencer` would remove the vertex-duplication cost
  (2-6x typical for real meshes), but nothing here blocks conformance or
  vkQuake -- defer past 2026-12-16 and only build it if profiling shows
  it's a real bottleneck, rather than spending tapeout-window days on it
  now.
- **Item 13, push constants** — a driver convention over the *existing*
  uniform bank (reserve some slots, update via the existing write path).
  Likely zero new hardware.
- **Item 4, instruction memory capacity** and **item 5, minimum limits**
  — sizing/config/reporting, not hardware design; still need to be right
  before freeze, but not multi-day RTL work.

1. **Fragment `discard`** ✅ **hardware done (2026-08-26)**, compiler lowering
   still open. Structured control flow (`if`/`while`/`for`) is core
   GLSL/SPIR-V language, not an optional feature; `dEQP-VK.shaderrender/glsl`
   tests it as baseline. **Confirmed independently via vkQuake's simplest
   shader** (`world_common.inc`: `if (use_alpha_test && diffuse.a < 0.666f)
   discard;`) — not hypothetical, needed by real code today. Borg's compiler
   has **no branch support at all**: `borgc`'s own comment
   (`borgvk_compiler.c:103`) says *"Borg has no branches: flatten if/else
   into bcsel selects"* — which cannot express `discard` (it suppresses
   output, it isn't a value to select between).
   **Implemented**: rather than new branch hardware, `discard` reuses the
   existing per-lane fragment-output hardware-ABI convention (R=r26/G=r27/
   B=r28/Z=r29) with a new reserved **Kill=r25** register — any nonzero
   write to r25 during the fragment shader sets a sticky per-lane `killed`
   flag in `BorgShaderDispatcher`, gating tile write-back alongside the
   existing `inside_flag`/depth-test check (`zPass = inside_flag &&
   !killed && depth_pass`). No new ISA opcode, no new pipeline stage.
   Verified: 2 new Chisel tests, full `test-all` green, and a real
   wafer.space signoff run confirming negligible cost (+0.2pp utilization,
   +0.02 mW power, zero timing regression) — see Step 39 above.
   **Still open**: the `borgc`/NIR side that actually emits the discard
   condition to r25 (lowering `discard`/`discard_if` from real GLSL/SPIR-V)
   — the hardware primitive exists now, but nothing generates code for it
   yet. That's the remaining piece of this item, not the whole item.
2. **4× MSAA framebuffer support** ✅ **hardware done, merged to `main`
   (2026-08-31)**. `framebufferColorSampleCounts` must include
   `VK_SAMPLE_COUNT_1_BIT | VK_SAMPLE_COUNT_4_BIT` unconditionally (no
   feature-flag gate found in the spec table) — this item was newly
   identified 2026-08-25 by actually reading the spec, not previously on
   any roadmap. **Implemented**: per-sample tile buffer storage
   (`BorgTileBuffer`, one `SyncReadMem` per sample, sharing one 4-bit
   index), per-sample coverage test in `BorgShaderDispatcher` (exact FP16
   compare via sign-magnitude reordering — no adders, no rounding), the
   setup shader computes per-triangle sample deltas that `BorgSequencer`
   caches per-triangle (mirroring the existing `triHasUvs` 2-entry-cache
   pattern), and a serialized single-shared-`fp16ToUnorm` resolve in
   `BorgTileFlusher` to keep the extra converter hardware from being
   instantiated per-sample. Verified against a real captured-`borgvk`
   render and the full regression suite; gated behind `BorgConfig.samples`
   (`1` default/ASIC, `4` to enable) — `BorgConfig.Asic` still runs
   `samples=1`, so this has not gone to silicon yet. Real-ULX3S-hardware
   validation (`ULX3S.scala`'s `BORG_CFG` overridden to `samples=4`) is in
   progress as of this update, on top of the `samples=1` config already
   confirmed working end-to-end (real `cube.c` render via `borgvk`) on the
   same hardware the same day.
3. **Multi-texture binding** — `world.frag` alone needs three concurrent
   samplers (diffuse/lightmap/fullbright); `BorgTextureUnit.scala` has one
   `baseAddr` register (one bound texture at a time). Real for both
   conformance's descriptor-binding tests and vkQuake specifically.
   **Scoped 2026-09-08, not yet implemented** (learned from the read-back
   port's r21 register-collision mistake this same day -- audit real usage
   before assuming anything is free): giving FTEX a texture-select operand
   is not a simple "reuse a spare field" change. FTEX currently uses
   `encodeRType` (`Instructions.scala`) under `OPCODE_ALU`, where `funct7`
   (`BF_FUNCT7`, bits 31:25) already occupies the *entire* bit range that
   `BF_RS3` (bits 31:27) would need for a 3rd operand -- there is no spare
   field to reuse within FTEX's current instruction format, unlike the
   (also-occupied, this session confirmed) general-purpose register space.
   The real options: (a) move FTEX to the R4-type encoding FMA already uses
   (`encodeR4Type`, `OPCODE_FMA`, a small `funct2` instead of the full
   `funct7`), gaining `rs3` as a texture-select index at the cost of
   restructuring FTEX's decode (`BorgCore.scala`'s `flags.ftex := !flags.fma
   && f7op === Instructions.FUNCT7_FTEX.U` assumes the current ALU-opcode
   format) and coordinating with the `mesa`/`borgc` side that emits FTEX; or
   (b) a small array of `baseAddr` registers selected by something other
   than a per-instruction operand (e.g. a uniform-bank value, avoiding ISA
   encoding changes entirely, at the cost of an extra uniform-read
   indirection per texture switch). Neither is scoped in enough detail to
   implement blind; needs a real design pass before RTL work starts.
4. **Instruction memory capacity** — `cube.frag` already uses 59/64 words
   on the ASIC config; a real shader with fog math + multiple texture
   samples + spec-constant-driven variants will not fit the current
   64–72 word budget. Likely a config/sizing fix, not a redesign, but real
   capacity planning.
5. A handful of minimum limit/precision numbers (`maxColorAttachments`≥4,
   `subPixelPrecisionBits`≥4, `maxDrawIndexedIndexValue`≥2²⁴−1, various
   descriptor-count minimums) — need checking against Borg's current
   parameters; lower risk, mostly "make the number big enough."

**Added 2026-08-31**, cross-checked against the Vulkan 1.0 Required Limits /
Required Format Support tables and the local `~/src/VK-GL-CTS` mustpass
structure (which tests run unconditionally vs. behind a
`context.getDeviceFeatures().x` gate) — not guessed:

6. **FP32 shader arithmetic — likely the single largest remaining gap.**
   SPIR-V's baseline `Shader` capability (mandatory for *any* Vulkan
   implementation, no feature bit gates it) requires 32-bit int/float
   arithmetic; 16-bit float is the *optional* one (`shaderFloat16`/`Float16`
   capability). Borg's entire compute path — FMA lanes, register file,
   reciprocal/coord LUTs, tile buffer, uniform bank — is FP16-only, and not
   just as an unused config knob: `FloatConfig.FP32` exists
   (`FloatConfig.scala`) but is referenced only in one test, never wired
   into `BorgConfig.Default`/`.Asic`, and `BorgLutTables.scala`
   (`rcp_lut.hex`/`coord_lut.hex`) is sized and populated for FP16
   magnitude specifically — switching `fp` alone would not work. Depth
   *storage* doesn't need this (`D16_UNORM` alone satisfies the mandatory
   depth-only format); this is purely a shader-ALU requirement.
7. **Graphics+compute queue** — confirmed via the Vulkan spec (any
   implementation exposing `VK_QUEUE_GRAPHICS_BIT` must expose a queue
   family supporting `VK_QUEUE_COMPUTE_BIT` too, i.e. compute is not
   optional for a graphics-capable device) and the local CTS
   (`vk-default/compute.txt`: 60,811 unconditional test cases). **Real
   hardware, no host-CPU offload** — an earlier draft of this note proposed
   host-CPU `llvmpipe` dispatch to keep compute off the RTL critical path;
   that's rejected per explicit user decision (2026-09-08), not merely
   superseded -- see the `feedback_no_llvmpipe_compute` memory.
   **Investigated 2026-09-08**: the real blocker isn't a dispatch-
   sequencing mechanism (a `BorgSequencer`-style supervisor driving
   work-group IDs instead of triangles/pixels is a moderate, bounded
   addition on its own) -- it's that **Borg's ISA has no general memory
   load/store instruction at all**. Grepped `Instructions.scala`
   exhaustively: every existing op is FMA-family arithmetic, the
   fixed-position uniform-bank read (funct3-selected, not addressable per-
   invocation), FTEX (fixed texture fetch), or the fragment-output
   hardware ABI (fixed tile-buffer write) -- nothing lets a shader read or
   write an arbitrary DRAM address it computes itself, which is exactly
   what a compute shader's SSBO/image access needs to do anything useful
   beyond a fixed-function-adjacent trick. This matches (and sharpens) the
   "load/store instruction" item this doc already lists elsewhere as an
   out-of-scope Vulkan-conformance gap -- it's not a separate, smaller gap,
   it's the actual prerequisite for compute-queue support specifically.
   Building general load/store (ISA encoding, decode, address computation,
   a new DRAM read/write arbitration path) is likely bigger than the
   dispatch-sequencing piece it would unblock, and needs its own dedicated
   scoping pass before any RTL work starts here.

   **LOAD/STORE BUILT 2026-09-09** (commit `f7646a28`), so this item's
   stated prerequisite is met and what remains here really is the dispatch
   machinery. `LOAD rd, rs1` and `STORE rs1, rs2` address
   `LS_BASE + (rs1 << 2)`.

   The word-index form is forced, not chosen: at FP16 a shader register
   holds 16 bits and the address space is 25, so a register cannot carry an
   address. It lands on the right abstraction anyway -- `LS_BASE` is
   effectively an SSBO descriptor and the shader supplies the element index
   -- but at FP16 one binding is capped at a 64K-word window, and a shader
   needing two bindings at once has no way to express it. Multiple
   simultaneous bindings need either a wider register file (FP32, this
   branch) or a second base register. That is a real design question, not
   an oversight.

   Implemented as `wireMemStall`, structurally a copy of the FTEX stall
   FSM, which is what made it a day's work rather than a redesign. Freezing
   `busy_counter` at 4 means the lane's own ALU write-back (at 1) never
   fires, so `BorgLane` needs no decode for these ops at all.

   **Absent on purpose, and each is a real gap before compute can use
   this**: no coalescing (a 4-lane quad issues four separate single-word
   accesses -- the obvious first optimization), no bounds check against the
   binding size, no alignment fault (the shift makes misalignment
   unrepresentable instead), and no barrier or memory-ordering primitive.
   Accesses are in program order only because the core stalls for each one,
   which is stronger than Vulkan requires *within* an invocation and says
   nothing at all *between* them -- so `OpControlBarrier`/
   `OpMemoryBarrier` remain unimplementable, and that blocks any compute
   shader sharing data across a workgroup.

   **CONTROL FLOW BUILT 2026-09-09** (commit `85839586`): `BRZ`/`BRNZ rs1,
   target`, absolute target packed into the unused rs2/rd fields. Loops and
   early exits are expressible for the first time.

   Branches redirect one shared program counter, so on their own they can
   only express control flow whose condition is quad-uniform; a violation
   sets a sticky STATUS bit (bit 6, `branch_divergent`) rather than
   producing a silently wrong image.

   **EXECUTION MASK BUILT 2026-09-09** (commit `00066a41`), which covers the
   divergent case properly rather than merely detecting it:
   `EXPUSH`/`EXELSE`/`EXPOP` predicate instead of branching -- both arms of
   an `if` run and masked lanes write nothing. Applied at BorgLane's
   write-back port, which is where registers, LOAD results and the fragment
   outputs all funnel through; masked lanes additionally skip memory
   accesses outright, so a masked STORE never reaches DRAM.

   The stack holds the ENCLOSING mask, which is what makes `EXELSE` exact
   (`M & ~C`, not `~(M & C)` applied to the full mask) -- inverting the full
   mask would re-activate lanes an outer `if` had masked off. Unbalanced or
   over-deep push/pop sets STATUS bit 7 (`exec_fault`).

   **Divergent LOOPS are the remaining control-flow case**: lanes exiting at
   different iterations need the mask plus a way to ask "is any lane still
   active" to decide the backward branch. That is one more instruction --
   a mask reduction -- not a redesign. Uniform loops work today, divergent
   `if`/`else` works now.

   Remaining ISA gaps after this, in rough order of what unblocks most:
   **barriers and atomics** (`OpControlBarrier`/`OpMemoryBarrier`, without
   which compute cannot share data across a workgroup -- now the single
   thing standing between Borg and a compute queue), a divergent-loop mask
   reduction, and multiple simultaneous load/store bindings.
8. **Framebuffer/image resolution ceiling** — `maxFramebufferWidth`,
   `maxFramebufferHeight`, and `maxImageDimension2D` must all be ≥4096
   unconditionally. **Partial step taken 2026-09-08**: `BorgConfig.Default`/
   `.Simt`'s `maxBinTiles` grown 1024→4096 (128×128→256×256 @ 4×4 tiles,
   4x capacity), a real, conservative, fully-tested increase -- backward
   compatible (`maxBinTiles` is a capacity ceiling, not a required
   resolution; the existing 128×128 demo content is bit-identical,
   confirmed via the unchanged `mill hardware.borg.test` pass and the
   vkcube golden-image render). Still roughly 256x short of the full
   4096x4096 Vulkan minimum, and going much further needs care: the
   per-buffer `tileWasDirty`/`tileIsDirty` dirty-bit arrays in
   `BorgTileSequencer` cost 2 flip-flops per tile, so the full requirement
   (1024x1024 = 1,048,576 tiles) would cost roughly 2M FFs -- not a number
   to pick without real synthesis data, unlike this session's 4096-tile
   step (verified functionally, not yet through synthesis either, but a
   small enough jump to be low-risk). The tile buffer is also
   BRAM-backed and DRAM-bandwidth-limited at real high resolutions (the
   same wall flagged in the earlier 800×480 fps analysis), so closing the
   rest of this gap for real use (not just CTS's generous-timeout
   correctness bar) likely still needs firmware-side multi-pass tiling on
   top of whatever capacity growth is affordable in hardware, not capacity
   growth alone -- see the Step 50 "Reprioritized" triage note at the top
   of this step for the full hardware-vs-software framing.
9. **Alpha blending** — mandatory core functionality (only
   `independentBlend`/`dualSrcBlend` are the optional extras, easy to
   mis-assume the whole feature is skippable). Borg has none — every tile
   write is an unconditional overwrite. A natural fit for the per-sample
   write-path pattern item 2's MSAA work just established in
   `BorgTileBuffer`/`BorgShaderDispatcher`. **Confirmed 2026-09-08**: this
   is two gaps, not one — `BorgTileBuffer`/`ColorQuantize`/`ColorZ` have no
   alpha channel at all (grepped, zero hits), so `R8G8B8A8_UNORM`'s
   mandatory `COLOR_ATTACHMENT_BLEND_BIT` support needs the storage/plumbing
   for a 4th channel added *before* any blend-math hardware is meaningful.
10. **Stencil test** — mandatory, no `VkPhysicalDeviceFeatures` gate found;
    no stencil concept anywhere in `hardware/borg/src/`. Same shape as item
    2's per-sample planes — a second plane alongside color/Z.
11. **Configurable depth compare op** — hardcoded `<` (LESS) at
    `BorgShaderDispatcher.scala:373`; Vulkan requires all 8 `VkCompareOp`
    values selectable. **Reprioritized 2026-09-08**: rather than an 8-way
    hardware mux, this becomes `borgc`-compiled shader code once the
    tile-buffer read-back port (see the triage summary above item 1) lets
    the shader read the current Z and do the comparison itself, reusing
    the existing Kill mechanism to fail the test. Near-free -- the
    hardware already reads Z every pixel for today's fixed compare.
12. **Indexed + instanced draw** — no index-buffer read path in
    `BorgSequencer.scala`, no `instanc*` symbol anywhere in
    `hardware/borg/src/`; `borgvk` currently always flattens geometry to
    flat triangle lists before upload, so this is new sequencer state
    machinery, not a rewrite of an existing path. **Reprioritized
    2026-09-08**: deferred past the tapeout -- the existing software
    flattening already works today, real hardware here is a performance
    optimization (removes 2-6x vertex duplication), not a conformance
    blocker. See the triage summary above item 1.
13. **Push constants** (`maxPushConstantsSize`≥128 bytes) — no push-constant
    path in hardware or `software/borg/`; shaped like the existing uniform
    bank, likely the smallest item on this list.

    **COMPILER-SIDE LOWERING BUILT 2026-09-10** (mesa commit `6d16b54f59c`,
    pushed to `origin/feat/fp32-datapath-borgc`): `borgc` now lowers
    `nir_intrinsic_load_push_constant` to a real `LOAD` instruction, reusing
    the same `LS_BASE`-relative word-addressed hardware built for the
    load/store item above rather than any new RTL. Each static push-constant
    word offset gets its own raw-integer word index pinned into a const GPR
    (`push_const_reg: HashMap<u32,u32>`, same const-GPR mechanism as the
    FP16-1.0/lightDir constants) and fed through `LOAD rd, rs1` — the
    dynamic-offset source NIR can also emit is not yet handled, only
    `.base()`-only static offsets.

    Verified structurally, not just by a clean compile: decoded the emitted
    `.borg` blob byte-for-byte for two different push-constant offsets and
    confirmed the pinned const-GPR value is the RAW WORD INDEX (not an
    FP16-converted float, which would be the wrong encoding for an address),
    plus a byte-identical regression check against the unaffected
    cube.vert/cube.frag compiles to confirm nothing else in the selection
    walk shifted.

    **Explicitly NOT built**: any of the `vkCmdPushConstants` driver/
    firmware plumbing this depends on end-to-end — no byte capture of the
    pushed range in `borgvk`, no float32→FP16 conversion (needed because the
    shader register file is still FP16 on `main`; moot once this branch's
    FP32 datapath lands), no DRAM staging area, and no code setting
    `LS_BASE` before dispatch so a compiled shader's `LOAD`s actually land on
    the right bytes. The compiler now emits the right instruction; nothing
    yet puts real data where it expects to find it.

**Not independently re-verified 2026-08-31** (flagged rather than guessed):
the exact mandatory depth/stencil `VkFormat` list (`D16_UNORM` alone for
depth-only, plus at least one of `D24_UNORM_S8_UINT`/`D32_SFLOAT_S8_UINT`
for combined depth-stencil) and the mandatory *sampled-image* format list
(e.g. `R8G8B8A8_UNORM`) checked against Borg's FP16-only internal texel
format — worth a dedicated follow-up pass rather than assuming either way.
One more gap in that same list, from `main`'s independent pass over
`formats.adoc` (2026-09-08) and not yet folded into any check above:
Vulkan also requires DEPTH_STENCIL_ATTACHMENT support for at least one of
`X8_D24_UNORM_PACK32`/`D32_SFLOAT` *depth-only* (i.e. independent of, and
in addition to, the D16_UNORM and combined-depth-stencil requirements
already covered). `D32_SFLOAT` would be a natural fit for Borg's FP-native
storage — "store Z as real FP32 instead of FP16" — but this branch's
scoping decision deliberately keeps the tile buffer FP16-native, so
satisfying it would mean either revisiting that boundary for depth
specifically or widening at the attachment boundary the way `Fp16Fp32`
does elsewhere. Not yet scoped further than that.

**Resolved 2026-09-08** (this branch, `feat/fp32-datapath`): built and
verified the actual `D16_UNORM` FP16<->UNORM16 conversion math
(`hardware/borg/src/DepthQuantize.scala`, same shape as the already-shipped
`ColorQuantize`, `DepthQuantizeTests.scala` 5/5 passing standalone) --
but discovered while looking for where to wire it in that this item's real
blocker isn't quantization math at all: **Borg has no depth-attachment DRAM
path of any kind today.** `BorgTileFlusher`'s own doc comment says it
outright -- "each tile fully on-chip, so DRAM never needs the depth value"
-- Z exists only transiently on-chip during one tile's rasterization Z-test
and is never flushed anywhere. Supporting `D16_UNORM` as a real, creatable,
readable/writable/copyable Vulkan image means building that DRAM
write/read path from scratch (a new DMA burst mechanism analogous to the
color flusher, real new hardware), not just plugging a quantizer into
existing plumbing. `DepthQuantize`'s conversion math is genuine, tested
groundwork for whenever that larger feature gets scoped -- not wasted --
but wiring it into `BorgTileBuffer` today would connect it to nothing.

**Built 2026-09-09** (commits `f72ad54` + `6c8b871`): that larger feature
is now done on the hardware side. `BorgTileFlusher` gained an optional
second DRAM burst carrying the tile's Z plane, quantized FP16 -> UNORM16
through `DepthQuantize`, behind a `hasDepthFlush` config knob. It is
folded into the existing flusher rather than built as a separate module
because `sFill` already reads all 16 tile entries for the colour burst and
each entry carries its own `.z` -- so depth costs one staging vector and
one burst state, not a second read pass over the tile SRAM.

The destination address needed no new register: **`FLUSH_ZB_BASE` (0x258)
had existed in the register map since Step 25.3h but was wired to
nothing** -- a leftover from a Z-flush that was planned and never built,
which is precisely why the flusher's own doc comment said "Z is not
written". `Borg.scala` now decodes it the same `nogen` way `FLUSH_FB_BASE`
already was, and gates the burst on `zbBase =/= 0`, so firmware that never
writes it gets the exact historical colour-only behaviour.

Not wired for `samples > 1`: the colour path resolves MSAA by averaging,
which is the wrong operation for depth (a specific sample, or min/max, is
a real semantic choice) -- a `require` makes that combination a build
error rather than silently wrong output.

**What remains for `D16_UNORM` is no longer hardware**: firmware must
allocate a depth buffer and write `FLUSH_ZB_BASE`, and `borgvk` must
report the format as supported. Both are software, in `software/borg` and
`mesa/`.

Same investigation found the `R8G8B8A8_UNORM` sampled-image half is
architecturally the opposite situation -- no new hardware needed.
`BorgTextureUnit`'s own doc comment specifies its DRAM texel layout: 8
bytes/texel (two 16-bit FP16 channels packed per 32-bit word). A real
`R8G8B8A8_UNORM` upload is 4 bytes/texel, one byte per channel -- a
completely different byte layout BorgTextureUnit doesn't read today.

**Corrected 2026-09-08 (later the same day)**: the software conversion this
note proposed building **already exists and is already working** --
`mesa/src/borg/vulkan/borgvk_queue.c`'s `send_texture_row()` reads the
app's real RGBA8 (`UNORM8`) texture, box-downsamples it, and normalizes
each channel to `[0,1]` float; `borgvk_serial.c`'s `send_tex_row()` then
converts those floats to FP16 via `f32_to_f16()` before shipping them over
the existing 0xAF wire packets. This is not new/proposed work -- it's how
every texture in the vkcube demo has been rendering the whole time this
project has existed. `ColorQuantize.dequantize8` was never actually needed
here (the C-side conversion is plain float math, not the RTL bit-trick
version built for area reasons). **What actually remains, if anything**:
this path forces every texture through a hardcoded `BORGVK_TEX_DIM=64`
downsample (`borgvk_private.h`) regardless of the app's real texture
size -- fine for the demo, but whether real `dEQP-VK` format/sampling
tests for `R8G8B8A8_UNORM` need arbitrary dimensions (not just this fixed
64x64 approximation) and whether `vkGetPhysicalDeviceFormatProperties`
correctly reports the format as supported are both still open, unverified
questions -- worth checking against the real CTS mustpass list before
assuming this item is fully closed, rather than assuming either way.

**Item 11 (configurable depth compare) DONE 2026-09-09** (this branch,
commit `a8f102c5`). New `depth_cfg` RDL register (`compare_op[3]`,
`write_en[1]`) threaded Borg -> BorgRasterizer -> BorgShaderDispatcher,
replacing the hardcoded `<`. `compare_op` uses the `VkCompareOp` enum
encoding verbatim so the driver passes the value through untranslated, and
the reset values (LESS, write-on) reproduce the historical hardcoded
behaviour exactly -- firmware that never writes the register is
unaffected. Tests sweep all 8 ops against `newZ <`, `==`, `>` `oldZ`.

`depthWriteEnable=0` is honoured at `samples==1` only. `TileWriteIO`
carries a single shared `data` for every covered sample (shade once,
broadcast), so preserving *per-sample* stored depth needs a per-sample Z
write mask on that port -- real port work, not a mux. MSAA keeps the
historical unconditional store rather than writing sample 0's old Z to
every sample.

**Item 9 (alpha blending) DONE 2026-09-09** (this branch, commits
`775926d9` hardware + `5d6f4379` integration, plus `e0826fb25a6` in mesa).
Two things worth recording beyond "it's built":

*It blends in UNORM8, not FP16.* The obvious implementation blends in the
FP16 the shader produces and costs eight FP16 multipliers. UNORM8 is not a
shortcut but the matching precision: the framebuffer format Borg actually
writes to DRAM is UNORM8, and the spec asks only for precision no lower
than the destination components'. It also removes every denormal/NaN case
from the blend path. A float attachment format would need the FP path --
Borg does not expose one. Both gates that keep this free are structural,
not aspirational: `hasBlend=false` emits no blend hardware at all (checked
against the emitted CHIRRTL, not asserted), and even in an enabled build
the runtime `enable` bit passes the fragment's original FP16 bits through
untouched, so a non-blended frame is bit-exact rather than merely close.

*The destination colour was already free.* `io.tileRead.data` is fetched
three cycles before `sTileWrite` for the depth test, so blending needs no
extra tile-buffer traffic -- only the equation.

Source alpha is a new ABI register r24, resetting to 1.0 and re-armed per
quad so existing three-component shaders still render opaque under
src-over. borgc emits it behind `BORGC_FRAG_ALPHA` (off by default:
turning alpha into a live output root stops the instructions computing it
from being dead code, growing every existing shader on a core with a hard
instruction-memory ceiling).

**Destination alpha was initially 1.0, not stored** -- a correct reading of
the spec for an alpha-less attachment format, but it made every
DST_ALPHA-family blend factor wrong when compositing into a translucent
buffer, with nothing to indicate it. **Closed the same day** (commit
`633b7dde`) with a real alpha plane, built to the same pattern the stencil
plane had just established: one 16x8-bit SyncReadMem per sample sharing
the colour plane's index, enable and clear, UNORM8 so nothing converts
between the plane and the blend unit. Everything defaults to opaque, and
here that default is load-bearing rather than cosmetic -- a 0 reset would
silently turn every existing scene transparent.

The plane is tile-local, which *is* the full correctness scope for Borg's
render model (clear a tile, blend every triangle binned to it, flush).
What remains for item 9 is only the DRAM half: exposing an alpha-carrying
attachment format an application can read back needs the flusher to carry
alpha, the same shape as the item-14 depth burst. Blending was initially `samples==1` only, the same
`TileWriteIO` limitation as item 11's `depthWriteEnable` -- one shared `data` broadcast to all
covered samples, so a per-sample destination could not be blended correctly through it. **RESOLVED
the same day** (commit `94b59eb0`), and worth recording how, because the obvious fix was the wrong
one.

Widening `data` to a per-sample Vec would need `samples` copies of the
blend equation (eight 8x8 multipliers each) and would edit every one of
the port's ~30 call sites. Serializing instead -- `sTileWrite` issues one
write per sample with a one-hot coverage mask and that sample's own
destination operands -- reuses the single blend unit and changes nothing
outside `BorgShaderDispatcher`. The read data was already all present:
`tileRead.data`, `stencilRead` and `alphaRead` are per-sample Vecs held
stable by the tile buffer's hold registers, so the extra samples cost
cycles, not reads.

This unblocked all four behaviours at once -- blending, stencil,
`depthWriteEnable` (which comes free once a write targets one known
sample) and any future per-sample colour op. It matters for conformance
rather than tidiness: Vulkan's `framebufferColorSampleCounts` must include
`VK_SAMPLE_COUNT_4_BIT`, so "blending only works at 1x" was a hole, not a
preference. Cost is `samples - 1` extra cycles per written fragment, paid
only by a build that enables one of these features -- plain 4x MSAA keeps
the single-cycle broadcast path, checked structurally (no `sampleCtr` in
its emitted CHIRRTL).

**Item 10 (stencil) DONE 2026-09-09** (this branch, commits `9b58264e`
test/op logic + the tile-plane integration that follows it). Stencil is
mandatory -- no `VkPhysicalDeviceFeatures` bit gates it -- and Borg had no
stencil concept anywhere.

The structural thing this item turns on is that stencil is not one test
with one outcome but a **three-way branch chosen by both the stencil and
the depth result**, and the buffer is written in all three arms --
including the two that kill the fragment. That is the entire point of the
feature: masking, outlining and shadow volumes all depend on the buffer
advancing on a fragment that never reaches the framebuffer. An
implementation that gates the stencil write on the colour write passes a
naive depth test and is useless for everything stencil exists for, so
`stencilWriteEn` is a signal of its own rather than sharing
`tileWrite.en`. Also note stencil is tested *before* depth but written
*after* the depth result is known, so the two cannot be split across
pipeline stages without carrying the intermediate decision along -- they
are evaluated in the same cycle here.

The plane is one 16x8-bit `SyncReadMem` per sample in `BorgTileBuffer`,
sharing the colour plane's index, enable and clear sequence, so a stencil
read arrives on exactly the same cycle as the colour/Z read the depth test
already waits for -- stencil costs the dispatcher no extra FSM states. The
ports are deliberately *not* fields on `TileWriteIO`/`TileReadIO`/
`TileClearIO`: those three are shared with the flusher and the MMIO poke
path, which would then have to agree on the flag just to stay
type-compatible with a plane only the dispatcher touches.

`VkCompareOp` is now a shared `CompareOp` object used by both the depth and
stencil tests. Vulkan uses one enum for both with identical semantics; two
copies of the 8-way mux would be two places for the operand order to drift,
and a reversed comparison shows up as subtly missing geometry rather than a
failure.

**One boundary remains** (the `samples==1` restriction that was here has
been lifted -- see item 9's per-sample-write note above, which covers
stencil too), and it is specific to stencil: **the back-face state is unreachable
today**. `BorgGeometrySequencer` culls back-facing triangles outright
before rasterization (the `setupRegs(6)` sign check), so every fragment
that reaches the dispatcher is front-facing and `frontFacing` is hardwired
true. Two-sided stencil needs configurable cull mode
(`VK_CULL_MODE_NONE`/`FRONT`/`BACK`, itself a Vulkan requirement Borg does
not currently meet) before it can do anything. The back-face registers and
datapath are carried through anyway so that lands as a wiring change rather
than a redesign -- **configurable cull mode is the natural next item**, and
it unblocks two-sided stencil as a side effect.

What remains for stencil beyond hardware: a real `D24_UNORM_S8_UINT` or
`D32_SFLOAT_S8_UINT` *attachment* also needs the plane flushed to and
reloaded from DRAM, the same shape as the depth flush built for item 14.
Within a single render pass the on-chip plane is already correct.

**Configurable face culling DONE 2026-09-09** (this branch) -- a gap this
list had not called out separately, found while wiring stencil. Vulkan
requires all four `VkCullModeFlagBits` values and both `VkFrontFace`
windings; `BorgGeometrySequencer` hardcoded "discard every triangle whose
signed-area sign bit is set", i.e. permanent `VK_CULL_MODE_BACK_BIT`, so
`VK_CULL_MODE_NONE` was unavailable. New `cull_cfg` register with the
Vulkan bitmask verbatim (bit 0 culls front, bit 1 culls back), so NONE and
FRONT_AND_BACK fall out of the same expression rather than needing their
own arms; reset 2 reproduces the historical behaviour exactly.

The winding bit is named `front_face_invert`, not `VkFrontFace`, on
purpose: **which of CLOCKWISE / COUNTER_CLOCKWISE the current setup
shader's winding actually corresponds to is unverified**, and guessing the
mapping would bake a coin flip into the register map. One two-triangle
experiment pins it down, after which the field can be documented as the
`VkFrontFace` bit it is. Flagged rather than assumed.

This also removes the *first* of the two blockers on two-sided stencil.

**Second blocker (facing bit reaching the dispatcher) DONE 2026-09-10**
(this branch). `BorgGeometrySequencer` now captures the same sign bit the
cull test reads (`setupRegs(6)`) into a `triIsBackFacing` register at the
moment it's computed, and packs it into bit 1 of the same DRAM word
`has_uvs` already occupies (word 31) at `sStoreSetup` -- no new DMA word,
no second store cycle. `BorgTileSequencer` restores it the same way it
restores `has_uvs`: from its 2-way setup cache on a hit, or from bit 1 of
the DMA snoop on a miss. The result threads up through
`BorgSequencer.frontFacingOverride` -> `Borg.scala` (`Mux(s.io.busy,
s.io.frontFacingOverride, true.B)`, the same busy/idle split
`texConfig.en` already uses) -> `BorgRasterizer.io.frontFacing` ->
`BorgShaderDispatcher.io.frontFacing`, replacing the `true.B` literal
`BorgStencil.evaluate` used to receive. `StencilConfig`'s separate
`front`/`back` op sets already existed (visible in the RDL registers) --
this was purely the missing runtime signal, not new stencil logic.

**Verified structurally, not behaviorally**: all 12 `BorgTilePathElabTests`
cases pass, including two that specifically exercise the new port chain
end-to-end (`hasStencil enabled` and `blend and stencil elaborate at 4x
MSAA`) and the disabled-build check confirming a non-stencil build carries
none of the new wiring. This catches the unconnected-port/width-mismatch
class of bug the whole file exists for, but does NOT prove the DRAM
round-trip produces the *correct* facing value for a real back-facing
triangle -- that needs a full two-pass render test of the same shape as
`BorgSequencerTests`' `covDelta_diagnostic_real_values`, and that suite is
currently unrunnable in reasonable time on this machine (a single test
sat 3461s without completing, per `BorgTilePathElabTests`' own docstring).
Flagged as open, not assumed passing.

**Texture/sampler work DONE 2026-09-09** (commits `b6a8891a`, `e996cb09`) --
this was the weakest block in the design at roughly 15%: one texel, no
weights, and clamp as the only addressing mode.

- **Bilinear filtering** (`VK_FILTER_LINEAR`, core, no feature bit). Four
  taps weighted in UNORM8, reusing BorgBlend's exact `round(a*b/255)` so the
  two units cannot round differently. UNORM8 is the matching precision
  rather than a shortcut: texels reach DRAM as FP16 but originate as UNORM8
  from borgvk's upload path, so quantizing each tap back is lossless for
  content that exists. Costs 8 DRAM reads per filtered sample (a texel is
  already 2 because of the packed layout) with **no coalescing**, even
  though a 2x2 footprint is adjacent in Morton order -- the obvious later
  optimization.
- **All four `VkSamplerAddressMode` values**. Power-of-two sizes make REPEAT
  a mask and MIRRORED_REPEAT a fold. Applied at BOTH coordinate sites --
  base and bilinear neighbour -- since wrapping only the base leaves a
  filtered sample across a REPEAT seam fetching a clamped duplicate instead
  of wrapping.

**One limitation recorded rather than discovered later.** The half-texel
offset (`u*W - 0.5`) is NOT applied: Borg's nearest path never applied it,
and adding it inside the change that introduces filtering would make any
regression impossible to attribute -- it belongs in coordinate generation
with its own golden comparison.

**Negative UV wrap DONE 2026-09-10** (this branch). The gap above --
wrapping ran on an already-unsigned texel index, so a negative UV
flattened to 0 (correct for CLAMP, wrong for REPEAT/MIRRORED_REPEAT,
which need the true negative value to fold) -- needed the signed
coordinate conversion this doc had already flagged as the fix, not a
change to `TexAddressMode` itself. New `Fp16ToSignedTexCoord`
(`TextureAddr.scala`) computes floor(value) as an 8-bit two's-complement
byte by negating the unsigned 8.8 magnitude when the FP16 sign bit is
set -- negating a fixed-point value this way produces floor(), not
trunc(), which is what makes UV=-0.3 land on a texture's LAST texel
under REPEAT rather than not wrapping at all. `TexAddressMode` gained an
explicit `negative: Bool` parameter (defaulting to the historical
`false.B`, so every other call site is provably unchanged) rather than
trying to infer sign from `raw`'s own bit pattern, which is a different
width at different call sites -- inferring it there risked misreading a
legitimately large positive value (the neighbour-tap path's `u8 +& dx`)
as negative. REPEAT/MIRRORED_REPEAT's existing bit-masking needed no
changes at all: `raw & (dim-1)` already computes the correct value mod a
power-of-two dim for a two's-complement pattern of either sign.

Caught and fixed during this same change, before it shipped: the new
`negative` handling initially overrode `log2Dim == 0`'s "unsized, don't
touch raw at all" contract (forcing a clamp to 0 even when unsized) --
would have broken the invariant an existing test explicitly checks for
every other mode. Fixed by gating the negative clamp on `unsized` too.

Verified behaviorally, not just structurally: 19/19 `BorgTextureUnitTests`
pass, including hand-derived REPEAT/MIRRORED_REPEAT/CLAMP expected values
for negative input and the `Fp16ToSignedTexCoord` conversion itself
(`-2.5 -> 0xFD`, `-8.0 -> 0xF8`, etc.), plus a full regression pass on
every pre-existing case in the same file.

**Still missing in this block**: mipmaps and LOD selection (the DDX/DDY
hardware makes the LOD computable, but a mip chain layout and trilinear
blending are real work), and the format matrix beyond the single FP16 texel
layout. Anisotropy is optional and should not get hardware.

**Two more mandatory gaps this list had never named, both DONE 2026-09-09**
(commit `26d87222`) -- found by walking `VkGraphicsPipelineCreateInfo`
field by field rather than working from the existing list, which is worth
repeating for the remaining state:

- **`colorWriteMask`** (`VkColorComponentFlagBits`). No feature bit; Borg
  wrote every channel unconditionally. It rides with the blend attachment
  state it belongs to, so it sits under `hasBlend`. Applied *outside* the
  `blendEnable` mux deliberately: Vulkan applies the write mask whether or
  not blending is on, and the channel-isolating passes it exists for
  typically run with blending off.
- **Scissor test.** Every graphics pipeline carries a scissor rectangle --
  there is no feature bit and no way to opt out of the state -- and Borg
  had none. Computed in `BorgRasterizer` where the per-lane screen
  coordinates are, folded in beside the depth and stencil results so a
  scissored-out fragment also performs no stencil operation. Bounds are
  half-open so `VkRect2D`'s `offset + extent` maps across unchanged, and
  *disabled* means everything passes, not the empty rectangle.

**Remaining known mandatory graphics state Borg still lacks**, from the
same walk -- listed so the next pass does not have to rediscover it:
`depthBiasEnable` with its constant/slope/clamp factors (slope needs
dz/dx,dz/dy, so it is not just an addend); primitive topologies other than
triangle lists (points and lines are mandatory); and multiple viewports/
the viewport transform being fixed in the setup shader rather than
programmable state. `depthBounds`, `depthClamp`, `wideLines`,
`independentBlend` and `dualSrcBlend` are all optional features Borg can
legitimately report unsupported -- **do not** spend hardware on those.

**The MSAA requirement that drove the above**: Vulkan's limits table
requires `framebufferColorSampleCounts` to include
`VK_SAMPLE_COUNT_4_BIT`, not just 1 -- which is what turned the
`TileWriteIO` shared-`data` limitation from a nice-to-have into a
conformance blocker, since blending, `depthWriteEnable`, stencil and the
colour path all have to be correct at 4 samples. Now resolved by
serializing the write; `hasDepthFlush` at `samples > 1` remains a build
error, but for an unrelated reason (resolving depth by averaging samples
is simply the wrong operation, and picking min/max/a specific sample is a
real semantic choice, not an implementation gap).

**Explicitly NOT here — pure performance, not correctness, deferred to
Step 53**: widening `fragLanes` *beyond* 4, warp-level multithreading,
multi-core scale-out. Neither Vulkan conformance nor vkQuake need any of
these; CTS checks correctness within a generous timeout, not throughput.

**Correction, 2026-09-05**: `fragLanes=4` itself is NOT one of these --
verified against `Vulkan-Docs`' `vk.xml` (`spirvcapability name=
"DerivativeControl"`, `<enable version="VK_VERSION_1_0"/>` with no
`feature=` gate, unlike e.g. `Geometry`/`Float64`): `OpDPdxFine`/
`OpDPdyFine`/etc. are unconditionally mandatory, and plain `OpDPdx`/`OpDPdy`
(what Borg already emits) don't even need their own capability, being part
of baseline `Shader`. Borg's dFdx/dFdy (`FUNCT7_DDX`/`FUNCT7_DDY`, already
used by `borgc cube.frag`) are hardwired to the 2x2 quad (`ddx = lane1 -
lane0`, `ddy = lane2 - lane0`) and only exist at `fragLanes=4`
(`BorgCore.scala`: "DDX/DDY are only emitted for the 4-lane fragment
core"). So `fragLanes=4` is required hardware, already built and already
in use -- not a droppable performance knob down to `fragLanes=1`.

**Deadline framing**: the wafer.space submission deadline (2026-12-16, Step
39) sets the outer bound for whatever hardware work lands before that
tapeout. Real risk: verification (hand-crafted/`borgc`-compiled test
shaders through Chisel unit tests + cocotb RTL sims, proving the new
hardware correct before freezing for fab) is real hardware-scope work, not
deferrable software — but is lighter than the full `borgvk` driver stack
and builds on existing `test-chisel-borg`/`test-cocotb-soc-borg-rtl`
infrastructure. Software/driver breadth (descriptor plumbing, format
tables, the bulk of CTS's combinatorial volume) can genuinely wait until
after submission, since none of it requires re-taping silicon.

### Step 51: Vulkan conformance (builds on Step 50)

Raise `borgvk`'s `dEQP-VK` CTS pass rate from its early baseline, ordered by
category from simplest (`api`/`info`) to most demanding
(`image`/`texture`/`synchronization`). **Key reframe (2026-08-25, from
reading the actual Vulkan spec, not recollection): conformance ≠ feature
completeness.** A device may legally report most "big" features unsupported
(`geometryShader`, `tessellationShader`, `sampleRateShading`,
`dualSrcBlend`, `logicOp`, `multiDrawIndirect`, `depthClamp`,
`depthBiasClamp`, `fillModeNonSolid`, `wideLines`, `largePoints`,
`alphaToOne`, `multiViewport`, `samplerAnisotropy`, all
texture-compression formats) and CTS *skips* those tests rather than
failing them. `subgroupSupportedOperations` baseline (Vulkan 1.1 core) is
just `VK_SUBGROUP_FEATURE_BASIC_BIT` — full ballot/shuffle/quad ops are
only required at higher, optional roadmap tiers. This legitimately shrinks
the hardware-required surface a lot, on top of what Step 50 already covers.

### Step 52: vkQuake as a real-world milestone (builds on Step 50)

Run vkQuake (`~/src/vkQuake`) as a real-world milestone beyond `vkcube`.
Gap analysis (2026-08-25, from reading vkQuake's actual source, not
generic assumption):

- **Hardware, real**: `discard`/masking, multi-texture binding, and
  instruction memory — all Step 50, items 1/3/4. vkQuake's simplest shader
  already needs `discard`.
- **Compute shaders — architecturally the biggest single gap, and real
  hardware work, per explicit user decision (2026-09-08).** `borgc`'s own
  comment (`borgvk_compiler.c:116`): *"anything else (e.g. compute) has no
  Borg slot."* `borgvk_CreateComputePipelines` is a stub; there is no
  `vkCmdDispatch` execution path anywhere. vkQuake leans on compute
  heavily by design: `skinning.comp` (GPU skeletal animation),
  `indirect.comp`/`indirect_clear.comp` (GPU-generated draw commands),
  `update_lightmap.comp`, `cs_tex_warp.comp` (the classic water/lava
  warp), `screen_effects.comp`. **Rejected resolution**: an earlier draft
  of this section proposed giving `borgvk`'s compute pipeline path a
  second NIR lowering target reusing Mesa's own `llvmpipe` NIR→LLVM CPU
  JIT, executing compute dispatches on the host CPU while vertex/fragment
  stayed on real Borg silicon. The user explicitly rejected this — compute
  must run on Borg hardware itself, not be offloaded to the host CPU. This
  is real, currently-unscoped RTL work (see Step 50 item 7 above), not a
  software-only problem kept off the critical path. Real remaining
  wrinkle, regardless of design: several compute shaders feed graphics
  stages directly (`skinning.comp` → `alias.vert`, `update_lightmap.comp`
  → `world.frag`'s `lightmap_tex`) — the dependency/scheduling story
  between compute and graphics work on the same core still needs a design.
- **Renderer defaults to advanced techniques** (WBOIT/MBOIT
  order-independent transparency, GPU-indirect draws) — `world.frag` has a
  plain non-OIT `#else` path, so a stripped-down bring-up is plausible;
  real engine-configuration work, not hardware.
- **Extension/feature negotiation** — vkQuake already mirrors back
  whatever the device actually reports (ray query, `independentBlend`,
  `samplerAnisotropy`, etc. are all conditionally enabled), so this is
  just correctly reporting what Borg doesn't have — software only.
- **Open, unverified** (flagged honestly rather than guessed): whether
  Borg's ISA needs hardware `exp()` or software emulation for
  `world.frag`'s fog term; whether `alias.vert` expects pre-skinned input
  from `skinning.comp`; whether cube-map sampling (`sky_cube.frag`/`.vert`
  use `samplerCube`) is supported at all — `BorgTextureUnit`'s Morton
  addressing is 2D-only as far as verified, cube-map support (or stubbing
  the skybox for a first bring-up) needs a decision before this is final.

### Step 53: Scale-out (performance, after Step 50–52)

Second Borg shader processor (N-way parameterizable, not hardcoded to two
cores), multi-core scaling experiments beyond two cores (verilator/
arcilator/ULX3S), shader pipeline performance work, an FP16 matrix-multiply
experiment, and a HyperRAM memory controller port. Explicitly a
*performance* axis, decoupled from Step 50's correctness-critical work —
see the "explicitly not here" note in Step 50.

### Step 54: Second/final tapeout on this track

Same wafer.space track as Step 39, run again once Steps 50–53 land, to
capture the conformance and scale-out work in silicon.

## Tile Budget Estimate

| Configuration | Tiles | Cost | Use Case |
| ------------- | ----- | ---- | -------- |
| Phase 1 (RV32I + Borg FP16 ALU) | 4×2 (8) | 515€ | Current tapeout |
| Phase 2 only (RV32I + autonomous GPU) | 4×3 (12) | 715€ | GPU autonomy, no Linux |
| Phase 2 + 4 (RV32IMA + autonomous GPU) | 4×5 (20) | 1115€ | Linux + GPU, target |
| Comfortable (room for Phase 6+) | 4×6 (24) | 1315€ | Full Vulkan + extensions |
| **Full Vulkan (FP32 + multicore)** | **4×8 (32)** | **1715€** | **Vulkan conformance target** |

## Hardware Resources

- **QSPI PSRAM**: 64 Mbit (8 MB) — sufficient for Linux + Mesa runtime
- **QSPI Flash**: 128 Mbit (16 MB) — kernel + rootfs + Mesa libraries
- **Display**: ULX3S → direct HDMI/GPDI scanout from SDRAM (no host in the render loop)

## Build Configurations

The design uses build-time Chisel parameters to select features per target.
The ULX3S (ECP5-85K) is the primary FPGA target; the TT ASIC is the
tapeout target.

### Configuration Profiles (Planned)

A future `BorgConfig` case class will parameterize feature inclusion at
build time. The envisioned API:

| | 🔧 Developer (ULX3S) | 🚀 Full Vulkan (TT/Nitefury) |
| --- | --- | --- |
| **FPGA** | ECP5-85K | XC7A200T / ASIC |
| **Cost** | ~$60 | ~$200 / 1715€ |
| GPU core | ✅ FP16 | ✅ FP32 |
| Rasterizer | ✅ | ✅ |
| Fragment shader | ✅ | ✅ |
| Tile buffer | ✅ | ✅ |
| Texture fetch | ✅ | ✅ |
| DMA engine | ✅ | ✅ |
| Auto sequencer | ✅ | ✅ |
| GPU DRAM write | ✅ | ✅ |
| Blending | ❌ | ✅ |
| CPU ISA | RV32I | RV32IMA |
| C extension | ✅ | ✅ |
| MMU | ✅ | ✅ |
| Linux | ✅ | ✅ |
| Vulkan conformant | ❌ | ✅ |
| **Est. LCs** | **~8,000** | **~36,000** |
| **Fits?** | ✅ (9%) | ✅ |

### How to Select a Configuration

```bash
# Developer config (ULX3S, ECP5)
make fpga-ulx3s CONFIG=developer

# Full config (Nitefury, simulation, or TT ASIC)
make asic CONFIG=full
```

## Design Principles

1. **One thing at a time.** Each step produces bit-exact golden output.
2. **Area-first, configurable.** Reuse the FMA; don't duplicate ALUs. Features
   that don't fit are build-time optional.
3. **Firmware fallback.** Hardware fast path for common case; CPU for edge cases.
4. **Free software only.** All tools are open-source: Yosys, nextpnr, OpenLane,
   Chisel, Mill. No vendor-locked toolchains.
5. **Accessible.** ULX3S (~$60) is the entry-level target.
