# setup: worktrees of Borg and mesa at TAG under $SRC, the register headers, direct_sim, the board
# host tools and borgvk.
stage() {
  local m
  m=$(git -C "$BORG_REPO" rev-parse "$TAG:mesa")
  [ "$m" = "$(git -C "$MESA_REPO" rev-parse "$TAG^{commit}")" ] \
    || die "mesa $TAG is not $m, the mesa commit of Borg $TAG"
  wt "$BORG_REPO" "$SRC/borg" "$TAG"
  wt "$MESA_REPO" "$SRC/mesa" "$TAG"
  peakrdl "$SRC/borg" "$TAG"
  x ln -sfn borg/out "$SRC/out"
  xl "$D/rdl.log" make -C "$SRC/borg" rdl
  xl "$D/direct_sim.log" retry2 make -C "$SRC/borg/simulation/direct" direct_sim
  xl "$D/host.log" make -C "$SRC/borg/fpga/nexysvideo/host" borg_ftdi ftdi_reset
  mesa_build "$SRC/mesa" "$D/mesa.log"
  need "$SIM" "$DRIVER" "$VKCUBE"
  versions "$D" "$SIM" "$DRIVER" "$SRC/borg/fpga/nexysvideo/host/borg_ftdi" "$VKCUBE"
}
