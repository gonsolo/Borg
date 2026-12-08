# Measurement pipeline

Every published number (area, cycles, ablations, cost model, conformance) from one git tag, in
stages that can run, fail and resume one at a time. Each stage writes `$OUT/<stage>/` with a
`versions.txt` (the Borg, mesa, CTS and pipeline commits with their `git status`, the tool
versions and the sha256 of the bitstream, driver and simulator it used), its logs, and a `DONE`
stamp. A rerun skips a stage with `DONE` unless `FORCE=1`.

```
scripts/paper/run.sh [KEY=VALUE...] <stage>...|all
scripts/paper/run.sh TAG=paper-freeze-2 DRY=1 all     # print every stage's commands
```

`TAG` (default `paper-freeze-1`) is a tag in both Borg and mesa (mesa's is the commit Borg's
`mesa` submodule records); `OUT` defaults to `$RUNS/$TAG`, `RUNS` to `out/paper-run` of the Borg
checkout. Tool paths (Vivado, the CTS build and source, vkQuake, vkcube, the liberty files and
SRAM LEFs, the vkQuake capture) are in `config.sh`; the machine's own go in a local shell file,
`PAPER_CONFIG` (default `~/.config/borg-paper.sh`, sourced first), and any of them can be
overridden on the command line. `CTS_BUILD`, `CTS_SRC`, `VKQUAKE`, `QUAKE_CAPTURE`, `IHP_PDK`,
`ASAP7_LIBS` and `ASAP7_SRAM_LEF` have no default. `run.sh` enters the Nix devshell of `DEVSHELL`
(`direnv exec`) when it is not already in one.

## Stages

| stage | measures | needs | time | feeds |
|---|---|---|---|---|
| `setup` | worktrees at TAG, direct_sim, borgvk | | 45 min | every stage |
| `bitstream` | Vivado link bitstream and its reports | setup | 35 min | area table, WNS |
| `board-cts` | conformance run on the board, 16 fractions | bitstream | 12 h | conformance |
| `board-quake` | vkQuake e1m1 at 160x100 on the board | bitstream | 15 min | performance, cost |
| `workloads` | simulator cycles of the common workload set | setup | 1 h | Fig. 2, performance |
| `area` | GF180 (Default, Wafer) and Artix-7 area per unit | bitstream | 2.5 h | area table |
| `area-tech` | IHP, ASAP7 area; verdicts per technology | ablations | 50 min per tech | ablations |
| `latency` | cycles at 5 memory latencies, all designs | ablations | unknown | ablations |
| `fpga-seeds` | f_max over 5 placements per build | bitstream, ablations | unknown | ablations |
| `bounds` | upper bounds of a blender, vertex cache, clipper | setup | unknown | bounds |
| `cost` | cost-model fits and predictions | workloads, ablations | 1 min | cost model |
| `tables` | text, CSV and Markdown per table and figure | all | 1 min | all |

Durations are those of the earlier runs on one machine (JOBS=4); area-tech's from the area trial
(47 min for a full run, under a minute for each incremental one).

- **setup**: detached worktrees `src/borg` and `src/mesa` at TAG; `src/borg/PeakRDL-chisel` is a
  link to `$BORG_REPO/PeakRDL-chisel`, which must be at the commit TAG records; `src/out` links
  to `borg/out` for mesa's `../out`. Then `make rdl`, `simulation/direct` (direct_sim), the board
  host tools and the borgvk build (meson `debugoptimized`, x11 and wayland, drm-shim) in
  `src/mesa/build-borg`.
- **bitstream**: `make -C fpga/nexysvideo link` under the Vivado lock: `NexysLinkTop.bit`,
  `timing.rpt`, `utilization.rpt`, `utilization_hier.rpt`.
- **board-cts**: the 16 fractions of `vk-default.txt` with the options the CTS README requires for
  a submission (`--deqp-fraction`, the mandatory case list, no images or shader sources in the
  log), one deqp-vk process per fraction, the bitstream loaded before each
  (`board_reload.sh`: FTDI reset and openFPGALoader, never a power cycle). A fraction stops at
  its first bad result (Fail, Crash, InternalError, ResourceError, Timeout; `STOP_ON_BAD=0` runs
  it to the end), is recorded as bad, and the next fraction runs. A rerun of the stage runs only
  the fractions that are not ok; `FRACTION=7` reruns just fraction 7 (its old directory is kept
  with a time suffix). `cts_list.sh` rechecks a list of cases on the board first. The stage is
  `DONE` when all 16 are ok.
