/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.voice.engines.deepseek

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

internal object DeepSeekAsrProtocol {

    const val SAMPLE_RATE_HZ = 16000
    const val CHANNELS = 1
    const val BITS_PER_SAMPLE = 16
    const val MAX_DURATION_SECONDS = 120
    const val MAX_PCM_BYTES = SAMPLE_RATE_HZ * CHANNELS * (BITS_PER_SAMPLE / 8) * MAX_DURATION_SECONDS
    const val MAX_FILE_BYTES = 8 * 1024 * 1024 // 8 MiB
    const val WAV_HEADER_BYTES = 44

    private val json = Json {
        ignoreUnknownKeys = true
    }

    /**
     * Wraps raw little-endian signed 16-bit PCM bytes into a standard RIFF/WAVE container.
     */
    fun wrapPcmAsWav(
        pcmData: ByteArray,
        sampleRate: Int = SAMPLE_RATE_HZ,
        channels: Int = CHANNELS,
        bitsPerSample: Int = BITS_PER_SAMPLE,
    ): ByteArray {
        val bytesPerSample = bitsPerSample / 8
        val blockAlign = channels * bytesPerSample
        val alignedLength = if (blockAlign > 0) pcmData.size - (pcmData.size % blockAlign) else pcmData.size
        val byteRate = sampleRate * blockAlign
        val riffChunkSize = 36 + alignedLength

        val wav = ByteArray(WAV_HEADER_BYTES + alignedLength)
        writeAscii(wav, 0, "RIFF")
        writeIntLE(wav, 4, riffChunkSize)
        writeAscii(wav, 8, "WAVE")
        writeAscii(wav, 12, "fmt ")
        writeIntLE(wav, 16, 16) // PCM subchunk size
        writeShortLE(wav, 20, 1) // AudioFormat = 1 (PCM)
        writeShortLE(wav, 22, channels)
        writeIntLE(wav, 24, sampleRate)
        writeIntLE(wav, 28, byteRate)
        writeShortLE(wav, 32, blockAlign)
        writeShortLE(wav, 34, bitsPerSample)
        writeAscii(wav, 36, "data")
        writeIntLE(wav, 40, alignedLength)
        if (alignedLength > 0) {
            System.arraycopy(pcmData, 0, wav, WAV_HEADER_BYTES, alignedLength)
        }
        return wav
    }

    fun parseTranscript(rawJson: String): String {
        val root = json.parseToJsonElement(rawJson).jsonObject
        return (root["text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    }

    fun formatHttpError(statusCode: Int, responseBody: String?): String {
        val extracted = extractErrorMessage(responseBody)
        if (!extracted.isNullOrBlank()) {
            return "HTTP $statusCode: $extracted"
        }
        val fallback = when (statusCode) {
            400 -> "Invalid audio format or missing file field"
            401, 403 -> "Authentication failed"
            408 -> "Upload timeout"
            413 -> "Audio file exceeds 8 MiB"
            429 -> "Too many concurrent requests"
            503 -> "Service busy, please retry later"
            504 -> "Recognition timeout"
            else -> "Request failed"
        }
        return "HTTP $statusCode: $fallback"
    }

    private fun extractErrorMessage(responseBody: String?): String? {
        if (responseBody.isNullOrBlank()) return null
        return try {
            val root = json.parseToJsonElement(responseBody).jsonObject
            val nested = (root["error"] as? JsonObject)
                ?.let { it["message"] as? JsonPrimitive }
                ?.contentOrNull
            nested
                ?: (root["message"] as? JsonPrimitive)?.contentOrNull
                ?: (root["detail"] as? JsonPrimitive)?.contentOrNull
        } catch (_: Exception) {
            null
        }
    }

    private fun writeAscii(dst: ByteArray, offset: Int, text: String) {
        for (i in text.indices) {
            dst[offset + i] = text[i].code.toByte()
        }
    }

    private fun writeShortLE(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value and 0xFF).toByte()
        dst[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun writeIntLE(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value and 0xFF).toByte()
        dst[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        dst[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        dst[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }
}
