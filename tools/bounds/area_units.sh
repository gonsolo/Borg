#!/usr/bin/env bash
# GF180 cells (yosys, scripts/paper/area_asic.sh's flow: hierarchy kept, memories as flip-flops) and
# Artix-7 cells (yosys synth_xilinx) of the units BoundUnitsMain emits.
#   area_units.sh <emit dir> [liberty]    (yosys from the Borg Nix shell; seconds per unit)
#   env: LIBERTY (default: the wafer.space GF180 checkout's 3.3 V typical corner)
set -euo pipefail
V=$1; Y=${YOSYS:-yosys}; R="$(cd "$(dirname "$0")/../.." && pwd)"
PDK=$R/asic/wafer.space/gf180mcu/gf180mcuD/libs.ref/gf180mcu_fd_sc_mcu7t5v0
LIB=${2:-${LIBERTY:-$PDK/lib/gf180mcu_fd_sc_mcu7t5v0__tt_025C_3v30.lib}}
for d in "$V"/*/; do
  top=$(basename "$(ls "$d"*.sv | grep -v /mem_ | head -1)" .sv)
  files=$(ls "$d"*.sv | tr '\n' ' ')
  "$Y" -q -l "$d/gf180.log" -p "read_verilog -sv $files; synth -top $top; dfflibmap -liberty $LIB;
    abc -liberty $LIB; opt_clean; tee -o $d/gf180.stat stat -liberty $LIB"
  for x in xc7 xc7-nodsp; do
    "$Y" -q -l "$d/$x.log" -p "read_verilog -sv $files; synth_xilinx -family xc7 -flatten \
      $( [ $x = xc7 ] || echo -nodsp ) -top $top; tee -o $d/$x.stat stat"
  done
done
python3 -I "$(dirname "$0")/area_units.py" "$V"
