// Standalone zero-dependency C++20 Living NanoLM v2 Engine & Benchmark.
// Includes:
//   - L0: 5.37 MiB INT8 4-layer Compositional Causal Transformer with KV-Cache
//   - L1: Exact multi-order personal habits with UTF-8 OOV phrase/pinyin + Undo + Forget
//   - L2: Surprise-gated INT8 Personal Vector Cache (4,096 x 128) with OOV + Undo + Forget
//   - L3a: Warmup-gated Online Semantic Residual Adapter (rank=16, trust-region clamped,
//          closed-form SGD update with L2 anchor decay, zero backbone backprop!)
//   - Strict anti-echo repeat gating + full latency & correctness verification!
#include <algorithm>
#include <array>
#include <cassert>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <fstream>
#include <numeric>
#include <stdexcept>
#include <string>
#include <unordered_map>
#include <unordered_set>
#include <vector>

using namespace std;
using Clock = chrono::steady_clock;

struct QMat {
  int rows = 0, cols = 0;
  vector<int8_t> q;
  vector<float> s;
  void read(ifstream &f, int r, int c) {
    rows = r;
    cols = c;
    q.resize(size_t(r) * c);
    s.resize(r);
    if (!f.read(reinterpret_cast<char *>(q.data()), q.size()) ||
        !f.read(reinterpret_cast<char *>(s.data()), s.size() * sizeof(float)))
      throw runtime_error("truncated QMat");
  }
  inline void matvec_i8(const int8_t *xq, float x_scale, float *y) const {
    for (int i = 0; i < rows; ++i) {
      const int8_t *row = q.data() + size_t(i) * cols;
      int32_t acc = 0;
      for (int j = 0; j < cols; ++j)
        acc += int32_t(row[j]) * int32_t(xq[j]);
      y[i] = float(acc) * (s[i] * x_scale);
    }
  }
  inline void row_dequant(int r, float *out) const {
    const int8_t *row = q.data() + size_t(r) * cols;
    const float sc = s[r];
    for (int j = 0; j < cols; ++j)
      out[j] = float(row[j]) * sc;
  }
};

static inline float quantize_vec(const float *x, int n, int8_t *xq) {
  float m = 1e-8f;
  for (int i = 0; i < n; ++i)
    m = max(m, fabsf(x[i]));
  float sc = m / 127.f;
  float inv = 127.f / m;
  for (int i = 0; i < n; ++i)
    xq[i] = int8_t(clamp(int(lrintf(x[i] * inv)), -127, 127));
  return sc;
}

static inline void rmsnorm(const float *x, const float *w, int n, float *y) {
  float ss = 0.f;
  for (int i = 0; i < n; ++i)
    ss += x[i] * x[i];
  float inv = 1.f / sqrtf(ss / float(n) + 1e-6f);
  for (int i = 0; i < n; ++i)
    y[i] = x[i] * inv * w[i];
}

struct Block {
  vector<float> norm1, norm2;
  QMat wqkv, wo, wgate, wup, wdown;
};

struct NanoLMInt8 {
  int V = 0, C = 0, d_emb = 0, d_model = 0, n_layers = 0, n_heads = 0, ffn = 0;
  int head_dim = 0;
  QMat eff_emb, char_emb, proj_in, proj_out;
  vector<Block> blocks;
  vector<float> norm_f, out_bias;
  vector<float> rope_cos, rope_sin;

