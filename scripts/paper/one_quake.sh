#!/usr/bin/env bash
# one_quake.sh <sim> <set dir> <pass>: replay one captured vkQuake pass ($QUAKE_CAPTURE/passes/)
# offline: tl/quake/<pass>.tl, and whether the memories end as in the capture (end.txt or
# replay.txt);
# prints "<same|differs|exit N> <pass>". The replay does not use the driver.
S=$1; O=$2; p=$3; C=$QUAKE_CAPTURE/passes/$p
mkdir -p "$O/tl/quake" "$O/logs/quake" "$O/scratch"
W=$(mktemp -d "$O/scratch/$p.XXXX")
cp --sparse=always "$C/mem.bin" "$W/mem"; cp --sparse=always "$C/heap.bin" "$W/heap"
DIRECT_TIMELINE=$O/tl/quake/$p.tl DIRECT_PROGRESS=1 "$S" 3 4 3<>"$W/mem" 4<>"$W/heap" \
  < "$C/stdin.bin" > /dev/null 2> "$O/logs/quake/$p.err"
e=$?
h=$("$QUAKE_CAPTURE/memhash" "$W/mem" "$W/heap")
rm -rf "$W"
if [ $e -ne 0 ]; then echo "exit $e $p"
elif grep -qsxF "$h" "$C/end.txt" "$C/replay.txt"; then echo "same $p"
else echo "differs $p"; fi
