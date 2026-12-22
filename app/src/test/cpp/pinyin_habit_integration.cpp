// SPDX-License-Identifier: LGPL-2.1-or-later
// Standalone NDK test. Run with the APK's plugins and dictionaries in a fresh
// temporary data directory. No Android service, installed app or ONNX required.
#include <algorithm>
#include <cstdlib>
#include <filesystem>
#include <iostream>
#include <string>
#include <vector>
#include <fcitx/addoninstance.h>
#include <fcitx/addonmanager.h>
#include <fcitx/inputmethodmanager.h>
#include <fcitx/instance.h>
#include "androidaddonloader/androidaddonloader.h"
#include "androidfrontend/androidfrontend_public.h"

FCITX_ADDON_DECLARE_FUNCTION(PinyinEngine, setInputRole, void(int));
FCITX_ADDON_DECLARE_FUNCTION(PinyinEngine, getLearningDashboardJson, std::string());
FCITX_ADDON_DECLARE_FUNCTION(PinyinEngine, notifyCommittedDeleted, void(int));
FCITX_ADDON_DECLARE_FUNCTION(PinyinEngine, manageLearningAction,
                             bool(const std::string &, const std::string &, const std::string &,
                                  float));

using namespace fcitx;
#define CHECK(c)                                                                                   \
    do {                                                                                           \
        if (!(c)) {                                                                                \
            std::cerr << __LINE__ << ": " #c "\n";                                                 \
            return 1;                                                                              \
        }                                                                                          \
    } while (false)