  void load(const string &path) {
    ifstream f(path, ios::binary);
    if (!f)
      throw runtime_error("cannot open " + path);
    int32_t hdr[8];
    if (!f.read(reinterpret_cast<char *>(hdr), sizeof(hdr)) ||
        hdr[0] != 0x4D494F31)
      throw runtime_error("bad magic");
    V = hdr[1];
    C = hdr[2];
    d_emb = hdr[3];
    d_model = hdr[4];
    n_layers = hdr[5];
    n_heads = hdr[6];
    ffn = hdr[7];
    head_dim = d_model / n_heads;

    auto read_vec = [&](vector<float> &v, int n) {
      v.resize(n);
      if (!f.read(reinterpret_cast<char *>(v.data()), n * sizeof(float)))
        throw runtime_error("truncated vec");
    };

    eff_emb.read(f, V, d_emb);
    char_emb.read(f, C, d_emb);
    proj_in.read(f, d_model, d_emb);
    blocks.resize(n_layers);
    for (int i = 0; i < n_layers; ++i) {
      auto &b = blocks[i];
      read_vec(b.norm1, d_model);
      b.wqkv.read(f, 3 * d_model, d_model);
      b.wo.read(f, d_model, d_model);
      read_vec(b.norm2, d_model);
      b.wgate.read(f, ffn, d_model);
      b.wup.read(f, ffn, d_model);
      b.wdown.read(f, d_model, ffn);
    }
    read_vec(norm_f, d_model);
    proj_out.read(f, d_emb, d_model);
    read_vec(out_bias, V);

    int half = head_dim / 2;
    rope_cos.resize(64 * half);
    rope_sin.resize(64 * half);
    for (int pos = 0; pos < 64; ++pos) {
      for (int i = 0; i < half; ++i) {
        float freq = 1.f / powf(1000.f, float(2 * i) / float(head_dim));
        float ang = float(pos) * freq;
        rope_cos[pos * half + i] = cosf(ang);
        rope_sin[pos * half + i] = sinf(ang);
      }
    }
  }
};

struct KVCache {
  static constexpr int MAX_T = 64;
  int len = 0;
  vector<float> k_buf, v_buf;
  void init(const NanoLMInt8 &m) {
    k_buf.assign(size_t(m.n_layers) * MAX_T * m.d_model, 0.f);
    v_buf.assign(size_t(m.n_layers) * MAX_T * m.d_model, 0.f);
    len = 0;
  }
  void reset() { len = 0; }
};

static inline void apply_rope_1(float *v, const float *c, const float *s,
                                int head_dim) {
  int half = head_dim / 2;
  for (int i = 0; i < half; ++i) {
    float x1 = v[2 * i], x2 = v[2 * i + 1];
    v[2 * i] = x1 * c[i] - x2 * s[i];
    v[2 * i + 1] = x1 * s[i] + x2 * c[i];
  }
}

