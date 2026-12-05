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
