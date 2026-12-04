#!/usr/bin/env bash
# one_cts.sh <sim> <set dir> <case>: one CTS case on borgvk (MESA_ROOT) and the simulator, timeline
# tl/cts/<case>.tl; prints "<result> <case>".
S=$1; O=$2; c=$3; M=${MESA_ROOT:-$SRC/mesa}
mkdir -p "$O/tl/cts" "$O/logs/cts" "$O/scratch/$c"
L=$O/logs/cts/$c.log
(
  cd "$DEQP" || exit 1
  l=$(pkg-config --variable=libdir vulkan)
  export LD_LIBRARY_PATH=$l${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}
  export VK_DRIVER_FILES=$M/build-borg/src/borg/vulkan/borg_devenv_icd.x86_64.json
  export VK_LOADER_LAYERS_DISABLE="~implicit~" BORGVK_SIM_DIRECT=$S DIRECT_TIMELINE=$O/tl/cts/$c.tl
  LD_PRELOAD=$M/build-borg/src/borg/drm/libborg_drm_shim.so timeout "${CTS_LIMIT:-1800}" \
    ./deqp-vk --deqp-case="$c" --deqp-log-filename="$O/scratch/$c/result.qpa"
) > "$L" 2>&1
r=none
grep -qE 'Passed: +1/1' "$L" && r=Pass
grep -qE 'Failed: +1/1' "$L" && r=Fail
grep -qE 'Not supported: +1/1' "$L" && r=NotSupported
grep -qE 'Warnings: +1/1' "$L" && r=Warning
echo "$r $c"; rm -rf "${O:?}/scratch/$c"
