# Vulkan 1.0 conformance status (2026-10-22)

What borgvk and Borg pass in the Khronos CTS today, what fails, and what the numbers do not say.
This is **not** a Khronos conformance submission.

## Scope

- CTS `vulkan-cts-1.4.6.2`, mustpass list 1.0.2.6. 96,109 of the 233,795 listed names exist in
  1.4.6.2.
- Tier 1 (below). Device under test: borgvk (Mesa) on the **direct simulator**, which runs the Borg
  RTL through arcilator. No CPU, firmware or serial path; the Linux/DRM path on the board is not run
  through the CTS.
- Minimal Vulkan 1.0: optional extensions are not offered, so cases that need one report
  `NotSupported`.
- Results are reported as the CTS gives them. `NotSupported` is not a pass: it means the feature is
  absent.

## Test tiers

Results are labelled with the tier they were measured on; a number from one tier says nothing about
another.

- Tier 1 — Setup: Host: `deqp-vk`, borgvk and the DRM shim on x86, Borg RTL in `direct_sim`
  (arcilator); Proves: Vulkan driver and Borg hardware design, full CTS; Does not prove: The kernel
  driver, Hutt, the board's memory; Status: **All results in this document**
- Tier 2 — Setup: **Removed 2026-11-17** (Linux on the Nexys Video replaces it). QEMU rv64: Linux
  with the Rust DRM driver, borgvk built for rv64, QEMU's CPU instead of Hutt (`info` only so far);
  Proves: The shipped kernel driver (GEM, whitelist, mmap); Does not prove: Hutt timing, FPGA
  specifics; Status: Driver tests in QEMU exist for the whitelist; the GEM allocator (`GEM_CREATE`,
  `GEM_MMAP`) is implemented since 2026-10-08 (`../B5_gpu_memory.md`). Running the CTS through the
  real driver needs a QEMU-to-`direct_sim` bridge, not planned
- Tier 3 — Setup: ULX3S: Hutt, Linux, Rust DRM driver, borgvk, Borg; Proves: The whole stack on real
  hardware; Does not prove: Most CTS groups: `deqp-vk` is about 100 MB, the board has 13.7 MB free;
  Status: `vkcube` renders (`../evidence/`); a short list of small test programs is planned, not a
  CTS run

Order of work: tier 1 for all groups, the GEM allocator with its QEMU tests and shim parity
alongside the `memory.*` items, then tier 3 as a smoke subset.

## Results per tier, all groups

Tier 1 only (host `deqp-vk` + borgvk + DRM shim + `direct_sim`), CTS 1.4.6.2, as of 2026-10-10.
Every row is a run of that group alone with its own command; no mustpass filter unless stated. The
earlier all-groups table (6.6% Pass) was measured in a broken environment and is withdrawn. Groups
not listed have **not been rerun**; that is not a result.

- api (mustpass 1.0.2.6): Cases 278,342, T1 Pass 64,866, T1 NotSupp 213,472, T1 Fail 0; 4
  QualityWarning
- info: Cases 21, T1 Pass 18, T1 NotSupp 3, T1 Fail 0
- memory.allocation: Cases 202, T1 Pass 202, T1 NotSupp 0, T1 Fail 0
- memory.mapping: Cases 4,466, T1 Pass 811, T1 NotSupp 3,655, T1 Fail 0
- pipeline.monolithic.sampler.view_type (1d, 2d): Cases 21,286, T1 Pass 3,170, T1 NotSupp 18,116, T1
  Fail 0; after the stencil/alpha fix, whole subgroup
- pipeline.monolithic.sampler (unnormalized 1d/2d, separate_stencil_usage, exact_sampling,
  max_sampler_lod_bias): Cases 6,465, T1 Pass 1,155, T1 NotSupp 5,310, T1 Fail 0; the 268 earlier
  failures rerun: all Pass
- pipeline.monolithic.sampler.border_swizzle: Cases 105,600, T1 Pass 14,370, T1 NotSupp 91,230, T1
  Fail 0; all 88 formats, run in batches between fixes, not in one run
- pipeline.monolithic.sampler (array, 3D, cube sample): Cases 240, T1 Pass 215, T1 NotSupp 25, T1
  Fail 0; sample, not the whole group
- pipeline.monolithic.sampler, regression set (rerun 2026-10-10): Cases 27,033, T1 Pass 4,003, T1
  NotSupp 23,030, T1 Fail 0; view_type 1d, 2d (normalized and unnormalized) and
  separate_stencil_usage in one run, after all later changes
- pipeline.monolithic.depth: Cases 8,521, T1 Pass 2,699, T1 NotSupp 5,822, T1 Fail 0; whole
  subgroup, one run; lines are drawn as quads
- pipeline.monolithic, tree order excluding sampler and depth (first 121,750 of 274,810): Cases
  121,750, T1 Pass 10,305, T1 NotSupp 111,171, T1 Fail 270 deferred; overnight 2026-10-11; open:
  RGBA16F blend (100), image cube npot (83+), descriptor_limits (30),
  dynamic_offset.combined_descriptors (18), framebuffer_attachment (34), empty_fs (5); sampler,
  depth and all 10,305 passes rerun at the end: no regression

