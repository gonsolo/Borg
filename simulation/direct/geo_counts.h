// DIRECT_COUNTS=file: per draw, vertex shader runs against unique vertices and FIFO cache misses;
// per triangle class, setup, binning and Pass 2 work, and how much of the binning and Pass 2 falls
// on tiles outside the box of the triangle clipped to the view volume (what a clipper bins).
// Appends a "draw" line per draw and a cumulative "class" block whenever the sequencer stops.
#pragma once
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <deque>
#include <unordered_set>
#include <vector>

class GeoCounts {
public:
  // inside: every W > 0 and 0 <= Z <= W; crossing: every W > 0, some Z outside;
  // behind-boxed: some W <= 0, setup_clipped; behind-full: some W <= 0, binned over the grid.
  enum { INSIDE, CROSSING, BEHIND_BOXED, BEHIND_FULL, CLASSES };
  static constexpr const char *NAMES[CLASSES] = {"inside", "crossing", "behind-boxed",
                                                 "behind-full"};
  static constexpr int FIFOS[2] = {16, 32};

  explicit GeoCounts(const char *path) : f(fopen(path, "a")) {
    if (!f) { perror("[direct] DIRECT_COUNTS"); exit(1); }
    fprintf(f, "# draw runs unique miss16 miss32 allhit16 allhit32 vswait\n");
  }
  ~GeoCounts() { fclose(f); }

  template <class V> void sample(const V &v) {
    cyc++;
    if (v.trace_draw_start) { end_draw(); binning = false; }
    if (v.trace_vs) vs_run({v.trace_vs_idx_0, v.trace_vs_idx_1, v.trace_vs_idx_2},
                           v.trace_vs_inst);
    d.vswait += v.trace_vs_wait;
    if (v.trace_setup) {
      Tri &t = tris[v.trace_setup_tri];
      const uint32_t c[12] = {v.trace_clip_0, v.trace_clip_1, v.trace_clip_2, v.trace_clip_3,
                              v.trace_clip_4, v.trace_clip_5, v.trace_clip_6, v.trace_clip_7,
                              v.trace_clip_8, v.trace_clip_9, v.trace_clip_10, v.trace_clip_11};
      for (int i = 0; i < 12; i++) t.clip[i / 4][i % 4] = fl(c[i]);
      t.start = cyc;
    }
    auto done = [&](bool on, uint32_t k) { if (on) tris[k].cycles = cyc - tris[k].start; };
    done(v.trace_setup_done_0, v.trace_done_tri_0);
    done(v.trace_setup_done_1, v.trace_done_tri_1);
    if (v.trace_tri) triangle(v);

    const Tri &bt = tris[cur];
    Cls &b = cls[bt.cls];
    const bool bin_out = !bt.holds(v.trace_bin_xy);
    b.tiles += v.trace_bin_tile;
    b.pairs += v.trace_bin_pair;
    b.tiles_out += v.trace_bin_tile && bin_out;
    b.pairs_out += v.trace_bin_pair && bin_out;
    if (binning && (v.trace_fsm >> 16 & 15) != 0) { b.bin++; b.bin_out += bin_out; }
    const uint32_t ph = v.trace_fsm & 15;
    if (ph == 2 || ph == 10 || ph == 11) {   // Pass 2's tiles (scripts/timeline.py)
      const Tri &pt = tris[v.trace_p2_tri];
      Cls &p = cls[pt.cls];
      const uint32_t is = v.trace_issue;
      const int out = !pt.holds(v.trace_p2_xy);
      p.p2[out]++;
      if (is >> 5 & 1) p.p2_act[out][is >> 6 & 3]++;
      p.p2_quads[out] += v.trace_quads;
      p.p2_empty[out] += v.trace_empty;
    }
    if (busy && !v.trace_busy) { end_draw(); total(); }
    busy = v.trace_busy;
  }

private:
  struct Draw {
    uint64_t runs = 0, unique = 0, miss[2] = {}, allhit[2] = {}, vswait = 0;
  };
  // A triangle: clip coordinates, setup run, class and its clipped box in tiles of the window.
  struct Tri {
    float clip[3][4] = {};
    uint64_t start = 0, cycles = 0;
    int cls = INSIDE;
    int32_t x0 = 0, x1 = -1, y0 = 0, y1 = -1;
    bool holds(uint32_t xy) const {
      const int32_t x = (xy & 0xFFFF) >> 2, y = xy >> 18;
      return x >= x0 && x <= x1 && y >= y0 && y <= y1;
    }
  };
  struct Cls {
    uint64_t tris = 0, skipped = 0, setup = 0, tiles = 0, tiles_out = 0, pairs = 0,
             pairs_out = 0, bin = 0, bin_out = 0, clip_tiles = 0, p2[2] = {}, p2_act[2][4] = {},
             p2_quads[2] = {}, p2_empty[2] = {};
  };
  FILE *f;
  uint64_t cyc = 0, draws = 0;
  Draw d, sum;
  std::unordered_set<uint64_t> seen;
  std::deque<uint64_t> fifo[2];
  std::vector<Tri> tris = std::vector<Tri>(65536);
  Cls cls[CLASSES];
  uint32_t cur = 0;
  bool busy = false, binning = false;   // binning: past the draw's bin clear

