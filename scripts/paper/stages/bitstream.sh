# bitstream: the Nexys Video link bitstream (NexysLinkTop) of TAG with Vivado, and its timing and
# utilization reports.
stage() {
  local b=$SRC/borg/fpga/nexysvideo/build/link
  lock vivado
  memok
  xl "$D/emit.log" retry2 make -C "$SRC/borg/fpga/nexysvideo" .verilog_stamp_link
  xl "$D/link.log" nicex make -C "$SRC/borg/fpga/nexysvideo" link VIVADO="$VIVADO"
  x cp "$b/NexysLinkTop.bit" "$b/timing.rpt" "$b/utilization_hier.rpt" "$b/utilization.rpt" "$D/"
  versions "$D" "$D/NexysLinkTop.bit"
}