Sampler NotSupported cases are mostly `VK_EXT_border_color_swizzle`, `customBorderColors`,
compute-queue variants, `VK_KHR_maintenance5` and formats the texture unit lacks (a8, a1b5g5r5,
scaled, 10-bit SNORM/SINT, ASTC, ETC2). Combined depth/stencil formats have 25 applicable
`border_swizzle` cases each (185 for plain depth): a swizzle to one or alpha on them needs
`depthStencilSwizzleOneSupport` from `VK_KHR_maintenance5`. Not yet run in the sampler group: 3d,
2d_array, 1d_array, cube, cube_array (only the sample above). Not yet rerun: pipeline (other than
the rows above), glsl, image, texture, synchronization, ssbo, ubo, spirv_assembly, query_pool,
rasterization, the rest.

### Samples of the groups that are mostly optional features

Not full runs: up to 300 random cases per group (two batches of 150, fixed seed), 2026-10-10, same
setup as above. A sample with no Pass does not prove the whole group is NotSupported. NotPresent:
the case is in the CTS case list but the test binary does not create it on this device. Cases = the
size of the group in that list.

| Group | Cases | Sampled | Pass | NotSupp | NotPresent | Fail |
|---|---:|---:|---:|---:|---:|---:|
| pipeline.shader_object_unlinked_spirv | 381,002 | 300 | 0 | 299 | 1 | 0 |
| shader_object | 242,412 | 300 | 0 | 300 | 0 | 0 |
| transform_feedback | 133,704 | 300 | 0 | 300 | 0 | 0 |
| pipeline.fast_linked_library | 131,667 | 300 | 0 | 294 | 6 | 0 |
| pipeline.pipeline_library | 119,750 | 300 | 0 | 300 | 0 | 0 |
| fragment_shading_rate | 110,443 | 300 | 0 | 300 | 0 | 0 |
| robustness | 96,963 | 300 | 2 | 298 | 0 | 0 |
| synchronization2 | 81,618 | 300 | 0 | 300 | 0 | 0 |
| ycbcr | 65,477 | 300 | 0 | 300 | 0 | 0 |
| cooperative_vector | 53,562 | 300 | 0 | 300 | 0 | 0 |
| subgroups | 48,705 | 300 | 0 | 300 | 0 | 0 |
| ray_query | 38,894 | 300 | 0 | 300 | 0 | 0 |
| wsi | 35,917 | 300 | 1 | 299 | 0 | 0 |
| mesh_shader | 28,043 | 300 | 0 | 298 | 2 | 0 |
| pipeline.shader_object_unlinked_binary | 24,354 | 300 | 0 | 300 | 0 | 0 |
| pipeline.shader_object_linked_spirv | 24,354 | 300 | 0 | 300 | 0 | 0 |
| pipeline.shader_object_linked_binary | 24,354 | 300 | 0 | 300 | 0 | 0 |
| fragment_shading_barycentric | 20,991 | 300 | 0 | 300 | 0 | 0 |
| ray_tracing_pipeline | 19,207 | 300 | 0 | 294 | 6 | 0 |
| sparse_resources | 19,150 | 300 | 0 | 295 | 5 | 0 |
| memory_model | 17,300 | 300 | 1 | 299 | 0 | 0 |
| data_graph | 10,176 | 300 | 0 | 300 | 0 | 0 |
| video | 9,309 | 300 | 0 | 298 | 2 | 0 |
| reconvergence | 6,253 | 300 | 0 | 300 | 0 | 0 |
| protected_memory | 6,000 | 300 | 0 | 300 | 0 | 0 |
| dgc | 4,587 | 300 | 0 | 294 | 6 | 0 |
| drm_format_modifiers | 1,572 | 300 | 0 | 300 | 0 | 0 |
| tessellation | 1,103 | 300 | 0 | 300 | 0 | 0 |
| conditional_rendering | 1,030 | 300 | 0 | 300 | 0 | 0 |
| tensor | 844 | 300 | 0 | 300 | 0 | 0 |
| multiview | 694 | 300 | 0 | 300 | 0 | 0 |
| image_processing | 611 | 300 | 0 | 300 | 0 | 0 |
| fragment_shader_interlock | 576 | 300 | 0 | 300 | 0 | 0 |
| geometry | 199 | 199 | 0 | 199 | 0 | 0 |
| descriptor_indexing | 114 | 114 | 0 | 110 | 4 | 0 |
| device_group | 18 | 18 | 0 | 18 | 0 | 0 |
| imageless_framebuffer | 6 | 6 | 0 | 6 | 0 | 0 |
| **Total** | **1,760,959** | **10,237** | **4** | **10,201** | **32** | **0** |

### Samples of the Vulkan 1.0 groups not yet run

Not full runs: 150 random cases per group (300 for the small `pipeline.monolithic` subgroups
together), fixed seed, 2026-10-10, 60 s per case. These groups have real failures; the sample says
where, not how many.