- **board-quake**: vkQuake for `QUAKE_SECONDS` (600) with `BORGVK_PERF`; the frames after
  `QUAKE_SKIP` (60) seconds give the cycles per frame and per pass (world, HUD, post):
  `run.log`, `frames.txt`, and `frames.tsv` (the median frame, for `fit.py`).
- **workloads** (`set.sh`): the 122 CTS cases of `cases/cts.txt` (those of the groups
  draw.renderpass, graphicsfuzz, pipeline.monolithic.blend, rasterization.culling and
  texture.filtering/mipmap that pass on the simulator), the unmodified Khronos vkcube at the six
  sizes of `cases/vkcube.txt` (first frame) and the captured vkQuake passes replayed offline,
  each with a `DIRECT_TIMELINE` recording. Cycles are the sequencer's busy cycles summed over the
  recording: `tl/{cts,vkcube,quake}/`, `img/` (vkcube frames), `<part>.res` (Pass, exit code or
  `same` memory as captured), `summary.tsv` (one row per workload and vkQuake frame: cycles,
  core, flusher, DMA, memory, issued instructions, texture requests, quads, vertex runs, tile
  writes, blends, tile visits) and `summary.txt`. `PARTS="cts vkcube"` leaves out vkQuake; a
  finished part is not rerun.
- **area**: Borg alone at `BorgConfig.Default` (`asic.wafer.BorgDefaultAreaMain`) and the chip's
  Borg (`BorgOnly1x1Main`, Wafer) through yosys with the hierarchy kept (`area_asic.sh`, one at a
  time, ~1 h and 1.5 GB each), the area per unit by `area_asic.py`; Artix-7 per unit from the
  bitstream's `utilization_hier.rpt` (`area_fpga.py`): `gf180-{default,wafer}/{v,out}`
  (Verilog, `Borg.stat`, `area_asic.txt`), `artix7.txt`.
