# borgc: legalization and a spilling allocator

Status: steps 1 to 5 built 2026-10-28, CTS on both corpora (6,276 cases): no Pass lost, 6 fixed.
C built 2026-10-28; its CTS pack: -3.4% cycles against main, no Pass lost (below).
Built: legalization; late spilling in compute and, as the ladder's last try, in fragment shaders;
SWS. Replay: 1,330 -> 1,065 compiles; 4 compute shaders shrink (3,346 -> 2,811 words); 1 refused
compute and the 2 refused fragment shaders compile. Step 6, one compile with late spilling, measured
and refused (below); the ladders go with C instead. Step 5 of B10, items 1 and 2 of the
borgc architecture list. B10's logical CFG (`block::Cfg`, dominators) is built for it.
Since 2026-11-30 no operand is a window word: `legalize` is `copy_tex_results` alone, `legal.rs`
checks registers and x0, and selection emits the RISC-V compare forms itself.

## Today

Measured on the replay (797 shaders, `out/borgc_replay`, `BORGC_DEBUG=1`):

- 1,330 compiles for 797 shaders, 537 of them ending "out of registers". Graphics retries up to
  28 times (7 spill limits, 2 constant gaps, 2 schedules), compute up to 80 (`lib.rs`,
  `compute.rs` `compile_unified`); each retry selects again from NIR.
- Graphics never spills: `spill_one` refuses a shader with a branch, a derivative or an
  implicit-LOD TEX, because a helper lane skips its STOREs (`BorgCore` `laneHelper`) and would
  reload a wrong value. All 216 spills are compute.
- Every failed allocation (536) is pressure: more values live at one point than free registers
  (the 2 refused fragment shaders: 85 live, 26 free). The regalloc debug line's "peak pressure"
  counts only the values that got a register. The allocator is not the problem; spilling is.
- Legalization is spread over `split_window_reads`, `v2_operands`, `place_const_operands`,
  `copy_tex_results` and `window_copy`; the encoder counts what it cannot encode (`pending`,
  `bad`) afterwards.

## Design

