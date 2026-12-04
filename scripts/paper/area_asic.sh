#!/usr/bin/env bash
# area_asic.sh <verilog dir> <out dir>: Borg to GF180 cells (GF180_LIB) with the hierarchy kept,
# one ABC run per module, then the area per unit (area_asic.txt). ~1 h and 1.5 GB at Default.
set -euo pipefail
V=$1; OUT=$2; LIB=$GF180_LIB; Y=${YOSYS:-yosys}
here=$(cd "$(dirname "$0")" && pwd); mkdir -p "$OUT"
files=$(ls "$V"/*.sv | tr '\n' ' ')
cat > "$OUT/area.ys" <<EOT
read_verilog -sv $files
synth -top Borg
dfflibmap -liberty $LIB
abc -liberty $LIB
opt_clean
tee -o $OUT/Borg.stat stat -liberty $LIB
EOT
/usr/bin/time -f "%e s %M KB" -o "$OUT/area.time" "$Y" -q -l "$OUT/area.log" "$OUT/area.ys"
"$Y" -V > "$OUT/area.versions"
python3 -I "$here/area_asic.py" "$OUT/Borg.stat" > "$OUT/area_asic.txt"
