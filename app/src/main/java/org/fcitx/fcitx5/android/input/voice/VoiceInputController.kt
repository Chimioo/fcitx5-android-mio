/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright Chimioo
 */
// Created by Chimioo under LGPL-2.1 license
package org.fcitx.fcitx5.android.input.voice

import android.Manifest
import android.app.AlertDialog
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioRecord
import androidx.annotation.RequiresPermission
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import timber.log.Timber

class VoiceInputController(
    private val context: Context,
    private val service: FcitxInputMethodService,
    private val engine: SpeechRecognitionEngine
) {

    private val prefs = AppPrefs.getInstance()

    private val stateLock = Any()
    @Volatile private var activeSessionId: Long = 0L
    @Volatile private var running = false
    @Volatile private var stopping = false
    private var stableText: String = ""
    private var currentPartial: String = ""
    private var commitOnStop: Boolean = false
    @Volatile private var finalized: Boolean = false
    @Volatile private var lastShownText: String = ""
    @Volatile private var committedText: String = ""

    private val recorder: AudioRecorder = Pcm16kAudioRecorder()
    private var recordInstance: AudioRecord? = null
    private var recordingJob: Job? = null
    private var stopTimeoutDeferred: Deferred<Unit>? = null

    fun isRunning(): Boolean = running

    fun toggle() {
        when {
            stopping -> cancel()
            running -> stop()
            else -> start()
        }
    }

    fun start() {
        synchronized(stateLock) {
            if (running || stopping) return
        }

        if (engine.requiresPermission &&
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            service.showDialog(
                AlertDialog.Builder(context)
                    .setTitle(R.string.voice_permission_required)
                    .setMessage(R.string.voice_permission_required_message)
                    .setPositiveButton(android.R.string.ok, null)
                    .create()
            )
            return
        }

        val cfg = loadConfig() ?: run {
            service.showDialog(
                AlertDialog.Builder(context)
                    .setTitle(R.string.voice_input)
                    .setMessage(
                        "Missing voice engine configuration. Please fill required settings."
                    )
                    .setPositiveButton(android.R.string.ok, null)
                    .create()
            )
            return
        }
        service.finishComposing()
        stopTimeoutDeferred?.cancel()
        stopTimeoutDeferred = null
        val sessionId = synchronized(stateLock) {
            val id = ++activeSessionId
            running = true
            stopping = false
            stableText = ""
            currentPartial = ""
            commitOnStop = true
            finalized = false
            lastShownText = ""
            committedText = ""
            id
        }
        service.updateVoiceInputActive(true)
        service.updateVoiceInputStatus(VoiceInputUiState.Connecting)

        startAudioRecording(sessionId)

        engine.start(cfg) { event ->
            when (event) {
                is VoiceInputEvent.Started -> {
                    val shouldEmitListening = synchronized(stateLock) {
                        sessionId == activeSessionId && running && !stopping && !finalized
                    }
                    if (!shouldEmitListening) return@start
                    Timber.d("Voice input started")
                    service.updateVoiceInputStatus(VoiceInputUiState.Listening)
                }

                is VoiceInputEvent.Partial -> {
                    val partialText = synchronized(stateLock) {
                        if (sessionId != activeSessionId || !running || finalized) return@start
                        val fullText = event.text
                        currentPartial = fullText
                        lastShownText = fullText
                        service.updateVoiceInputStatus(VoiceInputUiState.Recognizing(fullText))
                        if (fullText.length > committedText.length &&
                            fullText.startsWith(committedText)
                        ) {
                            fullText.substring(committedText.length)
                        } else {
                            fullText
                        }
                    }
                    service.lifecycleScope.launch {
                        val stillActive = synchronized(stateLock) {
                            sessionId == activeSessionId && running && !finalized
                        }
                        if (!stillActive) return@launch
                        service.updateComposingFromExternal(partialText)
                    }
                }

                is VoiceInputEvent.Final -> {
                    val delta = synchronized(stateLock) {
                        if (sessionId != activeSessionId || !running || finalized) return@start
                        val finalText = event.text
                        stableText = if (finalText.startsWith(stableText)) {
                            finalText
                        } else {
                            stableText + finalText
                        }
                        currentPartial = ""
                        lastShownText = stableText
                        service.updateVoiceInputStatus(VoiceInputUiState.Recognizing(stableText))
                        if (stableText.length > committedText.length) {
                            val d = stableText.substring(committedText.length)
                            committedText = stableText
                            d
                        } else {
                            null
                        }
                    }
                    if (delta != null) {
                        service.lifecycleScope.launch {
                            service.commitText(delta, recordInConversation = true, pulseTwin = true)
                        }
                    }
                }

                is VoiceInputEvent.Error -> {
                    val handled = synchronized(stateLock) {
                        if (sessionId != activeSessionId || !running) return@start
                        running = false
                        stopping = false
                        finalized = true
                        commitOnStop = false
                        stableText = ""
                        currentPartial = ""
                        true
                    }
                    if (!handled) return@start
                    Timber.w("Voice input error: ${event.message}")
                    cancelStopTimeout()
                    stopRecording()
                    service.lifecycleScope.launch {
                        if (sessionId == activeSessionId) {
                            service.updateComposingFromExternal("")
                        }
                    }
                    service.updateVoiceInputActive(false)
                    service.updateVoiceInputStatus(VoiceInputUiState.Error(event.message))
                }

                is VoiceInputEvent.Stopped -> {
                    val deltaToCommit = synchronized(stateLock) {
                        if (sessionId != activeSessionId || !running) return@start
                        val delta = if (!finalized && commitOnStop) {
                            consumePendingCommitLocked()
                        } else {
                            null
                        }
                        stableText = ""
                        currentPartial = ""
                        commitOnStop = false
                        finalized = true
                        running = false
                        stopping = false
                        delta
                    }
                    cancelStopTimeout()
                    stopRecording()
                    service.lifecycleScope.launch {
                        if (deltaToCommit != null) {
                            service.commitText(deltaToCommit, recordInConversation = true, pulseTwin = true)
                        }
                        if (sessionId == activeSessionId) {
                            service.updateComposingFromExternal("")
                        }
                    }
                    service.updateVoiceInputActive(false)
                    service.updateVoiceInputStatus(VoiceInputUiState.Idle)
                }
            }
        }
    }

    fun stop() {
        if (engine.waitForFinalResultOnStop) {
            stopWaitingForFinalResult()
            return
        }
        val deltaToCommit = synchronized(stateLock) {
            if (!running || finalized) return
            finalized = true
            running = false
            stopping = false
            val delta = consumePendingCommitLocked()
            stableText = ""
            currentPartial = ""
            commitOnStop = false
            delta
        }
        stopRecording()
        service.updateVoiceInputActive(false)
        engine.stop()
        service.lifecycleScope.launch {
            if (deltaToCommit != null) {
                service.commitText(deltaToCommit, recordInConversation = true, pulseTwin = true)
            }
            service.updateComposingFromExternal("")
        }
        service.updateVoiceInputStatus(VoiceInputUiState.Idle)
        cancelStopTimeout()
    }

    private fun stopWaitingForFinalResult() {
        val sessionId: Long
        val statusText: String
        synchronized(stateLock) {
            if (!running || stopping || finalized) return
            stopping = true
            sessionId = activeSessionId
            statusText = lastShownText.ifBlank { context.getString(R.string.voice_recognizing) }
        }
        stopRecording()
        service.updateVoiceInputStatus(VoiceInputUiState.Recognizing(statusText))
        cancelStopTimeout()
        stopTimeoutDeferred = service.lifecycleScope.async {
            delay(engine.stopWaitTimeoutMs)
            val deltaToCommit = synchronized(stateLock) {
                if (sessionId != activeSessionId || !stopping || finalized) {
                    return@async
                }
                val delta = if (commitOnStop) consumePendingCommitLocked() else null
                stableText = ""
                currentPartial = ""
                commitOnStop = false
                finalized = true
                running = false
                stopping = false
                delta
            }
            stopTimeoutDeferred = null
            engine.cancel()
            if (deltaToCommit != null) {
                service.commitText(deltaToCommit, recordInConversation = true, pulseTwin = true)
            }
            if (sessionId == activeSessionId) {
                service.updateComposingFromExternal("")
            }
            service.updateVoiceInputActive(false)
            service.updateVoiceInputStatus(VoiceInputUiState.Idle)
        }
        engine.stop()
    }

    fun cancel() {
        val shouldCancel = synchronized(stateLock) {
            if ((!running && !stopping) || finalized) return
            activeSessionId++
            running = false
            stopping = false
            finalized = true
            commitOnStop = false
            stableText = ""
            currentPartial = ""
            true
        }
        if (!shouldCancel) return
        cancelStopTimeout()
        stopRecording()
        engine.cancel()
        service.updateVoiceInputActive(false)
        service.lifecycleScope.launch {
            service.updateComposingFromExternal("")
        }
        service.updateVoiceInputStatus(VoiceInputUiState.Idle)
    }

    fun onPanelHidden() {
        cancel()
    }

    private fun consumePendingCommitLocked(): String? {
        val text = lastShownText.ifBlank { stableText + currentPartial }
        return if (text.length > committedText.length) {
            val delta = text.substring(committedText.length)
            committedText = text
            delta
        } else {
            null
        }
    }

    private fun cancelStopTimeout() {
        stopTimeoutDeferred?.cancel()
        stopTimeoutDeferred = null
    }


    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    private fun startAudioRecording(sessionId: Long) {
        if (!running || stopping) return
        recordingJob = service.lifecycleScope.launch(Dispatchers.IO) {
            try {
                val record = recorder.start()
                recordInstance = record
                val buf = ByteArray(recorder.bytesPerChunk)
                Timber.d("Audio recording started, buffer size=%d", buf.size)

                while (isActive && sessionId == activeSessionId && running && !stopping) {
                    val bytesRead = record.read(buf, 0, buf.size)
                    if (bytesRead > 0 && sessionId == activeSessionId && running && !stopping) {
                        val chunk = if (bytesRead == buf.size) buf else buf.copyOf(bytesRead)
                        engine.sendAudio(chunk)
                    }
                }
            } catch (e: CancellationException) {
            } catch (e: Exception) {
                Timber.e(e, "Audio recording error")
            } finally {
                Timber.d("Audio recording stopped")
                val r = recordInstance
                recordInstance = null
                if (r != null) {
                    try {
                        r.stop()
                    } catch (_: Exception) {
                    }
                    try {
                        r.release()
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    private fun stopRecording() {
        recordingJob?.cancel()
        recordingJob = null
        val r = recordInstance
        recordInstance = null
        if (r != null) {
            try {
                r.stop()
            } catch (_: Exception) {
            }
            try {
                r.release()
            } catch (_: Exception) {
            }
        }
    }


    private fun loadConfig(): EngineConfig? {
        val sp = PreferenceManager.getDefaultSharedPreferences(context)
        return engine.loadConfig(sp)
    }
}
