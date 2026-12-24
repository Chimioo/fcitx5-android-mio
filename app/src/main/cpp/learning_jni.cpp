/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
#include "learning_jni.h"

#include <algorithm>
#include <fstream>
#include <mutex>
#include <string>
#include <vector>

#include <android/log.h>

#include <fcitx/addonmanager.h>
#include <fcitx/instance.h>
#include <libime/core/historybigram.h>
#include <libime/pinyin/pinyintap.h>

#include "androidfrontend/androidfrontend_learning.h"
#include "androidfrontend/androidfrontend_public.h"
#include "jni-utils.h"

FCITX_ADDON_DECLARE_FUNCTION(PinyinEngine, setNextTapHint,
                             void(const libime::PinyinTapHint &));
FCITX_ADDON_DECLARE_FUNCTION(PinyinEngine, notifyCommittedDeleted, void(int));
FCITX_ADDON_DECLARE_FUNCTION(PinyinEngine, setTouchPosture, void(int));
FCITX_ADDON_DECLARE_FUNCTION(PinyinEngine, setInputRole, void(int));
FCITX_ADDON_DECLARE_FUNCTION(PinyinEngine, setTapToRevertEnabled, void(bool));
FCITX_ADDON_DECLARE_FUNCTION(PinyinEngine, primeEphemeralEntities,
                             void(const std::vector<std::string> &, float, int));
FCITX_ADDON_DECLARE_FUNCTION(PinyinEngine, getLearningDashboardJson, std::string());
FCITX_ADDON_DECLARE_FUNCTION(PinyinEngine, manageLearningAction,
                             bool(const std::string &, const std::string &,
                                  const std::string &, float));
FCITX_ADDON_DECLARE_FUNCTION(PinyinEngine, recordEditorReplacement,
                             void(const std::string &, const std::string &,
                                  const std::string &));
FCITX_ADDON_DECLARE_FUNCTION(PinyinEngine, getZeroPrefixOpeners,
                             std::vector<std::string>(int));
FCITX_ADDON_DECLARE_FUNCTION(PinyinEngine, acceptZeroPrefixOpener,
                             void(const std::string &));
FCITX_ADDON_DECLARE_FUNCTION(PinyinEngine, savePersonalIfDirty, bool(int, int));

namespace {

struct LearningRefs {
    jclass LearningNative = nullptr;
    jmethodID RerankCandidates = nullptr;
    jmethodID OnLearningSyncEvents = nullptr;
    jclass RerankResult = nullptr;
    jfieldID RerankResultOrder = nullptr;
    jfieldID RerankResultChanged = nullptr;
    jfieldID RerankResultChangedTop = nullptr;

