# bounds: the upper bounds of three design decisions (a fixed blender, a post-transform cache, a
# clipper) on the workload set, by TAG's own tools/bounds/run_all.sh (BOUNDS_PARTS, default all).
stage() {
  local r=$SRC/borg/tools/bounds/run_all.sh w=$D/workloads
  need "$r" "$SIM" "$DRIVER" "$QUAKE_CAPTURE/passes"
  x mkdir -p "$w"
  x ln -sfn "${CASES:-$P/cases/cts.txt}" "$w/cts_cases.txt"
  x ln -sfn "$P/cases/vkcube.txt" "$w/vkcube_sizes.txt"
  x ln -sfn "$QUAKE_CAPTURE" "$w/quake"
  xl "$D/run_all.log" nicex env WORKLOADS="$w" SIM="$SIM" MESA_ROOT="$SRC/mesa" \
    MESA_BUILD="$SRC/mesa/build-borg" VKCUBE="$VKCUBE" LIBERTY="$GF180_LIB" LIMIT="$CTS_LIMIT" \
    JOBS="$JOBS" "$r" "$D/out" ${BOUNDS_PARTS:+"$BOUNDS_PARTS"}
  x cp "$D/out/bounds.txt" "$D/bounds.txt"
  versions "$D" "$SIM" "$DRIVER"
}