int main() {
    // Never reuse an existing user's profile when run from a developer shell.
    auto root = (std::filesystem::current_path() / "test-profile.XXXXXX").string();
    CHECK(mkdtemp(root.data()));
    for (const auto *name : {"HOME", "FCITX_CONFIG_HOME", "FCITX_DATA_HOME", "XDG_CONFIG_HOME",
                             "XDG_DATA_HOME", "XDG_CACHE_HOME", "XDG_RUNTIME_DIR"}) {
        CHECK(setenv(name, root.c_str(), 1) == 0);
    }
    char program[] = "pinyin-habit-test";
    char disable[] = "--disable=all";
    char enable[] = "--enable=androidfrontend,androidkeyboard,pinyin,punctuation";
    char *argv[] = {program, disable, enable, nullptr};
    std::string committed;
    Instance instance(3, argv);
    auto &manager = instance.addonManager();
    manager.registerLoader(std::make_unique<AndroidSharedLibraryLoader>());
    instance.initialize();
    auto *engine = manager.addon("pinyin", true);
    auto *frontend = manager.addon("androidfrontend");
    CHECK(engine && frontend);
    auto group = instance.inputMethodManager().currentGroup();
    group.inputMethodList().clear();
    group.inputMethodList().emplace_back("keyboard-us");
    group.inputMethodList().emplace_back("pinyin");
    group.setDefaultInputMethod("pinyin");
    instance.inputMethodManager().setGroup(std::move(group));
    frontend->call<IAndroidFrontend::setCommitStringCallback>(
        [&](const std::string &word, int) { committed = word; });

    auto open = [&](int uid, const std::string &app) {
        frontend->call<IAndroidFrontend::focusInputContext>(false);
        frontend->call<IAndroidFrontend::activateInputContext>(uid, app);
        frontend->call<IAndroidFrontend::focusInputContext>(true);
        auto *ic = frontend->call<IAndroidFrontend::activeInputContext>();
        instance.setCurrentInputMethod(ic, "pinyin", true);
        engine->call<IPinyinEngine::setInputRole>(2);
    };
    auto manage = [&](const std::string &action, const std::string &a = "",
                      const std::string &b = "") {
        return engine->call<IPinyinEngine::manageLearningAction>(action, a, b, 0.f);
    };
    auto stats = [&] {
        auto json = engine->call<IPinyinEngine::getLearningDashboardJson>();
        auto pos = json.find("\"habits\":");
        return pos == json.npos ? std::string{}
                                : json.substr(pos, json.find(",\"stats\":", pos) - pos);
    };
    auto reset = [&] { frontend->call<IAndroidFrontend::resetInputContext>(); };
    int timestamp = 0;
    auto type = [&](const std::string &input) {
        for (char ch : input) {
            Key key(std::string(1, ch));
            frontend->call<IAndroidFrontend::keyEvent>(key, false, timestamp += 90);
            frontend->call<IAndroidFrontend::keyEvent>(key, true, timestamp += 35);
        }
    };
    auto rank = [&](const std::string &word) {
        auto list = frontend->call<IAndroidFrontend::getCandidates>(0, 60);
        auto it = std::ranges::find(list, word, &CandidateEntity::text);
        std::cerr << "Looking for " << word << " among ";
        for (size_t i = 0; i < std::min<size_t>(6, list.size()); ++i)
            std::cerr << list[i].text << ' ';
        std::cerr << "\n";
        return it == list.end() ? -1 : static_cast<int>(it - list.begin());
    };
    auto select = [&](std::string raw, std::string word) {
        type(raw);
        int r = rank(word);
        committed.clear();
        return r >= 0 && frontend->call<IAndroidFrontend::selectCandidate>(r) && committed == word;
    };

    open(11, "org.example.conversation");
    CHECK(manage("set_habit_option", "enabled", "1"));
    CHECK(manage("set_habit_option", "phrases", "1"));
    for (int i = 0; i < 4; ++i) {
        reset();
        CHECK(select("wo", "我"));
        CHECK(select("dengyixia", "等一下"));
        CHECK(select("jiu", "就"));
        CHECK(select("guoqule", "过去了"));
    }
    auto trainingStats = stats();
    std::cerr << trainingStats << "\n";
    CHECK(trainingStats.find("\"trials\":12,") != std::string::npos);
    CHECK(trainingStats.find("\"manual\":0,") == std::string::npos);
    CHECK(trainingStats.find("\"shortcutHits\":0,") != std::string::npos);
    reset();
    CHECK(select("wo", "我"));
    CHECK(select("dengyixia", "等一下"));
    int predicted = rank("就过去了");
    CHECK(predicted >= 0 && predicted < 3);
    CHECK(select("", "就过去了"));
    CHECK(stats().find("\"picked\":1") != std::string::npos);
    engine->call<IPinyinEngine::notifyCommittedDeleted>(4);
    CHECK(stats().find("\"picked\":0") != std::string::npos);
    CHECK(stats().find("\"undos\":1") != std::string::npos);
    reset();
    type("wd");
    int shortcut = rank("我等一下就过去了");
    CHECK(shortcut >= 0 && shortcut < 3);
    CHECK(select("", "我等一下就过去了"));
    reset();
    open(12, "org.example.other");
    type("wd");
    CHECK(rank("我等一下就过去了") < 0);
    reset();
    open(11, "org.example.conversation");
    type("wd");
    CHECK(rank("我等一下就过去了") > 0);
    frontend->call<IAndroidFrontend::setCapabilityFlags>(
        static_cast<uint64_t>(CapabilityFlag::Sensitive));
    CHECK(frontend->call<IAndroidFrontend::getCandidates>(0, 3).empty());
    auto before = stats();
    type("wd");
    CHECK(rank("我等一下就过去了") < 0);
    reset();
    CHECK(select("jintian", "今天"));
    CHECK(stats() == before);
    frontend->call<IAndroidFrontend::setCapabilityFlags>(0);
    reset();
    CHECK(manage("forget_habit", "我等一下就过去了"));
    type("wd");
    CHECK(rank("我等一下就过去了") < 0);
    CHECK(manage("clear_habits"));
    CHECK(stats().find("\"entries\":0") != std::string::npos);
    struct Choice {
        std::string before, word, raw, full;
    };
    const std::vector<Choice> choices{
        {"新建", "项目", "xinjian", "xiangmu"},
        {"去", "厦门", "qu", "xiamen"},
        {"手机", "小米", "shouji", "xiaomi"},
    };
    for (int round = 0; round < 4; ++round) {
        for (const auto &c : choices) {
            reset();
            CHECK(select(c.raw, c.before));
            CHECK(select(c.full, c.word));
        }
    }
    for (const auto &c : choices) {
        reset();
        CHECK(select(c.raw, c.before));
        type("xm");
        CHECK(rank(c.word) == 0);
    }
    for (std::string mixed : {"xmu", "xiangm"}) {
        reset();
        CHECK(select("xinjian", "新建"));
        type(mixed);
        CHECK(rank("项目") == 0);
    }
    // A natural one-syllable input must retain its first candidate.
    for (int i = 0; i < 5; ++i) {
        reset();
        CHECK(select("aini", "爱你"));
    }
    reset();
    type("an");
    CHECK(rank("爱你") != 0);
    reset();
    CHECK(manage("set_habit_option", "enabled", "0"));
    auto paused = stats();
    CHECK(select("xinjian", "新建"));
    CHECK(select("xiangmu", "项目"));
    CHECK(stats() == paused);
    std::cerr << "Android frontend integration passed\n";
    return 0;
}
