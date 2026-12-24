/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.voice.engines.qwen

import android.content.SharedPreferences
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.input.voice.EngineConfig
import org.fcitx.fcitx5.android.input.voice.SpeechRecognitionEngine
import org.fcitx.fcitx5.android.input.voice.VoiceInputEvent
import timber.log.Timber
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Alibaba Cloud Model Studio Qwen-Audio-ASR-Message streaming ASR engine.
 */
class QwenAsrSpeechEngine : SpeechRecognitionEngine {

    override val id: String = "qwen_asr"
    override val displayNameRes: Int = R.string.voice_engine_qwen_asr
    override val requiresPermission: Boolean = true
    override val waitForFinalResultOnStop: Boolean = true
    override val stopWaitTimeoutMs: Long = 10_000L

    override val preferenceKeys: List<String> = listOf(
        "qwen_asr_api_key",
        "qwen_asr_workspace_id",
        "qwen_asr_region",
        "qwen_asr_model",
        "qwen_asr_endpoint",
        "qwen_asr_intermediate_result",
        "qwen_asr_disfluency_removal",
        "qwen_asr_keep_dialect",
        "qwen_asr_language_hints",
    )

    override fun loadConfig(sp: SharedPreferences): QwenAsrConfig? {
        val apiKey = sp.getString("qwen_asr_api_key", "")?.trim().orEmpty()
        val workspaceId = sp.getString("qwen_asr_workspace_id", "")?.trim().orEmpty()
        val region = QwenAsrRegion.fromCode(sp.getString("qwen_asr_region", QwenAsrRegion.CN_BEIJING.code))
        val model = sp.getString("qwen_asr_model", QwenAsrConfig.DEFAULT_MODEL)
            ?.trim().orEmpty().ifBlank { QwenAsrConfig.DEFAULT_MODEL }
        val endpoint = sp.getString("qwen_asr_endpoint", "")?.trim().orEmpty()
        val intermediateResult = sp.getBoolean("qwen_asr_intermediate_result", true)
        val disfluencyRemoval = sp.getBoolean("qwen_asr_disfluency_removal", false)
        val keepDialect = sp.getBoolean("qwen_asr_keep_dialect", false)
        val languageHints = QwenAsrProtocol.parseLanguageHints(sp.getString("qwen_asr_language_hints", ""))

        if (apiKey.isBlank()) return null

        val cfg = QwenAsrConfig(
            apiKey = apiKey,
            workspaceId = workspaceId,
            region = region,
            model = model,
            endpoint = endpoint,
            intermediateResultEnabled = intermediateResult,
            disfluencyRemovalEnabled = disfluencyRemoval,
            keepDialect = keepDialect,
            languageHints = languageHints,
        )
        return if (QwenAsrProtocol.resolveEndpointUrl(cfg) != null) cfg else null
    }

    private var client: QwenAsrWebSocketClient? = null
    private val isRunning = AtomicBoolean(false)

    override fun start(config: EngineConfig, onEvent: (VoiceInputEvent) -> Unit) {
        if (!isRunning.compareAndSet(false, true)) {
            Timber.w("QwenAsrSpeechEngine: start() while already running, ignoring")
            return
        }

        val qwenConfig = config as? QwenAsrConfig
            ?: run {
                isRunning.set(false)
                throw IllegalArgumentException("QwenAsrSpeechEngine requires QwenAsrConfig")
            }

        client?.cancel { }
        val newClient = QwenAsrWebSocketClient()
        client = newClient

        newClient.start(qwenConfig) { event ->
            if (client !== newClient) {
                Timber.d("QwenAsrSpeechEngine: dropping stale event: %s", event)
                return@start
            }

            val mapped: VoiceInputEvent = when (event) {
                is QwenAsrWebSocketClient.Event.Started -> VoiceInputEvent.Started
                is QwenAsrWebSocketClient.Event.Partial -> VoiceInputEvent.Partial(event.text)
                is QwenAsrWebSocketClient.Event.Final -> VoiceInputEvent.Final(event.text)
                is QwenAsrWebSocketClient.Event.Error -> {
                    isRunning.set(false)
                    Timber.w("QwenAsrSpeechEngine: error [%s] %s", event.code, event.message)
                    VoiceInputEvent.Error("${event.code}: ${event.message}")
                }
                is QwenAsrWebSocketClient.Event.Stopped -> {
                    isRunning.set(false)
                    VoiceInputEvent.Stopped
                }
            }

            onEvent(mapped)
        }
    }

    override fun sendAudio(pcmData: ByteArray) {
        if (!isRunning.get()) return
        client?.sendAudioFrame(pcmData)
    }

    override fun stop() {
        if (!isRunning.compareAndSet(true, false)) return
        client?.stop()
    }

    override fun cancel() {
        isRunning.set(false)
        val current = client
        client = null
        current?.cancel { }
    }
}
