/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.voice.engines.qwen

import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceEnum
import org.fcitx.fcitx5.android.input.voice.EngineConfig

enum class QwenAsrRegion(
    val code: String,
    override val stringRes: Int,
) : ManagedPreferenceEnum {
    CN_BEIJING("cn-beijing", R.string.qwen_asr_region_beijing),
    AP_SOUTHEAST_1("ap-southeast-1", R.string.qwen_asr_region_singapore);

    companion object {
        fun fromCode(raw: String?): QwenAsrRegion {
            val normalized = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull {
                it.code.equals(normalized, ignoreCase = true) ||
                    it.name.equals(normalized, ignoreCase = true)
            } ?: CN_BEIJING
        }
    }
}

/**
 * Alibaba Cloud Model Studio Qwen-Audio-ASR-Message configuration.
 * Docs: https://help.aliyun.com/zh/model-studio/qwen-asr-message-api/?hl=zh-CN
 */
data class QwenAsrConfig(
    val apiKey: String,
    val workspaceId: String,
    val region: QwenAsrRegion = QwenAsrRegion.CN_BEIJING,
    val model: String = DEFAULT_MODEL,
    val endpoint: String = "",
    val intermediateResultEnabled: Boolean = true,
    val disfluencyRemovalEnabled: Boolean = false,
    val keepDialect: Boolean = false,
    val languageHints: List<String> = emptyList(),
    val vadModel: String = DEFAULT_VAD_MODEL,
    val heartbeat: Boolean = false,
) : EngineConfig {
    companion object {
        const val DEFAULT_MODEL = "qwen-audio-3.1-asr-flash-message"
        const val DEFAULT_VAD_MODEL = "near_meeting_16k"
    }
}
