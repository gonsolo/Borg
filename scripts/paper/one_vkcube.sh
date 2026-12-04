#!/usr/bin/env bash
# one_vkcube.sh <sim> <set dir> <W> <H>: the unmodified Khronos vkcube, first frame, on borgvk
# (MESA_ROOT) and the simulator: tl/vkcube/vkcubeWxH.tl, img/vkcubeWxH.ppm; prints
# "<exit> vkcubeWxH".
S=$1; O=$2; w=$3; h=$4; n=vkcube${w}x${h}
P=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
# shellcheck source=lib.sh
source "$P/lib.sh"
mkdir -p "$O/tl/vkcube" "$O/img" "$O/logs/vkcube"
vk_env "${MESA_ROOT:-$SRC/mesa}"
export BORGVK_SIM_DIRECT=$S DIRECT_TIMELINE=$O/tl/vkcube/$n.tl BORGVK_DUMP_PPM=$O/img/$n.ppm
# vkcube's own exit status: xvfb-run's clean-up can fail after a good run.
rc=$O/logs/vkcube/$n.rc; echo 124 > "$rc"
timeout "${LIMIT:-3600}" xvfb-run -a -s "-screen 0 640x480x24 -nolisten tcp" \
  sh -c '"$0" "$@"; echo $? > "'"$rc"'"' "$VKCUBE" \
  --wsi xcb --suppress_popups --c 1 --width "$w" --height "$h" > "$O/logs/vkcube/$n.log" 2>&1
echo "$(cat "$rc") $n"
