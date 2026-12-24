/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.voice.engines.qwen

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

internal object QwenAsrProtocol {

    const val SAMPLE_RATE_HZ = 16000
    const val AUDIO_FORMAT_PCM = "pcm"
    const val TARGET_CHUNK_BYTES = 3200 // 100 ms of 16 kHz mono 16-bit PCM

    private val WORKSPACE_ID_REGEX = Regex("^[A-Za-z0-9-]+$")
    private val HINT_SPLIT_REGEX = Regex("[,，;；\\s]+")

    private val json = Json {
        ignoreUnknownKeys = true
    }

    sealed class ServerEvent {
        data class TaskStarted(val taskId: String) : ServerEvent()
        data class ResultGenerated(
            val taskId: String,
            val sentenceId: Int,
            val text: String,
            val sentenceBegin: Boolean,
            val sentenceEnd: Boolean,
            val heartbeat: Boolean,
        ) : ServerEvent()

        data class TaskFinished(val taskId: String) : ServerEvent()
        data class TaskFailed(
            val taskId: String,
            val errorCode: String,
            val errorMessage: String,
        ) : ServerEvent()

        data class Unknown(val event: String) : ServerEvent()
    }

    fun parseLanguageHints(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(HINT_SPLIT_REGEX)
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    fun resolveEndpointUrl(config: QwenAsrConfig): String? {
        val custom = config.endpoint.trim()
        if (custom.isNotEmpty()) {
            return if (custom.startsWith("wss://", ignoreCase = true) ||
                custom.startsWith("ws://", ignoreCase = true)
            ) {
                custom
            } else {
                null
            }
        }
        val workspaceId = config.workspaceId.trim()
        if (workspaceId.isEmpty() || !WORKSPACE_ID_REGEX.matches(workspaceId)) {
            return null
        }
        return "wss://$workspaceId.${config.region.code}.maas.aliyuncs.com/api-ws/v1/inference"
    }

    fun buildRunTaskMessage(taskId: String, config: QwenAsrConfig): String {
        val model = config.model.trim().ifBlank { QwenAsrConfig.DEFAULT_MODEL }
        val obj = buildJsonObject {
            putJsonObject("header") {
                put("action", "run-task")
                put("task_id", taskId)
                put("streaming", "duplex")
            }
            putJsonObject("payload") {
                putJsonObject("input") {}
                put("task_group", "audio")
                put("task", "asr")
                put("function", "recognition")
                put("model", model)
                putJsonObject("parameters") {
                    put("format", AUDIO_FORMAT_PCM)
                    put("sample_rate", SAMPLE_RATE_HZ)
                    put("disfluency_removal_enabled", config.disfluencyRemovalEnabled)
                    put("intermediate_result_enabled", config.intermediateResultEnabled)
                    put("keep_dialect", config.keepDialect)
                    put("vad_model", config.vadModel.ifBlank { QwenAsrConfig.DEFAULT_VAD_MODEL })
                    put("heartbeat", config.heartbeat)
                    if (config.languageHints.isNotEmpty()) {
                        put("language_hints", buildJsonArray {
                            config.languageHints.forEach { hint -> add(JsonPrimitive(hint)) }
                        })
                    }
                }
            }
        }
        return obj.toString()
    }

    fun buildFinishTaskMessage(taskId: String): String {
        val obj = buildJsonObject {
            putJsonObject("header") {
                put("action", "finish-task")
                put("task_id", taskId)
                put("streaming", "duplex")
            }
            putJsonObject("payload") {
                putJsonObject("input") {}
            }
        }
        return obj.toString()
    }

    fun parseServerEvent(rawJson: String): ServerEvent {
        val root = json.parseToJsonElement(rawJson).jsonObject
        val header = root["header"]?.jsonObject ?: return ServerEvent.Unknown("")
        val event = header.stringOrEmpty("event")
        val taskId = header.stringOrEmpty("task_id")

        return when (event) {
            "task-started" -> ServerEvent.TaskStarted(taskId)
            "result-generated" -> parseResultGenerated(taskId, root)
            "task-finished" -> ServerEvent.TaskFinished(taskId)
            "task-failed" -> {
                val errorCode = header.stringOrEmpty("error_code").ifBlank { "TASK_FAILED" }
                val errorMessage = header.stringOrEmpty("error_message").ifBlank { errorCode }
                ServerEvent.TaskFailed(taskId, errorCode, errorMessage)
            }
            else -> ServerEvent.Unknown(event)
        }
    }

    private fun parseResultGenerated(taskId: String, root: JsonObject): ServerEvent {
        val sentence = (root["payload"] as? JsonObject)
            ?.get("output")
            ?.let { it as? JsonObject }
            ?.get("sentence")
            ?.let { it as? JsonObject }
            ?: return ServerEvent.Unknown("result-generated")

        return ServerEvent.ResultGenerated(
            taskId = taskId,
            sentenceId = sentence.intOrDefault("sentence_id", -1),
            text = sentence.stringOrEmpty("text"),
            sentenceBegin = sentence.booleanOrFalse("sentence_begin"),
            sentenceEnd = sentence.booleanOrFalse("sentence_end"),
            heartbeat = sentence.booleanOrFalse("heartbeat"),
        )
    }

    private fun JsonObject.stringOrEmpty(key: String): String =
        (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun JsonObject.intOrDefault(key: String, default: Int): Int =
        (this[key] as? JsonPrimitive)?.intOrNull ?: default

    private fun JsonObject.booleanOrFalse(key: String): Boolean =
        (this[key] as? JsonPrimitive)?.booleanOrNull ?: false
}
