# Texture Unit: Descriptors, Mipmaps, Formats

Status: implemented and tested in simulation, September 2026, on branch
`feat/vulkan-conformance-gaps`; in every build. Module `BorgSampler`, format table
`TexFormat`.

It is Borg's only texture path. It replaced the legacy one (`FTEX`,
`BorgTextureUnit`), removed on 2026-09-25, which sampled square power-of-two
RGBA16F textures of at most 256x256, one mip level, through four
base-address registers that shared one size and one sampler. The comparison
that motivated the new unit:

| Limit | Legacy `FTEX` | `TEXD` | Vulkan 1.0 |
|---|---|---|---|
| Size | square, power of two, 256 | any width/height/depth up to 4096 | 4096 (3D 256) |
| Mipmaps | none | 13 levels, nearest/linear, LOD from the quad, bias, clamps | full chains |
| Types | 2D | 1D, 2D, 3D, cube (face as layer), arrays | all |
| Formats | RGBA16F | 51 (every mandatory sampled format) | table |
| Bindings | 4, one size and sampler | 256 textures and 256 samplers per table | 16 each |
| Filtering | bilinear via UNORM8 | nearest, bilinear, trilinear in FP32 | same |
| Address modes | per axis, border only on neighbours | per axis, all 5, 6 border colours | same |
| Compare, gather, texelFetch, offsets | none | all | core |
| Sub-texel / mipmap precision | 3 bits above 128 texels | 8 bits / 8 bits | 4 / 4 |

## Instructions

The instructions are custom-1 R-types (`rv_i`); the shader passes the
descriptors' addresses ([ISA v2](B8_isa_v2.md)).

**`TEXS rs1, rs2`**: `rs1` = the sampler descriptor's address, `rs2` = the
rest of the control word (below, bits 16 and up), kept for every `TEXD` after
it.

**`TEXD rd, rs1, rs2, rs3`**: sample the texture whose descriptor is at
address `rs3`, with `u = rs1`, `v = rs2`, read from the lowest active lane.
The result's R, G, B, A go to `rd .. rd+3` (FP32; raw integers for integer
formats), in every active lane. All four lanes are sampled together, so the
unit takes an implicit LOD from the quad's coordinates.

**`TEXAD rs1, rs2, rs3`**: this lane's extra arguments, kept for every
`TEXD` after it: `rs1` = w (3D) or array layer (1D arrays use v, 2D arrays
and cubes w), `rs2` = LOD (explicit) or bias, `rs3` = depth reference. For
`texelFetch`, integers.

Control word (borgc's; bits 15:0 are its texture and sampler indices, which
it turns into descriptor addresses, and `TEXS` takes the rest):

- Bits 7:0 — texture index into the texture table
- Bits 15:8 — sampler index into the sampler table
- Bits 17:16 — operation: 0 sample, 1 fetch (`texelFetch`: integer u, v, TEXAD layer and level), 2
  gather, 3 size (`textureSize`)
- Bits 19:18 — gather component
- Bits 20 — depth compare against TEXAD's reference
- Bits 22:21 — LOD: 0 implicit (quad derivatives), 1 implicit + TEXAD bias, 2 TEXAD LOD, 3 query
  (`textureQueryLod`, with operation 0)
- Bits 26:23 — texel offset u (signed, -8..7)
- Bits 30:27 — texel offset v
- Bits 31, 20:18 — 3D images only: texel offset w (sign in 31), in the gather and compare bits a 3D
  image cannot use

## Descriptors

Descriptors are plain memory: borgvk keeps them in a texture and a sampler
table, whose addresses are words 1 and 2 of the draw's root table (CSR
`root`). Writing `desc_flush` (0x378, once `TEX_DESC_BASE`) makes the unit
forget the four texture and four sampler descriptors it caches.

Texture descriptor, 16 words at `texture table + 64*index`:

- Word 0: base byte address
- Word 1: width-1 [15:0] (to 65536: texel buffers), height-1 [27:16], type [29:28] (0 1D, 1 2D, 2
  3D, 3 cube), layout [30] (0 tiled 4x4, 1 linear)
