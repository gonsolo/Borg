# Paths and tools of the measurement pipeline (run.sh); each can be set in the environment, as
# KEY=VALUE on run.sh's command line or in PAPER_CONFIG, a local shell file sourced first.
: "${PAPER_CONFIG:=$HOME/.config/borg-paper.sh}"
# shellcheck source=/dev/null
[ ! -e "$PAPER_CONFIG" ] || source "$PAPER_CONFIG"
: "${TAG:=paper-freeze-1}"
: "${BORG_REPO:=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"
: "${RUNS:=$BORG_REPO/out/paper-run}"
: "${OUT:=$RUNS/$TAG}"
: "${MESA_REPO:=$BORG_REPO/mesa}"
: "${DEVSHELL:=$BORG_REPO}"
: "${VIVADO:=vivado}"
: "${CORE_MHZ:=50}"       # the board's core clock (NexysLinkTop coreMHz)
# Required for the CTS stages: a VK-GL-CTS build and its source tree (mustpass lists).
: "${CTS_BUILD:=}"
: "${CTS_SRC:=}"
# Required for board-quake: a vkQuake checkout with build/vkquake and run-borg.sh.
: "${VKQUAKE:=}"
: "${VKCUBE:=$BORG_REPO/Vulkan-Tools/build/cube/vkcube}"
: "${GF180_LIB:=$BORG_REPO/asic/wafer.space/gf180mcu/gf180mcuD/libs.ref/\
gf180mcu_fd_sc_mcu7t5v0/lib/gf180mcu_fd_sc_mcu7t5v0__tt_025C_3v30.lib}"
# area-tech: the standard-cell libraries and SRAM macro LEFs of the other technologies.
: "${TECHS:=ihp asap7 asap7-qn}"
: "${IHP_PDK:=}"          # ihp-sg13g2 of the IHP open PDK (libs.ref/sg13g2_{stdcell,sram})
: "${ASAP7_LIBS:=}"       # unpacked asap7sc7p5t RVT TT nldm .lib files (AO INVBUF OA SEQ SIMPLE)
: "${ASAP7_SRAM_LEF:=}"   # asap7_sram_0p0/generated/LEF
: "${GF180_SRAM_LEF:=$BORG_REPO/asic/wafer.space/gf180mcu/gf180mcuD/libs.ref/\
gf180mcu_fd_ip_sram/lef}"
: "${BOARD_ABLATIONS:=}"  # optional: "<base|ablation> <board cycles per frame>" lines
# Required for vkQuake replays: the captured passes (passes/<pass>/, frames.txt, memhash).
: "${QUAKE_CAPTURE:=}"
: "${ABLATIONS:=$(dirname "${BASH_SOURCE[0]}")/ablations.txt}"
: "${LOCKS:=$RUNS/.locks}"
: "${JOBS:=4}"
: "${MEM_FREE_GB:=10}"
: "${QUAKE_SECONDS:=600}"
: "${QUAKE_SKIP:=60}"
: "${CTS_LIMIT:=1800}"
: "${LATENCIES:=2 6 12 24 96}"
SRC=$OUT/src
DEQP=$CTS_BUILD/external/vulkancts/modules/vulkan
export TAG OUT SRC BORG_REPO MESA_REPO VIVADO CTS_BUILD CTS_SRC DEQP VKQUAKE VKCUBE GF180_LIB \
  QUAKE_CAPTURE LOCKS JOBS MEM_FREE_GB CTS_LIMIT
