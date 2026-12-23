// SPDX-License-Identifier: LGPL-2.1-or-later
// Phase 1 regression tests for cleaned .predict, unified anti-echo + legal
// reduplication, and zero-input prediction positive-feedback cut.
#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <fstream>
#include <iostream>
#include <sstream>
#include <string>
#include <string_view>
#include <vector>
#include <libime/core/datrie.h>
#include <libime/core/prediction.h>
#include <libime/core/userlanguagemodel.h>
#include <libime/pinyin/pinyindictionary.h>
#include <libime/pinyin/pinyinhabits.h>
#include <libime/pinyin/pinyinime.h>
#include <libime/pinyin/pinyinliving.h>
#include <libime/pinyin/pinyinpersonalprofile.h>
#include <libime/pinyin/pinyinprediction.h>
#include <libime/pinyin/pinyinusertwin.h>

using namespace libime;

#define CHECK(cond)                                                            \
    do {                                                                       \
        if (!(cond)) {                                                         \
            std::cerr << "[FAIL] " << __FILE__ << ":" << __LINE__ << ": "      \
                      << #cond << "\n";                                        \
            std::exit(1);                                                      \
        }                                                                      \
    } while (false)

namespace {

void testCleanedPredictBinary() {
    std::ifstream in("app/src/main/assets/usr/share/libime/zh_CN.lm.predict",
                     std::ios::binary);
    CHECK(in.good());
    DATrie<float> trie(in);
    CHECK(!trie.empty());

    size_t totalEntries = 0;
    size_t invalidTargets = 0;
    size_t illegalSelfLoops = 0;
    size_t suffixOverlapEchoes = 0;
    size_t legalRedupLoops = 0;

    std::string keyBuf;
    trie.foreach([&](float, size_t len, uint64_t pos) {
        trie.suffix(keyBuf, len, pos);
        const auto sep = keyBuf.find('|');
        if (sep == std::string::npos) {
            return true;
        }
        ++totalEntries;
        const std::string_view prev(keyBuf.data(), sep);
        const std::string_view target(keyBuf.data() + sep + 1,
                                      keyBuf.size() - sep - 1);
        if (PinyinPrediction::isInvalidTarget(target)) {
            ++invalidTargets;
        }
        if (prev == target) {
            if (PinyinPrediction::isLegalReduplication(prev, target)) {
                ++legalRedupLoops;
            } else {
                ++illegalSelfLoops;
            }
        } else if (prev.size() > target.size() && prev.ends_with(target)) {
            ++suffixOverlapEchoes;
        }
        return true;
    });

    std::cout << "[PASS] testCleanedPredictBinary: entries=" << totalEntries
              << " legalRedup=" << legalRedupLoops
              << " invalid=" << invalidTargets
              << " illegalSelf=" << illegalSelfLoops
              << " suffixEcho=" << suffixOverlapEchoes << "\n";
    CHECK(totalEntries > 50000);
    CHECK(invalidTargets == 0);
    CHECK(illegalSelfLoops == 0);
    CHECK(suffixOverlapEchoes == 0);
    CHECK(legalRedupLoops > 0);
}

void testUnifiedAntiEchoAndReduplication() {
    // 1) Facade predicate checks: illegal echoes vs legal Chinese reduplication
    CHECK(PinyinPrediction::isInvalidTarget("，"));
    CHECK(PinyinPrediction::isInvalidTarget("。"));
    CHECK(PinyinPrediction::isInvalidTarget("..."));
    CHECK(PinyinPrediction::isInvalidTarget("<unk>"));
    CHECK(!PinyinPrediction::isInvalidTarget("问题"));

    using Vec = std::vector<std::string>;
    CHECK(PinyinPrediction::isEchoCandidate(Vec{"项目"}, "项目"));
    CHECK(PinyinPrediction::isEchoCandidate(Vec{"没问题"}, "问题"));
    CHECK(PinyinPrediction::isEchoCandidate(Vec{"解决方案"}, "方案"));
    CHECK(PinyinPrediction::isEchoCandidate(Vec{"看", "看"}, "看"));
    CHECK(PinyinPrediction::isEchoCandidate(Vec{"看看"}, "看"));
    CHECK(PinyinPrediction::isEchoCandidate(Vec{"考虑", "考虑"}, "考虑"));

    // Legal reduplications are allowed on first repeat
    CHECK(PinyinPrediction::isLegalReduplication("看", "看"));
    CHECK(PinyinPrediction::isLegalReduplication("考虑", "考虑"));
    CHECK(PinyinPrediction::isLegalReduplication("休息", "休息"));
    CHECK(!PinyinPrediction::isEchoCandidate(Vec{"看"}, "看"));
    CHECK(!PinyinPrediction::isEchoCandidate(Vec{"考虑"}, "考虑"));
    CHECK(!PinyinPrediction::isEchoCandidate(Vec{"休息"}, "休息"));
    CHECK(!PinyinPrediction::isEchoCandidate(Vec{"今天"}, "天气"));

    // 2) Core Prediction + HistoryBigram anti-echo
    auto lm = std::make_unique<UserLanguageModel>(
        "app/src/main/assets/usr/share/libime/zh_CN.lm");
    lm->setHistoryWeight(0.6F);
    for (int i = 0; i < 6; ++i) {
        lm->history().add({"没问题", "问题"});
        lm->history().add({"项目", "项目"});
        lm->history().add({"你好", "，"});
        lm->history().add({"没问题", "明天"});
    }
    Prediction corePred;
    corePred.setUserLanguageModel(lm.get());
    auto coreRes = corePred.predict({"没问题"}, 20);
    for (const auto &w : coreRes) {
        CHECK(!PinyinPrediction::isInvalidTarget(w));
        CHECK(w != "问题");
        CHECK(w != "没问题");
    }
    auto selfRes = corePred.predict({"项目"}, 20);
    for (const auto &w : selfRes) {
        CHECK(w != "项目");
    }
    auto puncRes = corePred.predict({"你好"}, 20);
    for (const auto &w : puncRes) {
        CHECK(!PinyinPrediction::isInvalidTarget(w));
    }

    // 3) PinyinHabitMemory::complete & blendHabitsScored anti-echo
    PinyinHabitMemory habits;
    PinyinHabitMemory::Context hctx{"com.test.chat", 2, 1800000000ULL, 100, ""};
    hctx.previous = "没问题";
    for (int i = 0; i < 4; ++i) {
        habits.commit(hctx, "没问题", "问题", "wen'ti", "wt", {});
        habits.commit(hctx, "没问题", "我马上", "wo'ma'shang", "wms", {});
        habits.commit(hctx, "项目", "项目", "xiang'mu", "xm", {});
    }
    auto hSug = habits.complete(hctx, "没问题", "");
    for (const auto &s : hSug) {
        CHECK(s.word != "问题");
        CHECK(s.word != "没问题");
    }
    auto seqSug = habits.recallSequenceCandidates(hctx, "没问题", 8);
    for (const auto &[w, _] : seqSug) {
        CHECK(w != "问题");
        CHECK(w != "没问题");
    }
    PinyinPrediction::ScoredCandidates ranked{
        {"明天", -1.0F, PinyinPredictionSource::Model},
        {"好的", -1.2F, PinyinPredictionSource::Model},
    };
    PinyinHabitMemory::Exposure exp;
    exp.context = hctx;
    exp.personal.push_back(
        {"问题", "wen'ti", 3.5F, PinyinHabitMemory::ContextMatch, 5, true, false});
    exp.personal.push_back(
        {"我马上", "wo'ma'shang", 2.8F, PinyinHabitMemory::ContextMatch, 4, true, false});
    PinyinPrediction::blendHabitsScored(ranked, exp, 8, false);
    for (const auto &item : ranked) {
        CHECK(std::get<0>(item) != "问题");
    }
    CHECK(std::any_of(ranked.begin(), ranked.end(),
                      [](const auto &it) { return std::get<0>(it) == "我马上"; }));

    // 4) PinyinLivingModel::predictNext & completePrefix anti-echo
    PinyinLivingModel living;
    CHECK(living.loadModelSync(
        "app/src/learning/assets/usr/share/libime/mio_living.bin"));
    PinyinLivingModel::Context lctx{"com.test.chat", 2, 1800000000ULL};
    const Vec vNoProb{"没问题"};
    const Vec vProj{"项目"};
    for (int i = 0; i < 4; ++i) {
        living.observeCommit(lctx, vNoProb, "问题", "wen'ti", false);
        living.observeCommit(lctx, vProj, "项目", "xiang'mu", false);
        living.finishClause(lctx);
    }
    auto livNext = living.predictNext(lctx, vNoProb, {}, 8);
    for (const auto &c : livNext) {
        CHECK(c.word != "问题");
        CHECK(c.word != "没问题");
    }
    auto livSelf = living.predictNext(lctx, vProj, {}, 8);
    for (const auto &c : livSelf) {
        CHECK(c.word != "项目");
    }
    auto livPref = living.completePrefix(lctx, vNoProb, "w", 8);
    for (const auto &c : livPref) {
        CHECK(c.word != "问题");
    }

    // 5) Mio-HBT burst disabled for zero-input prediction (isPredict=true)
    PinyinUserTwin twin;
    PinyinUserTwin::CommitObservation obs;
    obs.ctx = PinyinUserTwin::Context{"com.test.chat", 2, 1800000010ULL, 100, 1};
    obs.word = "重构";
    obs.targetPinyin = "chong'gou";
    obs.rawInput = "chonggou";
    twin.observeCommit(obs);
    const auto composeScore =
        twin.scoreCandidateTwin("重构", obs.ctx.now, /*isPredict=*/false);
    const auto predictScore =
        twin.scoreCandidateTwin("重构", obs.ctx.now, /*isPredict=*/true);
    CHECK(composeScore.hpyp > predictScore.hpyp + 0.01F);

    std::cout << "[PASS] testUnifiedAntiEchoAndReduplication (composeHpyp="
              << composeScore.hpyp << " predictHpyp=" << predictScore.hpyp
              << ")\n";
}

void testZeroInputClickLoopNoCollapse() {
    PinyinPersonalProfile profile;
    profile.setActiveApp("com.test.loop");
    profile.setActiveInputRole(InputRole::ShortMessage);
    auto &habits = profile.habits();
    habits.setOption("variableOrder", true);
    habits.setOption("livingModel", true);
    auto &living = profile.living();
    CHECK(living.loadModelSync(
        "app/src/learning/assets/usr/share/libime/mio_living.bin"));
    auto &twin = profile.userTwin();

    uint64_t t = 1800500000ULL;
    auto makeHabitCtx = [&](uint64_t ts) {
        PinyinHabitMemory::Context c{"com.test.loop", 2, ts,
                                     static_cast<int>(ts / 86400ULL), ""};
        c.previous = "安排";
        return c;
    };
    auto makeLivingCtx = [&](uint64_t ts) {
        return PinyinLivingModel::Context{"com.test.loop", 2, ts};
    };
    auto makeTwinCtx = [&](uint64_t ts) {
        return PinyinUserTwin::Context{"com.test.loop", 2, ts,
                                       static_cast<int>(ts / 86400ULL), 1};
    };

    const std::vector<std::string> vAnpai{"安排"};

    // Seed genuine manual ground truth: "安排 -> 工作" (4x) > "安排 -> 会议" (2x)
    for (int i = 0; i < 4; ++i) {
        t += 10;
        habits.commit(makeHabitCtx(t), "安排", "工作", "gong'zuo", "gz", {});
        living.observeCommit(makeLivingCtx(t), vAnpai, "工作", "gong'zuo", false);
        living.finishClause(makeLivingCtx(t));
        PinyinUserTwin::CommitObservation o;
        o.ctx = makeTwinCtx(t);
        o.word = "工作";
        o.targetPinyin = "gong'zuo";
        o.rawInput = "gongzuo";
        twin.observeCommit(o);
    }
    for (int i = 0; i < 2; ++i) {
        t += 10;
        habits.commit(makeHabitCtx(t), "安排", "会议", "hui'yi", "hy", {});
        living.observeCommit(makeLivingCtx(t), vAnpai, "会议", "hui'yi", false);
        living.finishClause(makeLivingCtx(t));
        PinyinUserTwin::CommitObservation o;
        o.ctx = makeTwinCtx(t);
        o.word = "会议";
        o.targetPinyin = "hui'yi";
        o.rawInput = "huiyi";
        twin.observeCommit(o);
    }
    // Seed a genuine turn-start opener "早上好"
    for (int i = 0; i < 2; ++i) {
        t += 10;
        auto oc = makeHabitCtx(t);
        oc.previous.clear();
        habits.commit(oc, "", "早上好", "zao'shang'hao", "zsh", {}, false,
                      nullptr, /*isTurnStart=*/true);
    }

    auto findHabitScore = [](const std::vector<PinyinHabitMemory::Suggestion> &v,
                             std::string_view w) {
        for (const auto &s : v) {
            if (s.word == w) return s.score;
        }
        return -1.0F;
    };
    auto findLivingScore = [](const std::vector<PinyinLivingModel::Prediction> &v,
                              std::string_view w) {
        for (const auto &c : v) {
            if (c.word == w) return c.prob;
        }
        return -1.0F;
    };

    auto extractH4Lines = [&]() {
        std::ostringstream ss;
        habits.save(ss);
        std::string out, line;
        std::istringstream iss(ss.str());
        while (std::getline(iss, line)) {
            if (line.starts_with("H4\tentry ") || line.starts_with("H4\ttri ") ||
                line.starts_with("H4\tng ")) {
                out += line;
                out.push_back('\n');
            }
        }
        return out;
    };
    const std::string h4Before = extractH4Lines();

    const auto hBefore = habits.complete(makeHabitCtx(t), "安排", "");
    const float hWorkBefore = findHabitScore(hBefore, "工作");
    const float hMeetBefore = findHabitScore(hBefore, "会议");
    CHECK(hWorkBefore > hMeetBefore && hMeetBefore > 0.0F);

    auto opCtxBefore = makeHabitCtx(t);
    opCtxBefore.previous.clear();
    const auto opsBefore = habits.openers(opCtxBefore, 4);
    const float opBefore = findHabitScore(opsBefore, "早上好");
    CHECK(opBefore > 0.0F);

    const auto lBefore = living.predictNext(makeLivingCtx(t), vAnpai, {}, 8);
    const float lMeetBefore = findLivingScore(lBefore, "会议");

    const float twinHpypBefore = twin.scoreHpypPrior("会议", t);
    const float twinPersBefore = twin.scorePersonaWord("会议");
    const float twinTopicBefore = twin.scoreTopicWord("会议");
    const float twinTrustPBefore = twin.channelTrust("persona");
    const float twinTrustTBefore = twin.channelTrust("topic");

    // Simulate 100 rounds of clicking the rank-1 prediction "会议" + 50 opener taps!
    for (int round = 0; round < 100; ++round) {
        t += 2;
        const auto hctx = makeHabitCtx(t);
        PinyinHabitMemory::Exposure exp;
        exp.context = hctx;
        exp.generation = habits.generation();
        exp.predict = true;
        exp.personal = hBefore;
        exp.baseline = {"工作", "会议", "时间"};
        exp.displayed = {"工作", "会议", "时间"};
        habits.commit(hctx, "安排", "会议", "", "", exp, /*prediction=*/true);

        living.observeCommit(makeLivingCtx(t), vAnpai, "会议", "",
                             /*isPredictionPick=*/true);
        living.finishClause(makeLivingCtx(t));

        PinyinUserTwin::CommitObservation pObs;
        pObs.ctx = makeTwinCtx(t);
        pObs.word = "会议";
        pObs.displayedRank = 1; // previously gave 1.25x HPYP / 1.35x Persona!
        pObs.skippedTopWord = "工作";
        pObs.isPrediction = true;
        twin.observeCommit(pObs);

        if (round < 50) {
            auto oc = makeHabitCtx(t);
            oc.previous.clear();
            habits.acceptOpener(oc, "早上好");
        }
    }

    // Persistent habit & AdaptiveOrder tables must be byte-for-byte unchanged!
    const std::string h4After = extractH4Lines();
    CHECK(h4After == h4Before);

    // Clear transient scene state before comparing static scores
    habits.clearSession();
    const auto hAfter = habits.complete(makeHabitCtx(t), "安排", "");
    const float hWorkAfter = findHabitScore(hAfter, "工作");
    const float hMeetAfter = findHabitScore(hAfter, "会议");
    CHECK(hWorkAfter > hMeetAfter);
    CHECK(hMeetAfter <= hMeetBefore + 1e-3F);

    auto opCtxAfter = makeHabitCtx(t);
    opCtxAfter.previous.clear();
    const float opAfter = findHabitScore(habits.openers(opCtxAfter, 4), "早上好");
    CHECK(opAfter <= opBefore + 1e-3F);

    const auto lAfter = living.predictNext(makeLivingCtx(t), vAnpai, {}, 8);
    const float lMeetAfter = findLivingScore(lAfter, "会议");
    CHECK(lMeetAfter <= lMeetBefore + 1e-3F);

    // Mio-HBT must show ZERO positive growth across 100 rank-1 prediction taps!
    CHECK(twin.scoreHpypPrior("会议", t) <= twinHpypBefore + 1e-4F);
    CHECK(twin.scorePersonaWord("会议") <= twinPersBefore + 1e-4F);
    CHECK(twin.scoreTopicWord("会议") <= twinTopicBefore + 1e-4F);
    CHECK(twin.channelTrust("persona") <= twinTrustPBefore + 1e-4F);
    CHECK(twin.channelTrust("topic") <= twinTrustTBefore + 1e-4F);

    // Undo of a prediction tap must still succeed cleanly across all 3 engines
    t += 2;
    const auto uhctx = makeHabitCtx(t);
    PinyinHabitMemory::Exposure uexp;
    uexp.context = uhctx;
    uexp.generation = habits.generation();
    uexp.predict = true;
    uexp.personal = hAfter;
    uexp.baseline = {"工作", "会议"};
    uexp.displayed = {"工作", "会议"};
    const uint64_t hid =
        habits.commit(uhctx, "安排", "会议", "", "", uexp, /*prediction=*/true);
    CHECK(hid != 0);
    CHECK(habits.undo(hid, uhctx));
    const float hMeetUndone =
        findHabitScore(habits.complete(uhctx, "安排", ""), "会议");
    CHECK(hMeetUndone < hMeetAfter);

    const uint64_t lid = living.observeCommit(makeLivingCtx(t), vAnpai, "会议",
                                              "", /*isPredictionPick=*/true);
    CHECK(lid != 0);
    CHECK(living.undoCommit(makeLivingCtx(t), lid));

    PinyinUserTwin::CommitObservation uObs;
    uObs.ctx = makeTwinCtx(t);
    uObs.word = "会议";
    uObs.displayedRank = 1;
    uObs.isPrediction = true;
    twin.observeCommit(uObs);
    CHECK(twin.observeUndo("会议", false));

    std::cout << "[PASS] testZeroInputClickLoopNoCollapse (hMeet " << hMeetBefore
              << "->" << hMeetAfter << ", undo->" << hMeetUndone
              << ", lMeet " << lMeetBefore << "->" << lMeetAfter
              << ", twinHpyp " << twinHpypBefore << "->"
              << twin.scoreHpypPrior("会议", t) << ")\n";
}

} // namespace

int main() {
    std::cout << "Running Phase 1 prediction upgrade regression tests...\n";
    testCleanedPredictBinary();
    testUnifiedAntiEchoAndReduplication();
    testZeroInputClickLoopNoCollapse();
    std::cout << "ALL PHASE 1 UPGRADE TESTS PASSED.\n";
    return 0;
}
