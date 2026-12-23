/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.learning

import androidx.annotation.Keep
import kotlin.coroutines.coroutineContext
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.core.CapabilityFlag
import org.fcitx.fcitx5.android.core.CapabilityFlags
import org.fcitx.fcitx5.android.core.FcitxEvent
import org.fcitx.fcitx5.android.core.LearningSession
import org.fcitx.fcitx5.android.core.RawConfig
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.input.candidates.rerank.ConversationContextBuffer
import org.fcitx.fcitx5.android.input.candidates.rerank.InContextCopyBooster
import org.fcitx.fcitx5.android.input.candidates.rerank.RerankFusionEngine
import org.fcitx.fcitx5.android.input.candidates.rerank.RerankTraceStore
import org.fcitx.fcitx5.android.utils.appContext
import java.io.File

/**
 * Owns runtime learning state and dispatches learning JNI operations through [LearningFcitxHost].
 */
object LearningRuntime {
    internal const val SEARCH_INPUT_ROLE = 1

    @Volatile
    private var host: LearningFcitxHost? = null

    @Volatile
    internal var isChineseIM = false

    @Volatile
    internal var isSensitiveField = false

    @Volatile
    internal var pinyinLearningEnabled = true

    @Volatile
    internal var currentAppPackage = ""

    @Volatile
    internal var currentInputRole = 0

    @Volatile
    internal var currentFollowingContext = ""

    private var lastConversationCommit = ""

    @Keep
    private val onNativeFeaturePrefChanged = ManagedPreference.OnChangeListener<Boolean> { _, _ ->
        host?.launchWhenReady { syncNativeFeatureFlags() }
    }

    @Keep
    private val onConversationContextPrefChanged = ManagedPreference.OnChangeListener<Boolean> { _, enabled ->
        if (!enabled) {
            ConversationContextBuffer.clearAll()
        }
    }

    fun safeStorageDir(): File =
        runCatching { FcitxApplication.getInstance().directBootAwareContext.filesDir }
            .getOrElse { appContext.filesDir }

    suspend fun <T> withFcitxContext(block: () -> T): T? {
        val h = host ?: return null
        return h.withFcitxContext(block)
    }

    private fun clearInputFeedback() {
        lastConversationCommit = ""
    }

    internal fun clearSessionFeedback() {
        clearInputFeedback()
    }

    internal fun syncLearningFlagFromDashboardJson(json: String) {
        val idx = json.indexOf("\"switches\"")
        if (idx < 0) return
        val learnIdx = json.indexOf("\"learning\":", idx)
        if (learnIdx < 0) return
        val tail = json.substring(learnIdx + 11).trimStart()
        if (tail.startsWith("false")) {
            pinyinLearningEnabled = false
        } else if (tail.startsWith("true")) {
            pinyinLearningEnabled = true
        }
    }

    internal suspend fun syncNativeFeatureFlags() {
        val h = host ?: return
        val tapToRevertOn = LearningPrefs.get().tapToRevert.getValue()
        h.withFcitxContext {
            LearningNative.setFcitxNativeFeatureFlags(tapToRevertOn)
            runCatching { LearningNative.getPinyinLearningDashboardJson() }
                .getOrNull()
                ?.let { syncLearningFlagFromDashboardJson(it) }
        }
    }

    private suspend fun acceptsEditorLearning(): Boolean =
        coroutineContext[LearningSession]?.matches(currentAppPackage, isSensitiveField) == true

    private fun recordConversationCommit(word: String) {
        if (!pinyinLearningEnabled || isSensitiveField || currentInputRole == SEARCH_INPUT_ROLE ||
            currentAppPackage.isBlank() ||
            !LearningPrefs.get().rerankConversationContext.getValue()
        ) {
            lastConversationCommit = ""
            return
        }
        ConversationContextBuffer.appendCommit(currentAppPackage, word, isSensitive = false)
        lastConversationCommit = word
    }

    internal fun notifyExternalCommit(text: String, recordInConversation: Boolean) {
        if (text.isEmpty() || isSensitiveField) return
        if (recordInConversation) {
            recordConversationCommit(text)
        } else {
            lastConversationCommit = ""
        }
    }

    internal fun onNativeSyncEvents(
        revertedCommit: Boolean,
        clearAll: Boolean,
        forgottenWords: Array<String>,
    ) {
        if (clearAll) {
            ConversationContextBuffer.clearAll()
            InContextCopyBooster.clearClipboard()
            RerankTraceStore.clear()
            lastConversationCommit = ""
            return
        }
        if (revertedCommit) {
            val undone = lastConversationCommit
            if (undone.isNotEmpty()) {
                ConversationContextBuffer.undoLatestCommit(currentAppPackage, undone)
                lastConversationCommit = ""
            }
        }
        if (forgottenWords.isNotEmpty()) {
            for (w in forgottenWords) {
                if (w.isNotEmpty()) {
                    ConversationContextBuffer.forgetWord(w)
                    InContextCopyBooster.forgetWord(w)
                }
            }
        }
    }

