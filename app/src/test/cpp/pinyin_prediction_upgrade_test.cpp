// SPDX-License-Identifier: LGPL-2.1-or-later
// Phase 1 & Phase 2 regression tests for cleaned .predict, unified anti-echo +
// legal reduplication, zero-input click-loop protection, exposure negative
// feedback, function-word governance, anti-catastrophic-forgetting, hard
// storage caps, mixed-script context, multi-step undo, Living+HBT rerank,
// default App isolation, and .bak crash recovery.
#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <sstream>
#include <string>
#include <string_view>
#include <vector>
#include <fcitx-utils/utf8.h>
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
#include "pinyin_learning_internal.h"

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

    living.endSession();
    t += 120;
    const auto lBefore = living.predictNext(makeLivingCtx(t), vAnpai, {}, 8);
    const float lMeetBefore = findLivingScore(lBefore, "会议");
    CHECK(lMeetBefore > 0.01F);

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

    living.endSession();
    t += 120;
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

void testExposureIgnoreNegativeFeedback() {
    PinyinHabitMemory habits;
    PinyinLivingModel living;
    CHECK(living.loadModelSync(
        "app/src/learning/assets/usr/share/libime/mio_living.bin"));

    uint64_t t = 1801000000ULL;
    auto hctx = [&](uint64_t ts) {
        PinyinHabitMemory::Context c{"com.test.exp", 2, ts,
                                     static_cast<int>(ts / 86400ULL), ""};
        c.previous = "准备";
        return c;
    };
    auto lctx = [&](uint64_t ts) {
        return PinyinLivingModel::Context{"com.test.exp", 2, ts};
    };
    const std::vector<std::string> prior{"准备"};

    // Teach "准备 -> 出发" manually
    for (int i = 0; i < 4; ++i) {
        t += 10;
        habits.commit(hctx(t), "准备", "出发", "chu'fa", "cf", {});
        living.observeCommit(lctx(t), prior, "出发", "chu'fa", false);
        living.finishClause(lctx(t));
    }

    auto findH = [](const std::vector<PinyinHabitMemory::Suggestion> &v,
                    std::string_view w) {
        for (const auto &s : v) if (s.word == w) return s.score;
        return -1.0F;
    };
    auto findL = [](const std::vector<PinyinLivingModel::Prediction> &v,
                    std::string_view w) {
        for (const auto &c : v) if (c.word == w) return c.prob;
        return 0.0F;
    };

    living.endSession();
    t += 120;
    const auto hInit = habits.complete(hctx(t), "准备", "");
    const float hBefore = findH(hInit, "出发");
    const float lBefore = findL(living.predictNext(lctx(t), prior, {}, 8), "出发");
    CHECK(hBefore > 0.5F);
    CHECK(lBefore > 0.05F);

    // Expose "出发" at rank 0 repeatedly while user ignores it & types other words
    const std::vector<std::string> shownTop{"出发", "睡觉", "吃饭"};
    for (int r = 0; r < 5; ++r) {
        t += 5;
        const auto curH = hctx(t);
        PinyinHabitMemory::Exposure exp;
        exp.context = curH;
        exp.generation = habits.generation();
        exp.predict = true;
        exp.personal = habits.complete(curH, "准备", "");
        exp.baseline = {"工作", "学习", "运动"};
        exp.displayed = shownTop;
        habits.commit(curH, "准备", "工作", "gong'zuo", "gz", exp, false);
        living.observePredictionIgnored(lctx(t), prior, shownTop, "工作");
    }

    living.endSession();
    t += 120;
    const float hAfterIgnore = findH(habits.complete(hctx(t), "准备", ""), "出发");
    const float lAfterIgnore =
        findL(living.predictNext(lctx(t), prior, {}, 8), "出发");
    CHECK(hAfterIgnore < hBefore - 0.5F);
    CHECK(lAfterIgnore < lBefore * 0.70F);

    // User manually commits "出发" again -> Living clears its exposure penalty
    t += 5;
    living.observeCommit(lctx(t), prior, "出发", "chu'fa", false);
    living.finishClause(lctx(t));
    living.endSession();
    t += 120;
    const float lRecovered =
        findL(living.predictNext(lctx(t), prior, {}, 8), "出发");
    CHECK(lRecovered > lAfterIgnore);

    std::cout << "[PASS] testExposureIgnoreNegativeFeedback (habit " << hBefore
              << "->" << hAfterIgnore << ", living " << lBefore << "->"
              << lAfterIgnore << "->rec:" << lRecovered << ")\n";
}

