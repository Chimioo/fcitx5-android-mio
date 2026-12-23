// Offline next-word replay. Input is segmented Han text as produced by
// prepare.py.
#define MIO_GRU_LIBRARY
#include "gru_bench.cpp"
#include <fstream>
#include <iostream>
#include <libime/core/lattice.h>
#include <sstream>
#include <stdexcept>
#include <unordered_map>
using namespace std;

namespace {
struct Entry {
  string text, py;
  int freq, head;
  libime::WordIndex index;
  float prior;
};
struct Counts {
  int total = 0;
  vector<pair<int, int>> items;
  int count(int id) const {
    for (auto [w, n] : items)
      if (w == id)
        return n;
    return 0;
  }
};
using Clock = chrono::steady_clock;
constexpr int D = 32, H = 16;
using Features = array<float, D>;
struct Ranker {
  float w[H][D], b[H], v[H], bias;
  float operator()(const Features &x) const {
    float r = bias;
    for (int i = 0; i < H; i++)
      r += v[i] * max(0.f, b[i] + dot(w[i], x.data()));
    return r;
  }
};
template <class T> void readModel(const string &path, T &model) {
  ifstream file(path, ios::binary);
  if (!file.read(reinterpret_cast<char *>(&model), sizeof(model)) ||
      file.peek() != EOF)
    throw runtime_error("Invalid model " + path);
}
struct Top {
  vector<pair<float, int>> values;
  void add(int id, float s, int cap = 3) {
    if (int(values.size()) == cap && s <= values.back().first)
      return;
    auto it = values.end();
    while (it != values.begin() && prev(it)->first < s)
      --it;
    values.insert(it, {s, id});
    if (int(values.size()) > cap)
      values.pop_back();
  }
};
struct Result {
  // frequency / adjacent / GRU / linear / no GRU / combined / no skip or person
  array<Top, 7> ranks;
};
struct Engine {
  libime::LanguageModel lm;
  libime::State state{};
  unordered_map<string, int> ids, chars;
  vector<Entry> words{{"", "", 0, 0, 0, 0}};
  unordered_map<string, vector<int>> index;
  unordered_map<long long, Counts> tables;
  vector<float> native;
  vector<unsigned char> flags;
  Ranker light{}, full{}, basic{};
  float linear[D]{};
  State h{};
  Scores post{};
  vector<int> recent;
  int owner = 0;
  static long long key(int u, int a, int b) {
    return ((static_cast<long long>(u) + 1) * 65536 + a) * 65536 + b;
  }
  const Counts &get(int u, int a, int b) const {
    static const Counts empty{};
    if (a < 0 || b < 0)
      return empty;
    auto it = tables.find(key(u, a, b));
    return it == tables.end() ? empty : it->second;
  }
  Engine(const string &base, const string &lmFile, bool train)
      : lm(lmFile.c_str()) {
    readModel(base + "/tiny.f32", m);
    if (!train) {
      readModel(base + "/full.bin", full);
      readModel(base + "/light.bin", light);
      readModel(base + "/basic.bin", basic);
      readModel(base + "/linear.bin", linear);
    }
    ifstream f(base + "/context.tsv");
    int nc, n;
    if (!(f >> nc >> n) || n >= 65536)
      throw runtime_error("bad vocabulary");
    for (int j = 0; j < nc; j++) {
      string c;
      int id;
      f >> c >> id;
      chars[c] = id;
    }
    for (int id = 1; id <= n; id++) {
      Entry w;
      if (!(f >> w.text >> w.py >> w.freq >> w.head))
        throw runtime_error("bad word");
      ids[w.text] = id;
      w.index = lm.index(w.text);
      w.prior = score(w, lm.nullState());
      words.push_back(w);
      for (int k = 0; k <= min(3, int(w.py.size())); k++)
        index[w.py.substr(0, k)].push_back(id);
    }
    int u, a, b, total, size;
    while (f >> u >> a >> b >> total >> size) {
      auto &t = tables[key(u, a, b)];
      t.total = total;
      t.items.resize(size);
      for (auto &[id, c] : t.items)
        if (!(f >> id >> c))
          throw runtime_error("bad counts");
    }
    native.resize(n + 1);
    flags.resize(n + 1);
  }
  int lookup(const string &w) const {
    auto i = ids.find(w);
    return i == ids.end() ? -1 : i->second;
  }
  float score(const Entry &w, const libime::State &st) const {
    if (w.index == lm.unknown())
      return -8;
    libime::State out;
    return clamp(lm.score(st, libime::WordNode(w.text, w.index), out), -9.f,
                 0.f);
  }
  void reset(int user) {
    owner = user;
    h.fill(0);
    recent.clear();
    state = lm.beginState();
  }
  void commit(const string &word) {
    libime::State next;
    lm.score(state, libime::WordNode(word, lm.index(word)), next);
    state = next;
    recent.push_back(lookup(word));
    if (recent.size() > 5)
      recent.erase(recent.begin());
    // The fixtures contain only U+4E00..U+9FA5.
    for (size_t j = 0; j < word.size(); j += 3) {
      auto it = chars.find(word.substr(j, 3));
      step(h, it == chars.end() ? 0 : it->second);
    }
    classify(h, post);
  }
  Result predict(const string &py, const vector<int> &ref,
                 ofstream *train = nullptr, int label = -1,
                 vector<pair<float, int>> *poolScores = nullptr,
                 const vector<int> *extra = nullptr) {
    Result r;
    auto found = index.find(py);
    if (found == index.end())
      return r;
    int last = recent.back(),
        prev = recent.size() < 2 ? -1 : recent[recent.size() - 2];
    auto &bi = get(0, 0, last), &tri = get(0, prev, last),
         &user = get(owner, 0, last), &personal = get(owner, 0, 0);
    vector<int> pool;
    auto add = [&](int id, int flag) {
      if (id <= 0 || !words[id].py.starts_with(py))
        return;
      if (!flags[id]) {
        pool.push_back(id);
        native[id] = score(words[id], state);
      }
      flags[id] |= flag;
    };
    Top gru, ken;
    int pos = 0;
    for (int id : found->second) {
      auto &w = words[id];
      if (pos < 10)
        add(id, 1);
      if (pos < 3)
        r.ranks[0].add(id, w.freq);
      if (w.head > 1)
        gru.add(id, post[w.head], 10);
      if (pos < (py.empty() ? 512 : 1600))
        ken.add(id, score(w, state), 10);
      if (++pos >= 1600 && w.freq < 10)
        break;
    }
    for (auto [s, id] : ken.values)
      add(id, 1);
    for (auto [s, id] : gru.values) {
      add(id, 2);
      r.ranks[2].add(id, s);
    }
    for (int id : ref)
      add(id, 1);
    auto from = [&](const Counts &t, int cap, int mask) {
      for (auto [id, n] : t.items)
        if (id && words[id].py.starts_with(py)) {
          add(id, mask);
          if (!--cap)
            break;
        }
    };
    from(bi, 10, 1);
    from(tri, 6, 1);
    if (owner) {
      from(user, 5, 4);
      from(personal, 6, 4);
    }
    for (size_t j = 0; j + 1 < recent.size(); j++)
      from(get(-1, 0, recent[j]), 3, 4);
    if (extra)
      for (int id : *extra)
        add(id, 8);
    for (int id : pool) {
      auto &w = words[id];
      float f = w.freq, g = w.head > 1 ? post[w.head] : 0, l = native[id],
            lift = l - w.prior;
      int b = bi.count(id), t = tri.count(id), p = owner ? user.count(id) : 0,
          u = owner ? personal.count(id) : 0;
      float skip = 0, assoc = 0;
      for (size_t j = 0; j + 1 < recent.size(); j++) {
        auto &s = get(-1, 0, recent[j]);
        float c = s.count(id);
        skip += c / (s.total + 50.f);
        assoc += c > 0;
      }
      int rep = 0;
      for (int j = int(recent.size()) - 1; j >= 0; j--)
        if (recent[j] == id) {
          rep = int(recent.size()) - j;
          break;
        }
      auto it = find(ref.begin(), ref.end(), id);
      float rank = it == ref.end() ? 0 : 1.f / (1 + (it - ref.begin()));
      float logf = log1pf(f);
      float len = float(w.text.size() / 3);
      Features x = {1,
                    logf / 10,
                    min(3.f, len) / 3,
                    float(len > 1),
                    l / 6,
                    lift / 4,
                    float(w.index == lm.unknown()),
                    rank,
                    log1pf(b) / 6,
                    log1pf(b * 10000.f / (bi.total + 20)) / 6,
                    log1pf(bi.total) / 10,
                    log1pf(t) / 4,
                    log1pf(t * 1000.f / (tri.total + 5)) / 5,
                    log1pf(tri.total) / 8,
                    float(rep == 1),
                    float(rep > 1),
                    float(py.size()) / 3,
                    float(owner > 0),
                    log1pf(bi.count(0) * 100.f / (bi.total + 2)) / 4,
                    float(w.py.size() == py.size()),
                    log1pf(10000 * skip) / 6,
                    assoc / 4,
                    log1pf(u) / 6,
                    log1pf(p) / 4,
                    log1pf(1000.f * p / (user.total + 5)) / 5,
                    float(w.head > 1),
                    log1pf(g * 100000) / 10,
                    post[0],
                    post[1],
                    g > 0 ? (log(g) + 12.8f - logf) / 6 : 0.f,
                    float(w.head > 1 && g >= 0.01f),
                    float(w.head > 1 && g >= 0.05f)};
      if (train) {
        float extra[] = {float(id == label), float(flags[id])};
        train->write(reinterpret_cast<const char *>(x.data()), sizeof(x));
        train->write(reinterpret_cast<char *>(extra), sizeof(extra));
      } else {
        if (flags[id] & 1)
          r.ranks[1].add(id, f / 450000.f + b / (20.f + bi.total));
        r.ranks[3].add(id, dot(linear, x.data()));
        float score = full(x);
        if (poolScores)
          poolScores->emplace_back(score, id);
        if (flags[id] & 7)
          r.ranks[5].add(id, score);
        if (flags[id] & 3)
          r.ranks[6].add(id, basic(x));
        if (flags[id] & 5)
          r.ranks[4].add(id, light(x));
      }
      flags[id] = 0;
    }
    return r;
  }

