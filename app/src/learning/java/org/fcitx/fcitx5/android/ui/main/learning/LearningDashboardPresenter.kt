/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.ui.main.learning

import android.content.Context
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.daemon.FcitxConnection
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.input.candidates.rerank.ConversationContextBuffer
import org.fcitx.fcitx5.android.input.candidates.rerank.RerankTraceEntry
import org.fcitx.fcitx5.android.input.candidates.rerank.RerankTraceStore
import org.fcitx.fcitx5.android.learning.LearningPrefs
import org.fcitx.fcitx5.android.learning.LearningRuntime
import org.fcitx.fcitx5.android.utils.toast

class LearningDashboardPresenter(
    private val context: Context,
    private val fcitx: FcitxConnection,
    private val scope: CoroutineScope,
    private val onBackAction: () -> Unit,
) {
    private val candPrefs = LearningPrefs.get()
    private val resolvedLabelCache = HashMap<String, String>()
    val controller = LearningDashboardController()

    val callbacks = object : LearningDashboardCallbacks {
        override fun onBack() = onBackAction()
        override fun onRefresh() = refreshData()

        override fun onToggleTapToRevert(enabled: Boolean) {
            candPrefs.tapToRevert.setValue(enabled)
            syncPrefsToDirectBoot()
            syncSettingsState()
        }

        override fun onToggleIndicator(enabled: Boolean) {
            candPrefs.rerankIndicator.setValue(enabled)
            syncPrefsToDirectBoot()
            syncSettingsState()
        }

        override fun onToggleConversationContext(enabled: Boolean) {
            candPrefs.rerankConversationContext.setValue(enabled)
            syncPrefsToDirectBoot()
            if (!enabled) {
                ConversationContextBuffer.clearAll()
            }
            syncSettingsState()
            refreshData()
        }

        override fun onToggleLearningSwitch(key: String, enabled: Boolean) {
            runAction("set_learning_switch", key, if (enabled) "1" else "0")
        }

        override fun onSetAppIsolated(appId: String, isolated: Boolean) {
            runAction(
                "set_app_isolated", appId, if (isolated) "1" else "0",
                successMessage = if (isolated) "已开启独立学习" else "已切换为共享学习",
            )
        }

        override fun onSetPredictionIsolated(appId: String, isolated: Boolean) {
            runAction("set_prediction_isolated", appId, if (isolated) "1" else "0")
        }

        override fun onSetAppPeer(appId: String, enabled: Boolean) {
            runAction("set_app_peer", appId, if (enabled) "1" else "0")
        }

        override fun onMergeApp(sourceAppId: String, targetAppId: String) {
            runAction(
                "merge_app", sourceAppId, targetAppId,
                successMessage = if (targetAppId.isEmpty()) "已解除应用合并" else "已合并应用学习记录",
            )
        }

        override fun onClearApp(appId: String) {
            runAction("clear_app", appId, successMessage = "已清空此应用的独立记录，共享记录已保留")
        }

        override fun onForgetWord(word: String, pinyin: String) {
            runAction("forget_word", word, pinyin)
        }

        override fun onForgetContextPref(prevWord: String, pinyin: String, word: String) {
            runAction(
                "forget_context_pref",
                "$prevWord\u001e$pinyin",
                word,
                successMessage = "已遗忘「$prevWord → $word」上下文偏好",
            )
        }

        override fun onHabitOption(option: String, enabled: Boolean) =
            runAction("set_habit_option", option, if (enabled) "1" else "0")

        override fun onForgetHabit(word: String) = runAction("forget_habit", word)

        override fun onClearHabits() = runAction("clear_habits")

        override fun onToggleTwin(enabled: Boolean) {
            runAction("set_twin_enabled", if (enabled) "1" else "0")
        }

        override fun onToggleTwinChannel(channel: String, enabled: Boolean) {
            runAction("set_twin_channel", channel, if (enabled) "1" else "0")
        }

        override fun onForgetPersona(personaId: Int) {
            runAction("forget_persona", personaId.toString(), successMessage = "已删除输入场景 $personaId")
        }

        override fun onRenamePersona(personaId: Int, label: String) {
            runAction(
                "rename_persona",
                personaId.toString(),
                label,
                successMessage = if (label.isEmpty()) "已恢复场景默认名称" else "已重命名为「$label」",
            )
        }

        override fun onPinPersona(personaId: Int, pinned: Boolean) {
            runAction(
                "pin_persona",
                personaId.toString(),
                if (pinned) "1" else "0",
                successMessage = if (pinned) "已置顶该输入场景" else "已取消场景置顶",
            )
        }

        override fun onForgetPhonology(ruleId: Int) {
            runAction("forget_phonology", ruleId.toString(), successMessage = "已屏蔽该拼音纠错规则")
        }

        override fun onUnblockPhonology(ruleId: Int) {
            runAction("unblock_phonology", ruleId.toString(), successMessage = "已恢复该拼音纠错规则")
        }

        override fun onAcceptPhraseProposal(text: String, timeBandMask: Int) {
            scope.launch {
                withContext(Dispatchers.IO) {
                    runCatching {
                        fcitx.runOnReady {
                            LearningRuntime.manageAction("dismiss_phrase_proposal", text, "", 0f)
                        }
                    }
                }
                context.toast("已确认「$text」（常用语库在主分支管理）")
                refreshData()
            }
        }

        override fun onDismissPhraseProposal(text: String) {
            runAction("dismiss_phrase_proposal", text)
        }

        override fun onResetTwin() {
            runAction("reset_twin", successMessage = "已清空输入习惯分析记录")
        }

        override fun onPromoteStaging(pinyin: String, word: String) {
            runAction("promote_staging", pinyin, word, successMessage = "已将「$word」加入用户词典")
        }

        override fun onRemoveStaging(pinyin: String, word: String) {
            runAction("remove_staging", pinyin, word)
        }

        override fun onClearEphemeralCache() {
            runAction("clear_ephemeral", successMessage = "已清除临时词语")
        }

        override fun onClearConversationBuffer() {
            runAction("clear_conversation", successMessage = "已清除对话缓存")
        }

        override fun onClearTraces() {
            RerankTraceStore.clear()
            controller.updateTraces(emptyList())
        }

        override fun onResetSpatialModel() {
            runAction("reset_spatial", successMessage = "已重置触控校准")
        }

        override fun onClearAllLearning() {
            runAction("clear_all_learning", successMessage = "已清空全部学习数据")
            RerankTraceStore.clear()
            controller.updateTraces(emptyList())
        }
    }

    private fun syncPrefsToDirectBoot() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            AppPrefs.getInstance().syncToDeviceEncryptedStorage()
        }
    }

    fun syncSettingsState() {
        controller.updateSettings(
            LearningSettingsState(
                tapToRevertEnabled = candPrefs.tapToRevert.getValue(),
                indicatorEnabled = candPrefs.rerankIndicator.getValue(),
                conversationContextEnabled = candPrefs.rerankConversationContext.getValue(),
            )
        )
    }

    fun refreshData() {
        scope.launch {
            val (parsed, labels, traces) = withContext(Dispatchers.IO) {
                val jsonStr = runCatching {
                    fcitx.runOnReady {
                        LearningRuntime.getDashboardJson()
                    }
                }.getOrDefault("{}")
                val dash = LearningDashboardData.parseOrEmpty(jsonStr)
                val rawTraces = RerankTraceStore.snapshot()

                val allAppIds = LinkedHashSet<String>()
                dash.habits.byApp.mapTo(allAppIds) { it.appId }
                allAppIds.remove("*")
                if (dash.activeApp.isNotEmpty()) allAppIds.add(dash.activeApp)
                if (dash.resolvedActiveApp.isNotEmpty()) allAppIds.add(dash.resolvedActiveApp)
                dash.appProfiles.forEach {
                    if (it.appId.isNotEmpty()) allAppIds.add(it.appId)
                    if (it.mergedTarget.isNotEmpty()) allAppIds.add(it.mergedTarget)
                }
                dash.userTwin.personas.forEach { p ->
                    p.topApps.forEach { if (it.isNotEmpty()) allAppIds.add(it) }
                }
                rawTraces.forEach {
                    if (it.activeApp.isNotEmpty()) allAppIds.add(it.activeApp)
                }

                Triple(dash, resolveAppLabels(allAppIds), rawTraces)
            }

            val conv = ConversationContextBuffer.stats()
            controller.updateAppLabels(labels)
            controller.updateDashboard(parsed)
            controller.updateConversationStats(ConversationStatsUi(conv.utteranceCount, conv.activeApps))
            controller.updateTraces(traces.map { it.toUi(labels) })
        }
    }

    private fun resolveAppLabels(pkgIds: Set<String>): Map<String, String> {
        val pm = context.packageManager
        val out = HashMap<String, String>(pkgIds.size)
        for (pkg in pkgIds) {
            val cached = resolvedLabelCache[pkg]
            if (cached != null) {
                out[pkg] = cached
                continue
            }
            val label = runCatching {
                val ai = pm.getApplicationInfo(pkg, 0)
                pm.getApplicationLabel(ai).toString()
            }.getOrNull()?.takeIf { it.isNotBlank() } ?: pkg
            resolvedLabelCache[pkg] = label
            out[pkg] = label
        }
        return out
    }

    private fun runAction(
        action: String,
        arg1: String = "",
        arg2: String = "",
        floatVal: Float = 0f,
        successMessage: String? = null,
    ) {
        scope.launch {
            val success = withContext(Dispatchers.IO) {
                runCatching {
                    fcitx.runOnReady {
                        LearningRuntime.manageAction(action, arg1, arg2, floatVal)
                    }
                }.getOrDefault(false)
            }
            if (success) {
                successMessage?.let { context.toast(it) }
            } else {
                context.toast("操作未完全成功，请重试")
            }
            refreshData()
        }
    }

    private fun RerankTraceEntry.toUi(labels: Map<String, String>): RerankTraceUi = RerankTraceUi(
        timestampMs = timestampMs,
        contextTail = contextTail,
        activeApp = activeApp,
        activeAppLabel = labels[activeApp] ?: activeApp,
        inputRole = inputRole,
        changed = changed,
        changedTop = changedTop,
        copyBoosted = copyBoosted,
        elapsedMs = elapsedMs.toFloat(),
        candidates = candidates.map { c ->
            CandidateBreakdownUi(
                text = c.text,
                origRank = c.origRank,
                finalRank = c.finalRank,
                baseTerm = c.baseTerm,
                personalTerm = c.personalTerm,
                copyTerm = c.copyTerm,
                finalScore = c.finalScore,
            )
        },
    )
}
