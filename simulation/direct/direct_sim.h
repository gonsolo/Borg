// Direct simulator core: the arcilated Borg module plus the host-side models
// around it -- a register-bus master and a flat DRAM behind the GPU memory port.
// No CPU, no firmware: whoever calls mmio_write()/mmio_read() is the driver.
#pragma once
#ifdef DIRECT_VERILATOR
// The Verilated model (make direct_sim_v): the same ports, with BorgDebug.trace's printfs.
#include "VBorgDirectSimTop.h"
struct BorgDirectSimTop {
  VBorgDirectSimTop view;
  void eval() { view.eval(); }
};
#elif defined(DIRECT_LINK)
// Borg behind the board's HostLink (make link_sim): the harness feeds the protocol's bytes.
#include "arc_link.h"
using BorgDirectSimTop = BorgLinkSimTop;
#else
#include "arc.h"
#endif
#include "borg_layout.h"
#include "geo_counts.h"
#include <cstdint>
#include <cstdio>
#include <vector>
#include <algorithm>
#include <cstdlib>
#include <cstring>
#include <sys/mman.h>
#include <unistd.h>

class DirectSim {
public:
  // GPU addresses: the private memory (BORG_SIM_MEM_BYTES) at 0, the device heap at
  // BORG_DEVICE_BASE.
  static constexpr uint32_t MEM_BYTES = BORG_DEVICE_BASE + BORG_DEVICE_BYTES;

  BorgDirectSimTop model;
  uint8_t *mem;   // MEM_BYTES; the process's own, or mappings shared with the driver
  uint64_t cycles = 0;
  uint64_t nrd = 0, nwr = 0;
  uint32_t last_rd = 0, last_wr = 0;
  std::vector<uint32_t> region_rd = std::vector<uint32_t>(MEM_BYTES >> 16);
  const bool progress = getenv("DIRECT_PROGRESS") != nullptr;
  uint32_t trace_lo = 0, trace_hi = 0;   // DIRECT_TRACE=lo:hi (hex): log the GPU's reads in
                                         // [lo, hi)

  // DIRECT_TIMELINE=file[:N]: per window of N cycles (default 64) in which anything runs, how many
  // cycles each unit was busy or waiting, then the state machines, tile and draw at its end.
  // scripts/timeline.py turns the file into a Perfetto trace and a flame graph.
  enum { T_BUSY, T_CORE, T_FLUSH, T_DMA, T_MEM, T_ISSUED, T_WREG, T_WBRANCH, T_WDRAIN, T_WEMPTY,
         T_WUNIT,
         T_ACT0, T_ISS0 = T_ACT0 + 4, T_TEXREQ = T_ISS0 + 4, T_TEX1, T_COUNTS = T_TEX1 + 8 };
  // quads, empty, vs, writes, blends: event counts in the window (the cost model's inputs).
  struct TimelineRec {
    uint64_t cycle; uint16_t n[T_COUNTS]; uint32_t fsm, tile, draw;
    uint16_t quads, empty, vs, writes, blends;
  };
  FILE *tl = nullptr;
#ifndef DIRECT_LINK
  GeoCounts *geo = getenv("DIRECT_COUNTS") ? new GeoCounts(getenv("DIRECT_COUNTS")) : nullptr;
#endif
  uint32_t tl_window = 64, tl_left = 0;
  TimelineRec tl_rec{};

  // Latencies, in cycles, between a GPU request and its `ready` pulse.  The SoC's
  // controller takes about this long per word through the SDRAM backend.
  uint32_t read_latency  = 6;
  uint32_t write_latency = 3;
  uint32_t jitter = 0;
  uint64_t jseed = 1;
  uint32_t extra() {
    if (!jitter) return 0;
    jseed = jseed * 6364136223846793005ull + 1442695040888963407ull;
    return (uint32_t)(jseed >> 33) % (jitter + 1);
  }

