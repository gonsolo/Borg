# Borg - Tiny Open Source Graphics Processing Unit

![Book](../../workflows/book/badge.svg)
![Test](../../workflows/test/badge.svg)
![FPGA](../../workflows/fpga/badge.svg)
[![DOI](.github/badges/zenodo-doi.svg)](https://doi.org/10.5281/zenodo.21189252)

## News

- **2026-12-03** — The source and the Vulkan CTS results of `vk-conformance-2026-11-27` are
  archived on Zenodo: [10.5281/zenodo.24788581](https://doi.org/10.5281/zenodo.24788581), with
  the Mesa driver as a diff against upstream Mesa, the two CTS fixes, the logs of all 16
  fractions and the bitstream that ran.
- **2026-12-01** — [vkQuake on Borg](https://www.youtube.com/watch?v=8dGhg9MU6Tw): E1M1 played on
  the Nexys Video at 2–3 fps, rendered by Borg through borgvk, its native Mesa Vulkan driver.
- **2026-11-27** — borgvk passes the full Vulkan CTS 1.4.7.1 on Borg on the Nexys Video board:
  3,215,469 cases, 0 failures (194,155 Pass, the rest NotSupported or allowed warnings), with two
  test fixes pending upstream ([#664](https://github.com/KhronosGroup/VK-GL-CTS/pull/664),
  [#665](https://github.com/KhronosGroup/VK-GL-CTS/pull/665)). Tagged `vk-conformance-2026-11-27` in
  [Borg](https://github.com/gonsolo/Borg/tree/vk-conformance-2026-11-27),
  [mesa](https://github.com/gonsolo/mesa/tree/vk-conformance-2026-11-27) and
  [VK-GL-CTS](https://github.com/gonsolo/VK-GL-CTS/tree/vk-conformance-2026-11-27).
- **FOSDEM 2027** (Brussels, 30–31 January) — a stand with vkQuake running live on Borg on the Nexys
  Video.
- **Vulkanised 2027** (Kortrijk, 8–10 February) — a poster and a Video Vault talk.

## Foundational workflow for an open-source GPU

The Borg (**B**ring yer **O**wn **GR**aphics) project—supported by
[NLnet](https://nlnet.nl/project/Borg)—is establishing a fully transparent, end-to-end silicon
implementation flow for open-source GPU hardware using a 100% libre EDA toolchain. Recognizing that
full GPU development is highly complex, the initiative capitalizes on recent advances in low-cost
chip manufacturing to make individual tape-outs feasible for small teams.

📖 Read the [Borg GPU Book](https://gonsolo.github.io/Borg/) for detailed documentation.

[![vkQuake on Borg](docs/images/vkquake_on_borg.jpg)](https://www.youtube.com/watch?v=8dGhg9MU6Tw)

*vkQuake on Borg*

### ASIC Global Placement Evolution

![ASIC Global Placement Animation](docs/images/placement_animation.gif)

*100-frame placement animation from the OpenROAD EDA toolchain. Colors indicate functional Chisel
modules.*
<!-- markdownlint-restore MD033 -->

## Architecture

The design is a **Hutt RISC-V SoC** with the **Borg shader processor** (FP32 by default, FP16
selectable) as a memory-mapped peripheral, targeting ECP5 FPGAs (ULX3S) and an ASIC (GF180MCU via
wafer.space, Borg only behind a chip-to-chip link).

### Borg Shader Processor

A small programmable shading unit with:

- **A RISC-V-based instruction set** (ISA v2) — a subset of RV32I with Zfinx, Zmmul, parts of Zbb
  and Zicond in standard encodings, plus GPU instructions (texture sampling, derivatives, varyings)
- **Fused Multiply-Add (FMA)** — in-tree IEEE-754 unit, FP32 by default, FP16 selectable
- **2×2 quad SIMT** — 4 lanes in lockstep (derivatives across the quad), 32 registers per lane, and
  4 quad slots in flight to hide latency
- **An in-order pipeline** with scoreboard interlocks
- **Programs in memory** — fetched through a direct-mapped instruction cache, so a shader is limited
  by memory, not by an instruction RAM
- **Hardware reciprocal, reciprocal square root and sRGB encode** — LUT + linear interpolation
  (FRCP, FRSQ, FSRGB)
- **Hardware Tile Buffer** — 4×4-pixel tiles with depth, stencil and 4× MSAA
- **Descriptor-based texture unit** — 51 formats, sizes up to 4096, mipmaps, all address modes and
  border colours, trilinear filtering, depth compare, gather and texel fetch
- **Compute shaders** — workgroups, shared memory, barriers and atomics

### Rendering Pipeline

Draws run in hardware, started from render lists in memory that the Vulkan driver builds while
recording a command buffer:

1. **Primitive assembly** — lists, strips, fans, indexed draws, primitive restart and instancing
2. **Vertex shader** — one run per triangle, its three corners on three SIMT lanes; it fetches its
   attributes from the application's vertex buffers itself
3. **Setup** — 2D homogeneous triangle setup in a ROM program, so no clipping is needed
4. **Tile binning and rasterization** — triangles sorted into 4×4-pixel tiles, perspective-correct
   barycentrics
5. **Fragment shader** — on 2×2 quads, with depth and stencil tests, blending, occlusion queries and
   4× MSAA
6. **Tile flush** — finished tiles written to the attachments in device memory, in every Vulkan
   colour format

### SPIR-B Shader Format

**borgc**, Borg's shader compiler, turns Vulkan SPIR-V through Mesa's NIR into Borg machine code in
a compact binary format (SPIR-B); the driver compiles every pipeline at creation.

### SystemRDL & Hardware Command FIFO

The MMIO architecture is generated automatically via the Accellera **SystemRDL** standard using
`PeakRDL-chisel`, emitting both the Chisel `BorgGpuRegs` layout and the C-headers directly.

It features an asynchronous 2-entry **Command FIFO** so the CPU can queue commands while the GPU
works in the background.

### Software

- **borgvk** — a native Vulkan driver in Mesa, written in Rust (modeled on v3dv), targeting Vulkan
  1.0. Device memory is used in place, and render passes become render lists while the command
  buffer is recorded. It runs the unmodified Khronos `vkcube`.
- **The direct simulator** — Borg alone, cycle-accurate, compiled from the same Chisel by Arcilator
  (or Verilator); the Vulkan CTS runs on it.
- **A Linux DRM driver** — a render-only DRM driver in Rust exposes Borg as a render node, through
  which borgvk drives the GPU.

### Hutt CPU

A clean multi-cycle **RV32I/RV64I** RISC-V core written in Chisel with fully **Decoupled**
instruction and data buses, parameterized by XLEN. The QSPI SoC used for the cocotb SoC tests and
the ULX3S target with Borg use RV32I; RV64IMAC with M-mode/S-mode privilege levels and an Sv39 MMU
runs on the MinimalSoC harness, which boots Linux. Hutt integrates seamlessly with the
`MemoryController` (arbitrating QSPI flash and SDRAM) and routes MMIO via `SoCDecode` to inline SoC
registers, the user peripheral router, and the Borg peripheral bus. Verified on ULX3S hardware.

**Linux boots on Hutt.** OpenSBI + a mainline Linux kernel (device-tree only, no config patches)
boot to an interactive shell on real ULX3S hardware and in the cycle-accurate Verilator simulator,
cross-validated at matching cycle counts. On 2026-10-06 the unmodified `cube.c` ran on Linux on Hutt
through Mesa and the Rust DRM driver, self-hosted on the board; with the FP32 Borg, RV64 no longer
fits on the ECP5 next to it, so that mode returns on a larger FPGA (see [The Hutt
CPU](docs/A3_hutt_cpu.md), [The FPGA](docs/04_fpga.md) and [Test and demo
modes](docs/B14_test_modes.md)).

## Prerequisites

- [Nix](https://nixos.org)
- [Git](https://git-scm.com)
- [Make](https://www.gnu.org/software/make)

## Building and Testing

### Run all tests (Chisel, cocotb, borgvk, the vkcube golden)

```bash
make test-all
```

### Individual test targets

```bash
make test-chisel-borg          # Borg FPU unit tests (Chisel)
make test-chisel-core          # Hutt CPU tests (Chisel)
make test-cocotb-soc-core-rtl  # CPU SoC integration tests (cocotb)
make test-cocotb-soc-borg-rtl  # Borg peripheral tests (cocotb)
```

### Vulkan Conformance (CTS)

dEQP-VK runs against borgvk on the direct simulator (Borg alone, no CPU):

```bash
make -C simulation/direct                                  # the simulator
JOBS=12 scripts/cts_par.sh 'dEQP-VK.api.device_init.*'     # a case or pattern, in parallel
```

The build steps for `deqp-vk` are in [The Software Driver](docs/03_software_driver.md).

### vkcube on the simulated GPU

The unmodified Khronos `vkcube` on borgvk and the cycle-accurate model, in an X window
(`DIRECT_BIN=simulation/direct/direct_sim_v` for the Verilator model):

```bash
make build-vkcube && make -C simulation/direct
scripts/vkcube_host.sh
```

### FPGA (ULX3S — ECP5)

Prerequisites: ULX3S board.

```bash
cd fpga/ulx3s
make load           # Synth + P&R + load to SRAM
make flash          # Write to config flash
make tio            # Open serial console on /dev/ttyUSB0
```

### ASIC (wafer.space)

```bash
make librelane      # GF180MCU 1x1 slot: full RTL-to-GDS signoff via LibreLane
```

See [Generating the ASIC](docs/05_asic.md).

## Generative AI use

Since 2026-12-10 generative AI is used read-only: it reviews, explains, finds bugs and runs tests,
and humans write the code and documentation (NLnet's Generative AI policy 2.0).

Before that, parts of Borg were developed with an AI coding assistant (Claude Code), mainly the
Vulkan driver and shader compiler, hardware debugging, test scaffolding and documentation. Those
changes were reviewed and tested by a human and declare their AI use in commit trailers
(`AI-Assisted`, `AI-Prompts`, `Reviewed-by`). Generated Verilog, register blocks and compiler output
are deterministic tool output, not GenAI. Details and enforcement:
[docs/ai_policy.md](docs/ai_policy.md).

## Milestones

| Milestone | Status |
| --- | --- |
| FPU integrated into Hutt SoC | ✅ Done |
| Vertex shader on FPGA | ✅ Done |
| Triangle rasterization + fragment shading | ✅ Done |
| SPIR-B runtime shader loading | ✅ Done |
| Per-vertex color interpolation | ✅ Done |
| Hardware Tile Buffer (Z-Buffer depth test) | ✅ Done |
| Descriptor-based texture unit (51 formats, mipmaps) | ✅ Done |
| 32-bit RISC-V instructions & 32-entry register file | ✅ Done |
| Hardware perspective projection (4×4 MVP shader) | ✅ Done |
| Hardware reciprocal (FRCP) | ✅ Done |
| Cycle-accurate C++ simulation (Arcilator & Verilator) | ✅ Done |
| Hardware draw front end (primitive assembly, homogeneous setup) | ✅ Done |
| 4× MSAA | ✅ Done |
| Compute shaders | ✅ Done |
| Shader compiler (borgc, SPIR-V via NIR) | ✅ Done |
| Unmodified Khronos vkcube through borgvk (simulator and ULX3S) | ✅ Done |
| Linux boot on Hutt (RV64 + Sv39 MMU, ULX3S + Verilator) | ✅ Done |
| Linux DRM kernel driver for Borg (render node, in Rust) | ✅ Done |
| Vulkan 1.0 conformance (borgvk on the direct simulator) | 🚧 In progress |
| Display output through DRM/KMS | ⏳ Pending |
| Test manufactured chip | ⏳ Pending |

## Software Bill of Materials

| Component | Description | License |
|---|---|---|
| [Chisel] | Hardware construction language (Scala → Verilog) | Apache-2.0 |
| Hutt | RV32I/RV64I RISC-V CPU core (multi-cycle, Chisel, Decoupled buses) | CERN-OHL-S-2.0 |
| [LibreLane] | RTL-to-GDS ASIC flow orchestrator | Apache-2.0 |
| [Yosys] | RTL synthesis | ISC |
| [OpenROAD] | Place and route | BSD-3-Clause |
| [Magic] | Layout tool, DRC, GDS export | MIT |
| [KLayout] | GDS viewer and DRC | GPL-2.0 |
| [GF180MCU PDK] | GlobalFoundries 180nm process design kit | Apache-2.0 |
| [cocotb] | Python-based RTL simulation and testing | BSD-3-Clause |
| [Icarus Verilog] | Verilog simulation (cocotb backend) | GPL-2.0 |
| [Verilator] | Verilog linting and simulation | LGPL-3.0 |
| [nextpnr] | FPGA place and route (ECP5) | ISC |
| [Project Trellis] | ECP5 FPGA bitstream tools | ISC |
| [Netgen] | LVS (Layout vs. Schematic) | MIT |
| [GCC] | RISC-V cross-compiler (OpenSBI, Linux) | GPL-3.0 |
| [Mesa] | Vulkan runtime, NIR; home of borgvk and borgc | MIT |
| [Rust] | Language of borgvk, borgc and the DRM driver | MIT / Apache-2.0 |
| [Linux] | Kernel on Hutt and the Borg DRM driver | GPL-2.0 |
| [OpenSBI] | RISC-V supervisor binary interface firmware | BSD-2-Clause |
| [Vulkan-Tools] | The unmodified `vkcube` | Apache-2.0 |
| [VK-GL-CTS] | Vulkan conformance tests | Apache-2.0 |
| [Mill] | Scala build tool | MIT |
| [Nix] | Reproducible development environment | LGPL-2.1 |
| [CIRCT/firtool] | Chisel → Verilog compiler (FIRRTL) | Apache-2.0 (LLVM) |
| [Arcilator] | Cycle-accurate FIRRTL C++ simulator | Apache-2.0 (LLVM) |
| [OpenJDK] | Java runtime for Chisel/Mill | GPL-2.0 + CE |
| [SystemRDL] | Register logic definition standard | Accellera |
| [PeakRDL] | Toolchain for parsing and exporting SystemRDL | GPL-3.0 |

[Chisel]: https://github.com/chipsalliance/chisel
[LibreLane]: https://github.com/efabless/librelane
[Yosys]: https://github.com/YosysHQ/yosys
[OpenROAD]: https://github.com/The-OpenROAD-Project/OpenROAD
[Magic]: https://github.com/RTimothyEdwards/magic
[KLayout]: https://github.com/KLayout/klayout
[GF180MCU PDK]: https://github.com/google/gf180mcu-pdk
[cocotb]: https://github.com/cocotb/cocotb
[Icarus Verilog]: https://github.com/steveicarus/iverilog
[Verilator]: https://github.com/verilator/verilator
[nextpnr]: https://github.com/YosysHQ/nextpnr
[Project Trellis]: https://github.com/YosysHQ/prjtrellis
[Netgen]: https://github.com/RTimothyEdwards/netgen
[GCC]: https://gcc.gnu.org/
[Mesa]: https://gitlab.freedesktop.org/mesa/mesa
[Rust]: https://www.rust-lang.org/
[Linux]: https://kernel.org/
[OpenSBI]: https://github.com/riscv-software-src/opensbi
[Vulkan-Tools]: https://github.com/KhronosGroup/Vulkan-Tools
[VK-GL-CTS]: https://github.com/KhronosGroup/VK-GL-CTS
[Mill]: https://github.com/com-lihaoyi/mill
[Nix]: https://github.com/NixOS/nix
[CIRCT/firtool]: https://github.com/llvm/circt
[Arcilator]: https://github.com/llvm/circt
[OpenJDK]: https://openjdk.org/
[SystemRDL]: https://www.accellera.org/downloads/standards/systemrdl
[PeakRDL]: https://github.com/SystemRDL/PeakRDL

## Citation

If you use the Borg GPU in your research or project, please cite the HPG 2026 poster:

```bibtex
@misc{Wendleder_Borg_2026,
  author    = {Wendleder, Andreas},
  title     = {{Borg (Bring yer Own GRaphics): An Open-Source Tile-Based GPU with Silicon Tapeout}},
  howpublished = {Poster presented at High-Performance Graphics (HPG) 2026},
  month     = jul,
  year      = {2026},
  url       = {https://github.com/gonsolo/Borg},
}
```

Alternatively, see the [CITATION.cff](CITATION.cff) file for machine-readable citation information.
