# tables: one directory of text, CSV and Markdown for the tables and figures, from the other
# stages' outputs; with PARTIAL=1 a missing input is skipped instead of an error.
have() {
  [ -n "${DRY:-}" ] || [ -e "$1" ] && return 0
  [ -n "${PARTIAL:-}" ] || die "missing: $1 (PARTIAL=1 skips it)"
  say "skipped, no $1"; return 1
}

stage() {
  local w=$OUT/workloads a=$OUT/area c f
  if have "$w/summary.tsv"; then
    x cp "$w/summary.tsv" "$D/workloads.tsv"
    x cp "$w/summary.txt" "$D/workloads.txt"
    xl "$D/fig2.txt" python3 -I "$P/fig2.py" "$w/tl/vkcube" "$D/fig2.csv"
  fi
  for c in default wafer; do
    f=$a/gf180-$c/out/area_asic.txt
    have "$f" || continue
    x cp "$f" "$D/area-gf180-$c.txt"
    x python3 -I "$P/tables.py" area "$f" "$D/area-gf180-$c.csv"
  done
  if have "$a/artix7.txt"; then
    x cp "$a/artix7.txt" "$D/area-artix7.txt"
    x python3 -I "$P/tables.py" area "$a/artix7.txt" "$D/area-artix7.csv"
  fi
  if have "$OUT/ablations/DONE"; then
    xl "$D/ablations.md" python3 -I "$P/results.py" "$OUT" "$ABLATIONS" "$D/ablations.csv"
  fi
  if have "$OUT/area-tech/DONE"; then
    x cp "$OUT/area-tech/verdicts.txt" "$D/verdicts-tech.txt"
  fi
  if have "$OUT/latency/DONE"; then
    x cp "$OUT/latency/latency.txt" "$D/latency.txt"
  fi
  if have "$OUT/fpga-seeds/DONE"; then
    x cp "$OUT/fpga-seeds/fmax.txt" "$D/fpga-seeds.txt"
  fi
  if have "$OUT/bounds/DONE"; then
    x cp "$OUT/bounds/bounds.txt" "$D/bounds.txt"
  fi
  if have "$OUT/bounds/out/area_units.txt"; then
    x cp "$OUT/bounds/out/area_units.txt" "$D/bounds-area-units.txt"
  fi
  if have "$OUT/cost/DONE"; then
    for f in cost_fit fit loo_blend predict; do x cp "$OUT/cost/$f.txt" "$D/cost-$f.txt"; done
  fi
  if have "$OUT/board-quake/frames.txt"; then
    x cp "$OUT/board-quake/frames.txt" "$D/board-quake.txt"
    xl "$D/board-quake-sync.txt" python3 -I "$P/board_sync.py" "$OUT/board-quake/run.log" \
      "$QUAKE_SKIP"
  fi
  if have "$OUT/board-cts/DONE"; then
    x python3 -I "$P/tables.py" cts "$OUT/board-cts" "$D/board-cts.csv"
    xl "$D/board-cts-notsupported.txt" python3 -I "$P/notsupported.py" \
      "$OUT"/board-cts/f{0..15}/TestResults-x86_64-*.qpa
    xl "$D/board-cts-gpuwork.txt" python3 -I "$P/cts_gpuwork.py" "$OUT"/board-cts/f{0..15}/deqp.log
  fi
  [ -n "${DRY:-}" ] || cat "$OUT"/*/versions.txt > "$D/versions-all.txt"
  versions "$D"
}
