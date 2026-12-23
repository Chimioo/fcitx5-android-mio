// SPDX-License-Identifier: LGPL-2.1-or-later
// Host-only, synthetic data. No Android profile or user dictionary is opened.
#include <algorithm>
#include <ctime>
#include <iostream>
#include <sstream>
#include <stdexcept>
#include <string>
#include <vector>
#include <libime/pinyin/pinyinhabits.h>
#include <libime/pinyin/pinyinusertwin.h>

using Twin = libime::PinyinUserTwin;
using Memory = libime::PinyinHabitMemory;
using Context = Memory::Context;
using Picks = std::vector<Memory::Suggestion>;

namespace {
void check(bool ok, const char *name) {
    if (!ok) throw std::runtime_error(name);
}

template <typename Model>
void roundTrip(const Model &from, Model &to) {
    std::stringstream buffer;
    from.save(buffer);
    std::string line;
    while (std::getline(buffer, line)) {
        std::istringstream fields(line.substr(line.find('\t') + 1));
        to.loadRecord(fields);
    }
}

// Report violations independently so fixing one does not hide the others.
int auditIsolation() {
    uint64_t now = std::time(nullptr);
    int failures = 0;
    auto train = [&](Twin &t, const std::string &app, bool isolated) {
        ++now;
        Twin::CommitObservation x;
        x.ctx = {app, 2, now, int(now / 86400), 2, isolated};
        x.word = "星港";
        x.targetPinyin = "xing'gang";
        x.rawInput = "xinggang";
        t.observeCommit(x);
    };
    auto probe = [&](Twin &t, const char *stage) {
        t.setActiveScope("org.target", true);
        const auto prior = t.scoreHpypPrior("星港", now);
        const auto matches = t.proactiveJianpinMatches("xg", 3);
        if (prior > 0 || !matches.empty()) ++failures;
        std::cout << stage << " prior=" << prior << " matches="
                  << matches.size() << '\n';
    };
    Twin isolated;
    for (int i = 0; i < 4; ++i)
        train(isolated, "org.app" + std::to_string(i), true);
    probe(isolated, "four-owners");
    train(isolated, "org.app4", true);
    probe(isolated, "five-owners");
    for (int i = 0; i < 5; ++i)
        isolated.clearApp("org.app" + std::to_string(i));
    probe(isolated, "after-clear");
    check(isolated.semanticVocabSize() == 0, "orphaned semantic node");

    Twin shared;
    for (int i = 0; i < 6; ++i) train(shared, "org.source", false);
    probe(shared, "shared-to-isolated");
    Twin sharedReload;
    roundTrip(shared, sharedReload);
    probe(sharedReload, "shared-reloaded");
    sharedReload.setActiveScope("org.peer", false);
    check(!sharedReload.proactiveJianpinMatches("xg", 3).empty(), "lost shared words");

    Twin undo;
    for (int i = 0; i < 6; ++i) train(undo, "org.source", true);
    probe(undo, "before-target-commit");
    train(undo, "org.target", true);
    check(undo.observeUndo("星港", false), "undo failed");
    probe(undo, "after-target-undo");
    undo.setActiveScope("org.source", true);
    check(!undo.proactiveJianpinMatches("xg", 3).empty(), "source lost");
    train(undo, "org.target", true);
    check(undo.proactiveJianpinMatches("xg", 3).empty(), "pooled counts");
    train(undo, "org.target", true);
    Twin restored;
    roundTrip(undo, restored);
    restored.setActiveScope("org.target", true);
    check(restored.scoreHpypPrior("星港", now) > 0 &&
              restored.proactiveJianpinMatches("xg", 3).empty(), "target reload");
    restored.clearApp("org.target");
    probe(restored, "after-reload-clear");
    restored.setActiveScope("org.source", true);
    check(!restored.proactiveJianpinMatches("xg", 3).empty(), "source reload");
    restored.mergeApp("org.source", "org.target", true);
    check(restored.scoreHpypPrior("星港", now) == 0, "merge source");
    restored.setActiveScope("org.target", true);
    check(restored.scoreHpypPrior("星港", now) > 0, "merge target");
    restored.forgetWord("星港");
    probe(restored, "after-forget");
    Twin sentence;
    Twin::CommitObservation x;
    x.ctx = {"org.target", 2, ++now, int(now / 86400), 2, true};
    x.word = "星港回滚";
    const std::string_view tokens[] = {"星港", "回滚"};
    x.segmentWords = tokens;
    sentence.observeCommit(x);
    check(sentence.scoreHpypPrior("星港", now) > 0, "segment missing");
    check(sentence.observeUndo(x.word, false), "sentence undo");
    probe(sentence, "after-segment-undo");
    return failures;
}

void compareHabits() {
    Memory memory;
    Context src{"org.source", 2, 1800000000, 20833, {}};
    Context dst = src;
    dst.app = "org.target";
    auto direct = dst;
    direct.backoffApp = src.app;
    auto teach = [&](const Context &ctx, const char *word, const char *py) {
        memory.breakSequence();
        check(memory.commit(ctx, "确认", word, py, "xm", {}) != 0, "commit");
    };
    for (int i = 0; i < 6; ++i) teach(src, "项目", "xiang'mu");
    auto compare = [&](const char *stage) {
        memory.setPeer(dst.app, false);
        auto local = memory.complete(dst, "确认", "xm");
        auto borrowed = memory.complete(direct, "确认", "xm");
        check(memory.setPeer(dst.app, true) && memory.setPeer(src.app, true),
              "opt in");
        auto gated = memory.complete(dst, "确认", "xm");
        auto top = [](const Picks &p) {
            return p.empty() ? std::string("-") : p.front().word +
                (p.front().promote ? "*" : "");
        };
        std::cout << stage << " local=" << top(local) << " direct="
                  << top(borrowed) << " gated=" << top(gated) << '\n';
        check(gated.size() == local.size(), "changed recall size");
        for (const auto &p : gated)
            check(std::ranges::find(local, p.word, &Memory::Suggestion::word)
                      != local.end(), "new word from another app");
        return gated;
    };
    check(compare("cold").empty(), "cold transfer");
    teach(dst, "姓名", "xing'ming");
    check(compare("one-local").at(0).word == "姓名", "local preference");
    teach(dst, "项目", "xiang'mu");
    check(compare("unrelated").at(0).word == "姓名", "ungated tie");
    auto share = [&](const Context &c, const char *w, const char *py) {
        memory.breakSequence();
        return memory.commit(c, "", w, py, "", {});
    };
    Context stranger = src;
    stranger.app = "org.unrelated";
    memory.setPeer(stranger.app, true);
    for (int i = 0; i < 6; ++i) teach(stranger, "姓名", "xing'ming");
    for (const auto &c : {src, dst, stranger}) {
        for (int i = 0; i < 3; ++i) {
            share(c, "收到", "shou'dao");
            share(c, "谢谢", "xie'xie");
            share(c, "版本", "ban'ben");
        }
    }
    check(memory.closestPeer(dst.app, dst.now).empty(), "generic overlap");
    for (int i = 0; i < 2; ++i) share(src, "发布", "fa'bu");
    share(dst, "发布", "fa'bu");
    check(memory.closestPeer(dst.app, dst.now).empty(), "single overlap");
    auto id = share(dst, "发布", "fa'bu");
    check(memory.closestPeer(dst.app, dst.now) == src.app, "related");
    check(memory.undo(id, dst) && memory.closestPeer(dst.app, dst.now).empty(),
          "undo association");
    share(dst, "发布", "fa'bu");
    auto close = compare("tie");
    check(close.at(0).word == "项目" && !close.at(0).promote, "tie");
    check(close.front().reasons & Memory::Peer, "peer attribution");
    for (int i = 0; i < 3; ++i) {
        share(src, "部署", "bu'shu");
        // A spurious editor turn-start flag cannot erase a confirmed prefix.
        memory.commit(src, "确认", "项目", "xiang'mu", "xm", {}, false,
                      nullptr, true);
    }
    share(dst, "酒店", "jiu'dian");
    check(memory.complete(dst, "确认", "xm").front().word == "姓名",
          "scene conflict");
    share(dst, "编译", "bian'yi");
    check(memory.complete(dst, "确认", "xm").front().word == "项目",
          "scene agreement");
    check(memory.complete(dst, "确认").empty(), "zero input transfer");
    for (auto &opener : memory.openers(dst))
        check(opener.word != "项目" && opener.word != "姓名", "opener transfer");
    auto search = dst;
    search.role = 1;
    check(memory.complete(search, "确认", "xm").empty(), "search transfer");
    auto longText = dst;
    longText.role = 3;
    teach(longText, "姓名", "xing'ming");
    teach(longText, "项目", "xiang'mu");
    check(memory.complete(longText, "确认", "xm").front().word == "姓名",
          "long text transfer");
    check(memory.complete(dst, "填写", "xm").at(0).word == "姓名", "context");
    check(memory.setPeer(src.app, false), "remove peer");
    check(memory.complete(dst, "确认", "xm").at(0).word == "姓名", "opt out");
    check(memory.setPeer(src.app, true), "restore peer");
    Memory restored;
    roundTrip(memory, restored);
    check(restored.isPeer(src.app) && restored.isPeer(dst.app), "peer reload");
    check(restored.closestPeer(dst.app, dst.now) == src.app, "link reload");
    restored.forget("版本");
    check(restored.closestPeer(dst.app, dst.now).empty(), "forgot link");
    check(memory.closestPeer(dst.app, dst.now + 32 * 86400).empty(), "aged link");
    check(restored.complete(dst, "确认", "xm").empty(), "foreign recall");
    check(!restored.isPeer("*") && !restored.setPeer("*", true), "shared opt-in");
    memory.clearApp(src.app);
    check(!memory.isPeer(src.app), "clear peer");
    check(compare("source-cleared").at(0).word == "姓名", "retained hint");
    for (int i = 0; i < 6; ++i) teach(src, "项目", "xiang'mu");
    teach(dst, "姓名", "xing'ming");
    check(compare("local-repeat").at(0).word == "姓名", "local override");
}

void compareScenes() {
    Memory m;
    Context c{"org.chat", 2, 1800000000, 20833, {}};
    auto say = [&](const char *word, const char *py) {
        return m.commit(c, "", word, py, {}, {});
    };
    for (int i = 0; i < 3; ++i) {
        say("部署", "bu'shu");
        say("星港", "xing'gang");
        say("项目", "xiang'mu");
        say("酒店", "jiu'dian");
        say("姓名", "xing'ming");
    }
    auto preferred = [&](Memory &model, const char *word) {
        auto picks = model.complete(c, "", "xm");
        return picks.size() == 2 && picks.front().word == word &&
               (picks.front().reasons & Memory::SceneMatch) &&
               !(picks.back().reasons & Memory::SceneMatch);
    };
    check(preferred(m, "姓名"), "travel scene");
    auto id = say("代码", "dai'ma");
    check(preferred(m, "项目"), "topic switch");
    check(m.undo(id, c) && preferred(m, "姓名"), "restore scene");
    m.breakSequence();
    check(!preferred(m, "姓名"), "session reset");
    say("星港", "xing'gang");
    check(preferred(m, "项目"), "personal cue");
    say("蓝鲸", "lan'jing");
    say("星港", "xing'gang");
    say("蓝鲸", "lan'jing");
    m.breakSequence();
    say("蓝鲸", "lan'jing");
    check(!preferred(m, "项目"), "propagated learned cue");
    say("部署", "bu'shu");
    c.now += 121;
    check(!preferred(m, "项目"), "scene timeout");
    say("代码", "dai'ma");
    for (int i = 0; i < 4; ++i) say("继续", "ji'xu");
    check(!preferred(m, "项目"), "scene fade");
    say("代码", "dai'ma");
    auto search = c;
    search.role = 1;
    m.commit(search, "", "酒店", "jiu'dian", "", {});
    check(!preferred(m, "项目") && !preferred(m, "姓名"), "search reset");
    Memory copy;
    roundTrip(m, copy);
    check(!preferred(copy, "项目"), "session persisted");
    copy.commit(c, "", "星港", "xing'gang", "", {});
    check(preferred(copy, "项目"), "learned scene reload");
    check(copy.setOption("scenes", false), "scene switch");
    copy.commit(c, "", "代码", "dai'ma", "", {});
    check(!preferred(copy, "项目"), "scene disabled");
    Memory off;
    roundTrip(copy, off);
    check(!off.options().scenes, "scene option reload");
    std::istringstream legacy("options 1 1 1 1");
    off.loadRecord(legacy);
    check(off.options().scenes, "legacy options");
    std::cout << "scenes switch, personal cues, undo, expiry, reload OK\n";
}

void compareContexts() {
    Memory memory;
    Context ctx{"org.target", 2, 1800000000, 20833, {}};
    ctx.previous = "执行";
    auto train = [&](std::string prev2, std::string word, const char *py, int n) {
        ctx.penultimate = prev2;
        for (int i = 0; i < n; ++i) {
            memory.breakSequence();
            check(memory.commit(ctx, prev2 + "执行", word, py, "", {}) != 0,
                  "context commit");
        }
    };
    train("线上", "回滚", "hui'gun", 2);
    train("测试", "压测", "ya'ce", 12);
    Memory restored;
    roundTrip(memory, restored);
    for (auto *model : {&memory, &restored}) {
        for (std::string prefix : {"线上", "测试", "临时"}) {
            ctx.penultimate = prefix;
            const auto picks = model->complete(ctx, prefix + "执行");
            check(!picks.empty(), "empty trigram");
            std::cout << prefix << "执行 " << picks.front().word << '\n';
            check(picks.front().word == (prefix == "线上" ? "回滚" : "压测"), "backoff");
            if (prefix == "线上")
                check(picks.front().reasons & Memory::Trigram, "trigram attribution");
        }
        ctx.penultimate = "线上";
        check(model->setOption("trigrams", false), "disable trigram");
        check(model->complete(ctx, "线上执行").at(0).word == "压测", "disabled");
        model->setOption("trigrams", true);
        Context other = ctx;
        other.app = "org.other";
        check(model->complete(other, "线上执行").empty(), "app isolation");
        other = ctx;
        other.role = 1;
        check(model->complete(other, "线上执行").empty(), "search");
        model->forget("线上");
        check(model->complete(ctx, "线上执行").at(0).word == "压测", "forgotten");
    }
    Memory m;
    const auto put = [&] {
        return m.commit(ctx, "线上执行", "回滚", "hui'gun", "", {});
    };
    put();
    check(m.complete(ctx, "线上执行").empty(), "singleton");
    const auto id = put();
    check(!m.complete(ctx, "线上执行").empty(), "confirmed");
    check(m.undo(id, ctx) && m.complete(ctx, "线上执行").empty(), "trigram undo");
    put();
    m.clearApp(ctx.app);
    check(m.complete(ctx, "线上执行").empty(), "trigram clear");
    // These two different tokenizations yield the exact same textual suffix.
    // Only the engine-supplied word boundary disambiguates them.
    Context a = ctx, b = ctx;
    a.penultimate = "研究";
    a.previous = "生命";
    b.penultimate = "研究生";
    b.previous = "命";
    for (int i = 0; i < 3; ++i) {
        m.commit(a, "研究生命", "起源", "qi'yuan", "", {});
        m.commit(b, "研究生命", "题", "ti", "", {});
    }
    check(m.complete(a, "研究生命").at(0).word == "起源", "word boundary A");
    check(m.complete(b, "研究生命").at(0).word == "题", "word boundary B");
}

void compareFeedback() {
    Memory m;
    Context ctx{"org.target", 2, 1800000000, 20833, {}};
    Memory::Exposure shown;
    shown.context = ctx;
    shown.generation = m.generation();
    shown.baseline = {"姓名", "项目"};
    shown.displayed = {"项目", "姓名"};
    auto dashboard = [&] {
        std::ostringstream out;
        m.writeDashboard(out, ctx);
        return out.str();
    };
    m.commit(ctx, "", "项目", "", "", shown);
    check(dashboard().find("\"improved\":1") != std::string::npos, "improved");
    const auto id = m.commit(ctx, "", "姓名", "", "", shown);
    check(dashboard().find("\"worsened\":1") != std::string::npos, "worsened");
    check(m.undo(id, ctx) && dashboard().find("\"worsened\":0") != std::string::npos,
          "metrics undo");
}

void compareOrders() {
    Memory memory;
    Context c{"org.long", 2, 1800000000, 20833, {}};
    check(!memory.options().variableOrder, "long context requires opt-in");
    check(memory.setOption("variableOrder", true), "order switch");
    // The engine can retain only the last two words. Earlier observations
    // must come from the current uninterrupted sequence of commits.
    auto prefix = [&](Memory &model, const char *first, int length = 5) {
        model.breakSequence();
        c.previous.clear();
        c.penultimate.clear();
        const char *words[]{first, "下午", "我们", "一起", "去"};
        for (int i = 5 - length; i < 5; ++i) {
            auto before = c.penultimate + c.previous;
            check(model.commit(c, before, words[i], i == 4 ? "qu" : "ci'yu",
                               "", {}) != 0, "prefix commit");
            c.penultimate = c.previous;
            c.previous = words[i];
        }
    };
    auto train = [&](const char *first, const char *last) {
        prefix(memory, first);
        return memory.commit(c, "一起去", last, "ci'yu", "", {});
    };
    auto top = [&](Memory &model) {
        auto picks = model.complete(c, "一起去");
        check(!picks.empty(), "missing order candidates");
        return picks.front();
    };
    for (int i = 0; i < 3; ++i) {
        train("周一", "开会");
        train("周末", "爬山");
    }
    for (auto first : {"周一", "周末"}) {
        prefix(memory, first);
        auto best = top(memory);
        check(best.order == 6 && best.reasons & Memory::VariableOrder,
              "six-gram attribution");
        check(best.word == (std::string_view(first) == "周一" ? "开会" : "爬山"),
              "ambiguous suffix");
        std::cout << first << " -> " << best.word << " order=" << best.order << '\n';
    }
    for (int n = 1; n <= 4; ++n) {
        prefix(memory, "周一", n);
        const auto before = c.penultimate + c.previous;
        auto picks = memory.complete(c, before);
        check(!picks.empty() && picks.front().order == n + 1, "order backoff");
    }
    prefix(memory, "周三");
    check(top(memory).order == 5, "unseen context");
    train("周三", "开会");
    auto id = train("周三", "开会");
    check(memory.undo(id, c) && top(memory).order == 5, "order undo");
    prefix(memory, "周一");
    c.now += 46;
    check(!top(memory).order, "stale context");
    prefix(memory, "周一");
    auto other = c;
    other.app = "org.other";
    check(memory.complete(other, "一起去").empty(), "order app leak");
    auto search = c;
    search.role = 1;
    memory.commit(search, "一起去", "开会", "kai'hui", "", {});
    check(!top(memory).order, "search context leak");
    Memory restored;
    roundTrip(memory, restored);
    check(restored.options().variableOrder, "order option reload");
    prefix(restored, "周末");
    check(top(restored).order == 6 && top(restored).word == "爬山", "order reload");
    restored.forget("周末");
    prefix(restored, "周末");
    check(top(restored).order == 5, "forget long context");
    restored.mergeApp(c.app, other.app);
    c.app = other.app;
    prefix(restored, "周一");
    check(top(restored).order == 6, "order merge");
    restored.setOption("variableOrder", false);
    prefix(restored, "周一");
    check(!top(restored).order, "order disabled");
    restored.clearApp(c.app);
    std::ostringstream stream;
    restored.save(stream);
    check(stream.str().find("H4\tng ") == std::string::npos, "order clear");
}

void compareTopics() {
    Twin twin;
    // Equal-strength direct edges, no embedding contribution or saturation.
    Twin::Context c{"org.topic", 2, uint64_t(std::time(nullptr)), 0, 2, false};
    for (auto word : {"星港", "编译", "回滚"}) {
        std::stringstream record;
        record << "sem " << word << " 2 8 " << c.now;
        for (int k = 0; k < 24; ++k) record << " 0";
        twin.loadRecord(record);
    }
    for (auto edge : {"cooc 星港 回滚 3", "cooc 编译 回滚 3"}) {
        std::istringstream record(edge);
        twin.loadRecord(record);
    }
    const std::string_view one[]{"星港"};
    const std::string_view two[]{"编译", "星港"};
    twin.onContextPulse(c, "", false, one);
    const float single = twin.scoreTopicWord("回滚");
    check(single > 0.f, "missing direct support");
    twin.onContextPulse(c, "", false, one);
    check(twin.scoreTopicWord("回滚") == single, "duplicate support");
    twin.onContextPulse(c, "", false, two);
    const float both = twin.scoreTopicWord("回滚");
    check(both > single && both - single <= .08f, "corroborating topic");
    twin.resetTopicContext();
    check(twin.scoreTopicWord("回滚") == 0.f, "topic reset");
    twin.onContextPulse(c, "", false, two);
    c.role = 1;
    twin.onContextPulse(c, "", false);
    check(twin.scoreTopicWord("回滚") == 0.f, "topic role leak");
    c.role = 2;
    twin.onContextPulse(c, "", false, two);
    c.now += 121;
    twin.onContextPulse(c, "", false);
    check(twin.scoreTopicWord("回滚") == 0.f, "stale topic");
    std::cout << "topic single=" << single << " combined=" << both << '\n';
}

} // namespace

int main() {
    compareOrders();
    compareTopics();
    compareScenes();
    compareHabits();
    compareContexts();
    compareFeedback();
    const int failures = auditIsolation();
    std::cout << "isolation violations=" << failures << '\n';
    return failures ? 1 : 0;
}
