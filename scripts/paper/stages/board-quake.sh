# board-quake: vkQuake e1m1 at 160x100 on the board for QUAKE_SECONDS; GPU cycles per frame after
# the first QUAKE_SKIP seconds (frames.txt; frames.tsv for the cost model).
stage() {
  local bit=${BIT:-$OUT/bitstream/NexysLinkTop.bit}
  need "$bit" "$DRIVER" "$VKQUAKE/build/vkquake"
  lock board
  x "$P/quake_board.sh" "$bit" "$D" "$QUAKE_SECONDS" 160 100
  xl "$D/frames.txt" python3 -I "$P/board_frames.py" "$D/run.log" "$QUAKE_SKIP" "$D/frames.tsv"
  versions "$D" "$bit" "$DRIVER" "$VKQUAKE/build/vkquake"
}
