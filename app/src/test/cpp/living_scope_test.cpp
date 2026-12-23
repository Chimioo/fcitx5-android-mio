// SPDX-License-Identifier: LGPL-2.1-or-later
// Exercise the IME's real profile routing, not hand-built Living contexts.
#undef NDEBUG
#include <algorithm>
#include <cassert>
#include <sstream>
#include <libime/pinyin/pinyinpersonalprofile.h>
#include "pinyin_learning_internal.h"

using namespace libime;

int main() {
    PinyinPersonalProfile p;
    // Legacy AP record without the 14th column defaults to isolated when
    // isolated==1, matching privacy-first per-app Living isolation.
    std::istringstream old("LIBIME_PERSONAL_V8\n"
        "AP\tchat.a\t10\t0.75\t0\t1\t\t10\t1000\t0\t1\t0\t2\n");
    assert(p.load(old));
    p.setActiveApp("chat.a");
    p.setActiveInputRole(InputRole::ShortMessage);
    assert(p.habitContext().app == "chat.a" && p.livingContext().app == "chat.a");
    auto &m = p.living();
    assert(m.loadModelSync("app/src/learning/assets/usr/share/libime/mio_living.bin"));
    {
        using namespace fcitx::learning_internal;
        std::vector<std::string> clause;
        seedLivingClause(clause, {{"这", ""}, {"电脑", ""}, {"", ""}});
        for (std::string w : {"我", "最", "想", "了解", "的"}) {
            seedLivingClause(clause, {{"错误", ""}});
            assert(m.observeCommit(p.livingContext(), clause, w, {}, true));
            clause.push_back(w);
            trimLivingClause(clause);
        }
        assert(clause.size() == 7 && clause[1] == "电脑");
        const auto shortView = std::span<const std::string>(clause).last(3);
        const auto actual = m.predictNext(p.livingContext(), shortView, {}, 3);
        const auto full = m.predictNext(p.livingContext(), clause, {}, 3);
        assert(!actual.empty() && actual.size() == full.size());
        for (size_t i = 0; i < full.size(); ++i) {
            assert(actual[i].word == full[i].word && actual[i].prob == full[i].prob);
        }
        clause.insert(clause.begin(), 25, "旧");
        trimLivingClause(clause);
        assert(clause.size() == 24 && clause.back() == "的");
        m.clearUserState();
    }
    const std::vector<std::string> prefix{"下班", "就", "去"};
    auto predicts = [&](std::string_view word) {
        const auto rows = m.predictNext(p.livingContext(), prefix, {}, 3);
        return std::ranges::any_of(rows, [&](const auto &r) { return r.word == word; });
    };
    auto teach = [&](std::string_view word, std::string_view py) {
        for (int i = 0; i < 6; ++i) {
            assert(m.observeCommit(p.livingContext(), prefix, word, py));
            m.finishClause(p.livingContext());
        }
    };
    // Default per-app isolation: chat.a's Living words do NOT leak into chat.b.
    teach("私人窝", "si'ren'wo");
    assert(predicts("私人窝"));
    p.setActiveApp("chat.b");
    assert(p.livingContext().app == "chat.b");
    assert(!m.undoLastCommit(p.livingContext()));
    assert(!predicts("私人窝"));

    // Opting both apps into the shared "*" pool enables cross-app recall.
    p.recordCommitStats("chat.b", "测试", 0);
    assert(p.setPredictionIsolated("chat.a", false));
    assert(p.setPredictionIsolated("chat.b", false));
    p.setActiveApp("chat.a");
    assert(p.livingContext().app == "*");
    teach("星洛湾", "xing'luo'wan");
    p.setActiveApp("chat.b");
    assert(!m.undoLastCommit(p.livingContext()));
    assert(predicts("星洛湾"));
    assert(p.setPredictionIsolated("chat.b", true));
    assert(!predicts("星洛湾"));
    teach("云岚港", "yun'lan'gang");
    assert(predicts("云岚港"));
    assert(p.setPredictionIsolated("chat.b", false));
    assert(predicts("星洛湾") && !predicts("云岚港"));
    p.setLivingPeer(1);
    assert(p.livingContext().app == "chat.b" && !predicts("星洛湾"));
    p.setActiveApp("chat.a");
    assert(p.livingContext().peer == 0 && predicts("星洛湾"));
    p.setActiveInputRole(InputRole::SearchQuery);
    assert(!predicts("星洛湾"));
    assert(!m.observeCommit(p.livingContext(), prefix, "搜索", "sou'suo"));
    p.setAppIsolated("chat.b", true);
    std::stringstream settings, memory;
    p.save(settings);
    assert(m.saveUserState(memory));
    assert(p.load(settings));
    assert(m.loadUserState(memory));
    p.setActiveInputRole(InputRole::ShortMessage);
    p.setActiveApp("chat.b");
    assert(p.livingContext().app == "chat.b" && predicts("云岚港"));
    assert(p.exportDashboardJson().find("\"predictionIsolated\":true") != std::string::npos);
    assert(p.clearAppProfile("chat.b") && !predicts("云岚港"));
    p.setActiveApp("chat.a");
    assert(predicts("星洛湾"));
}
