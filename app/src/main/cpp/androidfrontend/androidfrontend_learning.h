/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
#ifndef FCITX5_ANDROID_ANDROIDFRONTEND_LEARNING_H
#define FCITX5_ANDROID_ANDROIDFRONTEND_LEARNING_H

#include <fcitx/addoninstance.h>
#include <fcitx/candidatelist.h>
#include <fcitx/inputcontext.h>
#include <fcitx/instance.h>

#include <functional>
#include <memory>
#include <string>
#include <vector>

#ifdef MIO_ENABLE_SMART_LEARNING

struct RerankCandidateRequest {
    std::string context;
    std::vector<std::string> texts;
    std::vector<float> baseScores;
    std::vector<float> personalScores;
    std::vector<int> spanLengths;
    std::vector<int> flags;
    bool hasMeta = false;
    std::string activeApp;
    int inputRole = 0;
    float exactProtectMargin = 1.45f;
    bool isPredict = false;
};

struct RerankCandidateResponse {
    std::vector<int> order;
    bool changed = false;
    bool changedTop = false;
};

typedef std::function<RerankCandidateResponse(const RerankCandidateRequest &)> CandidateRerankCallback;
typedef std::function<void(bool, bool, const std::vector<std::string> &)> LearningSyncCallback;

namespace fcitx {

struct LearningICState {
    std::weak_ptr<CandidateList> lastRerankedList_;
    int lastRerankedTotal_ = -1;
    std::string lastRerankedPreedit_;
    std::string lastRerankedFirstText_;

    void reset() {
        lastRerankedList_.reset();
        lastRerankedTotal_ = -1;
        lastRerankedPreedit_.clear();
        lastRerankedFirstText_.clear();
    }
};

class AndroidFrontendLearning {
public:
    explicit AndroidFrontendLearning(Instance *instance) : instance_(instance) {}

    void setActiveAppPackage(const std::string &pkgName);
    void onInputMethodActivated();
    void maybeRerankCandidates(InputContext *ic, LearningICState &state);
    void flushLearningSyncEvents();
    void setSurroundingText(InputContext *ic, const std::string &text, int cursor, int anchor);
    void setCandidateRerankCallback(const CandidateRerankCallback &callback);
    void setLearningSyncCallback(const LearningSyncCallback &callback);

private:
    Instance *instance_;
    std::string lastActiveAppPkg_;
    CandidateRerankCallback candidateRerankCallback_ = nullptr;
    LearningSyncCallback learningSyncCallback_ = nullptr;
};

} // namespace fcitx

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, setSurroundingText,
                             void(const std::string &, int, int))
FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, setCandidateRerankCallback,
                             void(const CandidateRerankCallback &))
FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, setLearningSyncCallback,
                             void(const LearningSyncCallback &))
FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, flushLearningSyncEvents,
                             void())

#else // !MIO_ENABLE_SMART_LEARNING

namespace fcitx {

struct LearningICState {
    void reset() {}
};

class AndroidFrontendLearning {
public:
    explicit AndroidFrontendLearning(Instance *) {}
    void setActiveAppPackage(const std::string &) {}
    void onInputMethodActivated() {}
    void maybeRerankCandidates(InputContext *, LearningICState &) {}
    void flushLearningSyncEvents() {}
    void setSurroundingText(InputContext *, const std::string &, int, int) {}
};

} // namespace fcitx

#endif // MIO_ENABLE_SMART_LEARNING

#endif // FCITX5_ANDROID_ANDROIDFRONTEND_LEARNING_H
