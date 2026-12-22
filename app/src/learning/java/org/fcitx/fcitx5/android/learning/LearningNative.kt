/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.learning

import org.fcitx.fcitx5.android.core.RerankResult
import org.fcitx.fcitx5.android.input.candidates.rerank.ConversationContextBuffer
import org.fcitx.fcitx5.android.input.candidates.rerank.RerankFusionEngine
import org.fcitx.fcitx5.android.input.candidates.rerank.RerankTraceStore
import timber.log.Timber

/**
 * JNI bridge for the smart-learning edition (`learning_jni.cpp`).
 * Not compiled into the `standard` edition.
 */
object LearningNative {
    @Suppress("unused")
    @JvmStatic
    fun onLearningSyncEvents(
        revertedCommit: Boolean,
        clearAll: Boolean,
        forgottenWords: Array<String>,
    ) {
        LearningRuntime.onNativeSyncEvents(revertedCommit, clearAll, forgottenWords)
    }

    @Suppress("unused")
    @JvmStatic
    fun rerankCandidates(
        context: String,
        texts: Array<String>,
        baseScores: FloatArray,
        personalScores: FloatArray,
        spanLengths: IntArray,
        flags: IntArray,
        hasMeta: Boolean,
        activeApp: String,
        inputRole: Int,
        exactProtectMargin: Float,
        isPredict: Boolean,
    ): RerankResult? {
        if (!LearningRuntime.pinyinLearningEnabled ||
            LearningRuntime.isSensitiveField ||
            RerankFusionEngine.hasImmediateNextComposeJob() ||
            !LearningRuntime.isChineseIM ||
            isPredict
        ) {
            RerankFusionEngine.updateLastSnapshot(texts, null, false)
            return null
        }
        val prefs = LearningPrefs.get()
        return try {
            val effApp = activeApp.ifBlank { LearningRuntime.currentAppPackage }
            val effRole = if (activeApp.isNotBlank()) inputRole else LearningRuntime.currentInputRole
            val convCtxEnabled = prefs.rerankConversationContext.getValue() &&
                !LearningRuntime.isSensitiveField &&
                effRole != LearningRuntime.SEARCH_INPUT_ROLE &&
                effApp.isNotBlank()
            val softPrior = if (convCtxEnabled) {
                val primary = ConversationContextBuffer.getSoftPriorContext(
                    appId = effApp,
                    currentSurrText = context,
                    isSensitive = LearningRuntime.isSensitiveField,
                )
                val rawApp = LearningRuntime.currentAppPackage
                if (rawApp.isNotBlank() && rawApp != effApp) {
                    val rawAppPrior = ConversationContextBuffer.getSoftPriorContext(
                        appId = rawApp,
                        currentSurrText = context,
                        isSensitive = LearningRuntime.isSensitiveField,
                    )
                    when {
                        primary.isEmpty() -> rawAppPrior
                        rawAppPrior.isEmpty() -> primary
                        else -> "$primary\n$rawAppPrior"
                    }
                } else {
                    primary
                }
            } else {
                ""
            }
            val fusionInput = RerankFusionEngine.FusionInput(
                context = context,
                texts = texts.asList(),
                baseScores = baseScores,
                personalScores = personalScores,
                spanLengths = spanLengths,
                flags = flags,
                hasMeta = hasMeta,
                activeApp = effApp,
                inputRole = effRole,
                exactProtectMargin = exactProtectMargin,
                isPredict = false,
                softPriorContext = softPrior,
                enableConversationContext = convCtxEnabled,
                isSensitive = LearningRuntime.isSensitiveField,
                followingContext = if (LearningRuntime.isSensitiveField) "" else LearningRuntime.currentFollowingContext,
            )
            val out = RerankFusionEngine.fuseCopyOnly(fusionInput)
            out.trace?.let { RerankTraceStore.record(it) }
            val result = out.result
            RerankFusionEngine.updateLastSnapshot(texts, result?.order, result?.changed == true)
            result
        } catch (t: Throwable) {
            Timber.e(t, "Failed to rerank candidates")
            RerankFusionEngine.updateLastSnapshot(texts, null, false)
            null
        }
    }

    @JvmStatic
    external fun sendKeyWithTapToFcitxChar(
        c: Char,
        state: Int,
        code: Int,
        up: Boolean,
        timestamp: Int,
        candChars: CharArray?,
        candDeltas: FloatArray?,
        dtMs: Float,
        overlap: Boolean,
        relDx: Float,
        relDy: Float,
        normX: Float,
        normY: Float,
        hasNormPos: Boolean,
        dwellMs: Float,
        touchSize: Float,
        moveDist: Float,
        hasPhysical: Boolean,
    )

    @JvmStatic
    external fun notifyPinyinCommittedDeleted(deletedCount: Int)

    @JvmStatic
    external fun setPinyinTouchPosture(posture: Int)

    @JvmStatic
    external fun setPinyinInputRole(role: Int)

    @JvmStatic
    external fun primePinyinEphemeralEntities(words: Array<String>, boost: Float, ttlSec: Int)

    @JvmStatic
    external fun getPinyinLearningDashboardJson(): String?

    @JvmStatic
    external fun managePinyinLearningAction(
        action: String,
        arg1: String,
        arg2: String,
        floatVal: Float,
    ): Boolean

    @JvmStatic
    external fun recordPinyinEditorReplacement(before: String, after: String, pinyin: String)

    @JvmStatic
    external fun getPinyinZeroPrefixOpeners(maxResults: Int): Array<String>?

    @JvmStatic
    external fun acceptPinyinZeroPrefixOpener(word: String)

    @JvmStatic
    external fun savePinyinPersonalIfDirty(minIntervalSec: Int, minCommits: Int): Boolean

    @JvmStatic
    external fun exportV5CompatHistory(srcPath: String, destPath: String): Boolean

    @JvmStatic
    external fun setFcitxSurroundingText(text: String, cursor: Int, anchor: Int)

    @JvmStatic
    external fun setFcitxNativeFeatureFlags(tapToRevertEnabled: Boolean)
}
