/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.voice.engines.deepseek

import org.fcitx.fcitx5.android.input.voice.EngineConfig

/**
 * DeepSeek ASR configuration.
 * Docs: https://api-docs.deepseek.com/zh-cn/guides/asr/
 */
data class DeepSeekAsrConfig(
    val apiKey: String,
    val endpoint: String = DEFAULT_ENDPOINT,
) : EngineConfig {
    companion object {
        const val DEFAULT_ENDPOINT = "https://api.deepseek.com/v1/tools/asr"
    }
}
