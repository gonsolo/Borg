#!/usr/bin/env bash
# set.sh <sim> <set dir> [parts]: the common workload set on one simulator build: the CTS cases
# (CASES, default cases/cts.txt), vkcube at the sizes of cases/vkcube.txt and the captured vkQuake
# passes; timelines in tl/, results in <part>.res, summary.txt and summary.tsv. parts: any of
# "cts vkcube quake" (default all); a part with <set dir>/<part>.done is skipped unless FORCE=1.
# JOBS run in parallel at nice 19 and idle I/O priority; MESA_ROOT picks another borgvk.
set -euo pipefail
P=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
# shellcheck source=lib.sh
source "$P/lib.sh"
S=$1; O=$2; read -ra parts <<< "${3:-cts vkcube quake}"
each() {
  local list=$1 res=$2; shift 2
  if [ -n "${DRY:-}" ]; then echo "  xargs -P $JOBS -L 1 $(q "$@")< $list > $res"; return; fi
  nicex xargs -P "$JOBS" -L 1 "$@" < "$list" > "$res"
}
need "$S"
[[ " ${parts[*]} " != *" quake "* ]] || need "$QUAKE_CAPTURE/passes" "$QUAKE_CAPTURE/memhash"
[ -n "${DRY:-}" ] || mkdir -p "$O"
for p in "${parts[@]}"; do
  if [ -e "$O/$p.done" ] && [ -z "${FORCE:-}" ]; then continue; fi
  case $p in
    cts) each "${CASES:-$P/cases/cts.txt}" "$O/cts.res" "$P/one_cts.sh" "$S" "$O" ;;
    vkcube) each "$P/cases/vkcube.txt" "$O/vkcube.res" "$P/one_vkcube.sh" "$S" "$O" ;;
    quake)
      [ -n "${DRY:-}" ] || ls "$QUAKE_CAPTURE/passes" > "$O/quake.list"
      each "$O/quake.list" "$O/quake.res" "$P/one_quake.sh" "$S" "$O" ;;
    *) die "unknown part $p" ;;
  esac
  [ -n "${DRY:-}" ] || touch "$O/$p.done"
done
x rm -rf "$O/scratch"
xl "$O/summary.txt" python3 -I "$P/summary.py" "$O" "$QUAKE_CAPTURE/frames.txt"