| Piece | What |
|---|---|
| Legal | `legal.rs`: what the encoder takes with the allocated registers. No operand without a register, at most one window operand, none in an immediate or RISC-V form, x0 not as base, store value or destination. `check()` runs before encoding; a refusal names the instruction. |
| Legalize | one pass, `legalize.rs`, between the pressure and the latency schedule: the fix-ups above move into it. ISA forms (`iseq_forms`, `fstep_forms`) stay lowering, not legalization. |
| Spilling | `spill_to_fit`, after all passes, on the allocator's pressure: while more values are live than registers, spill the one with the furthest next use. Each definition (a phi web's every copy) gets its own register and a store; each use a reload. Constants are never chosen. |
| Helper lanes | they also execute spill stores (hardware, below), so every stage can spill. |
| Compile | one selection; the recompile ladders go (step 6; today late spilling is the ladder's last try). |

Spilling works on today's program, where B10 step 3 already made each phi web one register.
Braun-Hack spilling in SSA would move out-of-SSA after spilling; only if reload cost shows up.

### Hardware: spill stores in helper lanes

Vulkan forbids a helper invocation's stores to have an effect; a spill slot is private to the
lane, so its store has none. SWS marks it: an S-format store in custom-2 (funct3 2) that the core
does not mask by `laneHelper` (one decode bit, no address compare), in `hardware/borg/isa/rv_i`.

## Steps

5a keeps the replay byte-identical; 5b changes code, checked by the replay statistics (bytes,
spills, compiles, compile time), both corpora as a CTS pack, and the vertex and fragment CTS.

1. 5a: `legal()` and the check before encoding.
2. 5a: each fix-up into `legalize.rs`, one per commit.
3. 5b: late spilling in compute. Reloads per block were tried and dropped: no gain.
4. Hardware: the spill store helper lanes run, its encoding, a Chisel test with a helper lane.
5. 5b: fragment shaders spill with it; `needs_helper_lanes` goes; the 2 refused shaders compile. A
   vertex shader that branches still does not spill.
6. 5b: the recompile ladders go. Measured as one compile with late spilling and refused; now C.

## Step 6, measured

One compile with late spilling (mesa `feat/borgc-one-compile`, not merged), as a cycles pack
against main on the 6,276 cases (`chunk_cycles.txt`): +19.9% cycles over the 117 chunks both ran
cleanly; 43 Pass -> Fail (38 depth line lists, whose vertex shaders could not spill; 3 precision; 2
compute shared atomics), 6 -> Timeout. `roundeven.highp.vec4`: main compiles 5 times and keeps 4
constants in registers, no spill, 9.19 M cycles; one compile spills 8 values, 15.46 M.

The ladder's constant cap is rematerialization by hand. The late spiller does the reverse: values
go to memory, constants keep their registers. Every Braun-Hack spiller in Mesa (NAK, ir3, ACO,
Bifrost) evicts a rebuildable value first, and LLVM halves its spill weight.

## C: a Braun-Hack spiller

Braun & Hack, "Register Spilling and Live-Range Splitting for SSA-Form Programs" (CC 2009), with NAK
(`spill_values.rs`) and ir3 (`ir3_spill.c`) as the reference. Built 2026-10-28 (mesa
`feat/borgc-spiller`) as interval splitting with their heuristics: borgc allocates ranges over the
linear program, which on SIMT is exact (a value written on one side of an `if` keeps the other
lanes' contents in its register while the other side runs).

| Piece | As built |
|---|---|
| Next use | `block::NextUse`: per block on the logical CFG, each value's distance to its next read; an edge leaving a loop adds 2^16. |
| Where | the first position with more live values than free registers (linear CFG, the TEX block counts 4), or a BARRIER any value crosses. |
| Eviction | a constant built near its reads, rebuilt per block (LUI/ADDI); then compute's least read preset constant, for the whole program; then the value with the furthest next use. A reload leaves again for one more load. Never a value read at the peak or right after it, except at a barrier. |
| Split | at the peak, or at the start of the outermost loop the value enters live there; earlier reads keep it. |
| Stores, reloads | a store after each definition (SW in compute, SWS in draw shaders); from the split on, a block loads the value once. |
| Compile | once; compute sinks loads only when that runs out of registers. |

Replay (797 shaders): 1,065 -> 802 compiles, 7.1 -> 5.8 s, none refused; 44 compute shaders 3%
smaller, the 2 largest fragment shaders 14%. In one compile, six compute cases that cost step 6 up
to +107% cycles: -38% to +-0% against main. Squeezed to 20, 16, 12 and 8 free registers (a test
switch, not committed) every shader compiles without a hang; that found two endless loops, which the
eviction rule's last sentence ends. Steps C1 to C5 built.

CTS cycles pack against main on the 6,276 cases: -3.42% cycles over the 120 chunks both ran
cleanly (115 faster, 2 slower by 0.8% and 0.2%), every shard faster. No Pass -> Fail; 6 Pass ->
Timeout, 1 Timeout -> Pass. The 6 pass locally on both drivers in the same wall time (C: atan2
-5.6% to -15.2% cycles, the 3 vertex cases identical); they ran out of time on slower runners
(0.07 M cycles/s, where main's run had two at 0.16), as single retries at 600 s.

Open, against NAK and ir3:

- Reloads out of loops: a value spilled in a loop is loaded in every block that reads it, on every
  trip; Braun-Hack loads it before the loop when the pressure inside allows. Under the exec mask
  this trades a load per trip for a register held through the whole loop.
- Presets all or nothing: a preset constant leaves its register for the whole program.
- A store after every definition and one slot per value: no check for stores never reloaded, no
  slot sharing.
- Only constants are rebuilt; cheap values such as addresses from r30 could be too.

## Risks

- Reloads under masks: a reload runs for its block's lanes only, so each sits right before its use.
- Compile time: one compile with a spill loop must cost less than today's ladders; measured on
  the replay.
- C: masked edges, unit-tested per shape (if/else, nested if, loop with an early exit, a value
  carried round a loop); the 2 compute shared atomics step 6 broke, checked again at C5.
- Spill memory per lane: 128 slots in draw shaders (`MAX_LATE_SLOTS`), 64 in compute.
