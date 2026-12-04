#!/usr/bin/env bash
# area_incr.sh <base verilog> <base Borg.stat> <verilog> <out dir> [file.sv|list.txt...]: the GF180
# area of a variant from a full run of the base: the modules whose Verilog differs from the base
# (comments ignored), the given ones (of a list: those in <verilog>) and every module above them
# are synthesized; the others are black boxes whose sections come from the base run. Exact as long
# as yosys keeps the hierarchy; black boxes move ABC's result by ~0.1% per module, so compare a
# variant with the base run on the same module set (the variant's changed.txt).
set -euo pipefail
VB=$1; SB=$2; V=$3; O=$4; shift 4; LIB=$GF180_LIB
here=$(cd "$(dirname "$0")" && pwd); mkdir -p "$O"
strip() { sed 's://.*$::' "$1"; }
{
  for f in "$V"/*.sv; do
    b=$(basename "$f")
    [ -f "$VB/$b" ] && cmp -s <(strip "$f") <(strip "$VB/$b") || echo "$b"
  done
  for f in "$@"; do
    case $f in
      *.txt) while read -r l; do if [ -f "$V/$l" ]; then echo "$l"; fi; done < "$f" ;;
      *) echo "$f" ;;
    esac
  done
} | sed '/^$/d' | sort -u > "$O/changed0.txt"
# A black box hides what is below it: every module above a changed one is synthesized too.
python3 -I "$here/stat_ancestors.py" "$SB" "$O/changed0.txt" > "$O/changed.txt"
ch=$(sed "s|^|$V/|" "$O/changed.txt" | tr '\n' ' ')
un=$(ls "$V"/*.sv | grep -v -F -f <(sed 's|^|/|' "$O/changed.txt") | tr '\n' ' ')
cat > "$O/area.ys" <<EOT
read_verilog -sv $ch
read_verilog -sv -lib $un
synth -top Borg
dfflibmap -liberty $LIB
abc -liberty $LIB
opt_clean
tee -o $O/part.stat stat -liberty $LIB
EOT
/usr/bin/time -f "%e s %M KB" -o "$O/area.time" yosys -q -l "$O/area.log" "$O/area.ys"
python3 -I "$here/stat_merge.py" "$SB" "$O/part.stat" "$O/changed.txt" > "$O/Borg.stat"
python3 -I "$here/area_asic.py" "$O/Borg.stat" > "$O/area_asic.txt"
