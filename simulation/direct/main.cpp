// direct_sim [<memory fd> [<device heap fd>]]: the Borg module alone (arcilated, or Verilated as
// direct_sim_v) as the driver's device on stdin/stdout.
#include "direct_sim.h"
#include <cstdio>
#include <cstring>
#include <cstdlib>
#include <string>
#include <vector>
#include <unistd.h>
#include <cstddef>
#define _Static_assert static_assert   // the generated header is C
#include "borg_regs.h"
#undef _Static_assert

// The core's sticky faults: a branch whose condition differed between the quad's lanes, or an
// exec-mask stack over- or underflow. Either means a wrong result, so say so.
static void report_faults(DirectSim &sim) {
  uint32_t st = sim.mmio_read(offsetof(borg_gpu_t, status));
  if (st & STATUS_REG_T__BRANCH_DIVERGENT_bm) fprintf(stderr, "[direct] FAULT: divergent branch\n");
  if (st & STATUS_REG_T__EXEC_FAULT_bm)
    fprintf(stderr, "[direct] FAULT: exec mask stack over- or underflow\n");
}

// The bare device on stdin/stdout, standing in for the DRM render node.
//   'W' n32 (off32 val32)*n   register writes        'R' off32  -> val32
//   'M' off32 len32 data      memory write           'm' off32 len32 -> data
//   'P' off32 mask32 val32    -> val32 once (reg & mask) == val, or after 200M cycles
//   'V' addr32 val32          -> the word at addr once it is at least val (a fence's sequence
//                                number, (int32)(word - val) >= 0), or after 200M cycles
//   'S'                       -> one byte once everything before it is done
static bool rd(void *p, size_t n) {
  uint8_t *b = (uint8_t *)p;
  while (n) { ssize_t r = read(0, b, n); if (r <= 0) return false; b += r; n -= (size_t)r; }
  return true;
}
static void wr(const void *p, size_t n) {
  const uint8_t *b = (const uint8_t *)p;
  while (n) { ssize_t r = write(1, b, n); if (r <= 0) exit(0); b += r; n -= (size_t)r; }
}
// The memories may be the driver's: the private one and the device heap (memfds, -1: the
// process's own).
static int raw_loop(DirectSim &sim) {
  for (uint8_t c; rd(&c, 1);) {
    uint32_t a[2];
    if (c == 'W') {
      uint32_t n;
      if (!rd(&n, 4)) return 0;
      for (uint32_t i = 0; i < n; i++) { if (!rd(a, 8)) return 0; sim.mmio_write(a[0], a[1]); }
    } else if (c == 'R') {
      if (!rd(a, 4)) return 0;
      uint32_t v = sim.mmio_read(a[0]);
      wr(&v, 4);
    } else if (c == 'M') {
      if (!rd(a, 8)) return 0;
      std::vector<uint8_t> d(a[1]);
      if (!rd(d.data(), a[1])) return 0;
      for (uint32_t i = 0; i < a[1]; i += 4) {
        uint32_t w; memcpy(&w, &d[i], 4); sim.w32(a[0] + i, w);
      }
    } else if (c == 'm') {
      if (!rd(a, 8)) return 0;
      std::vector<uint8_t> d(a[1]);
      for (uint32_t i = 0; i < a[1]; i += 4) {
        uint32_t w = sim.r32(a[0] + i); memcpy(&d[i], &w, 4);
      }
      wr(d.data(), d.size());
    } else if (c == 'P') {   // poll: offset, mask, value; answers once (reg & mask) == value, or
                             // after 200M cycles
      uint32_t q[3];
      if (!rd(q, 12)) return 0;
      uint32_t v;
      const auto until = sim.cycles + 200000000ull;
      while (((v = sim.mmio_read(q[0])) & q[1]) != q[2] && sim.cycles < until)
        ;
      wr(&v, 4);
    } else if (c == 'V') {
      if (!rd(a, 8)) return 0;
      uint32_t v;
      const auto until = sim.cycles + 200000000ull;
      while ((int32_t)((v = sim.r32(a[0])) - a[1]) < 0 && sim.cycles < until)
        for (int i = 0; i < 64; i++) sim.tick();
      wr(&v, 4);
    } else if (c == 'S') {
      uint8_t ok = 1;
      wr(&ok, 1);
    } else return 1;
  }
  return 0;
}
static int run_raw(int mem_fd, int heap_fd) {
  DirectSim sim(mem_fd, heap_fd);
  int r = raw_loop(sim);
  report_faults(sim);
  if (sim.progress)
    fprintf(stderr, "[direct %d] total %llu cycles\n", (int)getpid(),
            (unsigned long long)sim.cycles);
  return r;
}

int main(int argc, char **argv) {
  if (argc <= 3 && (argc < 2 || std::string(argv[1]).rfind("--", 0) != 0))
    return run_raw(argc > 1 ? atoi(argv[1]) : -1, argc > 2 ? atoi(argv[2]) : -1);
  fprintf(stderr, "usage: %s [<memory fd> [<heap fd>]]\n", argv[0]);
  return 1;
}
