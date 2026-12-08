# Pipeline

Status: step 1 built and on main (2026-10-27), on every target; step 2 (GCN-style, 2026-10-29) is
the plan. It builds on ISA v2 (B8, on main since 2026-10-25). A pipeline that writes several
instructions' results in flight cannot also watch register numbers: B8 removed every such role
except the dispatcher's snoop of the raster ROM's registers, which went first (Order, step 0,
2026-10-25).

## Before the pipeline

One instruction at a time per quad, no overlap:

| Cycle (busy counter) | What happens |
|---|---|
| decode | read rs1 (the register file has one read port per lane) |
| 7 | read rs2 |
| 6 | read rs3 |
| 5 | rs3 latched |
| 4 | operands valid: FMA stage 1, integer ALU, branch, exec mask, memory and TEX start |
| 3 | FMA stage 2 |
| 1 | write-back |

8 cycles per instruction on Default and ULX3S (`fmaStages = 3`), 9 on Wafer (`fmaStages = 4`),
whatever the instruction: an `ADD` waits for the FMA's latency. LOAD, STORE, TEX, ZTEST, SOUT
and FATTR stop the counter and run a state machine that serves the four lanes in turn; each adds
a cycle after it resumes. The pipeline is idle about 7 cycles in 8.

ULX3S (2026-10-07, Linux + Borg `Tiny` + HDMI): 71,312 of 83,640 LUTs, 14,414 FFs, 23 of 208
DP16KD, 75 of 156 MULT18X18D, 321 LUTRAM blocks (TRELLIS_DPR16X4). The core clock reaches
19.01 MHz against 18.75 MHz; the critical path ends in a lane's special-function unit
(`lanes_3.special_result`, its correction multiplier). On Wafer the FMA is the limiter, hence
`fmaStages = 4` at 8 MHz.

ULX3S vkcube SoC after B8 (2026-10-25, nextpnr): 72,607 LUTs (86%) against 62,695 on main
before it, 12,269 FFs, 68 MULT18X18D (56 before), 34 DP16KD; the core clock 18.30 MHz against
16.93 (target 25). ISA v2 costs vkcube 15.7% more cycles per frame (2.56 M to 2.96 M): constants
by LUI and ADDI, uniforms by a CSR read, gl_Position by CSR writes. The pipeline is where that
comes back.

## Step 1: an in-order pipeline with interlocks, one quad

### Stages

- F: instruction fetch from IMEM / the I-cache; PC + 4
- D: decode; read rs1, rs2, rs3 (three read ports); scoreboard check; the quad's exec mask taken
  with the instruction
- X1..Xn: integer ALU, compares, Zbb, Zicond (n = 1); FMA, conversions (n = `fmaStages`); special
  functions (several cycles); memory, TEX, atomics (variable)
- W: write-back, gated by the instruction's lane mask

Lanes stay in lockstep: all four go through each stage together.

### Hazards and how each is handled

- Read after write: A scoreboard bit per register, set when an instruction that writes rd issues,
  cleared at its write-back. D stalls while a source register's bit is set. No forwarding.
- Write after write: The same scoreboard on rd: a later write cannot issue while an earlier one to
  the same register is in flight, so a short operation cannot overtake a long one.
- Write port: One write port per lane. Every arithmetic result takes `fmaStages` cycles: the integer
  path is padded to the FMA's length, so two results never meet at W. Variable-latency units
  (special functions, memory, TEX) take W in a slot the issue logic reserves.
- Branches: `BEQ`..`BGEU` and `JAL` resolve in X1 on the lowest active lane (as v1); F stops after a
  branch until it resolves, so nothing is flushed. Cost: 2 cycles per taken or untaken branch.
- Exec mask: `EXPUSH`, `EXELSE`, `EXPOP` update the mask in X1; D holds the next instruction until
  then (one bubble). Each instruction carries the mask it issued with to W, so a masked lane never
  writes.