| Group | Cases | Sampled | Pass | NotSupp | NotPresent | Fail | Timeout |
|---|---:|---:|---:|---:|---:|---:|---:|
| binding_model | 146,955 | 150 | 1 | 132 | 0 | 17 | 0 |
| image | 142,447 | 150 | 4 | 143 | 0 | 3 | 0 |
| pipeline.monolithic.image | 122,912 | 150 | 6 | 140 | 0 | 4 | 0 |
| renderpasses | 79,817 | 150 | 0 | 149 | 1 | 0 | 0 |
| spirv_assembly | 68,603 | 150 | 0 | 149 | 0 | 1 | 0 |
| synchronization | 64,871 | 150 | 0 | 150 | 0 | 0 | 0 |
| compute | 60,811 | 150 | 0 | 148 | 0 | 2 | 0 |
| pipeline.monolithic.stencil | 58,496 | 150 | 109 | 41 | 0 | 0 | 0 |
| pipeline.monolithic.sampler (3d, arrays, cube) | 48,684 | 150 | 21 | 129 | 0 | 0 | 0 |
| pipeline.monolithic, the other subgroups | 29,596 | 300 | 0 | 285 | 8 | 7 | 0 |
| draw | 29,392 | 150 | 1 | 149 | 0 | 0 | 0 |
| glsl | 26,801 | 150 | 5 | 80 | 0 | 57 | 8 |
| texture | 25,669 | 150 | 0 | 113 | 0 | 36 | 1 |
| query_pool | 18,270 | 150 | 1 | 143 | 2 | 4 | 0 |
| rasterization | 15,079 | 150 | 1 | 149 | 0 | 0 | 0 |
| pipeline.monolithic.vertex_input | 13,296 | 150 | 0 | 30 | 87 | 33 | 0 |
| ubo | 13,240 | 150 | 2 | 123 | 0 | 25 | 0 |
| pipeline.monolithic.blend | 12,226 | 150 | 6 | 127 | 0 | 17 | 0 |
| ssbo | 12,225 | 150 | 1 | 114 | 0 | 35 | 0 |
| pipeline.monolithic.multisample | 10,576 | 150 | 1 | 149 | 0 | 0 | 0 |
| graphicsfuzz | 757 | 150 | 38 | 12 | 1 | 90 | 9 |
| dynamic_state | 671 | 150 | 13 | 135 | 0 | 2 | 0 |
| clipping | 308 | 150 | 10 | 140 | 0 | 0 | 0 |
| fragment_operations | 151 | 150 | 3 | 105 | 0 | 42 | 0 |
| depth | 8 | 8 | 0 | 8 | 0 | 0 | 0 |
| **Total** | **1,029,569** | **3,908** | **255** | **3,161** | **99** | **375** | **18** |

T1 = tier 1, T2 = tier 2 (QEMU + DRM driver), T3 = tier 3 (ULX3S); see above.

Tier 2 has run the driver's own tests in QEMU (whitelist), and tier 3 renders `vkcube`; neither is a
CTS case.

Four `api` cases report `QualityWarning` (`object_management`).

What the failures are:
- **pipeline (23,142) and glsl (10,704):** "Image mismatch". Shader-compiler and fixed-function
  gaps. These are the open pipeline and shader-rendering work.
- **ssbo, ubo, texture, image, spirv_assembly, synchronization:** failure reasons not analysed yet.
- **memory (36):** all in `memory.pipeline_barrier`.
- **api:** 0 Fail in the full group, see the `api` rerun below.

## `dEQP-VK.info.*` (tier 1)

Tier 1. Command: `JOBS=4 DIRECT=1 scripts/cts_par.sh
'dEQP-VK.info.*'`, no mustpass filter, 21 cases, 1 s.

**18 Pass, 3 NotSupported, 0 Fail.** The three NotSupported cases need an extension that borgvk does
not offer:

| Case | Needs |
|---|---|
| `info.device_memory_budget` | `VK_EXT_memory_budget` |
| `info.physical_device_groups` | `VK_KHR_device_group_creation` |
| `info.device_group_peer_memory_features` | `VK_KHR_device_group_creation` |

The scope is `dEQP-VK.info.*` only. The `api.info` group belongs to `api`.

## `dEQP-VK.info.*` on tier 2 (QEMU, Rust DRM driver)

`dEQP-VK.info.*`: **18 Pass, 3 NotSupported, 0 Fail**, the same cases as tier 1 (same three missing
extensions). Run with `software/linux/tests/qemu-cts.sh` (3 s). What ran: riscv64 `deqp-vk` and
borgvk (glibc, cross-built) in an initrd, on QEMU `virt` with Linux 7.2.9 and the Rust Borg DRM
driver; borgvk logs "found borg DRM device".

- The Borg registers and memory are mapped at addresses with nothing behind them, so any access
  faults. `info` ran without a fault, so these 21 cases never touch the GPU. `borg_drm_test` on the
  same setup passes its info call and panics at its first register write (store access fault), as
  intended.
- The CPU is QEMU's, not Hutt. The kernel is the board's config plus `CONFIG_FPU=y`
  (`configs/borg_rv64_rust_fpu.frag`): the userspace is glibc hard-float, and the board kernel has
  no FPU.
- A sample of 200 `api` cases (random, fixed seed) with the GEM allocator: 150 NotSupported and 50
  Pass, every case equal to its tier-1 result (`software/linux/tests/qemu-cts-run.sh`, 10 s on 4
  guests). Without GEM, borgvk's allocation ioctls collided with the driver's register ioctls and 58
  of the 200 failed with `OUT_OF_HOST_MEMORY`. The full `api` group has not been run on tier 2.
- Queries only. Cases that render need the real Borg behind the register block (a
  QEMU-to-`direct_sim` bridge, not built).
