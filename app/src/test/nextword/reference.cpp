// Offline static and native prediction reference, using already-built libime
// host objects.
#define main previous_eval_main
#include "../cpp/pinyin_rerank_eval.cpp"
#undef main
#include <fstream>
#include <libime/pinyin/pinyinencoder.h>
using namespace std;
using H = PinyinHabitMemory;
int main(int argc, char **argv) {
  if (argc != 3)
    return 1;
  ifstream file(argv[1]);
  ofstream result(argv[2]);
  if (!file || !result)
    return 2;
  auto ime = SharedAssets::makeIme();
  auto pred = SharedAssets::makePrediction(*ime);
  auto &prof = ime->personalProfile();
  prof.setActiveInputRole(InputRole::ShortMessage);
  unordered_map<string, string> owners;
  uint64_t now = prof.habitContext().now;
  string line;
  while (getline(file, line)) {
    istringstream row(line);
    string who, part, token;
    row >> who >> part;
    if (!owners.count(who))
      owners[who] = "org.replay.u" + to_string(owners.size());
    prof.setActiveApp(owners[who]);
    auto &mem = prof.habits();
    mem.breakSequence();
    vector<string> history;
    string before;
    now += 20;
    while (row >> token) {
      auto pos = token.find(':');
      auto word = token.substr(0, pos), py = token.substr(pos + 1);
      auto ctx = prof.habitContext();
      ctx.now = ++now;
      ctx.day = now / 86400;
      auto setContext = [&] {
        if (history.size() >= 2) {
          ctx.previous = history.back();
          ctx.penultimate = history[history.size() - 2];
        }
      };
      setContext();
      if (part == "fit")
        mem.commit(ctx, before, word, py, {}, {}, false, nullptr,
                   history.empty());
      before += word;
      history.push_back(word);
      if (history.size() > 5)
        history.erase(history.begin());
      if (part == "fit")
        continue;
      setContext();
      vector<char> code;
      try {
        code = PinyinEncoder::encodeFullPinyin(py);
      } catch (invalid_argument &) {
      }
      auto res = pred->predictWithScore(buildLmState(*ime, history), history,
                                        {code.data(), code.size()}, 49);
      auto dump = [&] {
        for (size_t i = 0; i < min<size_t>(3, res.size()); i++) {
          if (i)
            result << ' ';
          result << get<0>(res[i]);
        }
      };
      dump();
      result << '\t';
      H::Exposure exp;
      exp.context = ctx;
      exp.personal = mem.complete(ctx, before);
      PinyinPrediction::blendHabitsScored(res, exp, 49);
      dump();
      result << '\n';
    }
  }
}
