# latency: the workload set at simulated memory latencies (LATENCIES, read cycles; writes take
# half; direct_sim's default is 6:3) on the baseline and on each ablation built by the ablations
# stage; then latency_ratios.py. LAT_PARTS (default "cts vkcube") picks set.sh's parts.
# lat sim set-dir latency mesa
lat() {
  [ -z "${DRY:-}" ] || echo "  # DIRECT_LATENCY=$3:$(($3 / 2)) MESA_ROOT=$4"
  DIRECT_LATENCY=$3:$(($3 / 2)) MESA_ROOT=$4 "$P/set.sh" "$1" "$2" "${LAT_PARTS:-cts vkcube}"
}

stage() {
  local l n m s
  need "$SIM"
  for l in $LATENCIES; do
    lat "$SIM" "$D/base/lat$l" "$l" "$SRC/mesa"
  done
  for n in $(sed -e ':a' -e '/\\$/N; s/\\\n//; ta' "$ABLATIONS" | awk '!/^#/ && NF {print $1}'); do
    [ -z "${ABL:-}" ] || [ "$ABL" = "$n" ] || continue
    s=$OUT/ablations/$n/bin/direct_sim m=$SRC/mesa
    [ ! -e "$OUT/ablations/$n/src/mesa" ] || m=$OUT/ablations/$n/src/mesa
    need "$s"
    for l in $LATENCIES; do
      lat "$s" "$D/$n/lat$l" "$l" "$m"
    done
  done
  xl "$D/latency.txt" python3 -I "$P/latency_ratios.py" "$D" "$ABLATIONS"
  versions "$D" "$SIM"
}