- The riscv64 Rust `std` and cross file for the Mesa build are in the scratchpad, not the repo yet.

## All of `dEQP-VK.pipeline.*`

The eight subgroups of `dEQP-VK.pipeline` (CTS 1.4.6.2, extension variants included, 1,162,094
cases) fall into two halves of about the same size:

- creation modes — Subgroups: `fast_linked_library`, `shader_object_linked_binary`,
  `shader_object_linked_spirv`, `shader_object_unlinked_binary`, `shader_object_unlinked_spirv`,
  `no-queues`; Cases: 581,367
- state coverage — Subgroups: `monolithic`, `pipeline_library`; Cases: 580,727

**Creation modes on tier 1 (2026-10-13):** `fast_linked_library` in full
(`CASELIST=<its 128,113 cases> JOBS=12 DIRECT=1 scripts/cts_par.sh`, 82 s): **128,113 NotSupported,
0 Pass, 0 Fail.** Every case needs `VK_EXT_graphics_pipeline_library`, which borgvk does not offer
(`vkPipelineConstructionUtil.cpp:212`). All other creation-mode subgroups in full, same day,
`JOBS=12 DIRECT=1`: `shader_object_linked_binary` 24,350 cases (9 s), `shader_object_linked_spirv`
24,350 (10 s), `shader_object_unlinked_binary` 24,350 (10 s), `shader_object_unlinked_spirv` 380,168
(434 s), `no-queues` 36 (1 s): **all NotSupported, 0 Pass, 0 Fail.** The shader-object cases need
`VK_EXT_shader_object` (`vkPipelineConstructionUtil.cpp:207`). So the creation modes are complete on
tier 1: **581,367 NotSupported, 0 Fail.**

**Creation modes on tier 2 (2026-10-13):** a random 5,000-case sample (fixed seed) of the 581,367
cases, `qemu-cts-run.sh` on 12 guests, 30 s: **5,000 NotSupported, 0 Fail**, no guest crash. Not run
in full (about 50 minutes estimated); the cases stop at the missing-extension check, so the result
matches tier 1.

**State coverage on tier 1:** not run in full. What ran, all in `pipeline.monolithic`:

- 14 subgroups for creation, layouts and cache (8,037 cases, 170 s, 2026-10-13): **589 Pass, 7,276
  NotSupported, 172 Fail.**

  - `cache`: Pass 261, NotSupp 513, Fail 0
  - `bind_point`: Pass 48, NotSupp 1,248, Fail 0
  - `dynamic_offset`: Pass 204, NotSupp 192, Fail 12 (`combined_descriptors`)
  - `descriptor_limits`: Pass 72, NotSupp 310, Fail 14 (`compute_shader` `samplers`)
  - `push_constant`: Pass 26, NotSupp 39, Fail 0
  - `interface_matching`: Pass 123, NotSupp 1,466, Fail 0
  - `spec_constant`: Pass 1, NotSupp 1,412, Fail 0
  - `bind_buffers_2`, `creation_cache_control`, `executable_properties`, `no_position`,
    `pipeline_binary`, `push_descriptor`, `shader_module_identifier`: Pass 0, NotSupp 2,096, Fail 0

  A rerun the same day gave `interface_matching` 106 and `push_constant` 22: a few cases depend on
  load.
- `framebuffer_attachment` (50 cases, 2026-10-15): 48 Pass, 2 NotSupported, 0 Fail (was 14 Pass, 34
  Fail). The pass takes the render area as its size, so attachments may be larger; several
  RGBA8-like colour targets are one pipeline each, drawn in turn (no depth or stencil); a layer of a
  multisampled image renders as its own image.
- The other subgroups of 2026-10-13, one run each (`JOBS=12 DIRECT=1`):

  | Subgroup | Cases | Pass | NotSupp | Fail |
  |---|---:|---:|---:|---:|
  | `blend` | 12,210 | 1,002 | 11,208 | 0 (was 100, see below; rerun with F2H/H2F, 537 s) |
  | `multisample` | 10,576 | 24 | 10,531 | 21 (4x MSAA: `alpha_to_coverage`, `raster_samples`) |
  | `vertex_input` | 10,574 | 4,507 | 6,067 | 0 (was 4,505, see below) |
  | `blend_operation_advanced` | 4,652 | 0 | 4,652 | 0 |
  | `extended_dynamic_state` | 4,027 | 0 | 4,027 | 0 |
  | `multisample_with_fragment_shading_rate` | 3,572 | 2 | 3,570 | 0 |
  | `attachment_feedback_loop_layout` | 2,383 | 2 | 2,381 | 0 |
  | `depth_range_unrestricted` | 2,028 | 0 | 2,028 | 0 |
  | `render_to_image` | 1,325 | 414 | 850 | 43, 18 Timeout (`huge` targets, see below) |
  | 30 small subgroups | 2,706 | 147 | 2,531 | 12, 16 Timeout |

  Not run yet: `image` (122,912) and `pipeline_library` (118,915).
