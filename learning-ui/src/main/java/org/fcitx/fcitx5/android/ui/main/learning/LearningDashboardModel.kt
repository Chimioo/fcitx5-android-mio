/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.ui.main.learning

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

data class CandidateBreakdownUi(
    val text: String,
    val origRank: Int,
    val finalRank: Int = origRank,
    val baseTerm: Float,
    val personalTerm: Float,
    val copyTerm: Float = 0f,
    val finalScore: Float,
    val flags: Int = 0,
)

data class RerankTraceUi(
    val timestampMs: Long,
    val contextTail: String,
    val activeApp: String = "",
    val activeAppLabel: String = "",
    val inputRole: Int = 0,
    val changed: Boolean,
    val changedTop: Boolean,
    val copyBoosted: Boolean = false,
    val elapsedMs: Float,
    val candidates: List<CandidateBreakdownUi>,
)

data class ConversationStatsUi(
    val utteranceCount: Int = 0,
    val activeApps: Int = 0,
)

@Serializable
data class HabitReason(
    val word: String = "",
    val flags: Int = 0,
    val confirmations: Int = 0,
    val order: Int = 0,
) {
    // Mirrors PinyinHabitMemory::Reason. One phrase can have several signals.
    fun explanation(): String = buildList {
        if (flags and 2 != 0) add("前文相符")
        if (flags and 32 != 0) add("近期话题")
        if (flags and 64 != 0) add("连续补全")
        if (flags and 8 != 0) add("常用短语")
        if (flags and 16 != 0) add("个人简拼")
        if (flags and 1 != 0) add("近期使用")
        if (flags and 128 != 0) add("多次使用")
        if (flags and 256 != 0) add("前两词匹配")
        if (flags and 512 != 0) add("跨应用参考")
        if (flags and 1024 != 0) add("符合当前场景")
        if (flags and 2048 != 0 && order in 2..6) add("匹配前 ${order - 1} 个词")
    }.joinToString(" · ")
}

@Serializable
data class HabitScopeStats(
    val appId: String = "",
    val role: Int = 0,
    val trials: Long = 0,
    val hits: Long = 0,
    val baselineHits: Long = 0,
    val trust: Float = 1f,
    val improved: Long = 0,
    val worsened: Long = 0,
)

@Serializable
data class HabitDashboard(
    val enabled: Boolean = true,
    val shortcuts: Boolean = true,
    val phrases: Boolean = true,
    val entries: Int = 0,
    val durable: Int = 0,
    val trials: Long = 0,
    val hits: Long = 0,
    val baselineHits: Long = 0,
    val picked: Long = 0,
    val manual: Long = 0,
    val undos: Long = 0,
    val saved: Long = 0,
    val shortcutHits: Long = 0,
    val predictedChars: Long = 0,
    val reasons: List<HabitReason> = emptyList(),
    val byApp: List<HabitScopeStats> = emptyList(),
    val trigrams: Boolean = true,
    val scenes: Boolean = true,
    val variableOrder: Boolean = false,
    val livingModel: Boolean = true,
    val orderBytes: Int = 0,
    val improved: Long = 0,
    val worsened: Long = 0,
)

@Serializable
data class UserTwinChannelData(
    val name: String = "",
    val enabled: Boolean = true,
    val trust: Float = 1f,
    val trials: Long = 0L,
    val wins: Long = 0L,
    val hurts: Long = 0L,
) {
    fun displayName(): String = when (name) {
        "persona" -> "输入场景"
        "topic" -> "话题联想"
        "phonology" -> "拼音纠错"
        "kalman" -> "握姿适配"
        "slots" -> "句式补全"
        else -> name
    }
}

@Serializable
data class UserTwinPersonaData(
    val id: Int = 0,
    val customLabel: String = "",
    val pinned: Boolean = false,
    val belief: Float = 0f,
    val commits: Int = 0,
    val style: String = "",
    val peakTimeBand: String = "",
    val avgChars: Float = 2f,
    val mixedRate: Float = 0f,
    val cadenceMs: Float = 150f,
    val topWords: List<String> = emptyList(),
    val topApps: List<String> = emptyList(),
)

@Serializable
data class UserTwinPhonologyData(
    val id: Int = 0,
    val label: String = "",
    val errors: Float = 0f,
    val opportunities: Float = 0f,
    val rate: Float = 0f,
    val distinctWords: Int = 0,
    val active: Boolean = false,
    val blocked: Boolean = false,
)

@Serializable
data class UserTwinTopicData(
    val word: String = "",
    val score: Float = 0f,
)

@Serializable
data class UserTwinPhraseProposalData(
    val text: String = "",
    val pinyin: String = "",
    val hits: Int = 0,
    val distinctDays: Int = 0,
    val timeBandMask: Int = 0,
)

@Serializable
data class UserTwinDashboard(
    val enabled: Boolean = true,
    val totalCommits: Long = 0L,
    val activePersonaId: Int = 0,
    val activePersonaBelief: Float = 0f,
    val semanticVocab: Int = 0,
    val semanticDim: Int = 24,
    val slotTemplates: Int = 0,
    val exactProtectDelta: Float = 0f,
    val inferredGrip: Int = 0,
    val inferredGripLabel: String = "双手拇指",
    val gripConfidence: Float = 0.6f,
    val sessionDriftX: Float = 0f,
    val sessionDriftY: Float = 0f,
    val coartX: Float = 0f,
    val coartY: Float = 0f,
    val intraDtMean: Float = 140f,
    val channels: List<UserTwinChannelData> = emptyList(),
    val personas: List<UserTwinPersonaData> = emptyList(),
    val phonologyRules: List<UserTwinPhonologyData> = emptyList(),
    val activeTopics: List<UserTwinTopicData> = emptyList(),
    val phraseProposals: List<UserTwinPhraseProposalData> = emptyList(),
)