  static float fl(uint32_t u) { float x; memcpy(&x, &u, 4); return x; }

  void vs_run(const uint32_t (&idx)[3], uint32_t inst) {
    d.runs++;
    bool hit[2] = {true, true};
    for (uint32_t i : idx) {
      const uint64_t k = (uint64_t)inst << 32 | i;
      d.unique += seen.insert(k).second;
      for (int c = 0; c < 2; c++) {
        auto &q = fifo[c];
        if (std::find(q.begin(), q.end(), k) != q.end()) continue;
        hit[c] = false;
        d.miss[c]++;
        q.push_back(k);
        if ((int)q.size() > FIFOS[c]) q.pop_front();
      }
    }
    for (int c = 0; c < 2; c++) d.allhit[c] += hit[c];
  }

  void end_draw() {
    if (d.runs) {
      fprintf(f, "draw %llu %llu %llu %llu %llu %llu %llu\n", (unsigned long long)d.runs,
              (unsigned long long)d.unique, (unsigned long long)d.miss[0],
              (unsigned long long)d.miss[1], (unsigned long long)d.allhit[0],
              (unsigned long long)d.allhit[1], (unsigned long long)d.vswait);
      sum.runs += d.runs; sum.unique += d.unique; sum.vswait += d.vswait;
      for (int c = 0; c < 2; c++) { sum.miss[c] += d.miss[c]; sum.allhit[c] += d.allhit[c]; }
      draws++;
    }
    d = Draw{};
    seen.clear();
    fifo[0].clear(); fifo[1].clear();
  }

  template <class V> void triangle(const V &v) {
    cur = v.trace_tri_idx;
    binning = true;
    Tri &t = tris[cur];
    const auto &p = t.clip;
    bool behind = false, out = false;
    for (auto &q : p) { behind |= !(q[3] > 0); out |= !(q[2] >= 0 && q[2] <= q[3]); }
    const uint32_t fl4 = v.trace_tri_flags;   // culled, outside, boxed, setup_clipped
    const bool skipped = fl4 >> 2 & 3, boxed = fl4 >> 1 & 1;
    t.cls = !behind ? (out ? CROSSING : INSIDE) : (boxed ? BEHIND_BOXED : BEHIND_FULL);
    clip_box(t, {fl(v.trace_viewport_0), fl(v.trace_viewport_1), fl(v.trace_viewport_2),
                 fl(v.trace_viewport_3)},
             {v.trace_window_0, v.trace_window_1, v.trace_window_2, v.trace_window_3});
    Cls &b = cls[t.cls];
    b.tris++;
    b.skipped += skipped;
    b.setup += t.cycles;
    if (!skipped && t.x1 >= t.x0 && t.y1 >= t.y0)
      b.clip_tiles += (uint64_t)(t.x1 - t.x0 + 1) * (t.y1 - t.y0 + 1);
  }

