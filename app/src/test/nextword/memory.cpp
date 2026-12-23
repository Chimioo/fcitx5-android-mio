// Offline zero-key experiment. All prediction paths receive only committed
// text.
#define MIO_CONTEXT_LIBRARY
#include "context.cpp"
#include <random>
namespace {
constexpr int M = 12;
using Signals = array<float, M>;
using Bucket = vector<pair<int, float>>;
enum Role { Other, Boundary, Subject, Modal, Noun, Verb, TimeEnd };
constexpr float actionFloor = 1.25f;
struct Memory {
  vector<int> roles;
  unordered_map<long long, Bucket> table;
  float weights[M]{};
  Memory(const string &base, const Engine &e, bool fit) {
    ifstream in(base + "/memory.tsv");
    size_t n;
    if (!(in >> n) || n != e.words.size())
      throw runtime_error("missing or incompatible memory");
    roles.resize(n);
    for (int &r : roles)
      if (!(in >> r) || r < 0 || r > TimeEnd)
        throw runtime_error("bad role");
    int a, b, d, k;
    while (in >> a >> b >> d >> k) {
      if (a <= 0 || a >= int(n) || b < 0 || b >= int(n) || k < 0 || k > 16)
        throw runtime_error("bad key");
      auto &row = table[Engine::key(d, a, b)];
      row.resize(k);
      for (auto &[id, v] : row)
        if (!(in >> id >> v) || id <= 0 || id >= int(n))
          throw runtime_error("bad link");
    }
    if (!fit)
      readModel(base + "/memory.bin", weights);
  }
  int role(int id) const { return id < 0 ? Other : roles[id]; }
  const Bucket &links(int a, int b = 0, int d = 0) const {
    static const Bucket empty;
    if (a <= 0 || b < 0)
      return empty;
    auto it = table.find(Engine::key(d, a, b));
    return it == table.end() ? empty : it->second;
  }
};
struct Trace {
  vector<int> history; // newest first
  int object = 0, age = 0;
  bool subject = false;
  int suspended = 0, suspendedAge = 0, remaining = 0;
  void push(const Memory &m, int id) {
    int r = m.role(id);
    if (r == Boundary)
      *this = {};
    history.insert(history.begin(), id);
    if (history.size() > 12)
      history.pop_back();
    auto completes = [&](int noun) {
      if (!noun || r != Verb)
        return false;
      auto &actions = m.links(noun, 0, 1);
      return any_of(actions.begin(), actions.end(),
                    [&](auto &v) { return v.first == id; });
    };
    // A short time adjunct may temporarily look like a new predicate.
    // Only an explicit temporal suffix can reactivate the previous topic.
    if (suspended && (++suspendedAge >= 12 || --remaining < 0 || r == Subject ||
                      r == Modal || completes(suspended)))
      suspended = 0;
    if (r == TimeEnd && suspended) {
      object = suspended;
      age = suspendedAge;
      subject = true;
      suspended = 0;
      return;
    }
    if (object && (++age >= 12 || r == Verb || r == Noun)) {
      if (subject && age < 12 && !completes(object)) {
        suspended = object;
        suspendedAge = age;
        remaining = 2;
      }
      object = age = 0;
      subject = false;
    }
    if (r == Noun && !m.links(id, 0, 1).empty())
      object = id;
    if (object && r == Subject)
      subject = true;
  }
  bool ready(const Memory &m) const {
    return object && subject && age >= 2 && m.role(history.front()) == Modal;
  }
};
struct Evidence {
  unordered_map<int, Signals> sparse;
  vector<int> extra;
  vector<pair<int, int>> content;
  Bucket actions;
  Evidence(const Memory &m, const Trace &tr, int minimum = 2) {
    if (tr.history.empty())
      return;
    int last = tr.history.front();
    for (int j = minimum; j < int(tr.history.size()); j++) {
      int a = tr.history[j];
      if (a <= 0 || find(tr.history.begin() + 1, tr.history.begin() + j, a) !=
                        tr.history.begin() + j)
        continue;
      float decay = 1.f / (1.f + .12f * (j - minimum));
      if (j <= 7)
        for (auto [id, v] : m.links(a, last, min(4, j + 1))) {
          auto &x = sparse[id];
          x[0] = max(x[0], log1pf(40 * v) * decay);
          x[1] += decay;
          if (j == 2)
            x[2] = log1pf(40 * v);
          extra.push_back(id);
        }
      for (auto [id, v] : m.links(a)) {
        auto &x = sparse[id];
        x[3] = max(x[3], v * decay);
        x[4] += decay;
        if (v > .9f)
          extra.push_back(id);
      }
      if ((m.role(a) == Noun || m.role(a) == Verb) && content.size() < 2)
        content.emplace_back(a, j);
      if (m.role(a) == Noun) {
        for (auto [id, v] : m.links(a, 0, 1)) {
          auto &x = sparse[id];
          x[5] = max(x[5], v * decay);
          if (m.role(last) == Modal)
            x[6] = max(x[6], v * decay);
        }
      }
    }
    if (tr.ready(m) && tr.age >= minimum) {
      for (auto [id, v] : m.links(tr.object, 0, 1)) {
        if (find(tr.history.begin(), tr.history.end(), id) != tr.history.end())
          continue;
        actions.emplace_back(id, v);
        extra.push_back(id);
        if (actions.size() == 2)
          break;
      }
    }
  }
  Signals signals(const Engine &e, int id) const {
    Signals x{};
    auto it = sparse.find(id);
    if (it != sparse.end())
      x = it->second;
    const auto &w = e.words[id];
    if (w.index == e.lm.unknown())
      return x;
    for (auto [a, j] : content) {
      const auto &anchor = e.words[a];
      if (anchor.index == e.lm.unknown() || a == id)
        continue;
      auto lift = [&](const Entry &left, const Entry &right) {
        libime::State st;
        e.lm.score(e.lm.nullState(), libime::WordNode(left.text, left.index),
                   st);
        return clamp(e.score(right, st) - right.prior, 0.f, 4.f);
      };
      float decay = 1.f / (1.f + .12f * (j - 2));
      float f = lift(anchor, w) * decay, b = lift(w, anchor) * decay;
      x[7] = max(x[7], f);
      x[8] = max(x[8], b);
      x[9] = max(x[9], min(f, b));
      if (w.text.size() > 3)
        x[10] = max(x[10], max(f, b));
      if (j >= 5)
        x[11] = max(x[11], max(f, b));
    }
    return x;
  }
};
struct Offer {
  int id;
  float base;
  bool allowed;
  Signals x;
};
struct Decision {
  Top base;
  vector<Offer> offers;
  Bucket actions;
  bool explicitCue = false;
  Decision(Engine &e, const Memory &m, const Trace &tr,
           const vector<int> &ref) {
    Evidence ev(m, tr);
    actions = ev.actions;
    if (!actions.empty()) {
      string suffix;
      for (int j = max(0, int(e.recent.size()) - 2); j < int(e.recent.size());
           j++)
        suffix += e.recent[j] > 0 ? e.words[e.recent[j]].text : "?";
      // "我会" or "我去" alone is too ambiguous to replace the first choice.
      for (const char *cue :
           {"还没", "还没有", "一直没", "准备", "打算", "正在", "一直想",
            "还想", "想要", "必须", "还得", "还要", "需要"})
        if (suffix.ends_with(cue))
          explicitCue = true;
    }
    vector<pair<float, int>> pool;
    auto result = e.predict("", ref, nullptr, -1, &pool, &ev.extra);
    base = e.display(result.ranks[5]);
    if (base.values.empty())
      return;
    for (auto [s, id] : pool) {
      bool repeat =
          find(e.recent.begin(), e.recent.end(), id) != e.recent.end();
      bool shown = any_of(base.values.begin(), base.values.end(),
                          [&](auto p) { return p.second == id; });
      // Never admit a new recent repeat. An extra candidate needs memory
      // evidence.
      if (!shown && (repeat || s < -9.f))
        continue;
      offers.push_back({id, s, shown, ev.signals(e, id)});
    }
  }
  Top rank(const Memory &m, float scale, float force, int mask = 0) const {
    Top out;
    if (base.values.empty())
      return out;
    for (auto &o : offers) {
      float bonus = 0;
      for (int j = 0; j < M; j++) {
        if ((mask == 1 && j >= 3) || (mask == 2 && j < 3))
          continue;
        bonus += m.weights[j] * o.x[j];
      }
      float s = o.base + scale * clamp(bonus, -1.f, 3.f);
      if (o.allowed || (bonus > 0 && s >= -4.4f))
        out.add(o.id, s, int(base.values.size()));
    }
    // Promote the strongest compatible action. Admit a second only if
    // the first is already visible and the runner-up has strong support.
    if (force > 0 && !actions.empty() && actions.front().second >= force &&
        out.values.size() >= 2) {
      auto first = actions.front().first;
      auto it = find_if(out.values.begin(), out.values.end(),
                        [&](auto p) { return p.second == first; });
      bool present = it != out.values.end();
      if (!present)
        it = prev(out.values.end());
      for (; it != out.values.begin(); --it)
        it->second = prev(it)->second;
      it->second = first;
      if (present && actions.size() > 1 &&
          actions[1].second >= max(force, 2.f) && out.values.size() == 3 &&
          out.values[1].second != actions[1].first)
        out.values.back().second = actions[1].first;
    }
    return out;
  }
  Top selected(const Memory &m) const {
    return rank(m, 1.f, explicitCue ? actionFloor : 0.f);
  }
  void writeFit(ofstream &f, int y) const {
    if (!y || offers.size() < 2 ||
        none_of(offers.begin(), offers.end(),
                [&](auto &o) { return o.id == y; }))
      return;
    int n = int(offers.size());
    f.write(reinterpret_cast<char *>(&n), sizeof(n));
    for (auto &o : offers) {
      float a[] = {o.base, float(o.id == y)};
      f.write(reinterpret_cast<char *>(a), sizeof(a));
      f.write(reinterpret_cast<const char *>(o.x.data()), sizeof(o.x));
    }
  }
};
void printTop(ostream &out, const Top &t, const Engine &e) {
  for (int j = 0; j < 3; j++)
    out << '\t'
        << (j < int(t.values.size()) ? e.words[t.values[j].second].text : "-");
}
void replay(const string &base, const string &mode, Engine &e, Memory &m) {
  bool fit = mode == "fit", bench = mode == "bench";
  string phase = mode == "test" ? "test" : "dev";
  ifstream src(base + "/context-" + phase + ".txt");
  ofstream out;
  if (!bench)
    out.open(base + "/memory-" + mode + (fit ? ".raw" : ".txt"), ios::binary);
  if (!src || (!bench && !out))
    throw runtime_error("missing input/output");
  int group = 0, n = 0;
  Trace tr;
  // Negative control uses a different clause's older words at the same depth.
  array<Trace, 13> bank{}, current{};
  vector<double> times;
  double sum = 0;
  for (string line; getline(src, line);) {
    Record a;
    a.parse(line, e);
    if (!a.i) {
      for (int i = 1; i <= 12; i++)
        if (!current[i].history.empty())
          bank[i] = current[i];
      current = {};
      group++;
      tr = {};
      e.reset(a.user);
    }
    if (!bench && phase == "dev" && (group % 5 != 0) != fit)
      continue;
    auto start = Clock::now();
    e.commit(a.w);
    tr.push(m, e.lookup(a.w));
    Decision d(e, m, tr, a.ref);
    if (fit)
      d.writeFit(out, e.lookup(a.truth));
    else if (bench) {
      auto t = d.selected(m);
      if (n >= 100)
        times.push_back(
            chrono::duration<double, milli>(Clock::now() - start).count());
      for (auto [s, id] : t.values)
        sum += id + s;
    } else {
      out << group << '\t' << a.i << '\t' << a.w << '\t' << a.truth << '\t'
          << a.cold << '\t' << a.user;
      printTop(out, d.base, e);
      for (float scale : {.5f, 1.f, 1.5f})
        printTop(out, d.rank(m, scale, 0), e);
      printTop(out, d.rank(m, 1.f, 0, 1), e);
      printTop(out, d.rank(m, 1.f, 0, 2), e);
      for (float cutoff : {1.15f, actionFloor, 2.f})
        printTop(out, d.rank(m, 1.f, cutoff), e);
      Trace fake = tr;
      auto depth = tr.history.size();
      if (depth >= 3) {
        fake = bank[depth];
        // Keep the last two tokens identical. Replay the substitute history
        // through the same expiry rules rather than copying an open object.
        Trace temp;
        for (int j = int(fake.history.size()) - 1; j >= 2; j--)
          temp.push(m, fake.history[j]);
        temp.push(m, tr.history[1]);
        temp.push(m, tr.history[0]);
        fake = temp;
      }
      current[depth] = tr;
      Decision control(e, m, fake, a.ref);
      printTop(out, control.selected(m), e);
      if (depth > 5) {
        Trace shortTerm;
        for (int j = 4; j >= 0; j--)
          shortTerm.push(m, tr.history[j]);
        Decision restricted(e, m, shortTerm, a.ref);
        printTop(out, restricted.selected(m), e);
      } else
        printTop(out, d.selected(m), e);
      printTop(out, d.selected(m), e);
      out << '\n';
    }
    n++;
    if (bench && n == 4100)
      break;
  }
  if (bench) {
    sort(times.begin(), times.end());
    if (times.size() != 4000)
      throw runtime_error("incomplete benchmark");
    for (float q : {.5f, .95f, .99f, 1.f})
      cout << times[size_t((times.size() - 1) * q)] << " ";
    cout << " ms checksum " << sum << endl;
  }
  if (!n || (!bench && !out))
    throw runtime_error("replay failed");
  cout << mode << " " << n << " boundaries" << endl;
}

void probes(const string &base, const string &mode, Engine &e, Memory &m) {
  bool topic = mode != "probe";
  ifstream file;
  ofstream output;
  if (topic) {
    file.open(base + "/" + mode + ".txt");
    output.open(base + "/result-" + mode + ".txt");
    if (!file || !output)
      throw runtime_error("missing topic files");
  }
  istream &src = topic ? static_cast<istream &>(file) : cin;
  ostream &out = topic ? static_cast<ostream &>(output) : cout;
  vector<pair<string, string>> cases;
  vector<int> cold;
  for (string line; getline(src, line);) {
    if (line.empty())
      continue;
    if (topic) {
      istringstream input(line);
      string noun, verb;
      int novel;
      if (!(input >> noun >> verb >> novel))
        throw runtime_error("bad probe");
      cold.push_back(novel);
      cases.emplace_back(noun, verb);
    } else {
      e.reset(0);
      Trace tr;
      istringstream q(line);
      for (string w; q >> w;) {
        e.commit(w);
        tr.push(m, e.lookup(w));
      }
      if (tr.history.empty())
        continue;
      Decision d(e, m, tr, {});
      out << line << " | 原版";
      printTop(out, d.base, e);
      out << " | 记忆排序";
      printTop(out, d.rank(m, 1.f, 0), e);
      out << " | 动作优先";
      printTop(out, d.selected(m), e);
      out << " | 对象 " << (tr.object ? e.words[tr.object].text : "-") << endl;
    }
  }
  if (!topic)
    return;
  auto rot = cases;
  mt19937 rng(374);
  shuffle(rot.begin(), rot.end(), rng);
  for (size_t i = 0; i < cases.size(); i++) {
    auto &[noun, verb] = cases[i];
    int k = 0;
    for (string phrase : {"我 还 没", "我 到 现在 都 还 没",
                          "我 昨天 晚上 回家 以后 一直 都 还 没"}) {
      e.reset(0);
      Trace tr, other;
      e.commit(noun);
      tr.push(m, e.lookup(noun));
      other.push(m, e.lookup(rot[i].first));
      istringstream row(phrase);
      for (string w; row >> w;) {
        e.commit(w);
        tr.push(m, e.lookup(w));
        other.push(m, e.lookup(w));
      }
      Decision d(e, m, tr, {}), shuffled(e, m, other, {});
      out << k++ << '\t' << noun << '\t' << verb << '\t' << cold[i];
      printTop(out, d.base, e);
      printTop(out, d.rank(m, 1.f, 0), e);
      printTop(out, d.selected(m), e);
      printTop(out, shuffled.selected(m), e);
      out << '\n';
    }
  }
}
} // namespace
#ifndef MIO_MEMORY_LIBRARY
int main(int argc, char **argv) {
  if (argc != 4)
    return 1;
  string mode = argv[3];
  Engine e(argv[1], argv[2], false);
  Memory m(argv[1], e, mode == "fit");
  if (mode == "probe" || mode == "topics-dev" || mode == "topics-test")
    probes(argv[1], mode, e, m);
  else if (mode == "bench" || mode == "dev" || mode == "test" || mode == "fit")
    replay(argv[1], mode, e, m);
  else
    return 2;
}
#endif
