# Place and route a routed design again with another placer directive; report its worst slack.
# Usage: vivado -mode batch -source fpga_place.tcl -tclargs <routed.dcp> <directive> <out dir>
set dcp [lindex $argv 0]; set dir [lindex $argv 1]; set out [lindex $argv 2]
file mkdir $out
open_checkpoint $dcp
route_design -unroute
place_design -unplace
place_design -directive $dir
route_design
report_timing_summary -file $out/timing-$dir.rpt