- Word 2: depth or layers-1 [9:0], levels-1 [13:10], format [19:14] (`TexFormat` code), component
  swizzle R [22:20], G [25:23], B [28:26], A [31:29] (`VkComponentSwizzle`: 0 identity, 1 zero, 2
  one, 3-6 R-A)
- Word 3: tiled: bytes per array layer (all its levels); linear: bytes per row
- Word 4-15: byte offset of level 1 .. 12 from the base

Sampler descriptor, 4 words at `sampler table + 16*index`:

- Word 0: [0] mag linear, [1] min linear, [2] mip linear, [5:3] [8:6] [11:9] address mode U V W
  (`VkSamplerAddressMode` 0-4), [14:12] border colour (`VkBorderColor` 0-5), [15] compare, [18:16]
  compare op (`VkCompareOp`), [19] unnormalized coordinates
- Word 1-3: mip LOD bias, min LOD, max LOD (FP32)

The image view's **component swizzle** applies to the result (and, for
gather, to the component gathered). A **depth compare** against a UNORM
format clamps the reference to [0, 1] first.

**LOD query** (operation 0, LOD mode 3) answers `textureQueryLod`: the quad's
implicit LOD as for a sample, then, as floats in the result block's first two
words, the level the min filter would use (lambda clamped to the sampler's
min/max LOD and the levels, rounded for nearest mipmapping) and lambda itself
with the sampler's bias, unclamped. No texel is read.

**Size** (operation 3) answers `textureSize` and `textureQueryLevels`: with the
integer level in TEXAD's LOD it returns width and height (each `max(1, n >> level)`),
depth (3D, shifted) or layers (arrays and cubes, as stored: a cube has 6 per cube),
and the number of levels, in the result block. The sampler descriptor and the
component swizzle are not used.

## Layouts

**Tiled** is the framebuffer's layout: 4x4 tiles of 16 texels, row-major
inside a tile, tiles row-major over the level (`ceil(width/4)` per row). So a
colour attachment is a texture with no copy: an RGBA8/BGRA8 flush is
`R8G8B8A8_UNORM`/`B8G8R8A8_UNORM` tiled, with the attachment's width. Level
`l` has size `max(1, size >> l)`; 3D slices follow each other inside a level;
array layers follow each other, each holding all its levels.

A **16-byte** texel is the exception: its tile's first 128 bytes hold bytes
0-7 of the 16 texels and the next 128 bytes bytes 8-15, which is what a
RAW128 colour attachment renders in its two slices
([B3](B3_colour_formats.md)).

**Linear** is row-major with the descriptor's row pitch; one level and one
layer, which is all Vulkan requires of linear images.

## How a sample is computed

1. **LOD.** Implicit: `rho = max(|du/dx|*W + |dv/dx|*H + |dw/dx|*D, the
   same in y)` from lanes 1-0 and 2-0 (the approximation Vulkan allows; the
   w term only for 3D), `lod =
   log2(rho)` (a 65-entry table interpolated on 8 more mantissa bits,
   within 0.54/256 of the true log2; the bare table was 5.9/256 off). Plus
   the sampler's and TEXAD's bias, their sum clamped to +-15
   (`maxSamplerLodBias`), then to [min, max]. 1D arrays leave the layer (in
   v) out of rho. `lod <= 0` magnifies (level 0, mag
   filter); otherwise the nearest level is `ceil(lod + 0.5) - 1`, or two
   levels weighted by the fraction (mip linear).
2. **Coordinates**, per axis and level. REPEAT and MIRRORED_REPEAT wrap the
   float exactly (mod 1 or 2) before scaling, so large coordinates keep
   their precision; clamping modes clamp to [-4, 4). Times the level's size,
   minus half a texel when filtering, in fixed point with 8 fraction bits;
   plus the offset. Each tap's texel index is then wrapped, mirrored,
   clamped or marked as border. A border texel takes the border colour in
   the channels its format has; the others read (0, 0, 0, 1) as any texel's
   do.
3. **Taps**: 1, or 2/4/8 (1D/2D/3D) per level when filtering. Each is
   fetched (1-4 words), decoded to FP32, compared if asked, and added to the
   result with its weight on one FP32 FMA: each channel enters the FMA's
   pipeline in the cycle it is decoded, and the next tap starts while the
   sums are in flight; only the answer waits for them. Single taps and integer
   formats bypass the FMA and are exact.
