// Convert the space-segmented LCCC fit corpus into 16-bit word IDs.
// Only local experimental data. No test labels in the exported model.
#include <algorithm>
#include <cstdint>
#include <fstream>
#include <iostream>
#include <sstream>
#include <string>
#include <unordered_map>
#include <unordered_set>
#include <vector>
#include <zlib.h>
using namespace std;

int main(int argc, char **argv) {
  if (argc != 2)
    return 1;
  string dir = argv[1];
  ifstream lex(dir + "/context.tsv");
  int nc, n;
  if (!(lex >> nc >> n) || n >= 65535)
    return 2;
  unordered_map<string, uint16_t> ids;
  string w, py;
  int c, i;
  for (int j = 0; j < nc; ++j)
    lex >> w >> i;
  for (int j = 1; j <= n; ++j) {
    lex >> w >> py >> c >> i;
    ids[w] = j;
  }
  unordered_set<string> blocked;
  for (string name : {"home", "chat"}) {
    ifstream f(dir + "/" + name + ".tsv");
    if (!f)
      return 3;
    for (string line; getline(f, line);) {
      istringstream r(line);
      string user, split, text;
      r >> user >> split;
      if (split == "fit")
        continue;
      while (r >> w)
        text += w.substr(0, w.find(':'));
      blocked.insert(text);
    }
  }
  auto fp = gzopen((dir + "/lccc-train.gz").c_str(), "rb");
  if (!fp)
    return 4;
  gzbuffer(fp, 1 << 20);
  ofstream dst(dir + "/wide-tokens.bin", ios::binary);
  vector<uint16_t> clause;
  string token, text;
  uint64_t lines = 0, kept = 0, discarded = 0, tokens = 0, unknown = 0;
  auto flushWord = [&]() {
    if (token.empty())
      return;
    auto it = ids.find(token);
    clause.push_back(it == ids.end() ? 65535 : it->second);
    text += token;
    token.clear();
  };
  auto flush = [&]() {
    flushWord();
    if (clause.size() > 1 && clause.size() <= 40) {
      if (!blocked.count(text)) {
        kept++;
        tokens += clause.size();
        unknown += count(clause.begin(), clause.end(), 65535);
        clause.push_back(0);
        dst.write(reinterpret_cast<char *>(clause.data()), clause.size() * 2);
      } else
        discarded++;
    }
    clause.clear();
    text.clear();
  };
  // Source rows are JSON lists of tokenized Chinese strings, stored as UTF-8.
  // Quotes, punctuation and all non-Han symbols terminate a clause.
  static char line[1 << 20];
  while (gzgets(fp, line, sizeof(line))) {
    lines++;
    for (const char *p = line; *p;) {
      auto b = static_cast<unsigned char>(*p);
      if (b == ' ') {
        flushWord();
        ++p;
        continue;
      }
      if (b >= 0xe4 && b <= 0xe9 && p[1] && p[2]) {
        int cp = (b & 15) * 4096 + (p[1] & 63) * 64 + (p[2] & 63);
        if (cp >= 0x4e00 && cp <= 0x9fa5) {
          token.append(p, 3);
          p += 3;
          continue;
        }
      }
      flush();
      ++p;
    }
    flush();
    if (lines % 2000000 == 0)
      cerr << "dialogues " << lines << endl;
  }
  dst.flush();
  if (!gzeof(fp) || gzclose(fp) != Z_OK || !dst || !kept)
    return 5;
  cout << "dialogues " << lines << " kept " << kept << " excluded " << discarded
       << " tokens " << tokens << " oov " << unknown << endl;
}
