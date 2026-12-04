# workloads: simulator cycles of the common set (CTS cases, vkcube sizes, vkQuake replays) on the
# TAG's direct_sim and borgvk: the baseline every ablation and the cost model compare with.
stage() {
  need "$SIM" "$DRIVER"
  MESA_ROOT=$SRC/mesa "$P/set.sh" "$SIM" "$D" "${PARTS:-cts vkcube quake}"
  versions "$D" "$SIM" "$DRIVER" "$VKCUBE" "$DEQP/deqp-vk"
}
