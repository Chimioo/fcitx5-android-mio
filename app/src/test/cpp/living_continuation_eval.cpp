// SPDX-License-Identifier: LGPL-2.1-or-later
// Paired replay at every commit, including clause-final false positives.
// No future words are supplied to prediction or used to change the trajectory.
#include <algorithm>
#include <chrono>
#include <fstream>
#include <iostream>
#include <map>
#include <sstream>
#include <libime/core/userlanguagemodel.h>
#include <libime/pinyin/pinyinime.h>
#include <libime/pinyin/pinyinliving.h>
#include <libime/pinyin/pinyinpersonalprofile.h>
#include <libime/pinyin/pinyinprediction.h>

using namespace libime;
using Clause = std::vector<std::pair<std::string, std::string>>;
using List = PinyinPrediction::ScoredCandidates;
using Source = PinyinPredictionSource;

static auto history(PinyinPersonalProfile &profile, const std::vector<std::string> &prefix) {
    auto ctx = profile.habitContext();
    if (!prefix.empty()) ctx.previous = prefix.back();
    if (prefix.size() > 1) ctx.penultimate = prefix[prefix.size()-2];
    return ctx;
}

static std::string preceding(const std::vector<std::string> &words) {
    std::string text;
    for (const auto &w : words) text += w;
    return text;
}

static void logTop(std::ostream &out, const List &rows) {
    for (size_t j = 0; j < 5; ++j) {
        out << '\t';
        if (j < rows.size() && std::get<2>(rows[j]) == Source::Model)
            out << std::get<0>(rows[j]);
    }
}

int main(int argc, char **argv) {
    if (argc != 4) {
        std::cerr << "continuation home.tsv dev|test output.tsv\n";
        return 1;
    }
    List check;
    for (auto w : {"一", "二", "三", "四", "一起"}) check.emplace_back(w, -1.F, Source::Model);
    const auto original = check;
    if (PinyinPrediction::blendContinuation(check, "一会", 3) ||
        PinyinPrediction::blendContinuation(check, "一", 5) ||
        PinyinPrediction::blendContinuation(check, "再见", 5) || check != original ||
        !PinyinPrediction::blendContinuation(check, "一起", 5) ||
        check.size() != 5 || std::get<0>(check[3]) != "一起" ||
        !PinyinPrediction::blendContinuation(check, "一会", 5) ||
        check.size() != 5 || !std::equal(check.begin(), check.begin()+3, original.begin())) return 9;

    std::ifstream input(argv[1]);
    std::ofstream out(argv[3]);
    if (!input || !out) return 2;
    std::map<std::string, std::vector<Clause>> users;
    std::string line, name, phase, token;
    while (std::getline(input, line)) {
        std::istringstream in(line);
        if (!(in >> name >> phase)) return 3;
        if (phase != argv[2]) continue;
        auto &clause = users[name].emplace_back();
        while (in >> token) {
            auto split = token.find(':');
            if (split == std::string::npos) return 4;
            clause.emplace_back(token.substr(0, split), token.substr(split+1));
        }
    }
    if (users.empty()) return 5;
    for (auto &[speaker, clauses] : users) {
        auto dict = std::make_unique<PinyinDictionary>();
        dict->load(PinyinDictionary::SystemDict, "app/src/main/assets/usr/share/libime/sc.dict",
                   PinyinDictFormat::Binary);
        auto lm = std::make_unique<UserLanguageModel>("app/src/main/assets/usr/share/libime/zh_CN.lm");
        PinyinIME ime(std::move(dict), std::move(lm));
        ime.setAdaptiveCandidateLearning(true);
        PinyinPrediction pred;
        pred.setUserLanguageModel(ime.model());
        pred.setPinyinDictionary(ime.dict());
        auto &profile = ime.personalProfile();
        pred.setPersonalProfile(&profile);
        profile.setActiveApp("org.mio.replay");
        profile.setActiveInputRole(InputRole::ShortMessage);
        auto &habits = profile.habits();
        habits.setOption("livingModel", true);
        auto &living = profile.living();
        if (!living.loadModelSync("app/src/learning/assets/usr/share/libime/mio_living.bin")) return 6;
        int cid = 0;
        for (auto &clause : clauses) {
            ++cid;
            habits.breakSequence();
            std::vector<std::string> prior;
            auto state = ime.model()->beginState();
            for (const auto &[w, py] : clause) {
                habits.commit(history(profile, prior), preceding(prior), w, py, {}, {});
                living.observeCommit(profile.livingContext(), prior, w, py);
                prior.push_back(w);
                State next;
                WordNode node(w, ime.model()->index(w));
                ime.model()->LanguageModel::score(state, node, next);
                state = next;
                std::vector<std::string> recent(prior.end() - std::min<size_t>(5, prior.size()), prior.end());
                auto list = pred.predictWithScore(state, recent, {}, 49);
                PinyinHabitMemory::Exposure e;
                e.context = history(profile, recent);
                e.generation = habits.generation();
                e.predict = true;
                e.personal = habits.complete(e.context, preceding(recent), {});
                PinyinPrediction::blendHabitsScored(list, e, 49);
                out << speaker << '\t' << cid << '\t' << w << '\t' << py;
                logTop(out, list);
                const auto t0 = std::chrono::steady_clock::now();
                auto tail = living.predictContinuation(profile.livingContext(), prior);
                const bool changed = PinyinPrediction::blendContinuation(list, tail, 49);
                const auto ns = std::chrono::duration_cast<std::chrono::nanoseconds>(
                    std::chrono::steady_clock::now() - t0).count();
                logTop(out, list);
                out << '\t' << (changed ? tail : "") << '\t' << ns << '\n';
            }
            living.finishClause(profile.livingContext());
        }
        std::cerr << speaker << ' ' << cid << " bytes " << living.stats().bytes << '\n';
    }
    return out.flush() ? 0 : 7;
}