- **Blend, depth/stencil and multisample in one run (2026-10-22):** `blend`,
  `blend_operation_advanced`, `depth`, `depth_range_unrestricted`, `stencil`, `multisample` and
  `multisample_interpolation`, 96,730 cases, 10 workers, 157 min: **37,160 Pass, 59,563
  NotSupported, 6 NotPresent, 1 Fail.** Raw results:
  `vk1.0-pipeline-state-direct-sim-results.txt.gz`.

  | Subgroup | Cases | Pass | NotSupp | Fail |
  |---|---:|---:|---:|---:|
  | `stencil` | 58,496 | 33,419 | 25,077 | 0 |
  | `blend` | 12,210 | 1,002 | 11,208 | 0 |
  | `multisample` | 10,576 | 43 | 10,531 | 0 (2 NotPresent) |
  | `depth` | 8,521 | 2,695 | 5,822 | 0 (4 NotPresent) |
  | `blend_operation_advanced` | 4,652 | 0 | 4,652 | 0 |
  | `depth_range_unrestricted` | 2,028 | 0 | 2,028 | 0 |
  | `multisample_interpolation` | 247 | 1 | 245 | 1 |

  The Fail is `centroid_qualifier_inside_primitive.137_191_1.samples_4`: since exact interpolation
  the compiler's centroid barycentrics take a bare reciprocal, so 1 - l1 - l2 dips below 0 inside
  the triangle. NotPresent: the four `depth.depth_only.*add_view_index` cases,
  `multisample.3d.64x64x8_1.r8g8b8a8_unorm.samples_4` and `multisample.sample_rate_a2c.static_a2c`,
  which deqp-vk does not create on this device.
- **`vertex_input` (2026-10-14):** the CTS vertex shaders overflowed the six window words of a
  vertex shader (one TEX control word per attribute location, plus float tolerances), used `b2i32`
  and `ineg`, were longer than the vertex slot (128 words; it silently refused them) and wrote
  `gl_Position` in nested branches, of which the last store won. Now: a vertex shader's constants
  beyond the window come from a pool in vertex attribute slot 42, the two operations exist, the
  vertex slot takes 510 words, and a vertex shader's branches flatten to selects (after the vertex,
  instance and base instance ids are loaded once). Two compiler gaps then explained most of the
  rest: `load_instance_id` and `load_base_instance` were never selected (an undefined register), and
  integer constants in `iadd`, `imul`, `isub` and `ishl` of a fetching vertex shader were treated as
  address math and left undefined (every `ivec`/`uvec` case). Now 4,169 Pass. Then scaled, sRGB and
  packed vertex formats the fetch unit has no code for are expanded to RGBA32F by the driver on
  upload, and vertex shaders may have 1020 instructions (the 0xC1 packet carries 4,096 bytes; with
  eight or more attribute locations a shader had up to 600, and the draw was silently dropped above
  510). Last: integer formats of the same kind (`a2r10g10b10_uint`) expand to 32-bit integers,
  `b10g11r11_ufloat` expands to float, `umin` and its relatives get their constants, and sRGB
  attributes are read as UNORM (what the CTS single-attribute cases expect; the non-strict
  `srgb_vertex_formats` cases accept it with a QualityWarning, the strict ones need
  `VK_KHR_maintenance10`). Result: 4,492 Pass, 15 QualityWarning, 6,067 NotSupported
  (`shaderFloat16`/`shaderFloat64` and similar features we do not report), 0 Fail. Tier 2 (QEMU,
  real RTL, 400-case sample): 152 Pass, 1 QualityWarning, 247 NotSupported, 0 Fail. The compiler
  corpus after these fixes: 172 blobs identical, 1 different and 35 missing, the same as before them
  (the 35 are the caught compile panics, refused cleanly before).
- **`render_to_image` (2026-10-14):** a draw into a view with a base mip level or base array layer
  above 0 wrote to level 0, layer 0 (the 1d/2d array, cube and mipmap cases: 341 of the 385 fails);
  the view now renders as an image of its own (one level, one layer). The 10-10-10-2 UINT colour
  formats were not served; they are now packed with each field clamped (50 cases). The 414 Pass are
  the 73 of the full run plus the reruns of the 384 failures after the two fixes (291) and of the 50
  `a2b10g10r10_uint` cases (50), not one full run. What is left: the 43 `huge` cases with a depth or
  stencil attachment (4096 pixels in a dimension, more than the Z buffer's 1024 x 1024 pixels;
  letting the draw through only made them time out) and 18 timeouts of the 4096-wide colour cases.
- **`descriptor_limits` (2026-10-14):** a fragment shader's `vec4` uniform buffer load took its
  address step (the constant 1) from register r17, which draw mode never stages, so words 1 to 3
  came from a wrong address (10 `uniform_buffers_N` cases). The step is now a constant-window word.
  A storage image a fragment shader only reads is lowered to a texel fetch (2 `storage_images`
  cases). The 16 left are compute shaders: `samplers_N` (14, the compute compiler has no texture
  sampling: "value has no producer") and `storage_images_3/4`. The compiler corpus afterwards: 162
  blobs identical, 11 different (10 more than before this fix; the statuses are the same, Fail 40 to
  39), 35 missing.
- **`image_view` (2026-10-14):** full run, 27,708 cases: 6,660 Pass, 20,934 NotSupported, 114 Fail.
  All 114 were `bc5_unorm_block` / `bc5_snorm_block`: the sampler had no block-compressed path, so
  those views drew nothing. A draw that samples a BC image now decodes it to RGBA32F first; the 114
  pass, so the group has 6,774 Pass and 0 Fail.
