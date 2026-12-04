# ablations: each line of ABLATIONS (a branch rebased on TAG) against the baseline: direct_sim (and
# borgvk for a mesa branch), its Chisel tests, the workload set with the vkcube frames compared
# with the baseline's, an extra case list on both, the GF180 area (incremental on the area stage's
# Default run) and the Artix-7 area of a Vivado build. ABL=<name> picks one ablation, STEPS a
# subset of "build tests cycles extra gf180 vivado"; a step with <name>/<step>.done is skipped
# unless FORCE=1.
stage() {
  local n br mr tests extra
  need "$SIM" "$OUT/workloads/summary.tsv"
  while read -r -u 3 n br mr tests extra; do
    [[ -z $n || $n == \#* ]] && continue
    [ -z "${ABL:-}" ] || [ "$ABL" = "$n" ] || continue
    say "ablation $n ($br)"
    ablation "$n" "$br" "$mr" "$tests" "$extra"
  done 3< <(sed -e ':a' -e '/\\$/N; s/\\\n//; ta' "$ABLATIONS")
  versions "$D"
}

want() {
  [[ " ${STEPS:-build tests cycles extra gf180 vivado} " == *" $2 "* ]] || return 1
  [ -n "${FORCE:-}" ] || [ ! -e "$1/$2.done" ]
}
stamp() { [ -n "${DRY:-}" ] || touch "$1/$2.done"; }

ablation() {
  local n=$1 br=$2 mr=$3 tests=$4 extra=$5 a=$D/$1 s=$D/$1/src mroot=$SRC/mesa c
  local vb=$OUT/area/gf180-default/v sb=$OUT/area/gf180-default/out/Borg.stat
  local link=$D/$1/src/borg/fpga/nexysvideo
  git -C "$BORG_REPO" merge-base --is-ancestor "$TAG" "$br" || die "$br does not contain $TAG"
  wt "$BORG_REPO" "$s/borg" "$br"
  peakrdl "$s/borg" "$br"
  if [ "$mr" != - ]; then
    git -C "$MESA_REPO" merge-base --is-ancestor "$TAG" "$mr" \
      || die "mesa $mr does not contain $TAG"
    wt "$MESA_REPO" "$s/mesa" "$mr"
    x ln -sfn borg/out "$s/out"
    mroot=$s/mesa
  fi
  x mkdir -p "$a/bin"
  if want "$a" build; then
    xl "$a/rdl.log" make -C "$s/borg" rdl
    xl "$a/direct_sim.log" retry2 make -C "$s/borg/simulation/direct" direct_sim
    x cp "$s/borg/simulation/direct/direct_sim" "$a/bin/direct_sim"
    [ "$mr" = - ] || mesa_build "$mroot" "$a/mesa.log"
    stamp "$a" build
  fi
  if want "$a" tests && [ "$tests" != - ]; then
    for c in ${tests//,/ }; do
      xin "$s/borg" "$a/test-$c.log" mill --no-daemon hardware.borg.test.testOnly "$c"
    done
    stamp "$a" tests
  fi
  if want "$a" cycles; then
    MESA_ROOT=$mroot "$P/set.sh" "$a/bin/direct_sim" "$a/set" "${PARTS:-cts vkcube quake}"
    xl "$a/vkcube-diff.txt" python3 -I "$P/ppm_diff.py" "$OUT/workloads/img" "$a/set/img"
    stamp "$a" cycles
  fi
  if want "$a" extra && [ "$extra" != - ]; then
    CASES=$P/cases/$extra MESA_ROOT=$SRC/mesa "$P/set.sh" "$SIM" "$D/base-${extra%.txt}" cts
    CASES=$P/cases/$extra MESA_ROOT=$mroot "$P/set.sh" "$a/bin/direct_sim" "$a/extra" cts
    stamp "$a" extra
  fi
  if want "$a" gf180; then
    need "$sb"
    area_main "$s/borg"
    xin "$s/borg" "$a/emit-area.log" retry2 mill --no-daemon asic.wafer.runMain \
      asic.wafer.BorgDefaultAreaMain "$a/gf180/v"
    memok
    x nicex "$P/area_incr.sh" "$vb" "$sb" "$a/gf180/v" "$a/gf180/var"
    x nicex "$P/area_incr.sh" "$vb" "$sb" "$vb" "$a/gf180/base" "$a/gf180/var/changed.txt"
    stamp "$a" gf180
  fi
  if want "$a" vivado; then
    lock vivado
    memok
    xl "$a/vivado-emit.log" retry2 make -C "$link" .verilog_stamp_link
    xl "$a/vivado.log" nicex make -C "$link" link VIVADO="$VIVADO"
    x mkdir -p "$a/vivado"
    x cp "$link/build/link/timing.rpt" "$link/build/link/utilization_hier.rpt" \
      "$link/build/link/utilization.rpt" "$a/vivado/"
    stamp "$a" vivado
  fi
  [ -n "${DRY:-}" ] || {
    echo "borg $br $(git -C "$s/borg" rev-parse HEAD)"
    [ "$mr" = - ] || echo "mesa $mr $(git -C "$s/mesa" rev-parse HEAD)"
    sha256sum "$a/bin/direct_sim" "$mroot/build-borg/src/borg/vulkan/libvulkan_borg.so"
  } > "$a/versions.txt" 2>&1
}