    void init(JNIEnv *env) {
        if (!env || LearningNative) return;
        auto findClassGlobal = [env](const char *name) -> jclass {
            jclass local = env->FindClass(name);
            if (env->ExceptionCheck()) {
                env->ExceptionDescribe();
                env->ExceptionClear();
                __android_log_print(ANDROID_LOG_ERROR, "FcitxLearningJni",
                                    "Failed to find class %s", name);
                return nullptr;
            }
            if (!local) return nullptr;
            auto global = reinterpret_cast<jclass>(env->NewGlobalRef(local));
            env->DeleteLocalRef(local);
            return global;
        };
        auto getStaticMethod = [env](jclass cls, const char *name,
                                     const char *sig) -> jmethodID {
            if (!cls) return nullptr;
            auto id = env->GetStaticMethodID(cls, name, sig);
            if (env->ExceptionCheck()) {
                env->ExceptionDescribe();
                env->ExceptionClear();
                __android_log_print(ANDROID_LOG_ERROR, "FcitxLearningJni",
                                    "Failed to find static method %s%s", name, sig);
                return nullptr;
            }
            return id;
        };
        auto getField = [env](jclass cls, const char *name,
                              const char *sig) -> jfieldID {
            if (!cls) return nullptr;
            auto id = env->GetFieldID(cls, name, sig);
            if (env->ExceptionCheck()) {
                env->ExceptionDescribe();
                env->ExceptionClear();
                __android_log_print(ANDROID_LOG_ERROR, "FcitxLearningJni",
                                    "Failed to find field %s%s", name, sig);
                return nullptr;
            }
            return id;
        };
        auto learningNative = findClassGlobal(
                "org/fcitx/fcitx5/android/learning/LearningNative");
        auto rerankResult = findClassGlobal(
                "org/fcitx/fcitx5/android/core/RerankResult");
        auto rerankCandidates = getStaticMethod(
                learningNative, "rerankCandidates",
                "(Ljava/lang/String;[Ljava/lang/String;[F[F[I[IZLjava/lang/String;IFZ)Lorg/fcitx/fcitx5/android/core/RerankResult;");
        auto onLearningSyncEvents = getStaticMethod(
                learningNative, "onLearningSyncEvents",
                "(ZZ[Ljava/lang/String;)V");
        auto rerankResultOrder = getField(rerankResult, "order", "[I");
        auto rerankResultChanged = getField(rerankResult, "changed", "Z");
        auto rerankResultChangedTop = getField(rerankResult, "changedTop", "Z");
        if (!learningNative || !rerankResult || !rerankCandidates ||
            !onLearningSyncEvents || !rerankResultOrder ||
            !rerankResultChanged || !rerankResultChangedTop) {
            __android_log_print(ANDROID_LOG_ERROR, "FcitxLearningJni",
                                "Learning JNI bridge disabled: required symbols missing");
            if (learningNative) env->DeleteGlobalRef(learningNative);
            if (rerankResult) env->DeleteGlobalRef(rerankResult);
            return;
        }
        LearningNative = learningNative;
        RerankResult = rerankResult;
        RerankCandidates = rerankCandidates;
        OnLearningSyncEvents = onLearningSyncEvents;
        RerankResultOrder = rerankResultOrder;
        RerankResultChanged = rerankResultChanged;
        RerankResultChangedTop = rerankResultChangedTop;
    }
};

struct LearningBridgeState {
    std::mutex mu;
    fcitx::Instance *instance = nullptr;
    fcitx::AddonInstance *frontend = nullptr;
    fcitx::AddonInstance *syncedPinyinAddon = nullptr;
    bool pinyinSettingsDirty = false;
    bool hasCachedTouchPosture = false;
    int cachedTouchPosture = 0;
    bool hasCachedInputRole = false;
    int cachedInputRole = 0;
    bool hasCachedTapToRevert = false;
    bool cachedTapToRevert = true;
    std::string currentAppPkg;
    bool hasPendingEphemeral = false;
    std::vector<std::string> pendingEphemeralWords;
    std::string pendingEphemeralApp;
    float pendingEphemeralBoost = 1.45f;
    int pendingEphemeralTtlSec = 240;

    void syncCachedPinyinSettingsLocked(fcitx::AddonInstance *pinyin) {
        if (!pinyin) return;
        if (syncedPinyinAddon == pinyin && !pinyinSettingsDirty && !hasPendingEphemeral) {
            return;
        }
        if (hasCachedTouchPosture) {
            pinyin->call<fcitx::IPinyinEngine::setTouchPosture>(cachedTouchPosture);
        }
        if (hasCachedInputRole) {
            pinyin->call<fcitx::IPinyinEngine::setInputRole>(cachedInputRole);
        }
        if (hasCachedTapToRevert) {
            pinyin->call<fcitx::IPinyinEngine::setTapToRevertEnabled>(cachedTapToRevert);
        }
        if (hasPendingEphemeral && !pendingEphemeralWords.empty()) {
            if (pendingEphemeralApp == currentAppPkg) {
                pinyin->call<fcitx::IPinyinEngine::primeEphemeralEntities>(
                        pendingEphemeralWords, pendingEphemeralBoost, pendingEphemeralTtlSec);
            }
            pendingEphemeralWords.clear();
            pendingEphemeralApp.clear();
            hasPendingEphemeral = false;
        }
        syncedPinyinAddon = pinyin;
        pinyinSettingsDirty = false;
    }
};

LearningRefs g_refs;
LearningBridgeState g_state;

fcitx::Instance *runtimeInstance() {
    std::lock_guard<std::mutex> lk(g_state.mu);
    return g_state.instance;
}

} // namespace

