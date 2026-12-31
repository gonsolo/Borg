# Helpers of run.sh and the stages. DRY=1 prints each command instead of running it.
P=${P:-$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)}

die() { echo "error: $*" >&2; exit 1; }
say() { echo "[$(date +%m-%d_%H:%M)] $*"; }
q() { printf '%q ' "$@"; }

# x cmd...: run a command (DRY: print it).
x() { if [ -n "${DRY:-}" ]; then echo "  $(q "$@")"; else "$@"; fi; }
# xl log cmd...: run a command with its output in log.
xl() {
  local log=$1; shift
  if [ -n "${DRY:-}" ]; then echo "  $(q "$@")> $log"; return; fi
  "$@" > "$log" 2>&1 || failed $? "$log" "$@"
}
# xin dir log cmd...: xl in another directory.
xin() {
  local dir=$1 log=$2; shift 2
  if [ -n "${DRY:-}" ]; then echo "  (cd $dir && $(q "$@")> $log)"; return; fi
  (cd "$dir" && "$@") > "$log" 2>&1 || failed $? "$log" "$@"
}
failed() { local r=$1 log=$2; shift 2; echo "failed, rc=$r: $(q "$@")(log $log)" >&2; return "$r"; }
# Mill fails on a first invocation now and then and passes on an immediate retry.
retry2() { "$@" || "$@"; }
nicex() { nice -n 19 ionice -c3 "$@"; }

need() { [ -n "${DRY:-}" ] || for f; do [ -e "$f" ] || die "missing: $f"; done; }

# Wait until MEM_FREE_GB of memory are available (big yosys and Vivado runs).
memok() {
  [ -n "${DRY:-}" ] && { echo "  # wait for ${MEM_FREE_GB} GB available memory"; return; }
  while [ "$(awk '/^MemAvailable/ {print int($2 / 1048576)}' /proc/meminfo)" -lt \
          "$MEM_FREE_GB" ]; do sleep 60; done
}

# lock board|vivado: one board or Vivado job of this pipeline at a time, and none of another.
lock() {
  local pat v=LOCKED_$1
  [ -z "${!v:-}" ] || return 0
  case $1 in
    board) pat='borg_ftdi|openFPGALoader' ;;   # simulator runs use deqp-vk and vkquake too
    vivado) pat='vivado' ;;
  esac
  [ -n "${DRY:-}" ] && { echo "  # lock $1; pgrep -x '$pat' must be empty"; return; }
  mkdir -p "$LOCKS"
  exec {LOCKFD}> "$LOCKS/$1"
  flock -n "$LOCKFD" || die "$1 is in use by another pipeline stage"
  ! pgrep -x "$pat" > /dev/null || die "$1 busy: $(pgrep -a -x "$pat" | head -3)"
  printf -v "$v" 1
}

# wt repo dir ref: a detached worktree of ref; an existing one must be at ref.
wt() {
  local repo=$1 dir=$2 ref=$3 want
  want=$(git -C "$repo" rev-parse "$ref^{commit}") || die "no $ref in $repo"
  if [ -e "$dir/.git" ]; then
    [ "$(git -C "$dir" rev-parse HEAD)" = "$want" ] || die "$dir is not at $ref"
  else
    x git -c submodule.recurse=false -C "$repo" worktree add --detach "$dir" "$want"
  fi
}

# peakrdl borg-checkout: PeakRDL-chisel of the checkout as a link to BORG_REPO's (same commit).
peakrdl() {
  local pk
  pk=$(git -C "$BORG_REPO" rev-parse "$2:PeakRDL-chisel")
  [ "$(git -C "$BORG_REPO/PeakRDL-chisel" rev-parse HEAD)" = "$pk" ] \
    || die "$BORG_REPO/PeakRDL-chisel is not at $pk, the commit $2 records"
  [ -L "$1/PeakRDL-chisel" ] && return
  x rmdir "$1/PeakRDL-chisel"
  x ln -s "$BORG_REPO/PeakRDL-chisel" "$1/PeakRDL-chisel"
}

# area_main borg-checkout: the Default area emitter, copied in for a tag from before it.
area_main() {
  local m=asic/wafer/src/BorgDefaultAreaMain.scala
  [ -e "$1/$m" ] || x cp "$P/../../$m" "$1/$m"
}

# mesa_build root: the borgvk build in root/build-borg (root/../out = the Borg checkout's out).
mesa_build() {
  local m=$1 log=$2
  [ -e "$m/build-borg/build.ninja" ] ||
    xl "$log.meson" meson setup "$m/build-borg" "$m" -Dbuildtype=debugoptimized \
      -Dplatforms=x11,wayland -Dvulkan-drivers=borg -Dgallium-drivers= -Dcpp_rtti=false \
      -Dtools=drm-shim -Dvideo-codecs=all_free
  xl "$log" ninja -C "$m/build-borg"
}

# The Vulkan loader and borgvk of mesa root $1.
vk_env() {
  local m=$1 l
  l=$(for p in vulkan wayland-client libdrm xcb x11-xcb xshmfence xcb-keysyms expat libzstd; do
        pkg-config --variable=libdir "$p"; done | tr '\n' ':')
  export LD_LIBRARY_PATH="$l$(dirname "$(g++ -print-file-name=libstdc++.so.6)")"
  export VK_DRIVER_FILES=$m/build-borg/src/borg/vulkan/borg_devenv_icd.x86_64.json
  export VK_LOADER_LAYERS_DISABLE="~implicit~"
}

# versions dir [file...]: commits, tools and the sha256 of the given files.
versions() {
  local d=$1; shift
  [ -n "${DRY:-}" ] && { echo "  # versions -> $d/versions.txt"; return; }
  {
    echo "tag $TAG"
    for r in "$SRC/borg" "$SRC/mesa" "$CTS_SRC" "$P"; do
      [ -e "$r" ] || continue
      echo "$r $(git -C "$r" rev-parse HEAD 2> /dev/null)"
      git -C "$r" status --porcelain --ignore-submodules=all 2> /dev/null | head -20 | sed 's/^/  /'
    done
    for t in yosys firtool arcilator verilator meson rustc; do
      if command -v $t > /dev/null; then echo "$t $($t --version 2>&1 | tr -s ' \n' ' ')"; fi
    done
    if [ -x "$VIVADO" ]; then echo "vivado $("$VIVADO" -version 2>/dev/null | head -1)"; fi
    for f in "$SRC/borg/flake.lock" "$@"; do if [ -e "$f" ]; then sha256sum "$f"; fi; done
  } > "$d/versions.txt" 2>&1
}

SIM=$SRC/borg/simulation/direct/direct_sim
DRIVER=$SRC/mesa/build-borg/src/borg/vulkan/libvulkan_borg.so