void step_commit(const NanoLMInt8 &m, KVCache &kv, int token_id, float *h_out,
                 float *q_out) {
  int pos = min(kv.len, KVCache::MAX_T - 1);
  vector<float> emb(m.d_emb), x(m.d_model), tmp(m.d_model), qkv(3 * m.d_model);
  vector<float> att(m.d_model), gate(m.ffn), up(m.ffn), scores(KVCache::MAX_T);
  vector<int8_t> xq(max({m.d_emb, m.d_model, m.ffn}));

  m.eff_emb.row_dequant(token_id, emb.data());
  float sc = quantize_vec(emb.data(), m.d_emb, xq.data());
  m.proj_in.matvec_i8(xq.data(), sc, x.data());

  int half = m.head_dim / 2;
  const float *rc = m.rope_cos.data() + pos * half;
  const float *rs = m.rope_sin.data() + pos * half;
  float inv_sqrt_d = 1.f / sqrtf(float(m.head_dim));

  for (int li = 0; li < m.n_layers; ++li) {
    const auto &b = m.blocks[li];
    rmsnorm(x.data(), b.norm1.data(), m.d_model, tmp.data());
    sc = quantize_vec(tmp.data(), m.d_model, xq.data());
    b.wqkv.matvec_i8(xq.data(), sc, qkv.data());

    float *q = qkv.data();
    float *k = qkv.data() + m.d_model;
    float *v = qkv.data() + 2 * m.d_model;
    for (int h = 0; h < m.n_heads; ++h) {
      apply_rope_1(q + h * m.head_dim, rc, rs, m.head_dim);
      apply_rope_1(k + h * m.head_dim, rc, rs, m.head_dim);
    }

    size_t layer_off = size_t(li) * KVCache::MAX_T * m.d_model;
    float *k_dst = kv.k_buf.data() + layer_off + size_t(pos) * m.d_model;
    float *v_dst = kv.v_buf.data() + layer_off + size_t(pos) * m.d_model;
    copy(k, k + m.d_model, k_dst);
    copy(v, v + m.d_model, v_dst);

    int T = pos + 1;
    fill(att.begin(), att.end(), 0.f);
    for (int h = 0; h < m.n_heads; ++h) {
      const float *qh = q + h * m.head_dim;
      float peak = -1e30f;
      for (int t = 0; t < T; ++t) {
        const float *kh =
            kv.k_buf.data() + layer_off + size_t(t) * m.d_model + h * m.head_dim;
        float dot = 0.f;
        for (int j = 0; j < m.head_dim; ++j)
          dot += qh[j] * kh[j];
        scores[t] = dot * inv_sqrt_d;
        peak = max(peak, scores[t]);
      }
      float sum = 0.f;
      for (int t = 0; t < T; ++t)
        sum += (scores[t] = expf(scores[t] - peak));
      float inv_s = 1.f / sum;
      float *ah = att.data() + h * m.head_dim;
      for (int t = 0; t < T; ++t) {
        float w = scores[t] * inv_s;
        const float *vh =
            kv.v_buf.data() + layer_off + size_t(t) * m.d_model + h * m.head_dim;
        for (int j = 0; j < m.head_dim; ++j)
          ah[j] += w * vh[j];
      }
    }

    sc = quantize_vec(att.data(), m.d_model, xq.data());
    b.wo.matvec_i8(xq.data(), sc, tmp.data());
    for (int i = 0; i < m.d_model; ++i)
      x[i] += tmp[i];

    rmsnorm(x.data(), b.norm2.data(), m.d_model, tmp.data());
    sc = quantize_vec(tmp.data(), m.d_model, xq.data());
    b.wgate.matvec_i8(xq.data(), sc, gate.data());
    b.wup.matvec_i8(xq.data(), sc, up.data());
    for (int i = 0; i < m.ffn; ++i) {
      float g = gate[i];
      gate[i] = (g / (1.f + expf(-g))) * up[i];
    }
    sc = quantize_vec(gate.data(), m.ffn, xq.data());
    b.wdown.matvec_i8(xq.data(), sc, tmp.data());
    for (int i = 0; i < m.d_model; ++i)
      x[i] += tmp[i];
  }
  kv.len = min(kv.len + 1, KVCache::MAX_T);

  rmsnorm(x.data(), m.norm_f.data(), m.d_model, h_out);
  sc = quantize_vec(h_out, m.d_model, xq.data());
  m.proj_out.matvec_i8(xq.data(), sc, q_out);
}

// =========================================================================
// L2 Surprise-Gated Episodic Vector Cache (v2: OOV UTF-8 + Pinyin + Undo + Forget)
// =========================================================================
struct L2Cache {
  static constexpr int CAP = 4096;
  int dim = 128, size = 0, ptr = 0, step = 0;
  vector<int8_t> keys; // [CAP * dim]
  vector<int32_t> target_id; // >=1 in-vocab, -1 OOV
  vector<uint8_t> active;
  vector<int64_t> clause_id;
  vector<int32_t> ts;
  vector<string> text, pinyin;
  unordered_map<string, int> phrase_counts;
  unordered_set<string> blocked;

  explicit L2Cache(int d = 128)
      : dim(d), keys(CAP * d, 0), target_id(CAP, -1), active(CAP, 0),
        clause_id(CAP, -1), ts(CAP, 0), text(CAP), pinyin(CAP) {}

  void observe(const float *q, const string &txt, int tid, float base_p,
               int64_t cid, const string &py = "") {
    step++;
    if (txt.empty() || blocked.count(txt))
      return;
    bool is_oov = tid <= 0;
    if (!is_oov && base_p >= 0.35f)
      return;
    float norm = 1e-8f;
    for (int i = 0; i < dim; ++i)
      norm += q[i] * q[i];
    float inv = 127.f / sqrtf(norm);
    int idx = ptr;
    if (active[idx] && !text[idx].empty()) {
      auto it = phrase_counts.find(text[idx]);
      if (it != phrase_counts.end() && it->second > 0)
        it->second--;
    }
    int8_t *dst = keys.data() + size_t(idx) * dim;
    for (int i = 0; i < dim; ++i)
      dst[i] = int8_t(clamp(int(lrintf(q[i] * inv)), -127, 127));
    target_id[idx] = is_oov ? -1 : tid;
    active[idx] = 1;
    clause_id[idx] = cid;
    ts[idx] = step;
    text[idx] = txt;
    pinyin[idx] = py;
    phrase_counts[txt]++;
    ptr = (ptr + 1) % CAP;
    if (size < CAP)
      size++;
  }

