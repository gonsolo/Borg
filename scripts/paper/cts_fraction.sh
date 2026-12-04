#!/usr/bin/env bash
# cts_fraction.sh <bitstream> <fraction 0..15> <out dir>: one of the 16 fractions of the
# conformance run on the board, one deqp-vk process with the options
# external/vulkancts/README.md requires. STOP_ON_BAD=1 (default) ends the fraction at its first
# bad result. Writes deqp.log, the .qpa, rc and result (ok or bad).
set -u
B=$1; I=$2; O=$3; N=16; M=${MESA_ROOT:-$SRC/mesa}
host=$SRC/borg/fpga/nexysvideo/host; mp=$CTS_SRC/external/vulkancts/mustpass/main
BAD='^  (Fail|Crash|InternalError|ResourceError|Timeout)[ (]'
mkdir -p "$O"
if ! "$host/board_reload.sh" "$B" > "$O/reload.log" 2>&1; then
  echo "rc reload" > "$O/rc"; echo bad > "$O/result"; exit 1
fi
export BORGVK_HW=1 BORG_HW_RAW=$host/borg_ftdi
l=$(pkg-config --variable=libdir vulkan)
export LD_LIBRARY_PATH=$l${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}
export VK_DRIVER_FILES=$M/build-borg/src/borg/vulkan/borg_devenv_icd.x86_64.json
export VK_LOADER_LAYERS_DISABLE="~implicit~"
cd "$DEQP" || exit 1
LD_PRELOAD=$M/build-borg/src/borg/drm/libborg_drm_shim.so ./deqp-vk \
  --deqp-caselist-file="$mp/vk-default.txt" --deqp-fraction="$I,$N" \
  --deqp-fraction-mandatory-caselist-file="$mp/vk-fraction-mandatory-tests.txt" \
  --deqp-log-images=disable --deqp-log-shader-sources=disable \
  --deqp-log-filename="$O/TestResults-x86_64-$I-of-$N.qpa" > "$O/deqp.log" 2>&1 &
p=$!
while kill -0 $p 2> /dev/null; do
  sleep 30
  [ "${STOP_ON_BAD:-1}" = 1 ] && grep -qE "$BAD" "$O/deqp.log" && kill $p
done
wait $p; rc=$?
echo "rc $rc $(date +%F' '%T)" > "$O/rc"
if [ $rc = 0 ] && ! grep -qE "$BAD" "$O/deqp.log"; then r=ok; else r=bad; fi
echo $r > "$O/result"
[ $r = ok ]