- `EXANY`, `DDX`, `DDY` (and `QBALLOT`, `QSHUF` with Vulkan 1.1): read all lanes' operand in D (as
  the DDX path does today); no new hazard
- Memory (`LW`, `SW`, AMOs): The memory unit serves the lanes in turn as v1; D stalls until it is
  done (blocking). Loads write back through a reserved slot. Program order holds without further
  work.
- TEX: Blocking, as v1: D stalls until the texture unit has written all four lanes.
- CSR reads: System values are constant per quad, `uniform0..31` constant per draw: no hazard. CSR
  writes (fragment outputs, `out_pos`, the setup ROM's `setup_screen`/`setup_det` the walker
  captures) happen at W in order.
- `BARRIER`, `ZTEST`, the end of the program: D waits until the pipeline is empty.
- I-cache miss: F stalls.

### Register file read ports

Three operands per cycle per lane (`FMADD`, `TEX`, `SOUT` with an index need three; most
instructions two).

- **ULX3S**: three copies of the LUTRAM register file, written together (the tools replicate
  the one array per read port). Today a lane's file is
  one copy of 32 × 32 bits in TRELLIS_DPR16X4 (16 blocks); two more copies per lane are 128
  more blocks for the quad, of 321 in use.
- **Wafer**: the register file is flip-flops, one array with three read multiplexers. Three
  copies of it took 1.44 mm² for the four lanes, mostly flip-flops and their write enables.

### What it gains

The issue rate is one instruction per cycle when independent instructions follow each other.
Without forwarding, an instruction that needs the result of the one before waits `fmaStages + 1`
cycles (4 on ULX3S). borgc's scheduler already orders for register pressure; it gets a second
goal, distance between a value and its first use. Expected, to be measured on the corpus: about
2.5 to 3.5 cycles per instruction on typical shaders, against 8 today.

Forwarding (results from X1 or Xn into D's operands) and early write-back of short operations
come only if the stall counters show that dependent instructions dominate. They cost a
multiplexer per operand per lane and timing on the operand path.

### As built

`BorgCore.scala`, `BorgLane.scala`. An instruction issues at decode, reading rs1, rs2 and rs3
from the lane's three register-file copies, then moves through stages 5 to 1: operands held at 5,
valid at 4, the FMA until 2, write-back at 1. That is `fmaStages = 3` (Wafer, ULX3S); the
default's fourth FMA stage (`fmaStages = 4`, for 50 MHz on the Nexys) makes it 6 to 1, operands
valid at 5, and a dependent instruction waits a cycle longer. Each stage carries its instruction's
operands and flags (`BorgLane.later`); decode of the next instruction happens during write-back.
The next instruction issues every cycle unless:

- it reads a register an instruction in flight writes: it waits until the writer is in
  write-back, and the lane's write-through bypass hands it that word (a dependent instruction
  issues 5 cycles after its producer, 6 without the bypass);
- it follows a branch;
- it, or the instruction before it, runs a unit's state machine (memory, TEX, FATTR, SOUT) or is
  `HALT` or `BARRIER`: the stages drain first. The memory state machine holds the pipeline from
  its first cycle.

Immediates are no hazard. Unlike the plan, there is no scoreboard: the register check compares
against the stages in flight. Wafer runs the same pipeline (`231d3c58`); its three read ports
replace the overlapped reads planned below, and its area and clock with them are not measured yet.

Measured (direct_sim, 128 × 128, cycles per frame):

| Change | vkcube | stencilcube |
|---|---|---|
| Before the pipeline (after Order step 0) | 3,106,510 | 6,465,714 |
| Step 1: issue every cycle, three read ports, stage valid bits | 1,957,408 | 4,111,116 |
| Write-through bypass | 1,804,370 | 3,798,098 |
| borgc schedules for the pipeline's latency | 1,655,427 | 3,494,516 |
| Sampler: skip LOD for one level, ack on latch, skip zero multiplies, fold axis state | 1,499,725 |
| borgc refines 1/x, inversesqrt and division in every stage (precision) | 1,580,095 |  |