namespace mio::learning_jni {

void onJniLoad(JavaVM *jvm) {
    JNIEnv *env = nullptr;
    jvm->AttachCurrentThread(&env, nullptr);
    g_refs.init(env);
}

void onBindRuntime(fcitx::Instance *instance, fcitx::AddonInstance *frontend) {
    std::lock_guard<std::mutex> lk(g_state.mu);
    g_state.instance = instance;
    g_state.frontend = frontend;
}

void onRegisterCallbacks(fcitx::AddonInstance *androidfrontend) {
    auto candidateRerankCallback = [](const RerankCandidateRequest &req) -> RerankCandidateResponse {
        if (!g_refs.LearningNative || !g_refs.RerankCandidates) return {};
        auto env = GlobalRef->AttachEnv();
        const int size = static_cast<int>(req.texts.size());
        auto textsArray = JRef<jobjectArray>(env, env->NewObjectArray(size, GlobalRef->String, nullptr));
        for (int i = 0; i < size; ++i) {
            auto s = JRef<jstring>(env, newJStringFromStdUtf8(env, req.texts[i]));
            env->SetObjectArrayElement(textsArray, i, *s);
        }
        auto makeFloatArray = [&](const std::vector<float> &vec) {
            auto arr = JRef<jfloatArray>(env, env->NewFloatArray(size));
            if (static_cast<int>(vec.size()) == size && size > 0) {
                env->SetFloatArrayRegion(arr, 0, size, vec.data());
            } else if (size > 0) {
                std::vector<float> zeros(size, 0.0f);
                env->SetFloatArrayRegion(arr, 0, size, zeros.data());
            }
            return arr;
        };
        auto makeIntArray = [&](const std::vector<int> &vec) {
            auto arr = JRef<jintArray>(env, env->NewIntArray(size));
            if (static_cast<int>(vec.size()) == size && size > 0) {
                env->SetIntArrayRegion(arr, 0, size, vec.data());
            } else if (size > 0) {
                std::vector<int> zeros(size, 0);
                env->SetIntArrayRegion(arr, 0, size, zeros.data());
            }
            return arr;
        };
        auto baseScoresArr = makeFloatArray(req.baseScores);
        auto personalScoresArr = makeFloatArray(req.personalScores);
        auto spanLengthsArr = makeIntArray(req.spanLengths);
        auto flagsArr = makeIntArray(req.flags);
        auto ctxJStr = JRef<jstring>(env, newJStringFromStdUtf8(env, req.context));
        auto appJStr = JRef<jstring>(env, newJStringFromStdUtf8(env, req.activeApp));
        auto resObj = JRef<jobject>(env, env->CallStaticObjectMethod(
                g_refs.LearningNative, g_refs.RerankCandidates,
                *ctxJStr, *textsArray, *baseScoresArr, *personalScoresArr,
                *spanLengthsArr, *flagsArr,
                static_cast<jboolean>(req.hasMeta ? JNI_TRUE : JNI_FALSE),
                *appJStr, static_cast<jint>(req.inputRole),
                static_cast<jfloat>(req.exactProtectMargin),
                static_cast<jboolean>(req.isPredict ? JNI_TRUE : JNI_FALSE)));
        if (!resObj) return {};

        RerankCandidateResponse out;
        auto orderArr = JRef<jintArray>(env, env->GetObjectField(resObj, g_refs.RerankResultOrder));
        if (orderArr) {
            const jsize len = env->GetArrayLength(orderArr);
            out.order.resize(len);
            if (len > 0) {
                env->GetIntArrayRegion(orderArr, 0, len, out.order.data());
            }
        }
        out.changed = env->GetBooleanField(resObj, g_refs.RerankResultChanged) == JNI_TRUE;
        out.changedTop = env->GetBooleanField(resObj, g_refs.RerankResultChangedTop) == JNI_TRUE;
        return out;
    };

    auto learningSyncCallback = [](bool revertedCommit, bool clearAll,
                                   const std::vector<std::string> &forgottenWords) {
        if (!g_refs.LearningNative || !g_refs.OnLearningSyncEvents) return;
        auto env = GlobalRef->AttachEnv();
        const jsize n = static_cast<jsize>(forgottenWords.size());
        auto wordsArr = JRef<jobjectArray>(env, env->NewObjectArray(n, GlobalRef->String, nullptr));
        for (jsize i = 0; i < n; ++i) {
            env->SetObjectArrayElement(wordsArr, i, *JString(env, forgottenWords[i]));
        }
        env->CallStaticVoidMethod(
                g_refs.LearningNative, g_refs.OnLearningSyncEvents,
                static_cast<jboolean>(revertedCommit ? JNI_TRUE : JNI_FALSE),
                static_cast<jboolean>(clearAll ? JNI_TRUE : JNI_FALSE),
                *wordsArr);
    };

    androidfrontend->call<fcitx::IAndroidFrontend::setCandidateRerankCallback>(candidateRerankCallback);
    androidfrontend->call<fcitx::IAndroidFrontend::setLearningSyncCallback>(learningSyncCallback);
}

void onAppChanged(const std::string &pkgName) {
    std::lock_guard<std::mutex> lk(g_state.mu);
    if (g_state.currentAppPkg != pkgName) {
        g_state.currentAppPkg = pkgName;
        if (g_state.hasPendingEphemeral && g_state.pendingEphemeralApp != pkgName) {
            g_state.pendingEphemeralWords.clear();
            g_state.pendingEphemeralApp.clear();
            g_state.hasPendingEphemeral = false;
        }
    }
}

void onCapFlagsChanged(uint64_t flags) {
    if (fcitx::CapabilityFlags(flags).testAny(fcitx::CapabilityFlag::PasswordOrSensitive)) {
        std::lock_guard<std::mutex> lk(g_state.mu);
        g_state.pendingEphemeralWords.clear();
        g_state.pendingEphemeralApp.clear();
        g_state.hasPendingEphemeral = false;
    }
}

void onImChanged() {
    std::lock_guard<std::mutex> lk(g_state.mu);
    if (!g_state.instance) return;
    if (auto *pinyin = g_state.instance->addonManager().addon("pinyin", false)) {
        g_state.syncCachedPinyinSettingsLocked(pinyin);
    }
}

void onAddonSubConfigChanged(const std::string &addonName) {
    if (addonName != "pinyin") return;
    fcitx::AddonInstance *frontend = nullptr;
    {
        std::lock_guard<std::mutex> lk(g_state.mu);
        frontend = g_state.frontend;
    }
    if (frontend) {
        frontend->call<fcitx::IAndroidFrontend::flushLearningSyncEvents>();
    }
}

void onReset() {
    std::lock_guard<std::mutex> lk(g_state.mu);
    g_state.instance = nullptr;
    g_state.frontend = nullptr;
    g_state.syncedPinyinAddon = nullptr;
    g_state.pinyinSettingsDirty = false;
    g_state.currentAppPkg.clear();
    g_state.hasPendingEphemeral = false;
    g_state.pendingEphemeralWords.clear();
    g_state.pendingEphemeralApp.clear();
}

} // namespace mio::learning_jni

