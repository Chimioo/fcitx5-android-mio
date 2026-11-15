/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.clipboard.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

object SyncClipboardClient {

    data class Config(
        val serverUrl: String,
        val username: String,
        val password: String
    ) {
        val normalizedBaseUrl: String
            get() = serverUrl.trim().trimEnd('/')
    }

    sealed class PullResult {
        data class Text(
            val text: String,
            val hash: String,
            val syncedAt: String?
        ) : PullResult()

        data class UnsupportedType(val type: String) : PullResult()
        data object Empty : PullResult()
    }

    class SyncClipboardException(message: String, cause: Throwable? = null) :
        Exception(message, cause)

    @OptIn(ExperimentalSerializationApi::class)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    private fun buildUrl(baseUrl: String, vararg pathSegments: String): okhttp3.HttpUrl {
        val parsed = baseUrl.toHttpUrlOrNull()
            ?: throw SyncClipboardException("Invalid server URL: $baseUrl")
        return parsed.newBuilder().apply {
            for (segment in pathSegments) {
                addPathSegment(segment)
            }
        }.build()
    }

    private fun Request.Builder.applyAuth(config: Config): Request.Builder {
        if (config.username.isNotEmpty() || config.password.isNotEmpty()) {
            header("Authorization", Credentials.basic(config.username, config.password, Charsets.UTF_8))
        }
        return this
    }

    private fun formatIso8601WithOffset(date: Date = Date()): String {
        val raw = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).format(date)
        return if (raw.length >= 5) {
            raw.substring(0, raw.length - 2) + ":" + raw.substring(raw.length - 2)
        } else {
            raw
        }
    }

    suspend fun testConnection(config: Config): Result<SyncClipboardProfile?> =
        withContext(Dispatchers.IO) {
            runCatching {
                val baseUrl = config.normalizedBaseUrl
                if (baseUrl.isEmpty()) {
                    throw SyncClipboardException("Server URL is empty")
                }
                val url = buildUrl(baseUrl, "SyncClipboard.json")
                val request = Request.Builder()
                    .url(url)
                    .get()
                    .applyAuth(config)
                    .build()
                httpClient.newCall(request).execute().use { response ->
                    when {
                        response.code == 404 -> null
                        response.code == 401 || response.code == 403 ->
                            throw SyncClipboardException("Authentication failed (HTTP ${response.code})")
                        !response.isSuccessful ->
                            throw SyncClipboardException("HTTP ${response.code}: ${response.message}")
                        else -> {
                            val body = response.body?.string().orEmpty()
                            if (body.isBlank()) null
                            else json.decodeFromString(SyncClipboardProfile.serializer(), body)
                        }
                    }
                }
            }
        }

    suspend fun pull(config: Config): Result<PullResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val baseUrl = config.normalizedBaseUrl
                if (baseUrl.isEmpty()) {
                    throw SyncClipboardException("Server URL is empty")
                }
                val profileUrl = buildUrl(baseUrl, "SyncClipboard.json")
                val profileRequest = Request.Builder()
                    .url(profileUrl)
                    .get()
                    .applyAuth(config)
                    .build()

                val profile = httpClient.newCall(profileRequest).execute().use { response ->
                    when {
                        response.code == 404 -> return@runCatching PullResult.Empty
                        response.code == 401 || response.code == 403 ->
                            throw SyncClipboardException("Authentication failed (HTTP ${response.code})")
                        !response.isSuccessful ->
                            throw SyncClipboardException("HTTP ${response.code}: ${response.message}")
                        else -> {
                            val body = response.body?.string().orEmpty()
                            if (body.isBlank()) return@runCatching PullResult.Empty
                            json.decodeFromString(SyncClipboardProfile.serializer(), body)
                        }
                    }
                }

                if (!profile.type.equals("Text", ignoreCase = true)) {
                    return@runCatching PullResult.UnsupportedType(profile.type)
                }

                val fullText = if (profile.hasData && !profile.dataName.isNullOrBlank()) {
                    val dataUrl = buildUrl(baseUrl, "file", profile.dataName)
                    val dataRequest = Request.Builder()
                        .url(dataUrl)
                        .get()
                        .applyAuth(config)
                        .build()
                    val bytes = httpClient.newCall(dataRequest).execute().use { response ->
                        if (!response.isSuccessful) {
                            throw SyncClipboardException(
                                "Failed to download ${profile.dataName} (HTTP ${response.code})"
                            )
                        }
                        response.body?.bytes()
                            ?: throw SyncClipboardException("Empty response body for ${profile.dataName}")
                    }
                    val expectedTransferHash = profile.transferDataHash?.trim()
                    if (!expectedTransferHash.isNullOrEmpty()) {
                        val actualTransferHash = SyncClipboardHash.sha256HexUpper(bytes)
                        if (!actualTransferHash.equals(expectedTransferHash, ignoreCase = true)) {
                            throw SyncClipboardException("Transfer data hash mismatch")
                        }
                    }
                    bytes.toString(Charsets.UTF_8)
                } else {
                    profile.text
                }

                val computedHash = SyncClipboardHash.sha256TextUpper(fullText)
                val expectedHash = profile.hash?.trim()
                if (!expectedHash.isNullOrEmpty() && !computedHash.equals(expectedHash, ignoreCase = true)) {
                    throw SyncClipboardException("Clipboard content hash mismatch")
                }

                PullResult.Text(
                    text = fullText,
                    hash = expectedHash?.takeIf { it.isNotEmpty() }?.uppercase(Locale.US) ?: computedHash,
                    syncedAt = profile.syncedAt
                )
            }
        }

    suspend fun pushText(config: Config, text: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val baseUrl = config.normalizedBaseUrl
                if (baseUrl.isEmpty()) {
                    throw SyncClipboardException("Server URL is empty")
                }
                val hash = SyncClipboardHash.sha256TextUpper(text)
                val profile = SyncClipboardProfile(
                    type = "Text",
                    hash = hash,
                    text = text,
                    hasData = false,
                    dataName = "",
                    size = text.length.toLong(),
                    syncedAt = formatIso8601WithOffset()
                )
                val payload = json.encodeToString(SyncClipboardProfile.serializer(), profile)
                val url = buildUrl(baseUrl, "SyncClipboard.json")
                val request = Request.Builder()
                    .url(url)
                    .put(payload.toRequestBody(jsonMediaType))
                    .applyAuth(config)
                    .build()

                httpClient.newCall(request).execute().use { response ->
                    when {
                        response.code == 401 || response.code == 403 ->
                            throw SyncClipboardException("Authentication failed (HTTP ${response.code})")
                        !response.isSuccessful ->
                            throw SyncClipboardException("HTTP ${response.code}: ${response.message}")
                    }
                }
                hash
            }
        }
}