- **`push_constant` (2026-10-14):** 5 → 26 Pass. A draw with a bound buffer set the LOAD base to
  that buffer's heap copy, so a shader that loaded push constants read the buffer; a draw whose
  shaders only load push constants now keeps the pushed words as the base. A push load at a dynamic
  offset was dropped; it is now a shifted word index (vertex). `mod()` (`fmod`) is lowered, and the
  float-to-int truncation is built exact: `nir_opt_algebraic` turned `i2f(f2i(x))` back into
  `ftrunc` for ever, so any `floor` or `mod` in a fragment shader hung the compiler. Compute push
  constants derive each vec4 from its first word (the shader was refused for too many constants). A
  fragment output stored inside a divergent `if` now goes through a temporary
  (`dynamic_index_frag`), and the draw packet says which stage loads push constants only, so a
  vertex UBO and fragment push constants coexist (`count_2_shaders_vert_frag`). Storage images of
  `rgba8ui`/`rgba8i` pack four bytes into the texel word (compute `overwrite` and 2
  `descriptor_limits` cases). `overwrite` in the graphics pipeline (26 Pass): a draw without
  attachments takes the render area as its size, the fragment store goes through the image window,
  and a fragment shader that also loads a buffer reads its push words from slot 33 of the heap
  region (a batch ends when the push words change).
- **`interface_matching` (2026-10-15):** 12 → 123 Pass, 0 Fail. A fragment value used for several
  channels (`vec4(x)`) kept one channel: the forced output registers took one channel per value; the
  others are now copies. A varying's `component` offset was ignored (28
  `shader_layout_component_matching` cases). A constant vertex output is copied with an integer add
  (a float move changes NaN and denormal bit patterns of integer constants), and flat float inputs
  read the provoking vertex's bits. A struct output copied through a temporary crashed
  `nir_lower_var_copies` and ended the run.
- **`blend` on R16G16B16A16_SFLOAT:** all 100 cases failed because the blend shader has more than
  255 instructions and the blob's one-byte count wrapped, so the draw was dropped. The count now has
  more bits (header byte 5, bits 7:1). Shortening the integer decode and pack got 99 of 100 through;
  the last ran out of registers. The new instructions `F2H` and `H2F` (funct7 0x54, 0x56; the
  `Fp16Fp32` functions of the RTL) make a conversion one instruction per channel: a blend shader is
  37 instructions and 2 window constants instead of 180-280 and 11, and all 100 pass. Half-float
  values below 2^-14 flush to zero in the destination and in the output. Cost on the ULX3S SoC
  (yosys, before and after): +559 LUT4 (47,990 to 48,549), -3 carry cells, +2 flip-flops, about 0.7
  points of the device. Not measured on the wafer.space flow.
- The older rows in the tables above (sampler, depth, the first 121,750 cases in tree order) and the
  150-case samples.

## Mustpass `vk-default`, fraction 0 of 16 (tier 1, 2026-10-22)

The CTS 1.4.6.2 mustpass in the form a submission runs it: `vk-default.txt`, split into 16 fractions
with `--deqp-fraction=0,16` and the 21 mandatory cases, images and shader sources not logged. It
covers every Vulkan version and extension, so most cases need features borgvk does not offer.
`FRACTION=0,16 JOBS=16 DIRECT=1 scripts/cts_par.sh fraction0of16`, 10 workers, 7 h 28 min.

**200,198 cases: 12,838 Pass, 2 QualityWarning, 186,255 NotSupported, 885 Fail, 178 Timeout, 40
NotPresent.** Raw results: `vk-default-fraction0of16-direct-sim-results.txt.gz`. Fractions 1 to 15
are not run.

| Fail | Cases |
|---|---:|
| `binding_model.shader_access` | 281 |
| `texture.filtering` | 136 |
| `glsl.texture_functions` | 96 |
| `glsl.indexing` | 71 |
| `binding_model.descriptor_copy` | 53 |
| `synchronization.op` | 36 |
| `texture.shadow` | 34 |
| `renderpasses.renderpass1` | 32 |
| `glsl.builtin` | 24 |
| `compute.pipeline` | 21 |
| `ubo` arrays and structs | 47 |
| 12 other groups | 54 |

The 178 Timeouts are mostly long shaders (`glsl.operator` 62, `glsl.matrix` 61, `glsl.indexing` 19,
`glsl.loops` 15). 89 chunks of 50 hit the 900 s chunk limit; the 2,884 cases without a result (from
those and crashed chunks) were run one by one with 120 s each, and the cases that ran out of it are
the Timeouts. NotPresent: 36 `renderpasses.renderpass1` and 4 `pipeline.monolithic` cases.

## The compiler corpora on ISA v2 (tier 1, 2026-10-25)

Both corpora on `feat/isa-v2-step1` (B8 steps 1-12, 15 and 7c), recorded as the new references:

| Corpus | Cases | Pass | Fail | Other |
|---|---|---|---|---|
| Graphics (`check.sh`) | 2,293 | 729 | 5 | 6 Timeout, 1,553 NotSupported |
| Compute (`SET=compute check.sh`) | 3,990 | 3,819 | 168 | 3 Timeout |