4. **Cube maps** filter seamlessly: a tap off a face reads the neighbouring
   face across the edge (the remap is derived from the face definitions at
   elaboration, `CubeEdges`). A tap past a corner has no face; it becomes
   the average of the three texels meeting there, which are the other three
   taps of its 2x2 footprint. That is the spec's recommendation ("Cube Map
   Corner Texel": the corner texel *should* be the average of the three,
   *may* be something else as long as three equal texels give that value),
   and it is what dEQP's reference (`tcuTexture.cpp`, `getCubeLinearSamples`)
   computes. Gather returns the averaged corner texel too. Integer formats,
   which cannot be averaged, keep the corner's own-face texel, one of the
   three, which the spec's "may" allows. NEAREST clamps to the face's edge,
   as the spec requires; other address modes do not apply to cubes. The
   face comes from TEXAD's layer (0-5, +X -X +Y -Y +Z -Z); the direction's
   major-axis projection to (face, s, t) is the compiler's.

One sampler serves the quad. It reads the descriptors (four texture and four
sampler descriptors cached, direct-mapped by address, and the last two level
offsets) and takes the implicit LOD (its twelve FMA operations back to back,
x and y interleaved). Then one of two paths samples the lanes.

**The fast path** takes a plain sample (operation 0, no compare, no LOD
query) or a texelFetch of a 2D, tiled, single-layer texture whose texel is
four 8-bit UNORM channels (R8G8B8A8_UNORM, B8G8R8A8_UNORM), with no texel
offsets; a sample with normalized coordinates and any filter, mipmap mode
and address mode, a texelFetch (which reads no sampler descriptor) nearest
and clamped at its own level. A job per lane
and level enters a five-stage pipeline a cycle: lambda and the coordinates
in fixed point; the level, its offset and sizes; the scale by the size (a
multiplier per axis); texels, fractions and the wrap (one step is enough
without offsets); the tile rows (a multiplier per row). Its taps, 1 or 4,
leave it one a cycle: address and weight (Q.24, the axes' and the level's
weights multiplied), the texel cache or memory, the weighted sum per channel
in integers. A lane's sums become FP32 as sum / (255 * 2^24), truncated and
exact, so one texel equals the general path's decode and a filtered result
is closer than the FMA chain's; the lane answers in the cycle of its last
tap. vkQuake samples only through it.

**The general path** is two state machines. The setup per lane and level
picks the level and scales, offsets and wraps the coordinates. It hands each
lane's level to the taps, which address, fetch, decode and filter its texels
and answer, and sets up the next lane meanwhile. Each has a multiplier; they
share one FMA and the memory port, the taps' fetches first. A sample costs
tens to hundreds of cycles: conformance at the area of a state machine.

The texture unit writes each lane's four words as it answers, one a cycle,
the lanes side by side.

