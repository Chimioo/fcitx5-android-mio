// SPDX-License-Identifier: LGPL-2.1-or-later
// Trace only public home.tsv. The scorer replays the same order in session_probe.py.
#include "pinyinliving.h"
#include <algorithm>
#include <fstream>
#include <iostream>
#include <sstream>
#include <string>
#include <vector>

// Synthetic data only. Clearing the scratch model precedes all corpus replay.
static bool checkUndo(libime::PinyinLivingModel &model) {
    libime::PinyinLivingModel::Context ctx{"lab", 2, 1000};
    const std::vector<std::string> prior{"准备", "去"};
    model.observeCommit(ctx, prior, "星港", "xing'gang");
    std::ostringstream saved, cleared;
    if (!model.undoLastCommit(ctx) || !model.saveUserState(saved)) return false;
    model.clearUserState();
    if (!model.saveUserState(cleared)) return false;
    std::cerr << "After undo, word retained: "
              << (saved.str().find("星港") != std::string::npos)
              << ", pinyin retained: "
              << (saved.str().find("xing'gang") != std::string::npos)
              << ", word after clear: "
              << (cleared.str().find("星港") != std::string::npos) << '\n';
    return true;
}

int main(int argc, char **argv) {
    if (argc == 3 && std::string(argv[1]) == "--check-undo") {
        libime::PinyinLivingModel scratch;
        return scratch.loadModelSync(argv[2]) && checkUndo(scratch) ? 0 : 6;
    }
    if (argc != 4) {
        std::cerr << "usage: session_trace MODEL home.tsv OUTPUT or --check-undo MODEL\n";
        return 1;
    }
    libime::PinyinLivingModel model;
    std::ifstream input(argv[2]);
    std::ofstream out(argv[3]);
    if (!input || !out || !model.loadModelSync(argv[1])) return 2;
    std::string line, user, split, token;
    uint64_t tick = 0;
    while (std::getline(input, line)) {
        std::istringstream row(line);
        if (!(row >> user >> split)) return 3;
        libime::PinyinLivingModel::Context ctx{user, 2, ++tick};
        model.breakSequence();
        std::vector<std::string> prior;
        while (row >> token) {
            const auto colon = token.find(':');
            if (colon == std::string::npos) return 4;
            auto word = token.substr(0, colon);
            auto py = token.substr(colon + 1);
            auto letters = py;
            std::erase(letters, '\'');
            out << tick << '\t' << user << '\t' << split << '\t' << word
                << '\t' << letters;
            if (split != "fit" && letters.size() >= 2 && !prior.empty()) {
                for (const auto &cand : model.completePrefix(ctx, prior, letters.substr(0, 2), 3)) {
                    if (!cand.pinyin.empty())
                        out << '\t' << cand.word << ':' << cand.prob;
                }
            }
            out << '\n';
            model.observeCommit(ctx, prior, word, py);
            prior.push_back(word);
        }
        if (tick % 5000 == 0) std::cerr << tick << " clauses\n";
    }
    return input.eof() && tick && out.flush() ? 0 : 5;
}
