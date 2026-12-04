# Paths and tools of the measurement pipeline (run.sh); each can be set in the environment or as
# KEY=VALUE on run.sh's command line.
: "${TAG:=paper-freeze-1}"
: "${OUT:=/mnt/work/paper-run/$TAG}"
: "${BORG_REPO:=$HOME/work/Borg}"
: "${MESA_REPO:=$BORG_REPO/mesa}"
: "${DEVSHELL:=$BORG_REPO}"
: "${VIVADO:=/opt/Xilinx/2026.1/Vivado/bin/vivado}"
: "${CTS_BUILD:=/mnt/work/cts-1471-fix2-build}"
: "${CTS_SRC:=/mnt/work/src/VK-GL-CTS-1.4.7.1-fix}"
: "${VKQUAKE:=$HOME/src/vkQuake}"
: "${VKCUBE:=$BORG_REPO/Vulkan-Tools/build/cube/vkcube}"
: "${GF180_LIB:=$BORG_REPO/asic/wafer.space/gf180mcu/gf180mcuD/libs.ref/\
gf180mcu_fd_sc_mcu7t5v0/lib/gf180mcu_fd_sc_mcu7t5v0__tt_025C_3v30.lib}"
# The captured vkQuake passes (passes/<pass>/, frames.txt) and the memhash tool.
: "${QUAKE_CAPTURE:=/mnt/work/paper-cycles/freeze/workloads/quake}"
: "${ABLATIONS:=$(dirname "${BASH_SOURCE[0]}")/ablations.txt}"
: "${LOCKS:=/mnt/work/paper-run/.locks}"
: "${JOBS:=4}"
: "${MEM_FREE_GB:=10}"
: "${QUAKE_SECONDS:=600}"
: "${QUAKE_SKIP:=60}"
: "${CTS_LIMIT:=1800}"
SRC=$OUT/src
DEQP=$CTS_BUILD/external/vulkancts/modules/vulkan
export TAG OUT SRC BORG_REPO MESA_REPO VIVADO CTS_BUILD CTS_SRC DEQP VKQUAKE VKCUBE GF180_LIB \
  QUAKE_CAPTURE LOCKS JOBS MEM_FREE_GB CTS_LIMIT