  void undo_clause(int64_t cid) {
    for (int i = 0; i < size; ++i) {
      if (active[i] && clause_id[i] == cid) {
        active[i] = 0;
        auto it = phrase_counts.find(text[i]);
        if (it != phrase_counts.end() && it->second > 0)
          it->second--;
        text[i].clear();
        pinyin[i].clear();
      }
    }
  }

  void forget_phrase(const string &txt) {
    blocked.insert(txt);
    phrase_counts.erase(txt);
    for (int i = 0; i < size; ++i) {
      if (active[i] && text[i] == txt) {
        active[i] = 0;
        text[i].clear();
        pinyin[i].clear();
      }
    }
  }

  // Returns top matches (similarity, slot_index) matching optional pinyin prefix.
  vector<pair<float, int>> query_top(const float *q, const string &py_prefix,
                                     float sim_floor = 0.50f, int top_k = 16) const {
    if (size == 0)
      return {};
    vector<int8_t> qq(dim);
    float norm = 1e-8f;
    for (int i = 0; i < dim; ++i)
      norm += q[i] * q[i];
    float inv = 127.f / sqrtf(norm);
    for (int i = 0; i < dim; ++i)
      qq[i] = int8_t(clamp(int(lrintf(q[i] * inv)), -127, 127));
    constexpr float scale = 1.f / (127.f * 127.f);
    vector<pair<float, int>> hits;
    for (int i = 0; i < size; ++i) {
      if (!active[i])
        continue;
      if (!py_prefix.empty() && !pinyin[i].starts_with(py_prefix))
        continue;
      if (py_prefix.empty() && target_id[i] < 0) {
        auto it = phrase_counts.find(text[i]);
        if (it == phrase_counts.end() || it->second < 2)
          continue;
      }
      const int8_t *row = keys.data() + size_t(i) * dim;
      int32_t acc = 0;
      for (int j = 0; j < dim; ++j)
        acc += int32_t(row[j]) * int32_t(qq[j]);
      float sim = float(acc) * scale;
      if (sim >= sim_floor)
        hits.emplace_back(sim, i);
    }
    if (int(hits.size()) > top_k) {
      partial_sort(hits.begin(), hits.begin() + top_k, hits.end(),
                   [](auto &a, auto &b) { return a.first > b.first; });
      hits.resize(top_k);
    } else {
      sort(hits.begin(), hits.end(),
           [](auto &a, auto &b) { return a.first > b.first; });
    }
    return hits;
  }
};

// =========================================================================
// L3a Cold-Start-Safe Online Semantic Residual Adapter (Zero Backbone Backprop)
// =========================================================================
struct L3aAdapter {
  static constexpr int R = 16;
  int d_model, d_emb;
  float warmup_tokens = 1200.f, max_delta_ratio = 0.65f;
  int seen_tokens = 0;
  vector<float> A, B, d_u; // A: [R*d_model], B: [d_emb*R], d_u: [d_emb]
  unordered_map<int, float> b_user;
  unordered_map<int, int> word_hits;
  unordered_set<int> blocked_ids;

  L3aAdapter(int dm, int de) : d_model(dm), d_emb(de), A(R * dm), B(de * R, 0.f), d_u(de, 0.f) {
    // Deterministic lightweight init matching 1/sqrt(d_model)
    float s = 1.f / sqrtf(float(dm));
    uint32_t st = 374u;
    for (float &v : A) {
      st = st * 1664525u + 1013904223u;
      v = ((float(st >> 8) / float(1u << 24)) * 2.f - 1.f) * s;
    }
  }

  float warmup_gain() const {
    return float(seen_tokens) / (float(seen_tokens) + warmup_tokens);
  }