@Serializable
data class LearningSwitchesData(
    val learning: Boolean = true,
    val correction: Boolean = true,
    val candidate: Boolean = true,
    val backspace: Boolean = true,
)

@Serializable
data class StageLossData(
    val graph: Long = 0L,
    val trie: Long = 0L,
    val lattice: Long = 0L,
    val rerank: Long = 0L,
    val undo: Long = 0L,
) {
    fun total(): Long = graph + trie + lattice + rerank + undo
}

@Serializable
data class LivingDashboard(
    val ready: Boolean = false,
    val loading: Boolean = false,
    val scopes: Int = 0,
    val episodes: Int = 0,
    val updates: Int = 0,
    val bytes: Int = 0,
)

@Serializable
data class LearningDashboardData(
    val habits: HabitDashboard = HabitDashboard(),
    val userTwin: UserTwinDashboard = UserTwinDashboard(),
    val living: LivingDashboard = LivingDashboard(),
    val switches: LearningSwitchesData = LearningSwitchesData(),
    val stageLoss: StageLossData = StageLossData(),
    val tick: Long = 0L,
    val activeApp: String = "",
    val resolvedActiveApp: String = "",
    val activeInputRole: Int = 0,
    val activePosture: Int = 0,
    val stats: LearningStatsData = LearningStatsData(),
    val weights: LearningWeightsData = LearningWeightsData(),
    val appProfiles: List<AppProfileData> = emptyList(),
    val spatialPostures: List<SpatialPostureData> = emptyList(),
    val topWords: List<PersonalWordData> = emptyList(),
    val contextPrefs: List<ContextPrefData> = emptyList(),
    val stagingPhrases: List<StagingPhraseData> = emptyList(),
    val keyOps: List<KeyOpData> = emptyList(),
    val ephemeralEntities: List<EphemeralEntityData> = emptyList(),
) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        fun parseOrEmpty(raw: String): LearningDashboardData =
            runCatching { json.decodeFromString<LearningDashboardData>(raw) }
                .getOrElse { LearningDashboardData() }
    }
}

@Serializable
data class LearningStatsData(
    val totalCommits: Long = 0L,
    val top1Hits: Long = 0L,
    val top1HitRate: Float = 0f,
    val ephemeralEntityCount: Int = 0,
    val postCommitUndos: Long = 0L,
    val stagingPromoted: Long = 0L,
    val candidatePrefCount: Int = 0,
    val contextPrefCount: Int = 0,
    val backtrackCount: Int = 0,
    val keyOpCount: Int = 0,
    val appProfileCount: Int = 0,
    val stagingCount: Int = 0,
    val learnedSpatialKeys: Int = 0,
)

@Serializable
data class LearningWeightsData(
    val corrToleranceBias: Float = 0f,
)

@Serializable
data class AppProfileData(
    val appId: String = "",
    val commits: Long = 0L,
    val isolated: Boolean = true,
    val mergedTarget: String = "",
    val searchRatio: Float = 0f,
    val sendRatio: Float = 0f,
    val avgChars: Float = 2f,
    val peer: Boolean = false,
    val closestPeer: String = "",
    val predictionIsolated: Boolean = false,
)

@Serializable
data class SpatialPostureData(
    val posture: Int = 0,
    val hasLearned: Boolean = false,
    val keys: List<SpatialKeyData> = emptyList(),
)

@Serializable
data class SpatialKeyData(
    val ch: String = "a",
    val dx: Float = 0f,
    val dy: Float = 0f,
    val sx: Float = 0.42f,
    val sy: Float = 0.48f,
    val corr: Float = 0f,
    val samples: Float = 0f,
)

@Serializable
data class EphemeralEntityData(
    val word: String = "",
    val score: Float = 0f,
    val remainSec: Long = 0L,
)

@Serializable
data class PersonalWordData(
    val pinyin: String = "",
    val word: String = "",
    val longTerm: Float = 0f,
    val recent: Float = 0f,
    val score: Float = 0f,
)

@Serializable
data class ContextPrefData(
    val prevWord: String = "",
    val pinyin: String = "",
    val word: String = "",
    val score: Float = 0f,
)

@Serializable
data class StagingPhraseData(
    val pinyin: String = "",
    val word: String = "",
    val confirmCount: Int = 0,
)

@Serializable
data class KeyOpData(
    val type: Int = 1,
    val typed: String = "",
    val intended: String = "",
    val score: Float = 0f,
) {
    fun displayLabel(): String = when (type) {
        1 -> "${typed.uppercase()} → ${intended.uppercase()}"
        2 -> "连击 ${typed.uppercase()}${typed.uppercase()}"
        3 -> "换序 ${typed.uppercase()}↔${intended.uppercase()}"
        4 -> "误触 +${typed.uppercase()} (邻${intended.uppercase()})"
        5 -> "漏按 -${intended.uppercase()}"
        else -> "${typed.uppercase()}→${intended.uppercase()}"
    }
}

object LearningLabels {
    val inputRoleNames = listOf("普通输入", "搜索查询", "即时发送", "多行长文")
    val postureNames = listOf("竖屏", "横屏")

    fun inputRoleName(index: Int): String = inputRoleNames.getOrElse(index) { inputRoleNames[0] }

    fun appLabel(appId: String, labelMap: Map<String, String>): String {
        if (appId.isBlank()) return "全局"
        return labelMap[appId]?.takeIf { it.isNotBlank() } ?: appId
    }
}
