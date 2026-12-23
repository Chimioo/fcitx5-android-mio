// SPDX-License-Identifier: LGPL-2.1-or-later
// Anti-echo next-word association benchmark: tracks overall top1/top3,
// novel-word (not in recent 12 content words) top1/top3, and top-3 echo rate.
#include <algorithm>
#include <deque>
#include <fstream>
#include <iostream>
#include <sstream>
#include <string>
#include <vector>
#include <libime/pinyin/pinyinliving.h>

namespace {
bool isContentWord(std::string_view w) {
    // >= 2 UTF-8 Han characters (at least 6 bytes, all 3-byte UTF-8)
    return w.size() >= 6;
}
} // namespace

int main(int argc, char **argv) {
    const bool frozen = argc == 5 && std::string_view(argv[4]) == "--frozen";
    if (argc != 4 && !frozen) return 1;
    libime::PinyinLivingModel model;
    const char *modelPath = std::getenv("MIO_LIVING_MODEL");
    if (!modelPath || !*modelPath) modelPath = "app/src/learning/assets/usr/share/libime/mio_living.bin";
    if (!model.loadModelSync(modelPath)) return 2;
    std::ifstream input(argv[1]);
    std::ofstream out(argv[3]);
    if (!input || !out) return 3;

    std::string line, speaker, prevSpeaker, phase, token;
    size_t row = 0;
    uint64_t now = 1000;
    std::deque<std::string> recent;

    while (std::getline(input, line)) {
        ++row;
        std::istringstream stream(line);
        if (!(stream >> speaker >> phase)) return 4;
        if (phase != argv[2]) continue;
        if (speaker != prevSpeaker) {
            recent.clear();
            now += 600;
            prevSpeaker = speaker;
        } else {
            now += 5;
        }
        libime::PinyinLivingModel::Context scope{speaker, 2, now};
        std::vector<std::string> prior;
        while (stream >> token) {
            const size_t sep = token.find(':');
            if (sep == std::string::npos) return 5;
            auto word = token.substr(0, sep);
            if (!prior.empty()) {
                const auto candidates = model.predictNext(scope, prior, {}, 5);
                int rank = 0;
                int echoTop3 = 0;
                for (size_t k = 0; k < candidates.size(); ++k) {
                    if (candidates[k].word == word && rank == 0) {
                        rank = static_cast<int>(k + 1);
                    }
                    if (k < 3 && isContentWord(candidates[k].word) &&
                        std::find(recent.begin(), recent.end(), candidates[k].word) != recent.end()) {
                        ++echoTop3;
                    }
                }
                const bool targetIsRecent =
                    isContentWord(word) &&
                    std::find(recent.begin(), recent.end(), word) != recent.end();
                const bool targetIsContent = isContentWord(word);
                out << speaker << '\t' << row << '\t' << prior.size() << '\t'
                    << (targetIsContent ? 1 : 0) << '\t'
                    << (targetIsRecent ? 1 : 0) << '\t'
                    << rank << '\t' << echoTop3 << '\t'
                    << word << '\n';
            }
            // Preserve the same full clause prefix for the frozen control.
            if (!frozen) model.observeCommit(scope, prior, word, token.substr(sep + 1));
            if (isContentWord(word)) {
                recent.push_back(word);
                if (recent.size() > 12) recent.pop_front();
            }
            prior.push_back(std::move(word));
        }
        if (!frozen) model.finishClause(scope);
    }
    return out.flush() && out.tellp() > 0 ? 0 : 6;
}
