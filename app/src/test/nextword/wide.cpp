#define MIO_MEMORY_LIBRARY
#include "memory.cpp"
#include <span>
namespace {
struct IndexRow {
  uint64_t key;
  uint32_t total, begin;
};
struct NextCount {
  uint32_t id, count;
};
struct Matches {
  float total = 0;
  span<const NextCount> values;
  int count(int id) const {
    for (auto p : values)
      if (int(p.id) == id)
        return p.count;
    return 0;
  }
  void add(vector<int> &pool, int max) const {
    for (auto p : values)
      if (p.id) {
        pool.push_back(p.id);
        if (!--max)
          break;
      }
  }
};
template <class T> void readArray(ifstream &f, vector<T> &v) {
  uint32_t n;
  if (!f.read((char *)&n, 4) || n > 4000000)
    throw runtime_error("bad index size");
  v.resize(n);
  if (!f.read((char *)v.data(), n * sizeof(T)))
    throw runtime_error("truncated index");
}
struct Index {
  vector<IndexRow> rows;
  vector<NextCount> counts;
  Matches find(uint64_t k) const {
    auto i = lower_bound(
        rows.begin(), rows.end(), k,
        [](const IndexRow &r, uint64_t key) { return r.key < key; });
    if (i == rows.end() || i->key != k)
      return {};
    size_t begin = i->begin & 0x1ffffffu, length = i->begin >> 25;
    if (begin + length > counts.size())
      throw runtime_error("bad index span");
    return {float(i->total), {counts.data() + begin, length}};
  }
};
constexpr int F = 40, H1 = 48, H2 = 16;
using Input = array<float, F>;
struct Net {
  float w[H1][F], b[H1], v[H2][H1], c[H2], a[H2], bias;
  float score(const Input &x) const {
    float h[H1];
    for (int i = 0; i < H1; i++)
      h[i] = max(0.f, dot(w[i], x.data()) + b[i]);
    float s = bias;
    for (int i = 0; i < H2; i++)
      s += a[i] * max(0.f, dot(v[i], h) + c[i]);
    return s;
  }
};
struct Wide {
  vector<uint32_t> freq;
  array<Index, 6> index;
  Net local{}, models[3]{};
  Wide(string base, bool fit) {
    ifstream f(base + "/wide.bin", ios::binary);
    readArray(f, freq);
    for (auto &ix : index) {
      readArray(f, ix.rows);
      readArray(f, ix.counts);
    }
    if (!fit) {
      readModel(base + "/wide-local.bin", local);
      readModel(base + "/wide-rank.bin", models);
    }
  }
};
struct Prediction {
  Top original, local, single, ensemble, topic;
  int scanned = 0;
};
struct Predictor {
  Engine e;
  Memory mem;
  Wide wide;
  Trace tr;
  mt19937 rng{374};
  Predictor(string base, string lm, bool train = false)
      : e(base, lm, false), mem(base, e, false), wide(base, train) {
    if (wide.freq.size() != e.words.size())
      throw runtime_error("dictionary mismatch");
  }
  void reset(int owner) {
    tr = {};
    e.reset(owner);
  }
  void commit(const string &w) {
    e.commit(w);
    int id = e.lookup(w);
    tr.push(mem, id);
    if (mem.role(id) == Noun && !tr.object &&
        (wide.index[4].find(id).total >= 20 ||
         wide.index[5].find(id).total >= 20))
      tr.object = id;
  }
  Prediction query(const vector<int> &ref, ofstream *fit = nullptr,
                   int target = -1, bool controls = true) {
    Prediction r;
    Evidence ev(mem, tr);
    auto pool = ev.extra;
    Matches adj[3];
    uint64_t code = 0;
    for (int j = 0; j < min(3, int(e.recent.size())); j++) {
      int word = e.recent[e.recent.size() - 1 - j];
      if (word <= 0)
        break;
      code |= uint64_t(word) << (j * 16);
      adj[j] = wide.index[j].find(code);
      adj[j].add(pool, j ? 12 : 32);
    }
    vector<Matches> topics;
    for (auto [id, age] : ev.content) {
      topics.push_back(wide.index[3].find(id));
      topics.back().add(pool, 12);
    }
    Matches reverse, forward;
    bool ready = tr.ready(mem);
    if (tr.object && tr.age >= 2) {
      reverse = wide.index[4].find(tr.object);
      forward = wide.index[5].find(tr.object);
      reverse.add(pool, ready ? 40 : 6);
      forward.add(pool, ready ? 24 : 6);
      for (auto [id, v] : mem.links(tr.object, 0, 1))
        pool.push_back(id);
    }
    vector<pair<float, int>> candidates;
    auto raw = e.predict("", ref, nullptr, -1, &candidates, &pool);
    r.original = e.display(raw.ranks[5]);
    int cap = r.original.values.size();
    if (!cap)
      return r;
    // Both rendering budget and repeat policy are inherited from the previous
    // engine.
    string suffix;
    for (int i = max(0, int(e.recent.size()) - 2); i < int(e.recent.size());
         i++)
      suffix += e.recent[i] > 0 ? e.words[e.recent[i]].text : "?";
    bool explicitCue = false;
    if (ready)
      for (const char *c :
           {"还没", "还没有", "一直没", "准备", "打算", "正在", "一直想",
            "还想", "想要", "必须", "还得", "还要", "需要"})
        if (suffix.ends_with(c))
          explicitCue = true;
    Top actions;
    for (auto [s, id] : candidates) {
      bool repeated =
          find(e.recent.begin(), e.recent.end(), id) != e.recent.end();
      bool allowed = any_of(r.original.values.begin(), r.original.values.end(),
                            [&](auto p) { return p.second == id; });
      if (repeated && !allowed)
        continue;
      if (fit && id != target && rng() % 5 != 0)
        continue;
      r.scanned++;
      auto &w = e.words[id];
      float g = w.head > 1 ? e.post[w.head] : 0;
      float f = wide.freq[id], lf = log1pf(f);
      float lm = e.native[id];
      Input x{clamp(s, -12.f, 4.f) / 6, lf / 14,         log1pf(w.freq) / 10,
              float(w.text.size() > 3), lm / 6,          (lm - w.prior) / 4,
              log1pf(100000 * g) / 10,  e.post[0],       e.post[1],
              float(e.owner > 0),       float(repeated), float(w.head > 1)};
      for (int j = 0; j < 3; j++) {
        float count = adj[j].count(id), n = adj[j].total;
        x[12 + 4 * j] = log1pf(n) / 14;
        x[13 + 4 * j] = log1pf(count) / 10;
        x[14 + 4 * j] = log1pf(10000 * count / (n + 8)) / 8;
        x[15 + 4 * j] = log1pf(1e6f * count / ((n + 20) * (f + 50))) / 6;
      }
      auto sig = ev.signals(e, id);
      x[24] = dot(mem.weights, sig.data()) / 3;
      x[25] = sig[3];
      x[26] = sig[7];
      x[27] = sig[8];
      x[28] = sig[9];
      x[29] = sig[5] / 3;
      for (auto &q : topics) {
        float cnt = q.count(id);
        x[30] += log1pf(cnt) / 10;
        x[31] =
            max(x[31], log1pf(1e7f * cnt / ((q.total + 20) * (f + 100))) / 6);
      }
      float rev = reverse.count(id), front = forward.count(id);
      x[32] = log1pf(rev) / 8;
      x[33] = log1pf(front) / 8;
      x[34] = log1pf(1000.f * rev / (reverse.total + 10)) / 6;
      x[35] = log1pf(1000.f * front / (forward.total + 10)) / 6;
      x[36] = ready;
      x[37] = mem.role(id) == Verb;
      x[38] = sig[0];
      x[39] = explicitCue;
      if (fit) {
        float y = float(id == target);
        fit->write(reinterpret_cast<const char *>(x.data()), sizeof(x));
        fit->write(reinterpret_cast<char *>(&y), 4);
        continue;
      }
      if (controls)
        r.local.add(id, wide.local.score(x), cap);
      float first = wide.models[0].score(x);
      float score =
          (first + wide.models[1].score(x) + wide.models[2].score(x)) / 3;
      if (controls)
        r.single.add(id, first, cap);
      r.ensemble.add(id, score, cap);
      if (explicitCue && mem.role(id) == Verb && !repeated) {
        float strength = 0;
        for (auto [v, z] : mem.links(tr.object, 0, 1))
          if (id == v)
            strength = z;
        if (rev + front < 4 && strength < 1.25f)
          continue;
        // Fronted objects resemble the query more closely than adjacent V,N
        // pairs. Discount ubiquitous verbs and reward independent support in
        // both orders.
        float relevance = log1pf(100 * rev / (reverse.total + 16)) +
                          1.6f * log1pf(100 * front / (forward.total + 16));
        float evidence = .52f * strength + .36f * relevance +
                         .13f * log1pf(rev + front) + .04f * max(-10.f, score) +
                         .24f * log1pf(min(rev, front)) -
                         .16f * log1pf(f / 10000);
        actions.add(id, evidence, 3);
      }
    }
    r.topic = r.ensemble;
    if (explicitCue && !actions.values.empty() &&
        actions.values.front().first > 1.3f) {
      Top fused;
      auto append = [&](pair<float, int> p) {
        if (int(fused.values.size()) == cap)
          return;
        auto &s = e.words[p.second].text;
        for (auto [score, id] : fused.values) {
          auto &t = e.words[id].text;
          if (s.starts_with(t) || t.starts_with(s))
            return;
        }
        fused.values.push_back(p);
      };
      for (auto p : actions.values)
        if (p.first > .65f)
          append(p);
      for (auto p : r.ensemble.values)
        append(p);
      for (auto p : r.ensemble.values)
        if (int(fused.values.size()) < cap &&
            none_of(fused.values.begin(), fused.values.end(),
                    [&](auto q) { return q.second == p.second; }))
          fused.values.push_back(p);
      r.topic = fused;
    }
    return r;
  }
};

void replayWide(Predictor &p, string dir, string mode) {
  bool fit = mode == "fit", bench = mode == "bench";
  ifstream src(dir + "/context-" + (mode == "test" ? "test" : "dev") + ".txt");
  ofstream out;
  if (!bench)
    out.open(dir + "/wide-" + mode + (fit ? ".raw" : ".txt"), ios::binary);
  if (!src || (!bench && !out))
    throw runtime_error("missing files");
  int group = 0, n = 0, scanned = 0;
  vector<double> times;
  for (string line; getline(src, line);) {
    Record a;
    a.parse(line, p.e);
    if (!a.i) {
      group++;
      p.reset(a.user);
    }
    if (!bench && mode != "test" && (group % 5 != 0) != fit)
      continue;
    auto start = Clock::now();
    p.commit(a.w);
    auto r = p.query(a.ref, fit ? &out : nullptr,
                     fit ? p.e.lookup(a.truth) : -1, !bench);
    scanned += r.scanned;
    if (bench) {
      if (n >= 100)
        times.push_back(
            chrono::duration<double, milli>(Clock::now() - start).count());
    } else if (!fit) {
      out << group;
      for (auto &t : {r.original, r.local, r.single, r.ensemble, r.topic})
        printTop(out, t, p.e);
      out << '\n';
    }
    if (++n == 4100 && bench)
      break;
  }
  if (!n || (!bench && !out))
    throw runtime_error("empty or failed");
  if (bench) {
    sort(times.begin(), times.end());
    for (double q : {.5, .95, .99, 1.})
      cout << times.at(size_t(q * (times.size() - 1))) << " ";
    cout << "ms " << endl;
  }
  cout << mode << " " << n << " boundaries " << scanned << " scored" << endl;
}
void wideProbes(Predictor &p, string dir, string mode) {
  bool topic = mode != "probe";
  ifstream src;
  ofstream out;
  if (topic) {
    src.open(dir + "/" + mode + ".txt");
    out.open(dir + "/wide-" + mode + ".txt");
    if (!src || !out)
      throw runtime_error("missing probe");
  }
  for (string line; getline(topic ? static_cast<istream &>(src) : cin, line);) {
    if (line.empty())
      continue;
    string noun, verb;
    int novel = 0;
    if (topic) {
      istringstream q(line);
      q >> noun >> verb >> novel;
    }
    int k = 0;
    for (string s : {"我 还 没", "我 到 现在 都 还 没",
                     "我 昨天 晚上 回家 以后 一直 都 还 没"}) {
      p.reset(0);
      istringstream row(topic ? noun + " " + s : line);
      for (string word; row >> word;)
        p.commit(word);
      if (p.tr.history.empty())
        break;
      auto r = p.query({});
      if (topic) {
        out << k++ << '\t' << noun << '\t' << verb << '\t' << novel;
        for (auto &t : {r.local, r.single, r.ensemble, r.topic})
          printTop(out, t, p.e);
        out << '\n';
      } else {
        cout << line << " | 原版";
        printTop(cout, r.original, p.e);
        cout << " | 扩展排序";
        printTop(cout, r.ensemble, p.e);
        cout << " | 对象联想";
        printTop(cout, r.topic, p.e);
        cout << endl;
        break;
      }
    }
  }
}
} // namespace
#ifndef MIO_WIDE_LIBRARY
int main(int argc, char **argv) {
  if (argc != 4)
    return 1;
  string dir = argv[1], mode = argv[3];
  Predictor p(dir, argv[2], mode == "fit");
  if (mode == "probe" || mode == "topics-dev" || mode == "topics-test")
    wideProbes(p, dir, mode);
  else if (mode == "fit" || mode == "dev" || mode == "test" || mode == "bench")
    replayWide(p, dir, mode);
  else
    return 2;
}
#endif
