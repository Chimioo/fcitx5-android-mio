// SPDX-License-Identifier: LGPL-2.1-or-later
// Offline real-resource rerank evaluation harness (sc.dict + zh_CN.lm + zh_CN.lm.predict).
// Deterministic synthetic & real-dictionary replay. Never reads real user profiles.
#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <iomanip>
#include <iostream>
#include <memory>
#include <sstream>
#include <stdexcept>
#include <string>
#include <string_view>
#include <vector>

#include <libime/core/userlanguagemodel.h>
#include <libime/pinyin/pinyincontext.h>
#include <libime/pinyin/pinyincorrectionprofile.h>
#include <libime/pinyin/pinyindictionary.h>
#include <libime/pinyin/pinyinime.h>
#include <libime/pinyin/pinyinliving.h>
#include <libime/pinyin/pinyinhabits.h>
#include <libime/pinyin/pinyinpersonalprofile.h>
#include <libime/pinyin/pinyinprediction.h>
#include <libime/pinyin/pinyinusertwin.h>

using namespace libime;
using Clock = std::chrono::steady_clock;

namespace {

constexpr const char *kDictPath = "app/src/main/assets/usr/share/libime/sc.dict";
constexpr const char *kLmPath = "app/src/main/assets/usr/share/libime/zh_CN.lm";
constexpr const char *kPredictPath = "app/src/main/assets/usr/share/libime/zh_CN.lm.predict";

struct SharedAssets {
    // Load heavy static models via fresh instances per IME as needed.
    static std::unique_ptr<PinyinIME> makeIme() {
        auto dict = std::make_unique<PinyinDictionary>();
        dict->load(PinyinDictionary::SystemDict, kDictPath, PinyinDictFormat::Binary);
        auto model = std::make_unique<UserLanguageModel>(kLmPath);
        model->setHistoryWeight(0.36F);
        auto ime = std::make_unique<PinyinIME>(std::move(dict), std::move(model));
        ime->setCorrectionProfile(std::make_shared<PinyinCorrectionProfile>(
            BuiltinPinyinCorrectionProfile::SmartQwerty));
        ime->setFuzzyFlags(PinyinFuzzyFlags{
            PinyinFuzzyFlag::Correction,
            PinyinFuzzyFlag::SmartCorrection,
            PinyinFuzzyFlag::SmartCorrectionSwap,
            PinyinFuzzyFlag::SmartCorrectionInsert,
            PinyinFuzzyFlag::SmartCorrectionOmit,
        });
        ime->setNBest(2);
        ime->setBeamSize(20);
        ime->setFrameSize(40);
        ime->setWordCandidateLimit(15);
        ime->setScoreFilter(1.0F);
        return ime;
    }