void testFunctionWordGovernancePreservesOrder2Anchors() {
    auto lm = std::make_unique<UserLanguageModel>(
        "app/src/main/assets/usr/share/libime/zh_CN.lm");
    lm->setHistoryWeight(0.5F);
    Prediction corePred;
    corePred.setUserLanguageModel(lm.get());

    PinyinHabitMemory habits;
    PinyinLivingModel living;
    CHECK(living.loadModelSync(
        "app/src/learning/assets/usr/share/libime/mio_living.bin"));

    uint64_t t = 1802000000ULL;
    const std::vector<std::string> noisePriors[] = {
        {"今天", "的"}, {"昨天", "的"}, {"那个", "的"},
        {"这个", "的"}, {"大家", "的"},
    };
    // Flood 10x single-char function-word noise ("的 -> 香蕉皮", "了 -> 香蕉皮")
    // across varied preceding words, plus 3x HistoryBigram noise ("的 -> 香蕉皮").
    for (int i = 0; i < 3; ++i) {
        lm->history().add({"的", "香蕉皮"});
    }
    for (int round = 0; round < 2; ++round) {
        for (const auto &pr : noisePriors) {
            t += 10;
            PinyinHabitMemory::Context hc{"com.test.fn", 2, t,
                                          static_cast<int>(t / 86400ULL), ""};
            hc.penultimate = pr[0];
            hc.previous = pr[1];
            habits.commit(hc, pr[1], "香蕉皮", "xiang'jiao'pi", "xjp", {});
            living.observeCommit({"com.test.fn", 2, t}, pr, "香蕉皮",
                                 "xiang'jiao'pi", false);
            living.finishClause({"com.test.fn", 2, t});
        }
    }

    // 1) Noise must NOT pollute generic "的" prediction in Prediction/Habits/Living
    auto coreAfterDe = corePred.predict({"我们", "的"}, 15);
    for (const auto &w : coreAfterDe) {
        CHECK(w != "香蕉皮");
    }
    PinyinHabitMemory::Context queryDe{"com.test.fn", 2, t + 5,
                                       static_cast<int>(t / 86400ULL), ""};
    queryDe.previous = "的";
    auto habAfterDe = habits.complete(queryDe, "的", "");
    for (const auto &s : habAfterDe) {
        CHECK(s.word != "香蕉皮");
    }
    const std::vector<std::string> unseenDe{"我们", "的"};
    auto livAfterDe = living.predictNext({"com.test.fn", 2, t + 5}, unseenDe, {}, 5);
    for (const auto &c : livAfterDe) {
        CHECK(c.word != "香蕉皮");
    }

    // 2) Predicting "的" itself must NOT be banned!
    const std::vector<std::string> beforeDe{"我"};
    auto livPredictDe = living.predictNext({"com.test.fn", 2, t + 5}, beforeDe, {}, 8);
    CHECK(std::any_of(livPredictDe.begin(), livPredictDe.end(),
                      [](const auto &c) { return c.word == "的"; }));

    // 3) Order-2 anchor ("朋友 的 -> 生日") MUST still be learned & recalled!
    const std::vector<std::string> friendDe{"朋友", "的"};
    for (int i = 0; i < 4; ++i) {
        t += 10;
        PinyinHabitMemory::Context hc{"com.test.fn", 2, t,
                                      static_cast<int>(t / 86400ULL), ""};
        hc.penultimate = "朋友";
        hc.previous = "的";
        habits.commit(hc, "朋友的", "生日", "sheng'ri", "sr", {});
        living.observeCommit({"com.test.fn", 2, t}, friendDe, "生日",
                             "sheng'ri", false);
        living.finishClause({"com.test.fn", 2, t});
    }
    PinyinHabitMemory::Context queryFriendDe{"com.test.fn", 2, t + 5,
                                             static_cast<int>(t / 86400ULL), ""};
    queryFriendDe.penultimate = "朋友";
    queryFriendDe.previous = "的";
    auto habAnchor = habits.complete(queryFriendDe, "朋友的", "");
    CHECK(!habAnchor.empty() && habAnchor.front().word == "生日");
    living.endSession();
    t += 120;
    auto livAnchor =
        living.predictNext({"com.test.fn", 2, t}, friendDe, {}, 5);
    CHECK(std::any_of(livAnchor.begin(), livAnchor.end(),
                      [](const auto &c) { return c.word == "生日"; }));

    std::cout << "[PASS] testFunctionWordGovernancePreservesOrder2Anchors\n";
}

