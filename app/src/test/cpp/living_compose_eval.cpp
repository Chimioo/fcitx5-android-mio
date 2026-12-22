// SPDX-License-Identifier: LGPL-2.1-or-later
// Public home.tsv replay. No device/user files. Each phase starts cold.
#include <libime/core/userlanguagemodel.h>
#include <libime/pinyin/pinyincontext.h>
#include <libime/pinyin/pinyinime.h>
#include <libime/pinyin/pinyindictionary.h>
#include <libime/pinyin/pinyincorrectionprofile.h>
#include <libime/pinyin/pinyinpersonalprofile.h>
#include <libime/pinyin/pinyinliving.h>
#include <libime/pinyin/pinyinhabits.h>
#include <chrono>
#include <fstream>
#include <iostream>
#include <sstream>
#include <map>

using namespace libime;

int main(int argc, char **argv) {
    if (argc != 5) {
        std::cerr << "living_compose_eval home.tsv dev|test off|on|peer output.tsv\n";
        return 1;
    }
    std::ifstream input(argv[1]);
    std::ofstream out(argv[4]);
    const bool peerMode = std::string_view(argv[3]) == "peer";
    const bool enabled = peerMode || std::string_view(argv[3]) == "on";
    if (!input || !out) return 2;
    using Clause = std::vector<std::pair<std::string, std::string>>;
    std::map<std::string, std::vector<std::pair<int, Clause>>> rows;
    std::string line, user, phase, token;
    while (std::getline(input, line)) {
        std::istringstream in(line);
        if (!(in >> user >> phase)) return 3;
        if (phase != argv[2]) continue;
        int slot = 0;
        if (const auto at = user.find('@'); at != std::string::npos) {
            if (at + 2 != user.size() || user.back() < '1' || user.back() > '6') return 8;
            slot = user.back() - '0';
            user.resize(at);
        }
        auto &row = rows[user].emplace_back(slot, Clause{}).second;
        while (in >> token) {
            auto sep = token.find(':');
            if (sep == std::string::npos) return 4;
            row.emplace_back(token.substr(0, sep), token.substr(sep + 1));
        }
    }
    if (rows.empty()) return 5;
    for (const auto &[speaker, clauses] : rows) {
        auto dict = std::make_unique<PinyinDictionary>();
        dict->load(PinyinDictionary::SystemDict, "app/src/main/assets/usr/share/libime/sc.dict",
                   PinyinDictFormat::Binary);
        auto lm = std::make_unique<UserLanguageModel>("app/src/main/assets/usr/share/libime/zh_CN.lm");
        PinyinIME ime(std::move(dict), std::move(lm));
        ime.setNBest(2);
        ime.setBeamSize(20);
        ime.setFrameSize(40);
        ime.setWordCandidateLimit(15);
        ime.setScoreFilter(1.0f);
        ime.setAdaptiveCandidateLearning(true);
        ime.setCorrectionProfile(std::make_shared<PinyinCorrectionProfile>(
            BuiltinPinyinCorrectionProfile::SmartQwerty));
        ime.setFuzzyFlags(PinyinFuzzyFlags{PinyinFuzzyFlag::Correction,
            PinyinFuzzyFlag::SmartCorrection, PinyinFuzzyFlag::SmartCorrectionSwap,
            PinyinFuzzyFlag::SmartCorrectionInsert, PinyinFuzzyFlag::SmartCorrectionOmit});
        auto &profile = ime.personalProfile();
        profile.setActiveApp("org.mio.replay");
        profile.setActiveInputRole(InputRole::ShortMessage);
        profile.habits().setOption("livingModel", enabled);
        auto &living = profile.living();
        const char *modelPath = std::getenv("MIO_LIVING_MODEL");
        if (!modelPath || !*modelPath) modelPath = "app/src/learning/assets/usr/share/libime/mio_living.bin";
        if (enabled && !living.loadModelSync(modelPath))
            return 6;
        PinyinContext ctx(&ime);
        int cid = 0;
        int previous = 0;
        for (const auto &[slot, clause] : clauses) {
            if (slot != previous) {
                // Both runs end the volatile session on the same boundaries.
                living.endSession();
                profile.setLivingPeer(peerMode ? slot : 0);
                previous = slot;
            }
            ++cid;
            living.breakSequence();
            std::vector<std::string> prior;
            for (const auto &[word, py] : clause) {
                std::string full, initials;
                for (size_t i = 0; i < py.size(); ++i) {
                    if (!i || py[i-1] == '\'') initials += py[i];
                    if (py[i] != '\'') full += py[i];
                }
                auto query = [&](char mode, const std::string &raw) {
                    ctx.clear();
                    ctx.setContextWords(prior);
                    auto start = std::chrono::steady_clock::now();
                    ctx.type(raw);
                    auto &cands = ctx.candidates();
                    auto us = std::chrono::duration_cast<std::chrono::microseconds>(
                        std::chrono::steady_clock::now() - start).count();
                    int rank = 0;
                    for (size_t k = 0; k < cands.size(); ++k) {
                        if (ctx.candidateSelectLength(k) == raw.size() && cands[k].toString() == word) {
                            rank = static_cast<int>(k + 1);
                            break;
                        }
                    }
                    out << speaker << '\t' << cid << '\t' << prior.size() << '\t' << mode
                        << '\t' << raw << '\t' << word << '\t' << rank << '\t' << us << '\n';
                };
                query('F', full);
                if (initials.size() >= 2 && initials != full) query('J', initials);
                if (enabled) living.observeCommit(profile.livingContext(), prior, word, py);
                prior.push_back(word);
            }
            if (cid % 1000 == 0) std::cerr << speaker << ' ' << cid << '\n';
        }
    }
    return out.flush() ? 0 : 7;
}