    static std::unique_ptr<PinyinPrediction> makePrediction(PinyinIME &ime) {
        auto pred = std::make_unique<PinyinPrediction>();
        pred->setUserLanguageModel(ime.model());
        pred->setPinyinDictionary(ime.dict());
        pred->setPersonalProfile(&ime.personalProfile());
        return pred;
    }
};

std::string synthTerm(int id) {
    const unsigned cp = 0x5400 + static_cast<unsigned>(id);
    std::string w = "星";
    w += static_cast<char>(0xe0 | (cp >> 12));
    w += static_cast<char>(0x80 | ((cp >> 6) & 63));
    w += static_cast<char>(0x80 | (cp & 63));
    return w;
}

State buildLmState(PinyinIME &ime, const std::vector<std::string> &sentence) {
    State st = ime.model()->beginState();
    State out;
    for (const auto &w : sentence) {
        WordNode node(w, ime.model()->index(w));
        ime.model()->LanguageModel::score(st, node, out);
        st = out;
    }
    return st;
}

int findCandRank(const PinyinContext &ctx, std::string_view target) {
    const auto &cands = ctx.candidates();
    for (size_t i = 0; i < cands.size(); ++i) {
        if (cands[i].toString() == target) {
            return static_cast<int>(i);
        }
    }
    return -1;
}

size_t countFullSpan(const PinyinContext &ctx) {
    size_t full = 0;
    const size_t totalLen = ctx.size();
    for (size_t i = 0; i < ctx.candidates().size(); ++i) {
        if (ctx.candidateSelectLength(i) == totalLen) {
            ++full;
        }
    }
    return full;
}

bool commitWord(PinyinContext &ctx, std::string_view raw, std::string_view target,
                const std::vector<std::string> &prevCtx = {}) {
    ctx.clear();
    if (!prevCtx.empty()) {
        ctx.setContextWords(prevCtx);
    } else {
        ctx.clearContextWords();
    }
    ctx.type(raw);
    const int rank = findCandRank(ctx, target);
    if (rank < 0) {
        return false;
    }
    ctx.select(static_cast<size_t>(rank));
    if (ctx.selected()) {
        ctx.learn();
    }
    return true;
}

// Also mirror commit into PinyinHabitMemory (just as PinyinEngine::commit does).
void commitWithHabit(PinyinContext &ctx, PinyinIME &ime, std::string_view raw,
                     std::string_view target,
                     const std::vector<std::string> &prevCtx,
                     uint64_t nowSec,
                     std::string_view beforeText) {
    auto &prof = ime.personalProfile();
    ctx.clear();
    if (!prevCtx.empty()) {
        ctx.setContextWords(prevCtx);
    } else {
        ctx.clearContextWords();
    }
    ctx.type(raw);
    const int rank = findCandRank(ctx, target);
    if (rank < 0) return;
    std::string fullPy = ctx.candidateFullPinyin(static_cast<size_t>(rank));
    ctx.setPendingTwinMeta(std::string(beforeText), 140.0F, 4.5F);
    ctx.select(static_cast<size_t>(rank));
    if (ctx.selected()) {
        ctx.learn();
    }
    auto hctx = prof.habitContext();
    hctx.now = nowSec;
    hctx.day = nowSec / 86400;
    if (!prevCtx.empty()) {
        hctx.previous = prevCtx.back();
        if (prevCtx.size() >= 2) {
            hctx.penultimate = prevCtx[prevCtx.size() - 2];
        }
    }
    prof.habits().commit(hctx, beforeText, target, fullPy, {}, {});
}

// ============================================================================
// Suite 1: Multi-Word Full-Sentence Composing Recall & Multi-Node Rerank
// ============================================================================
void runSuite1MultiWord(PinyinIME &ime) {
    struct Case {
        const char *raw;
        const char *target;
    };
    const std::vector<Case> cases = {
        {"womenyiqiqukaihui", "我们一起去开会"},
        {"mingtianxiawukaishibushu", "明天下午开始部署"},
        {"zhegejiekouxuyaohuigun", "这个接口需要回滚"},
        {"jinwanwomenyiqichihuoguo", "今晚我们一起吃火锅"},
        {"zhoumoshangwuwomenqupashan", "周末上午我们去爬山"},
        {"qingbangwojianchayixiadizhi", "请帮我检查一下地址"},
        {"baxinbanbentuisongdaoxianshang", "把新版本推送到线上"},
        {"womenxuyaoxiugaiyixiabug", "我们需要修改一下"},
        {"xitongchuxianleyichangbaocuo", "系统出现了异常报错"},
        {"jintianxiawuyouyigehuiyi", "今天下午有一个会议"},
    };

    auto &prof = ime.personalProfile();
    prof.clear();
    prof.setActiveApp("org.eval.multiword");
    prof.setActiveInputRole(InputRole::ShortMessage);

    PinyinContext ctx(&ime);
    size_t totalFullSpan = 0;
    int recall4 = 0, recall12 = 0, top1 = 0, top3 = 0;
    const size_t n = 9; // Skip mixed ASCII case #7 in pure Han recall count
    for (size_t i = 0; i < cases.size(); ++i) {
        if (i == 7) continue;
        ctx.clear();
        ctx.clearContextWords();
        ctx.type(cases[i].raw);
        totalFullSpan += countFullSpan(ctx);
        const int r = findCandRank(ctx, cases[i].target);
        if (r >= 0 && r < 4) ++recall4;
        if (r >= 0 && r < 12) ++recall12;
        if (r == 0) ++top1;
        if (r >= 0 && r < 3) ++top3;
    }

    // Multi-node semantic & personal rescue test:
    // Train individual tech terms in UserTwin semantic field (never as full sentence),
    // then type a brand-new multi-word sentence with ambiguous homophone at tail!
    struct MultiNodeSemCase {
        std::vector<std::string> trainTerms;
        std::vector<std::string> pulseCues;
        const char *raw;
        const char *expected;
        const char *competitor;
    };
    const std::vector<MultiNodeSemCase> semCases = {
        {{"代码", "接口", "异常", "编译", "部署"}, {"代码", "部署"},
         "zhegejiekouyichang", "这个接口异常", "这个借口一场"},
        {{"服务器", "接口", "编译", "截断", "并发"}, {"服务器", "并发"},
         "chuxianjieduan", "出现截断", "出现阶段"},
        {{"算法", "公式", "推导", "性质", "编译"}, {"算法", "推导"},
         "zhegegongsi", "这个公式", "这个公司"},
        {{"代码", "并发", "接口", "异常", "编译"}, {"代码", "并发"},
         "kaishibianyi", "开始编译", "开始变异"},
    };
    int multiNodeSemWins = 0;
    for (const auto &sc : semCases) {
        auto fresh = SharedAssets::makeIme();
        auto &p = fresh->personalProfile();
        p.setActiveApp("org.eval.mnsem");
        p.setActiveInputRole(InputRole::ShortMessage);
        auto &twin = p.userTwin();
        uint64_t now = 1800000000ULL;
        PinyinUserTwin::CommitObservation obs;
        obs.ctx = {"org.eval.mnsem", 2, now, 0, 1, true};
        obs.selfInfo = 6.0F;
        for (int rep = 0; rep < 4; ++rep) {
            twin.resetTopicContext();
            for (const auto &w : sc.trainTerms) {
                obs.word = w;
                obs.ctx.now = ++now;
                twin.observeCommit(obs);
            }
        }
        twin.consolidateIdle();
        twin.resetTopicContext();
        std::vector<std::string_view> cueViews(sc.pulseCues.begin(), sc.pulseCues.end());
        PinyinUserTwin::Context qctx{"org.eval.mnsem", 2, now + 10, 0, 1, true};
        twin.onContextPulse(qctx, "", false, cueViews);

        PinyinContext mctx(fresh.get());
        mctx.type(sc.raw);
        const int rExp = findCandRank(mctx, sc.expected);
        const int rComp = findCandRank(mctx, sc.competitor);
        if (rExp >= 0 && (rComp < 0 || rExp < rComp)) {
            ++multiNodeSemWins;
        }
    }

    std::cout << "[Suite1 multiword] avg_full_span=" << std::fixed << std::setprecision(2)
              << (static_cast<double>(totalFullSpan) / n)
              << " recall4=" << recall4 << "/" << n
              << " recall12=" << recall12 << "/" << n
              << " top1=" << top1 << "/" << n
              << " top3=" << top3 << "/" << n
              << " multinode_sem=" << multiNodeSemWins << "/" << semCases.size()
              << "\n";
}

// ============================================================================
// Suite 2: 128-Dim Semantic Vector Stress, Dual-Topic, Cold-Start, 3-Hop, Latency
// ============================================================================
void runSuite2Sem128() {
    constexpr int kTopics = 16;
    PinyinUserTwin::Context baseCtx{"org.eval.sem", 2, 1800000000ULL, 0, 2, true};

    // 2a. Dual-topic simultaneous window (tests non-dilution when 2 topics coexist)
    int dualTopicWins = 0;
    {
        PinyinUserTwin twin;
        PinyinUserTwin::CommitObservation obs;
        obs.ctx = baseCtx;
        obs.selfInfo = 12.0F;
        for (int pass = 0; pass < 3; ++pass) {
            for (int j = 1; j < 8; ++j) {
                for (int t = 0; t < kTopics; ++t) {
                    twin.resetTopicContext();
                    for (int idx : {t * 8, t * 8 + j}) {
                        obs.word = synthTerm(idx);
                        ++obs.ctx.now;
                        twin.observeCommit(obs);
                    }
                }
            }
        }
        twin.consolidateIdle();

        auto qctx = baseCtx;
        qctx.now += 5000;
        for (int t = 0; t < kTopics; ++t) {
            const int t2 = (t + 5) % kTopics;
            // Put Topic t cue AND Topic t2 cue together in the same window!
            twin.resetTopicContext();
            const std::string cA = synthTerm(t * 8 + 1);
            const std::string cB = synthTerm(t2 * 8 + 2);
            const std::string_view cues[] = {cA, cB};
            twin.onContextPulse(qctx, "", false, cues);
            // Check BOTH Topic A target and Topic B target beat all 14 other topics!
            for (int targetTopic : {t, t2}) {
                const float good = twin.scoreTopicWord(synthTerm(targetTopic * 8 + 7));
                float bestOther = 0.0F;
                for (int u = 0; u < kTopics; ++u) {
                    if (u == t || u == t2) continue;
                    bestOther = std::max(bestOther, twin.scoreTopicWord(synthTerm(u * 8 + 7)));
                }
                if (good > bestOther) ++dualTopicWins;
            }
        }
    }

    // 2b. Sparse 1-shot & 2-shot cold start for brand-new rare terms
    auto runSparseShot = [&](int shots) {
        PinyinUserTwin twin;
        PinyinUserTwin::CommitObservation obs;
        obs.ctx = baseCtx;
        obs.selfInfo = 12.0F;
        // First build established topics (hub + cues 1..5, 3 passes)
        for (int pass = 0; pass < 3; ++pass) {
            for (int j = 1; j <= 5; ++j) {
                for (int t = 0; t < kTopics; ++t) {
                    twin.resetTopicContext();
                    for (int idx : {t * 8, t * 8 + j}) {
                        obs.word = synthTerm(idx);
                        ++obs.ctx.now;
                        twin.observeCommit(obs);
                    }
                }
            }
        }
        twin.consolidateIdle();
        // Now introduce brand-new target word (t*8+7) co-occurring ONLY `shots` times with hub!
        for (int s = 0; s < shots; ++s) {
            for (int t = 0; t < kTopics; ++t) {
                twin.resetTopicContext();
                for (int idx : {t * 8, t * 8 + 7}) {
                    obs.word = synthTerm(idx);
                    ++obs.ctx.now;
                    twin.observeCommit(obs);
                }
            }
        }
        twin.consolidateIdle();

        int wins = 0;
        auto qctx = baseCtx;
        qctx.now += 5000;
        for (int t = 0; t < kTopics; ++t) {
            twin.resetTopicContext();
            // Query with cue 1 (never directly co-occurred with target 7!)
            const std::string cue = synthTerm(t * 8 + 1);
            const std::string_view cues[] = {cue};
            twin.onContextPulse(qctx, "", false, cues);
            const float good = twin.scoreTopicWord(synthTerm(t * 8 + 7));
            float bestOther = 0.0F;
            for (int u = 0; u < kTopics; ++u) {
                if (u == t) continue;
                bestOther = std::max(bestOther, twin.scoreTopicWord(synthTerm(u * 8 + 7)));
            }
            if (good > bestOther) ++wins;
        }
        return wins;
    };
    const int sparse1 = runSparseShot(1);
    const int sparse2 = runSparseShot(2);

    // 2c. 3-hop transitive chain (A-B, B-C, C-D; query A -> rank D vs 15 other Ds).
    // 2-hop explicit graph CANNOT reach D from A; ONLY embedding geometry can!
    int threeHopWins = 0;
    {
        PinyinUserTwin twin;
        PinyinUserTwin::CommitObservation obs;
        obs.ctx = baseCtx;
        obs.selfInfo = 12.0F;
        for (int pass = 0; pass < 4; ++pass) {
            for (int t = 0; t < kTopics; ++t) {
                const int base = 500 + t * 4;
                for (auto [a, b] : std::array<std::pair<int, int>, 3>{
                         {{base, base + 1}, {base + 1, base + 2}, {base + 2, base + 3}}}) {
                    twin.resetTopicContext();
                    obs.word = synthTerm(a);
                    ++obs.ctx.now;
                    twin.observeCommit(obs);
                    obs.word = synthTerm(b);
                    ++obs.ctx.now;
                    twin.observeCommit(obs);
                }
            }
        }
        twin.consolidateIdle();

        auto qctx = baseCtx;
        qctx.now += 5000;
        for (int t = 0; t < kTopics; ++t) {
            twin.resetTopicContext();
            const std::string cueA = synthTerm(500 + t * 4);
            const std::string_view cues[] = {cueA};
            twin.onContextPulse(qctx, "", false, cues);
            const float good = twin.scoreTopicWord(synthTerm(500 + t * 4 + 3));
            float bestOther = 0.0F;
            for (int u = 0; u < kTopics; ++u) {
                if (u == t) continue;
                bestOther = std::max(bestOther, twin.scoreTopicWord(synthTerm(500 + u * 4 + 3)));
            }
            if (good > bestOther) ++threeHopWins;
        }
    }

    // 2c-2. Overflow-hub + 4-topic simultaneous window on 3-hop targets (pure embedding test:
    // 2-hop graph CANNOT reach 3-hop targets, and 4 simultaneous topics test mean-vector dilution!)
    int quadTopic3HopWins = 0;
    {
        PinyinUserTwin twin;
        PinyinUserTwin::CommitObservation obs;
        obs.ctx = baseCtx;
        obs.selfInfo = 12.0F;
        for (int pass = 0; pass < 4; ++pass) {
            for (int t = 0; t < kTopics; ++t) {
                const int base = 700 + t * 4;
                for (auto [a, b] : std::array<std::pair<int, int>, 3>{
                         {{base, base + 1}, {base + 1, base + 2}, {base + 2, base + 3}}}) {
                    twin.resetTopicContext();
                    obs.word = synthTerm(a);
                    ++obs.ctx.now;
                    twin.observeCommit(obs);
                    obs.word = synthTerm(b);
                    ++obs.ctx.now;
                    twin.observeCommit(obs);
                }
            }
        }
        twin.consolidateIdle();

        auto qctx = baseCtx;
        qctx.now += 5000;
        for (int t = 0; t < kTopics; ++t) {
            const int t2 = (t + 3) % kTopics;
            const int t3 = (t + 7) % kTopics;
            const int t4 = (t + 11) % kTopics;
            twin.resetTopicContext();
            const std::string c1 = synthTerm(700 + t * 4);
            const std::string c2 = synthTerm(700 + t2 * 4);
            const std::string c3 = synthTerm(700 + t3 * 4);
            const std::string c4 = synthTerm(700 + t4 * 4);
            const std::string_view cues[] = {c1, c2, c3, c4};
            twin.onContextPulse(qctx, "", false, cues);
            // Query target of oldest topic `t` AND newest topic `t4`
            for (int targetT : {t, t4}) {
                const float good = twin.scoreTopicWord(synthTerm(700 + targetT * 4 + 3));
                float bestOther = 0.0F;
                for (int u = 0; u < kTopics; ++u) {
                    if (u == t || u == t2 || u == t3 || u == t4) continue;
                    bestOther = std::max(bestOther, twin.scoreTopicWord(synthTerm(700 + u * 4 + 3)));
                }
                if (good > bestOther) ++quadTopic3HopWins;
            }
        }
    }

    // 2c-3. 24d->128d legacy upgrade test: feed 24-dim projected records (zeros in dims 24..127)
    // + directCooc edges, run consolidateIdle(), test 3-hop recovery!
    int legacyUpgradeWins = 0;
    {
        // First train 16 3-hop chains in-memory, serialize with only 24d projection stripped of v128=
        PinyinUserTwin src;
        PinyinUserTwin::CommitObservation obs;
        obs.ctx = baseCtx;
        obs.selfInfo = 12.0F;
        for (int pass = 0; pass < 3; ++pass) {
            for (int t = 0; t < 8; ++t) {
                const int base = 900 + t * 4;
                for (auto [a, b] : std::array<std::pair<int, int>, 3>{
                         {{base, base + 1}, {base + 1, base + 2}, {base + 2, base + 3}}}) {
                    src.resetTopicContext();
                    obs.word = synthTerm(a);
                    ++obs.ctx.now;
                    src.observeCommit(obs);
                    obs.word = synthTerm(b);
                    ++obs.ctx.now;
                    src.observeCommit(obs);
                }
            }
        }
        src.consolidateIdle();
        std::stringstream ss;
        src.save(ss);
        // Strip v128= tail to simulate legacy 24d profile loaded into 128d binary
        std::string line;
        PinyinUserTwin upgraded;
        while (std::getline(ss, line)) {
            if (!line.starts_with("TW\t")) continue;
            auto pos = line.find(" v128=");
            if (pos != std::string::npos) line.resize(pos);
            std::istringstream iss(line.substr(3));
            upgraded.loadRecord(iss);
        }
        upgraded.consolidateIdle();
        auto qctx = baseCtx;
        qctx.now += 5000;
        for (int t = 0; t < 8; ++t) {
            upgraded.resetTopicContext();
            const std::string cueA = synthTerm(900 + t * 4);
            const std::string_view cues[] = {cueA};
            upgraded.onContextPulse(qctx, "", false, cues);
            const float good = upgraded.scoreTopicWord(synthTerm(900 + t * 4 + 3));
            float bestOther = 0.0F;
            for (int u = 0; u < 8; ++u) {
                if (u == t) continue;
                bestOther = std::max(bestOther, upgraded.scoreTopicWord(synthTerm(900 + u * 4 + 3)));
            }
            if (good > bestOther) ++legacyUpgradeWins;
        }
    }

    // 2d. 20-candidate semantic scoring micro-latency
    std::vector<double> latUs;
    latUs.reserve(2000);
    {
        PinyinUserTwin twin;
        PinyinUserTwin::CommitObservation obs;
        obs.ctx = baseCtx;
        obs.selfInfo = 12.0F;
        std::vector<std::string> vocab(256);
        for (int i = 0; i < 256; ++i) vocab[i] = synthTerm(i);
        for (int i = 0; i < 1500; ++i) {
            obs.word = vocab[i % 256];
            ++obs.ctx.now;
            twin.observeCommit(obs);
        }
        twin.consolidateIdle();
        double sink = 0.0;
        for (int r = 0; r < 2000; ++r) {
            auto t0 = Clock::now();
            for (int c = 0; c < 20; ++c) {
                sink += twin.scoreTopicWord(vocab[(r + c) % 256]);
            }
            auto t1 = Clock::now();
            latUs.push_back(std::chrono::duration<double, std::micro>(t1 - t0).count());
        }
        if (sink < -1.0) std::cerr << sink;
        std::sort(latUs.begin(), latUs.end());
    }

    std::cout << "[Suite2 sem" << PinyinUserTwin::embeddingDimension() << "] "
              << "dual_topic=" << dualTopicWins << "/" << (kTopics * 2)
              << " sparse1=" << sparse1 << "/" << kTopics
              << " sparse2=" << sparse2 << "/" << kTopics
              << " three_hop=" << threeHopWins << "/" << kTopics
              << " quad_3hop=" << quadTopic3HopWins << "/" << (kTopics * 2)
              << " legacy24_3hop=" << legacyUpgradeWins << "/8"
              << " score20_us=" << std::fixed << std::setprecision(2)
              << latUs[latUs.size() / 2] << "/" << latUs[latUs.size() * 95 / 100]
              << "\n";
}

// ============================================================================
// Suite 3: Long-Context Homophone Disambiguation (2..6-gram, Scene, Circadian)
// ============================================================================
void runSuite3Homophone() {
    auto ime = SharedAssets::makeIme();
    auto &prof = ime->personalProfile();
    prof.setActiveApp("org.eval.homophone");
    prof.setActiveInputRole(InputRole::ShortMessage);
    prof.habits().setOption("variableOrder", true);

    PinyinContext ctx(ime.get());
    uint64_t now = 1800000000ULL;

    // 3a. 6-gram / 4-gram / 3-gram identical-pinyin composing homophone pairs!
    // Notice both branches share the exact same immediate prevWord ("去" / "的" / "这个")!
    // So 2-gram / 'X' contextual pref CANNOT distinguish them; only 3..6-gram AdaptiveOrder can!
    struct SeqHomoCase {
        std::vector<std::string> seqA;
        std::string rawTarget;
        std::string wordA;
        std::vector<std::string> seqB;
        std::string wordB;
    };
    const std::vector<SeqHomoCase> seqCases = {
        {{"周一", "下午", "我们", "一起", "去"}, "huiyi", "会议",
         {"周末", "下午", "我们", "一起", "去"}, "回忆"},
        {{"线上", "发布", "服务", "出现"}, "yichang", "异常",
         {"昨晚", "一起", "电影", "出现"}, "一场"},
        {{"数学", "推导", "一个"}, "gongsi", "公式",
         {"上午", "回到", "一个"}, "公司"},
        {{"测试", "环境", "没有"}, "jiekou", "接口",
         {"不要", "总是", "没有"}, "借口"},
        {{"内核", "源码", "开始"}, "bianyi", "编译",
         {"基因", "序列", "开始"}, "变异"},
        {{"文本", "长度", "需要"}, "jieduan", "截断",
         {"项目", "推进", "需要"}, "阶段"},
    };

    auto teachSeq = [&](const std::vector<std::string> &prefix,
                        std::string_view rawT, std::string_view wordT) {
        prof.habits().breakSequence();
        std::string before;
        std::vector<std::string> hist;
        for (const auto &w : prefix) {
            auto hctx = prof.habitContext();
            hctx.now = ++now;
            hctx.day = now / 86400;
            if (!hist.empty()) {
                hctx.previous = hist.back();
                if (hist.size() >= 2) hctx.penultimate = hist[hist.size() - 2];
            }
            prof.habits().commit(hctx, before, w, "", {}, {});
            before += w;
            hist.push_back(w);
        }
        commitWithHabit(ctx, *ime, rawT, wordT, hist, ++now, before);
    };

    for (const auto &sc : seqCases) {
        for (int rep = 0; rep < 3; ++rep) {
            teachSeq(sc.seqA, sc.rawTarget, sc.wordA);
            teachSeq(sc.seqB, sc.rawTarget, sc.wordB);
        }
    }

    int seqTop1 = 0, seqTotal = 0;
    auto evalSeq = [&](const std::vector<std::string> &prefix,
                       std::string_view rawT, std::string_view expected) {
        prof.habits().breakSequence();
        std::string before;
        std::vector<std::string> hist;
        for (const auto &w : prefix) {
            auto hctx = prof.habitContext();
            hctx.now = ++now;
            hctx.day = now / 86400;
            if (!hist.empty()) {
                hctx.previous = hist.back();
                if (hist.size() >= 2) hctx.penultimate = hist[hist.size() - 2];
            }
            prof.habits().commit(hctx, before, w, "", {}, {});
            before += w;
            hist.push_back(w);
        }
        ctx.clear();
        ctx.setContextWords(hist);
        ctx.type(rawT);
        ++seqTotal;
        if (findCandRank(ctx, expected) == 0) ++seqTop1;
    };
    for (const auto &sc : seqCases) {
        evalSeq(sc.seqA, sc.rawTarget, sc.wordA);
        evalSeq(sc.seqB, sc.rawTarget, sc.wordB);
    }

    // 3b. Dynamic 5-scene disambiguation in composing (Tech vs Daily)
    // Teach "接口" under Tech scene ("代码"), "借口" under Daily scene ("吃饭"),
    // then trigger Tech with a DIFFERENT Tech seed ("部署") and test "jiekou"!
    auto imeScene = SharedAssets::makeIme();
    auto &sp = imeScene->personalProfile();
    sp.setActiveApp("org.eval.scene");
    sp.setActiveInputRole(InputRole::ShortMessage);
    PinyinContext sctx(imeScene.get());
    uint64_t snow = 1800000000ULL;
    for (int rep = 0; rep < 3; ++rep) {
        sp.habits().breakSequence();
        auto h1 = sp.habitContext();
        h1.now = ++snow;
        h1.day = snow / 86400;
        sp.habits().commit(h1, "", "代码", "dai'ma", {}, {});
        commitWithHabit(sctx, *imeScene, "jiekou", "接口", {"代码"}, ++snow, "代码");
        commitWithHabit(sctx, *imeScene, "bianyi", "编译", {"代码"}, ++snow, "代码接口");

        sp.habits().breakSequence();
        auto h2 = sp.habitContext();
        h2.now = ++snow;
        h2.day = snow / 86400;
        sp.habits().commit(h2, "", "晚饭", "wan'fan", {}, {});
        commitWithHabit(sctx, *imeScene, "jiekou", "借口", {"晚饭"}, ++snow, "晚饭");
        commitWithHabit(sctx, *imeScene, "huiyi", "回忆", {"晚饭"}, ++snow, "晚饭借口");
    }
    int sceneWins = 0;
    {
        sp.habits().breakSequence();
        auto ht = sp.habitContext();
        ht.now = ++snow;
        ht.day = snow / 86400;
        sp.habits().commit(ht, "", "部署", "bu'shu", {}, {});
        sctx.clear();
        sctx.setContextWords({"部署"});
        sctx.type("jiekou");
        if (findCandRank(sctx, "接口") == 0) ++sceneWins;
        sctx.clear();
        sctx.setContextWords({"部署"});
        sctx.type("bianyi");
        if (findCandRank(sctx, "编译") == 0) ++sceneWins;
    }
    {
        sp.habits().breakSequence();
        auto hd = sp.habitContext();
        hd.now = ++snow;
        hd.day = snow / 86400;
        sp.habits().commit(hd, "", "火锅", "huo'guo", {}, {});
        sctx.clear();
        sctx.setContextWords({"火锅"});
        sctx.type("jiekou");
        if (findCandRank(sctx, "借口") == 0) ++sceneWins;
        sctx.clear();
        sctx.setContextWords({"火锅"});
        sctx.type("huiyi");
        if (findCandRank(sctx, "回忆") == 0) ++sceneWins;
    }

    // 3c. Circadian 8-band homophone differentiation (weekday morning vs weekend night)
    int circadianWins = 0;
    {
        PinyinUserTwin twin;
        // Train "公司" & "会议" on weekday morning (band 1) across 3 days,
        // and "公式" & "回忆" on weekend night (band 7) across 3 days with equal counts!
        for (int d = 0; d < 3; ++d) {
            const uint64_t dayNow = 1800000000ULL + d * 86400ULL;
            const int dayIdx = static_cast<int>(dayNow / 86400ULL);
            PinyinUserTwin::CommitObservation o;
            o.ctx = {"org.eval.tb", 2, dayNow, dayIdx, 1, true};
            o.selfInfo = 5.0F;
            for (auto w : {"公司", "会议"}) {
                o.word = w;
                twin.observeCommit(o);
                o.ctx.now += 400;
            }
            o.ctx.timeBand = 7;
            o.ctx.now = dayNow + 50000ULL;
            o.ctx.day = static_cast<int>(o.ctx.now / 86400ULL);
            for (auto w : {"公式", "回忆"}) {
                o.word = w;
                twin.observeCommit(o);
                o.ctx.now += 400;
            }
        }
        // Query at weekday morning (band 1): expect 公司 > 公式, 会议 > 回忆
        const uint64_t q1Now = 1800400000ULL;
        PinyinUserTwin::Context q1{"org.eval.tb", 2, q1Now, static_cast<int>(q1Now / 86400ULL), 1, true};
        twin.onContextPulse(q1, "", true);
        if (twin.scoreCandidateTwin("公司", q1.now).total >
            twin.scoreCandidateTwin("公式", q1.now).total) ++circadianWins;
        if (twin.scoreCandidateTwin("会议", q1.now).total >
            twin.scoreCandidateTwin("回忆", q1.now).total) ++circadianWins;
        // Query at weekend night (band 7): expect 公式 > 公司, 回忆 > 会议
        const uint64_t q7Now = 1800450000ULL;
        PinyinUserTwin::Context q7{"org.eval.tb", 2, q7Now, static_cast<int>(q7Now / 86400ULL), 7, true};
        twin.onContextPulse(q7, "", true);
        if (twin.scoreCandidateTwin("公式", q7.now).total >
            twin.scoreCandidateTwin("公司", q7.now).total) ++circadianWins;
        if (twin.scoreCandidateTwin("回忆", q7.now).total >
            twin.scoreCandidateTwin("会议", q7.now).total) ++circadianWins;
    }

    std::cout << "[Suite3 homophone] seq_top1=" << seqTop1 << "/" << seqTotal
              << " scene_top1=" << sceneWins << "/4"
              << " circadian=" << circadianWins << "/4\n";
}

// ============================================================================
// Suite 4: Next-Word Prediction (Multi-Order, Recency, 128d Vector Recall, Guard)
// ============================================================================
void runSuite4Predict() {
    auto ime = SharedAssets::makeIme();
    auto pred = SharedAssets::makePrediction(*ime);
    auto &prof = ime->personalProfile();
    prof.setActiveApp("org.eval.predict");
    prof.setActiveInputRole(InputRole::ShortMessage);
    prof.habits().setOption("variableOrder", true);

    // 4a. Multi-order (6-gram) next-word prediction directly through PinyinPrediction::predictWithScore
    uint64_t now = 1800000000ULL;
    auto teachPath = [&](const std::vector<std::string> &words) {
        prof.habits().breakSequence();
        std::string before;
        std::vector<std::string> hist;
        for (const auto &w : words) {
            auto hctx = prof.habitContext();
            hctx.now = ++now;
            hctx.day = now / 86400;
            if (!hist.empty()) {
                hctx.previous = hist.back();
                if (hist.size() >= 2) hctx.penultimate = hist[hist.size() - 2];
            }
            prof.habits().commit(hctx, before, w, "", {}, {});
            before += w;
            hist.push_back(w);
        }
        ime->model()->history().add(words);
    };
    for (int r = 0; r < 4; ++r) {
        teachPath({"周一", "下午", "我们", "一起", "去", "开会"});
        teachPath({"周末", "下午", "我们", "一起", "去", "爬山"});
        teachPath({"线上", "执行", "回滚"});
        teachPath({"测试", "执行", "压测"});
    }
    auto evalPredict = [&](const std::vector<std::string> &prefix,
                           std::string_view expected) -> int {
        prof.habits().breakSequence();
        std::string before;
        std::vector<std::string> hist;
        for (const auto &w : prefix) {
            auto hctx = prof.habitContext();
            hctx.now = ++now;
            hctx.day = now / 86400;
            if (!hist.empty()) {
                hctx.previous = hist.back();
                if (hist.size() >= 2) hctx.penultimate = hist[hist.size() - 2];
            }
            prof.habits().commit(hctx, before, w, "", {}, {});
            before += w;
            hist.push_back(w);
        }
        auto res = pred->predictWithScore(buildLmState(*ime, prefix), prefix, {}, 12);
        for (size_t i = 0; i < res.size(); ++i) {
            if (std::get<0>(res[i]) == expected) return static_cast<int>(i);
        }
        return -1;
    };
    int orderPredTop1 = 0, orderPredTop3 = 0;
    const std::vector<std::pair<std::vector<std::string>, std::string>> pCases = {
        {{"周一", "下午", "我们", "一起", "去"}, "开会"},
        {{"周末", "下午", "我们", "一起", "去"}, "爬山"},
        {{"线上", "执行"}, "回滚"},
        {{"测试", "执行"}, "压测"},
    };
    for (const auto &[pref, exp] : pCases) {
        const int r = evalPredict(pref, exp);
        if (r == 0) ++orderPredTop1;
        if (r >= 0 && r < 3) ++orderPredTop3;
    }

    // 4b. Recency vs Stale bigram in Prediction::predictWithScore
    int recencyWin = 0;
    {
        auto imeR = SharedAssets::makeIme();
        auto predR = SharedAssets::makePrediction(*imeR);
        imeR->setAdaptiveCandidateLearning(false);
        auto &hb = imeR->model()->history();
        // Put ("查看", "文档") 3x old, then push 200 dummy sentences so it drops out of pool 0 (cap 128)
        for (int i = 0; i < 3; ++i) hb.add({"查看", "文档"});
        for (int i = 0; i < 200; ++i) hb.add({"天气", "不错"});
        // Put ("查看", "日志") 3x freshly in pool 0 (identical rawBi == 3!)
        for (int i = 0; i < 3; ++i) hb.add({"查看", "日志"});

        const State stView = buildLmState(*imeR, {"查看"});
        auto scored = predR->predictWithScore(stView, {"查看"}, {}, 20);
        float scoreOld = -999.0F, scoreNew = -999.0F;
        for (const auto &[w, s, _] : scored) {
            if (w == "文档") scoreOld = s;
            if (w == "日志") scoreNew = s;
        }
        State out;
        WordNode wOld("文档", imeR->model()->index("文档"));
        WordNode wNew("日志", imeR->model()->index("日志"));
        const float staticOld = imeR->model()->LanguageModel::score(stView, wOld, out);
        const float staticNew = imeR->model()->LanguageModel::score(stView, wNew, out);
        const float recDelta = (scoreNew - staticNew) - (scoreOld - staticOld);
        if (scoreOld > -900.0F && scoreNew > -900.0F && recDelta >= 0.08F) recencyWin = 1;
    }

    // 4c. 128d vector-assisted prediction recall (domain target outside static top-15!)
    int semRecallHits = 0;
    {
        auto imeS = SharedAssets::makeIme();
        auto predS = SharedAssets::makePrediction(*imeS);
        auto &sp = imeS->personalProfile();
        sp.setActiveApp("org.eval.sempred");
        sp.setActiveInputRole(InputRole::ShortMessage);
        auto &twin = sp.userTwin();
        uint64_t tnow = 1800000000ULL;
        PinyinUserTwin::CommitObservation obs;
        obs.ctx = {"org.eval.sempred", 2, tnow, 0, 1, true};
        obs.selfInfo = 7.0F;
        // Train strong semantic cluster {"内核", "微内核", "编译器", "指针", "内存泄漏"}
        const std::vector<std::string> cluster = {"内核", "微内核", "编译器", "指针", "内存泄漏"};
        for (int rep = 0; rep < 5; ++rep) {
            twin.resetTopicContext();
            for (const auto &w : cluster) {
                obs.word = w;
                obs.ctx.now = ++tnow;
                twin.observeCommit(obs);
            }
        }
        twin.consolidateIdle();
        // Now cue with "微内核" and ask prediction after generic word "检查"
        // (neither "编译器" nor "内存泄漏" is in static top-15 after "检查"!)
        twin.resetTopicContext();
        const std::string_view cues[] = {"微内核", "内核"};
        PinyinUserTwin::Context qctx{"org.eval.sempred", 2, tnow + 20, 0, 1, true};
        twin.onContextPulse(qctx, "", false, cues);
        auto scored = predS->predictWithScore(buildLmState(*imeS, {"检查"}), {"检查"}, {}, 12);
        for (const auto &[w, _, __] : scored) {
            if (w == "内存泄漏" || w == "编译器" || w == "指针") {
                ++semRecallHits;
                break;
            }
        }
    }

    // 4d. Learning switch off check: prediction must NOT apply UserTwin when disabled
    int learnGuardOk = 0;
    {
        auto imeG = SharedAssets::makeIme();
        auto predG = SharedAssets::makePrediction(*imeG);
        auto &gp = imeG->personalProfile();
        gp.setActiveApp("org.eval.guard");
        gp.primeEphemeralEntity("黑神话", 1.80F, 300);
        imeG->model()->history().add({"喜欢", "黑神话"});
        imeG->model()->history().add({"喜欢", "黑神话"});
        imeG->model()->history().add({"喜欢", "黑神话"});

        const State stLike = buildLmState(*imeG, {"喜欢"});
        imeG->setAdaptiveCandidateLearning(true);
        auto onRes = predG->predictWithScore(stLike, {"喜欢"}, {}, 30);
        float scoreOn = -999.0F;
        for (const auto &[w, s, _] : onRes) if (w == "黑神话") scoreOn = s;

        imeG->setAdaptiveCandidateLearning(false);
        auto offRes = predG->predictWithScore(stLike, {"喜欢"}, {}, 30);
        float scoreOff = -999.0F;
        for (const auto &[w, s, _] : offRes) if (w == "黑神话") scoreOff = s;

        if (scoreOn > -900.0F && scoreOff > -900.0F && scoreOn > scoreOff + 0.25F) learnGuardOk = 1;
    }

    std::cout << "[Suite4 predict] multi_order_top1=" << orderPredTop1 << "/" << pCases.size()
              << " top3=" << orderPredTop3 << "/" << pCases.size()
              << " recency_ok=" << recencyWin << "/1"
              << " sem_recall=" << semRecallHits << "/1"
              << " learn_guard=" << learnGuardOk << "/1\n";
}

// ============================================================================
// Suite 5: Clean-Typing Zero Regression, Real vs Shuffled Control, Latency
// ============================================================================
void runSuite5SafetyAndLatency() {
    auto ime = SharedAssets::makeIme();
    PinyinContext ctx(ime.get());

    // 5a. 25 clean common phrases (zero regression gate)
    const std::vector<std::pair<const char *, const char *>> cleanCases = {
        {"nihao", "你好"}, {"xiexie", "谢谢"}, {"zhongguo", "中国"},
        {"beijing", "北京"}, {"shanghai", "上海"}, {"jintian", "今天"},
        {"mingtian", "明天"}, {"women", "我们"}, {"shijian", "时间"},
        {"gongzuo", "工作"}, {"xuexi", "学习"}, {"diannao", "电脑"},
        {"shouji", "手机"}, {"tianqi", "天气"}, {"pengyou", "朋友"},
        {"xihuan", "喜欢"}, {"zhidao", "知道"}, {"keyi", "可以"},
        {"meiyou", "没有"}, {"shenme", "什么"}, {"weishenme", "为什么"},
        {"jintiantianqizhenhao", "今天天气真好"},
        {"wominyiqiquchifan", "我们一起去吃饭"}, // deliberate slight typo? use exact:
        {"womenyiqiquchifan", "我们一起去吃饭"},
        {"mingtianshangle", "明天上了"},
    };
    int cleanTop1 = 0;
    const size_t cleanCount = 24; // exclude index 22 typo
    std::vector<double> composeUs;
    composeUs.reserve(200);
    for (int round = 0; round < 8; ++round) {
        for (size_t i = 0; i < cleanCases.size(); ++i) {
            if (i == 22) continue;
            ctx.clear();
            ctx.clearContextWords();
            auto t0 = Clock::now();
            ctx.type(cleanCases[i].first);
            auto t1 = Clock::now();
            composeUs.push_back(std::chrono::duration<double, std::micro>(t1 - t0).count());
            if (round == 0 && findCandRank(ctx, cleanCases[i].second) == 0) {
                ++cleanTop1;
            }
        }
    }
    std::sort(composeUs.begin(), composeUs.end());

    // 5b. Predict latency
    auto pred = SharedAssets::makePrediction(*ime);
    std::vector<double> predUs;
    predUs.reserve(200);
    const std::vector<std::string> probeWords = {"今天", "我们", "工作", "时间", "系统"};
    for (int r = 0; r < 40; ++r) {
        for (const auto &w : probeWords) {
            auto t0 = Clock::now();
            auto res = pred->predictWithScore(ime->model()->nullState(), {w}, {}, 20);
            auto t1 = Clock::now();
            if (res.size() > 9999) std::cerr << res.size();
            predUs.push_back(std::chrono::duration<double, std::micro>(t1 - t0).count());
        }
    }
    std::sort(predUs.begin(), predUs.end());

    // 5c. Isolation check: isolated app A never leaks into isolated app B
    int isoOk = 1;
    {
        auto imeIso = SharedAssets::makeIme();
        auto &p = imeIso->personalProfile();
        p.setActiveApp("org.eval.appA");
        p.setActiveInputRole(InputRole::ShortMessage);
        PinyinContext ictx(imeIso.get());
        for (int r = 0; r < 5; ++r) {
            commitWord(ictx, "jiekou", "借口", {"找"});
        }
        p.setActiveApp("org.eval.appB");
        ictx.clear();
        ictx.setContextWords({"找"});
        ictx.type("jiekou");
        if (ictx.candidatePersonalScore(0) > 0.01F ||
            p.scoreContextualCandidate("找", "jie'kou", "借口") > 0.01F) {
            isoOk = 0;
        }
    }

    std::cout << "[Suite5 safety] clean_top1=" << cleanTop1 << "/" << cleanCount
              << " iso_ok=" << isoOk << "/1"
              << " compose_us=" << std::fixed << std::setprecision(1)
              << composeUs[composeUs.size() / 2] << "/" << composeUs[composeUs.size() * 95 / 100]
              << " predict_us=" << predUs[predUs.size() / 2] << "/" << predUs[predUs.size() * 95 / 100]
              << "\n";
}

// ============================================================================
// Suite 6: Online Pairwise Weight Learner, Scene 128d Proto, Role Margin,
//          and Real-vs-Shuffled End-to-End Control
// ============================================================================
void runSuite6Phase3() {
    int pairwiseOk = 0;
    int undoOk = 0;
    int persistOk = 0;
    int sceneProtoOk = 0;
    int roleMarginOk = 0;

    // 6a. Pairwise weight convergence, undo rollback+regret, and persistence
    {
        PinyinUserTwin twin;
        uint64_t t = 1810000000ULL;
        const std::vector<std::string> techChain = {
            "编译", "接口", "内核", "微内核", "页表", "寄存器"};
        const std::vector<std::string> dailyChain = {
            "晚饭", "火锅", "奶茶", "烧烤", "羊肉串", "啤酒"};
        for (int rep = 0; rep < 6; ++rep) {
            twin.resetTopicContext();
            for (const auto &w : techChain) {
                PinyinUserTwin::CommitObservation o;
                o.ctx = {"org.eval.p3", 2, t += 3, 20950, 1, false};
                o.word = w;
                o.selfInfo = 7.0F;
                twin.observeCommit(o);
            }
            twin.resetTopicContext();
            for (const auto &w : dailyChain) {
                PinyinUserTwin::CommitObservation o;
                o.ctx = {"org.eval.p3", 2, t += 3, 20950, 3, false};
                o.word = w;
                o.selfInfo = 7.0F;
                twin.observeCommit(o);
            }
        }
        twin.consolidateIdle();

        // 6b. Zero-shot 128d Scene Prototype Generalization:
        // "页表" is NOT in the 6 static Tech seeds ({"编译","部署","代码","回滚","调试","接口"}),
        // yet after 128d graph diffusion it aligns with Tech prototype (sceneId=2) and NOT Daily (3).
        const float techScore = twin.scoreSceneSemantic(2, "页表", false);
        const float dailyOnTech = twin.scoreSceneSemantic(2, "羊肉串", false);
        const float dailyScore = twin.scoreSceneSemantic(3, "羊肉串", false);
        if (techScore >= 0.04F && dailyScore >= 0.04F &&
            dailyOnTech <= 0.01F) {
            sceneProtoOk = 1;
        }

        // Now pulse "内核" and trigger explicit Rank>0 pairwise picks where
        // 128d TopicEmbed + Sequence support "页表" over static distractor "啤酒".
        const float initEmb = twin.rerankWeight(
            PinyinUserTwin::RerankMode::Compose,
            PinyinUserTwin::RerankChannel::TopicEmbed);
        const float initSeq = twin.rerankWeight(
            PinyinUserTwin::RerankMode::Compose,
            PinyinUserTwin::RerankChannel::Sequence);
        for (int k = 0; k < 5; ++k) {
            twin.resetTopicContext();
            const std::string_view cue[] = {"微内核", "内核"};
            twin.onContextPulse({"org.eval.p3", 2, t += 10, 20950, 1, false},
                                "", false, cue);
            PinyinUserTwin::CommitObservation o;
            o.ctx = {"org.eval.p3", 2, t += 2, 20950, 1, false};
            o.word = "页表";
            o.skippedTopWord = "啤酒";
            o.displayedRank = 2;
            o.chosenSeqScore = 0.85F;
            o.competitorSeqScore = 0.0F;
            o.selfInfo = 7.0F;
            twin.observeCommit(o);
        }
        const float learnedEmb = twin.rerankWeight(
            PinyinUserTwin::RerankMode::Compose,
            PinyinUserTwin::RerankChannel::TopicEmbed);
        const float learnedSeq = twin.rerankWeight(
            PinyinUserTwin::RerankMode::Compose,
            PinyinUserTwin::RerankChannel::Sequence);
        bool allBounded = true;
        for (float wv : twin.rerankWeights(PinyinUserTwin::RerankMode::Compose)) {
            if (wv < 0.25F || wv > 1.60F) allBounded = false;
        }
        if (allBounded && learnedEmb > initEmb + 0.05F &&
            learnedSeq > initSeq + 0.05F) {
            pairwiseOk = 1;
        }

        // Undo rollback + regret attenuation
        twin.resetTopicContext();
        const std::string_view cueUndo[] = {"微内核", "内核"};
        twin.onContextPulse({"org.eval.p3", 2, t += 10, 20950, 1, false},
                            "", false, cueUndo);
        const float preUndoSeq = twin.rerankWeight(
            PinyinUserTwin::RerankMode::Compose,
            PinyinUserTwin::RerankChannel::Sequence);
        {
            PinyinUserTwin::CommitObservation o;
            o.ctx = {"org.eval.p3", 2, t += 2, 20950, 1, false};
            o.word = "页表";
            o.runnerUpWord = "啤酒";
            o.displayedRank = 0;
            o.chosenSeqScore = 0.90F;
            o.competitorSeqScore = 0.0F;
            twin.observeCommit(o);
        }
        if (twin.observeUndo("页表", false)) {
            const float postUndoSeq = twin.rerankWeight(
                PinyinUserTwin::RerankMode::Compose,
                PinyinUserTwin::RerankChannel::Sequence);
            if (postUndoSeq < preUndoSeq - 0.01F) {
                undoOk = 1;
            }
        }

        // Persistence round-trip via TW\trw
        std::stringstream ss;
        twin.save(ss);
        PinyinUserTwin reloaded;
        std::string line;
        while (std::getline(ss, line)) {
            if (line.starts_with("TW\t")) {
                std::istringstream ls(line.substr(3));
                reloaded.loadRecord(ls);
            }
        }
        const auto origW = twin.rerankWeights(PinyinUserTwin::RerankMode::Compose);
        const auto loadW = reloaded.rerankWeights(PinyinUserTwin::RerankMode::Compose);
        bool match = true;
        for (size_t i = 0; i < origW.size(); ++i) {
            if (std::abs(origW[i] - loadW[i]) > 1e-3F) match = false;
        }
        if (match) persistOk = 1;

        // 6c. Role-aware exactProtectMarginDelta
        twin.onContextPulse({"org.eval.p3", 1, t += 10, 20950, 1, false}, "测试", false);
        const float mSearch = twin.exactProtectMarginDelta();
        twin.onContextPulse({"org.eval.p3", 0, t += 10, 20950, 1, false}, "测试", false);
        const float mGen = twin.exactProtectMarginDelta();
        twin.onContextPulse({"org.eval.p3", 2, t += 10, 20950, 1, false}, "测试", false);
        const float mChat = twin.exactProtectMarginDelta();
        if (mSearch > mGen + 0.05F && mGen > mChat + 0.02F) {
            roleMarginOk = 1;
        }
    }

    // 6d. End-to-end Real Memory vs Baseline vs Shuffled Control on real sc.dict + zh_CN.lm
    // 6 homophone pairs disambiguated purely by 128d semantic topic context (NO 'P'/'R'/'X' pref!)
    struct CtrlCase {
        const char *cue1;
        const char *cue2;
        const char *pinyin;
        const char *target;
        const char *wrongCue1;
        const char *wrongCue2;
    };
    const std::vector<CtrlCase> ctrlCases = {
        {"代码", "调试", "jiekou", "接口", "迟到", "理由"},
        {"迟到", "理由", "jiekou", "借口", "代码", "调试"},
        {"攻城", "战场", "gongshi", "攻势", "数学", "推导"},
        {"数学", "推导", "gongshi", "公式", "攻城", "战场"},
        {"工作", "纪要", "huiyi", "会议", "童年", "往事"},
        {"童年", "往事", "huiyi", "回忆", "工作", "纪要"},
    };
    auto evalControl = [&](int mode) -> int {
        // mode 0 = baseline, 1 = real memory, 2 = shuffled cues
        auto imeC = SharedAssets::makeIme();
        auto &prof = imeC->personalProfile();
        prof.setActiveApp("org.eval.ctrl");
        prof.setActiveInputRole(InputRole::ShortMessage);
        auto &tw = prof.userTwin();
        uint64_t t = 1820000000ULL;
        if (mode != 0) {
            const std::vector<std::vector<std::string>> sessions = {
                {"代码", "调试", "编译", "接口"},
                {"迟到", "理由", "辩解", "借口"},
                {"攻城", "战场", "防线", "攻势"},
                {"数学", "推导", "定理", "公式"},
                {"工作", "纪要", "日程", "会议"},
                {"童年", "往事", "岁月", "回忆"},
            };
            for (int rep = 0; rep < 6; ++rep) {
                for (const auto &sess : sessions) {
                    tw.resetTopicContext();
                    for (const auto &w : sess) {
                        PinyinUserTwin::CommitObservation o;
                        o.ctx = {"org.eval.ctrl", 2, t += 3, 20960, 1, false};
                        o.word = w;
                        o.selfInfo = 7.0F;
                        tw.observeCommit(o);
                    }
                }
            }
            tw.consolidateIdle();
        }
        int top1 = 0;
        PinyinContext pctx(imeC.get());
        for (const auto &c : ctrlCases) {
            tw.resetTopicContext();
            if (mode == 1) {
                const std::string_view cues[] = {c.cue1, c.cue2};
                tw.onContextPulse({"org.eval.ctrl", 2, t += 20, 20960, 1, false},
                                  "", false, cues);
            } else if (mode == 2) {
                const std::string_view cues[] = {c.wrongCue1, c.wrongCue2};
                tw.onContextPulse({"org.eval.ctrl", 2, t += 20, 20960, 1, false},
                                  "", false, cues);
            }
            pctx.clear();
            pctx.clearContextWords();
            pctx.type(c.pinyin);
            if (findCandRank(pctx, c.target) == 0) {
                ++top1;
            }
        }
        return top1;
    };
    const int baseWins = evalControl(0);
    const int realWins = evalControl(1);
    const int shufWins = evalControl(2);

    std::cout << "[Suite6 phase3] pairwise_ok=" << pairwiseOk << "/1"
              << " undo_ok=" << undoOk << "/1"
              << " persist_ok=" << persistOk << "/1"
              << " scene_proto=" << sceneProtoOk << "/1"
              << " role_margin=" << roleMarginOk << "/1"
              << " real_vs_ctrl=" << realWins << "/" << baseWins << "/"
              << shufWins << " (of " << ctrlCases.size() << ")\n";
}

void runLivingSelection() {
    auto ime = SharedAssets::makeIme();
    ime->setAdaptiveCandidateLearning(true);
    auto &profile = ime->personalProfile();
    profile.setActiveApp("org.eval.session");
    profile.setActiveInputRole(InputRole::ShortMessage);
    auto &living = profile.living();
    if (!living.loadModelSync("app/src/learning/assets/usr/share/libime/mio_living.bin")) {
        throw std::runtime_error("Missing Living model");
    }
    PinyinContext ctx(ime.get());
    auto query = [&]() {
        ctx.clear();
        ctx.clearContextWords();
        ctx.type("zhixin");
        std::vector<std::string> result;
        for (const auto &c : ctx.candidates()) result.push_back(c.toString());
        return result;
    };
    const auto baseline = query();
    if (baseline.size() < 4 || findCandRank(ctx, "志新") < 3) {
        throw std::runtime_error("Unexpected zhixin dictionary fixture");
    }
    const auto id = living.observeCommit(profile.livingContext(), {}, "志新", "zhi'xin");
    living.breakSequence();
    const auto lifted = query();
    if (lifted.size() < 3 || lifted[0] != baseline[0] || lifted[1] != baseline[1] ||
        lifted[2] != "志新" || ctx.candidateSelectLength(2) != 6) {
        throw std::runtime_error("Topic failed to preserve first two slots or full span");
    }
    ctx.select(2);
    if (!ctx.selected() || ctx.selectedSentence() != "志新") {
        throw std::runtime_error("Selected a different word from displayed slot");
    }
    if (!living.undoCommit(profile.livingContext(), id) || query() != baseline) {
        throw std::runtime_error("Undo did not restore original ranking");
    }
    living.observeCommit(profile.livingContext(), {}, "志新", "zhi'xin");
    ctx.setSensitiveField(true);
    query();
    ctx.setSensitiveField(false);
    if (query() != baseline) throw std::runtime_error("Topic survived sensitive editor");
    auto gz = [&] {
        ctx.clear();
        ctx.clearContextWords();
        ctx.type("g");
        ctx.type("z");
        return findCandRank(ctx, "工作");
    };
    profile.habits().setOption("livingModel", false);
    if (gz() >= 0) throw std::runtime_error("Unexpected gz baseline");
    profile.habits().setOption("livingModel", true);
    profile.setActiveInputRole(InputRole::SearchQuery);
    if (gz() >= 0) throw std::runtime_error("Initials leaked to search");
    profile.setActiveInputRole(InputRole::ShortMessage);
    ctx.setSensitiveField(true);
    if (gz() >= 0) throw std::runtime_error("Initials leaked to sensitive field");
    ctx.setSensitiveField(false);
    const int pos = gz();
    if (pos < 0 || pos >= 3 || ctx.candidateSelectLength(pos) != 2 ||
        ctx.candidateFullPinyin(pos) != "gong'zuo") {
        throw std::runtime_error("Missing full-span Living gz arc");
    }
    ctx.select(pos);
    if (!ctx.selected() || ctx.selectedSentence() != "工作" ||
        ctx.selectedFullPinyin() != "gong'zuo") {
        throw std::runtime_error("Initials selection or spelling mismatch");
    }
    ctx.learn();
    if (ctx.lastLearnRecord().targetPinyin != "gong'zuo" ||
        ctx.lastLearnRecord().rawInput != "gz") {
        throw std::runtime_error("Initials lost the typed or decoded keys");
    }
    std::cout << "[Living] incremental initials, spelling, selection and gates PASS\n";
    auto prediction = SharedAssets::makePrediction(*ime);
    struct Rewrite { std::string cue, from, to, py; };
    for (const auto &[prompt, from, to, py] : std::vector<Rewrite>{
             {"我就", "觉得", "感觉", "gan'jue"}, {"非常", "喜欢", "期待", "qi'dai"},
             {"我不太", "喜欢", "赞成", "zan'cheng"}, {"太", "幸福", "开心", "kai'xin"}}) {
        const std::vector<std::string> cue{prompt};
        auto rank = [&]() {
            const auto next = prediction->predictWithScore(buildLmState(*ime, cue), cue, {}, 12);
            for (size_t i = 0; i < next.size(); ++i) {
                if (std::get<0>(next[i]) == to) return i + 1;
            }
            return size_t{0};
        };
        auto replace = [&](bool explicitEdit) {
            const auto scope = profile.livingContext();
            auto cid = living.observeCommit(scope, {}, to, py);
            if (explicitEdit && !living.observeRewrite(scope, cid, from, to)) {
                throw std::runtime_error("Dropped explicit rewrite");
            }
        };
        living.clearUserState();
        replace(false);
        replace(false);
        const auto control = rank();
        living.clearUserState();
        replace(true);
        const auto once = rank();
        replace(true);
        const auto twice = rank();
        std::cout << "[Living] " << prompt << " -> " << to
                  << " merged prediction rank (0 absent): "
                  << control << "/" << once << "/" << twice << std::endl;
        if (!twice || twice > 3 || (control && twice > control) ||
            (prompt == "我就" && (once == 1 || twice != 1))) {
            throw std::runtime_error("Rewrite preference did not reach merged prediction");
        }
    }
    living.clearUserState();
    profile.setLivingPeer(1);
    const std::vector<std::pair<std::string, std::string>> name{
        {"星", "xing"}, {"洛", "luo"}, {"湾", "wan"}};
    auto probe = [&](std::string_view raw, bool shouldRecall) {
        ctx.clear();
        ctx.clearContextWords();
        for (const char c : raw) ctx.type(std::string(1, c));
        const auto rank = findCandRank(ctx, "星洛湾");
        if (!shouldRecall) {
            if (rank >= 0) throw std::runtime_error("Private term leaked to another scope");
            return;
        }
        if (rank < 0 || rank >= 3 || ctx.candidateSelectLength(rank) != raw.size() ||
            ctx.candidateFullPinyin(rank) != "xing'luo'wan") {
            throw std::runtime_error("Personal term missing exact spelling/span");
        }
        ctx.select(rank);
        if (!ctx.selected() || ctx.selectedSentence() != "星洛湾" ||
            ctx.selectedFullPinyin() != "xing'luo'wan") {
            throw std::runtime_error("Wrong personal term selected");
        }
        std::cout << "[Living] personal " << raw << " rank=" << rank + 1 << std::endl;
    };
    probe("xlw", false);
    for (int i = 0; i < 3; ++i) living.observeCommitSegments(profile.livingContext(), {}, name);
    living.endSession();
    probe("xlw", true);
    probe("xingluowan", true);
    profile.setLivingPeer(2);
    probe("xlw", false);
    profile.setLivingPeer(1);
    ctx.setSensitiveField(true);
    probe("xlw", false);
    ctx.setSensitiveField(false);
    probe("xlw", true);
    profile.setActiveApp("other.chat");
    if (profile.livingContext().peer) throw std::runtime_error("Peer survived app switch");
    profile.setLivingPeer(1);
    probe("xlw", false);
    std::cout << "[Living] third slot, selection, undo and sensitive reset PASS\n";
}

} // namespace

int main() {
    std::cout << "=== Mio Rerank Offline Eval (dim=" << PinyinUserTwin::embeddingDimension() << ") ===\n";
    auto ime = SharedAssets::makeIme();
    runSuite1MultiWord(*ime);
    runSuite2Sem128();
    runSuite3Homophone();
    runSuite4Predict();
    runSuite5SafetyAndLatency();
    runSuite6Phase3();
    runLivingSelection();
    return 0;
}
