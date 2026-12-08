#!/usr/bin/env bash
# area_asic.sh <verilog dir> <out dir>: Borg to cells with the hierarchy kept, one ABC run per
# module, then the area per unit (area_asic.txt). ~1 h and 1.5 GB at Default on GF180.
# LIBS: the liberty files (default GF180_LIB); DFFLIBMAP_ARGS: e.g. -dont_use <flop cell>;
# AREA_UNIT=um2 for small nodes.
set -euo pipefail
V=$1; OUT=$2; Y=${YOSYS:-yosys}
here=$(cd "$(dirname "$0")" && pwd); mkdir -p "$OUT"
read -ra ls <<< "${LIBS:-$GF180_LIB}"
libs=$(printf -- '-liberty %s ' "${ls[@]}")
files=$(ls "$V"/*.sv | tr '\n' ' ')
cat > "$OUT/area.ys" <<EOT
read_verilog -sv $files
synth -top Borg
dfflibmap ${DFFLIBMAP_ARGS:-} $libs
abc $libs
opt_clean
tee -o $OUT/Borg.stat stat $libs
EOT
/usr/bin/time -f "%e s %M KB" -o "$OUT/area.time" "$Y" -q -l "$OUT/area.log" "$OUT/area.ys"
"$Y" -V > "$OUT/area.versions"
python3 -I "$here/area_asic.py" "$OUT/Borg.stat" ${AREA_UNIT:-} > "$OUT/area_asic.txt"
