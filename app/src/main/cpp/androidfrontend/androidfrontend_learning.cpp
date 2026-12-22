/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
#include "androidfrontend_learning.h"

#include <fcitx/addonmanager.h>
#include <fcitx/candidatelist.h>
#include <fcitx/inputpanel.h>
#include <fcitx-utils/utf8.h>

#include <algorithm>
#include <numeric>
#include <stdexcept>
#include <tuple>

FCITX_ADDON_DECLARE_FUNCTION(PinyinEngine, setActiveAppPackage,
                             void(const std::string &));
FCITX_ADDON_DECLARE_FUNCTION(
    PinyinEngine, queryRerankMeta,
    std::tuple<bool, std::string, std::vector<float>, std::vector<float>,
               std::vector<int>, std::vector<int>, std::vector<int>,
               std::string, int, float, bool>(fcitx::InputContext *, int));
FCITX_ADDON_DECLARE_FUNCTION(PinyinEngine, applyDisplayRerankSnapshot,
                             void(fcitx::InputContext *,
                                  const std::vector<int> &,
                                  const std::string &, int, bool));
FCITX_ADDON_DECLARE_FUNCTION(
    PinyinEngine, consumeLearningSyncEvents,
    std::tuple<bool, bool, std::vector<std::string>>());

namespace fcitx {

void AndroidFrontendLearning::setActiveAppPackage(const std::string &pkgName) {
    lastActiveAppPkg_ = pkgName;
    if (auto *pinyin = instance_->addonManager().addon("pinyin", false)) {
        pinyin->call<IPinyinEngine::setActiveAppPackage>(pkgName);
    }
}

void AndroidFrontendLearning::onInputMethodActivated() {
    if (!lastActiveAppPkg_.empty()) {
        if (auto *pinyin = instance_->addonManager().addon("pinyin", false)) {
            pinyin->call<IPinyinEngine::setActiveAppPackage>(lastActiveAppPkg_);
        }
    }
}

void AndroidFrontendLearning::setSurroundingText(InputContext *ic,
                                                 const std::string &text,
                                                 int cursor, int anchor) {
    if (!ic) return;
    auto &surr = ic->surroundingText();
    surr.setText(text, static_cast<unsigned int>(std::max(0, cursor)),
                 static_cast<unsigned int>(std::max(0, anchor)));
    ic->updateSurroundingText();
}

void AndroidFrontendLearning::setCandidateRerankCallback(
        const CandidateRerankCallback &callback) {
    candidateRerankCallback_ = callback;
}

void AndroidFrontendLearning::setLearningSyncCallback(
        const LearningSyncCallback &callback) {
    learningSyncCallback_ = callback;
}

void AndroidFrontendLearning::flushLearningSyncEvents() {
    if (!learningSyncCallback_) return;
    auto *pinyin = instance_->addonManager().addon("pinyin", false);
    if (!pinyin) return;
    auto ev = pinyin->call<IPinyinEngine::consumeLearningSyncEvents>();
    const bool reverted = std::get<0>(ev);
    const bool cleared = std::get<1>(ev);
    const auto &forgotten = std::get<2>(ev);
    if (reverted || cleared || !forgotten.empty()) {
        learningSyncCallback_(reverted, cleared, forgotten);
    }
}

void AndroidFrontendLearning::maybeRerankCandidates(InputContext *ic,
                                                    LearningICState &state) {
    if (!ic || !candidateRerankCallback_) return;
    if (ic->capabilityFlags().testAny(CapabilityFlag::PasswordOrSensitive)) return;
    const auto &ip = ic->inputPanel();
    const bool isComposing = !ip.preedit().empty() || !ip.clientPreedit().empty();
    if (!isComposing) return;

    auto filterString = [&](const Text &orig) {
        return instance_->outputFilter(ic, orig).toString();
    };

    std::string surrText;
    if (ic->surroundingText().isValid()) {
        const auto &st = ic->surroundingText();
        surrText = st.text();
        const unsigned int beforeCp = std::min(st.cursor(), st.anchor());
        const size_t byteEnd = fcitx::utf8::ncharByteLength(surrText.begin(), beforeCp);
        if (byteEnd < surrText.size()) {
            surrText.resize(byteEnd);
        }
    }
    const auto &list = ip.candidateList();
    if (!list) {
        state.lastRerankedList_.reset();
        state.lastRerankedTotal_ = -1;
        return;
    }
    auto *modifiable = list->toModifiable();
    auto *bulk = list->toBulk();
    if (!modifiable || !bulk) return;
    if (auto *common = dynamic_cast<CommonCandidateList *>(list.get())) {
        if (static_cast<int>(common->originSize()) != bulk->totalSize()) {
            return;
        }
    }
    const int total = bulk->totalSize();
    const int limit = total < 0 ? 24 : std::min(total, 24);
    if (limit < 1) return;
    const std::string curPreedit = ip.preedit().toString();
    std::string firstText;
    try {
        firstText = filterString(bulk->candidateFromAll(0).text());
    } catch (const std::invalid_argument &) {
        return;
    }
    if (auto prev = state.lastRerankedList_.lock();
        prev && prev.get() == list.get() &&
        state.lastRerankedTotal_ == total &&
        state.lastRerankedPreedit_ == curPreedit &&
        state.lastRerankedFirstText_ == firstText) {
        return;
    }
    std::vector<std::string> texts;
    texts.reserve(limit);
    texts.emplace_back(firstText);
    for (int i = 1; i < limit; i++) {
        try {
            texts.emplace_back(filterString(bulk->candidateFromAll(i).text()));
        } catch (const std::invalid_argument &) {
            break;
        }
    }
    const int n = static_cast<int>(texts.size());

    RerankCandidateRequest req;
    req.texts = std::move(texts);
    req.isPredict = false;

    std::string selectedPrefix;
    std::vector<int> candidateIndices;
    auto *pinyin = instance_->addonManager().addon("pinyin", false);
    if (pinyin) {
        auto meta = pinyin->call<IPinyinEngine::queryRerankMeta>(ic, n);
        if (std::get<0>(meta) && static_cast<int>(std::get<5>(meta).size()) == n) {
            req.hasMeta = true;
            selectedPrefix = std::move(std::get<1>(meta));
            req.baseScores = std::move(std::get<2>(meta));
            req.personalScores = std::move(std::get<3>(meta));
            req.spanLengths = std::move(std::get<4>(meta));
            req.flags = std::move(std::get<5>(meta));
            candidateIndices = std::move(std::get<6>(meta));
            req.activeApp = std::move(std::get<7>(meta));
            req.inputRole = std::get<8>(meta);
            req.exactProtectMargin = std::get<9>(meta);
            req.isPredict = std::get<10>(meta);
        }
    }

    if (!selectedPrefix.empty()) {
        if (req.isPredict && !surrText.empty()) {
            size_t overlap = 0;
            const size_t maxOverlap = std::min(surrText.size(), selectedPrefix.size());
            for (size_t len = maxOverlap; len > 0; --len) {
                const size_t surrStart = surrText.size() - len;
                if ((static_cast<unsigned char>(surrText[surrStart]) & 0xC0) == 0x80) {
                    continue;
                }
                if (surrText.compare(surrStart, len, selectedPrefix, 0, len) == 0) {
                    overlap = len;
                    break;
                }
            }
            req.context = surrText + selectedPrefix.substr(overlap);
        } else {
            req.context = surrText + selectedPrefix;
        }
    } else {
        req.context = surrText;
    }
    constexpr size_t kMaxRerankContextBytes = 512;
    if (req.context.size() > kMaxRerankContextBytes) {
        size_t start = req.context.size() - kMaxRerankContextBytes;
        while (start < req.context.size() &&
               (static_cast<unsigned char>(req.context[start]) & 0xC0) == 0x80) {
            ++start;
        }
        req.context = req.context.substr(start);
    }

    auto resp = candidateRerankCallback_(req);
    const bool rerankSkipped = resp.order.empty();
    if (rerankSkipped && req.hasMeta) {
        resp.order.resize(n);
        std::iota(resp.order.begin(), resp.order.end(), 0);
    }
    if (static_cast<int>(resp.order.size()) != n) return;

    std::vector<bool> seen(n, false);
    for (int i = 0; i < n; ++i) {
        const int orig = resp.order[i];
        if (orig < 0 || orig >= n || seen[orig]) return;
        seen[orig] = true;
    }

    if (!rerankSkipped) {
        state.lastRerankedList_ = list;
        state.lastRerankedTotal_ = total;
        state.lastRerankedPreedit_ = curPreedit;
        state.lastRerankedFirstText_ = req.texts[resp.order[0]];
    }

    if (resp.changed) {
        std::vector<int> pos(n);
        for (int i = 0; i < n; i++) pos[i] = i;
        for (int target = 0; target < n; target++) {
            const int orig = resp.order[target];
            int cur = -1;
            for (int k = target; k < n; k++) {
                if (pos[k] == orig) {
                    cur = k;
                    break;
                }
            }
            if (cur > target) {
                modifiable->move(cur, target);
                for (int k = cur; k > target; k--) {
                    pos[k] = pos[k - 1];
                }
                pos[target] = orig;
            }
        }
    }

    if (pinyin && req.hasMeta && !req.isPredict &&
        static_cast<int>(candidateIndices.size()) == n) {
        std::vector<int> displayToCandIdx(n, -1);
        for (int disp = 0; disp < n; ++disp) {
            displayToCandIdx[disp] = candidateIndices[resp.order[disp]];
        }
        const int topOrig = resp.order[0];
        const std::string topWord = req.texts[topOrig];
        const int topCandIdx = displayToCandIdx[0];
        pinyin->call<IPinyinEngine::applyDisplayRerankSnapshot>(
                ic, displayToCandIdx, topWord, topCandIdx, resp.changedTop);
    }
}

} // namespace fcitx