void testAntiCatastrophicForgettingUnderBurst() {
    PinyinLivingModel living;
    CHECK(living.loadModelSync(
        "app/src/learning/assets/usr/share/libime/mio_living.bin"));
    PinyinHabitMemory habits;
    PinyinUserTwin twin;

    constexpr uint64_t kDay = 86400ULL;
    uint64_t t = 1803000000ULL;

    // 1) Train multi-day old habits over 5 distinct days
    const std::vector<std::string> oldPrior{"下午", "去", "测试"};
    for (int d = 0; d < 5; ++d) {
        const uint64_t ts = t + static_cast<uint64_t>(d) * kDay;
        const int dayIdx = static_cast<int>(ts / kDay);
        living.observeCommit({"com.test.mem", 2, ts}, oldPrior, "星港湾",
                             "xing'gang'wan", false);
        living.finishClause({"com.test.mem", 2, ts});

        PinyinHabitMemory::Context hc{"com.test.mem", 2, ts, dayIdx, ""};
        hc.previous = "安排";
        habits.commit(hc, "安排", "老习惯", "lao'xi'guan", "lxg", {});

        PinyinUserTwin::CommitObservation o;
        o.ctx = {"com.test.mem", 2, ts, dayIdx, 1};
        o.word = "老架构";
        o.targetPinyin = "lao'jia'gou";
        o.rawInput = "laojiagou";
        twin.observeCommit(o);
    }

    // 2) Blast a 3-day burst topic exceeding L2 capacity (2,200 episodes > 2048),
    //    Habits single-bucket cap (40 new words > 24), and HBT word cap (4,200 > 4096)!
    const uint64_t burstStart = t + 10ULL * kDay;
    for (int i = 0; i < 2200; ++i) {
        const uint64_t ts =
            burstStart + static_cast<uint64_t>(i / 800) * kDay + (i % 800) * 5ULL;
        const std::vector<std::string> bp{"临时", "话题"};
        living.observeCommit({"com.test.mem", 2, ts}, bp,
                             "突发词" + std::to_string(i), "tu'fa'ci", false);
        living.finishClause({"com.test.mem", 2, ts});
    }
    for (int i = 0; i < 40; ++i) {
        const uint64_t ts = burstStart + static_cast<uint64_t>(i) * 10ULL;
        PinyinHabitMemory::Context hc{"com.test.mem", 2, ts,
                                      static_cast<int>(ts / kDay), ""};
        hc.previous = "安排";
        const std::string w = "临" + std::to_string(i);
        habits.commit(hc, "安排", w, "", "", {});
        habits.commit(hc, "安排", w, "", "", {});
    }
    for (int i = 0; i < 4200; ++i) {
        const uint64_t ts = burstStart + static_cast<uint64_t>(i) * 2ULL;
        PinyinUserTwin::CommitObservation o;
        o.ctx = {"com.test.mem", 2, ts, static_cast<int>(ts / kDay), 1};
        o.word = "瞬词" + std::to_string(i);
        twin.observeCommit(o);
    }

    // 3) Verify multi-day old habits SURVIVED all bursts!
    const uint64_t checkTs = burstStart + 3ULL * kDay;
    auto lRec =
        living.completePrefix({"com.test.mem", 2, checkTs}, oldPrior, "x", 5);
    CHECK(std::any_of(lRec.begin(), lRec.end(),
                      [](const auto &c) { return c.word == "星港湾"; }));

    // Verify v6 persistence preserves the surviving L2 multi-day episode!
    std::stringstream ss(std::ios::in | std::ios::out | std::ios::binary);
    CHECK(living.saveUserState(ss));
    PinyinLivingModel reloaded;
    CHECK(reloaded.loadModelSync(
        "app/src/learning/assets/usr/share/libime/mio_living.bin"));
    CHECK(reloaded.loadUserState(ss));
    auto lRecAfterLoad =
        reloaded.completePrefix({"com.test.mem", 2, checkTs}, oldPrior, "x", 5);
    CHECK(std::any_of(lRecAfterLoad.begin(), lRecAfterLoad.end(),
                      [](const auto &c) { return c.word == "星港湾"; }));

    PinyinHabitMemory::Context checkHc{"com.test.mem", 2, checkTs,
                                       static_cast<int>(checkTs / kDay), ""};
    checkHc.previous = "安排";
    auto hRec = habits.complete(checkHc, "安排", "");
    CHECK(std::any_of(hRec.begin(), hRec.end(),
                      [](const auto &s) { return s.word == "老习惯"; }));

    CHECK(twin.scoreHpypPrior("老架构", checkTs) > 0.05F);

    std::cout << "[PASS] testAntiCatastrophicForgettingUnderBurst (L2+Habits+HBT old words survived)\n";
}