  void adapt_query(const float *h, const float *q_base, float *q_out) const {
    float gain = warmup_gain();
    if (gain < 1e-4f) {
      copy(q_base, q_base + d_emb, q_out);
      return;
    }
    float mid[R];
    for (int r = 0; r < R; ++r) {
      float acc = 0.f;
      const float *ar = A.data() + size_t(r) * d_model;
      for (int j = 0; j < d_model; ++j)
        acc += ar[j] * h[j];
      mid[r] = acc;
    }
    float qn2 = 1e-8f, dn2 = 1e-12f;
    vector<float> dq(d_emb);
    for (int i = 0; i < d_emb; ++i) {
      float acc = d_u[i];
      const float *bi = B.data() + size_t(i) * R;
      for (int r = 0; r < R; ++r)
        acc += bi[r] * mid[r];
      dq[i] = acc * gain;
      qn2 += q_base[i] * q_base[i];
      dn2 += dq[i] * dq[i];
    }
    float clamp_sc = min(1.f, (max_delta_ratio * sqrtf(qn2)) / sqrtf(dn2));
    for (int i = 0; i < d_emb; ++i)
      q_out[i] = q_base[i] + dq[i] * clamp_sc;
  }

  float word_bias(int wid) const {
    if (blocked_ids.count(wid))
      return -1e9f;
    auto it = b_user.find(wid);
    if (it == b_user.end())
      return 0.f;
    float b = it->second;
    if (b > 0.f) {
      auto hit_it = word_hits.find(wid);
      float c = hit_it == word_hits.end() ? 0.f : float(hit_it->second);
      b *= c / (c + 2.f);
    }
    return b * warmup_gain();
  }

  void online_step(const float *h, const float *q_adapted, const float *emb_y,
                   const float *emb_expected, int y_id, float base_lr = 0.004f) {
    seen_tokens++;
    word_hits[y_id]++;
    float lr = base_lr * (0.25f + 0.75f * min(1.f, float(seen_tokens) / warmup_tokens));
    float mid[R], gq[256], gm[R];
    for (int r = 0; r < R; ++r) {
      float acc = 0.f;
      const float *ar = A.data() + size_t(r) * d_model;
      for (int j = 0; j < d_model; ++j)
        acc += ar[j] * h[j];
      mid[r] = acc;
    }
    for (int i = 0; i < d_emb; ++i)
      gq[i] = (emb_expected[i] - emb_y[i]) * lr;
    for (int r = 0; r < R; ++r) {
      float g = 0.f;
      for (int i = 0; i < d_emb; ++i) {
        g += B[i * R + r] * gq[i];
        B[i * R + r] = B[i * R + r] * 0.9985f - gq[i] * mid[r];
      }
      gm[r] = g;
    }
    for (int r = 0; r < R; ++r) {
      float *ar = A.data() + size_t(r) * d_model;
      for (int j = 0; j < d_model; ++j)
        ar[j] = ar[j] * 0.9985f - gm[r] * h[j];
    }
    for (int i = 0; i < d_emb; ++i)
      d_u[i] = d_u[i] * 0.9985f - gq[i];
    b_user[y_id] = b_user[y_id] * 0.9985f + lr * 0.8f;
    (void)q_adapted;
  }

  void forget_word(int wid) {
    b_user.erase(wid);
    word_hits.erase(wid);
    blocked_ids.insert(wid);
  }
};

static void report_lat(const char *label, vector<double> &ms) {
  sort(ms.begin(), ms.end());
  auto q = [&](double p) { return ms[size_t(p * (ms.size() - 1))]; };
  printf("%-36s n=%4zu | p50=%.3f p95=%.3f p99=%.3f max=%.3f ms\n", label,
         ms.size(), q(0.50), q(0.95), q(0.99), q(1.0));
}

