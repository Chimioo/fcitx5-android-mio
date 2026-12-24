/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.voice.engines.deepseek

import android.content.SharedPreferences
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.input.voice.EngineConfig
import org.fcitx.fcitx5.android.input.voice.SpeechRecognitionEngine
import org.fcitx.fcitx5.android.input.voice.VoiceInputEvent
import timber.log.Timber
import java.util.concurrent.atomic.AtomicBoolean

/**
 * DeepSeek Speech to Text (non-streaming WAV upload) engine.
 */
class DeepSeekAsrSpeechEngine : SpeechRecognitionEngine {

    override val id: String = "deepseek_asr"
    override val displayNameRes: Int = R.string.voice_engine_deepseek_asr
    override val requiresPermission: Boolean = true
    override val waitForFinalResultOnStop: Boolean = true
    override val stopWaitTimeoutMs: Long = 65_000L

    override val preferenceKeys: List<String> = listOf(
        "deepseek_asr_api_key",
    )

    override fun loadConfig(sp: SharedPreferences): DeepSeekAsrConfig? {
        val apiKey = sp.getString("deepseek_asr_api_key", "")?.trim().orEmpty()
        if (apiKey.isBlank()) return null
        return DeepSeekAsrConfig(apiKey = apiKey)
    }

    private var client: DeepSeekAsrClient? = null
    private val isRunning = AtomicBoolean(false)

    override fun start(config: EngineConfig, onEvent: (VoiceInputEvent) -> Unit) {
        if (!isRunning.compareAndSet(false, true)) {
            Timber.w("DeepSeekAsrSpeechEngine: start() while already running, ignoring")
            return
        }

        val deepSeekConfig = config as? DeepSeekAsrConfig
            ?: run {
                isRunning.set(false)
                throw IllegalArgumentException("DeepSeekAsrSpeechEngine requires DeepSeekAsrConfig")
            }

        client?.cancel()
        val newClient = DeepSeekAsrClient()
        client = newClient

        newClient.start(deepSeekConfig) { event ->
            if (client !== newClient) {
                Timber.d("DeepSeekAsrSpeechEngine: dropping stale event: %s", event)
                return@start
            }

            val mapped: VoiceInputEvent = when (event) {
                is DeepSeekAsrClient.Event.Started -> VoiceInputEvent.Started
                is DeepSeekAsrClient.Event.Final -> VoiceInputEvent.Final(event.text)
                is DeepSeekAsrClient.Event.Error -> {
                    isRunning.set(false)
                    Timber.w("DeepSeekAsrSpeechEngine: error [%s] %s", event.code, event.message)
                    VoiceInputEvent.Error(event.message)
                }
                is DeepSeekAsrClient.Event.Stopped -> {
                    isRunning.set(false)
                    VoiceInputEvent.Stopped
                }
            }

            onEvent(mapped)
        }
    }

    override fun sendAudio(pcmData: ByteArray) {
        if (!isRunning.get()) return
        client?.appendAudio(pcmData)
    }

    override fun stop() {
        if (!isRunning.compareAndSet(true, false)) return
        client?.stopAndRecognize()
    }

    override fun cancel() {
        isRunning.set(false)
        val current = client
        client = null
        current?.cancel()
    }
}