Graphics gained 5 and lost 4, compute gained 109 and lost 1, all of them Timeouts that pass when run
alone. These cases were always slow (`max.highp_int_vertex` takes 402 s on main, 448 M cycles) and
pass in chunks only; on ISA v2 it takes 548 s (540 M cycles, +20%, and the larger RTL simulates 11%
slower), so their chunks now hit the 900 s limit, more often under load. The 4
`precision_fconvert.f32_to_u32` cases (f2u went through the signed `FCVT.W.S` since the Zfinx
switch) pass with `FCVT.WU.S`.

## `binding_model` in full (tier 1 on GitHub Actions, 2026-10-22)

All of `dEQP-VK.binding_model` after the descriptor fixes (Borg `c40ada50`, mesa `d7061c6f`), run as
16 shards on GitHub-hosted runners from a pack built here (`scripts/cts_pack.sh`,
`.github/workflows/cts-pack.yaml`), about 3 h. Every case that also ran locally (69,325, an earlier
partial run of the same build) has the same result, except 16 local Passes that timed out on the
slower runners.

**146,888 cases: 6,611 Pass, 139,612 NotSupported, 620 Fail, 45 Timeout.**
Raw results: `vk1.0-binding-model-direct-sim-results.txt.gz`.

- `shader_access`, compute: samplers and combined image samplers (188), storage images (126, 84 of
  them refused at pipeline creation), texel buffers (48): Cases 362
- `shader_access`, graphics: uniform buffers, plain and dynamic, in the vertex stage (72) and the
  fragment stage (12): Cases 84
- `shader_access`, graphics: samplers, Timeout: Cases 43
- `descriptorset_random.sets4`, `ubolimitlow`: Cases 158
- `descriptor_copy.compute` (lane 0 right, lanes 1 to 3 wrong): Cases 16
- `descriptor_update.random`, Timeout: Cases 2

## The compiler corpora (tier 1, 2026-10-20)

After loops in graphics shaders, PC-relative branches and the unified instruction selection, both
corpora were rerun and recorded as new references (`scripts/borgc_corpus/`):

| Corpus | Cases | Pass | Fail | Other |
|---|---|---|---|---|
| Graphics (`check.sh`) | 2,293 | 728 | 12 | 1,553 NotSupported |
| Compute (`SET=compute check.sh`) | 3,990 | 3,711 | 258 | 21 Timeout |

The 21 timeouts are `glsl.builtin.precision` vec3/vec4 cases near the 120 s per-case limit; their
code did not change.

## glsl: the compiler corpus (tier 1, 2026-10-17)

`scripts/borgc_corpus/check.sh` (2,293 cases, 901 s): **712 Pass, 1,553 NotSupported, 28 Fail**, 9
more Pass than before and none lost. borgc now spills fragment and vertex values to a scratch slot
when registers run out, fetches vertex inputs again near their uses, loads wide fragment inputs per
component and reserves the varying registers only for shaders that read varyings.
`matrix.inverse.dynamic.highp_mat4_float_vertex` and `mediump_mat4_float_vertex` pass (112 Mcycles
each, 837 s and 924 s). Their vertex shaders are longer than IMEM, so the shader IMEM grew from 72
to 512 words on the ULX3S and in the simulators, with the I-cache line state in a block RAM (Wafer
keeps 64 words and flops); that cut the case from 144 to 112 Mcycles. Cost on the ULX3S SoC (yosys):
-1,499 LUT4, -580 flip-flops, -40 DPR16X4, +2 DP16KD.

## memory.allocation (tier 1)

Rerun 2026-10-08 with the library present: `OUT=... JOBS=12 DIRECT=1 scripts/cts_par.sh
'dEQP-VK.memory.allocation.*'`, no mustpass filter. **202 Pass, 0 NotSupported, 0 Fail** (1 s). Raw
results: `vk1.0-memory-allocation-direct-sim-results.txt.gz`.

On the host the memory comes from the DRM shim (`libborg_drm_shim.so`, GEM backed by anonymous
memory) and has no size limit, so these cases never see an out-of-memory result. The Rust render
node now has GEM (system RAM, 1 GiB cap per buffer, `../B5_gpu_memory.md`), exercised on tier 2 by
`borg_drm_test` and the `api` run, but `memory.allocation` on tier 2 (2026-10-13, `qemu-cts-run.sh`,
4 guests, 22 s): **202 Pass**, same as tier 1. The board's heap limit is not implemented.

## memory.mapping (tier 1)

Rerun 2026-10-08 with the library present: `OUT=... JOBS=12 DIRECT=1 scripts/cts_par.sh
'dEQP-VK.memory.mapping.*'`, no mustpass filter, whole group. **811 Pass, 3,655 NotSupported, 0
Fail** of 4,466 (3 s). Raw results: `vk1.0-memory-mapping-direct-sim-results.txt.gz`.

| Subgroup | Pass | NotSupported |
|---|---:|---:|
| `suballocation` | 811 | 811 |
| `dedicated_alloc` | 0 | 2,844 |

`dedicated_alloc` needs `VK_KHR_dedicated_allocation`, which borgvk does not offer. The all-groups
table counts 2,230 cases because it is filtered by the mustpass list. Memory comes from the host
shim, as for `allocation`.

On tier 2 (2026-10-13, `qemu-cts-run.sh`, 4 guests, 42 s): **811 Pass, 3,655 NotSupported, 0 Fail**,
equal to tier 1. `VK_KHR_dedicated_allocation` is optional in Vulkan 1.0, so those cases stay
NotSupported.

