# area-tech: the area of the baseline and each ablation under other standard-cell libraries (TECHS:
# ihp, asap7, asap7-qn = asap7 without its x4 flip-flop), the same hierarchical flow as the GF180
# runs; then the verdicts per technology with SRAM macros (verdicts_tech.py). gf180/ links the
# area and ablations stages' runs.
tech() {
  case $1 in
    ihp) echo "$IHP_PDK/libs.ref/sg13g2_stdcell/lib/sg13g2_stdcell_typ_1p20V_25C.lib" ;;
    asap7|asap7-qn) echo "$ASAP7_LIBS" ;;
    *) die "unknown tech $1" ;;
  esac
}

names() { sed -e ':a' -e '/\\$/N; s/\\\n//; ta' "$ABLATIONS" | awk '!/^#/ && NF {print $1}'; }

stage() {
  local vb=$OUT/area/gf180-default/v a=$OUT/ablations t n o
  need "$vb" "$OUT/area/gf180-default/out/Borg.stat"
  x mkdir -p "$D/gf180"
  x ln -sfn "$OUT/area/gf180-default/out" "$D/gf180/base"
  for n in $(names); do
    x mkdir -p "$D/gf180/$n"
    x ln -sfn "$a/$n/gf180/var" "$D/gf180/$n/var"
    x ln -sfn "$a/$n/gf180/base" "$D/gf180/$n/base"
  done
  for t in $TECHS; do
    o=$D/$t
    local -x LIBS DFFLIBMAP_ARGS= AREA_UNIT=
    LIBS=$(tech "$t")
    [ "$t" = ihp ] || AREA_UNIT=um2
    [ "$t" != asap7-qn ] || DFFLIBMAP_ARGS="-dont_use DFFHQx4_ASAP7_75t_R"
    [ -n "$LIBS" ] || [ -n "${DRY:-}" ] || die "no liberty files for $t (IHP_PDK, ASAP7_LIBS)"
    [ -z "${DRY:-}" ] || echo "  # $t: LIBS=$LIBS DFFLIBMAP_ARGS=$DFFLIBMAP_ARGS AREA_UNIT=$AREA_UNIT"
    # shellcheck disable=SC2086
    need $LIBS
    if [ -n "${FORCE:-}" ] || [ ! -e "$o/base/area_asic.txt" ]; then
      memok
      x nicex "$P/area_asic.sh" "$vb" "$o/base"
    fi
    for n in $(names); do
      need "$a/$n/gf180/v"
      x nicex "$P/area_incr.sh" "$vb" "$o/base/Borg.stat" "$a/$n/gf180/v" "$o/$n/var"
      x nicex "$P/area_incr.sh" "$vb" "$o/base/Borg.stat" "$vb" "$o/$n/base" \
        "$o/$n/var/changed.txt"
    done
  done
  xl "$D/verdicts.txt" env GF180_SRAM_LEF="$GF180_SRAM_LEF" IHP_PDK="$IHP_PDK" \
    ASAP7_SRAM_LEF="$ASAP7_SRAM_LEF" python3 -I "$P/verdicts_tech.py" "$OUT" "$ABLATIONS" \
    ${BOARD_ABLATIONS:+board=$BOARD_ABLATIONS}
  versions "$D" "$OUT/area/gf180-default/out/Borg.stat"
}
