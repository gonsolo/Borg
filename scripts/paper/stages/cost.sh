# cost: the cost model on the baseline's workload set: the least-squares fit over the CTS and
# vkcube timelines (cost_fit.py); the NNLS fit with leave-one-out and leave-group-out errors and
# the held-out vkQuake passes and board frames (fit.py) and without the blend-state cases
# (cost_loo_blend.py); each ablation's cycles predicted from its
# own event counts (predict.py).
stage() {
  local w=$OUT/workloads v
  need "$w/summary.tsv"
  xl "$D/cost_fit.txt" python3 "$P/cost_fit.py" "$w/tl/cts" "$w/tl/vkcube"
  xl "$D/fit.txt" python3 "$P/fit.py" "$w/summary.tsv" "$OUT/board-quake/frames.tsv"
  xl "$D/loo_blend.txt" python3 "$P/cost_loo_blend.py" "$w/summary.tsv"
  v=$(ls "$OUT"/ablations/*/set/summary.tsv 2> /dev/null || true)
  if [ -n "$v${DRY:-}" ]; then
    # shellcheck disable=SC2086
    xl "$D/predict.txt" python3 "$P/predict.py" "$w/summary.tsv" $v
  else say "no ablation sets, predict.py skipped"; fi
  versions "$D"
}