## `api` (tier 1): rerun 2026-10-07

Rerun with the tag's command (`MUSTPASS=1.0.2.6 MUSTPASS_GROUPS=1 JOBS=12 DIRECT=1
scripts/cts_par.sh 'dEQP-VK.api.*'`, tier 1): **0 Fail**, 64,866 Pass, 213,472 NotSupported, 4
QualityWarning, the same numbers as the tag `conformance/vk1.0-api-direct-sim`.

After the descriptor-pool fix below the same command still gives 0 Fail, 64,866 Pass. The 13 cases
the strict all-groups baseline listed as failing (4 `smoke`, 3 `command_buffers`, 6 `resolve_image`)
all Pass when run alone with the library present, so the baseline's "13" came from the broken
environment.

An earlier rerun the same day showed 87 failures. That was an environment fault: `direct_sim` could
not load `libstdc++.so.6`, so every case that needs the simulator failed. The "13 failures" in the
all-groups table came from the same kind of run and were not trusted either.

The all-groups table has been withdrawn for that reason; only the `api` row and the `info` run were
repeated with the library present. The all-groups rerun is pending.

## `api` on tier 2 (QEMU, Rust DRM driver, faulting Borg)

The same 278,342 `api` cases as the tier-1 rerun above, run with
`software/linux/tests/qemu-cts-run.sh <list> <out> 16` (16 guests of 2 GB, 15.7 minutes). Tier 1 and
tier 2 side by side:

| Status | Tier 1 | Tier 2 |
|---|---:|---:|
| Pass | 64,866 | 64,778 |
| NotSupported | 213,472 | 213,472 |
| QualityWarning | 4 | 4 |
| Fail | 0 | 87 |
| Crash | 0 | 1 |

- **The 87 Fail** are the cases that need the Borg to execute: `buffer_view.access` texel buffers
  (51), `resolve_image` with 4 samples (29), `smoke` (4) and `command_buffers` (3). They fail
  because the Borg behind the register block is a stub that faults; they are not driver or Borg
  errors. No guest panicked, so none of them reached the register ioctls. They need the real Borg
  behind the node (a QEMU-to-`direct_sim` bridge, not built).
- **The 1 Crash** was `descriptor_pool.repeated_reset_long`: the guest's out-of-memory killer fired
  in `deqp-vk`. borgvk's `vkResetDescriptorPool` did nothing and pools did not track their sets, so
  sets leaked (the case makes 8.4 million allocations; peak 4.4 GB on tier 1). Fixed: pools track
  and free their sets and refuse past `maxSets` (`VK_ERROR_OUT_OF_POOL_MEMORY`); peak is 34 MB and
  the case passes on tier 1 and, rerun alone, on tier 2. The tier-2 group was rerun on 2026-10-13
  (below): 0 Crash. **Rerun 2026-10-13** (current mesa, rv64 driver rebuilt with
  `software/linux/tests/rv64-rust.sh`, same list and command): 60,879 Pass, 217,372 NotSupported, 87
  Fail, 4 QualityWarning, 0 Crash, no guest panics. `descriptor_pool.repeated_reset_long` passes.
  The 87 Fail are the same four groups as above (51 `buffer_view.access`, 29 `resolve_image`, 4
  `smoke`, 3 `command_buffers`). Pass is 3,899 lower than on 2026-10-08 (`copy_and_blit` -3,376,
  `image_clearing` -508) and NotSupported higher by as many. It is not specific to tier 2: a sample
  of 300 of those NotSupported cases is NotSupported on tier 1 too, with `... format not supported`
  or a missing extension as the reason. The format-feature changes of 2026-10-10 (no features for
  10-bit signed packed formats, blending only where Vulkan 1.0 requires it) are the likely cause;
  not verified. The tier-1 `api` group has not been rerun since.

**The 87 on the real Borg (2026-10-13).** `BRIDGE=1 software/linux/tests/qemu-cts-run.sh` runs the
guests on the Borg RTL (`direct_sim --bridge` behind the `qemu-borg` device,
`nix build .#qemu-borg`) with `BORGVK_HW=1`. All 87 cases pass (the three `suballocation` compute
cases need about 30 minutes each, so `BOOT_TIMEOUT=3600`). The rest of the `api` group has not been
run this way.

- **How tier-2 Pass should be read.** The 64,778 Pass are mostly `copy_and_blit` (45,547) and
  `image_clearing` (15,224), which borgvk implements in C on the buffer and image memory
  (`borgvk_memory.c`), with a Borg that faults. They show the driver, GEM and the rv64 build work.
  They say nothing about the Borg RTL, which only tier 1 exercises, and only for the cases that
  reach it.
- Everything else matches tier 1 case for case. This needs the GEM allocator: before it, 58 of a
  200-case sample failed with `OUT_OF_HOST_MEMORY`.

## Known limitations

- Direct simulator only; the Linux/DRM/borgvk stack on the ULX3S is shown with `vkcube`, not the CTS
  (`docs/evidence/`).
- Tiny Borg config on the board: 128 x 128, no blend, stencil or compute.
- Minimal Vulkan 1.0, no optional extensions.
- The CTS binary and the direct simulator are not shipped in the repo; the commands above reproduce
  a run.