vkcube's fragment shader after the bypass: 1.53 M cycles, of them 0.29 M issuing (5.3 cycles per
instruction), 0.60 M waiting on a register, 0.62 M draining. Of the drain, 88% is a unit holding
the pipeline: TEX 59%, memory 21%, FATTR 11%. TEX takes 263 cycles per quad with only about 32 of
them memory: the sampler's state machine, not memory, is the limit, so a texel cache buys 1-3%
with NEAREST.

ULX3S (vkcube SoC): step 1 costs +1,174 yosys LUT4 against the +800 to +1,500 estimated, most of
the growth flops (+511 per lane); nextpnr 73,489 LUTs (87%) at 19.70 MHz. With the bypass 73,243
LUTs at 19.57 MHz; the critical path starts at the uniform RAM.

## Step 2: several quads in flight

With one quad, the interlocks waste every cycle a dependent instruction or a TEX waits. A second
source of independent instructions hides that: several quads share the pipeline, and each cycle
D issues from another quad (fine-grained multithreading, as every GPU). The design follows AMD
GCN rather than a scoreboard machine: a fixed rotation over the quads hides the pipeline's
depth, and the compiler, not the hardware, tracks the long-latency units.

- Slots: `quadSlots` hardware quads: 4 on ULX3S, 1 on Wafer (see below), 8 later if it pays
- Per slot: PC, exec-mask stack, CSR state (system values, outputs), a slot in the register file,
  two wait counters
- Issue: round robin among the slots that can issue: each slot keeps its next word, the fetch
  reads one slot's a cycle, and of the slots whose word passes the checks the first after the last
  issuer issues. A slot without a quad or waiting on a counter, a register, a drain or `BARRIER`
  never costs the others a cycle.
- Register hazards: The step-1 check against the stages in flight stays, compared within a slot.
  With four slots in rotation an instruction's successor in the same quad comes 4 cycles later, the
  bypass needs 5: a dependent pair waits one cycle, and only when the other slots are idle does it
  wait the full 5. No scoreboard.
- Register file: block RAM: 4 lanes × 32 registers × 32 bits per quad = 4 Kbit. A DP16KD in 512 × 36
  mode holds 16 quads' worth of one lane and one read port; three read ports and four lanes take 12
  blocks for up to 16 quads (`23 of 208` in use today). The LUTRAM copies of step 1 go.
- TEX, memory, FATTR, SOUT: non-blocking for the pipeline. Issue increments the slot's counter (one
  for TEX, one for memory and attribute traffic); the unit's result is written to the slot's
  registers when it arrives, through the write port in a cycle W leaves free, and decrements the
  counter.
- Waits: `WAITCNT tex, mem` (new, custom-2) holds the slot until its counters are at most the given
  values, as GCN's `s_waitcnt`. borgc places it before the first read of a result, after the
  independent work it can schedule between. Before borgc places them, a slot waits right after each
  request (the first build), which is correct and still lets the other slots run.
- Fragment order: Two quads covering the same pixels must write the tile in primitive order
  (blending, depth). The dispatcher does not start a quad whose 2 × 2 position matches a quad in
  flight from an earlier primitive.