    fun onFcitxStarted(host: LearningFcitxHost) {
        this.host = host
        LearningPrefs.get().rerankConversationContext.registerOnChangeListener(onConversationContextPrefChanged)
        LearningPrefs.get().tapToRevert.registerOnChangeListener(onNativeFeaturePrefChanged)
    }

    fun onFcitxReady() {
        host?.launchWhenReady { syncNativeFeatureFlags() }
    }

    fun onFcitxStopped() {
        LearningPrefs.get().rerankConversationContext.unregisterOnChangeListener(onConversationContextPrefChanged)
        LearningPrefs.get().tapToRevert.unregisterOnChangeListener(onNativeFeaturePrefChanged)
        ConversationContextBuffer.clearAll()
        InContextCopyBooster.clearClipboard()
        lastConversationCommit = ""
        RerankFusionEngine.updateLastSnapshot(emptyArray(), null)
        isChineseIM = false
        host = null
    }

    fun onReloadConfig() {
        if (isChineseIM) {
            LearningNative.getPinyinLearningDashboardJson()?.let { syncLearningFlagFromDashboardJson(it) }
        }
    }

    fun onAddonConfigChanged(addon: String, config: RawConfig) {
        if (addon == "pinyin") {
            applyConfigLearningSwitch(config)
        }
    }

    fun onImConfigChanged(key: String, config: RawConfig) {
        if (key == "pinyin" || key == "shuangpin") {
            applyConfigLearningSwitch(config)
        }
    }

    private fun applyConfigLearningSwitch(config: RawConfig) {
        val learningVal = config.findByName("Learning")?.value ?: return
        val enabled = learningVal.equals("True", ignoreCase = true) || learningVal == "1"
        pinyinLearningEnabled = enabled
        if (!enabled) {
            ConversationContextBuffer.clearAll()
            InContextCopyBooster.clearClipboard()
        }
    }

    fun onFocusChanged(focus: Boolean) {
        if (!focus) clearInputFeedback()
    }

    fun onActivateInputContext(pkgName: String) {
        if (pkgName != currentAppPackage) {
            clearInputFeedback()
        }
        currentAppPackage = pkgName
    }

    fun onCapabilityFlagsChanged(flags: CapabilityFlags) {
        val sensitive = (flags.flags and CapabilityFlag.PasswordOrSensitive.flag) != 0UL
        isSensitiveField = sensitive
        if (sensitive) clearInputFeedback()
    }

    fun onFcitxEvent(event: FcitxEvent<*>) {
        when (event) {
            is FcitxEvent.IMChangeEvent -> {
                isChineseIM = event.data.languageCode.startsWith("zh")
            }
            is FcitxEvent.StatusAreaEvent -> {
                isChineseIM = event.data.im.languageCode.startsWith("zh")
            }
            is FcitxEvent.CommitStringEvent -> {
                val text = event.data.text
                if (text.isNotEmpty() && !isSensitiveField) {
                    recordConversationCommit(text)
                }
            }
            else -> {}
        }
    }

    // --- Fcitx-thread operations invoked by LearningServiceController / LearningDashboardPresenter ---

    internal fun notifyCommittedDeletedOnEngine(deletedCount: Int) {
        if (deletedCount > 0) {
            val undone = lastConversationCommit
            if (undone.isNotEmpty()) {
                val cpCount = undone.codePointCount(0, undone.length)
                if (deletedCount >= cpCount) {
                    ConversationContextBuffer.undoLatestCommit(currentAppPackage, undone)
                    lastConversationCommit = ""
                } else {
                    val cutIdx = undone.offsetByCodePoints(undone.length, -deletedCount)
                    val suffix = undone.substring(cutIdx)
                    ConversationContextBuffer.undoLatestCommit(currentAppPackage, suffix)
                    lastConversationCommit = undone.substring(0, cutIdx)
                }
            }
        }
        LearningNative.notifyPinyinCommittedDeleted(deletedCount)
    }

    internal fun setTouchPostureOnEngine(posture: Int) {
        LearningNative.setPinyinTouchPosture(posture)
    }

    internal fun setInputRoleOnEngine(role: Int) {
        if (role != currentInputRole) clearInputFeedback()
        currentInputRole = role
        LearningNative.setPinyinInputRole(role)
    }

    internal suspend fun primeEphemeralEntitiesOnEngine(words: Array<String>, boost: Float, ttlSec: Int) {
        if (words.isNotEmpty() && acceptsEditorLearning()) {
            LearningNative.primePinyinEphemeralEntities(words, boost, ttlSec)
        }
    }

