# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this
repository.

## Generative AI is read-only (since 2026-12-10)

In this repository and `mesa/src/borg`, do not write or edit code, tests, scripts, docs or commit
messages, do not commit, and do not suggest what to work on next. Read, explain, review, find bugs,
run tests, simulations, the board and the CTS, and report; throwaway scripts outside the repository
to run them are fine. See `docs/ai_policy.md`.

## What this repo is

Borg is an open-source GPU: a small RISC-V CPU driving the **Borg shader processor** (FP32 by
default since 2026-09-15) as an MMIO peripheral. The same Chisel source targets three back ends:

- **ASIC** via wafer.space (GF180MCU, 1x1 slot) — the Borg-only bridge top `BorgOnlyTop` in
  `asic/wafer/src/` (mill module `asic.wafer`), LibreLane flow in `asic/wafer.space/`
  (`make librelane`). Tiny Tapeout is retired; its SoC top lives on as `soc.QspiSocTop`
  (`hardware/soc/src/`), the harness for the cocotb SoC tests and `make lint`.
- **ULX3S** FPGA (Lattice ECP5-85K) — `fpga/ulx3s/`

The CPU has been **rewritten from TinyQV to a new core called Hutt** (`hardware/hutt/src/`). The
`hardware/tinyqv/` directory no longer exists; do not recreate it or its protocol.

## Build system layout

- **Top-level `Makefile`** orchestrates Chisel→Verilog emission, cocotb tests, lint, GDS, the docs
  book, and SystemRDL→Chisel register generation.
- **Mill** (`build.mill` + per-directory `package.mill`) drives Scala/Chisel compilation.
  `BorgModule` (in `build.mill`) is the shared trait — Scala 2.13, Chisel (version pinned by
  `chiselVersion` in `build.mill`). Modules are organized under
  `hardware/{borg,hutt,memory,peri,riscv,soc}` (`riscv`: the RISC-V base functions Hutt and Borg
  share), `fpga/ulx3s/soc` and `asic/wafer`. The simulation tops (`BorgDirectSimTop`,
  `MinimalSocSimTop`) live in `hardware/soc`.
- **Nix** (`flake.nix`) provides the full reproducible toolchain (firtool, Yosys, nextpnr,
  OpenROAD/LibreLane, RISC-V GCC, cocotb, PeakRDL, etc.). Enter it with `nix develop` before running
  anything below.
- **Per-board sub-Makefiles** (`fpga/ulx3s/Makefile`, `simulation/{direct,verilator}/Makefile`,
  `test/soc/Makefile`, `software/Makefile`) own their flow. The top Makefile forwards to them.

Verilog emission is gated by a stamp file (`.verilog_stamp`, `.verilog_stamp_ulx3s`) — Mill only
re-runs when Scala/RDL sources change.

## Common commands

```bash
# Tests
make test-all                   # quiet runner with ✓/✗ per suite (scripts/test_runner.py)
make test-chisel-borg           # Chisel unit tests for Borg FPU/pipeline
make test-chisel-core           # Chisel CPU tests — runs mill hardware.hutt.test (the Hutt core)
make test-cocotb-soc-core-rtl   # cocotb RTL tests for the CPU SoC — 5 tests, all passing
                                # (commit 1681e55)
make test-cocotb-soc-borg-rtl   # cocotb RTL tests for the Borg peripheral

# Run a single Chisel test class or method (via Mill testOnly + utest selector):
mill hardware.borg.test.testOnly borg.BorgTests
mill hardware.borg.test.testOnly borg.BorgTests -- borg.BorgTests.hw_flusher_autonomous
#   ^class glob               ^class to load        ^full utest dotted path after --

# Verilog generation (Chisel → SystemVerilog via firtool)
make generate_verilog                  # QSPI CPU SoC, QspiSocTop (CLOCK_MHZ=4)
make generate_verilog_ulx3s            # ULX3S full SoC (CLOCK_MHZ=25)
make generate_verilog_ulx3s_minimal    # MinimalSoC: Hutt + UART only, no Borg — fast iteration

# Lint
make lint                       # verilator --lint-only against the QSPI SoC (QspiSocTop)

# ASIC: wafer.space tapeout (full signoff, several hours -- run under systemd-run)
make librelane                  # GF180MCU 1x1 slot, BorgOnlyTop
make lint-wafer                 # verilator lint of the taped-out BorgOnlyTop1x1
make -C asic/wafer.space sim-link        # link tests through the real padring, RTL
                                         # (SLOT=1x1 default)
make -C asic/wafer.space librelane-synth # LibreLane up to Yosys synthesis only (~1.5 h)
make -C asic/wafer.space sim-link-synth  # same tests on the latest synthesis netlist
make -C asic/wafer.space sim-link-gl     # same tests on final/pnl (after a full run)

# Simulation: the unmodified vkcube on borgvk and the cycle-accurate Borg model (arcilator)
make build-vkcube && make -C simulation/direct
scripts/vkcube_host.sh                    # X window; DIRECT_BIN=simulation/direct/direct_sim_v
                                          # for Verilator
make -C simulation/direct golden          # first frame against simulation/golden/vkcube_00.ppm
JOBS=12 scripts/cts_par.sh 'dEQP-VK.api.smoke.*'   # CTS cases on the direct simulator

# FPGA — ULX3S (use the board-specific Makefile)
cd fpga/ulx3s && make load           # synth + P&R + load to SRAM (openFPGALoader)
cd fpga/ulx3s && make flash          # write to config flash
cd fpga/ulx3s && make tio            # open serial console on /dev/ttyUSB0
cd fpga/ulx3s && make minimal-boot   # build + flash minimal FlashBootLoader test
```