- Compute: quads of one workgroup run interleaved; `BARRIER` waits until every quad of the group
  arrives (the compute sequencer's segments become a counter)
- Vertex: invocations are independent

Expected: close to one instruction per cycle when four quads have work, TEX and memory latency
hidden behind the other quads instead of stalled. One quad alone runs as fast as in step 1: a
slot without a quad gives its turn away.

**Wafer.** Its register files are flops, 124,000 µm² per quad (see below), so four slots are
not affordable; `quadSlots = 1` is step 1 exactly. SRAM macros for the register files would
change that; to be measured before Wafer gets more slots.

### As built

Stages a to d are built; `quadSlots` is 4 by default and 1 on Wafer, where the core is step 1
exactly. Where it differs from the table above:

- Register files: the step-1 copies, addressed by slot, all three in block RAM on ULX3S.
- Waits: no counters and no `WAITCNT` yet. A slot issues past its units in flight; an
  instruction waits only if it reads or writes a unit's destinations (rd until rd + n: 4 for TEX,
  3 for FATTR), is a store or AMO against its slot's TEX or a TEX against its store or AMO, or is
  a halt, `BARRIER`, `ZTEST`, `RAST` or CSR write (these wait for all of the slot's units, and
  `ZTEST` and `RAST` hold their slot until they finish). Each unit serves one slot at a time;
  the memory unit holds a second instruction (see "Memory unit" below).
- Write port: a unit writes back in a cycle W leaves free, after two starved cycles it forces
  a bubble for the instructions that write back; one unit at a time is granted the port.
- Fragment order: the dispatcher starts every quad, then holds back its tile-buffer work (early
  tests, destination read, late tests and write) while an older quad on the same 2 × 2 pixels
  is in flight. An age matrix over the slots records which quads are older.
- Triangles overlap: a quad keeps its triangle's state from the cycle it starts (uniform page,
  FATTR's record, coverage deltas, top-left edges, facing, occlusion window), so the sequencer
  moves to the next triangle without waiting. A setup load waits only until no quad in flight
  reads the page it overwrites; a state switch between draws still waits for every quad.
- Memory port: a core access keeps the port until it is answered, so a setup DMA started
  under quads in flight cannot take its data.
- Loads whose active lanes share an address make one access; FATTR's cache holds whole
  components (three words).
- Vertex and setup run on slot 0, as programs started over MMIO; MMIO register reads and writes
  reach slot 0 only. Compute quads go to every free slot: a dispatch first copies slot 0's
  registers (its presets) to the others, a cycle per register, and a `BARRIER` segment ends when
  its last quad stops. A workgroup waits for the one before it, unless the shader has no shared
  memory, `BARRIER` or spill slots (COMPUTE_LOCAL bit 24): then it starts once the last one's
  quads are handed out, its WorkgroupID in the next uniform page.

vkcube per frame (cycles, image identical at every step):

| Step | vkcube | stencilcube |
|---|---|---|
| Step 1 | 1,648,559 | 3,479,980 |
| b: non-blocking units, 1 slot | 1,599,464 | |
| d: 2 slots | 1,125,247 | |
| d: 4 slots | 968,584 | 2,098,583 |
| FATTR cache of whole components | 942,305 | |
| One access for a shared address | 911,197 | 1,960,745 |
| Triangles overlap | 852,544 | 1,587,920 |
| Tables in block RAM (area) | 854,324 | 1,592,729 |

ULX3S with 4 slots: 91% of the logic cells with triangles overlapping; routing did not finish. With
the exp/log, sRGB and register-file tables moved into block RAM and the sampler's conversions
shared, 84% (66 of 208 block RAMs) and 20.8 MHz; one slot was 84% and 18.5 MHz.

Stage e waits: a register scoreboard (a slot issues past a unit until it reads the result) and
borgc moving TEX ahead gained 1.5% together on vkcube, and `WAITCNT` could gain no more.

Issue past units (as built, after the issue among ready slots): core cycles -1.3% on 122 CTS
cases (texture -2.0%), -2.0% on vkcube 256x256, vkQuake 160x100 on the board 7.53 M cycles per
frame against 7.71 M. The waits left are mostly true dependencies and busy units: on vkcube the
raster unit is occupied 43% of the core's cycles, the memory unit 27%, the sampler 31%, and a
second TEX almost never waits for the sampler, so a queue in front of it would not pay. On the
loop-heavy graphicsfuzz cases the memory unit is occupied up to 80%: its lanes one after another,
one access at a time, are the limit there.

