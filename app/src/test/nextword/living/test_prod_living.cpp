// Native integration test for production libime::PinyinLivingModel + MIO2 asset.
#undef NDEBUG
#include <cassert>
#include <algorithm>
#include <chrono>
#include <cstdio>
#include <sstream>
#include <string>
#include <thread>
#include <vector>
#include "libime/pinyin/pinyinliving.h"

int main() {
    libime::PinyinLivingModel lm;
    // 1. Test async background load of actual APK asset
    lm.loadModelAsync("app/src/learning/assets/usr/share/libime/mio_living.bin");
    auto t0 = std::chrono::steady_clock::now();
    while (!lm.isReady()) {
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
        auto elapsed = std::chrono::duration_cast<std::chrono::milliseconds>(
                           std::chrono::steady_clock::now() - t0)
                           .count();
        assert(elapsed < 5000 && "Async load timed out");
    }
    auto loadMs = std::chrono::duration<double, std::milli>(
                      std::chrono::steady_clock::now() - t0)
                      .count();
    printf("Async load mio_living.bin: %.2f ms (ready=%d)\n", loadMs, lm.isReady());

    // 2. Test zero-rule long-range prediction on base L0
    libime::PinyinLivingModel::Context ctx{"com.tencent.mm", 2, 1800000000ULL};
    std::vector<std::string> hw = {"今天", "的", "作业", "我", "还", "没"};
    auto basePreds = lm.predictNext(ctx, hw, {}, 5);
    assert(!basePreds.empty() && basePreds[0].word == "写");
    printf("Zero-rule long-range '今天 的 作业 我 还 没' -> %s (%.2f)\n",
           basePreds[0].word.c_str(), basePreds[0].prob);

    // 3. Teach OOV slang ("无语", "星港") & verify generalization on UNSEEN contexts!
    std::vector<std::string> p1 = {"这个", "游戏", "真的", "很"};
    std::vector<std::string> p2 = {"这", "件", "事情", "真的", "很"};
    std::vector<std::string> p3 = {"今天", "的", "课", "真的", "太"};
    std::vector<std::string> p4 = {"今天", "去", "部署"};
    std::vector<std::string> p5 = {"明天", "要", "上线"};
    lm.observeCommit(ctx, p1, "无语", "wu'yu", false);
    lm.observeCommit(ctx, p2, "无语", "wu'yu", false);
    lm.observeCommit(ctx, p3, "无语", "wu'yu", false);
    lm.observeCommit(ctx, p4, "星港", "xing'gang", false);
    lm.observeCommit(ctx, p5, "星港", "xing'gang", false);

    // Unseen zero-key + 1-key pinyin
    std::vector<std::string> u1 = {"这个", "软件", "真的", "很"};
    auto oovZero = lm.predictNext(ctx, u1, {}, 5);
    bool foundWuyu0 = false;
    for (size_t i = 0; i < std::min<size_t>(3, oovZero.size()); ++i)
        if (oovZero[i].word == "无语") foundWuyu0 = true;
    printf("Unseen zero-key '这个 软件 真的 很' top3: %s %s %s\n",
           oovZero.size() > 0 ? oovZero[0].word.c_str() : "-",
           oovZero.size() > 1 ? oovZero[1].word.c_str() : "-",
           oovZero.size() > 2 ? oovZero[2].word.c_str() : "-");
    assert(foundWuyu0 && "Expected OOV '无语' in top-3 on unseen sentence");

    std::vector<std::string> u2 = {"下午", "去", "测试"};
    auto oovPy = lm.completePrefix(ctx, u2, "x", 3);
    bool foundXg = false;
    for (const auto &c : oovPy) {
        if (c.word == "星港" && c.pinyin == "xing'gang") foundXg = true;
    }
    assert(foundXg && "Expected OOV '星港' with formatted pinyin on unseen 'x'");
    printf("Unseen 1-key '下午 去 测试 [x]' -> found 星港 (xing'gang)\n");

    // 4. Test App Scope Isolation: another app must NOT see com.tencent.mm OOV slang!
    libime::PinyinLivingModel::Context workCtx{"com.alibaba.work", 2, 1800000010ULL};
    auto workPreds = lm.predictNext(workCtx, u1, {}, 5);
    for (const auto &c : workPreds)
        assert(c.word != "无语" && "Cross-app leak!");
    printf("App scope isolation verified (zero leak into com.alibaba.work)\n");

    // 5. Test Binary Persistence Round-Trip!
    std::stringstream ss(std::ios::in | std::ios::out | std::ios::binary);
    assert(lm.saveUserState(ss));
    const auto savedBytes = ss.str().size();
    libime::PinyinLivingModel lm2;
    assert(lm2.loadModelSync("app/src/learning/assets/usr/share/libime/mio_living.bin"));
    assert(lm2.loadUserState(ss));
    auto restoredPy = lm2.completePrefix(ctx, u2, "x", 3);
    bool restoredXg = false;
    for (const auto &c : restoredPy)
        if (c.word == "星港") restoredXg = true;
    assert(restoredXg && "Persistence round-trip lost 星港");
    printf("Persistence round-trip PASS (%zu bytes saved)\n", savedBytes);

    // 6. Test Undo & Forget!
    std::vector<std::string> p6 = {"这个", "需求", "太"};
    std::vector<std::string> u3 = {"这个", "代码", "太"};
    lm2.observeCommit(ctx, p6, "离谱", "li'pu", false);
    auto beforeUndo = lm2.completePrefix(ctx, u3, "l", 3);
    bool sawLipu = false;
    for (const auto &c : beforeUndo) if (c.word == "离谱") sawLipu = true;
    assert(sawLipu);
    assert(lm2.undoLastCommit(ctx));
    auto afterUndo = lm2.completePrefix(ctx, u3, "l", 3);
    for (const auto &c : afterUndo) assert(c.word != "离谱");

    lm2.forgetWord("无语");
    auto afterForget = lm2.predictNext(ctx, u1, {}, 5);
    for (const auto &c : afterForget) assert(c.word != "无语");

    // 7. Test observeCommitSegments, 2-char Jianpin, scoreCandidatesBatch,
    //    undoCommit(id), mergeApp, and pre-load blockedWords reconciliation!
    {
        libime::PinyinLivingModel::Context segCtx{"com.seg.app", 2, 1800000100ULL};
        std::vector<std::pair<std::string, std::string>> segs = {
            {"明天", "ming'tian"}, {"去", "qu"}, {"星港", "xing'gang"}};
        const std::vector<std::string> priorPlan = {"计划"};
        const std::vector<std::string> priorArr = {"安排"};
        const std::vector<std::string> queryCtx = {"下午", "去"};
        const std::vector<std::string> priorBug1 = {"这个", "问题", "太"};
        const std::vector<std::string> priorBug2 = {"这个", "bug", "太"};
        const uint64_t cid1 = lm2.observeCommitSegments(segCtx, priorPlan, segs, false);
        assert(cid1 != 0);
        const uint64_t cid2 = lm2.observeCommitSegments(segCtx, priorArr, segs, false);
        assert(cid2 != 0 && cid2 != cid1);

        // 2-char Jianpin "xg" must recall "星港"
        auto jp = lm2.completePrefix(segCtx, queryCtx, "xg", 3);
        bool foundJp = false;
        for (const auto &c : jp) {
            if (c.word == "星港" && c.pinyin == "xing'gang") foundJp = true;
        }
        assert(foundJp && "Expected 2-char Jianpin 'xg' to recall '星港'");

        // scoreCandidatesBatch scores competing composing candidates
        const std::string_view batchWords[] = {"星港", "香蕉", "西瓜"};
        float batchBonuses[3]{0.f, 0.f, 0.f};
        lm2.scoreCandidatesBatch(segCtx, queryCtx, batchWords, batchBonuses);
        assert(batchBonuses[0] > batchBonuses[1] && batchBonuses[0] > 0.05f);

        // undoCommit(id): stale ID rejected, matching ID succeeds
        const uint64_t cid3 =
            lm2.observeCommit(segCtx, priorBug1, "抓马", "zhua'ma", false);
        assert(cid3 != 0);
        assert(!lm2.undoCommit(segCtx, cid3 - 1));
        assert(lm2.undoCommit(segCtx, cid3));
        auto afterIdUndo = lm2.completePrefix(segCtx, priorBug2, "zm", 3);
        for (const auto &c : afterIdUndo) assert(c.word != "抓马");

        // mergeApp transfers learned state to destination app
        lm2.mergeApp("com.seg.app", "com.merged.app");
        libime::PinyinLivingModel::Context mergedCtx{"com.merged.app", 2, 1800000200ULL};
        auto mergedJp = lm2.completePrefix(mergedCtx, queryCtx, "xg", 3);
        bool foundMerged = false;
        for (const auto &c : mergedJp) if (c.word == "星港") foundMerged = true;
        assert(foundMerged && "mergeApp must preserve L2/L3a memories");

        // Pre-model-load loadUserState reconciles blockedWords after loadModelSync
        std::stringstream ss2(std::ios::in | std::ios::out | std::ios::binary);
        assert(lm2.saveUserState(ss2));
        libime::PinyinLivingModel lm3;
        assert(lm3.loadUserState(ss2));
        assert(lm3.loadModelSync("app/src/learning/assets/usr/share/libime/mio_living.bin"));
        auto afterReconcile = lm3.predictNext(ctx, u1, {}, 5);
        for (const auto &c : afterReconcile) assert(c.word != "无语");
    }

    // 8. Undo is commit- and scope-specific, including serialized OOV spelling.
    {
        using Model = libime::PinyinLivingModel;
        Model m;
        assert(m.loadModelSync("app/src/learning/assets/usr/share/libime/mio_living.bin"));
        Model::Context a{"lab.a", 2, 1000}, b{"lab.b", 2, 1000};
        const std::vector<std::string> before{"准备", "去"};
        auto saved = [&]() {
            std::ostringstream out;
            assert(m.saveUserState(out));
            return out.str();
        };
        auto topic = [&](Model::Context c, std::string_view spelling = "xing'gang") {
            const std::string_view words[]{"星港"};
            const std::string_view codes[]{spelling};
            float scores[]{-1.0f};
            m.scoreTopicsBatch(c, words, codes, scores);
            return scores[0];
        };
        assert(m.observeCommit(b, before, "明天", "ming'tian"));
        auto id = m.observeCommit(a, before, "星港", "xing'gang");
        assert(id && topic(a) > 0 && topic(b) == 0 && topic(a, "xing'guang") == 0);
        assert(!m.undoCommit(b, id) && !m.undoCommit(a, id - 1));
        assert(m.undoCommit(a, id) && !m.undoLastCommit(a) && topic(a) == 0);
        auto data = saved();
        assert(data.find("星港") == std::string::npos);
        assert(data.find("xing'gang") == std::string::npos);

        // Clause openers have no transition, so their only memory is volatile.
        assert(m.observeCommit(a, {}, "星港", "xing'gang"));
        m.breakSequence();
        assert(topic(a) > 0 && saved().find("星港") == std::string::npos);
        assert(topic({"lab.a", 1, 1000}) == 0);
        assert(topic({"lab.a", 2, 1046}) == 0);
        m.endSession();
        assert(topic(a) == 0);
        id = m.observeCommit(a, before, "星港", "xing'gang", true);
        assert(id && topic(a) == 0 && m.undoCommit(a, id));
        assert(m.observeCommit(a, before, "星港", "xing'gang"));
        const auto updates = m.stats().updates;
        std::vector<std::pair<std::string, std::string>> pair{
            {"明天", "ming'tian"}, {"星港", "xing'gong"}};
        id = m.observeCommitSegments(a, before, pair);
        assert(id && m.undoCommit(a, id) && m.stats().updates == updates);
        data = saved();
        assert(data.find("xing'gang") != std::string::npos);
        assert(data.find("xing'gong") == std::string::npos);
        assert(topic(a) > 0 && topic(a, "xing'gong") == 0);
        std::istringstream restored(data);
        assert(m.loadUserState(restored) && topic(a) == 0 && !m.undoLastCommit(a));
        assert(m.observeCommit(a, {}, "星港", "xing'gang"));
        for (int i = 0; i < 13; ++i) m.observeCommit(a, {}, "我", "wo");
        assert(topic(a) == 0);
        assert(m.observeCommit(a, {}, "星港", "xing'gang"));
        m.forgetWord("星港");
        assert(topic(a) == 0 && !m.undoLastCommit(a));
        printf("Session isolation, expiry, persistence and scoped undo PASS!\n");
    }

    // 9. Personal style and explicit editor rewrites. Each fixture starts
    // with a fresh profile. Observe at a clause boundary so L1 has no cue.
    {
        using Model = libime::PinyinLivingModel;
        Model m;
        assert(m.loadModelSync("app/src/learning/assets/usr/share/libime/mio_living.bin"));
        Model::Context a{"lab.a", 2, 1000}, b{"lab.b", 2, 1000};
        struct Fixture { std::string cue, from, to; };
        int baseline = 0, one = 0, two = 0, cases = 0;
        for (const auto &[cue, from, to] : std::vector<Fixture>{
                 {"我就", "觉得", "感觉"}, {"非常", "喜欢", "期待"},
                 {"我不太", "喜欢", "赞成"}, {"太", "幸福", "开心"}}) {
            ++cases;
            m.clearUserState();
            const std::vector<std::string> context{cue};
            auto top = [&](Model::Context c) {
                auto v = m.predictNext(c, context, {}, 4);
                assert(!v.empty());
                return v.front().word;
            };
            auto style = [&](Model::Context c, bool opener) {
                const std::string_view words[]{to};
                float score[1];
                m.scoreStyleBatch(c, opener, words, score);
                return score[0];
            };
            assert(top(a) == from);
            // Matched control with the same two manual words but no edit.
            m.observeCommit(a, {}, to, {});
            m.observeCommit(a, {}, to, {});
            baseline += top(a) == to;
            assert(top(a) == from);
            m.clearUserState();
            auto id = m.observeCommit(a, {}, to, {}, true);
            assert(!m.observeRewrite(a, id, from, to));
            assert(m.undoCommit(a, id));
            auto replace = [&] {
                auto cid = m.observeCommit(a, {}, to, {});
                assert(!m.observeRewrite(b, cid, from, to));
                assert(!m.observeRewrite(a, cid - 1, from, to));
                assert(!m.observeRewrite(a, cid, to, from));
                assert(m.observeRewrite(a, cid, from, to));
                assert(!m.observeRewrite(a, cid, from, to));
                return cid;
            };
            replace();
            assert(top(a) == from && style(a, true) == 0);
            one += top(a) == to;
            id = replace();
            assert(style(a, true) > style(a, false) && style(b, true) == 0);
            assert(style({"lab.a", 1, 1000}, true) == 0);
            assert(top(a) == to && top(b) == from);
            two += top(a) == to;
            assert(m.undoCommit(a, id) && style(a, true) == 0 && top(a) == from);
            replace();
            std::ostringstream saved;
            assert(m.saveUserState(saved));
            std::istringstream restored(saved.str());
            assert(m.loadUserState(restored) && top(a) == to && style(a, true) > 0);
            std::istringstream truncated(saved.str().substr(0, saved.str().size() - 1));
            assert(!m.loadUserState(truncated) && top(a) == to);
            id = m.observeCommit(a, {}, from, {});
            assert(m.observeRewrite(a, id, to, from) && top(a) == from);
            assert(m.undoCommit(a, id) && top(a) == to);
            m.forgetWord(to);
            assert(top(a) == from && style(a, true) == 0);
        }
        // The commit that crosses the decay boundary must restore both
        // counts and their denominator on undo. No transitions at openers.
        m.clearUserState();
        auto openerScore = [&](Model::Context c) {
            const std::string_view words[]{"赞成"};
            float scores[1];
            m.scoreStyleBatch(c, true, words, scores);
            return scores[0];
        };
        m.observeCommit(a, {}, "赞成", {});
        m.observeCommit(a, {}, "赞成", {});
        for (int i = 0; i < 4094; ++i) m.observeCommit(a, {}, "觉得", {});
        const float beforeDecay = openerScore(a);
        assert(beforeDecay > 0);
        auto id = m.observeCommit(a, {}, "觉得", {});
        assert(!openerScore(a) && m.undoCommit(a, id) && openerScore(a) == beforeDecay);
        for (int i = 0; i < 6; ++i) m.observeCommit(b, {}, "赞成", {});
        m.mergeApp(a.app, b.app);
        assert(!openerScore(a) && openerScore(b) > 0);
        std::ostringstream merged;
        assert(m.saveUserState(merged));
        std::istringstream input(merged.str());
        assert(m.loadUserState(input) && openerScore(b) > 0);
        m.clearApp(b.app);
        assert(!openerScore(b));

        // One scope with no style entries. Removing its two empty count
        // fields yields the exact v2 payload, including the L2 initial index.
        m.observeCommit(a, std::vector<std::string>{"今天"}, "去", "qu");
        std::ostringstream current;
        assert(m.saveUserState(current));
        auto legacy = current.str();
        legacy[4] = 4;
        legacy.resize(legacy.size() - sizeof(uint32_t));
        std::istringstream v4(legacy);
        assert(m.loadUserState(v4) && !openerScore(a));
        legacy[4] = 3;
        legacy.resize(legacy.size() - 3 * sizeof(uint32_t));
        std::istringstream v3(legacy);
        assert(m.loadUserState(v3) && !openerScore(a));
        legacy[4] = 2;
        legacy.resize(legacy.size() - 2 * sizeof(uint32_t));
        std::istringstream v2(legacy);
        assert(m.loadUserState(v2) && !openerScore(a));
        printf("Scripted rewrite Top1 out of %d: baseline=%d once=%d twice=%d\n",
               cases, baseline, one, two);
    }

    // Personal words are evidence from repeated typed commits, never from
    // prediction clicks. The volatile topic must not mask a missing index.
    {
        using Model = libime::PinyinLivingModel;
        Model m;
        assert(m.loadModelSync("app/src/learning/assets/usr/share/libime/mio_living.bin"));
        Model::Context a{"chat", 2, 1000, 1}, b{"chat", 2, 1000, 2};
        auto seen = [&](Model::Context c, std::string_view key = "xingluowan") {
            return !m.recallSpelling(c, key).empty();
        };
        const std::vector<std::pair<std::string, std::string>> pieces{
            {"星", "xing"}, {"洛", "luo"}, {"湾", "wan"}};
        m.observeCommitSegments(a, {}, pieces, true);
        m.observeCommitSegments(a, {}, pieces);
        assert(!seen(a));
        auto id = m.observeCommitSegments(a, {}, pieces);
        assert(seen(a) && !seen(b) && !seen({"other", 2, 1000, 1}) &&
               !seen({"chat", 1, 1000, 1}) && !seen(a, "xingluo"));
        assert(!m.undoCommit(b, id) && m.undoCommit(a, id) && !seen(a));
        m.observeCommitSegments(a, {}, pieces);
        m.endSession();
        auto list = m.recallInitials(a, {}, "xlw");
        assert(std::any_of(list.begin(), list.end(), [](const auto &p) {
            return p.word == "星洛湾" && p.pinyin == "xing'luo'wan" && p.isPersonal;
        }));
        for (int i = 0; i < 3; ++i) {
            m.observeCommit(a, {}, "感觉", "gan'jue");
            m.observeCommit(b, {}, "觉得", "jue'de");
        }
        auto verify = [&]() {
            const std::string_view terms[]{"感觉", "觉得"};
            float sa[2], sb[2];
            m.scoreStyleBatch(a, true, terms, sa);
            m.scoreStyleBatch(b, true, terms, sb);
            assert(sa[0] > 0 && sa[1] == 0 && sb[0] == 0 && sb[1] > 0);
            assert(seen(a) && !seen(b));
        };
        verify();
        std::ostringstream saved;
        assert(m.saveUserState(saved));
        std::istringstream restored(saved.str());
        assert(m.loadUserState(restored));
        verify();
        m.mergeApp("chat", "*");
        verify();
        m.clearPeer("chat", 2);
        const std::string_view term[]{"觉得"};
        float score[1];
        m.scoreStyleBatch(b, true, term, score);
        assert(score[0] == 0 && seen(a));
        m.forgetWord("星洛湾");
        assert(!seen(a));
        printf("Personal full/initial recall, scoped style, undo, reload and clear PASS\n");
    }

    // Repeated manual phrases, whole clause endings and hierarchy.
    {
        using Model = libime::PinyinLivingModel;
        Model m;
        assert(m.loadModelSync("app/src/learning/assets/usr/share/libime/mio_living.bin"));
        Model::Context a{"chat", 2, 1000, 1}, b{"chat", 2, 1000, 2}, c{"chat", 2, 1000, 3};
        const std::vector<std::string> prefix{"明天"};
        const std::vector<std::pair<std::string, std::string>> words{
            {"明天", "ming'tian"}, {"我们", "wo'men"}, {"一起", "yi'qi"},
            {"去", "qu"}, {"吃饭", "chi'fan"}};
        auto train = [&](bool pick = false) {
            auto id = m.observeCommitSegments(a, {}, words, pick);
            m.finishClause(a);
            return id;
        };
        auto start = [&]() {
            m.observeCommit(a, {}, "明天", "ming'tian");
            return m.predictContinuation(a, prefix);
        };
        train();
        train(true);
        assert(start().empty());
        auto last = train();
        assert(m.undoCommit(a, last) && start().empty());
        train();
        assert(start() == "我们一起去吃饭");
        assert(m.predictContinuation(a, std::vector<std::string>{"今天"}).empty());
        assert(m.predictContinuation({"chat", 2, 1046, 1}, prefix).empty());
        assert(m.predictContinuation({"chat", 1, 1000, 1}, prefix).empty());
        m.observeCommit(a, prefix, "我们", "wo'men");
        assert(m.predictContinuation(a, std::vector<std::string>{"明天", "我们"}) == "一起去吃饭");
        m.breakSequence();
        assert(m.predictContinuation(a, prefix).empty());
        m.observeCommit(b, {}, "明天", "ming'tian");
        assert(m.predictContinuation(b, prefix).empty());
        std::ostringstream saved;
        assert(m.saveUserState(saved));
        std::istringstream broken(saved.str().substr(0, saved.str().size() - 1));
        assert(!m.loadUserState(broken));
        std::istringstream restored(saved.str());
        assert(m.loadUserState(restored) && start() == "我们一起去吃饭");
        auto lift = [&](Model::Context ctx) {
            const std::string_view term[]{"明天"};
            float result[1];
            m.scoreStyleBatch(ctx, true, term, result);
            return result[0];
        };
        assert(lift(c) > 0 && lift(c) < lift(a));
        assert(lift({"different", 2, 1000, 3}) == 0 && lift({"chat", 3, 1000, 3}) == 0);
        m.clearPeer("chat", 2);
        assert(lift(c) == 0);
        m.forgetWord("一起去");
        assert(start() != "我们一起去吃饭");
        m.clearPeer("chat", 1);
        assert(start().empty());
        printf("Continuation, undo, persistence, scope and hierarchical style PASS\n");
    }

    // Vary the middle tokens. A pure suffix match cannot distinguish these
    // two continuations. Each target has the same number of training events.
    {
        using Model = libime::PinyinLivingModel;
        Model m;
        assert(m.loadModelSync("app/src/learning/assets/usr/share/libime/mio_living.bin"));
        Model::Context c{"intent", 2, 1010};
        auto rank = [&](std::string cue, std::string target) {
            const std::vector<std::string> prefix{cue, "还", "要", "买"};
            const auto v = m.predictNext(c, prefix, {}, 12);
            for (size_t i = 0; i < v.size(); ++i)
                if (v[i].word == target) return static_cast<int>(i + 1);
            return 0;
        };
        const auto first = rank("生日", "蛋糕");
        const auto second = rank("考试", "书");
        for (std::string middle : {"想", "去", "需要", "可以"}) {
            m.observeCommit(c, std::vector<std::string>{"生日", middle, "买"}, "蛋糕", "dan'gao");
            m.observeCommit(c, std::vector<std::string>{"考试", middle, "买"}, "书", "shu");
        }
        const auto cake = rank("生日", "蛋糕");
        const auto book = rank("考试", "书");
        printf("Variable-gap intent rank: %d/%d -> %d/%d\n", first, second, cake, book);
        assert(cake && cake <= 3 && book && book <= 3);
        assert(cake < rank("生日", "书") && book < rank("考试", "蛋糕"));
        std::ostringstream data;
        assert(m.saveUserState(data));
        std::istringstream loaded(data.str());
        assert(m.loadUserState(loaded));
        assert(rank("生日", "蛋糕") == cake && rank("考试", "书") == book);
        m.forgetWord("蛋糕");
        assert(!rank("生日", "蛋糕"));
        m.clearUserState();
        // A conflicting suffix must not inherit the preceding clause.
        const std::vector<std::string> prefix{"我", "今天", "下午", "想"};
        const std::vector<std::string> other{"你", "明天"};
        const auto cold = m.predictNext(c, other, {}, 5);
        m.observeCommit(c, prefix, "去", "qu", true);
        const auto mismatch = m.predictNext(c, other, {}, 5);
        assert(!cold.empty() && cold.size() == mismatch.size());
        for (size_t i = 0; i < cold.size(); ++i) assert(cold[i].word == mismatch[i].word);
    }

    printf("Undo & Forget & Living v2 Regressions PASS! Stats: scopes=%zu episodes=%zu updates=%zu bytes=%zu\n",
           lm2.stats().scopes, lm2.stats().episodes, lm2.stats().updates, lm2.stats().bytes);
    return 0;
}