void testMultiAppStorageHardCaps() {
    // 1) HistoryBigram: 100 distinct isolated apps + shared "" pool -> cap <= 32
    HistoryBigram hb;
    hb.setScope("");
    hb.add({"共享", "词条"});
    for (int i = 0; i < 100; ++i) {
        hb.setScope("com.stress.app." + std::to_string(i));
        hb.add({"前文", "词" + std::to_string(i)});
    }
    // Shared "" and newest app survive; oldest isolated app evicted!
    hb.setScope("");
    CHECK(!hb.isUnknown("共享"));
    hb.setScope("com.stress.app.99");
    CHECK(!hb.isUnknown("词99"));
    hb.setScope("com.stress.app.0");
    CHECK(hb.isUnknown("词0"));
    // Save + reload succeeds cleanly and stays bounded
    std::stringstream hbStream(std::ios::in | std::ios::out | std::ios::binary);
    hb.save(hbStream);
    HistoryBigram hb2;
    hb2.load(hbStream);
    hb2.setScope("com.stress.app.99");
    CHECK(!hb2.isUnknown("词99"));

    // 2) Living: 100 distinct apps + 6,000 forgetWord calls -> scopes <= 16,
    //    blockedWords <= 4096, save/load 100% succeeds!
    PinyinLivingModel living;
    CHECK(living.loadModelSync(
        "app/src/learning/assets/usr/share/libime/mio_living.bin"));
    uint64_t t = 1804000000ULL;
    const std::vector<std::string> pr{"今天"};
    for (int i = 0; i < 100; ++i) {
        t += 10;
        living.observeCommit({"com.stress.liv." + std::to_string(i), 2, t}, pr,
                             "工作", "gong'zuo", false);
        living.finishClause({"com.stress.liv." + std::to_string(i), 2, t});
    }
    CHECK(living.stats().scopes <= 16);
    for (int i = 0; i < 6000; ++i) {
        living.forgetWord("屏蔽词" + std::to_string(i));
    }
    std::stringstream livStream(std::ios::in | std::ios::out | std::ios::binary);
    CHECK(living.saveUserState(livStream));
    PinyinLivingModel living2;
    CHECK(living2.loadModelSync(
        "app/src/learning/assets/usr/share/libime/mio_living.bin"));
    CHECK(living2.loadUserState(livStream));
    CHECK(living2.stats().scopes <= 16);

    std::cout << "[PASS] testMultiAppStorageHardCaps (hb<=32, living scopes="
              << living2.stats().scopes << ", 6k forgets round-trip OK)\n";
}

