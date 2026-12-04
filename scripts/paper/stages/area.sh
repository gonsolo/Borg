# area: GF180 area per unit of Borg at Default (the FPGA and simulator configuration) and at Wafer
# (the chip's), hierarchical yosys runs one after the other; Artix-7 area per unit from the
# bitstream stage's utilization report.
stage() {
  local b=$SRC/borg c
  need "$OUT/bitstream/utilization_hier.rpt" "$GF180_LIB"
  area_main "$b"
  xin "$b" "$D/emit-default.log" retry2 mill --no-daemon asic.wafer.runMain \
    asic.wafer.BorgDefaultAreaMain "$D/gf180-default/v"
  xin "$b" "$D/emit-wafer.log" retry2 mill --no-daemon asic.wafer.runMain \
    asic.wafer.BorgOnly1x1Main
  x mkdir -p "$D/gf180-wafer"
  x rm -rf "$D/gf180-wafer/v"
  x cp -r "$b/out/hardware/borg/verilog_wafer_1x1" "$D/gf180-wafer/v"
  for c in default wafer; do
    memok
    x nicex "$P/area_asic.sh" "$D/gf180-$c/v" "$D/gf180-$c/out"
  done
  xl "$D/artix7.txt" python3 -I "$P/area_fpga.py" "$OUT/bitstream/utilization_hier.rpt"
  versions "$D" "$GF180_LIB" "$OUT/bitstream/utilization_hier.rpt"
}