When a build needs the SystemRDL-generated register block, the top Makefile runs `make rdl` as an
order-only dep — usually you don't need to invoke it directly.

## Architecture (the parts that need cross-file reading)

### CPU ↔ peripheral fabric (Hutt + MemoryController + SoC)

`hardware/hutt/Hutt.scala` is a clean multi-cycle RV32I/RV64I core (parameterized via the `xlen`
constructor arg, default 32) with **Decoupled** instruction and data buses (`HuttInstrBus`,
`HuttBus` in `HuttBus.scala`). **Current split by target:** the QSPI SoC
(`hardware/soc/src/QspiSocTop.scala`, the cocotb SoC test harness), the wafer.space tapeout
(Borg-only bridge, no CPU at all), and the ULX3S FPGA vkcube path (`fpga/ulx3s/soc/src/ULX3S.scala`)
all use the RV32I default — RV64IMAC + Sv39 no longer fits the ECP5-85K next to FP32 Borg (see
`BorgConfig.scala`'s `maxBinTiles=4096` comment and `BorgTileSequencer`'s `tileDirtyMem` doc), so
`ULX3S.scala` dropped its `xlen = 64` override. The RV64IMAC + Sv39 + CLINT Linux-boot groundwork
(`software/opensbi/`, `software/linux/`) continues on the separate
`hardware/soc/src/MinimalSoC.scala` harness (`MinimalSocSimTop`/`MinimalSocRealSdramSimTop`,
`borg-minimal-linux.bit`), which still overrides `xlen = 64` and has no Borg peripheral to share the
chip with. The CPU's data bus is decoded against `SoCDecode` constants to route MMIO between SoC
inline registers, the user peripheral router, and the Borg peripheral bus.

`hardware/memory/src/MemoryController.scala` arbitrates the instruction port, the CPU data port, and
the GPU's `gpuMem` port across QSPI flash (`QspiBackend`) and SDRAM (`SdramBackend`) backends, with
a `FlashBootLoader` for cold-boot copy-in. The GPU port can be tied off (default in
`MinimalSoCLogic.wireGpuMem`) or driven by HDMI scanout in bring-up harnesses.

### Borg shader processor (the actual GPU)

Lives in `hardware/borg/src/`. `Borg.scala` is the top, with the in-tree FMA pipeline
(`BorgFma.scala`; FP32 by default, FP16 selectable), 32 registers, instruction memory, LUT-based
reciprocal, rsqrt and sRGB (`Fp16Special.scala`, `BorgLutTables.scala`), tile buffer with Z
(`BorgTileBuffer.scala`), the descriptor-based texture unit (`BorgSampler.scala`, see below),
rasterizer (`BorgRasterizer.scala`), and a 2-entry async command FIFO (`BorgCommandFIFO.scala`). The
CPU pokes it via the MMIO register block defined in SystemRDL.

### SystemRDL → Chisel + C headers

`hardware/rdl/*.rdl` is the **single source of truth** for the MMIO register layout. `make rdl`
runs:

1. `hardware/rdl/validate_rdl.py` (PeakRDL).
2. `hardware/rdl/generate.py` which invokes the in-tree **`PeakRDL-chisel`** submodule to emit
   `hardware/borg/src/generated/BorgGpuRegs.scala` and emits a C header to
   `out/hardware/borg/rdl/borg_regs.h`.

If you add or change a register, edit the `.rdl`, then re-run `make rdl` (or any target that depends
on `.verilog_stamp`).

### Memory layout

There is no GPU firmware: the serial vkcube demo was removed 2026-11-04 and `software/borg/` went
2026-11-05. The memory layout (GPU addresses and sizes shared by borgvk, borgc and `direct_sim`) is
`hardware/rdl/layout.txt`; `make rdl` generates `out/hardware/borg/rdl/borg_layout.h` from it next
to `borg_regs.h`. borgvk's `list.rs` builds the render lists while recording.

