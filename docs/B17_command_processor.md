# The command processor

The command processor (CP, `BorgCommandProcessor.scala`) walks command streams in device memory,
so the host only writes commands. It runs render passes with their window loop, compute
dispatches, copy lists, memory writes and waits, and raises an interrupt at a fence. It is a small
hardware list walker in the manner of V3D's control lists: no firmware, no microcontroller.

The register interface stays as it was. While the ring is empty the CP does nothing, and a driver
that writes `SEQ_TRIGGER` or `COMPUTE_CTRL` itself works unchanged. A driver should not do both at
once: the CP and the host write the same registers.

## Registers

| Offset | Name | Access | Meaning |
|--------|------|--------|---------|
| 0x240 | `TIMESTAMP_LO` | r | the 64-bit cycle counter's low word; a read latches the high word |
| 0x244 | `TIMESTAMP_HI` | r | the high word latched by the last `TIMESTAMP_LO` read |
| 0x260 | `CP_FENCE_ADDR` | rw | where `FENCE` writes its sequence number |
| 0x270 | `CP_BASE` | rw | the ring's first byte; a write also sets `CP_HEAD` and `CP_TAIL` to it |
| 0x274 | `CP_END` | rw | one past the ring's last byte |
| 0x278 | `CP_HEAD` | r | the ring command running or next; moves past a command once done |
| 0x27C | `CP_TAIL` | rw | the host writes it to submit; the CP runs until `CP_HEAD == CP_TAIL` |
| 0x280 | `IRQ_STATUS` | rw | bit 0 fence, bit 1 error (write 1 to clear); 11:8 the error; 31 busy |
| 0x284 | `IRQ_MASK` | rw | bits 0 and 1: which status bits drive the interrupt line |

The slots are the retired `TEX_ADDR`, `TEX_CONFIG`, `SEQ_DESC_BASE` and `SEQ_SETUP_ADDR` to
`SEQ_RAST_LEN`, so no other register moves. Addresses are byte addresses, word-aligned. The ring
holds 32-bit words in `[CP_BASE, CP_END)`, and `CP_TAIL` stays inside it: after `CP_END - 4` comes
`CP_BASE`. A command may wrap. The host keeps one word free, so a full ring never looks empty, and
reuses the words behind `CP_HEAD`. `CP_BASE` is written only while the CP is idle (`IRQ_STATUS`
bit 31 clear) or stopped by an error, which the write clears.

The timestamp counts the GPU's clock cycles from reset (40 ns each at 25 MHz).

## Commands

A command is a header word and `len` payload words:

| Bits | Field |
|------|-------|
| 7:0 | opcode |
| 15:8 | flags |
| 31:16 | `len`, the payload words that follow |

| Op | Name | Payload | Effect |
|----|------|---------|--------|
| 0 | `NOP` | any | nothing; pads |
| 1 | `REGS` | `n`, `n` (offset, value) | the host's register writes: a `BorgRegPlayer` block |
| 2 | `CALL` | addr, words | runs the stream of `words` words at addr, then returns |
| 3 | `RET` | | returns from the stream before its end |
| 4 | `JUMP` | addr, words | continues with that stream in place of the rest of this one |
| 5 | `RUN_PASS` | list, window, first, last | renders a pass, window by window (below) |
| 6 | `RUN_COMPUTE` | (addr) | a dispatch; flag 0 (indirect): its group counts are at addr |
| 7 | `COPY_LIST` | addr | runs a copy list (docs/B16_copy_engine.md) |
| 8 | `MEM_TO_REGS` | addr, reg, n | writes the `n` words at addr to registers reg, reg + 4, ... |
| 9 | `WRITE_MEM` | addr, value or reg | writes a source to memory; flags below |
| 10 | `WAIT_MEM` | addr, ref, mask | waits until the word at addr, ANDed with mask, compares true |
| 11 | `BARRIER` | | waits until the GPU is idle, then flushes the core's caches |
| 12 | `FENCE` | seqno | writes seqno to `CP_FENCE_ADDR`, then sets `IRQ_STATUS` bit 0 |

Payload words a command does not use are skipped, so a later field can be added. `REGS` takes its
pairs from its count word; it may write any register but `CP_BASE`, `CP_END` and `CP_TAIL`.

**Streams.** The ring is level 0. `CALL` nests up to four levels below it; a stream returns at
its end or at `RET`. `JUMP` chains streams at the same level, so a long list needs no nesting.
While a called stream runs, `CP_HEAD` stays on the ring's `CALL`. A command that runs past its
stream's end, a fifth level, or `RET` or `JUMP` in the ring is an error.

**RUN_PASS** list, window = `tw | th << 16`, first = `x0 | y0 << 16`, last = `x1 | y1 << 16`
(tiles, last exclusive). The CP writes `RENDER_LIST` = list, then renders the windows of at most
`tw` x `th` tiles that cover `[x0, x1) x [y0, y1)`, row by row: per window it writes
`SEQ_TILES_PER_ROW`, `SEQ_TILE_ROWS` with the box mode, `FB_ORIGIN` and `SEQ_TRIGGER`, then waits
for the pass's done bit. With more than one window the first writes the box cache (mode 1) and the
others skip what misses them (mode 2), as the driver's loop did. At the end it waits until the GPU
is idle and writes `RENDER_LIST` = 0. Everything else of the pass (attachments, clear values, bins,
`TILE_LOAD`) is set by `REGS` before it. An empty range renders nothing.

**RUN_COMPUTE** starts the dispatch in the `COMPUTE_*` registers and waits until it is done.
Indirect: it first reads x, y, z from addr and writes `COMPUTE_GROUPS_XY` and `COMPUTE_GROUPS_Z`;
a count of zero dispatches nothing.

