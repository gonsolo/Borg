#!/usr/bin/env bash
# cycles_vkcube.sh <width> <height> <out dir>: the cycles of one vkcube frame on direct_sim, by
# unit, from a DIRECT_TIMELINE recording of this checkout (BORG) and its mesa; in the Nix shell.
set -euo pipefail
W=$1; H=$2; OUT=$3
BORG=${BORG:-$(cd "$(dirname "$0")/../.." && pwd)}
mkdir -p "$OUT"; name="vkcube${W}x${H}"
{ echo "borg $(git -C "$BORG" rev-parse --short=10 HEAD)"
  echo "mesa $(git -C "$BORG/mesa" rev-parse --short=11 HEAD)"
  echo "dirty $(git -C "$BORG" status --porcelain --untracked-files=no | wc -l)"
} > "$OUT/$name.versions"
make -C "$BORG/simulation/direct" direct_sim > "$OUT/$name.build.log" 2>&1
env -u DISPLAY -u WAYLAND_DISPLAY BORGVK_DUMP_PPM="$OUT/$name.ppm" \
  DIRECT_BIN="$BORG/simulation/direct/direct_sim" DIRECT_TIMELINE="$OUT/$name.tl" \
  "$BORG/scripts/vkcube_host.sh" --c 1 --width "$W" --height "$H" > "$OUT/$name.log" 2>&1
python3 -I "$BORG/scripts/timeline.py" "$OUT/$name.tl" > "$OUT/$name.summary.txt"
head -1 "$OUT/$name.summary.txt"; cat "$OUT/$name.versions"
