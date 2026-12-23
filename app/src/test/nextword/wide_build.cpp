// Build a pruned multi-order continuation index from the offline corpus.
#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <fstream>
#include <iostream>
#include <stdexcept>
#include <thread>
#include <vector>
using namespace std;
using Key = uint64_t;
using Id = uint16_t;
constexpr Id OOV = 65535;
struct Row {
  Key key;
  uint32_t total, begin;
};
struct Pair {
  uint32_t id, count;
};
static_assert(sizeof(Row) == 16 && sizeof(Pair) == 8);
vector<Id> text;
vector<int> roles;
vector<uint32_t> freq;
template <class T> void save(ofstream &out, const vector<T> &v) {
  uint32_t n = v.size();
  out.write((char *)&n, 4);
  out.write((char *)v.data(), sizeof(T) * n);
}
void build(int mode, ofstream &out) {
  // Use independent sort buckets; data for any one key stays in one bucket.
  constexpr int shards = 64;
  array<vector<Key>, shards> events;
  auto emit = [&](Key k, Id t) {
    if (t == OOV)
      return;
    events[(k * 11400714819323198485ull) >> 58].push_back((k << 16) | t);
  };
  for (size_t i = 0; i < text.size();) {
    size_t j = i;
    while (j < text.size() && text[j])
      j++;
    if (j == text.size())
      throw runtime_error("incomplete clause");
    Id noun = 0, subject = 0;
    size_t ago = i;
    for (size_t p = i; p < j; p++) {
      Id a = text[p], b = text[p + 1];
      if (a == OOV)
        continue;
      switch (mode) {
      case 0:
        emit(a, b);
        break;
      case 1:
        if (p > i && text[p - 1] != OOV)
          emit((Key(text[p - 1]) << 16) | a, b);
        break;
      case 2:
        if (p >= i + 2 && text[p - 1] != OOV && text[p - 2] != OOV)
          emit((Key(text[p - 2]) << 32) | (Key(text[p - 1]) << 16) | a, b);
        break;
      case 3: { // Nearest two non-trivial content words at distance 3..12.
        if (!b || b == OOV)
          break;
        int found = 0;
        for (int h = int(p) - 2; h >= int(i) && int(p) - h < 12; --h) {
          Id x = text[h];
          if (x == OOV)
            continue;
          if (roles[x] == 1)
            break;
          if ((roles[x] == 4 || roles[x] == 5) && x != b) {
            emit(x, b);
            if (++found == 2)
              break;
          }
        }
        break;
      }
      case 4: // V + object, including common aspect particles between them.
        if (roles[a] == 4 && p > i) {
          Id v = text[p - 1];
          if (v != OOV && roles[v] == 5)
            emit(a, v);
          if (p > i + 1 && v != OOV && roles[v] == 7 && text[p - 2] != OOV &&
              roles[text[p - 2]] == 5)
            emit(a, text[p - 2]);
        }
        break;
      case 5: // Evidence for an action following a fronted topic.
        if (roles[a] == 1 || p - ago >= 12)
          noun = 0;
        if (roles[a] == 4) {
          noun = a;
          ago = p;
          subject = 0;
        }
        if (roles[a] == 2)
          subject = 1;
        if (roles[a] == 5 && noun && p >= ago + 2 &&
            (subject || (text[p - 1] != OOV && roles[text[p - 1]] == 3))) {
          emit(noun, a);
          noun = 0;
        }
        break;
      }
    }
    i = j + 1;
  }
  atomic<int> next{0};
  vector<thread> workers;
  for (int j = 0; j < 6; j++)
    workers.emplace_back([&] {
      for (int k; (k = next++) < shards;)
        sort(events[k].begin(), events[k].end());
    });
  for (auto &t : workers)
    t.join();
  vector<Row> keys;
  vector<Pair> values, counts;
  const int cap[] = {64, 12, 8, 64, 40, 24};
  const int threshold[] = {2, 4, 5, 5, 2, 2};
  const int support[] = {1, 12, 14, 1, 1, 1};
  for (auto &bucket : events) {
    size_t i = 0;
    while (i < bucket.size()) {
      Key k = bucket[i] >> 16;
      counts.clear();
      size_t begin = i;
      while (i < bucket.size() && (bucket[i] >> 16) == k) {
        auto v = bucket[i];
        size_t p = i++;
        while (i < bucket.size() && bucket[i] == v)
          i++;
        if (i - p >= size_t(threshold[mode]))
          counts.push_back({Id(v), uint32_t(i - p)});
      }
      if (counts.empty() || i - begin < size_t(support[mode]))
        continue;
      auto score = [&](Pair a) {
        return mode == 3 ? a.count / (4. + sqrt(double(freq[a.id])))
                         : double(a.count);
      };
      size_t take = min(size_t(cap[mode]), counts.size());
      partial_sort(counts.begin(), counts.begin() + take, counts.end(),
                   [&](Pair a, Pair b) {
                     return score(a) != score(b) ? score(a) > score(b)
                                                 : a.id < b.id;
                   });
      keys.push_back({k, uint32_t(i - begin), uint32_t(values.size())});
      values.insert(values.end(), counts.begin(), counts.begin() + take);
    }
    vector<Key>().swap(bucket);
  }
  // End offsets live in a parallel sorted entry, not in the next row after
  // sorting.
  for (size_t i = 0; i < keys.size(); i++) {
    uint32_t end = i + 1 < keys.size() ? keys[i + 1].begin : values.size();
    if (keys[i].begin >= 1u << 25)
      throw runtime_error("offset overflow");
    keys[i].begin |= (end - keys[i].begin) << 25;
  }
  sort(keys.begin(), keys.end(),
       [](auto &a, auto &b) { return a.key < b.key; });
  save(out, keys);
  save(out, values);
  cout << mode << " contexts " << keys.size() << " continuations "
       << values.size() << endl;
}
int main(int argc, char **argv) {
  if (argc != 2)
    return 1;
  string d = argv[1];
  ifstream f(d + "/wide-tokens.bin", ios::binary | ios::ate);
  if (!f)
    return 2;
  text.resize(f.tellg() / 2);
  f.seekg(0);
  if (!f.read((char *)text.data(), text.size() * 2))
    return 3;
  int n;
  ifstream r(d + "/memory.tsv");
  if (!(r >> n))
    return 4;
  roles.resize(n);
  for (int &v : roles)
    r >> v;
  ifstream lex(d + "/context.tsv");
  int nc, nw;
  if (!(lex >> nc >> nw) || nw + 1 != n)
    return 5;
  string w, py;
  int t, u;
  for (int j = 0; j < nc; j++)
    lex >> w >> t;
  for (int j = 1; j <= nw; j++) {
    lex >> w >> py >> t >> u;
    if (w == "了" || w == "过" || w == "着" || w == "完" || w == "的")
      roles[j] = 7;
  }
  freq.resize(n);
  for (Id id : text)
    if (id != OOV)
      freq.at(id)++;
  ofstream out(d + "/wide.bin", ios::binary);
  save(out, freq);
  for (int k = 0; k < 6; k++)
    build(k, out);
  return out ? 0 : 6;
}