  // Apply only before typing. A typed prefix is independent evidence of intent.
  Top display(const Top &raw) const {
    Top out;
    if (post[0] >= 0.45f)
      return out;
    for (auto [s, id] : raw.values) {
      bool repeat = find(recent.begin(), recent.end(), id) != recent.end();
      float threshold = words[id].text.size() > 3 ? -1.5f : -2.f;
      if (s >= -4.4f && (!repeat || s >= threshold))
        out.add(id, s);
    }
    return out;
  }
};

// One UTF-8 line per query: space-separated committed words, tab, typed prefix.
// An optional second tab introduces the static IME suggestions.
void probe(Engine &e) {
  for (string line; getline(cin, line);) {
    istringstream row(line);
    string text, prefix, reference, word;
    getline(row, text, '\t');
    getline(row, prefix, '\t');
    getline(row, reference);
    istringstream words(text), refs(reference);
    vector<int> native;
    while (refs >> word)
      native.push_back(e.lookup(word));
    e.reset(0);
    while (words >> word)
      e.commit(word);
    if (e.recent.empty() || prefix.size() > 3) {
      cout << "invalid query" << endl;
      continue;
    }
    auto result = e.predict(prefix, native);
    auto shown = prefix.empty() ? e.display(result.ranks[5]) : result.ranks[5];
    cout << text << " [" << prefix << "]";
    for (auto [s, id] : shown.values)
      cout << " " << e.words[id].text;
    cout << endl;
  }
}

struct Record {
  int user, i, cold;
  string w, truth, py, old;
  vector<int> ref;
  void parse(string line, Engine &e) {
    istringstream row(line);
    if (!(row >> user >> i >> w >> truth >> py >> cold))
      throw runtime_error("bad example");
    string native;
    row.get();
    getline(row, native, '\t');
    getline(row, old);
    istringstream words(native);
    string t;
    while (words >> t)
      ref.push_back(e.lookup(t));
  }
};
void run(string base, string mode, Engine &e) {
  bool train = mode == "fit", bench = mode == "bench";
  string part = mode == "test" ? "test" : "dev";
  ifstream file(base + "/context-" + part + ".txt");
  if (!file)
    throw runtime_error("missing replay");
  ofstream output;
  if (!bench)
    output.open(base + "/" + mode + ".raw", ios::binary);
  int clause = 0, n = 0;
  double sum = 0;
  vector<double> latency[4];
  for (string line; getline(file, line);) {
    Record a;
    a.parse(line, e);
    if (a.i == 0) {
      clause++;
      e.reset(a.user);
    }
    if (!bench && part == "dev" && (clause % 5 != 0) != train)
      continue;
    auto start = Clock::now();
    e.commit(a.w);
    for (int k = 0; k <= 3; k++) {
      if (k && (a.truth == "-" || int(a.py.size()) <= k))
        break;
      auto r = e.predict(a.py.substr(0, k), a.ref, train ? &output : nullptr,
                         e.lookup(a.truth));
      if (bench) {
        if (k == 0)
          r.ranks[5] = e.display(r.ranks[5]);
        auto now = Clock::now();
        if (n >= 100)
          latency[k].push_back(
              chrono::duration<double, milli>(now - start).count());
        for (auto &t : r.ranks)
          for (auto [s, id] : t.values)
            sum += s + id;
        start = Clock::now();
      } else if (!train) {
        float data[7][3][2]{};
        for (int j = 0; j < 7; j++) {
          int ix = 0;
          for (auto [s, id] : r.ranks[j].values) {
            data[j][ix][0] = float(id);
            data[j][ix++][1] = s;
          }
        }
        output.write(reinterpret_cast<char *>(data), sizeof(data));
      }
    }
    if (bench && n >= 4099)
      break;
    n++;
  }
  if (bench) {
    for (auto &v : latency) {
      sort(v.begin(), v.end());
      if (v.empty())
        throw runtime_error("missing timings");
      cout << "n=" << v.size() << " ms ";
      for (double q : {0.5, 0.95, 0.99, 1.})
        cout << v[size_t((v.size() - 1) * q)] << " ";
      cout << endl;
    }
    cout << "checksum " << sum << endl;
  } else {
    output.flush();
    if (!n || !output)
      throw runtime_error("output failed");
    cout << mode << " boundaries " << n << " bytes " << output.tellp() << endl;
  }
}
} // namespace
#ifndef MIO_CONTEXT_LIBRARY
int main(int argc, char **argv) {
  if (argc != 4)
    return 1;
  auto start = Clock::now();
  string mode = argv[3];
  if (mode != "fit" && mode != "dev" && mode != "test" && mode != "bench" &&
      mode != "probe")
    return 2;
  Engine engine(argv[1], argv[2], mode == "fit");
  cout << "load ms "
       << chrono::duration<double, milli>(Clock::now() - start).count() << endl;
  if (mode == "probe")
    probe(engine);
  else
    run(argv[1], mode, engine);
}
#endif