    internal suspend fun setSurroundingTextOnEngine(text: String, cursor: Int, anchor: Int) {
        if (text.isEmpty() || acceptsEditorLearning()) {
            LearningNative.setFcitxSurroundingText(text, cursor, anchor)
        }
    }

    internal suspend fun recordEditorReplacementOnEngine(before: String, after: String, pinyin: String = "") {
        if (isChineseIM && acceptsEditorLearning()) {
            LearningNative.recordPinyinEditorReplacement(before, after, pinyin)
        }
    }

    internal fun getZeroPrefixOpenersOnEngine(maxResults: Int): Array<String> {
        if (isSensitiveField || !isChineseIM || currentInputRole == SEARCH_INPUT_ROLE) return emptyArray()
        return LearningNative.getPinyinZeroPrefixOpeners(maxResults) ?: emptyArray()
    }

    internal fun acceptZeroPrefixOpenerOnEngine(word: String) {
        if (!isSensitiveField && isChineseIM && word.isNotEmpty()) {
            LearningNative.acceptPinyinZeroPrefixOpener(word)
        }
    }

    internal fun savePersonalIfDirtyOnEngine(minIntervalSec: Int = 60, minCommits: Int = 15): Boolean =
        LearningNative.savePinyinPersonalIfDirty(minIntervalSec, minCommits)

    internal fun getLearningDashboardJsonOnEngine(): String {
        val json = LearningNative.getPinyinLearningDashboardJson() ?: "{}"
        syncLearningFlagFromDashboardJson(json)
        return json
    }

    internal suspend fun manageLearningActionOnEngine(
        action: String,
        arg1: String = "",
        arg2: String = "",
        floatVal: Float = 0f,
    ): Boolean {
        if ((action == "pulse_context" || action == "set_living_peer" || action == "clear_living_peer") &&
            (!pinyinLearningEnabled || !acceptsEditorLearning())
        ) {
            return false
        }
        return manageLearningActionOnEngineBlocking(action, arg1, arg2, floatVal)
    }

    internal suspend fun getDashboardJson(): String =
        withFcitxContext { getLearningDashboardJsonOnEngine() } ?: "{}"

    internal suspend fun manageAction(
        action: String,
        arg1: String = "",
        arg2: String = "",
        floatVal: Float = 0f,
    ): Boolean = withFcitxContext {
        runCatching { manageLearningActionOnEngineBlocking(action, arg1, arg2, floatVal) }.getOrDefault(false)
    } ?: false

    private fun manageLearningActionOnEngineBlocking(
        action: String,
        arg1: String,
        arg2: String,
        floatVal: Float,
    ): Boolean {
        // Dashboard-initiated actions are global user actions, not editor-scoped passive hooks.
        when (action) {
            "clear_all_learning", "clear_app", "clear_ephemeral", "forget_word",
            "reset_twin", "set_app_isolated", "set_prediction_isolated", "set_app_peer",
            "merge_app", "set_learning_switch" ->
                LearningSession.invalidate()
        }
        when (action) {
            "set_habit_option", "set_app_isolated", "set_prediction_isolated",
            "set_app_peer", "merge_app", "forget_opener",
            "set_learning_switch" -> clearInputFeedback()
            "forget_habit", "clear_habits", "clear_all_learning", "forget_word", "clear_app" -> {
                clearInputFeedback()
                RerankTraceStore.clear()
            }
        }
        var legacyCleared = true
        when (action) {
            "set_learning_switch" -> {
                if (arg1 == "learning") {
                    val enabled = arg2 != "0" && arg2 != "false"
                    pinyinLearningEnabled = enabled
                    if (!enabled) {
                        ConversationContextBuffer.clearAll()
                        InContextCopyBooster.clearClipboard()
                    }
                }
            }
            "forget_word" -> {
                ConversationContextBuffer.forgetWord(arg1)
                InContextCopyBooster.forgetWord(arg1)
            }
            "clear_app" -> ConversationContextBuffer.clearApp(arg1)
            "clear_ephemeral" -> InContextCopyBooster.clearClipboard()
            "clear_conversation" -> ConversationContextBuffer.clearAll()
            "clear_all_learning" -> {
                ConversationContextBuffer.clearAll()
                InContextCopyBooster.clearClipboard()
                legacyCleared = runCatching {
                    val legacy = File(safeStorageDir(), "personal_adapt_v3.bin")
                    !legacy.exists() || legacy.delete()
                }.getOrDefault(false)
            }
        }
        return LearningNative.managePinyinLearningAction(action, arg1, arg2, floatVal) && legacyCleared
    }

    internal val activeImUniqueName: String
        get() = host?.activeImUniqueName.orEmpty()
}
