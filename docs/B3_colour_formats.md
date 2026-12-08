# Colour Attachment Formats: RAW Words and Shader Blending

Status: implemented and tested in simulation, September 2026, on branch
`feat/vulkan-conformance-gaps`, in every build with blending
(`BorgConfig.hasBlend`, Wafer included).

Vulkan 1.0 requires some thirty colour attachment formats: 8, 16 and 32-bit
UNORM, SINT, UINT and SFLOAT channels, sRGB, 10-bit, up to 128 bits per
pixel. It also requires blending on the UNORM, sRGB and 16-bit float ones.
The fixed-function colour path (`BorgBlend`, the UNORM8 tile, three flush
formats) covers R5G6B5, R8G8B8A8 and B8G8R8A8 UNORM. Everything else is
the **RAW** path. The attachment holds raw bytes the fragment shader packs,
and the shader blends, masks and converts, reading the destination with
`TLD`. No per-format hardware was needed, which is how tile GPUs with
programmable blending do it.

## Formats

`FLUSH_FORMAT` (attachment 0) and `ATT_FORMAT` (attachments 1-3, 3 bits each
at [2:0], [5:3], [8:6]) take:

| Code | Format    | Bytes/pixel | Tile bytes | Written from | Blended by |
|------|-----------|-------------|------------|--------------|------------|
| 0    | R5G6B5    | 2  | 32  | `out_c0`-`out_c2` (FP) | `BorgBlend` |
| 1    | R8G8B8A8  | 4  | 64  | `out_c0`-`out_c3` | `BorgBlend` |
| 2    | B8G8R8A8  | 4  | 64  | `out_c0`-`out_c3` | `BorgBlend` |
| 3    | RAW32     | 4  | 64  | `out_c0`, raw | the shader |
| 4    | RAW16     | 2 (bytes 0-1 of `out_c0`) | 32 | `out_c0` | the shader |
| 5    | RAW8      | 1 (byte 0 of `out_c0`)    | 16 | `out_c0` | the shader |
| 6    | RAW64     | 8 (`out_c0`, then `out_c1`) | 128 | `out_c0`, `out_c1` | the shader |
| 7    | RAW128    | 16, in two passes    | 256 | `out_c0`, `out_c1` per slice | the shader |

Byte 0 is at the lowest address, and a tile is 4x4 pixels in row-major order,
the texture unit's tiled layout. So an attachment can be sampled with
`TEX` under the Vulkan format of its bytes and no copy.

## How a RAW word lives in the tile

The tile's colour is UNORM8 R, G, B plus the UNORM8 alpha plane: 32 bits per
sample. A RAW word rides it exactly: byte k in channel k, byte 3 in alpha.
`dequantize8` and `quantize8` round-trip every byte. RAW64's second word
lives in the **extension plane**. On a multi-pass MSAA build (Wafer) that
plane is the resolve accumulator, which a RAW attachment never uses, so it
costs a mux and no storage. Elsewhere it is one 16 x 32 plane per sample. It
is written and cleared only while the attachment is RAW64 or RAW128, so a
UNORM attachment's accumulator survives the clear between MSAA passes.

## The shader side

- **Output.** The shader writes its colour to the CSRs `out_c0`..`out_c3`
  (R, G, B, A, or raw words). For a RAW attachment the dispatcher stores
  `out_c0` (and `out_c1`) as they are: no conversion, no blending, no colour
  write mask.
- **`TLD rd, k`** (custom-1, `k` in its `fine` bit) returns word `k` of this
  lane's destination, the attachment's current value at the pixel. The
  dispatcher reads it for each lane before the fragment shader starts, and
  only for a RAW attachment. Quads of one triangle cover distinct pixels, and
  the next triangle starts only once this one is written, so the word cannot
  go stale. `ZTEST` writes only depth and stencil.
- **The CSR `attachment`** holds attachment + 4 x slice: a RAW128 attachment
  renders twice, slice 0 writing bytes 0-7 and slice 1 bytes 8-15.

The compiler therefore does per format:

- R8_UNORM/UINT/SINT: RAW8; Pack: round(v*255) or the integer, masked; Blend: UNORM: shader blend on
  the unpacked value
- R8G8_*, R16_UINT/SINT/SFLOAT, A1R5G5B5: RAW16; Pack: shifts and ORs; F16 by bit arithmetic; Blend:
  UNORM and R16_SFLOAT: shader blend
- R8G8B8A8/A8B8G8R8 UINT/SINT: RAW32; Pack: bytes; Blend: none (integer)
- R8G8B8A8/B8G8R8A8/A8B8G8R8 SRGB: RGBA8/BGRA8 + sRGB bit; Pack: none: the loader decodes, the
  flusher encodes (`SrgbCodec`); an 8-bit tile keeps the sRGB bytes; Blend: shader blend on the
  linear colour, `TLD` reads it as FP16 halves; resolve in linear