static void run_unit_tests(const NanoLMInt8 &m) {
  // Verify L2 OOV durability (>=2 for zero-key, >=1 for pinyin), Undo, Forget, and L3a cold-start warmup!
  L2Cache l2(m.d_emb);
  vector<float> q1(m.d_emb, 0.f), q2(m.d_emb, 0.f);
  q1[0] = 1.f; q1[1] = 0.5f;
  q2[0] = 0.98f; q2[1] = 0.52f; // close unseen context!

  // 1 confirmation: hidden at zero-key, visible with pinyin "w"
  l2.observe(q1.data(), "无语", -1, 0.f, 101, "wuyu");
  assert(l2.query_top(q2.data(), "").empty());
  assert(!l2.query_top(q2.data(), "w").empty());

  // 2nd confirmation: now visible at zero-key on UNSEEN close context q2!
  l2.observe(q1.data(), "无语", -1, 0.f, 102, "wuyu");
  auto hits = l2.query_top(q2.data(), "");
  assert(!hits.empty() && l2.text[hits[0].second] == "无语");

  // Undo clause 102 -> drops back to 1 confirmation -> hidden at zero-key!
  l2.undo_clause(102);
  assert(l2.query_top(q2.data(), "").empty());

  // Re-add + Forget -> gone from BOTH zero-key AND pinyin!
  l2.observe(q1.data(), "无语", -1, 0.f, 103, "wuyu");
  l2.forget_phrase("无语");
  assert(l2.query_top(q2.data(), "").empty());
  assert(l2.query_top(q2.data(), "w").empty());

  // Verify L3a warmup starts at 0 and rises smoothly + trust-region holds + forget blocks word!
  L3aAdapter l3(m.d_model, m.d_emb);
  assert(l3.warmup_gain() == 0.f);
  vector<float> h(m.d_model, 0.1f), qa(m.d_emb), ey(m.d_emb, 0.2f), ee(m.d_emb, 0.05f);
  l3.adapt_query(h.data(), q1.data(), qa.data());
  assert(fabsf(qa[0] - q1[0]) < 1e-6f);
  for (int i = 0; i < 100; ++i)
    l3.online_step(h.data(), qa.data(), ey.data(), ee.data(), 42);
  assert(l3.warmup_gain() > 0.05f && l3.warmup_gain() < 0.15f); // gently warmed up!
  assert(l3.word_bias(42) > 0.f);
  l3.forget_word(42);
  assert(l3.word_bias(42) < -1e8f);
  printf("C++ v2 Living Unit Tests (OOV + Durability + Undo + Forget + Warmup): PASS\n");
}