  explicit DirectSim(int shared_fd = -1, int device_fd = -1) {
    const int prot = PROT_READ | PROT_WRITE;
    mem = (uint8_t *)mmap(nullptr, MEM_BYTES, prot, MAP_PRIVATE | MAP_ANONYMOUS | MAP_NORESERVE,
                          -1, 0);
    if (mem == MAP_FAILED) { perror("[direct] mmap"); exit(1); }
    if ((shared_fd >= 0 &&
         mmap(mem, BORG_SIM_MEM_BYTES, prot, MAP_SHARED | MAP_FIXED, shared_fd, 0) == MAP_FAILED) ||
        (device_fd >= 0 && mmap(mem + BORG_DEVICE_BASE, BORG_DEVICE_BYTES, prot,
                                MAP_SHARED | MAP_FIXED, device_fd, 0) == MAP_FAILED)) {
      perror("[direct] mmap");
      exit(1);
    }
    auto &v = model.view;
    v.clk = 0; v.rst_n = 0;
#ifdef DIRECT_LINK
    v.in_valid = 0; v.out_ready = 0;
#else
    v.mmio_req_valid = 0; v.mmio_resp_ready = 1;
    v.gpu_ready = 0; v.gpu_waccept = 0; v.gpu_data = 0; v.gpu_rvalid = 0;
#endif
    model.eval();
    for (int i = 0; i < 8; i++) edge();
    v.rst_n = 1;
    for (int i = 0; i < 4; i++) edge();
    if (const char *t = getenv("DIRECT_TRACE")) sscanf(t, "%x:%x", &trace_lo, &trace_hi);
    // DIRECT_LATENCY=read:write (cycles): how long the memory takes; 0:0 is the test harness's.
    if (const char *t = getenv("DIRECT_LATENCY")) sscanf(t, "%u:%u", &read_latency, &write_latency);
    // DIRECT_JITTER=n[:seed]: each access waits up to n cycles more, as DDR3 refresh and the
    // board's arbitration do; the seed makes a run repeatable.
    if (const char *t = getenv("DIRECT_JITTER"))
      sscanf(t, "%u:%llu", &jitter, (unsigned long long *)&jseed);
    if (const char *t = getenv("DIRECT_TIMELINE")) {
      char path[4096];
      snprintf(path, sizeof path, "%s", t);
      if (char *c = strrchr(path, ':')) { tl_window = std::max(1, atoi(c + 1)); *c = 0; }
      tl_window = std::min<uint32_t>(tl_window, 65535);
      if (!(tl = fopen(path, "wb"))) { perror("[direct] DIRECT_TIMELINE"); exit(1); }
      tl_left = tl_window;
    }
  }
  ~DirectSim() {
    if (tl) fclose(tl);
#ifndef DIRECT_LINK
    delete geo;
#endif
  }

  // --- memory (host side) ---
  uint32_t r32(uint32_t a) const {
    a &= MEM_BYTES - 1;
    return (uint32_t)mem[a] | ((uint32_t)mem[a + 1] << 8) |
           ((uint32_t)mem[a + 2] << 16) | ((uint32_t)mem[a + 3] << 24);
  }
  void w32(uint32_t a, uint32_t d) {
    a &= MEM_BYTES - 1;
    mem[a] = d; mem[a + 1] = d >> 8; mem[a + 2] = d >> 16; mem[a + 3] = d >> 24;
  }
  void w16(uint32_t a, uint16_t d) {
    a &= MEM_BYTES - 1;
    mem[a] = d; mem[a + 1] = d >> 8;
  }

  // --- clocking ---
  void edge() {
    auto &v = model.view;
    v.clk = 1; model.eval();
    v.clk = 0; model.eval();
    cycles++;
#ifndef DIRECT_LINK
    if (tl) timeline_sample();
    if (geo) geo->sample(model.view);
#endif
    if (progress && (cycles & ((1u << 22) - 1)) == 0) {
      fprintf(stderr, "[direct %d] %llu Mcycles: %llu reads (last %07x), %llu writes (last %07x)\n",
              (int)getpid(), (unsigned long long)(cycles >> 20), (unsigned long long)nrd, last_rd,
              (unsigned long long)nwr, last_wr);
      for (int k = 0; k < 4; k++) {
        size_t m = 0;
        for (size_t r = 1; r < region_rd.size(); r++) if (region_rd[r] > region_rd[m]) m = r;
        if (!region_rd[m]) break;
        fprintf(stderr, "  %07zx: %u reads\n", m << 16, region_rd[m]);
        region_rd[m] = 0;
      }
      std::fill(region_rd.begin(), region_rd.end(), 0);
      nrd = nwr = 0;
    }
  }

#ifndef DIRECT_LINK
  // One cycle: let the GPU-port slave look at the settled outputs, set its
  // inputs, then take the clock edge.
  void tick() {
    auto &v = model.view;
    // The outputs are settled: every path here ends in an eval() with the clock low, and
    // whoever changes an input afterwards (mmio()) evaluates before it reads an output.
    v.gpu_ready = 0;
    v.gpu_waccept = 0;
    v.gpu_rvalid = 0;
    switch (gstate) {
    case IDLE:
      if (v.gpu_wr) {
        gaddr = v.gpu_addr & (MEM_BYTES - 1);
        nwr++; last_wr = gaddr;
        w16(gaddr, (uint16_t)v.gpu_wdata);          // first word, as the SoC backend does
        uint32_t n = v.gpu_wlen;
        if (n > 1) { grem = n - 1; gaddr += 2; v.gpu_waccept = 1; gstate = SAMPLE; }
        else       { gdelay = write_latency + extra(); gstate = DELAY; }
        gread = false;
      } else if (v.gpu_req) {
        gaddr = v.gpu_addr & (MEM_BYTES - 1);
        nrd++; last_rd = gaddr; region_rd[gaddr >> 16]++;
        gdata = r32(gaddr);
        if (trace_lo <= gaddr && gaddr < trace_hi)
          fprintf(stderr, "[mem] rd %07x = %08x\n", gaddr, gdata);
        grem = v.gpu_rlen > 1 ? v.gpu_rlen - 1 : 0;   // a burst's words after this one
        gdelay = read_latency + extra(); gread = true; gstate = DELAY;
      }
      break;
    case SAMPLE:  // wdata now holds the word the master advanced to
      w16(gaddr, (uint16_t)v.gpu_wdata);
      gaddr += 2;
      if (--grem > 0) v.gpu_waccept = 1;
      else { gdelay = write_latency + extra(); gstate = DELAY; }
      break;
    case DELAY:
      if (gdelay-- == 0) {
        if (gread) v.gpu_data = gdata;
        if (gread && grem) { v.gpu_rvalid = 1; gaddr += 4; gdata = r32(gaddr); grem--; gdelay = 0; }
        else { v.gpu_ready = 1; gstate = IDLE; }
      }
      break;
    }
    edge();   // the rising-edge eval sees the inputs just set
  }

