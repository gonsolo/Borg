# The copy engine

Borg moves memory to memory without the shader core: buffer and image copies, uploads and
readbacks, fills and clears outside a render pass. Like the copy and blit engines of other GPUs it
is a small unit of its own, `BorgCopyEngine.scala`, beside the tile loader and flusher. It runs a
list of copies the driver writes to memory, so a job carries its transfers with its render passes.

## Starting a list

`COPY_LIST` (offset 0x2D4, the old `LS_BASE` slot) takes the byte address of a copy list. The
list waits until the GPU is idle: no render, dispatch, flush, load or DMA. From the write until the
last copy is done, every register access waits, reads too. So a copy list written before
`SEQ_TRIGGER` runs before that pass, one written while a pass renders runs after it, and a read of
`STATUS` returns once the copies are done. A list cannot overlap anything else.

## The list

Entries are 64 bytes; the list ends at an entry whose word 0 has bit 31 clear. The engine reads
the first 13 words of each.

| Word | Bits | Meaning |
|------|------|---------|
| 0 | 31 | 1: a copy; 0: the end of the list |
| 0 | 2:0 | log2 of the texel size, 0..4 (1 to 16 bytes) |
| 0 | 3, 4 | the source, the destination is tiled |
| 0 | 5 | fill: the source is the pattern in words 9..12 |
| 0 | 9:8, 11:10 | the tiled source's x0, y0 within its tile (0..3) |
| 0 | 13:12, 15:14 | the tiled destination's x0, y0 within its tile |
| 1 | 15:0, 31:16 | width and height in texels |
| 2 | 15:0 | depth: slices or layers |
| 3, 4, 5 | | source base, pitch, slice pitch (bytes) |
| 6, 7, 8 | | destination base, pitch, slice pitch |
| 9..12 | | fill pattern, byte i of every texel = pattern byte i |

A side's texel (x, y) of slice z lies at

- linear: `base + z * slice + y * pitch + x * bs + b`, pitch in bytes per row;
- tiled, Borg's 4x4 tiles (borg_layout `Tiled`): with `u = x0 + x`, `v = y0 + y`,
  `base + z * slice + (v >> 2) * pitch + (u >> 2) * 16 * bs + ((u & 3) | (v & 3) << 2) *
  min(bs, 8) + (b >> 3) * 128 + (b & 7)`, pitch in bytes per row of tiles. A 16-byte texel's two
  halves lie 128 bytes apart.

The driver folds a region's offset into the base, up to the phase within a tile. Texels of four
bytes and more need word-aligned addresses on both sides, two-byte texels halfword-aligned ones.
A copy of zero texels does nothing; a buffer of any size is a 2D copy of rows.

## How it moves data

The region is walked a chunk a cycle: a texel of one or two bytes, or four bytes of a larger one.
When a side is tiled the walk goes tile by tile (in the tiled side's tile grid, the destination's if
both are), else row by row. Each chunk's bytes come from one of four 64-byte source blocks, read
as 16-word bursts, and go into one of four 64-byte destination blocks, written as one burst from
the first to the last byte written (up to 32 halfword beats). Four blocks a side are what a walk of
4x4 tiles needs across a linear side's four rows. A block is written when its slot is needed or the
copy ends; between copies the engine writes every block and forgets the source blocks, so a copy
reads what the one before it wrote.

## Memory port

The GPU port (`GpuMemIO`) reads in bursts: `rlen` words, each returned with `rvalid`, the last with
`ready`. A slave without bursts answers the first word with `ready`, and the engine asks again for
the rest. `direct_sim` and the Nexys Video's DDR3 bridge (`GpuMemMig`) burst.

Writes have no byte enables: a write is a burst of halfwords from any halfword address. A
destination block whose written bytes leave a gap, an odd first or last byte included, is read
first and the gap filled from memory, then written whole. The smallest change for byte writes would
be a 2-bit mask per beat on the port; the DDR3 bridge already masks bytes per line.

## Cost

Measured on 2026-12-05 against main with the load-cache fix (3bf278d0), the board's bitstream:

- Nexys Video (Vivado 2026.1, NexysLinkTop): the engine takes 1,889 LUTs (108 of them LUT RAM,
  its two 256-byte buffers) and 1,339 flip-flops, no block RAM or DSP; the DDR3 bridge's read
  bursts 380 LUTs and 662 flip-flops more. The design grew from 83,864 to 86,188 LUTs and from
  44,173 to 46,205 flip-flops. The 25 MHz clock's slack went from 1.78 to 3.27 ns: the engine is
  not on the critical path.
- GF180 (Yosys of the engine alone, 7-track cells, buffers as flip-flops): 0.73 mm², half of it
  the 5,433 flip-flops. SRAM macros or 32-byte blocks would shrink it most.

## In the driver

borgvk (`engine.rs`) runs buffer-image, buffer and image copies, fills, updates and colour and
depth/stencil image clears as one copy list per command. The host keeps what the engine cannot do
exactly: blits and resolves, multisampled images, depth formats stored as FP32 (D24), tiled
images of compressed blocks, texel sizes that are not a power of two between a linear and a tiled
side, regions over 65535 texels in a dimension and memory outside the device heap.

On the Nexys Video over USB each command is a job of its own: the heap's changes up, the list,
COPY_LIST, a poll, the dirty pages back. In the 2,649-case sample of 2026-12-05 an image-to-buffer
copy (14,300 texels on average) took 13.4 ms: 3.1 ms the engine, the rest the job (1.9 ms the
poll alone, 5.9 ms fetching 55 KB of written pages). A buffer-to-image copy (27,700 texels) took
28 ms, 9 ms of it the engine. The sample took 550 s against 390 s on the host. A command
processor that runs the copies with the passes saves the job, not the engine time.