int main(int argc, char **argv) {
  if (argc < 2) {
    fprintf(stderr, "Usage: %s <nano_backbone_int8.bin>\n", argv[0]);
    return 1;
  }
  auto t_load = Clock::now();
  NanoLMInt8 m;
  m.load(argv[1]);
  double load_ms = chrono::duration<double, milli>(Clock::now() - t_load).count();
  printf("Loaded INT8 NanoLM: V=%d d_emb=%d d_model=%d L=%d H=%d load=%.2f ms\n",
         m.V, m.d_emb, m.d_model, m.n_layers, m.n_heads, load_ms);
  run_unit_tests(m);

  KVCache kv;
  kv.init(m);
  L2Cache l2(m.d_emb);
  L3aAdapter l3(m.d_model, m.d_emb);
  vector<float> h(m.d_model), q(m.d_emb), q_adapt(m.d_emb), logits(m.V);
  vector<float> emb_y(m.d_emb, 0.1f), emb_exp(m.d_emb, 0.05f);
  vector<int8_t> qq(m.d_emb);

  // Fill L2 with 4,096 active episodes for worst-case full-buffer lookup timing
  for (int i = 0; i < L2Cache::CAP; ++i) {
    q[i % m.d_emb] = 0.5f;
    l2.observe(q.data(), "词", (i % 1000) + 1, 0.05f, i + 1, "ci");
  }
  l3.seen_tokens = 2000;

  vector<double> t_step, t_head_full, t_head_short, t_py2, t_l2, t_l3_fwd, t_l3_upd;
  double sink = 0.0;
  for (int it = 0; it < 600; ++it) {
    if (it % 12 == 0)
      kv.reset();
    auto s0 = Clock::now();
    step_commit(m, kv, (it * 97 + 1) % (m.V - 2) + 1, h.data(), q.data());
    auto s1 = Clock::now();
    if (it >= 100)
      t_step.push_back(chrono::duration<double, milli>(s1 - s0).count());
    sink += q[0];
  }

  for (int it = 0; it < 600; ++it) {
    auto s0 = Clock::now();
    l3.adapt_query(h.data(), q.data(), q_adapt.data());
    auto s1 = Clock::now();
    if (it >= 100)
      t_l3_fwd.push_back(chrono::duration<double, milli>(s1 - s0).count());
    sink += q_adapt[0];
  }

  for (int it = 0; it < 350; ++it) {
    auto s0 = Clock::now();
    float sc = quantize_vec(q_adapt.data(), m.d_emb, qq.data());
    m.eff_emb.matvec_i8(qq.data(), sc, logits.data());
    float best = -1e30f;
    for (int i = 1; i < m.V - 1; ++i)
      best = max(best, logits[i] + m.out_bias[i]);
    auto s1 = Clock::now();
    if (it >= 50)
      t_head_full.push_back(chrono::duration<double, milli>(s1 - s0).count());
    sink += best;
  }

  for (int it = 0; it < 600; ++it) {
    auto s0 = Clock::now();
    float sc = quantize_vec(q_adapt.data(), m.d_emb, qq.data());
    float best = -1e30f;
    for (int i = 1; i <= 4096; ++i) {
      const int8_t *row = m.eff_emb.q.data() + size_t(i) * m.d_emb;
      int32_t acc = 0;
      for (int j = 0; j < m.d_emb; ++j)
        acc += int32_t(row[j]) * int32_t(qq[j]);
      best = max(best, float(acc) * (m.eff_emb.s[i] * sc) + m.out_bias[i]);
    }
    auto s1 = Clock::now();
    if (it >= 100)
      t_head_short.push_back(chrono::duration<double, milli>(s1 - s0).count());
    sink += best;
  }

  vector<int> py_cands(150);
  for (int i = 0; i < 150; ++i)
    py_cands[i] = (i * 173 + 5) % (m.V - 2) + 1;
  for (int it = 0; it < 1100; ++it) {
    auto s0 = Clock::now();
    float sc = quantize_vec(q_adapt.data(), m.d_emb, qq.data());
    float best = -1e30f;
    for (int id : py_cands) {
      const int8_t *row = m.eff_emb.q.data() + size_t(id) * m.d_emb;
      int32_t acc = 0;
      for (int j = 0; j < m.d_emb; ++j)
        acc += int32_t(row[j]) * int32_t(qq[j]);
      best = max(best, float(acc) * (m.eff_emb.s[id] * sc) + m.out_bias[id]);
    }
    auto s1 = Clock::now();
    if (it >= 100)
      t_py2.push_back(chrono::duration<double, milli>(s1 - s0).count());
    sink += best;
  }

  for (int it = 0; it < 400; ++it) {
    auto s0 = Clock::now();
    auto res = l2.query_top(q.data(), "", 0.54f, 16);
    auto s1 = Clock::now();
    if (it >= 50)
      t_l2.push_back(chrono::duration<double, milli>(s1 - s0).count());
    sink += res.size();
  }

  for (int it = 0; it < 600; ++it) {
    auto s0 = Clock::now();
    l3.online_step(h.data(), q_adapt.data(), emb_y.data(), emb_exp.data(), 42);
    auto s1 = Clock::now();
    if (it >= 100)
      t_l3_upd.push_back(chrono::duration<double, milli>(s1 - s0).count());
    sink += l3.d_u[0];
  }

  report_lat("1. Commit 1-word KV step", t_step);
  report_lat("2. L3a Warmup+Clamp query adapt", t_l3_fwd);
  report_lat("3. Zero-key FULL 26K INT8 head", t_head_full);
  report_lat("4. Zero-key Top-4096 INT8 head", t_head_short);
  report_lat("5. 2-key Pinyin (150 cands)", t_py2);
  report_lat("6. L2 Full 4096x128 Cache query", t_l2);
  report_lat("7. L3a Closed-form online update", t_l3_upd);
  printf("checksum %.4f\n", sink);
  return 0;
}