  // --- register bus ---
  // Single outstanding transaction, like the SoC's peripheral port.
  uint32_t mmio(uint32_t addr, bool write, uint32_t data) {
    auto &v = model.view;
    v.mmio_req_valid = 1; v.mmio_req_addr = addr & 0x3FF; v.mmio_req_write = write;
    v.mmio_req_size = 2; v.mmio_req_data = data; v.mmio_resp_ready = 1;
    uint32_t guard = 0;
    for (;;) {
      model.eval();
      bool fire = v.mmio_req_ready;
      tick();
      if (fire) break;
      if (++guard > 100000000) { fprintf(stderr, "[direct] mmio req stuck @%x\n", addr); break; }
    }
    v.mmio_req_valid = 0;
    guard = 0;
    for (;;) {
      model.eval();
      if (v.mmio_resp_valid) { uint32_t d = v.mmio_resp_data; tick(); return d; }
      tick();
      if (++guard > 100000000) {
        fprintf(stderr, "[direct] mmio resp stuck @%x\n", addr); return 0;
      }
    }
  }
  void mmio_write(uint32_t addr, uint32_t d) { mmio(addr, true, d); }
  uint32_t mmio_read(uint32_t addr) { return mmio(addr, false, 0); }
#endif

private:
#ifndef DIRECT_LINK
  void timeline_sample() {
    auto &v = model.view;
    auto &n = tl_rec.n;
    const uint32_t is = v.trace_issue, fsm = v.trace_fsm;
    n[T_BUSY] += v.trace_busy;
    tl_rec.quads += v.trace_quads;
    tl_rec.empty += v.trace_empty;
    tl_rec.vs += v.trace_vs;
    tl_rec.writes += v.trace_write;
    tl_rec.blends += v.trace_blend;
    n[T_CORE] += fsm >> 22 & 1;
    n[T_FLUSH] += fsm >> 21 & 1;
    n[T_DMA] += fsm >> 20 & 1;
    n[T_MEM] += gstate != IDLE;
    for (int k = 0; k < 6; k++) n[T_ISSUED + k] += is >> (14 - k) & 1;
    const uint32_t kind = is >> 6 & 3;
    n[T_ACT0 + kind] += is >> 5 & 1;
    n[T_ISS0 + kind] += is >> 14 & 1;
    n[T_TEXREQ] += is >> 4 & 1;
    if (uint32_t ph = is & 15; ph >= 1 && ph <= 8) n[T_TEX1 + ph - 1]++;
    if (--tl_left) return;
    tl_left = tl_window;
    if (n[T_BUSY] | n[T_CORE] | n[T_FLUSH] | n[T_DMA]) {
      tl_rec.cycle = cycles; tl_rec.fsm = fsm; tl_rec.tile = v.trace_tile;
      tl_rec.draw = v.trace_draw;
      fwrite(&tl_rec, sizeof tl_rec, 1, tl);
    }
    tl_rec = TimelineRec{};
  }
#endif
  enum { IDLE, SAMPLE, DELAY } gstate = IDLE;
  uint32_t gaddr = 0, grem = 0, gdelay = 0, gdata = 0;
  bool gread = false;
};
