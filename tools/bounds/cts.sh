#!/usr/bin/env bash
# One CTS case on direct_sim with DIRECT_TIMELINE and DIRECT_COUNTS; prints "<result> <case>".
#   cts.sh <outdir> <case>    env: SIM, MESA_ROOT (default: this worktree's), LIMIT (s),
#                             BORGC_NO_BLEND=1 (the fixed-blender bound; pixels go wrong)
R="$(cd "$(dirname "$0")/../.." && pwd)"; O=$(realpath -m "$1"); c=$2
SIM=${SIM:-$R/simulation/direct/direct_sim}; export MESA_ROOT=${MESA_ROOT:-$R/mesa}
mkdir -p "$O/tl" "$O/counts" "$O/logs" "$O/scratch"
rm -f "$O/counts/$c.counts"
OUT=$O/scratch/$c DIRECT_BIN=$SIM DIRECT_TIMELINE=$O/tl/$c.tl DIRECT_COUNTS=$O/counts/$c.counts \
  timeout "${LIMIT:-1800}" "$R/scripts/cts_one.sh" "$c" > "$O/logs/$c.log" 2>&1
r=none; L=$O/logs/$c.log
grep -qE 'Passed: +1/1' "$L" && r=Pass
grep -qE 'Failed: +1/1' "$L" && r=Fail
grep -qE 'Not supported: +1/1' "$L" && r=NotSupported
grep -qE 'Warnings: +1/1' "$L" && r=Warning
echo "$r $c"; rm -rf "${O:?}/scratch/$c"