- **ablations**: for each line of `ablations.txt` (name, Borg branch, mesa ref or `-`, Chisel
  test classes, an extra case list) the steps `build` (direct_sim, borgvk for a mesa branch),
  `tests`, `cycles` (the workload set, vkcube frames against the baseline's in
  `vkcube-diff.txt`), `extra` (the extra case list on the baseline and the ablation), `gf180`
  (`area_incr.sh`: only the modules that differ from the Default run and those above them are
  synthesized, on the ablation and on the base with the same module set) and `vivado` (the link
  bitstream's reports). A branch must be rebased on TAG beforehand; the stage only checks that it
  contains TAG. `ABL=<name>` runs one ablation, `STEPS="cycles gf180"` some steps.
- **area-tech**: the GF180 flow (`area_asic.sh`, `area_incr.sh` with `LIBS`, `DFFLIBMAP_ARGS`,
  `AREA_UNIT`) for each of `TECHS`: `ihp` (SG13G2 typical corner), `asap7` (the RVT TT libraries
  of `ASAP7_LIBS`, areas in um^2) and `asap7-qn` (ASAP7 without its x4 flip-flop):
  `<tech>/base` and, per ablation, `<tech>/<name>/{var,base}`; `gf180/` links the area and
  ablations stages' runs in the same layout. `verdicts_tech.py` turns them into r_a and the
  verdicts r_c r_a per technology, with flip-flop arrays and with SRAM macros (`sram_macros.py`:
  the narrowest macros or the best mix, from the PDKs' LEFs): `verdicts.txt`. `BOARD_ABLATIONS`
  adds board rows ("<base|ablation> <cycles per frame>").
- **latency**: `set.sh` (`LAT_PARTS`, default `cts vkcube`) with `DIRECT_LATENCY` at each of
  `LATENCIES` (default 2 6 12 24 96 read cycles, writes half; direct_sim's default is 6:3) on the
  baseline and on each ablation's direct_sim and borgvk from the ablations stage:
  `<design>/lat<L>/`, then `latency_ratios.py`: summed cycles and r_c per latency and group
  (`latency.txt`). `CASES` picks another case list (e.g. from `select_workloads.py`).
- **fpga-seeds**: `fpga_seeds.sh` places and routes the baseline's and each ablation's
  `routed.dcp` again under five placer directives (`fpga_place.tcl`; Vivado's placer has no
  seed), under the Vivado lock; f_max of the core clock (`CORE_MHZ`, 50) per placement and
  min/median/max per build (`fmax.txt`).
- **bounds**: TAG's own `tools/bounds/run_all.sh` (a tag from before it has none) on the workload
  set with the stage's simulator, borgvk, case lists and vkQuake capture; `BOUNDS_PARTS` picks
  its parts: `out/`, `bounds.txt`.
- **cost**: `cost_fit.py` (least squares over the CTS and vkcube recordings), `fit.py` (NNLS,
  leave-one-out and leave-group-out, vkQuake passes and the board's frames held out),
  `cost_loo_blend.py` (the leave-one-out error without the pipeline blend-state cases),
  `predict.py` (each ablation's cycles from its own event counts).
- **tables**: `workloads.{tsv,txt}`, `fig2.{txt,csv}`, `area-gf180-{default,wafer}.{txt,csv}`,
  `area-artix7.{txt,csv}`, `ablations.{md,csv}` (`results.py`: r_c, r_a and r_c r_a per group),
  `verdicts-tech.txt`, `latency.txt`, `fpga-seeds.txt`, `bounds.txt`, `bounds-area-units.txt`,
  `cost-*.txt`, `board-quake.txt`, `board-quake-sync.txt` (`board_sync.py`: host-board sync per
  frame, perf counters per pass), `board-cts.csv`, `board-cts-notsupported.txt`,
  `board-cts-gpuwork.txt` (`cts_gpuwork.py`: passing cases that draw or dispatch) and
  `versions-all.txt`. `PARTIAL=1` skips missing inputs.

## A full run

About a day, in two lanes after the bitstream:

```
cd <Borg checkout> && T=paper-freeze-2
scripts/paper/run.sh TAG=$T setup bitstream
systemd-run --user --same-dir --unit paper-board scripts/paper/run.sh TAG=$T board-quake board-cts
systemd-run --user --same-dir --unit paper-sim \
  scripts/paper/run.sh TAG=$T workloads area ablations area-tech latency bounds cost
scripts/paper/run.sh TAG=$T fpga-seeds                # Vivado, after the ablations
scripts/paper/run.sh TAG=$T tables                  # when both lanes are done
scripts/paper/run.sh TAG=$T FRACTION=7 board-cts    # a bad fraction again, then tables FORCE=1
```

The board stages check that no board job runs (`borg_ftdi`, `deqp-vk`, `openFPGALoader`,
`vkquake`) and take a lock under `LOCKS`; Vivado runs only under the Vivado lock and with no
other `vivado` process. Builds, simulations and synthesis run at nice 19, and yosys and Vivado
wait for `MEM_FREE_GB` of available memory. `KEEP_GOING=1` runs the next stage after a failed
one.

## Tools outside the stages

- `select_workloads.py <cases>`: a rebalanced CTS set (K cases per blend-state family, at most N
  per group, seeded), with its composition before and after.
- `cycles_vkcube.sh <W> <H> <out>`: one vkcube frame's cycles by unit on the current checkout.
- `sram_macros.py <tech> <Borg.stat>`: the SRAM-macro estimate of one area run.

## Not wired up yet

- **vkQuake capture**: `workloads` and `ablations` replay the passes in `$QUAKE_CAPTURE/passes`
  (`mem.bin`, `heap.bin`, `stdin.bin`, `end.txt`) with its `frames.txt` and `memhash`, but the
  capture itself (vkQuake on direct_sim through a capture proxy with a slowed game clock) is not
  part of the pipeline yet. A replay does not use the driver: it cannot follow an ablation's
  driver change.
- The tex-software variant without software trilinear filtering (mesa one commit earlier, on the
  texture cases and vkcube only) has no line in `ablations.txt`.