- A2B10G10R10_UNORM/UINT: RAW32; Pack: 10/10/10/2 bits; Blend: UNORM: shader blend
- R16G16_*, R32_*: RAW32; Pack: halves / the word; Blend: R16G16_SFLOAT, R32_SFLOAT: shader blend
- R16G16B16A16_*, R32G32_*: RAW64; Pack: two words; Blend: R16G16B16A16_SFLOAT: shader blend (both
  words resident: DST_ALPHA works)
- R32G32B32A32_*: RAW128; Pack: words 0-1, then 2-3 by slice; Blend: R32G32B32A32_SFLOAT: shader
  blend per slice, `TLD` reading the slice's own two words; R and G cannot read the destination
  alpha (slice 1), so DST_ALPHA factors are wrong there and the format has no BLEND feature

R8_SRGB and R8G8_SRGB are not colour attachments (optional in Vulkan); only RGBA8 and BGRA8 have the
tile path's sRGB conversion.

A masked channel keeps its `TLD` value. Integer formats neither blend nor
convert: Vulkan writes their value as is.

## Clears, loads, MSAA

- **Clear value**, word 0: the ordinary clear registers, byte k as channel k:
  R/G/B as the FP16 `k/255` (exact), and A in `PLANE_CLEAR.alpha` or
  `ATT_CLEAR_BAk[7:0]`. Word 1 (RAW64, and slice 0 of RAW128):
  `ATT_CLEAR_EXTk`. Words 2 and 3 (RAW128 slice 1): `ATT_CLEAR_W2_k`,
  `ATT_CLEAR_W3_k`, raw.
- **loadOp LOAD** reads the bytes back (`BorgTileLoader`). Bytes a narrow
  format lacks read as 0.
- **4x MSAA**: RAW words are not averaged in the tile, so a 4x RAW attachment
  is stored per sample (`ATTACH_MS`). The flusher resolves on store: with
  `ATT_RESOLVEk` set it writes attachment k's tile once more, resolved, at that
  address, its bytes averaged as UNORM8 (the UNORM8 formats, R8 and R8G8 UNORM),
  with bit 0 of the address sample 0 (integer formats), with bit 1 the word's
  10:10:10:2 fields averaged (A2B10G10R10 and A2R10G10B10 UNORM). `ATTACH_MS` bit 1
  leaves out the per-sample colour (storeOp DONT_CARE). Other RAW formats are
  resolved by the driver, which Vulkan allows: a resolve is its own operation. With
  `SAMPLE_MASK_CFG` bit 6 (one sample) there is nothing to resolve. On a
  multi-pass build `TLD` returns the pass's own sample, which is exact. A
  resident-sample build returns sample 0, which is approximate at edges:
  another reason Wafer renders MSAA in passes.
- **Passes.** One per attachment, two per RAW128 attachment, up to 8. Depth
  and stencil are stored in the last pass; the occlusion count is taken in
  the first. Each attachment has its own format (`ATT_FORMAT`), clear value
  (`ATT_CLEAR_*k`), load bit (`ATT_CFG`) and resolve (`ATT_RESOLVEk`): the
  fragment shader packs every target in its format and the CSR `attachment`
  picks the pass's. With several targets RGBA8 and BGRA8 UNORM render as
  RAW32, blended in the shader, as the passes share one `BLEND_CFG`.

## 128-bit texels

A 16-byte texel in the tiled layout is stored as two 8-byte halves: a tile's
first 128 bytes hold bytes 0-7 of its 16 texels, and the next 128 bytes hold
bytes 8-15. This is what a RAW128 attachment's two slices write, and
`BorgSampler` fetches word k from `+128*(k >> 1) + 4*(k & 1)` (B2). The
linear layout is unchanged.

## Tests

- RAW32/16/8/64/128: store, clear per word and slice, load, `TLD`, rewrite; single-sample; resident
  and Wafer multi-pass: `BorgDrawQuadTests.raw_colour_formats_and_tld`
- R32_SFLOAT additive blending in FP32; R32G32_SFLOAT blending that needs both words of the pixel:
  same
- 4x RAW64 stored per sample, each sample's own coverage: same
- The 16-byte split tiled layout, every 128-bit format: `BorgSamplerTests.every_format_decodes`

## Found on the way

The dispatcher's `phase` output was 3 bits wide. The four `TLD` prefetch
states pushed the enum to 11 states, and state 8 truncated to 0, which reads
as idle. A tile then flushed under a quad still in flight, losing the first
tile's last quad whenever the shader was long enough (17+ words). The
dispatcher now exports `idle` explicitly, and a `require` ties the port
width to the enum.