A 64-word texel cache answers the words bilinear taps and magnified textures read again
without a memory request: 16 lines of 4 words (a row of a 4x4 tile, one 16-byte read burst, one
line of the Nexys Video's DDR3 bridge), two ways of 8 sets indexed by a fold of the line address.
A miss reads the whole line and answers with its last word; a memory without bursts answers a
word a request and the fill goes on. `desc_flush` and an MMIO program start clear it, so a draw
or dispatch never sees texels from before the last write. Its size is measured on vkQuake's
world pass (160x100, 136,792 texel words fetched, `desc_flush` about 1,000 times): with word
fills 64 words direct-mapped miss 30.5k words, two-way 28.3k, and no size gets below 27.7k.
Lines of 4 words two-way need 14.5k fills at 64 words and 13.4k at 1,024; lines of 16 words
11.1k at 64 words and 7.1k at 256, each four times the transfer.

vkQuake's world pass on the direct simulator (cycles; images identical):

| Step | Cycles |
|---|---|
| Before (two samplers, two lanes each, state machines only) | 5,732,652 |
| Four sampler descriptors cached | 5,520,192 |
| Two level offsets kept | 5,386,532 |
| The fast path | 4,824,148 |
| One sampler for the quad (one texel cache, LOD and descriptors once) | 4,656,893 |
| Lanes answer in a cycle, written side by side | 4,551,686 |
| Two-way texel cache | 4,541,842 |
| Read bursts: DMA, register player, FATTR (memory port, B9) | 4,025,432 |
| Texel cache lines of 4 words | 3,988,024 |

Its post pass, 4,001 texelFetch of the 160x100 frame: 990,146 cycles before, 1,133,127 with one
sampler on the state machines, 933,089 with texelFetch through the fast path.

## Using it: a textured fragment shader

    ; the texture and sampler descriptors in their tables, the tables'
    ; addresses in words 1 and 2 of the root table
    CSRRS r13, root                ; the root table
    LW    r8, 4(r13)               ; texture 0's descriptor: the texture table
    LW    r3, 8(r13)               ; sampler 0's: the sampler table
    ADDI  r1, x0, 0                ; the rest: sample, implicit LOD (TEXS has no x0 form)
    TEXS  r3, r1
    FATTR r10, 0                   ; interpolate u into r9 ...
    FATTR r10, 1                   ; ... and v into r14 (see B1)
    TEXD  r20, r9, r14, r8
    ; r20..r23 = RGBA

`BorgDrawTests.renderToTexture` renders a triangle into an RGBA8 attachment,
then draws a quad whose fragment shader samples that attachment,
and checks that the second image equals the first pixel for pixel.

## Software

- **borgc** (`mesa/src/borg/compiler/`) selects a sample as its own `TEX`
  on a control word that carries the instruction's `texture_index` in bits
  7:0 and `sampler_index` in 15:8, plus the texture and sampler offsets of
  an array indexed at run time. `tex_addresses` then turns it into `TEXS`
  and `TEXD` with the descriptors' addresses from the root table, setting
  the sampler only when it changes within a block. R, G, B, A land in
  r20-r23.
- **Descriptor indices** are the driver's: before borgc, borgvk replaces
  each texture and sampler deref by index k, entry k of the pipeline's list
  of (texture, sampler) descriptor slots. An array indexed at run time takes
  consecutive entries, and a pipeline with one texture uses index 0. A
  vertex shader's index k is `BORG_VTEX_SLOT + k`.
- **borgvk** packs the sampler descriptor from the app's `VkSampler` at
  `vkCreateSampler`; a descriptor set holds packed sampler descriptors,
  immutable ones from the layout. While recording a draw it gives each
  entry k a texture slot, a sampler slot and a texel base (`list::Cmd::TexSlot`).
  An image or texel buffer in the device heap whose format the sampler
  reads unconverted (single-sample, linear or tiled) gets only its
  descriptor (`Cmd::TexDesc`); any other is converted and tiled into the texel region
  at the base (`Cmd::TexLevels`, `Cmd::TexChunk`). The list builder
  (`list.rs`) writes descriptor k, its vertex copy at `BORG_VTEX_SLOT + k`
  and sampler k into the draw's tables (32 slots).

## Tests

- All 51 formats; 20 address mode/filter/border combinations on 5x3; explicit and implicit LOD,
  bias, clamp, trilinear on a 16x8 chain; 3D, 1D/2D arrays, linear layout, float filtering; compare
  (PCF), gather, texelFetch, offsets -- against a reference of Vulkan's rules: `BorgSamplerTests`
- Component swizzles (sample, integer, gather), border colours on 1- and 2-channel and depth
  formats, Dref clamp for D16 (not D32), 3D w offset, bias clamp, 1D-array LOD:
  `BorgSamplerTests.swizzle_borders_dref_3d_offsets_bias_clamp_1d_lod`
- Seamless cube: every edge and corner of all six faces, filtered and gathered (UNORM and UINT),
  against a reference that folds taps over the edge in 3D:
  `BorgSamplerTests.seamless_cube_edges_and_corners`
- Render to texture and sample it, through the whole Borg:
  `BorgDrawQuadTests.render_to_texture_and_sample_it`

## Not covered yet

Anisotropic filtering (an optional feature) and cube arrays (the optional
`imageCubeArray`). Compressed formats (ETC2) are
expected to be decoded by the driver into a supported format.
