// Precompute object -> action candidates using existing LM probabilities.
#include <algorithm>
#include <iostream>
#include <libime/core/lattice.h>
#include <vector>
using namespace std;
struct Token {
  int id;
  libime::WordNode node;
  libime::State state;
  float prior;
};
int main(int argc, char **argv) {
  if (argc != 2)
    return 1;
  libime::LanguageModel lm(argv[1]);
  vector<Token> verbs, nouns;
  string w, tag;
  int id;
  while (cin >> id >> w >> tag) {
    auto ix = lm.index(w);
    if (ix == lm.unknown())
      continue;
    Token t{id, {w, ix}, {}, 0};
    t.prior = lm.score(lm.nullState(), t.node, t.state);
    (tag == "n" ? nouns : verbs).push_back(move(t));
  }
  for (auto &noun : nouns) {
    vector<pair<float, int>> best;
    for (auto &verb : verbs) {
      libime::State next;
      float rev = lm.score(verb.state, noun.node, next) - noun.prior;
      float fwd = lm.score(noun.state, verb.node, next) - verb.prior;
      if (rev < 0.8f && fwd < 1.6f)
        continue;
      float s = max(rev, .65f * fwd) + .18f * max(0.f, min(rev, fwd)) +
                .28f * verb.prior;
      if (s > 0)
        best.emplace_back(s, verb.id);
    }
    sort(best.rbegin(), best.rend());
    for (size_t i = 0; i < min<size_t>(12, best.size()); i++)
      cout << noun.id << " " << best[i].second << " " << best[i].first << '\n';
  }
}
