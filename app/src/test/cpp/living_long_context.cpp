// SPDX-License-Identifier: LGPL-2.1-or-later
// Each input line is a space-separated prefix. Compare the same frozen
// predictor with just the last token, the last five, and the full clause.
#include <algorithm>
#include <iostream>
#include <sstream>
#include <libime/pinyin/pinyinliving.h>

using Model = libime::PinyinLivingModel;
using Words = std::vector<std::string>;

int main(int argc, char **argv) {
    Model model;
    if (!model.loadModelSync("app/src/learning/assets/usr/share/libime/mio_living.bin")) return 1;
    Model::Context c{"probe", 2, 1000};
    if (argc == 2 && std::string_view(argv[1]) == "--learn") {
        const std::pair<std::string, std::string> pairs[]{
            {"相机","镜头"}, {"手机","屏幕"}, {"电影","剧情"},
            {"考试","成绩"}, {"比赛","比分"}, {"小说","作者"}};
        for (std::string time : {"今天", "昨天", "刚才"}) {
            for (auto &[cue, next] : pairs) {
                Words prefix{cue, "我", time, "最", "想", "了解", "的"};
                model.observeCommit(c, prefix, next, {});
                model.finishClause(c);
            }
        }
        model.endSession();
    }
    std::string line, word;
    while (std::getline(std::cin, line)) {
        std::istringstream in(line);
        Words prefix;
        while (in >> word) prefix.push_back(word);
        if (prefix.empty()) return 2;
        bool first = true;
        for (size_t n : {size_t(1), size_t(5), prefix.size()}) {
            if (!first) std::cout << '\t';
            first = false;
            auto view = std::span<const std::string>(prefix).last(std::min(n, prefix.size()));
            auto result = model.predictNext(c, view, {}, 3);
            for (size_t i = 0; i < 3; ++i) {
                if (i) std::cout << ' ';
                if (i < result.size()) std::cout << result[i].word;
            }
        }
        std::cout << '\n';
    }
}
