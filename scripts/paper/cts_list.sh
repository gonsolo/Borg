#!/usr/bin/env bash
# cts_list.sh <bitstream> <case list> <out dir>: a list of CTS cases on the board, one deqp-vk
# process (to recheck the bad cases of a fraction before rerunning it). Needs the setup stage;
# TAG and OUT as for run.sh.
set -u
# shellcheck source=config.sh
source "$(dirname "${BASH_SOURCE[0]}")/config.sh"
B=$1; L=$(realpath "$2"); O=$(realpath -m "$3"); M=${MESA_ROOT:-$SRC/mesa}
host=$SRC/borg/fpga/nexysvideo/host
mkdir -p "$O"
! pgrep -x 'borg_ftdi|deqp-vk|openFPGALoader|vkquake' > /dev/null || { echo "board busy"; exit 1; }
"$host/board_reload.sh" "$B" > "$O/reload.log" 2>&1 || exit 1
export BORGVK_HW=1 BORG_HW_RAW=$host/borg_ftdi
l=$(pkg-config --variable=libdir vulkan)
export LD_LIBRARY_PATH=$l${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}
export VK_DRIVER_FILES=$M/build-borg/src/borg/vulkan/borg_devenv_icd.x86_64.json
export VK_LOADER_LAYERS_DISABLE="~implicit~"
cd "$DEQP" || exit 1
LD_PRELOAD=$M/build-borg/src/borg/drm/libborg_drm_shim.so ./deqp-vk --deqp-caselist-file="$L" \
  --deqp-log-images=disable --deqp-log-shader-sources=disable \
  --deqp-log-filename="$O/r.qpa" > "$O/deqp.log" 2>&1
echo "rc $?" > "$O/rc"
