# SPIR-B: Borg Shader Binary Format

SPIR-B is the blob borgc writes for a draw shader when a pipeline is created,
and borgvk's list builder loads: the program words and the one number the
driver needs besides them.

## Byte layout

All multi-byte fields are **little-endian**.

```text
Offset  Size       Field
──────  ─────────  ────────────────────────────
0       2 bytes    num_instructions   (N, uint16_le)
2       1 byte     num_varyings       (V)
3       1 byte     0
4       N × 4      instructions       uint32_le[]
```

**Total size** = `4 + N*4` bytes.

`num_varyings` is the number of varying components a vertex shader writes
with `SOUT` (0 in a fragment shader). It sizes the triangle records, which
take `48 + 3 * V` words.

The instructions are ISA v2 words and end with the `HALT` word (0x00000000);
the list builder writes one more zero word after the code when it copies it
into the render list.

The format had tables for uniform, attribute, output and constant registers
and a constant window until November 2026. ISA v2 reads system values from
CSRs and borgc builds every constant in code, so they were always empty or
unread, and the header shrank to four bytes. borgvk's shader cache key carries
the format's version, so blobs recorded in the old layout are not found.

## Shader transport

The borgvk driver (`mesa/src/borg/vulkan/`) compiles, with `borgc`, the app's real
vertex/fragment shaders at pipeline creation. A draw hands each blob to the list
builder as a command (`list::Cmd::Shader`, the stage and the blob, up to
`BORGVK_SHADER_BLOB_MAX` bytes); the builder (`list.rs`) reads the header
(`blob_instrs`, `blob_varyings`) and copies the code into the render list.

## Example

A fragment shader of 41 words that writes no varyings (168 bytes):

```text
29 00 00 00             Header: 41 instructions, 0 varyings
f3 20 00 cc             Instruction 0: CSRRS r1, root
...                     40 more instructions, the last one HALT
```

## Toolchain

| Tool              | Input      | Output       |
|-------------------|------------|--------------|
| `glslang` or the application | GLSL | SPIR-V |
| borgc (in borgvk, or `borgc-cli`) | SPIR-V | SPIR-B blob |
| borgvk's list builder (`list.rs`) | SPIR-B blob | code in the render list |
| the shader core | render list | runs the code through the instruction cache |
