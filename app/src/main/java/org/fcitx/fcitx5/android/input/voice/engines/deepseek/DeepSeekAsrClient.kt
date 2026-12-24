/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.voice.engines.deepseek

import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import timber.log.Timber
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Non-streaming HTTP client for DeepSeek Speech to Text API (`POST /v1/tools/asr`).
 * Records 16 kHz mono 16-bit PCM into a bounded buffer (max 120s), then uploads it
 * as a single multipart WAV file when stopped (or when reaching the 120s limit).
 */
class DeepSeekAsrClient(
    private val httpClient: OkHttpClient = defaultHttpClient,
) {

    sealed class Event {
        data object Started : Event()
        data class Final(val text: String) : Event()
        data class Error(val code: String, val message: String) : Event()
        data object Stopped : Event()
    }

    private companion object {
        val WAV_MEDIA_TYPE = "audio/wav".toMediaType()

        val defaultHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(60, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .callTimeout(60, TimeUnit.SECONDS)
                .build()
        }
    }

    private val lock = Any()
    private val isCancelled = AtomicBoolean(false)

    private var activeConfig: DeepSeekAsrConfig? = null
    private var onEvent: ((Event) -> Unit)? = null
    private var pcmBuffer = ByteArrayOutputStream()
    private var uploaded = false
    private var activeCall: Call? = null

    fun start(config: DeepSeekAsrConfig, onEvent: (Event) -> Unit) {
        synchronized(lock) {
            resetLocked()
            this.activeConfig = config
            this.onEvent = onEvent
        }
        emit(Event.Started)
    }

    fun appendAudio(pcmData: ByteArray) {
        if (pcmData.isEmpty()) return
        var reachedCap = false
        synchronized(lock) {
            if (isCancelled.get() || uploaded) return
            val remaining = DeepSeekAsrProtocol.MAX_PCM_BYTES - pcmBuffer.size()
            if (remaining <= 0) {
                reachedCap = true
            } else {
                val toWrite = minOf(remaining, pcmData.size)
                pcmBuffer.write(pcmData, 0, toWrite)
                if (pcmBuffer.size() >= DeepSeekAsrProtocol.MAX_PCM_BYTES) {
                    reachedCap = true
                }
            }
        }
        if (reachedCap) {
            stopAndRecognize()
        }
    }

    fun stopAndRecognize() {
        val config: DeepSeekAsrConfig
        val pcmBytes: ByteArray
        synchronized(lock) {
            if (isCancelled.get() || uploaded) return
            uploaded = true
            config = activeConfig ?: run {
                emit(Event.Stopped)
                return
            }
            pcmBytes = pcmBuffer.toByteArray()
            pcmBuffer = ByteArrayOutputStream()
        }

        if (pcmBytes.isEmpty()) {
            emit(Event.Stopped)
            return
        }

        val wavBytes = DeepSeekAsrProtocol.wrapPcmAsWav(pcmBytes)
        if (wavBytes.size > DeepSeekAsrProtocol.MAX_FILE_BYTES) {
            emit(Event.Error("HTTP_413", "Audio file exceeds 8 MiB"))
            emit(Event.Stopped)
            return
        }

        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", "speech.wav", wavBytes.toRequestBody(WAV_MEDIA_TYPE))
            .build()

        val request = Request.Builder()
            .url(config.endpoint)
            .header("Authorization", "Bearer ${config.apiKey}")
            .post(body)
            .build()

        val call = httpClient.newCall(request)
        synchronized(lock) {
            if (isCancelled.get()) {
                call.cancel()
                return
            }
            activeCall = call
        }

        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                synchronized(lock) {
                    if (activeCall === call) activeCall = null
                }
                if (isCancelled.get() || call.isCanceled()) return
                Timber.e(e, "DeepSeekAsr: HTTP request failed")
                emit(Event.Error("HTTP_FAILURE", e.message ?: "Network error"))
                emit(Event.Stopped)
            }

            override fun onResponse(call: Call, response: Response) {
                synchronized(lock) {
                    if (activeCall === call) activeCall = null
                }
                response.use { resp ->
                    if (isCancelled.get()) return
                    val respBody = try {
                        resp.body?.string()
                    } catch (e: IOException) {
                        Timber.e(e, "DeepSeekAsr: failed to read response body")
                        emit(Event.Error("READ_ERROR", e.message ?: "Failed to read response"))
                        emit(Event.Stopped)
                        return
                    }

                    if (!resp.isSuccessful) {
                        val msg = DeepSeekAsrProtocol.formatHttpError(resp.code, respBody)
                        Timber.w("DeepSeekAsr: %s", msg)
                        emit(Event.Error("HTTP_${resp.code}", msg))
                        emit(Event.Stopped)
                        return
                    }

                    val text = try {
                        DeepSeekAsrProtocol.parseTranscript(respBody.orEmpty())
                    } catch (e: Exception) {
                        Timber.e(e, "DeepSeekAsr: failed to parse response JSON")
                        emit(Event.Error("PARSE_ERROR", e.message ?: "Invalid response JSON"))
                        emit(Event.Stopped)
                        return
                    }

                    if (text.isNotEmpty()) {
                        emit(Event.Final(text))
                    }
                    emit(Event.Stopped)
                }
            }
        })
    }

    fun cancel() {
        val callToCancel: Call?
        synchronized(lock) {
            isCancelled.set(true)
            uploaded = true
            onEvent = null
            pcmBuffer = ByteArrayOutputStream()
            callToCancel = activeCall
            activeCall = null
        }
        callToCancel?.cancel()
    }

    private fun resetLocked() {
        activeCall?.cancel()
        activeCall = null
        isCancelled.set(false)
        uploaded = false
        activeConfig = null
        onEvent = null
        pcmBuffer = ByteArrayOutputStream()
    }

    private fun emit(event: Event) {
        val callback = synchronized(lock) {
            if (isCancelled.get()) null else onEvent
        }
        callback?.invoke(event)
    }
}
