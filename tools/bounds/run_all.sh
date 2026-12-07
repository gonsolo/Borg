#!/usr/bin/env bash
# The three bounds on the paper's workload set: DIRECT_COUNTS on the 122 CTS cases, vkcube at
# six sizes and the captured vkQuake passes; the CTS cases and the 40 blend states on formats the
# shader blends, with and without BORGC_NO_BLEND; then bounds.py and the unit areas.
#   run_all.sh <outdir> [parts]   parts: any of "base noblend raw quake area" (default all)
#   env: WORKLOADS (the set: cts_cases.txt, vkcube_sizes.txt, quake/passes), SIM, JOBS (4)
set -u
R="$(cd "$(dirname "$0")/../.." && pwd)"; T=$R/tools/bounds; O=$(realpath -m "$1")
P=${2:-base noblend raw quake area}
W=${WORKLOADS:-/mnt/work/paper-cycles/freeze/workloads}
export SIM=${SIM:-$R/simulation/direct/direct_sim}
mkdir -p "$O"
{ echo "borg $(git -C "$R" rev-parse --short=10 HEAD) mesa $(git -C "$R/mesa" rev-parse \
  --short=11 HEAD)"; echo "workloads $W"; sha256sum "$SIM"; date; } > "$O/versions.txt"
run() { nice -n 19 ionice -c3 xargs -P "${JOBS:-4}" "$@"; }
# The paper's 40 blend states on formats without the fixed RGBA8 blender.
raw() {
  for f in r8g8b8a8_srgb a2b10g10r10_unorm_pack32 r16g16b16a16_sfloat; do
    sed -n "s/\.blend\.format\.r8g8b8a8_unorm\./.blend.format.$f./p" "$W/cts_cases.txt"
  done
}
for p in $P; do
  case $p in
    base) run -I{} "$T/cts.sh" "$O/base" {} < "$W/cts_cases.txt" > "$O/base-cts.res"
          run -L 1 sh -c '"$0" "$1" "$2" "$3"' "$T/vkcube.sh" "$O/base" < "$W/vkcube_sizes.txt" \
            > "$O/base-vkcube.res" ;;
    noblend) BORGC_NO_BLEND=1 run -I{} "$T/cts.sh" "$O/noblend" {} < "$W/cts_cases.txt" \
               > "$O/noblend-cts.res" ;;
    raw) raw > "$O/raw_cases.txt"
         run -I{} "$T/cts.sh" "$O/raw" {} < "$O/raw_cases.txt" > "$O/raw.res"
         BORGC_NO_BLEND=1 run -I{} "$T/cts.sh" "$O/raw-noblend" {} < "$O/raw_cases.txt" \
           > "$O/raw-noblend.res" ;;
    quake) ls "$W/quake/passes" | PASSES=$W/quake run -I{} "$T/quake.sh" "$O/quake" {} \
             > "$O/quake.res" ;;
    area) (cd "$R" && mill hardware.borg.test.runMain borg.bounds.BoundUnitsMain "$O/units" ||
           mill hardware.borg.test.runMain borg.bounds.BoundUnitsMain "$O/units") \
            > "$O/units.log" 2>&1
          "$T/area_units.sh" "$O/units" > "$O/area_units.txt" ;;
  esac
done
for d in base noblend raw raw-noblend quake; do rm -rf "${O:?}/$d/scratch"; done
{ echo "== blend, paper CTS set"; python3 -I "$T/bounds.py" blend "$O/base" "$O/noblend" | tail -1
  echo "== blend, the 40 states on shader-blended formats"; python3 -I "$T/bounds.py" blend \
    "$O/raw" "$O/raw-noblend"
  echo "== vertex reuse and clipping, CTS + vkcube"; python3 -I "$T/bounds.py" geo "$O/base"
  echo "== vertex reuse and clipping, vkQuake"; python3 -I "$T/bounds.py" geo "$O/quake"
} > "$O/bounds.txt" 2>&1
cat "$O/bounds.txt"
