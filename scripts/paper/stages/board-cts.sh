# board-cts: the conformance run on the board, the 16 CTS fractions on TAG's bitstream and borgvk.
# A bad fraction is recorded and the next one runs; FRACTION=<i> reruns just fraction i. The stage
# is DONE when all 16 are ok.
stage() {
  local bit=${BIT:-$OUT/bitstream/NexysLinkTop.bit} i
  need "$bit" "$DRIVER" "$DEQP/deqp-vk"
  lock board
  for i in ${FRACTION:-$(seq 0 15)}; do
    if [ -z "${FRACTION:-}" ] && [ -z "${FORCE:-}" ] &&
       [ "$(cat "$D/f$i/result" 2> /dev/null)" = ok ]; then continue; fi
    [ ! -e "$D/f$i" ] || x mv "$D/f$i" "$D/f$i.$(date +%m%d-%H%M)"
    say "fraction $i"
    x "$P/cts_fraction.sh" "$bit" "$i" "$D/f$i" || say "fraction $i bad"
  done
  versions "$D" "$bit" "$DRIVER" "$DEQP/deqp-vk"
  [ -z "${DRY:-}" ] || return 0
  for i in $(seq 0 15); do
    echo "f$i $(cat "$D/f$i/result" 2> /dev/null || echo missing)" \
      "$(grep -hE '^  (Passed|Failed|Not supported):' "$D/f$i/deqp.log" 2> /dev/null |
      tr -s ' \n' ' ')"
  done | tee "$D/fractions.txt"
  ! grep -qv '^f[0-9]* ok' "$D/fractions.txt"
}
