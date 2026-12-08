#!/usr/bin/env bash
# fpga_seeds.sh <core MHz> <out dir> <name>=<routed.dcp>...: the spread of the core clock's f_max
# over placements. Vivado's placer takes no seed, so each build is placed and routed again under
# each directive of DIRECTIVES (fpga_place.tcl); f_max = 1/(period - WNS of _mmcm_CLKOUT0).
# Out: <out dir>/<name>/; prints per build the f_max of every placement, then min/median/max.
set -euo pipefail
MHZ=$1; OUT=$2; shift 2; VIVADO=${VIVADO:-vivado}
DIRECTIVES=${DIRECTIVES:-Default Explore ExtraNetDelay_high SpreadLogic_high AltSpreadLogic_high}
HERE=$(cd "$(dirname "$0")" && pwd)
for arg in "$@"; do
  b=${arg%%=*}; dcp=$(realpath "${arg#*=}")
  mkdir -p "$OUT/$b"
  for d in $DIRECTIVES; do
    [[ -s "$OUT/$b/timing-$d.rpt" ]] && continue
    (cd "$OUT/$b" && "$VIVADO" -mode batch -nojournal -log "place-$d.log" \
      -source "$HERE/fpga_place.tcl" -tclargs "$dcp" "$d" "$OUT/$b") > /dev/null
  done
  for r in "$OUT/$b"/timing-*.rpt; do
    wns=$(awk '/Intra Clock Table/ {on = 1} on && $1 == "_mmcm_CLKOUT0" {print $2; exit}' "$r")
    echo "$b $(basename "$r" .rpt | sed 's/timing-//') $(awk -v m="$MHZ" -v w="$wns" \
      'BEGIN {printf "%.3f", 1000 / (1000 / m - w)}')"
  done | sort -k3 -n > "$OUT/$b/fmax.txt"
  cat "$OUT/$b/fmax.txt"
  awk '{f[NR]=$3} END {printf "%s: min %.2f median %.2f max %.2f MHz over %d placements\n",
       $1, f[1], f[int((NR + 1) / 2)], f[NR], NR}' "$OUT/$b/fmax.txt"
done