  // The box of the triangle clipped to -W <= X, Y <= W, 0 <= Z <= W, in the window's tiles.
  static void clip_box(Tri &t, const float (&vp)[4], const uint32_t (&win)[4]) {
    std::vector<std::array<float, 4>> poly;
    for (auto &q : t.clip) poly.push_back({q[0], q[1], q[2], q[3]});
    auto dist = [](const std::array<float, 4> &q, int k) {
      switch (k) {
        case 0: return q[3] + q[0]; case 1: return q[3] - q[0];
        case 2: return q[3] + q[1]; case 3: return q[3] - q[1];
        case 4: return q[2];        default: return q[3] - q[2];
      }
    };
    for (int k = 0; k < 6 && !poly.empty(); k++) {
      std::vector<std::array<float, 4>> o;
      for (size_t i = 0; i < poly.size(); i++) {
        const auto &a = poly[i], &b = poly[(i + 1) % poly.size()];
        const float da = dist(a, k), db = dist(b, k);
        if (da >= 0) o.push_back(a);
        if ((da >= 0) != (db >= 0)) {
          const float s = da / (da - db);
          std::array<float, 4> m;
          for (int j = 0; j < 4; j++) m[j] = a[j] + s * (b[j] - a[j]);
          o.push_back(m);
        }
      }
      poly.swap(o);
    }
    float lx = INFINITY, hx = -INFINITY, ly = INFINITY, hy = -INFINITY;
    for (auto &q : poly) {
      if (!(q[3] > 0)) continue;
      const float x = vp[0] * q[0] / q[3] + vp[2], y = vp[1] * q[1] / q[3] + vp[3];
      lx = std::min(lx, x); hx = std::max(hx, x); ly = std::min(ly, y); hy = std::max(hy, y);
    }
    t.x0 = t.y0 = 0; t.x1 = t.y1 = -1;
    if (!(lx <= hx && ly <= hy)) return;
    auto range = [](float lo, float hi, float org, uint32_t n, int32_t &a, int32_t &b) {
      a = std::max(0L, (long)std::floor((lo - org) / 4));
      b = std::min((long)n - 1, (long)std::floor((hi - org) / 4));
    };
    range(lx - 1, hx + 1, win[0], win[2], t.x0, t.x1);   // a pixel for the box's rounding
    range(ly - 1, hy + 1, win[1], win[3], t.y0, t.y1);
  }

  void total() {
    fprintf(f, "total draws %llu runs %llu unique %llu miss16 %llu miss32 %llu allhit16 %llu "
            "allhit32 %llu vswait %llu\n", (unsigned long long)draws,
            (unsigned long long)sum.runs, (unsigned long long)sum.unique,
            (unsigned long long)sum.miss[0], (unsigned long long)sum.miss[1],
            (unsigned long long)sum.allhit[0], (unsigned long long)sum.allhit[1],
            (unsigned long long)sum.vswait);
    for (int k = 0; k < CLASSES; k++) {
      const Cls &b = cls[k];
      fprintf(f, "class %s tris %llu skipped %llu setup %llu tiles %llu tiles_out %llu "
              "pairs %llu pairs_out %llu bin %llu bin_out %llu clip_tiles %llu", NAMES[k],
              (unsigned long long)b.tris, (unsigned long long)b.skipped,
              (unsigned long long)b.setup, (unsigned long long)b.tiles,
              (unsigned long long)b.tiles_out, (unsigned long long)b.pairs,
              (unsigned long long)b.pairs_out, (unsigned long long)b.bin,
              (unsigned long long)b.bin_out, (unsigned long long)b.clip_tiles);
      for (int o = 0; o < 2; o++) {
        const char *s = o ? "_out" : "";
        fprintf(f, " p2%s %llu frag%s %llu vert%s %llu setupact%s %llu raster%s %llu "
                "quads%s %llu empty%s %llu", s, (unsigned long long)b.p2[o], s,
                (unsigned long long)b.p2_act[o][0], s, (unsigned long long)b.p2_act[o][1], s,
                (unsigned long long)b.p2_act[o][2], s, (unsigned long long)b.p2_act[o][3], s,
                (unsigned long long)b.p2_quads[o], s, (unsigned long long)b.p2_empty[o]);
      }
      fprintf(f, "\n");
    }
    fflush(f);
  }
};
