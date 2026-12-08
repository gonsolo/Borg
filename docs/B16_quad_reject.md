# Quad reject before the core

Status: built on a branch 12-02 (`QuadReject`, in `BorgTileSequencer`; 22 cycles per pair,
overlapping the setup transfer on a miss). It skips 99% of the empty quads: CTS cost set
0.952x cycles, vkcube 256x256 0.970x, 640x480 0.976x; images unchanged; GF180 area +0.204 mm2
(+1.3%), 0.137 of it the FMA.

Not merged (12-02): on vkQuake's frames (board shadow, 160x100) the world pass skips 19,774 of
its 21,851 empty quads but takes only 0.985x the cycles, the post pass 1.021x (the test sits in
front of the enqueue), the frame 0.988x. The world pass is bound by issue and memory, not by
slots spent on empty quads, so the 1.3% of area does not pay. The design stays here as a
measured negative result.

## Why

Every 2x2 quad the iterator produces takes one of the four core slots. There `RAST` evaluates
the edge planes and depths (`RasterUnit`, one operation a cycle, about 38 cycles), five to
nine CSR writes hand the result to the dispatcher, and only then is a quad without a covered lane
dropped (`BorgShaderDispatcher`, sRast). An empty quad costs a slot for about 45 cycles.

Measured: vkcube 256x256, 11,040 quads to the edge test, 57.4% empty (12-01). vkQuake was
estimated at 85-90% empty on 11-18, before the RAST unit; not yet measured.

## Design

A tile is 4x4 pixels, so a triangle-tile pair has four quads, and each pair waits for its setup
transfer (about 150 cycles). The test runs per pair inside that wait:

1. The tile sequencer already reads the setup record as it flows into the uniform page
   (`setupLoadIdx`, `planeA`, `topLeftCache`). It also keeps the three edge planes
   a, b, c (record words 0-8, `BorgSetupRom.Record`) per cached triangle, and latches them for
   the selected one like `covDeltaActive`.
2. One FP32 multiply-add, sequenced, computes for each of the four quads and each edge k the
   plane's value at the quad's most favourable point: the pixel centre that maximises E_k,
   moved out by a margin m in the direction of a_k and b_k. That is 12 values, two operations
   each, about 30 cycles at one operation a cycle.
3. A quad with any value below zero has no inside pixel or sample, and the iterator skips it.
   All other quads go to the core unchanged.

The planes are sign-flipped by the setup ROM so that inside is E_k >= 0 for every facing, and
they are exact for corners behind the eye, so the test needs no special cases.

## Correctness

The skip must never drop a quad the exact test on the core would keep.

- Rounding: the core evaluates E_k in a different order. The margin m = 1/8 pixel adds
  m(|a_k| + |b_k|) to the value, far above the FP32 rounding difference of a sum of three terms
  at framebuffer coordinates up to 8191.
- MSAA: samples lie up to 0.375 pixels from the centre, so with 4x MSAA the favourable point
  moves out by 0.375 + m.
- Fill rule: E_k = 0 is not rejected; the top-left rule stays with the exact test.
- Nothing else changes for a quad that is kept: helpers, ZTEST, occlusion counting and blending
  only ever see quads with a covered lane, and a skipped quad has none.

## Cost and checks

One FP32 FMA (shared, sequenced), a small state machine, 9 x 32 bits per cached triangle plus
the active copy, and a 4-bit mask per pair. Checks: the vkcube golden image, BorgDrawTests, the
CTS rasterization and multisample groups on the direct simulator, the replay corpus, and the
quad counts before and after on vkcube and vkQuake.