### ULX3S bring-up harnesses (the recent active work)

Multiple bitstream targets live in `fpga/ulx3s/soc/src/`: `ULX3S.scala` (full SoC),
`ULX3SMinimal.scala` (Hutt + UART, ~1.5 min build), `HdmiTestPattern.scala`, `HdmiSdramTest.scala`,
`CpuSdramHdmiTest.scala`, `SdramTest.scala`, `BootUartTest.scala`, plus per-target `Main` objects
emitted via `make generate_verilog_*` recipes. `fpga/ulx3s/debug/` holds further small
fast-iteration bitstreams. Use these to isolate bring-up issues without paying the full SoC's ~10
min synthesis cost.

### Clock frequencies

The **wafer.space tapeout clock is 5 MHz**, set only by `CLOCK_PERIOD: 200` in
`asic/wafer.space/librelane/config.yaml` — `BorgOnlyTop` has no clock parameter. `CLOCK_MHZ` is a
different thing: an elaboration parameter for SoC peripherals (UART baud divisor), read by the SoC
emitters — QSPI SoC default 4, ULX3S 25 (SoC) / 125 (HDMI). Override via the env var (e.g.
`CLOCK_MHZ=50 make generate_verilog`).

### Host Vulkan driver — `borgvk` (work in progress)

A real Mesa Vulkan driver (native ICD, modeled on v3dv) that runs the **unmodified** Khronos
`Vulkan-Tools/cube.c` (never patch or copy it) through the general draw path. Demo modes: (1) on the
host with the simulated GPU (`scripts/vkcube_host.sh`, done); (2) Linux on Hutt on the Nexys Video
with the Borg DRM driver; (3) the host driving the Nexys Video's Borg over USB (`BORG_HW_RAW`). Two
git submodules at the repo root, same pattern as `PeakRDL-chisel`:

- `Vulkan-Tools/` — upstream KhronosGroup, pinned; source of `cube/cube.c` (kept unmodified).
- `mesa/` — the `gonsolo/mesa` fork, branch `borg`; the driver lives in-tree under
  `src/borg/vulkan/` (added post-restart once the toolchain is in `flake.nix`).

borgvk compiles shaders with borgc (`src/borg/compiler/`), keeps device memory in a shared heap
(`docs/B13_device_memory.md`) and renders passes on `direct_sim` (`BORGVK_SIM_DIRECT`). `flake.nix`
carries the Mesa/Vulkan build deps (meson, ninja, vulkan-loader/headers, libdrm, spirv-tools,
x11/xcb).

## Draw front end (Vulkan geometry path)

`SEQ_TRIGGER` renders a whole draw in hardware: primitive assembly
(lists, strips, fans, indices, restart, instancing), one vertex-shader run
per triangle with `VertexIndex`/`InstanceIndex` in r30/r31, varyings written
with `SOUT` and read back with `FATTR`, 2D homogeneous setup in
`BorgSetupRom` (no clipping needed, corners behind the eye are exact), and
perspective-correct barycentrics from the draw raster ROM. It is the only
geometry path: the legacy per-triangle-descriptor path (`BorgGeometrySequencer`)
was deleted 2026-09-26, `borgc` compiles only for the draw front end (its
legacy ABI went 2026-10-12). `SEQ_TRIGGER` always renders a draw;
`DRAW_CFG.mode` now only picks the MMIO pixel path's program. Spec, ABI and a step-by-step "minimal
draw" recipe: `docs/B1_geometry_front_end.md`; working example: `BorgDrawTests.DrawRig`.

## Texture unit (Vulkan sampling)

`TEX rd, u, v, ctl` (with `TEXA` for layer/LOD/depth reference) samples
through descriptor tables in memory (`TEX_DESC_BASE`, `SAMPLER_DESC_BASE`):
any size up to 4096, mipmaps with implicit LOD, 51 formats, all address
modes and border colours, trilinear, compare, gather, texelFetch, offsets.
`BorgSampler` + `TexFormat`; spec and usage in `docs/B2_texture_unit.md`.
It is the only texture path: the legacy `FTEX` instruction and its
`BorgTextureUnit` (square power-of-two RGBA16F, Morton layout) were removed
2026-09-25, and R4-type funct2 = 1 is retired, never reused. borgc emits
`TEX` with a control word of 0 built in-shader (`FNEG`/`FSTEP` of r30), the
result block is r20–r23, and r23 is a constant register only in shaders that
never sample. borgvk writes the texture in place in device memory and puts
its texture and sampler descriptors in the draw's tables.

