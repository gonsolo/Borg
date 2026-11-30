# The Shader Compiler

borgc translates Vulkan shaders into Borg machine code. It is written in Rust
and lives inside Mesa, in `mesa/src/borg/compiler/`, next to the driver that
calls it. Mesa turns SPIR-V into NIR and runs the NIR passes Borg needs
(`borg_nir_passes.c`); borgc takes the NIR from there and returns a SPIR-B blob
the driver uploads.

The earlier Python compiler (`spirv_compiler.py`, `borg_backend.py`) is gone.

## The pipeline

One `ShaderState` carries a shader through five steps: selection fills its
`Program` (the instructions and where their values live), and the later steps
work on that and on its `Consts` (where the constants live). Selection runs as
a `Selection`, which owns selection's own state and drops it when it ends, so
the later steps cannot read it. The driver calls
`borgc_compile_nir` (`lib.rs`) for vertex and fragment shaders and
`borgc_compile_compute` (`compute.rs`) for compute; both run the same steps
(`pipeline.rs`):

1. **Survey.** Count instructions and texture reads, pick the stage's preset
   registers, and decide whether push constants live in the uniform window.
2. **Selection** (`select.rs`). NIR instructions become Borg instructions on
   virtual registers. One selector serves vertex, fragment and compute shaders.
   Structured control flow maps onto the quad's execution mask (`cf.rs`):
   `if`/`else` become `EXPUSH`, `EXELSE` and `EXPOP`, and a loop branches back
   with `BRNZ` while `EXANY` still sees a lane in it. An `if` whose condition is
   the same in every lane takes no mask level: the emitter branches instead. An
   operation borgc cannot translate correctly makes it refuse the shader with a
   reason instead of emitting something close.
3. **Outputs** (`epilogue.rs`). Epilogues chosen by the driver's option word
   pack the fragment colour for the attachment format (raw formats, half, bytes,
   several targets) or expand points to quads.
4. **Optimisation.** Constants placed (below) and system values read once per
   block; then the address and immediate passes, once before the window pool
   sizes the window and again after it, since the pool fetches its words with
   `TEX`; then FMA fusion, scheduling for register pressure, the RISC-V forms of
   compares, legalization and scheduling for latency.
5. **Assembly.** Fixed registers first (texture results in r20–r23, the
   per-vertex values `FATTR` writes, the outputs), then register allocation
   (`regalloc.rs`). When it does not fit, values are spilled to the lane's
   scratch slots (`spill.rs`, by next-use distance) and allocation runs again.
   Then a last check that every operand fits its encoding (`legal.rs`),
   encoding (`emit.rs`, `encode.rs`) and the blob.

A compute shader that still runs out of registers compiles once more with its
loads sunk to their uses.

## The modules

| Step | Modules |
|------|---------|
| Entry, IR | `lib.rs` (vertex and fragment entry), `ir.rs` (`BorgInstr`, `Mnem`, `Program`, the `Comp` alias for a value's component), `state.rs` (`ShaderState`, `Selection`, and `Selector`, selection's own state), `config.rs` (environment, the driver's option word) |
| Survey | `survey.rs` |
| Selection | `select.rs`, `isel.rs` (one-opcode ops), `phis.rs` (phi webs), `cf.rs` (control-flow markers) |
| Constants | `consts.rs` (`Consts`: presets, the window and its pool) |
| Outputs | `epilogue.rs` |
| Optimisation | `pipeline.rs` (the steps and the passes between them), `opt.rs` (dead code, fusion, scheduling), `legalize.rs` |
| Assembly | `block.rs` (blocks, liveness, next use), `fixed.rs`, `regalloc.rs`, `spill.rs`, `legal.rs`, `emit.rs`, `encode.rs` |
| Compute | `compute.rs` |
| Tools | `borgc_cli.c`, `borgc_replay.c`, `borgc_capture.c`, `corpus.rs` |

## Registers and constants

A lane has 32 registers, and some are taken: the invocation IDs in r30/r31, the
texture result block, the stage's presets. Constants therefore do not live in
registers by default. Each instruction may read one operand from a small
uniform window, selected by its `f3` field. In a vertex or fragment shader borgc
places constants there or, where an instruction has a RISC-V form, in its
immediate; when there are more than fit, the window keeps the most read ones
and the rest are fetched from a pool in memory. In a compute shader the most
used constants become preset registers the driver fills, and the rest are
loaded from the pool near each use. An instruction that would need two window
operands gets one of them copied into a register first.

## The ISA, generated

borgc does not hand-encode instructions. The ISA is one file in riscv-opcodes
format, `hardware/borg/isa/opcodes`, and `scripts/isa_gen.py` generates
borgc's `opcodes.rs` from it at build time, from mesa's copy in `src/borg/isa`,
the same way it generates the hardware's decoder constants and the C header.
Branches are PC-relative RISC-V branches: a loop's back edge is a `BNE` against
x0 that reaches 1,024 words, and a target further away becomes a `BEQ` over a
`JAL`, so a program runs wherever it is loaded.

## Compute

Compute shaders take the same path. `barrier()` lowers to `BARRIER`, values
live across it are saved, and integer atomics on storage buffers and shared
memory are supported. A workgroup of one invocation would leave three of the
four quad lanes idle, so borgc packs four such workgroups into one quad. The
CTS precision tests all dispatch this way; together with smaller dispatch slices
in the driver, an `atan2` vec4 case went from over 40 minutes to about two.

## How changes are checked

- **Unit tests:** `meson test --suite borg`, and borgc's own Rust tests
  (`borgc_test`), built with `-Dbuild-tests=true`.
- **Replay:** with `BORGC_REPLAY_DIR` set, the driver saves every shader's NIR;
  `borgc-replay` recompiles them in seconds, so a refactoring can be proven
  byte-identical.
- **SPIR-V:** `borgc-cli` compiles a SPIR-V module offline.
  `scripts/borgc_spv_ab.py` runs it over the modules `vk-build-programs` writes
  for a CTS group; comparing two builds that way covers instructions the replay
  set lacks.
- **Corpus:** `scripts/borgc_corpus/check.sh` reruns the CTS cases whose
  shaders reach borgc (graphics, and with `SET=compute` the compute set) and
  compares pass/fail and the compiled blobs with a reference.

## Further reading

- [Compiler and Driver Contract](B0_compiler_contract.md): what the hardware
  expects from compiled code.
- [ISA Gaps](B4_isa_gaps.md): what shaders need that the ISA lacks.
- [borgc design notes](B6_borgc_notes.md): the long comments moved out of the
  source in October 2026, with the reasons behind individual decisions.
- [borgc in SSA](B10_borgc_ssa.md) and [legalization and a spilling
  allocator](B12_borgc_spilling.md): the designs behind selection and spilling.
