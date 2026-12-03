# Geometry Front End: Draws, Homogeneous Setup and Varyings

Status: implemented and tested in simulation, September 2026, on branch
`feat/vulkan-conformance-gaps`; in every build.

The limits check against Vulkan 1.0 found that the geometry front end falls
short on most of the vertex-to-fragment path. This page describes how the
hardware closes those gaps. It is the only geometry path: `borgc` and `borgvk`
target it, and the legacy per-triangle descriptors were
removed (see [The legacy path](#the-legacy-path)).

- Vertex shader outputs — Legacy Borg: position only (r0-r2, screen space); Draw front end:
  position + any number of `SOUT`s; Vulkan 1.0: 64 components
- Fragment shader inputs — Legacy Borg: 5 components + z, fixed layout; Draw front end: `FATTR` of
  any component; Vulkan 1.0: 64 components
- Interpolation — Legacy Borg: screen-linear (affine); Draw front end: perspective-correct; Vulkan
  1.0: perspective-correct
- Clipping — Legacy Borg: none; w <= 0 breaks; Draw front end: exact, without clipping; Vulkan 1.0:
  view volume
- Vertex input — Legacy Borg: fixed 8 words, pre-assembled; Draw front end: vertex pulling with
  `LW`; Vulkan 1.0: 16 attributes, indices, instancing
- Topologies — Legacy Borg: triangle list only; Draw front end: list, strip, fan, restart; Vulkan
  1.0: + points, lines
- Triangles per render — Legacy Borg: 31; Draw front end: 65,535; Vulkan 1.0: unbounded (driver
  splits renders)

## Design in one paragraph

A render is a **draw** walked by hardware (`BorgDrawWalker`). Primitive
assembly (list, strip or fan, with optional 16- or 32-bit indices and
primitive restart) gives every triangle three vertex indices. **One**
vertex-shader run per triangle shades all three corners at once, one per SIMT
lane, with `VertexIndex`/`InstanceIndex` in the CSRs `vertex_index` and
`instance_index`. The shader fetches its own attributes with `LW` (vertex
pulling), writes the clip-space position to
the CSRs `out_pos0`..`out_pos3`, and writes varyings to the triangle's record in memory with a new
store, `SOUT`. A fixed-function **setup program in ROM** (`BorgSetupRom`)
turns the three clip-space positions into screen-space planes by inverting the
3x3 homogeneous vertex matrix (**2D homogeneous rasterization**, Olano and
Greer 1997). That needs no clipping: the three edge planes are correct for
vertices behind the eye, and the near and far planes are a fourth and fifth.
Per pixel, the **raster ROM** evaluates the planes for coverage and hands the
fragment shader **perspective-correct barycentrics** and its depth. The
fragment shader reads a varying's three per-vertex values with a new load,
`FATTR`, and interpolates with three FMAs.

## Registers

All `nogen`, decoded in `Borg.wireDraw`.

- `DRAW_CFG` (0x33C): bit 0 mode (1 = draw), 2:1 topology (0 list, 1 strip, 2 fan), 4:3 index type
  (0 none, 1 u16, 2 u32), 5 primitive restart, 9:6 record shift (reset 8)
- `DRAW_VERTEX_COUNT` (0x340): vertices (or indices) per instance
- `DRAW_INSTANCE_COUNT` (0x344): instances
- `DRAW_FIRST_VERTEX` (0x348): added to the position of a non-indexed vertex
- `DRAW_FIRST_INSTANCE` (0x34C): added to the instance number
- `DRAW_VERTEX_OFFSET` (0x350): added to every index (signed)
- `DRAW_INDEX_BASE` (0x354): index buffer, byte address
- `VIEWPORT_SX/SY/OX/OY` (0x358-0x364): FP32: screen = ndc * s + o
- `DEPTH_SCALE/OFFSET` (0x368, 0x36C): FP32: FragCoord.z = z_ndc * scale + offset
- `DRAW_VS_CONST` (0x370): the vertex shader's constant window (7 words), 0 = none
- `DRAW_FS_CONST` (0x374): the fragment shader's constant window (12 words), 0 = none
- `SAMPLE_MASK_CFG` (0x380): [3:0] sample mask, [4] alpha to coverage, [5] shader mask in r19, [6]
  one sample
- `SEQ_TILE_ROWS` (0x384): the render window's tile rows (0 = `SEQ_TILES_PER_ROW`)
- `FB_ORIGIN` (0x388): the window's first tile: x [11:0], y [27:16]
- `FB_PITCH` (0x38C): the framebuffer's tiles per row (0 = `SEQ_TILES_PER_ROW`)
- `ATT_CFG` (0x390): [1:0] colour attachments - 1, [4:2] loadOp LOAD of attachments 1-3
- `ATT_FORMAT` (0x394): `FLUSH_FORMAT` of attachments 1-3: [2:0], [5:3], [8:6] (B3)
- `ATT_BASE1..3` (0x398-0x3A0): colour base of attachments 1-3
- `ATT_CLEAR_RG1..3` (0x3A4-0x3AC): clear R, G (FP16) of attachments 1-3
- `ATT_CLEAR_BA1..3` (0x3B0-0x3B8): clear B (FP16 [31:16]) and A (UNORM8 [7:0]) of attachments 1-3
- `DEPTH_BIAS_CONST` (0x3BC): FP32 `depthBiasConstantFactor` (see Depth bias)
- `DEPTH_BIAS_SLOPE` (0x3C0): FP32 `depthBiasSlopeFactor`
- `ATT_CLEAR_EXT0..3` (0x3C4-0x3D0): RAW64 clear word 1 of attachments 0-3 (B3)
- `ATT_CLEAR_W2_0..3`, `ATT_CLEAR_W3_0..3` (0x3D4-0x3F0): RAW128 clear words 2, 3 (B3)

The draw also uses the sequencer's existing registers: vertex and fragment
shader address and length, bin base and row size, `SEQ_SETUP_BASE` (the
records), the framebuffer, clear values, `CULL_CFG`, and the attachment
registers. `SEQ_TRI_COUNT` is ignored.

## Primitive assembly

For primitive `p` of an instance (or of the current strip or fan after a
restart), the vertex positions `n0, n1, n2` are:

| Topology       | n0          | n1            | n2            |
|----------------|-------------|---------------|---------------|
| list           | 3p          | 3p+1          | 3p+2          |
| strip, p even  | p           | p+1           | p+2           |
| strip, p odd   | p           | p+2           | p+1           |
| fan            | p+1         | p+2           | 0             |

These are Vulkan's orders, and `n0` is the provoking vertex (flat shading
reads corner 0). Odd strip primitives swap their last two corners, which
keeps the winding the same (`rasterization.flatshading.triangle_strip`
checks exactly this; an earlier order swapped the first two). Without an index buffer,
`VertexIndex = firstVertex + n`. With one, `VertexIndex = index[n] + vertexOffset`. With restart
enabled on a strip or fan, an index of all ones (of the index type) ends the strip: assembly
continues with a new strip after the last restart index the primitive touched.

`InstanceIndex = firstInstance + i`. The **triangle index** counts every
primitive assembled, culled or not, over all instances, so record `t` always
belongs to primitive `t`. It is 16 bits: a draw of more than 65,535
triangles is split into renders by the driver, which attachment load/store
allows.

## Vertex stage

- CSR `vertex_index`: `VertexIndex` (integer); also in r30
- CSR `instance_index`: `InstanceIndex` (integer); also in r31
- u25-u31: the constant window, loaded from `DRAW_VS_CONST` once per draw (see [Constant
  windows](#records-and-the-uniform-bank))
- `out_pos0..3`: output CSRs: clip-space X, Y, Z, W

Lanes 0-2 are the triangle's three corners; lane 3 is masked off. A
single-lane build runs the shader three times. The shader reaches vertex
buffers, push constants and uniform buffers through `LW`, with base
addresses from the draw's root table (CSR `root`). Varyings go to memory:

**`SOUT rs2, index`** (custom-2, `sout` in `rv_i`) stores `rs2` as output
component `index` of this invocation's corner, at
`recordBase + 4*48 + 4*(3*index + corner)`: a component's three per-vertex
values sit next to each other. In the 10-bit index, bits 7:0 are the
component, and bits 9:8 = k + 1 store corner k's lane only (0 stores every
corner). Masked lanes store nothing.

The shader runs once per triangle, not once per unique vertex, which Vulkan
allows. Vertex-stage stores and atomics are the optional
`vertexPipelineStoresAndAtomics` feature, which Borg does not report.

Its loads go through the core's load cache (B9): a vertex shader reads nothing
a pass writes, and each draw's `DESC_FLUSH` starts a new epoch, so the root
table, descriptors and push constants it loads per triangle hit after the
first. borgc stores a varying's `a0` and a flat output from corner 0 alone.
In the vkQuake e1m1 world pass (160x100, a replay at 4:2 cycles memory
latency) these and the setup ROM on one lane (below) take Pass 1 from
1.54 M to 1.24 M cycles: 1,379 per triangle, the vertex shader and the
setup of the triangle before it about 1,230 each, side by side.

## Setup ROM

After the vertex shader, the walker stages the twelve clip coordinates, the
viewport, the depth range, four constants and the depth bias into u0-u24,
and runs `BorgSetupRom`. With the viewport folded into the homogeneous
coordinates,

    X'k = Xk*sx + Wk*ox,   Y'k = Yk*sy + Wk*oy,   M = [X'; Y'; W]  (columns = corners)

the rows of `M^-1` are three planes `Ek(x, y) = ak*x + bk*y + ck`, with

    Ek = (perspective-correct barycentric k) / w,   E0 + E1 + E2 = 1/w.

A pixel is inside when all three `Ek >= 0`, which is exact for vertices
behind the eye: the region the test accepts is the part of the triangle with
`w > 0`. `z_ndc = sum(Ek*Zk)` is linear in screen space, and its plane `Zn`
is the fourth plane; `Zf = 1 - Zn` is the fifth. Together they clip to
Vulkan's `0 <= z <= w`. The facing is the sign of `det M`, which is the
orientation of the visible part even when some `w < 0`; with
`CULL_CFG.front_face_invert` clear, front is Vulkan's default
counter-clockwise (`det M < 0`).

The ROM reads its inputs as the CSRs `uniform0..24`, writes the record with
`SOUT` (stride 1) from lane 0 alone (it is scalar; on four lanes every word
was stored four times), and hands the walker a bounding box (minimum, maximum,
maximum), `det M` and whether the box holds for a corner behind the eye through
the CSRs `setup_screen0..5`, `setup_det` and `setup_clipped`. The box is the
clip to `0 <= Z <= W` (the raster's Zn and Zf tests), without clipping the
triangle: the corners inside and the edges' crossings of `Z = 0` and `Z = W`
with `W >= 0` (a pixel wider for their reciprocals). Both planes count because
reversed depth (vkQuake's infinite projection, `Z = near`) puts the near plane
at `Z = W`. A
triangle crossing the eye plane gets the box of what it can draw instead of the
whole grid; a candidate point with `W <= 0` leaves the box unbounded
(`setup_clipped` 0), and then the walker bins the whole grid when some `W <= 0`.
When every corner has `W > 0` and `0 <= Z <= W`, no crossing can count and a branch skips the
six of them: a setup run alone takes 1,016 cycles instead of 1,725, the result bit for bit the
same. The walker culls a triangle when `det M` is zero or its facing is culled, and
skips one whose box misses the render window, with a pixel of slack for the
reciprocals' rounding.

The ROM has three exits and a second entry. A box-only run (mode 3 below)
stops once `setup_det` and the screen positions are written (`boxPc`); a
single-sample draw without depth bias stops before the bias and the sample
depths (`shortPc`). `DRAW_CFG.points` starts the short path of a draw whose
triangles have the same Z and W at every corner at `pointPc` instead: one
`1/W` for all corners, the flat depth plane, no far-plane test and no sample
deltas, the same record bit for bit in about half the cycles (also for its
box-only run, `pointBoxPc`).

`FRCP` and `FRSQ` keep FP32's exponent range for this (the LUT core sees only
the mantissa); one Newton step gives about 22 bits, enough for the bounding
box and the raster ROM's `1/sum(E)`. `1/det M` takes two, to full FP32: it
scales the depth plane, and with one a flat `z = 0.5` rasterized some 2^-20
low -- more than a D32_SFLOAT ulp.

### Tile test

The binner bins a triangle only into the tiles of its box that no edge excludes. The setup ROM
also writes the three edge planes to the CSRs `setup_tile0..8` (a, b, c of E0..E2), with c moved
to the corner of `[lo, hi]^2` where the plane is largest: the samples' extent in a tile at the
origin plus 1/8 pixel, `[0.375, 3.625]` at one sample and `[0, 4]` at 4x (the offsets in u20,
u21). Per tile the binner evaluates `x*a + (y*b + c)` at the tile's first pixel on lane 0's FMA
of the raster unit, idle in pass 1, and skips the tile when an edge is negative and normal there:
no sample of it can be covered. The 1/8 pixel covers the rounding of this evaluation and the
raster ROM's (a few ulps of `|a x| + |b y| + |c|`, below 2^-5 of `|a| + |b|` at framebuffer
coordinates up to 16383); zero, NaN and infinities never reject. A test takes 11 cycles. In a
vkQuake e1m1 world pass at 160x100 it removes 45 % of the triangle-tile pairs (7,189 to 3,952),
each a bin entry, a setup transfer and four empty quads in pass 2.

### Depth bias

`DEPTH_BIAS_CONST` and `DEPTH_BIAS_SLOPE` (FP32, reset 0) are Vulkan's
`depthBiasConstantFactor` and `depthBiasSlopeFactor`; the driver writes 0
for both when `depthBiasEnable` is off, and for points and lines, which
Vulkan does not bias. The setup ROM adds

    o = m * slope + r * constant

to the triangle's depth offset, so every sample of every pixel carries it:

- `m = max(|dz/dx|, |dz/dy|)` of FragCoord.z, the approximation the spec
  allows;
- `r = 2^-15` for D16_UNORM (the spec's largest; 2^-16 is a hair under
  one D16 step), `2^-23` for D24_UNORM (`DEPTH_FORMAT.clamp`, kept as
  FP32); for D32_SFLOAT `2^(e - 23)`, `e` the exponent
  of the triangle's largest depth, which is exactly `ulp(max z)`. The largest
  depth is the depth plane at the three corners, or 1.0 with a corner behind
  the eye.

`depthBiasClamp` is an optional feature Borg does not report.

The depth test compares in float order (a negative depth, which bias can
produce, is below every positive one; -0 equals +0), and a draw's fragment
depth into a D16 attachment is clamped to [0, 1] and **rounded to D16**
first -- per sample, which only hardware can do at 4x -- with the flush's
and load's own conversions, so a depth stored, reloaded and drawn again
with EQUAL passes (`d16_depth_is_invariant_across_store_and_reload`).

A primitive **in the far plane** (Z = W at every corner: a skybox) gets
the exact depth plane Zn = 1: rebuilt from rounded coefficients it came out
1 +- an ulp, losing samples to the far test at 4x and failing LEQUAL
against a 1.0 clear at D32 (`far_and_near_plane_primitives_are_inside`).

## Raster ROM and fragment ABI

In a render (and on the MMIO pixel path with `DRAW_CFG.mode` set) the
dispatcher's per-pixel trigger runs `BorgRasterRom.drawInstructions` instead
of the three-plane edge test. Its `RAST r30, r31` hands the pixel centre to
the raster unit (`RasterUnit`), which reads the triangle's record from the
uniform page (once per triangle: it keeps it until that page is written) and
runs the program's arithmetic on an FMA per lane, in the order the ROM ran it,
about 38 cycles a quad beside the core. It leaves the registers below; the
program then writes `E0, E1, E2, Zn, Zf` to the CSRs `rast_e0..2`, `rast_zn`, `rast_zf`
(0x818-0x81C; FragCoord.z and the sample depths to `rast_frag_z` 0x81D and
`rast_sample_z0..3` 0x820-0x823). The dispatcher takes these writes for
coverage, per sample at 4x MSAA (the far plane's sample thresholds are the
depth plane's with the signs swapped). Pixel centres are built in FP32, exact
at any framebuffer size.

A shader may read these registers directly, but borgc reads the values
through the CSRs named below and keeps the registers reserved (r4 and r29
always, r5-r7 while it reads the barycentrics, r10-r12 for `FATTR`).

| Register | At fragment-shader start |
|---|---|
| r1-r3 | `E0..E2`: the edge planes, unscaled (see [Watertight edges]) |
| r4, r10 | `Zn = z_ndc` and `Zf = 1 - z_ndc` |
| r5-r7 | perspective-correct barycentrics `λk = Ek / sum(E)`; CSR `bary0`..`bary2` |
| r8       | `FragCoord.w = sum(E) * |1/det M| = 1/w`; CSR `inv_w`       |
| r9 | clobbered |
| r11-r14 | the depth at each MSAA sample, not written at one sample (see [Per-sample depth]) |
| r29 | `FragCoord.z` (CSR `frag_z`); the fragment's depth unless the shader writes `out_depth` |
| r30, r31 | `FragCoord.xy`, the pixel centre; CSR `frag_x`, `frag_y` |
| u0-u19 | the triangle's record image: its planes (see below); CSR `uniform0`+u |
| u20-u31 | the constant window, loaded from `DRAW_FS_CONST` once per render |

[Watertight edges]: #watertight-edges
[Per-sample depth]: #per-sample-depth

The noperspective barycentric of corner k is `Ek * Wk * |1/det M|`
(`Wk` is available if the vertex shader outputs it as a varying).

**`FATTR rd, index`** (funct7 0x44) loads component `index`'s three
per-vertex values into `rd, rd+1, rd+2` of every active lane (one memory
read per word for the whole quad). A varying is then

    v = λ0*a0 + λ1*a1 + λ2*a2         (FMUL + 2 FMADD)

`flat` uses `a0`, the provoking vertex.

borgc's shaders store each component as `a0`, `a1 - a0` and `a2 - a0`
instead: the vertex shader's coarse `DDX` and `DDY` across the corner lanes
are the differences, stored with the corner select above. A varying is then
`a0 + λ1*d1 + λ2*d2` (two FMADDs), which returns a constant exactly; the sum
of three rounded weights does not (1.0 can come back as 0.99999994, and
`int()` of it as 0). `FATTR` reads the record in memory;
caching attributes on chip is a possible later optimization, not part of the
contract.

### Watertight edges

A sample on an edge two triangles share must be covered by exactly one of
them. The setup ROM therefore stores each edge plane **unscaled**: the cross
product of the edge's two corners, each component `round(p) - round(q)` of
two separately rounded products (no FMA), with its sign flipped when
`det M < 0` so that inside is `>= 0`. The triangle on the other side of the
edge computes the exact negation, and the per-pixel evaluation and the MSAA
deltas are sign-symmetric too, so the two triangles' values are exact
opposites at every sample. A sample exactly on an edge (value 0) is then
covered only by the triangle for which the edge is a **top or left** edge:
inward normal `(a, b)` with `a > 0`, or `a == 0` and `b > 0`. The tile
sequencer derives those flags from the planes as they arrive. The division
by `det M` that used to scale the planes cancels in `Ek / sum(E)`; it
survives only as `|1/det M|` for `FragCoord.w` and in the depth plane.

### Per-sample depth

At 4x MSAA the depth test uses each sample's own depth, not the centre's:
the raster ROM computes `FragCoord.z + {d0, d1, -d1, -d0}` into r11-r14 from
the depth plane's sample deltas (record words 17-18, already in framebuffer
depth), and the dispatcher tests and stores sample s with its own value. If
the shader writes `out_depth` (`FragDepth`), that value is used for every sample.
Builds without blend or stencil write one depth per pixel (their tile writes
are broadcast), and keep the centre's.

At one sample (`SAMPLE_MASK_CFG` bit 6) every sample sits at the pixel centre
and all four depths equal `FragCoord.z`, so the ROM halts before computing
them: r11-r14 keep whatever they held and the depth test uses the centre's depth.

### Sample masks and coverage in the shader

`SAMPLE_MASK_CFG` (0x380): bits [3:0] the pipeline's static sample mask
(`pSampleMask`, reset all ones), bit 4 alpha to coverage, bit 5 the fragment
shader writes `gl_SampleMask` to **r19**. The static mask applies before
shading; alpha to coverage (the first `round(alpha * 4)` samples) and the
shader's mask after it, and after `ZTEST`'s early depth writes.

**One sample.** Bit 6 is `rasterizationSamples = 1`, which Vulkan requires
alongside 4 for every attachment. The walker puts all four sample offsets at
the pixel centre, so coverage and depth are the centre's; every mask acts on
sample 0 (alpha to coverage covers it from alpha 0.5, the shader's mask is
its bit 0) and holds for all four; `SMASK` returns one bit; each pixel counts
once for occlusion. The four copies are identical, so the resolve is exact:
a pixel is wholly the triangle's or untouched. A multi-pass (Wafer) build
renders one pass instead of four. Attachments are then single-sample; do not
combine with `ATTACH_MS`.

**`SMASK rd`** (funct7 0x46) returns the lane's coverage mask after the
static mask: `gl_SampleMaskIn`. It also gives the compiler **centroid**
interpolation: when the mask is not full, evaluate the edge planes (in
u0-u8) at the first covered sample's offset, `Ek + ak*ox + bk*oy`, and
normalize as usual.

## Render windows

A render covers a **window** of `SEQ_TILES_PER_ROW x SEQ_TILE_ROWS` tiles
whose first tile is `FB_ORIGIN`, inside a framebuffer `FB_PITCH` tiles wide.
Bins, the tile walk and `coordWidth` are window-relative; flush and load
addresses, pixel centres (FragCoord), the scissor and the viewport are the
framebuffer's. A framebuffer larger than one render's bin table (256x256
pixels on the ULX3S/sim build) is drawn as several windows -- the same draw,
once per window; a triangle entirely outside a window is not binned there.
With the registers at reset the window is the whole, square framebuffer.

**Box cache.** Every window runs the draw's vertex shader and setup for every
triangle, even the ones it then culls as outside. `SEQ_TILE_ROWS` bits 13:12
keep a word per triangle below `SEQ_SETUP_BASE` (triangle t at
`SEQ_SETUP_BASE - 4 - 4t`): its framebuffer box, x low, x high, y low, y high
in 16-pixel bytes, empty when culled and full when the setup box is unbounded.
Mode 1 writes it, mode 2 skips the vertex shader and setup of each triangle
whose box misses the window. Draws with primitive restart do not skip.
Mode 3 writes it for the triangles t = k (mod n) only, k and n in bits 20:16
and 25:21, and bins nothing; draws with primitive restart write every box.
On the simulator borgvk splits a pass into strips, each its own GPU: every
strip writes its slice of the boxes in mode 3, takes the others' from their
memory, and renders its windows in mode 2, so each triangle's vertex shader
runs once for the boxes and then only in the strips it reaches. With one
strip, borgvk writes the cache in the first window and reads it in the others.

**Bin capacity.** A tile's bin holds `SEQ_BIN_ROW_BYTES / 2` triangles
(at most `maxTrianglesPerTile`), and a window's records need
`SEQ_SETUP_BASE` room for every triangle of the draw. Records are the
driver's to size, since it knows the draw's triangle count; bins depend on
where triangles land, so the hardware handles them: a triangle that finds
its bin full makes a **partial render**. The hardware renders what the bins
hold, clears them and continues the draw, each later part loading what the
last stored (`docs/B11_partial_render.md`). Reading `SEQ_TRIGGER` returns
bit 0 done.

## Render lists

One `SEQ_TRIGGER` can render **many draws**: `RENDER_LIST` (0x3F4) holds the
byte address of a list, 0 for the single draw in the registers. A scene of
hundreds of draws then clears, loads and flushes each tile once, not once per
draw.

A list is a sequence of entries of two words, ended by a zero word:

| Word | Content |
|------|---------|
| 0    | address of the draw's **state block** (0 ends the list) |
| 1    | address of its **parameter block**, 0 for none |

A **block** is a count `n` and `n` pairs (register byte offset, value). The
hardware writes each pair to the register as the driver would over the bus
(`BorgRegPlayer`), so every register a draw can set can be set per draw, and
there is no second copy of the register map. A write to `SEQ_TRIGGER` is
dropped. The driver's own bus requests (status polls) interleave with these
writes.

Per entry, Pass 1 plays the state block (skipped when it is the block the
previous entry named), then the parameter block, and runs the draw: its
triangles are numbered on from the previous draw's and binned into the same
bins, and each record's meta word carries the state block's address (bits
31:2). Pass 2 then renders every tile once; when the next triangle's state
block is not the one in the registers, it is played again and the fragment
shader and its constant window are reloaded.

So the split is the driver's:

- **State block**: everything Pass 2 needs (fragment shader, `DRAW_FS_CONST`,
  blend, stencil and depth configuration, the fragment shader's
  `TEX_DESC_BASE`, `LS_BASE`), and whatever of Pass 1 the draws sharing it
  have in common (vertex shader, viewport, culling, `DRAW_CFG`).
- **Parameter block**: what differs between draws of one state (counts, first
  vertex and instance, index buffer, and the vertex shader's `TEX_DESC_BASE`
  -- written after the state block, it holds for Pass 1 only).

Draws that share a state block cost no switch in Pass 2. Registers of the
render itself are written before the trigger and belong in no block: the
window, the attachments and their formats, clear values, `TILE_LOAD`,
`SEQ_SETUP_BASE` and the bins, and the record stride (`DRAW_CFG` bits 9:6,
one for the whole list). The list shares the render's limits: 65,535
triangles; a full bin splits it into parts as it does a single draw, the
current draw's blocks played again before it continues.

## Colour attachments

`ATT_CFG` sets 1-4 colour attachments. Attachment 0 is the historical one
(`SEQ_FB_BASE`, `FLUSH_FORMAT`, the sequencer's clear colour, `TILE_LOAD`
bit 0); 1-3 have their own base, format, clear colour and loadOp. Each tile
is rendered **once per attachment** (twice for a RAW128 one, see
[B3](B3_colour_formats.md)), clearing or loading that attachment, running
every triangle and flushing to it. The CSR **`attachment`** holds the
attachment the pass renders plus 4 x its slice, and the fragment shader
writes that attachment's colour to `out_c0`..`out_c3` (a RAW format: its
words to `out_c0`, `out_c1`). Depth and stencil are the same in every
pass and are stored in the last; the occlusion count is taken in the first.
Like multi-pass MSAA, a fragment shader's stores would run once per
attachment, which the optional `fragmentStoresAndAtomics` feature (not
reported) would forbid.

## Points and lines

No hardware: they are expanded into triangles in the vertex stage. The
driver draws a triangle list of 6 vertices per point or line segment; each
vertex-shader run derives its primitive and corner from `VertexIndex`,
pulls the endpoint(s) itself (through the index buffer, if any), clips a
segment to the near plane in clip space, and offsets its corner by half a
pixel -- for a line, along the minor axis, which is the parallelogram Vulkan
allows for non-strict lines (`strictLines = false`). The corners carry their
endpoint's varyings, so attributes interpolate along the line with
perspective correction; `gl_PointCoord` is a varying the vertex stage adds.

**Points (built).** A point is six vertices, two triangles. The driver
gathers each vertex attribute six times and adds an attribute in texture slot
15, `(dx, dy)` per corner: +-0.5 pixel in clip units (`2 / extent`). borgc
(`vfetch` bit 30, set by the pipeline) fetches it and moves the corner by
`(dx, dy) * gl_PointSize * w`; the size is clamped to `pointSizeRange`
[1, 64] (`largePoints` is reported). Culling is off for point pipelines. The
corner attribute is slot 16, so the application keeps locations 0-15.
`gl_PointCoord` is two more varyings after the vertex stage's own: the
driver compiles the vertex stage, reads its varying count from the blob and
passes it to the fragment stage in the top byte of its option word, then
recompiles the vertex stage with the extra outputs only if the fragment
stage reads `gl_PointCoord`. Lines are not built.

**Constant windows.** The vertex constant window is u25-u30 and the fragment
one u20-u30: `Borg.scala` never lets the DMA write u31. Since ISA v2 a
shader reads a window word only with `CSRRS rd, uniform0 + u`; borgc builds
every constant in code instead, so borgvk stages empty windows.

## Records and the uniform bank

Triangle `t`'s record is at `SEQ_SETUP_BASE + (t << DRAW_CFG.record_shift)`:

| Words  | Contents                                                          |
|--------|-------------------------------------------------------------------|
| 0-8    | edge planes a, b, c of E0, E1, E2 (unscaled, sign-normalized)     |
| 9-11   | depth plane Zn: a, b, c                                           |
| 12-14  | depth scale, depth offset, 1.0                                    |
| 15     | meta: bit 1 = back-facing (written by the walker)                 |
| 16     | `|1/det M|`                                                       |
| 17-18  | the depth plane's sample deltas in framebuffer depth              |
| 32-39  | MSAA sample deltas d0, d1 of each of the four planes              |
| 48-... | varyings, three words per component (`SOUT`, `FATTR`)             |

Pass 2 DMAs words 0-19 into a uniform page per triangle and, at 4x, words
32-39 into the coverage logic. The pages are a setup cache: a triangle whose
record is resident is not loaded again, and a miss takes the first page from a
round-robin pointer that no quad in flight reads, so it waits only when every
page is in use. Default has eight pages (256 uniforms), Wafer one. In the
vkQuake e1m1 world pass (160x100, replayed at 4:2 cycles memory latency) eight
pages instead of two cut the misses from 3,307 to 2,515 of 3,952
triangle-tile pairs and remove the 0.58 M cycles a load waited for its page:
Pass 2 takes 3.90 M cycles instead of 4.11 M (four pages: 3.93 M). Most of the
wait moves to the core, which now limits Pass 2. In a render the fragment
constant window is read from page 0 whatever page the triangle is in, so a
switch to another window loads it once.

The uniform bank is thus split in both passes: the low words are the
hardware's per-triangle data, the high words the stage's constant window,
which the per-triangle loads never touch.

| Pass | Hardware words             | Constant window                    |
|------|----------------------------|------------------------------------|
| 1    | u0-u24: setup ROM inputs   | u25-u31: vertex shader (7 words)   |
| 2    | u0-u19: record words 0-19  | u20-u31 of page 0: fragment shader |

The driver picks the smallest record shift that fits the pipeline's outputs:
`48 + 3*N` words for `N` varying components, so 8 (256 bytes) for up to five
and 10 (1 KB) for 64.

## The legacy path

Before the draw front end, the firmware wrote a descriptor per triangle, and
a Pass-1 sequencer (`BorgGeometrySequencer`) ran a driver-supplied vertex and
setup shader and staged a fixed uniform layout. It was removed on 2026-09-26,
once `borgc` compiled for the draw front end by default, to fit the ULX3S.
Its registers (`SEQ_DESC_BASE`, `SEQ_SETUP_ADDR/LEN`, `SEQ_INV_WIDTH`,
`SEQ_TRI_COUNT`, `SEQ_RAST_ADDR/LEN`) keep their slots but have no hardware
behind them. `SEQ_TRIGGER` always renders a draw; `DRAW_CFG.mode` only picks
the MMIO pixel path's (`CMD_ENQUEUE`/`ITER`) program: 0 the three-plane edge
test (`BorgRasterRom.instructions`), 1 the draw raster program.

## Using it: a minimal draw

This is exactly what `BorgDrawTests.DrawRig` does, and it renders correctly
on every configuration. All addresses are GPU byte addresses.

**Memory.**

- Vertex shader and fragment shader code, contiguous (the instruction
  cache fetches past IMEM from there).
- A vertex buffer in whatever layout the vertex shader pulls, here six
  words per vertex: X, Y, Z, W (clip space), then two varyings r, g.
- Optionally an index buffer (16- or 32-bit).
- The vertex constant window, 10 words: here word 0 = vertex buffer word
  address (`vb / 4`), word 1 = 6 (stride), word 2 = 1.
- The fragment constant window, 12 words: here word 0 = 0.0.
- Room for the records: `triangles << record_shift` bytes at
  `SEQ_SETUP_BASE`, plus the bin table and the framebuffer as usual.

The listings below are ISA v1, from before the migration ([B8](B8_isa_v2.md)):
in v2 the window words are `CSRRS` reads of `uniform0 + u`, the loads are
`LW`, the integer ops `ADD`/`MUL`, the position goes out with `CSRRW` to
`out_pos0`..`out_pos3`, and the colour to `out_c0`..`out_c2`.
`BorgDrawTests.DrawRig` holds the current programs.

**Vertex shader** (varying `k` = `SOUT` index `k`):

    IMUL  r9, r30, u26        ; VertexIndex * stride        (funct3 = 2)
    IADD  r9, r9, u25         ; + vertex buffer word address
    LOAD  r1, r9              ; X      then IADD r9, r9, u27 between loads
    LOAD  r2, r9              ; Y
    LOAD  r3, r9              ; Z
    LOAD  r4, r9              ; W
    CSRRW x0, out_pos0, r1    ; .. out_pos3, r4: the clip-space position
    LOAD  r10, r9             ; r
    LOAD  r11, r9             ; g
    SOUT  r10, 0              ; varying 0
    SOUT  r11, 1              ; varying 1
    HALT                      ; (word 0)

**Fragment shader** (loaded at IMEM offset 1, `FRAG_PC` = 1):

    FATTR r10, 0              ; r10..r12 = varying 0 at corners 0, 1, 2
    FMUL  r26, r5, r10        ; red = l0*a0 + l1*a1 + l2*a2
    FMADD r26, r6, r11, r26
    FMADD r26, r7, r12, r26
    FATTR r10, 1              ; green likewise into r27
    ...
    FMUL  r28, r5, u20        ; blue = 0.0 from the constant window
    HALT                      ; depth: r29 already holds FragCoord.z

**Registers**, then `SEQ_TRIGGER`:

    SEQ_VERT_ADDR/LEN, SEQ_FRAG_ADDR/LEN, FRAG_PC = 1
    SEQ_BIN_BASE, SEQ_BIN_ROW_BYTES, SEQ_SETUP_BASE (records)
    SEQ_FB_BASE, SEQ_TILES_PER_ROW, SEQ_CLEAR_LO/HI, FLUSH_FORMAT, DEPTH_CFG, CULL_CFG
    DRAW_CFG            = 1 | topology << 1 | index_type << 3 | restart << 5 | record_shift << 6
                          | points << 10
    DRAW_VERTEX_COUNT   = vertices (or indices) per instance
    DRAW_INSTANCE_COUNT = 1 or more
    DRAW_FIRST_VERTEX, DRAW_FIRST_INSTANCE, DRAW_VERTEX_OFFSET, DRAW_INDEX_BASE
    VIEWPORT_SX/SY      = width/2, height/2      (FP32)
    VIEWPORT_OX/OY      = x + width/2, y + height/2
    DEPTH_SCALE/OFFSET  = maxDepth - minDepth, minDepth
    DRAW_VS_CONST, DRAW_FS_CONST
    SEQ_TRIGGER = 1     ; then poll STATUS bit 5 (sequencer busy) until clear

`SEQ_TRI_COUNT` is not used in draw mode. With `record_shift` 8 a record
holds five varying components; use 10 for up to 64.

## Tests

- `SOUT` by corner, `FATTR` to every lane, the vertex indices: `BorgCoreDrawTests`
- `FRCP`/`FRSQ` over FP32's range: `FrcpFp32RangeTests`
- Setup ROM vs a double-precision inverse, corners behind the eye, the tile planes:
  `BorgSetupRomTests`
- Tile test never drops a tile with a covered pixel or sample, 1x and 4x, slivers, corners behind
  the eye: `TileTestTests`
- Raster ROM: planes, barycentrics, 1/w, depth: `BorgSetupRomTests`
- Whole draws: perspective-correct varyings, depth planes, corners behind the eye, lists, strips,
  fans, restart, instancing; single-lane, 4-lane and Wafer sizing: `BorgDrawTests`
- Shared edges covered exactly once (an edge through samples, a random perspective fan):
  `BorgDrawTests.shared_edges_are_covered_exactly_once`
- Static sample mask, alpha to coverage, shader mask, SMASK:
  `BorgDrawTests.sample_mask_alpha_to_coverage_and_smask`
- Depth tested at each sample's position: `BorgDrawTests.depth_is_tested_per_sample`
- A 16x8 framebuffer as one non-square window and as two windows:
  `BorgDrawTests.render_windows_and_non_square_framebuffers`
- Three colour attachments (cleared, BGRA, loaded) with depth LESS:
  `BorgDrawTests.several_colour_attachments`
- One entry per bin: every topology, restart and instancing, depth ALWAYS and LESS, 1x and 4x, in
  parts equal to one render (colour, depth, occlusion count):
  `BorgDrawTests.a_full_bin_renders_in_parts`
- Four draws with two fragment states as one render list, against the same draws one render each; 1
  lane, 4 lanes, Wafer sizing: `BorgDrawTests.render_list_of_draws_with_two_states`
- The same render list with one entry per bin: the states played again for each part:
  `BorgDrawTests.a_render_list_renders_in_parts`
- `TILE_LOAD` keep: a loading render leaves the tiles it does not reach untouched:
  `BorgDrawQuadTests.raw_colour_formats_and_tld`
- One sample: centre coverage and depth, one count per pixel, exact resolve, masks on sample 0;
  resident and Wafer multi-pass: `BorgDrawTests.single_sample_rasterization`
- Depth bias against a reference, random triangles incl. corners behind the eye:
  `BorgSetupRomTests.setup_rom_adds_depth_bias`
- Depth bias in a draw: the constant term to r for D16 and D32_SFLOAT, the slope term to the sample,
  negative biased depth: `BorgDrawTests.depth_bias_constant_and_slope`

## Not covered yet

Nothing in the hardware list. borgvk records every draw, cube.c's
included, into the render list, with vertex buffers bound as attribute
descriptors (`list::Cmd::Vattr`).