**WRITE_MEM** flags: bits 1:0 the source, 0 the value in the payload, 1 `TIMESTAMP` (two words:
low, then high), 2 the register at the payload's offset (`OCC_COUNT`, `PERF_*`, `STATUS`, ...).
Bit 2 `ADD`: the word in memory plus the source (32 bits; not with `TIMESTAMP`).

**WAIT_MEM** flags bits 1:0: 0 equal, 1 not equal, 2 at least (`(int32)(word - ref) >= 0`, a
sequence number that may wrap), 3 less. A failed test reads again 32 cycles later, so the host's
writes reach the memory.

## Ordering

A command starts when the one before it is done and the GPU is idle: no pass, dispatch, copy,
flush, load, DMA or binning runs, and the core is stopped. A pass is done when its last window is
done; a write when the memory has acknowledged it. So a `FENCE` or `WRITE_MEM` after a pass sees
all of that pass's writes in memory, a copy after a pass reads what it rendered, and `WAIT_MEM`
holds everything after it. There is no overlap between commands; this replaces the copy engine's
"held until idle" interlock for lists the CP starts (a `COPY_LIST` register write still holds the
register bus as before).

`BARRIER` flushes what the core caches from memory: the shader I-cache, the load cache and the
texture unit's descriptors. A pass or dispatch that reads what an earlier command wrote through
memory the core may have cached puts a `BARRIER` before it.

## Errors and the interrupt

An unknown opcode, a fifth level, `RET` or `JUMP` in the ring, a command past its stream's end, a
`TIMESTAMP` with `ADD` or `RUN_COMPUTE` on a build without compute stops the CP on that command:
`CP_HEAD` points at it, `IRQ_STATUS` bit 1 is set with the code in bits 11:8 (1 opcode, 2 level,
3 stream end, 4 flags, 5 no compute). A `CP_BASE` write restarts it.

The interrupt line is `IRQ_STATUS[1:0] & IRQ_MASK[1:0]` not zero, registered. Where it goes:

- ASIC 1x1: pad bidir[38], one of the two spare pads. The 1x0.5 slot uses every pad, so there the
  host reads `IRQ_STATUS` over the link.
- Nexys Video link top: the host reads `IRQ_STATUS` through HostLink; `P` on it waits for the
  fence bit in hardware, one round trip per submit.
- Nexys Video Linux top: source 1 of the PLIC at `0x0C000000`, Hutt's supervisor external
  interrupt; the DRM driver's handler clears `IRQ_STATUS` and wakes the fence's waiters.
- `direct_sim`: `V` addr val answers once the word at addr is at least val (as `WAIT_MEM` 2), for
  a fence word.

## Memory port

The CP reads its streams in bursts of up to eight words, within aligned 32-byte blocks, into an
eight-word buffer, and reads ahead only within the current stream and never past `CP_TAIL`. It
uses the GPU memory port only while the rest of the GPU is idle, so it never takes memory time
from a pass. It sits in front of the other users in Borg's port mux, but a request keeps the port
until it is answered: a unit that asks first, as a copy the CP started a cycle before, finishes
its access before the CP reads.

## Vulkan on the CP

- **Submit:** each command buffer is a resident stream. A submit writes `CALL` per command buffer
  and a `FENCE` into the ring and writes `CP_TAIL`.
- **Fence:** the submit's `FENCE` seqno; the driver waits for the fence word (interrupt on Linux,
  one poll over USB) and treats every seqno up to it as signalled.
- **Semaphores:** a timeline value in memory: signal is `WRITE_MEM`, a wait from another queue
  is `WAIT_MEM` 2 (at least). With one queue, ordering makes binary semaphores free.
- **Events:** `vkCmdSetEvent`/`vkCmdResetEvent` are `WRITE_MEM` 1/0 of the event word,
  `vkCmdWaitEvents` is `WAIT_MEM` equal 1; the host sets an event by writing the word.
- **Occlusion queries:** begin is `REGS` `OCC_CTRL` = 3 (clear, count); after each pass
  `WRITE_MEM ADD` of register `OCC_COUNT` into the query's word, then `OCC_CTRL` = 3 again. The
  reset of the pool writes 0 first (`WRITE_MEM` or a fill). Availability is a `WRITE_MEM` 1.
- **Timestamps:** `WRITE_MEM TIMESTAMP`; `timestampValidBits` 64, the period one clock. Every
  command runs alone, so any pipeline stage reads the same point.
- **Indirect dispatch:** `RUN_COMPUTE` indirect.
- **Indirect draw:** a draw in the registers takes its counts with `MEM_TO_REGS`; a draw in a
  render list gets them by a copy before the pass: one `COPY_LIST` entry of 4-byte texels, one
  column, source pitch 4, destination pitch 8, onto the values of the draw's parameter block,
  whose pairs the driver orders as the argument struct.
- **Secondaries:** a secondary is a resident stream the primary `CALL`s; render lists and state
  blocks stay in memory and are referenced, not copied.
- **Pipeline barriers:** order is free; a barrier whose memory a cache may hold is `BARRIER`.

## What the CP needs from the units

- the sequencer's sticky done (`SEQ_TRIGGER` reads it), the compute sequencer's
  (`COMPUTE_CTRL` bit 0), the copy engine's busy, and its start port;
- idle: no sequencer, compute, copy (or pending copy list), flusher, loader, DMA, binner, core
  run or core memory access;
- the register bus, after the render list's player and before the host;
- the core's cache flushes (`BARRIER`).