extern "C"
JNIEXPORT void JNICALL
Java_org_fcitx_fcitx5_android_learning_LearningNative_sendKeyWithTapToFcitxChar(
        JNIEnv *env, jclass, jchar c, jint state, jint code, jboolean up, jint timestamp,
        jcharArray candChars, jfloatArray candDeltas, jfloat dtMs, jboolean overlap, jfloat relDx, jfloat relDy,
        jfloat normX, jfloat normY, jboolean hasNormPos,
        jfloat dwellMs, jfloat touchSize, jfloat moveDist, jboolean hasPhysical) {
    fcitx::AddonInstance *frontend = nullptr;
    fcitx::Instance *inst = nullptr;
    {
        std::lock_guard<std::mutex> lk(g_state.mu);
        inst = g_state.instance;
        frontend = g_state.frontend;
        if (!inst || !frontend) return;
        if (up == JNI_FALSE) {
            if (auto *pinyin = inst->addonManager().addon("pinyin", false)) {
                libime::PinyinTapHint hint;
                hint.dtMs = dtMs;
                hint.overlapWithPrev = (overlap == JNI_TRUE);
                hint.relDx = relDx;
                hint.relDy = relDy;
                hint.normX = normX;
                hint.normY = normY;
                hint.hasNormPos = (hasNormPos == JNI_TRUE);
                hint.dwellMs = dwellMs;
                hint.touchSize = touchSize;
                hint.moveDist = moveDist;
                hint.hasPhysical = (hasPhysical == JNI_TRUE);
                if (candChars && candDeltas) {
                    const jsize nChars = env->GetArrayLength(candChars);
                    const jsize nDeltas = env->GetArrayLength(candDeltas);
                    const jsize count = std::min<jsize>({nChars, nDeltas, static_cast<jsize>(libime::PinyinTapHint::MaxCandidates)});
                    if (count > 0) {
                        jchar charsBuf[libime::PinyinTapHint::MaxCandidates]{};
                        jfloat deltasBuf[libime::PinyinTapHint::MaxCandidates]{};
                        env->GetCharArrayRegion(candChars, 0, count, charsBuf);
                        env->GetFloatArrayRegion(candDeltas, 0, count, deltasBuf);
                        uint8_t validCount = 0;
                        for (jsize i = 0; i < count; ++i) {
                            jchar ch = charsBuf[i];
                            if (ch >= 'A' && ch <= 'Z') {
                                ch = static_cast<jchar>(ch - 'A' + 'a');
                            }
                            if (ch >= 'a' && ch <= 'z') {
                                hint.candidates[validCount++] = libime::PinyinTapCandidate{
                                        static_cast<char>(ch), static_cast<float>(deltasBuf[i])};
                            }
                        }
                        hint.candidateCount = validCount;
                        hint.hasSpatial = (validCount > 0);
                    }
                }
                g_state.syncCachedPinyinSettingsLocked(pinyin);
                pinyin->call<fcitx::IPinyinEngine::setNextTapHint>(hint);
            }
        }
    }
    const fcitx::Key parsedKey{fcitx::Key::keySymFromUnicode(static_cast<uint32_t>(c)),
                               fcitx::KeyStates(static_cast<uint32_t>(state)),
                               code + /* evdev offset */ 8};
    frontend->call<fcitx::IAndroidFrontend::keyEvent>(parsedKey, up == JNI_TRUE, timestamp);
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fcitx_fcitx5_android_learning_LearningNative_notifyPinyinCommittedDeleted(
        JNIEnv *, jclass, jint deletedCount) {
    std::lock_guard<std::mutex> lk(g_state.mu);
    if (!g_state.instance) return;
    if (auto *pinyin = g_state.instance->addonManager().addon("pinyin", false)) {
        g_state.syncCachedPinyinSettingsLocked(pinyin);
        pinyin->call<fcitx::IPinyinEngine::notifyCommittedDeleted>(static_cast<int>(deletedCount));
    }
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fcitx_fcitx5_android_learning_LearningNative_setPinyinTouchPosture(
        JNIEnv *, jclass, jint posture) {
    std::lock_guard<std::mutex> lk(g_state.mu);
    if (!g_state.instance) return;
    g_state.cachedTouchPosture = static_cast<int>(posture);
    g_state.hasCachedTouchPosture = true;
    if (auto *pinyin = g_state.instance->addonManager().addon("pinyin", false)) {
        const bool willSync = (g_state.syncedPinyinAddon != pinyin ||
                               g_state.pinyinSettingsDirty || g_state.hasPendingEphemeral);
        g_state.syncCachedPinyinSettingsLocked(pinyin);
        if (!willSync) {
            pinyin->call<fcitx::IPinyinEngine::setTouchPosture>(static_cast<int>(posture));
        }
    } else {
        g_state.pinyinSettingsDirty = true;
    }
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fcitx_fcitx5_android_learning_LearningNative_setPinyinInputRole(
        JNIEnv *, jclass, jint role) {
    std::lock_guard<std::mutex> lk(g_state.mu);
    if (!g_state.instance) return;
    g_state.cachedInputRole = static_cast<int>(role);
    g_state.hasCachedInputRole = true;
    if (auto *pinyin = g_state.instance->addonManager().addon("pinyin", false)) {
        const bool willSync = (g_state.syncedPinyinAddon != pinyin ||
                               g_state.pinyinSettingsDirty || g_state.hasPendingEphemeral);
        g_state.syncCachedPinyinSettingsLocked(pinyin);
        if (!willSync) {
            pinyin->call<fcitx::IPinyinEngine::setInputRole>(static_cast<int>(role));
        }
    } else {
        g_state.pinyinSettingsDirty = true;
    }
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fcitx_fcitx5_android_learning_LearningNative_setFcitxNativeFeatureFlags(
        JNIEnv *, jclass, jboolean tapToRevertEnabled) {
    std::lock_guard<std::mutex> lk(g_state.mu);
    if (!g_state.instance) return;
    const bool enabled = (tapToRevertEnabled == JNI_TRUE);
    g_state.cachedTapToRevert = enabled;
    g_state.hasCachedTapToRevert = true;
    if (auto *pinyin = g_state.instance->addonManager().addon("pinyin", false)) {
        const bool willSync = (g_state.syncedPinyinAddon != pinyin ||
                               g_state.pinyinSettingsDirty || g_state.hasPendingEphemeral);
        g_state.syncCachedPinyinSettingsLocked(pinyin);
        if (!willSync) {
            pinyin->call<fcitx::IPinyinEngine::setTapToRevertEnabled>(enabled);
        }
    } else {
        g_state.pinyinSettingsDirty = true;
    }
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fcitx_fcitx5_android_learning_LearningNative_primePinyinEphemeralEntities(
        JNIEnv *env, jclass, jobjectArray words, jfloat boost, jint ttlSec) {
    if (!words) return;
    const jsize n = env->GetArrayLength(words);
    if (n <= 0) return;
    std::vector<std::string> vec;
    vec.reserve(static_cast<size_t>(std::min<jsize>(n, 32)));
    for (jsize i = 0; i < n && i < 32; ++i) {
        auto s = JRef<jstring>(env, env->GetObjectArrayElement(words, i));
        if (s) {
            vec.emplace_back(stdUtf8FromJString(env, s));
        }
    }
    if (vec.empty()) return;
    std::lock_guard<std::mutex> lk(g_state.mu);
    if (!g_state.instance) return;
    if (auto *pinyin = g_state.instance->addonManager().addon("pinyin", false)) {
        g_state.syncCachedPinyinSettingsLocked(pinyin);
        pinyin->call<fcitx::IPinyinEngine::primeEphemeralEntities>(
                vec, static_cast<float>(boost), static_cast<int>(ttlSec));
    } else {
        g_state.pendingEphemeralWords = std::move(vec);
        g_state.pendingEphemeralApp = g_state.currentAppPkg;
        g_state.pendingEphemeralBoost = static_cast<float>(boost);
        g_state.pendingEphemeralTtlSec = static_cast<int>(ttlSec);
        g_state.hasPendingEphemeral = true;
    }
}

extern "C"
JNIEXPORT jstring JNICALL
Java_org_fcitx_fcitx5_android_learning_LearningNative_getPinyinLearningDashboardJson(
        JNIEnv *env, jclass) {
    std::string json = "{}";
    {
        std::lock_guard<std::mutex> lk(g_state.mu);
        if (!g_state.instance) return env->NewStringUTF("{}");
        if (auto *pinyin = g_state.instance->addonManager().addon("pinyin", true)) {
            g_state.syncCachedPinyinSettingsLocked(pinyin);
            json = pinyin->call<fcitx::IPinyinEngine::getLearningDashboardJson>();
        }
    }
    return newJStringFromStdUtf8(env, json);
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_org_fcitx_fcitx5_android_learning_LearningNative_managePinyinLearningAction(
        JNIEnv *env, jclass, jstring action, jstring arg1, jstring arg2, jfloat floatVal) {
    const std::string actionStr = stdUtf8FromJString(env, action);
    const std::string arg1Str = stdUtf8FromJString(env, arg1);
    const std::string arg2Str = stdUtf8FromJString(env, arg2);
    const bool passive =
            (actionStr == "reset_living_peer" || actionStr == "pulse_context" ||
             actionStr == "consolidate_twin" || actionStr == "reset_motor_drift");
    std::lock_guard<std::mutex> lk(g_state.mu);
    if (!g_state.instance) return JNI_FALSE;
    if (auto *pinyin = g_state.instance->addonManager().addon("pinyin", !passive)) {
        g_state.syncCachedPinyinSettingsLocked(pinyin);
        return pinyin->call<fcitx::IPinyinEngine::manageLearningAction>(
                       actionStr, arg1Str, arg2Str, static_cast<float>(floatVal))
                       ? JNI_TRUE
                       : JNI_FALSE;
    }
    return JNI_FALSE;
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fcitx_fcitx5_android_learning_LearningNative_recordPinyinEditorReplacement(
        JNIEnv *env, jclass, jstring before, jstring after, jstring pinyinStr) {
    const std::string beforeS = stdUtf8FromJString(env, before);
    const std::string afterS = stdUtf8FromJString(env, after);
    if (beforeS.empty() || afterS.empty() || beforeS == afterS) return;
    const std::string pyS = stdUtf8FromJString(env, pinyinStr);
    std::lock_guard<std::mutex> lk(g_state.mu);
    if (!g_state.instance) return;
    if (auto *pinyin = g_state.instance->addonManager().addon("pinyin", false)) {
        g_state.syncCachedPinyinSettingsLocked(pinyin);
        pinyin->call<fcitx::IPinyinEngine::recordEditorReplacement>(beforeS, afterS, pyS);
    }
}

extern "C"
JNIEXPORT jobjectArray JNICALL
Java_org_fcitx_fcitx5_android_learning_LearningNative_getPinyinZeroPrefixOpeners(
        JNIEnv *env, jclass, jint maxResults) {
    std::vector<std::string> openers;
    {
        std::lock_guard<std::mutex> lk(g_state.mu);
        if (!g_state.instance) return env->NewObjectArray(0, GlobalRef->String, nullptr);
        if (auto *pinyin = g_state.instance->addonManager().addon("pinyin", false)) {
            g_state.syncCachedPinyinSettingsLocked(pinyin);
            openers = pinyin->call<fcitx::IPinyinEngine::getZeroPrefixOpeners>(static_cast<int>(maxResults));
        }
    }
    const jsize n = static_cast<jsize>(openers.size());
    jobjectArray arr = env->NewObjectArray(n, GlobalRef->String, nullptr);
    for (jsize i = 0; i < n; ++i) {
        auto s = JRef<jstring>(env, newJStringFromStdUtf8(env, openers[i]));
        env->SetObjectArrayElement(arr, i, *s);
    }
    return arr;
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fcitx_fcitx5_android_learning_LearningNative_acceptPinyinZeroPrefixOpener(
        JNIEnv *env, jclass, jstring word) {
    if (!word) return;
    const std::string w = stdUtf8FromJString(env, word);
    if (w.empty()) return;
    std::lock_guard<std::mutex> lk(g_state.mu);
    if (!g_state.instance) return;
    if (auto *pinyin = g_state.instance->addonManager().addon("pinyin", false)) {
        g_state.syncCachedPinyinSettingsLocked(pinyin);
        pinyin->call<fcitx::IPinyinEngine::acceptZeroPrefixOpener>(w);
    }
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_org_fcitx_fcitx5_android_learning_LearningNative_savePinyinPersonalIfDirty(
        JNIEnv *, jclass, jint minIntervalSec, jint minCommits) {
    std::lock_guard<std::mutex> lk(g_state.mu);
    if (!g_state.instance) return JNI_FALSE;
    if (auto *pinyin = g_state.instance->addonManager().addon("pinyin", false)) {
        g_state.syncCachedPinyinSettingsLocked(pinyin);
        return pinyin->call<fcitx::IPinyinEngine::savePersonalIfDirty>(
                       static_cast<int>(minIntervalSec), static_cast<int>(minCommits))
                       ? JNI_TRUE
                       : JNI_FALSE;
    }
    return JNI_FALSE;
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_org_fcitx_fcitx5_android_learning_LearningNative_exportV5CompatHistory(
        JNIEnv *env, jclass, jstring srcPath, jstring destPath) {
    if (!srcPath || !destPath) return JNI_FALSE;
    try {
        libime::HistoryBigram history;
        {
            std::ifstream in(*CString(env, srcPath), std::ios::binary);
            if (!in.is_open()) return JNI_FALSE;
            history.load(in);
        }
        std::ofstream out(*CString(env, destPath), std::ios::binary | std::ios::trunc);
        if (!out.is_open()) return JNI_FALSE;
        history.saveLegacyV4(out);
        out.flush();
        return out ? JNI_TRUE : JNI_FALSE;
    } catch (...) {
        return JNI_FALSE;
    }
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fcitx_fcitx5_android_learning_LearningNative_setFcitxSurroundingText(
        JNIEnv *env, jclass, jstring text, jint cursor, jint anchor) {
    fcitx::AddonInstance *frontend = nullptr;
    {
        std::lock_guard<std::mutex> lk(g_state.mu);
        frontend = g_state.frontend;
    }
    if (!frontend || !runtimeInstance()) return;
    frontend->call<fcitx::IAndroidFrontend::setSurroundingText>(
            stdUtf8FromJString(env, text), static_cast<int>(cursor), static_cast<int>(anchor));
}