## Colour attachment formats (RAW)

Beyond R5G6B5/RGBA8/BGRA8 UNORM, every colour format is a RAW attachment
(`FlushFormat.RAW8/16/32/64/128`): the fragment shader packs the format into
r26 (and r27), and blends by reading the destination with `TLD`. RAW64
keeps its second word in the tile's extension plane (the multi-pass
accumulator on Wafer); RAW128 renders in two slices. Spec, per-format
compiler mapping and clears: `docs/B3_colour_formats.md`.

## MSAA and texturing status

4x MSAA hardware is implemented and verified (real captured-borgvk render, full
regression suite) on the **`msaa-hardware`** branch — not yet merged to `main`.
Root cause of the original broken attempt: `covDelta` (per-triangle coverage
deltas) was read live from a Pass-1-only staging register that Pass 2 never
refreshed (fixed with a proper per-triangle latch, mirroring the existing
`triHasUvs` pattern), and the Pass-2 setup reload still used the pre-MSAA
DMA stride/length after the Pass-1 store widened to fit `covDelta` (fixed by
splitting the reload into the original 32-word uniform-write transfer plus a
second, snoop-only transfer for `covDelta` — appending it to the first would
alias onto and corrupt the triangle's real uniforms, since BorgDMA's uniform
destination address is hard-truncated to 5 bits).

Texturing is `TEX`/`TEXA` only (see "Texture unit" above); the autonomous
single-texel fetch (`sTexFetch`) and then `FTEX` were removed. Texture
coordinates reach the hardware normalized.

## Heavy compute goes on the workstation, not this machine

`mill`, verilator/arcilator builds, and yosys synthesis must run on
`gonsolo-workstation` (reachable via Tailscale SSH) — never on the local
notebook. Toolchain quirks specific to that workflow:

- `direnv exec .` is required to get the nix devshell into a non-interactive
  SSH command (`ssh gonsolo-workstation 'cd ~/work/Borg && direnv exec . <cmd>'`)
  — a plain `ssh host 'cmd'` does not pick up direnv's PATH/env.
- Env vars like `BORG_TRACE=1` only take effect if Mill's persistent daemon is
  fresh — if a stale daemon is already running, the var never reaches the
  elaboration JVM. Kill it first (`pkill -9 -f mill.daemon.MillDaemonMain` —
  **never use `-f` on a pattern that also matches your own invoking command
  line**, e.g. `ssh host 'pkill -f mill.daemon...'`, or `pkill` kills the
  shell running the command and drops the SSH session).
- Mill's Verilog-emission stamp files (`.verilog_sim_stamp`,
  `out/hardware/borg/firrtl_sim/*.fir`) can go stale and silently skip
  regeneration even after a real source change. If a build finishes
  suspiciously fast or a change doesn't seem to take effect, delete the
  relevant stamp file and retry.
- `BorgDebug.trace` printfs are split into a separate `verification/*.sv`
  subdirectory by `--split-verilog`, not embedded in the main per-module
  `.sv` files — check there, not the main output.
- The arcilator toolchain's own `firtool --disable-layers=Verification` step
  strips all trace/printf content regardless of `BorgDebug.trace` — use
  **verilator**, not arcilator, for any `BORG_TRACE`-based debugging
  (`make -C simulation/direct direct_sim_v`).
- `mill <module>.runMain <Emitter>` (e.g. `asic.wafer.runMain asic.wafer.BorgOnly1x1Main`) commonly
  fails on the first invocation with a generic error and succeeds on an immediate retry with no code
  changes — a known toolchain quirk, not a real failure.

## Conventions to know

- Keep code compact: no chatty comments. One short line at most, only where the reason is not
  visible in the code. Explanations go in the commit history and `docs/book`.

- Don't recreate the deleted TinyQV CPU or its nibble-serial QSPI protocol — Hutt's `Decoupled`
  buses are the current contract.
- Always create new commits; don't amend or force-push without explicit user OK.
- The top Makefile's `HAND_CHISEL` `find` paths (Verilog stamp dependencies) list
  `fpga/ulx3s/soc/src` and `asic/wafer/src`; `simulation/common.mk`'s `CHISEL_SRCS` is the
  simulator-side equivalent. A new Chisel source directory must be added to both, or edits there
  silently stop triggering re-emission.
- The `mesa` submodule is a separate git repo (`gonsolo/mesa`) — a `chore(mesa): bump submodule`
  commit in this repo is only resolvable elsewhere once the referenced mesa commit is actually
  **pushed** to `gonsolo/mesa`, not just committed locally. A bump commit made from an unpushed
  local mesa checkout will break `git submodule update` everywhere else until it's pushed.
