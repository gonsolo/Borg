#!/usr/bin/env bash
# Replay one captured vkQuake pass (the paper's workload set, quake/passes/<pass>) on direct_sim
# with DIRECT_TIMELINE and DIRECT_COUNTS; prints "<same|differs|exit N> <pass>" against end.txt.
#   quake.sh <outdir> <pass>    env: SIM, PASSES (the capture's passes dir), MEMHASH
# A replay follows no driver change: BORGC_NO_BLEND needs a capture made with it.
R="$(cd "$(dirname "$0")/../.." && pwd)"; O=$(realpath -m "$1"); p=$2
SIM=${SIM:-$R/simulation/direct/direct_sim}
Q=${PASSES:-/mnt/work/paper-cycles/freeze/workloads/quake}; C=$Q/passes/$p
MEMHASH=${MEMHASH:-$Q/memhash}
mkdir -p "$O/tl" "$O/counts" "$O/logs" "$O/scratch"
W=$(mktemp -d "$O/scratch/$p.XXXX")
cp --sparse=always "$C/mem.bin" "$W/mem"; cp --sparse=always "$C/heap.bin" "$W/heap"
rm -f "$O/counts/$p.counts"
DIRECT_TIMELINE=$O/tl/$p.tl DIRECT_COUNTS=$O/counts/$p.counts DIRECT_PROGRESS=1 \
  timeout "${LIMIT:-3600}" "$SIM" 3 4 3<>"$W/mem" 4<>"$W/heap" < "$C/stdin.bin" > /dev/null \
  2> "$O/logs/$p.err"
e=$?
h=$("$MEMHASH" "$W/mem" "$W/heap"); echo "$h" > "$O/logs/$p.hash"; rm -rf "$W"
if [ $e -ne 0 ]; then echo "exit $e $p"
elif [ "$h" = "$(cat "$C/end.txt")" ] || [ "$h" = "$(cat "$C/replay.txt" 2>/dev/null)" ]; then
  echo "same $p"
else echo "differs $p"; fi