The limit now is the texture unit: a TEX holds it about 137 cycles, the sampler about 29 cycles
per lane, lanes one after another. Next levers: the sampler's lanes pipelined, a texel cache
with burst fills for SDRAM, then several memory reads in flight.

The sampler's fast path (B2, 2026-12-05) brings vkQuake's world pass from 133 to about 59
sampler cycles per TEX. With one sampler for the quad, a TEX of another slot waited for the
busy unit in 135k of the pass's 4.66M cycles (2.9%), an upper bound for several TEX in flight;
not built. The sampler's time now goes to texel misses (one word per memory request), the
LOD's FMA chain and descriptor reads after each `desc_flush`.

## Memory port: bursts and the handshake (2026-12-05)

Memory latency is the pipeline's largest lever: vkQuake's world pass grows about 0.36M cycles
per extra read cycle. The readers now ask for bursts (`GpuMemIO.rlen`; a memory without bursts
answers the first word and the reader goes on from there):

| Reader | Burst | World pass, read latency 6 | 12 |
|---|---|---|---|
| Before | | 4,541,842 | 6,029,311 |
| BorgDMA (setup records, bins, list entries) | up to 16 words | 4,255,813 | 5,356,031 |
| Register player: count and 7 pairs, then 8 pairs | up to 16 | 4,143,095 | 5,175,698 |
| FATTR | 3 | 4,025,432 | 4,939,507 |
| Texel cache: lines of 4 words (B2) | 4 | 3,988,024 | 4,822,383 |
| I-cache miss: the word and 7 after it (alone on the register player) | 8 | -2.6% | -2.9% |
| Load cache: 64 lines of 4 words (alone on FATTR) | 4 | -2.6% | -4.6% |
| All of them | | 3,778,194 | 4,443,953 |

A 4-word line at a 16-byte address is one line of the Nexys Video's DDR3 bridge. On the 122
CTS cases, vkcube and every captured vkQuake pass the results, images and memories are the same;
cycles: graphicsfuzz -2.2%, pipeline -8.0%, texture -1.3%, vkQuake's world passes -13% to -19%
(the compute warp pass -1.1%).

The answer to a request goes to the master an arbiter granted in an earlier cycle (its
`owner`), never to the one asking now: no memory answers in the cycle a request appears, so
`ready` no longer depends on the requests through the core's, Borg's and the board's arbiters
(the 37 ns paths of the 26 MHz Nexys build). The memory unit's request waits on a registered copy
of the dispatcher's helper bits. Neither costs a cycle (3,988,024 cycles either way).
`GpuMemMig` registers the request (the long wire ends at a flop) and answers a read within its
held line in that cycle, a cycle after the request, as before it was registered.

On the Nexys Video (2026-12-06) the memory handshake path is 25.1 ns (37.4 ns before), and the
link top runs at 33.3 MHz (30 ns met). 50 MHz fails by 7.2 ns in the core: the FMAs of the
raster unit, the sampler and the lanes, fetch into issue, and pass 2's sequencer. vkQuake
160x100 on the board: 4.58M GPU cycles and 179 ms per frame, against 6.13M and 284 ms.

## Memory unit: write bursts and a second instruction (2026-12-06)

Where the memory unit's time goes (a trace of every memory instruction on the direct simulator,
S7's bursts and S8's compute on all slots, read latency 6, write 3):

- An instruction holds the unit from issue to its end, and the next waits for that end before
  it issues: two cycles from issue to the operands and one before the next issue, about three
  per instruction. A cached load that hits takes three more (request, lookup, write-back), so
  hits ran at one every six to seven cycles.
- A store went out word by word, lane after lane: 26 cycles for a quad's four words, also when
  they are consecutive (a buffer element per invocation, an image row, shared memory).
- Loads whose lanes fall in different lines miss one after another, one fill at a time: 44 of a
  copy kernel's 58 cycles per load (`copy_ssbo`, a 256-byte stride per invocation). Only more
  than one request in flight helps there.
