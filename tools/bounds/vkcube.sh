#!/usr/bin/env bash
# vkcube's first frame on direct_sim with DIRECT_TIMELINE and DIRECT_COUNTS, in Xvfb.
#   vkcube.sh <outdir> <width> <height>    env: SIM, MESA_BUILD, VKCUBE, BORGC_NO_BLEND
R="$(cd "$(dirname "$0")/../.." && pwd)"; O=$(realpath -m "$1"); n=vkcube$2x$3
SIM=${SIM:-$R/simulation/direct/direct_sim}; MESA_BUILD=${MESA_BUILD:-$R/mesa/build-borg}
VKCUBE=${VKCUBE:-$HOME/work/Borg/Vulkan-Tools/build/cube/vkcube}
mkdir -p "$O/tl" "$O/counts" "$O/logs" "$O/img"
rm -f "$O/counts/$n.counts"
libdir() { pkg-config --variable=libdir "$1"; }
export LD_LIBRARY_PATH="$(libdir vulkan):$(libdir wayland-client):$(libdir libdrm):\
$(libdir xcb):$(libdir x11-xcb):$(libdir xshmfence):$(libdir xcb-keysyms):$(libdir expat):\
$(libdir libzstd):$(dirname "$(g++ -print-file-name=libstdc++.so.6)")"
export VK_DRIVER_FILES=$MESA_BUILD/src/borg/vulkan/borg_devenv_icd.x86_64.json
export BORGVK_SIM_DIRECT=$SIM DIRECT_TIMELINE=$O/tl/$n.tl DIRECT_COUNTS=$O/counts/$n.counts
export BORGVK_DUMP_PPM=$O/img/$n.ppm
env -u DISPLAY -u WAYLAND_DISPLAY timeout "${LIMIT:-1800}" xvfb-run -a \
  -s "-screen 0 640x480x24" "$VKCUBE" --wsi xcb --suppress_popups --c 1 --width "$2" \
  --height "$3" > "$O/logs/$n.log" 2>&1
echo "exit $? $n"
