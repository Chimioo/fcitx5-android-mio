// SPDX-License-Identifier: LGPL-2.1-or-later
// Synthetic, deterministic host replay. Do not open real profiles.
#include <libime/pinyin/pinyinusertwin.h>
#include <algorithm>
#include <array>
#include <chrono>
#include <fstream>
#include <iostream>
#include <sstream>
#include <stdexcept>
#include <vector>

using Twin = libime::PinyinUserTwin;
using Clock = std::chrono::steady_clock;
using Times = std::vector<double>;
namespace {
void require(bool value, const char *message) {
    if (!value) throw std::runtime_error(message);
}
std::string term(int i) {
    const unsigned cp = 0x5200 + i;
    std::string w = "星";
    w += char(0xe0 | (cp >> 12));
    w += char(0x80 | ((cp >> 6) & 63));
    w += char(0x80 | (cp & 63));
    return w;
}
void timing(Times &samples, const char *label) {
    std::sort(samples.begin(), samples.end());
    std::cout << " " << label << "_us=" << samples[samples.size()/2]
              << "/" << samples[samples.size()*95/100];
}
void measure() {
    Twin model;
    Twin::CommitObservation e;
    e.ctx = {"org.temp", 2, 1800000000, 0, 2, true};
    e.selfInfo = 12;
    std::array<std::string, 256> words;
    for (int i = 0; i < 256; ++i) words[i] = term(i);
    Times train, cold, warm;
    for (auto *t : {&train, &cold, &warm}) t->reserve(3000);
    double checksum = 0;
    for (int i = 0; i < 4096; ++i) {
        e.word = words[i % 256];
        ++e.ctx.now;
        auto score = [&] {
            float total = 0;
            for (int j = 1; j <= 6; ++j)
                total += model.scoreTopicWord(words[(i+j) % 256]);
            return total;
        };
        auto a = Clock::now();
        model.observeCommit(e);
        auto b = Clock::now();
        checksum += score();
        auto c = Clock::now();
        checksum += score();
        auto d = Clock::now();
        if (i >= 1096) {
            using Us = std::chrono::duration<double, std::micro>;
            train.push_back(Us(b-a).count());
            cold.push_back(Us(c-b).count());
            warm.push_back(Us(d-c).count());
        }
    }
    require(checksum > 0 && model.semanticVocabSize() == 256, "empty benchmark");
    timing(train, "commit");
    timing(cold, "refresh6");
    timing(warm, "cached6");
}

// 32 topics. Each of six cues shares a bridge with its held-out target.
// Cue and target are never trained together. A distractor topic is also
// present at test time. Ties do not count as wins.
constexpr int topics = 32;
Twin::Context context{"org.synthetic", 2, 1800000000, 0, 2, true};

void train(Twin &model) {
    Twin::CommitObservation e;
    e.ctx = context;
    e.selfInfo = 12;
    for (int pass = 0; pass < 3; ++pass) {
        for (int j = 1; j < 8; ++j) {
            for (int t = 0; t < topics; ++t) {
                model.resetTopicContext();
                for (int index : {8*t, 8*t+j}) {
                    auto word = term(index);
                    e.word = word;
                    ++e.ctx.now;
                    model.observeCommit(e);
                }
            }
        }
    }
    model.consolidateIdle();
}

int replay(Twin &model, bool isolated, bool noise = true) {
    auto ctx = context;
    ctx.now += 5000;
    if (!isolated) ctx.app = "org.unrelated";
    int wins = 0;
    for (int t = 0; t < topics; ++t) {
        for (int j = 1; j <= 6; ++j) {
            model.resetTopicContext();
            auto noisy = term(((t + 1) % topics)*8 + j);
            auto cue = term(t*8 + j);
            const std::string_view evidence[]{noisy, cue};
            model.onContextPulse(ctx, "", false,
                                 std::span(evidence).last(noise ? 2 : 1));
            float correct = model.scoreTopicWord(term(t*8 + 7));
            float other = 0;
            for (int u = 0; u < topics; ++u) {
                if (u != t)
                    other = std::max(other, model.scoreTopicWord(term(u*8 + 7)));
            }
            if (!isolated) require(!correct && !other, "scope leak");
            wins += correct > other;
        }
    }
    return wins;
}
void load(Twin &model, std::istream &in) {
    std::string line;
    while (std::getline(in, line)) {
        require(line.size() < 1024, "profile row exceeds TW bound");
        std::istringstream fields(line.substr(line.find('\t') + 1));
        model.loadRecord(fields);
    }
    require(model.semanticVocabSize() == 256, "lost semantic nodes");
}

void testCodec() {
    // Known old projection, plus non-zero components outside the first
    // 24 coordinates. Confirm malformed extensions use the projection.
    for (int width : {0, 24, 64, 128}) {
        Twin model;
        for (auto word : {"星港", "代码"}) {
            std::ostringstream row;
            row << "sem " << word << " 4 8 1800000000 120";
            for (int k = 1; k < 24; ++k) row << " 0";
            row << " S";
            if (width == 0) {
                row << " v128=" << std::string(255, '0') << "x";
            } else if (width != 24) {
                row << " v" << width << "=";
                for (int i = 0; i < width; ++i)
                    row << (i == 0 ? "c0" : i == width-1 ? "d8" : "78");
            }
            std::istringstream input(row.str());
            model.loadRecord(input);
        }
        auto ctx = context;
        ctx.isolated = false;
        const std::string_view words[]{"星港"};
        model.onContextPulse(ctx, "", false, words);
        require(model.scoreTopicWord("代码") > .5f, "lost vector similarity");
        std::ostringstream out;
        model.save(out);
        if (width == Twin::embeddingDimension() && width > 24)
            require(out.str().find("d8\n") != std::string::npos,
                    "lost final coordinate");
    }
}
} // namespace

int main(int argc, char **argv) {
    require(argc == 2 || argc == 3, "pass output snapshot [input snapshot]");
    testCodec();
    Twin model;
    if (argc == 3) {
        std::ifstream input(argv[2]);
        load(model, input);
    } else {
        train(model);
    }
    std::stringstream saved;
    model.save(saved);
    std::ofstream file(argv[1]);
    file << saved.str();
    require(file.good(), "cannot save test snapshot");
    Twin restored;
    load(restored, saved);
    int before = replay(model, true), after = replay(restored, true);
    require(before == after, "semantic ranking changed on reload");
    replay(restored, false);
    const int clean = replay(restored, true, false);
    require(clean > 0 && after > 0, "no semantic evidence");
    std::cout << "width=" << Twin::embeddingDimension()
              << " clean=" << clean << "/192 noisy=" << before
              << "/192 reloaded=" << after
              << " bytes=" << saved.str().size();
    if (argc == 2) measure();
    std::cout << '\n';
}
