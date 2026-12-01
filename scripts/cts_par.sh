#!/usr/bin/env bash
# Run a pattern of Vulkan CTS cases on N parallel deqp-vk workers.
#
#   JOBS=12 scripts/cts_par.sh 'dEQP-VK.pipeline.monolithic.sampler.view_type.1d.*'
#
# MUSTPASS=1.0.2.6 restricts the run to the cases of that Khronos CTS release's mustpass
# list (the Vulkan 1.0 conformance set), mapped to today's case names; without it every
# case the current CTS has under the pattern runs, extension variants included.
#
# MUSTPASS_GROUPS=1 (with MUSTPASS) runs every case of this CTS in the groups the list touches
# (name depth MUSTPASS_GROUP_DEPTH, default 4), for groups that were restructured since.
#
# MUSTPASS_NATIVE=1 with VK_GL_CTS pointing at a checkout of that same release (e.g.
# ~/src/VK-GL-CTS-1.0.2.6): the names are used as listed, no mapping or intersection.
#
# FRACTION=I,N runs fraction I of N of this CTS's mustpass as deqp-vk splits it for a conformance
# submission (the mandatory info cases in every fraction), with the submission's logging options;
# the pattern is a label.
#
# PASS_DB=file remembers passing cases: cases listed in it are not run again (and are
# counted as Pass), new passes are appended.  It is cleared only by hand (PASS_DB_RESET=1).
#
# STOP_ON_FAIL=1: no new chunk after one with a failure, timeout or crash ($OUT/STOP names it).
#
# On the board (BORG_HW_RAW, JOBS=1): BOARD_RESET="fpga/nexysvideo/host/board_reload.sh <bit>"
# loads the bitstream again after a chunk that timed out or lost cases (log: $OUT/board_resets.txt).
#
# The cases are run in small chunks taken from a queue by JOBS workers, each chunk a
# scripts/cts_one.sh --list run with its own scratch dir ($OUT/run_cNNNNN); chunk wall times
# (slowest first) are in $OUT/chunk_times.txt, the summary and a per-case result table land in
# $OUT/summary.txt and $OUT/results.txt.  Same env overrides as cts_one.sh (VK_GL_CTS,
# MESA_ROOT ...); OUT here is the parent directory.
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
VK_GL_CTS="${VK_GL_CTS:-$HOME/src/VK-GL-CTS-1.4.7.1}"
OUT="${OUT:-/tmp/borg-cts-par}"
JOBS="${JOBS:-$(nproc)}"
DEQP_DIR="$VK_GL_CTS/build/external/vulkancts/modules/vulkan"
[[ $# -eq 1 ]] || { sed -n 2,6p "$0"; exit 2; }
# CASELIST=file: run exactly the cases in that file (one per line); the pattern is a label.
rm -rf "$OUT"; mkdir -p "$OUT"

if [[ -n "${CASELIST:-}" ]]; then
  sort -u "$CASELIST" > "$OUT/all.txt"
elif [[ -n "${FRACTION:-}" ]]; then
  M="$VK_GL_CTS/external/vulkancts/mustpass/main"
  ( cd "$OUT" && "$DEQP_DIR/deqp-vk" --deqp-caselist-file="$M/vk-default.txt" \
      --deqp-fraction="$FRACTION" \
      --deqp-fraction-mandatory-caselist-file="$M/vk-fraction-mandatory-tests.txt" \
      --deqp-runmode=txt-caselist --deqp-archive-dir="$DEQP_DIR" >/dev/null 2>&1 ) || true
  sed -n 's/^TEST: //p' "$OUT"/*cases.txt | grep -E '^dEQP-VK\.' > "$OUT/all.txt" || true
  export DEQP_ARGS="--deqp-log-images=disable --deqp-log-shader-sources=disable"
elif [[ -n "${MUSTPASS_NATIVE:-}" ]]; then
  # VK_GL_CTS is a checkout of the very release whose mustpass list is wanted: use the
  # names as listed.
  rx="^$(printf '%s' "$1" | sed -e 's/[.]/\\./g' -e 's/[*]/.*/g')\$"
  ver="$(ls "$VK_GL_CTS"/external/vulkancts/mustpass | { grep -E '^[0-9]' || true; } |
    sort -V | tail -1)"
  if [[ -n "$ver" ]]; then
    git -C "$VK_GL_CTS" show "HEAD:external/vulkancts/mustpass/$ver/vk-default.txt" \
      | grep -E "$rx" | sort -u > "$OUT/all.txt" || true
  else   # current CTS: vk-default.txt names the group files, some in subdirectories
    ( cd "$VK_GL_CTS"/external/vulkancts/mustpass/main && cat $(cat vk-default.txt) ) \
      | grep -E "$rx" | sort -u > "$OUT/all.txt" || true
  fi
else
  # Expand the pattern to case names (deqp writes <archive>-cases.txt in its cwd).
  ( cd "$OUT" && "$DEQP_DIR/deqp-vk" --deqp-case="$1" --deqp-runmode=txt-caselist \
      --deqp-archive-dir="$DEQP_DIR" >/dev/null 2>&1 ) || true
  LIST="$(ls "$OUT"/*cases.txt 2>/dev/null | head -1 || true)"
  [[ -n "$LIST" ]] || { echo "could not expand '$1'" >&2; exit 1; }
  sed -n 's/^TEST: //p' "$LIST" | grep -E '^dEQP-VK\.' > "$OUT/all.txt" || true
fi
if [[ -n "${MUSTPASS:-}" && -z "${MUSTPASS_NATIVE:-}" ]]; then
  # The mustpass file of that release, names as they were then; the pipeline group has
  # since gained a ".monolithic." level.  Keep what matches the pattern and still exists.
  rx="^$(printf '%s' "$1" | sed -e 's/[.]/\\./g' -e 's/[*]/.*/g')\$"
  git -C "$VK_GL_CTS" show \
    "vulkan-cts-$MUSTPASS:external/vulkancts/mustpass/${MUSTPASS%.*}/vk-default.txt" \
    | sed 's/^dEQP-VK\.pipeline\./dEQP-VK.pipeline.monolithic./' \
    | grep -E "$rx" | sort -u > "$OUT/mustpass.txt" || true
  if [[ -n "${MUSTPASS_GROUPS:-}" ]]; then
    # Later CTS releases restructured many groups, so names no longer match: take every case
    # of this CTS that lies in a group (first MUSTPASS_GROUP_DEPTH name fields) the list touches.
    awk -F. -v d="${MUSTPASS_GROUP_DEPTH:-4}" \
      'function g(n,  i,s){s=$1;for(i=2;i<=d;i++)s=s"."$i;return s}
      NR==FNR{k[g($0)]=1;next} (g($0) in k)' "$OUT/mustpass.txt" <(sort -u "$OUT/all.txt") \
      > "$OUT/all_mp.txt"
    echo "mustpass $MUSTPASS by group (depth ${MUSTPASS_GROUP_DEPTH:-4}): $(wc -l \
      < "$OUT/mustpass.txt") listed, $(wc -l < "$OUT/all_mp.txt") cases in their groups"
  else
    sort -u "$OUT/all.txt" | comm -12 - "$OUT/mustpass.txt" > "$OUT/all_mp.txt"
    echo "mustpass $MUSTPASS: $(wc -l < "$OUT/mustpass.txt") listed, $(wc -l \
      < "$OUT/all_mp.txt") exist in this CTS"
  fi
  mv "$OUT/all_mp.txt" "$OUT/all.txt"
fi
# Remembered passes: cases in PASS_DB are skipped until the file is cleared (PASS_DB_RESET=1,
# or delete it).  Nothing invalidates it automatically, so clear it after driver changes you
# want re-verified, and do a full run before any claim.
cached=0
if [[ -n "${PASS_DB:-}" ]]; then
  if [[ -n "${PASS_DB_RESET:-}" || ! -f "$PASS_DB" ]]; then
    echo "# manual: delete this file or set PASS_DB_RESET=1 to forget the passes" > "$PASS_DB"
  fi
  tail -n +2 "$PASS_DB" | sort -u > "$OUT/known_pass.txt"
  sort -u "$OUT/all.txt" > "$OUT/all_sorted.txt"
  comm -12 "$OUT/all_sorted.txt" "$OUT/known_pass.txt" > "$OUT/cached_pass.txt"
  comm -23 "$OUT/all_sorted.txt" "$OUT/known_pass.txt" > "$OUT/all.txt"
  cached=$(wc -l < "$OUT/cached_pass.txt")
  echo "$cached cases passed before with this driver: skipped"
fi
total=$(wc -l < "$OUT/all.txt")

# A queue of small chunks, taken by JOBS workers as they become free: a slow case holds up
# only its own chunk, never a fixed share of the list. The list is shuffled (fixed seed) so
# cheap and expensive cases mix. CHUNK overrides the chunk size.
shuf --random-source=<(yes) "$OUT/all.txt" > "$OUT/shuffled.txt"
CHUNK="${CHUNK:-$(( (total + JOBS * 8 - 1) / (JOBS * 8) ))}"
(( CHUNK < 1 )) && CHUNK=1
(( CHUNK > 50 )) && CHUNK=50
echo "$total cases, $JOBS workers, chunks of $CHUNK"
mkdir -p "$OUT/chunks"
[[ $total -gt 0 ]] && split -l "$CHUNK" -d -a 5 "$OUT/shuffled.txt" "$OUT/chunks/c"
run_chunk() {   # $1 = chunk file; its run directory is named after it
  local d="$OUT/run_$(basename "$1")"
  [[ -e "$OUT/STOP" ]] && return 255   # xargs starts no further chunk
  local t0=$(date +%s)
  CTS_PAR_WORKER=1 OUT="$d" timeout -k 10 "${TMO:-900}" \
    "$HERE/cts_one.sh" --list "$1" > "$d.log" 2>&1
  local rc=$?
  echo $rc > "$d.rc"
  echo "$(( $(date +%s) - t0 )) $(basename "$1") $(wc -l < "$1")" >> "$OUT/chunk_times.txt"
  # A board that timed out or lost cases may hang: BOARD_RESET brings it back for the next chunk.
  local ran=$(grep -cE '^  (Pass|Fail|NotSupported|QualityWarning|CompatibilityWarning|'\
'InternalError|ResourceError)( |$)' "$d/deqp.log" 2>/dev/null)
  if [[ -n "${BOARD_RESET:-}" ]] && { [[ $rc != 0 ]] || (( ${ran:-0} < $(wc -l < "$1") )); }; then
    echo "$(basename "$1") rc $rc: $($BOARD_RESET 2>&1 | tail -1)" >> "$OUT/board_resets.txt"
  fi
  if [[ -n "${STOP_ON_FAIL:-}" ]] && { [[ $rc != 0 ]] || (( ${ran:-0} < $(wc -l < "$1") )) ||
       grep -qE '^  (Fail|InternalError|ResourceError)( |$)' "$d/deqp.log"; }; then
    echo "$(basename "$1") rc $rc" > "$OUT/STOP"
    return 255
  fi
  # With DIRECT_PROGRESS: the chunk's simulated cycles, and cts_one's exit status (124: timeout).
  if [[ -n "${DIRECT_PROGRESS:-}" ]]; then
    echo "$(awk '$3 == "total" {c += $4} END {print c + 0}' "$d/deqp.log" 2>/dev/null) \
$(basename "$1") $(cat "$d.rc")" \
      >> "$OUT/chunk_cycles.txt"
  fi
}
export -f run_chunk; export OUT HERE
collect() {     # per-case results of the run directories given
  for d in "$@"; do
    [[ -f "$d/deqp.log" ]] || continue
    awk '/^Test case \x27/{c=$3; gsub(/\x27|\.\.$/,"",c)}
         /^  (Pass|Fail|NotSupported|QualityWarning|CompatibilityWarning|InternalError|'\
'ResourceError|Crash|Timeout)( |$)/ \
           {print $1, c, substr($0, index($0,$2))}' "$d/deqp.log"
  done
}
start=$(date +%s)
: > "$OUT/chunk_times.txt"; : > "$OUT/chunk_cycles.txt"
find "$OUT/chunks" -type f -name 'c*' 2>/dev/null | sort |
  xargs -r -P "$JOBS" -I{} bash -c 'run_chunk {}' || true
collect "$OUT"/run_c* > "$OUT/results.txt"
# A one-case chunk that hit the limit has its answer: a second run would only hit it again.
for rc in "$OUT"/run_c*.rc; do
  [[ "$(cat "$rc")" == 124 || "$(cat "$rc")" == 137 ]] || continue
  chunk="$OUT/chunks/$(basename "${rc%.rc}" | sed s/^run_//)"
  [[ "$(wc -l < "$chunk")" == 1 ]] || continue
  grep -q " $(cat "$chunk") " "$OUT/results.txt" ||
    echo "Timeout $(cat "$chunk") (time limit)" >> "$OUT/results.txt"
done
# A crash takes the rest of its chunk with it: run the cases that have no result one by one.
awk '{print $2}' "$OUT/results.txt" | sort -u > "$OUT/have.txt"
sort -u "$OUT/all.txt" | comm -23 - "$OUT/have.txt" > "$OUT/missing.txt"
if [[ -s "$OUT/missing.txt" && ! -e "$OUT/STOP" ]]; then
  echo "$(wc -l < "$OUT/missing.txt") cases without a result (a crash in their chunk): run singly"
  mkdir -p "$OUT/singles"
  split -l 1 -d -a 5 "$OUT/missing.txt" "$OUT/singles/s"
  find "$OUT/singles" -type f -name 's*' | sort |
    TMO="${CASE_TIMEOUT:-120}" xargs -r -P "$JOBS" -I{} \
      bash -c 'TMO='"${CASE_TIMEOUT:-120}"' run_chunk {}'
  collect "$OUT"/run_s* >> "$OUT/results.txt"
  awk '{print $2}' "$OUT/results.txt" | sort -u > "$OUT/have.txt"
  comm -23 "$OUT/missing.txt" "$OUT/have.txt" |
    awk '{print "Crash", $1, "(no result)"}' >> "$OUT/results.txt"
  for rc in "$OUT"/run_s*.rc; do   # a single that hit the time limit is a Timeout, not a Crash
    [[ "$(cat "$rc")" == 124 || "$(cat "$rc")" == 137 ]] || continue
    c=$(cat "$OUT/singles/$(basename "${rc%.rc}" | sed s/^run_//)")
    sed -i "s|^Crash $c (no result)|Timeout $c (time limit)|" "$OUT/results.txt"
  done
  for rc in "$OUT"/run_s*.rc; do   # a single that ended cleanly without running: the case is not
                                   # in the tree
    [[ "$(cat "$rc")" == 0 ]] || continue
    c=$(cat "$OUT/singles/$(basename "${rc%.rc}" | sed s/^run_//)")
    sed -i "s|^Crash $c (no result)|NotPresent $c (not in the test tree on this device)|" \
      "$OUT/results.txt"
  done
fi
elapsed=$(( $(date +%s) - start ))
sort -rn "$OUT/chunk_times.txt" -o "$OUT/chunk_times.txt"    # slowest chunks first

if [[ -n "${PASS_DB:-}" ]]; then
  awk '$1=="Pass"{print $2}' "$OUT/results.txt" >> "$PASS_DB"
  awk '{print "Pass", $1, "(cached)"}' "$OUT/cached_pass.txt" >> "$OUT/results.txt"
fi
{
  echo "pattern: $1   cases: $((total + cached))   (run: $total, cached passes: $cached)   \
workers: $JOBS   wall: ${elapsed}s"
  awk '{n[$1]++} END{for (k in n) printf "%-22s %d\n", k, n[k]}' "$OUT/results.txt" | sort
} | tee "$OUT/summary.txt"
