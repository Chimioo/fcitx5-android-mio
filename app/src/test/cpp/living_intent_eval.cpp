// SPDX-License-Identifier: LGPL-2.1-or-later
// Exact next-token evaluation. Query before observing the reference token.
#include <algorithm>
#include <fstream>
#include <iostream>
#include <sstream>
#include <libime/pinyin/pinyinliving.h>

int main(int argc, char **argv) {
    if (argc != 4 && argc != 5) return 1;
    const bool shortHistory = argc == 5 && std::string_view(argv[4]) == "short";
    libime::PinyinLivingModel model;
    if (!model.loadModelSync("app/src/learning/assets/usr/share/libime/mio_living.bin")) return 2;
    std::ifstream input(argv[1]);
    std::ofstream out(argv[3]);
    if (!input || !out) return 3;
    std::string line, speaker, phase, token;
    size_t row = 0;
    while (std::getline(input, line)) {
        ++row;
        std::istringstream stream(line);
        if (!(stream >> speaker >> phase)) return 4;
        if (phase != argv[2]) continue;
        libime::PinyinLivingModel::Context scope{speaker, 2, 1000};
        model.breakSequence();
        std::vector<std::string> prior;
        while (stream >> token) {
            const size_t sep = token.find(':');
            if (sep == std::string::npos) return 5;
            auto word = token.substr(0, sep);
            if (!prior.empty()) {
                auto history = std::span<const std::string>(prior);
                if (shortHistory && history.size() > 3) history = history.last(3);
                const auto candidates = model.predictNext(scope, history, {}, 12);
                int rank = 0;
                for (size_t k = 0; k < candidates.size(); ++k) {
                    if (candidates[k].word == word) rank = static_cast<int>(k + 1);
                }
                out << speaker << '\t' << row << '\t' << prior.size() << "\tN\t"
                    << prior.back() << '\t' << word << '\t' << rank << "\t0\n";
            }
            model.observeCommit(scope, prior, word, token.substr(sep + 1));
            prior.push_back(std::move(word));
        }
    }
    return out.flush() && out.tellp() > 0 ? 0 : 6;
}
