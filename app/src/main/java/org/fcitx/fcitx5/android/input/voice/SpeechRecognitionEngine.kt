/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright Chimioo
 */
// Created by Chimioo under LGPL-2.1 license
package org.fcitx.fcitx5.android.input.voice

import android.content.SharedPreferences

interface SpeechRecognitionEngine {
    val id: String
    @get:androidx.annotation.StringRes val displayNameRes: Int
    val requiresPermission: Boolean
        get() = true

    /**
     * Whether [VoiceInputController.stop] should keep accepting events after stopping
     * audio capture until the engine emits [VoiceInputEvent.Stopped] or
     * [VoiceInputEvent.Error], or [stopWaitTimeoutMs] elapses.
     */
    val waitForFinalResultOnStop: Boolean
        get() = false

    val stopWaitTimeoutMs: Long
        get() = 10_000L

    val preferenceKeys: List<String>


    fun loadConfig(sp: SharedPreferences): EngineConfig?

    fun start(config: EngineConfig, onEvent: (VoiceInputEvent) -> Unit)


    fun sendAudio(pcmData: ByteArray)

    fun stop()
    fun cancel()
}

interface EngineConfig
