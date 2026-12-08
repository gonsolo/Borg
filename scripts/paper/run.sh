#!/usr/bin/env bash
# All measurements from one git tag, stage by stage (README.md):
#   run.sh [KEY=VALUE...] <stage>...|all      e.g. TAG=paper-freeze-2 run.sh setup workloads
# Each stage writes $OUT/<stage>/ with versions.txt and a DONE stamp; a stage with DONE is skipped
# unless FORCE=1. DRY=1 prints the commands. KEEP_GOING=1 runs the next stage after a failure.
set -euo pipefail
P=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
STAGES="setup bitstream board-cts board-quake workloads area ablations area-tech latency"
STAGES+=" fpga-seeds bounds cost tables"
sel=()
for a; do
  case $a in
    *=*) export "${a?}" ;;
    all) read -ra s <<< "$STAGES"; sel+=("${s[@]}") ;;
    *) [[ " $STAGES " == *" $a "* ]] || { echo "unknown stage: $a ($STAGES)"; exit 2; }
       sel+=("$a") ;;
  esac
done
[ ${#sel[@]} -gt 0 ] || { sed -n 2,5p "$0"; echo "stages: $STAGES"; exit 2; }
if [ -z "${DRY:-}" ] && [ -z "${IN_NIX_SHELL:-}" ]; then
  exec direnv exec "${DEVSHELL:-$(cd "$P/../.." && pwd)}" "$0" "$@"
fi
# shellcheck source=config.sh
source "$P/config.sh"
# shellcheck source=lib.sh
source "$P/lib.sh"
for s in "${sel[@]}"; do
  D=$OUT/$s
  if [ -e "$D/DONE" ] && [ -z "${FORCE:-}" ] && ! [[ $s == board-cts && -n ${FRACTION:-} ]]; then
    say "$s: DONE, skipped"; continue
  fi
  say "$s -> $D"
  if [ -n "${DRY:-}" ]; then (source "$P/stages/$s.sh"; stage); continue; fi
  mkdir -p "$D"; rm -f "$D/DONE"
  echo "$s start $(date +%m-%d_%H:%M)" >> "$OUT/status.txt"
  set +e
  (set -e; source "$P/stages/$s.sh"; stage) 2>&1 | tee -a "$D/run.log"
  rc=${PIPESTATUS[0]}
  set -e
  echo "$s rc=$rc $(date +%m-%d_%H:%M)" >> "$OUT/status.txt"
  if [ "$rc" = 0 ]; then touch "$D/DONE"; continue; fi
  say "$s failed, rc=$rc: $D/run.log"
  [ -n "${KEEP_GOING:-}" ] || exit 1
done
