/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.voice.engines.qwen

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import timber.log.Timber
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * WebSocket client for Alibaba Cloud Model Studio Qwen-Audio-ASR-Message.
 *
 * Lifecycle:
 * 1. Connect with Authorization: Bearer <apiKey>.
 * 2. In onOpen, send run-task (no audio).
 * 3. Buffer PCM audio until task-started arrives, then flush buffered audio in ~100 ms frames.
 * 4. Stream live PCM chunks and emit sentence-scoped Partial/Final transcripts.
 * 5. On stop(), flush remaining audio and send finish-task; wait for task-finished.
 */
class QwenAsrWebSocketClient(
    private val httpClient: OkHttpClient = defaultHttpClient,
) {

    sealed class Event {
        data object Started : Event()
        data class Partial(val text: String) : Event()
        data class Final(val text: String) : Event()
        data class Error(val code: String, val message: String) : Event()
        data object Stopped : Event()
    }

    private companion object {
        const val MAX_PENDING_BYTES = 16000 * 2 * 15 // 15s cap before task-started

        val defaultHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .build()
        }
    }

    private val lock = Any()
    private val isCancelled = AtomicBoolean(false)
    private val isFinished = AtomicBoolean(false)

    private var webSocket: WebSocket? = null
    private var activeConfig: QwenAsrConfig? = null
    private var onEvent: ((Event) -> Unit)? = null
    private var taskId: String = ""
    private var taskStarted: Boolean = false
    private var stopRequested: Boolean = false
    private var finishSent: Boolean = false

    private var pendingBuffer = ByteArrayOutputStream()
    private val sendBuffer = ByteArrayOutputStream()
    private val finalizedSentenceIds = mutableSetOf<Int>()
    private val committedText = StringBuilder()

    fun start(config: QwenAsrConfig, onEvent: (Event) -> Unit) {
        val url = QwenAsrProtocol.resolveEndpointUrl(config)
        if (url == null) {
            onEvent(Event.Error("INVALID_ENDPOINT", "Invalid Qwen ASR endpoint or workspace ID"))
            onEvent(Event.Stopped)
            return
        }

        val newTaskId = UUID.randomUUID().toString()
        synchronized(lock) {
            resetLocked()
            this.activeConfig = config
            this.onEvent = onEvent
            this.taskId = newTaskId
        }

        val requestBuilder = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${config.apiKey}")
        if (config.endpoint.isNotBlank() && config.workspaceId.isNotBlank()) {
            requestBuilder.header("X-DashScope-WorkSpace", config.workspaceId.trim())
        }

        val ws = httpClient.newWebSocket(requestBuilder.build(), createListener(newTaskId))
        synchronized(lock) {
            if (!isCancelled.get() && taskId == newTaskId) {
                webSocket = ws
            } else {
                ws.close(1000, "cancelled")
            }
        }
    }

    fun sendAudioFrame(pcmData: ByteArray) {
        if (pcmData.isEmpty()) return
        synchronized(lock) {
            if (isCancelled.get() || isFinished.get() || stopRequested || finishSent) return
            if (!taskStarted) {
                appendPendingLocked(pcmData)
                return
            }
            val ws = webSocket ?: return
            sendBuffer.write(pcmData)
            flushSendBufferLocked(ws, flushTail = false)
        }
    }

    fun stop() {
        var emitImmediateStopped = false
        synchronized(lock) {
            if (isCancelled.get() || isFinished.get() || finishSent) return
            stopRequested = true
            if (!taskStarted) {
                if (pendingBuffer.size() == 0) {
                    isFinished.set(true)
                    val ws = webSocket
                    webSocket = null
                    ws?.close(1000, "stopped before audio")
                    emitImmediateStopped = true
                }
                // Otherwise wait for task-started so buffered short speech is flushed before finish-task.
            } else {
                val ws = webSocket ?: run {
                    isFinished.set(true)
                    emitImmediateStopped = true
                    return@synchronized
                }
                flushSendBufferLocked(ws, flushTail = true)
                sendFinishTaskLocked(ws)
            }
        }
        if (emitImmediateStopped) {
            emit(Event.Stopped)
        }
    }

    fun cancel(onDone: () -> Unit) {
        val wsToClose: WebSocket?
        synchronized(lock) {
            isCancelled.set(true)
            isFinished.set(true)
            onEvent = null
            pendingBuffer.reset()
            sendBuffer.reset()
            wsToClose = webSocket
            webSocket = null
        }
        wsToClose?.close(1000, "cancelled")
        onDone()
    }

    private fun resetLocked() {
        webSocket?.close(1000, "reset")
        webSocket = null
        isCancelled.set(false)
        isFinished.set(false)
        activeConfig = null
        onEvent = null
        taskId = ""
        taskStarted = false
        stopRequested = false
        finishSent = false
        pendingBuffer.reset()
        sendBuffer.reset()
        finalizedSentenceIds.clear()
        committedText.clear()
    }

    private fun appendPendingLocked(pcmData: ByteArray) {
        if (pcmData.size >= MAX_PENDING_BYTES) {
            pendingBuffer.reset()
            pendingBuffer.write(pcmData, pcmData.size - MAX_PENDING_BYTES, MAX_PENDING_BYTES)
            return
        }
        val overflow = pendingBuffer.size() + pcmData.size - MAX_PENDING_BYTES
        if (overflow > 0) {
            val existing = pendingBuffer.toByteArray()
            pendingBuffer.reset()
            pendingBuffer.write(existing, overflow, existing.size - overflow)
        }
        pendingBuffer.write(pcmData)
    }

    private fun flushSendBufferLocked(ws: WebSocket, flushTail: Boolean) {
        val chunkSize = QwenAsrProtocol.TARGET_CHUNK_BYTES
        val data = sendBuffer.toByteArray()
        var offset = 0
        while (data.size - offset >= chunkSize) {
            ws.send(data.copyOfRange(offset, offset + chunkSize).toByteString())
            offset += chunkSize
        }
        sendBuffer.reset()
        val remaining = data.size - offset
        if (remaining > 0) {
            if (flushTail) {
                ws.send(data.copyOfRange(offset, data.size).toByteString())
            } else {
                sendBuffer.write(data, offset, remaining)
            }
        }
    }

    private fun sendFinishTaskLocked(ws: WebSocket) {
        if (finishSent) return
        finishSent = true
        val payload = QwenAsrProtocol.buildFinishTaskMessage(taskId)
        ws.send(payload)
        Timber.d("QwenAsr: finish-task sent (taskId=%s)", taskId)
    }

    private fun createListener(sessionTaskId: String) = object : WebSocketListener() {

        override fun onOpen(webSocket: WebSocket, response: Response) {
            val runTaskPayload: String?
            synchronized(lock) {
                if (isCancelled.get() || isFinished.get() || taskId != sessionTaskId) return
                val cfg = activeConfig ?: return
                runTaskPayload = QwenAsrProtocol.buildRunTaskMessage(sessionTaskId, cfg)
                webSocket.send(runTaskPayload)
            }
            Timber.d("QwenAsr: WebSocket opened, run-task sent (taskId=%s)", sessionTaskId)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            synchronized(lock) {
                if (isCancelled.get() || isFinished.get() || taskId != sessionTaskId) return
            }
            handleMessage(webSocket, sessionTaskId, text)
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            Timber.w("QwenAsr: received unexpected binary message (%d bytes)", bytes.size)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val shouldEmit = synchronized(lock) {
                if (isCancelled.get() || taskId != sessionTaskId || !isFinished.compareAndSet(false, true)) {
                    false
                } else {
                    this@QwenAsrWebSocketClient.webSocket = null
                    true
                }
            }
            if (!shouldEmit) return
            val code = response?.code?.let { "HTTP_$it" } ?: "WS_FAILURE"
            val msg = if (response != null) {
                "HTTP ${response.code}: ${response.message.ifBlank { t.message ?: "Handshake failed" }}"
            } else {
                t.message ?: "Unknown WebSocket error"
            }
            Timber.e(t, "QwenAsr: WebSocket failure (%s)", code)
            emit(Event.Error(code, msg))
            emit(Event.Stopped)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            val shouldEmitError: Boolean
            val shouldEmitStopped: Boolean
            synchronized(lock) {
                Timber.d("QwenAsr: WebSocket closed (code=%d reason=%s)", code, reason)
                if (isCancelled.get() || taskId != sessionTaskId || !isFinished.compareAndSet(false, true)) {
                    return
                }
                this@QwenAsrWebSocketClient.webSocket = null
                shouldEmitError = code != 1000
                shouldEmitStopped = true
            }
            if (shouldEmitError) {
                emit(Event.Error("WS_CLOSED_$code", reason.ifBlank { "WebSocket closed ($code)" }))
            }
            if (shouldEmitStopped) {
                emit(Event.Stopped)
            }
        }
    }

    private fun handleMessage(ws: WebSocket, sessionTaskId: String, rawJson: String) {
        Timber.v("QwenAsr: <<< %s", rawJson)
        val parsed = try {
            QwenAsrProtocol.parseServerEvent(rawJson)
        } catch (e: Exception) {
            Timber.e(e, "QwenAsr: failed to parse server event")
            return
        }

        when (parsed) {
            is QwenAsrProtocol.ServerEvent.TaskStarted -> {
                var emitStarted = false
                synchronized(lock) {
                    if (isCancelled.get() || isFinished.get() || taskId != sessionTaskId) return
                    taskStarted = true
                    if (pendingBuffer.size() > 0) {
                        sendBuffer.write(pendingBuffer.toByteArray())
                        pendingBuffer.reset()
                    }
                    if (stopRequested) {
                        flushSendBufferLocked(ws, flushTail = true)
                        sendFinishTaskLocked(ws)
                    } else {
                        flushSendBufferLocked(ws, flushTail = false)
                        emitStarted = true
                    }
                }
                if (emitStarted) {
                    emit(Event.Started)
                }
            }

            is QwenAsrProtocol.ServerEvent.ResultGenerated -> {
                val eventToEmit: Event? = synchronized(lock) {
                    if (isCancelled.get() || isFinished.get() || taskId != sessionTaskId) return
                    if (parsed.heartbeat || parsed.sentenceId == 0) return@synchronized null
                    if (parsed.sentenceBegin && parsed.text.isEmpty() && !parsed.sentenceEnd) {
                        return@synchronized null
                    }
                    if (parsed.sentenceEnd) {
                        if (parsed.sentenceId > 0 && !finalizedSentenceIds.add(parsed.sentenceId)) {
                            return@synchronized null
                        }
                        if (parsed.text.isEmpty()) return@synchronized null
                        committedText.append(parsed.text)
                        Event.Final(committedText.toString())
                    } else {
                        if (parsed.sentenceId > 0 && parsed.sentenceId in finalizedSentenceIds) {
                            return@synchronized null
                        }
                        if (parsed.text.isEmpty()) return@synchronized null
                        Event.Partial(committedText.toString() + parsed.text)
                    }
                }
                eventToEmit?.let { emit(it) }
            }

            is QwenAsrProtocol.ServerEvent.TaskFinished -> {
                val shouldFinish = synchronized(lock) {
                    if (isCancelled.get() || taskId != sessionTaskId || !isFinished.compareAndSet(false, true)) {
                        false
                    } else {
                        webSocket = null
                        true
                    }
                }
                if (!shouldFinish) return
                Timber.d("QwenAsr: task-finished (taskId=%s)", sessionTaskId)
                ws.close(1000, "task finished")
                emit(Event.Stopped)
            }

            is QwenAsrProtocol.ServerEvent.TaskFailed -> {
                val shouldFail = synchronized(lock) {
                    if (isCancelled.get() || taskId != sessionTaskId || !isFinished.compareAndSet(false, true)) {
                        false
                    } else {
                        webSocket = null
                        true
                    }
                }
                if (!shouldFail) return
                Timber.w("QwenAsr: task-failed [%s] %s", parsed.errorCode, parsed.errorMessage)
                ws.close(1000, "task failed")
                emit(Event.Error(parsed.errorCode, parsed.errorMessage))
                emit(Event.Stopped)
            }

            is QwenAsrProtocol.ServerEvent.Unknown -> {
                Timber.d("QwenAsr: ignoring unknown/incomplete event=%s", parsed.event)
            }
        }
    }

    private fun emit(event: Event) {
        val callback = synchronized(lock) {
            if (isCancelled.get()) null else onEvent
        }
        callback?.invoke(event)
    }
}
