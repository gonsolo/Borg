# fpga-seeds: the baseline's and each ablation's link build placed and routed again under five
# placer directives (fpga_seeds.sh), for the spread of the core clock's f_max (CORE_MHZ).
stage() {
  local n b=() dcp=fpga/nexysvideo/build/link/routed.dcp
  b+=("base=$SRC/borg/$dcp")
  for n in $(sed -e ':a' -e '/\\$/N; s/\\\n//; ta' "$ABLATIONS" | awk '!/^#/ && NF {print $1}'); do
    [ -z "${ABL:-}" ] || [ "$ABL" = "$n" ] || continue
    b+=("$n=$OUT/ablations/$n/src/borg/$dcp")
  done
  need "${b[@]#*=}"
  lock vivado
  memok
  xl "$D/fmax.txt" nicex env VIVADO="$VIVADO" "$P/fpga_seeds.sh" "$CORE_MHZ" "$D" "${b[@]}"
  versions "$D" "${b[@]#*=}"
}
