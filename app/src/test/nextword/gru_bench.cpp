// One-layer character GRU. Reads the raw FP32 parameter order exported by
// latent.py.
#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <numeric>
#include <vector>
using namespace std;
constexpr int K = 96, W = 48, V = 1536;
struct Model {
  float emb[4096][W], wi[3 * K][W], wh[3 * K][K], bi[3 * K], bh[3 * K],
      out[V][K], bias[V];
};
static Model m;
static_assert(sizeof(m) == 387648 * 4);
using State = array<float, K>;
template <int n> float dot(const float (&a)[n], const float *b) {
  float s = 0;
  for (int j = 0; j < n; ++j)
    s += a[j] * b[j];
  return s;
}
float sigma(float x) { return 1 / (1 + expf(-x)); }
void step(State &h, int c) {
  State next;
  for (int j = 0; j < K; ++j) {
    auto input = [&](int k) { return dot(m.wi[k], m.emb[c]) + m.bi[k]; };
    auto recurrent = [&](int k) { return dot(m.wh[k], h.data()) + m.bh[k]; };
    const float r = sigma(input(j) + recurrent(j));
    const float z = sigma(input(j + K) + recurrent(j + K));
    const float n = tanhf(input(j + 2 * K) + r * recurrent(j + 2 * K));
    next[j] = (1 - z) * n + z * h[j];
  }
  h = next;
}
using Scores = array<float, V>;
array<int, 12> classify(const State &h, Scores &s) {
  for (int i = 0; i < V; ++i)
    s[i] = dot(m.out[i], h.data()) + m.bias[i];
  float peak = *max_element(s.begin(), s.end()), total = 0;
  for (auto &v : s)
    total += (v = expf(v - peak));
  for (auto &v : s)
    v /= total;
  array<int, V> ids;
  iota(ids.begin(), ids.end(), 0);
  array<int, 12> top;
  partial_sort_copy(ids.begin(), ids.end(), top.begin(), top.end(),
                    [&](int a, int b) { return s[a] > s[b]; });
  return top;
}
#ifndef MIO_GRU_LIBRARY
int main(int argc, char **argv) {
  if (argc != 2)
    return 1;
  auto *fp = fopen(argv[1], "rb");
  if (!fp || fread(&m, sizeof(m), 1, fp) != 1 || fgetc(fp) != EOF)
    return 2;
  fclose(fp);
  Scores s;
  State h{};
  for (int j = 1; j <= 12; ++j)
    step(h, j);
  for (int i : classify(h, s))
    printf("%d:%.9f ", i, s[i]);
  puts("");
  double sum = 0;
  for (int n : {1, 4, 12, 32}) {
    vector<double> times;
    times.reserve(2000);
    for (int t = 0; t < 2100; ++t) {
      auto start = chrono::steady_clock::now();
      if (n != 1)
        h.fill(0);
      for (int j = 0; j < n; ++j)
        step(h, (t * 31 + j * 379) % 4096);
      auto best = classify(h, s);
      for (int id : best)
        sum += s[id] * (id + 1);
      auto duration =
          chrono::duration<double, milli>(chrono::steady_clock::now() - start)
              .count();
      if (t >= 100)
        times.push_back(duration);
    }
    sort(times.begin(), times.end());
    printf("n=%d p50=%.4f p95=%.4f p99=%.4f max=%.4f ms\n", n, times[999],
           times[1899], times[1979], times.back());
  }
  printf("checksum %.6f\n", sum);
}
#endif