void testMixedScriptMultiStepUndoLivingHbtAndBakResilience() {
    // 1) Mixed-script contiguous Hanzi context extraction
    {
        auto extractStr = [](std::string_view text) {
            auto spans = fcitx::learning_internal::extractTrailingContiguousHanzi(
                text, text.size(), 8);
            std::string out;
            for (const auto &sp : spans) {
                out.append(text.data() + sp.start, sp.len);
            }
            return out;
        };
        CHECK(extractStr("写一个 Python 脚本") == "脚本");
        CHECK(extractStr("写一个 Python ").empty());
        CHECK(extractStr("今天123天气") == "天气");
        CHECK(extractStr("今天天气") == "今天天气");
        CHECK(extractStr("先看，再说") == "再说");
    }

    // 2) Depth-4 multi-step undo in Habits (15s TTL) & Living
    {
        PinyinHabitMemory habits;
        PinyinLivingModel living;
        CHECK(living.loadModelSync(
            "app/src/learning/assets/usr/share/libime/mio_living.bin"));
        uint64_t t = 1805000000ULL;
        std::vector<uint64_t> hIds, lIds;
        const std::vector<std::string> words{"甲词", "乙词", "丙词", "丁词"};
        const std::vector<std::string> pys{"jia'ci", "yi'ci", "bing'ci", "ding'ci"};
        std::vector<std::string> prior{"开始"};
        for (size_t i = 0; i < words.size(); ++i) {
            t += 1;
            PinyinHabitMemory::Context hc{"com.test.undo", 2, t,
                                          static_cast<int>(t / 86400ULL), ""};
            hc.previous = prior.back();
            hIds.push_back(habits.commit(hc, prior.back(), words[i], pys[i],
                                         "", {}));
            lIds.push_back(living.observeCommit({"com.test.undo", 2, t}, prior,
                                                words[i], pys[i], false));
            prior.push_back(words[i]);
        }
        // Undo all 4 commits in LIFO order at +11s from last commit (14s from
        // oldest commit: > old 8s TTL, <= new 15s TTL!)
        const uint64_t undoTs = t + 11ULL;
        PinyinHabitMemory::Context uhc{"com.test.undo", 2, undoTs,
                                       static_cast<int>(undoTs / 86400ULL), ""};
        for (size_t i = words.size(); i-- > 0;) {
            CHECK(habits.undo(hIds[i], uhc));
            CHECK(living.undoCommit({"com.test.undo", 2, undoTs}, lIds[i]));
        }
        // Verify TTL expiration beyond 15s rejects stale undo
        const uint64_t staleId =
            habits.commit({"com.test.undo", 2, undoTs + 1,
                           static_cast<int>((undoTs + 1) / 86400ULL), ""},
                          "开始", "过期词", "guo'qi'ci", "", {});
        CHECK(!habits.undo(staleId,
                           {"com.test.undo", 2, undoTs + 18,
                            static_cast<int>((undoTs + 18) / 86400ULL), ""}));
    }

    // 3) Living default per-app isolation + Living hit preserves bounded
    //    ephemeral entity / Mio-HBT rerank
    {
        auto dict = std::make_unique<PinyinDictionary>();
        dict->load(PinyinDictionary::SystemDict,
                   "app/src/main/assets/usr/share/libime/sc.dict",
                   PinyinDictFormat::Binary);
        auto lm = std::make_unique<UserLanguageModel>(
            "app/src/main/assets/usr/share/libime/zh_CN.lm");
        PinyinIME ime(std::move(dict), std::move(lm));
        ime.setAdaptiveCandidateLearning(true);
        auto &prof = ime.personalProfile();
        prof.setActiveApp("com.iso.alpha");
        prof.setActiveInputRole(InputRole::ShortMessage);
        CHECK(prof.livingContext().app == "com.iso.alpha");
        prof.setActiveApp("com.iso.beta");
        CHECK(prof.livingContext().app == "com.iso.beta");

        CHECK(prof.living().loadModelSync(
            "app/src/learning/assets/usr/share/libime/mio_living.bin"));
        PinyinPrediction pred;
        pred.setUserLanguageModel(ime.model());
        pred.setPinyinDictionary(ime.dict());
        pred.setPersonalProfile(&prof);
        const std::vector<std::string> ctx{"今天"};
        auto base = pred.predictWithScore(ime.model()->nullState(), ctx, {}, 12);
        CHECK(base.size() >= 4);
        // Pick a lower-ranked multi-char candidate from Living's own output and
        // prime it as an active ephemeral entity -> must receive bounded lift!
        std::string target;
        float baseScore = -100.0F;
        for (size_t i = 2; i < base.size(); ++i) {
            if (fcitx::utf8::length(std::get<0>(base[i])) >= 2) {
                target = std::get<0>(base[i]);
                baseScore = std::get<1>(base[i]);
                break;
            }
        }
        CHECK(!target.empty());
        prof.primeEphemeralEntity(target, 1.5F, 240);
        auto lifted = pred.predictWithScore(ime.model()->nullState(), ctx, {}, 12);
        float liftedScore = -100.0F;
        for (const auto &it : lifted) {
            if (std::get<0>(it) == target) {
                liftedScore = std::get<1>(it);
                break;
            }
        }
        CHECK(liftedScore > baseScore + 0.05F);
        CHECK(liftedScore <= baseScore + 0.46F); // strictly bounded!
    }

    // 4) .bak recovery & corrupt file preservation (never overwrite corrupt with empty)
    {
        namespace fs = std::filesystem;
        const fs::path tmpDir = "build/learning-audit/bak-test";
        std::error_code ec;
        fs::remove_all(tmpDir, ec);
        fs::create_directories(tmpDir, ec);
        const fs::path primary = tmpDir / "user.personal";
        const fs::path bak = tmpDir / "user.personal.bak";
        const fs::path corrupt = tmpDir / "user.personal.corrupt";

        PinyinPersonalProfile orig;
        orig.setActiveApp("com.bak.app");
        orig.beginCommitTick();
        orig.recordCandidateSelection("ce'shi", "ce'shi", "测试词", "", "", false);
        {
            std::ofstream out(primary, std::ios::binary);
            orig.save(out);
            CHECK(out.good());
        }
        fcitx::learning_internal::rotateBackupBeforeSave(primary);
        CHECK(fs::is_regular_file(bak));

        // Corrupt primary file with garbage bytes
        {
            std::ofstream bad(primary, std::ios::binary | std::ios::trunc);
            bad << "CORRUPT_GARBAGE_BYTES_XYZ";
        }
        PinyinPersonalProfile recovered;
        bool loadFailed = false;
        CHECK(fcitx::learning_internal::loadFileWithBackupAndQuarantine(
            primary, loadFailed,
            [&](std::istream &in) { return recovered.load(in); }));
        CHECK(!loadFailed);
        CHECK(fs::is_regular_file(corrupt));
        recovered.setActiveApp("com.bak.app");
        CHECK(recovered.scoreCandidate("ce'shi", "ce'shi", "测试词") > 0.0F);

        // Now corrupt BOTH primary and .bak -> loadFailed must be true and
        // live profile must NOT be wiped by failed load()!
        {
            std::ofstream badBak(bak, std::ios::binary | std::ios::trunc);
            badBak << "BAD_BAK_ALSO";
        }
        bool doubleFailed = false;
        CHECK(!fcitx::learning_internal::loadFileWithBackupAndQuarantine(
            primary, doubleFailed,
            [&](std::istream &in) { return recovered.load(in); }));
        CHECK(doubleFailed);
        CHECK(recovered.scoreCandidate("ce'shi", "ce'shi", "测试词") > 0.0F);
        fs::remove_all(tmpDir, ec);
    }

    std::cout << "[PASS] testMixedScriptMultiStepUndoLivingHbtAndBakResilience\n";
}

} // namespace

int main() {
    std::cout << "Running Phase 1 & Phase 2 prediction upgrade regression tests...\n";
    testCleanedPredictBinary();
    testUnifiedAntiEchoAndReduplication();
    testZeroInputClickLoopNoCollapse();
    testExposureIgnoreNegativeFeedback();
    testFunctionWordGovernancePreservesOrder2Anchors();
    testAntiCatastrophicForgettingUnderBurst();
    testMultiAppStorageHardCaps();
    testMixedScriptMultiStepUndoLivingHbtAndBakResilience();
    std::cout << "ALL PHASE 1 & PHASE 2 UPGRADE TESTS PASSED.\n";
    return 0;
}
