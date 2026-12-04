#!/usr/bin/env bash
# quake_board.sh <bitstream> <out dir> <seconds> <W> <H>: vkQuake e1m1 on the board with
# BORGVK_PERF (GPU cycles per pass in its [perf] lines): <out dir>/run.log, time-stamped.
set -u
B=$1; O=$2; T=$3; export W=$4 H=$5
P=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
# shellcheck source=lib.sh
source "$P/lib.sh"
host=$SRC/borg/fpga/nexysvideo/host
mkdir -p "$O"
"$host/board_reload.sh" "$B" > "$O/reload.log" 2>&1 || exit 1
vk_env "$SRC/mesa"
export SDL_VIDEODRIVER=x11 SDL_VIDEO_DRIVER=x11 SDL_AUDIODRIVER=dummy SDL_AUDIO_DRIVER=dummy
export BORGVK_HW=1 BORG_HW_RAW=$host/borg_ftdi BORGVK_PERF=1
export BORGVK_SHADOW=0:0 BORGVK_SHADOW_SIM=$SIM BORGVK_SHADOW_OUT=$O/shadow
timeout -s INT "$T" "$VKQUAKE/run-borg.sh" +nomonsters 1 +viewsize 120 +crosshair 0 2>&1 \
  | awk '{ print strftime("%H:%M:%S"), $0; fflush() }' > "$O/run.log"