- vkQuake's world pass (v1-f19): the unit is busy 32% of the cycles and a slot waits for it in
  23%; per instruction 8 cycles for a load (92% of them uniform hits), 11 for FATTR, 13 for a
  SOUT.

Built:

- **Write bursts.** Word stores and SOUTs of consecutive lanes to consecutive words of one
  16-byte line are one write burst of 1, 2 or 4 words (a power of two: the ASIC link's packets);
  the unit sends the halfword beats itself. A hit line keeps the burst's words.
- **A second instruction.** The core keeps up to two instructions in the memory unit: the next
  issues while one runs, waits in the unit with its operands and starts a cycle after the first
  ends. The issue logic keeps the slot and destinations of both (`UnitHeld`); a slot's later
  instructions wait on either as they waited on one.

Each instruction's word goes from issue to the operands with the core's stages, so a second
issue never overwrites the first's decode. A flag per held instruction, not a counter, keeps
the issue path as short as before: the Nexys link top meets 33.3 MHz (WNS +0.109 ns; -0.021 ns
with a counter compared in the issue path).

On the direct simulator (S7 and S8 merged, read latency 6), results, images and memories are
the same, and so is every count of instructions issued; cycles:

| Workload | Before | Write bursts | And a second instruction |
|---|---|---|---|
| 12 compute cases (S8's perf set) | 3,279,049 | -10.5% | -18.6% |
| 122 CTS cases: graphicsfuzz (32) | 123,587,774 | | -11.9% |
| texture (16) | 67,597,851 | | -6.5% |
| pipeline, draw, rasterization | 36,143,971 | | -0.5% |
| vkQuake's 11 passes | 56,082,532 | -0.0% | -5.9% |
| (world passes; warp passes) | | | (-3.2 to -4.0%; -7.1%) |
| vkcube, six sizes | 43,219,748 | | -0.3% |

The compute list (S8's 116 cases) passes as before: 86 Pass, 30 NotSupported.

On the Nexys Video at 33.3 MHz (2026-12-06), the CTS sample (2,648 Pass, 1 NotSupported) and the
compute list pass as before. vkQuake 160x100, today's settings, this branch alone: 4.45M GPU
cycles and 167 ms per frame, against 4.58M and 179 ms (S7). With GPU lightmaps and the compute
warp, S7 and S8 merged, before and with these two:

| vkQuake 160x100, GPU lightmaps | Before | With |
|---|---|---|
| Lightmap rebuild (`update_lightmap`) | 305.8M | 267.3M (-12.6%) |
| `indirect.comp`, per frame | 3.20M | 2.70M (-15.5%) |
| Render passes per frame | 2.41M | 2.28M (-5.6%) |
| Frames in 300 s | 78 | 86 |

GF180 (Wafer, yosys, at ec7aa409): the memory unit's logic grows from 0.192 to 0.278 mm²
(+0.086 mm², the queued instruction's operands are 4 x 3 words), Borg from 15.071 to 15.159 mm²
(+0.6%).

Next: loads whose lanes miss in different lines still fill one after another (a copy kernel's
44 of 58 cycles per load); that needs more than one request in flight on `GpuMemIO` and its
memories. A varying sent as a0, a1 - a0 and a2 - a0 takes three SOUTs of one lane each;
computed in the lanes of one quad, the three words would go out as one burst. AMOs take 15
cycles a lane.

## 50 MHz on the Nexys Video (2026-12-08)

The Nexys link top meets 50 MHz (WNS +0.058 ns; Borg's clock +0.133, LiteDRAM's +0.526), where
it failed by 7.5 ns with 21,763 failing endpoints. Two changes cost cycles:

- **A fourth FMA stage** (`fmaStages = 4` by default and on the Nexys; 3 on Wafer and ULX3S).
- **Fetch reads ahead**, two words per slot. The slot whose miss was just filled reads first;
  without that, slots evicting each other's line livelock.

The rest are register stages (copies of reset per unit among them) and LiteDRAM's refresh timer
held in a register (`fpga/nexysvideo/litedram_refresh.py`).

Cycles on the direct simulator: vkcube +4.7%, the 122 CTS cases +8.9% (worst +32%, a
graphicsfuzz loop). On the board: the CTS sample has 0 Fail (2,416 Pass, 233 NotSupported).
vkQuake 160x100: 5.12M GPU cycles (+12%) and 113.6 ms per frame, 8.80 fps against 6.74.

Next: the four slots' fetches miss on each other's I-cache lines; two ways or a line per slot
would win back cycles, at area cost.

## Wafer

Superseded: Wafer runs step 1 with three read ports (see "As built"). The plan was:

One quad, register files in flops, one read port. The step-1 pipeline with a single port: D
reads one operand per cycle into the operand latches while the previous instruction executes, so
a two-operand instruction issues every two cycles, a three-operand one every three, and a
dependent one after the FMA's 4 stages and write-back. Expected about 4 to 5 cycles per
instruction against 9 today, at the same clock: the FMA stays the critical path
(`fmaStages = 4`), and the added logic (scoreboard, padding, slot reservation) is small next to
it. Several quads in flight are not planned on Wafer: each quad needs its own 124,000 µm²
register files.

## Timing (ULX3S)

- D has the decoder, three LUTRAM reads and the scoreboard check: shallow logic, not expected
  to limit.
- The special-function unit limits today; `FEXP2` and `FLOG2` (B8) go into it. In the pipeline
  it gets its own stages (table read, interpolation multiply, correction), so its path is cut
  where it is longest now.
- The FMA keeps `fmaStages = 3`; the integer path padded to it adds registers, not logic.
- Target: at least today's 18.75 MHz, measured after each step; a step that loses clock gets
  its stages cut, not its function.

## Area (ULX3S LUTs, estimates)

| Piece | Estimate |
|---|---|
| Step 1: stage registers per lane, instruction and mask carried along | +300 to +600 |
| Step 1: two more LUTRAM register-file copies per lane | +250 to +500 (128 DPR16X4) |
| Step 1: scoreboard, issue, write-back slots, padding | +250 to +400 |
| **Step 1 total** | **+800 to +1,500** |
| Step 2: per-slot PC, exec stack, CSR state, wait counters (4 slots) | +500 to +800 |
| Step 2: round-robin issue, result write-back slots, fragment ordering check | +500 to +1,000 |
| Step 2: register files to block RAM | −250 to −500 LUTs (the step-1 copies), +12 DP16KD |
| **Step 2 total** | **+750 to +1,300**, 12 DP16KD |

B8 as measured (2026-10-25, vkcube SoC, yosys `synth_ecp5 -abc9` LUT4 cells, CCU2C apart):

| B8 step | LUT4 | MULT18X18D |
|---|---|---|
| RV32I OP, OP-IMM, LUI, AUIPC; loads, SW, CSRRS; branches, JAL | +1,197 | |
| Fragment outputs by CSR writes, no snooping | −573 | |
| Zmmul, Zicond, Zbb subset | +2,935 | +4 |
| Zfinx, Zhinxmin | +277 (+286 CCU2C) | |
| AMO*.W, AMOCAS.W | +838 | |
| Sampler descriptors by address | +390 | |
| FEXP2 and FLOG2 (`BorgExpLog`) | +3,063 | +5 |
| sRGB attachments in the tile path (`SrgbCodec`) | +4,136 | +3 |
| FSRGB dropped from the lanes | −2,614 | |
| v1 decode, TEX/TEXA, CSR and ROM moves, the rest | −847 | |
| **Total** (47,511 to 56,313) | **+8,802** | **+12** |

nextpnr counts 72,607 LUTs after B8, 11,033 free. The pipeline (+1,550 to +2,800) fits. The
largest B8 item to win back is the sRGB tile path: `SrgbCodec.encode` (two 256-entry tables, a
multiply, a 257-entry boundary table) sits at the tile buffer's clear register and write port and
at both flusher paths, three channels each, and a narrow tile's flush decodes its stored sRGB
bytes only to encode them again. A step over its budget gets its RTL redesigned; the four
fragment lanes stay.

## Measuring

The performance counters (`perf_total`, `perf_frag`, stall counters; see the reference note on
Borg perf counters) get, per quad: instructions issued, cycles stalled on a register, on the
write port, on memory, on TEX, on a branch. Built as `perf_issue` (the last word of the MMIO
map): write 0..6 to pick instructions issued, waits on a register, behind a branch, for a
drain, of those the waits for empty stages and while a unit holds them, and drain instructions
issued; 7..14 pick instructions issued and cycles run per program (fragment, vertex or
compute, setup ROM, raster ROM). Each step reports cycles per instruction on the
borgc corpus, the quick driver corpus and the cube (frames per second on the board), next to
LUTs, FFs, block RAM and Fmax.

## Order

0. The raster ROM's results by CSR writes, as the setup ROM's (`setup_screen`, `setup_det`):
   the dispatcher stops snooping its registers (`BorgRasterRom.planeRegs`: r1-r4, r10; the draw
   ROM's barycentrics r5-r8, sample depths r11-r14 and r29). B8's step 7c left this. The window's
   storage stays as the ROMs' `uniform0..31` CSRs. Done 2026-10-25: `rast_e0..2`, `rast_zn`,
   `rast_zf`, `rast_frag_z`, `rast_sample_z0..3` (0x818-0x823); the draw ROM grew from 51 to 61
   words (6 more per pixel at one sample, 4 more at MSAA): vkcube 2.96 M to 3.11 M cycles per
   frame (+5.0%) until CSR writes are short in the pipeline; ULX3S yosys +329 LUT4.
1. The step-1 pipeline. Done 2026-10-27, with the write-through bypass; since one-design on
   every target, without `BorgConfig.pipelined`.
2. borgc's scheduler gets the distance goal; measure. Done 2026-10-27: the latency scheduler
   (mesa `c92731f09c0`), vkcube −8.3%.
3. Wafer: overlapped operand reads. Superseded by three read ports on Wafer.
4. Next, against the drain share: branch redirect at X1; pipelined LOD multiplies in the sampler
   for mipmapped textures (72 cycles to about 30).
5. Step 2, in stages (vkcube before it, 2026-10-29: 1,648,670 cycles per frame, the shader 1.38 M
   of it: 0.29 M issuing, 0.60 M waiting on a register, 0.39 M on a unit; expected about 0.6 to
   0.75 M after, with the sampler's own busy time the new limit):
   a. The quad's state as a slot of the core, `quadSlots = 1`: PC, exec mask and stack, barrier
      state, the per-quad inputs latched at the trigger, the register file addressed by slot.
      Cycle-identical.
   b. Non-blocking TEX, memory, FATTR, SOUT and FEXP2/FLOG2: results written back when the
      pipeline's write port is free, the slot's counters, the implicit wait.
   c. The dispatcher keeps a quad per slot through its phases (edge test, destination read,
      shading, depth test and tile write), starts a quad into a free slot, holds back one that
      overlaps an earlier primitive's quad in flight, and takes each slot's outputs tagged.
      Vertex, setup and compute stay on slot 0.
   d. `quadSlots = 2`, then 4 on ULX3S: cycles, LUTs, block RAM, Fmax.
   e. `WAITCNT` and borgc placing it.
6. Forwarding, early write-back of short operations, non-blocking memory within a quad: each
   only if the counters show its stall dominates.

Each step: Chisel unit tests for the hazards it adds (one test per row of the hazard table),
direct_sim, the borgc corpus, the quick driver corpus, the cube, and the measurements above.
