/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.fcitx.fcitx5.android.input.voice.engines.qwen.QwenAsrConfig
import org.fcitx.fcitx5.android.input.voice.engines.qwen.QwenAsrProtocol
import org.fcitx.fcitx5.android.input.voice.engines.qwen.QwenAsrRegion
import org.fcitx.fcitx5.android.input.voice.engines.qwen.QwenAsrWebSocketClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.Base64
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class QwenAsrProtocolTest {

    @Test
    fun resolveEndpointUrlBuildsOfficialRegionalEndpoints() {
        val beijing = QwenAsrConfig(apiKey = "sk", workspaceId = "ws-abc123", region = QwenAsrRegion.CN_BEIJING)
        assertEquals(
            "wss://ws-abc123.cn-beijing.maas.aliyuncs.com/api-ws/v1/inference",
            QwenAsrProtocol.resolveEndpointUrl(beijing)
        )

        val singapore = QwenAsrConfig(apiKey = "sk", workspaceId = "token-plan", region = QwenAsrRegion.AP_SOUTHEAST_1)
        assertEquals(
            "wss://token-plan.ap-southeast-1.maas.aliyuncs.com/api-ws/v1/inference",
            QwenAsrProtocol.resolveEndpointUrl(singapore)
        )

        assertNull(QwenAsrProtocol.resolveEndpointUrl(beijing.copy(workspaceId = "")))
        assertNull(QwenAsrProtocol.resolveEndpointUrl(beijing.copy(workspaceId = "bad/id")))
        assertNull(QwenAsrProtocol.resolveEndpointUrl(beijing.copy(workspaceId = "bad.id")))

        val custom = beijing.copy(
            workspaceId = "",
            endpoint = "wss://dashscope.aliyuncs.com/api-ws/v1/inference"
        )
        assertEquals(
            "wss://dashscope.aliyuncs.com/api-ws/v1/inference",
            QwenAsrProtocol.resolveEndpointUrl(custom)
        )
        assertNull(QwenAsrProtocol.resolveEndpointUrl(beijing.copy(endpoint = "https://example.com")))
    }

    @Test
    fun parseLanguageHintsHandlesMixedSeparatorsAndDedup() {
        assertEquals(
            listOf("zh", "en", "ja", "ko"),
            QwenAsrProtocol.parseLanguageHints("zh, EN，ja; zh  ko")
        )
        assertEquals(emptyList<String>(), QwenAsrProtocol.parseLanguageHints("   "))
        assertEquals(emptyList<String>(), QwenAsrProtocol.parseLanguageHints(null))
    }

    @Test
    fun buildRunTaskAndFinishTaskMatchOfficialSchema() {
        val cfg = QwenAsrConfig(
            apiKey = "sk-test",
            workspaceId = "ws-1",
            intermediateResultEnabled = true,
            disfluencyRemovalEnabled = true,
            keepDialect = true,
            languageHints = listOf("zh", "en"),
        )
        val runJson = Json.parseToJsonElement(QwenAsrProtocol.buildRunTaskMessage("task-123", cfg)).jsonObject
        val runHeader = runJson["header"]!!.jsonObject
        assertEquals("run-task", runHeader["action"]!!.jsonPrimitive.content)
        assertEquals("task-123", runHeader["task_id"]!!.jsonPrimitive.content)
        assertEquals("duplex", runHeader["streaming"]!!.jsonPrimitive.content)

        val runPayload = runJson["payload"]!!.jsonObject
        assertTrue(runPayload["input"]!!.jsonObject.isEmpty())
        assertEquals("audio", runPayload["task_group"]!!.jsonPrimitive.content)
        assertEquals("asr", runPayload["task"]!!.jsonPrimitive.content)
        assertEquals("recognition", runPayload["function"]!!.jsonPrimitive.content)
        assertEquals("qwen-audio-3.1-asr-flash-message", runPayload["model"]!!.jsonPrimitive.content)

        val params = runPayload["parameters"]!!.jsonObject
        assertEquals("pcm", params["format"]!!.jsonPrimitive.content)
        assertEquals(16000, params["sample_rate"]!!.jsonPrimitive.int)
        assertTrue(params["intermediate_result_enabled"]!!.jsonPrimitive.boolean)
        assertTrue(params["disfluency_removal_enabled"]!!.jsonPrimitive.boolean)
        assertTrue(params["keep_dialect"]!!.jsonPrimitive.boolean)
        assertEquals("near_meeting_16k", params["vad_model"]!!.jsonPrimitive.content)
        assertFalse(params["heartbeat"]!!.jsonPrimitive.boolean)
        assertEquals(listOf("zh", "en"), params["language_hints"]!!.jsonArray.map { it.jsonPrimitive.content })

        val noHintsRun = Json.parseToJsonElement(
            QwenAsrProtocol.buildRunTaskMessage("task-123", cfg.copy(languageHints = emptyList()))
        ).jsonObject
        assertFalse("language_hints" in noHintsRun["payload"]!!.jsonObject["parameters"]!!.jsonObject)

        val finishJson = Json.parseToJsonElement(QwenAsrProtocol.buildFinishTaskMessage("task-123")).jsonObject
        val finishHeader = finishJson["header"]!!.jsonObject
        assertEquals("finish-task", finishHeader["action"]!!.jsonPrimitive.content)
        assertEquals("task-123", finishHeader["task_id"]!!.jsonPrimitive.content)
        assertEquals("duplex", finishHeader["streaming"]!!.jsonPrimitive.content)
        assertTrue(finishJson["payload"]!!.jsonObject["input"]!!.jsonObject.isEmpty())
    }

    @Test
    fun parseServerEventsHandlesAllOfficialPayloads() {
        val started = QwenAsrProtocol.parseServerEvent(
            """{"header":{"task_id":"t1","task_uuid":"u1","event":"task-started","attributes":{}},"payload":{}}"""
        )
        assertEquals(QwenAsrProtocol.ServerEvent.TaskStarted("t1"), started)

        val begin = QwenAsrProtocol.parseServerEvent(
            """{"header":{"task_id":"t1","event":"result-generated"},"payload":{"output":{"sentence":{"sentence_id":1,"begin_time":0,"end_time":null,"text":"","sentence_end":false,"sentence_begin":true,"words":[]}}}}"""
        ) as QwenAsrProtocol.ServerEvent.ResultGenerated
        assertTrue(begin.sentenceBegin)
        assertFalse(begin.sentenceEnd)
        assertEquals("", begin.text)

        val heartbeat = QwenAsrProtocol.parseServerEvent(
            """{"header":{"task_id":"t1","event":"result-generated"},"payload":{"output":{"sentence":{"sentence_id":0,"text":"","sentence_end":false,"heartbeat":true}}}}"""
        ) as QwenAsrProtocol.ServerEvent.ResultGenerated
        assertTrue(heartbeat.heartbeat)
        assertEquals(0, heartbeat.sentenceId)

        val finalEvt = QwenAsrProtocol.parseServerEvent(
            """{"header":{"task_id":"t1","event":"result-generated"},"payload":{"output":{"sentence":{"sentence_id":1,"begin_time":160,"end_time":6390,"text":"你好。","sentence_end":true,"words":[],"stash":{"sentence_id":2,"text":""}}},"usage":{"duration":6,"total_tokens":96}}}"""
        ) as QwenAsrProtocol.ServerEvent.ResultGenerated
        assertTrue(finalEvt.sentenceEnd)
        assertEquals(1, finalEvt.sentenceId)
        assertEquals("你好。", finalEvt.text)

        val finished = QwenAsrProtocol.parseServerEvent(
            """{"header":{"task_id":"t1","event":"task-finished","attributes":{}},"payload":{"output":{},"usage":{"duration":6}}}"""
        )
        assertEquals(QwenAsrProtocol.ServerEvent.TaskFinished("t1"), finished)

        val failed = QwenAsrProtocol.parseServerEvent(
            """{"header":{"task_id":"t1","event":"task-failed","error_code":"UNSUPPORTED_FORMAT","error_message":"bad format"},"payload":{}}"""
        )
        assertEquals(
            QwenAsrProtocol.ServerEvent.TaskFailed("t1", "UNSUPPORTED_FORMAT", "bad format"),
            failed
        )
    }

    @Test
    fun webSocketClientBuffersAudioUntilTaskStartedAndWaitsForTaskFinished() {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val receivedAuth = AtomicReference<String>()
        val receivedTextFrames = Collections.synchronizedList(mutableListOf<String>())
        val receivedBinaryBytes = ByteArrayOutputStream()
        val firstRunTaskLatch = CountDownLatch(1)
        val allowTaskStartedLatch = CountDownLatch(1)
        val allowFinishResponseLatch = CountDownLatch(1)
        val finishReceivedLatch = CountDownLatch(1)
        val serverDoneLatch = CountDownLatch(1)
        val taskIdRef = AtomicReference<String>()

        val serverThread = thread(start = true) {
            try {
                server.accept().use { socket ->
                    val input = socket.getInputStream()
                    val output = socket.getOutputStream()
                    val headers = performWsHandshake(input, output)
                    receivedAuth.set(headers["authorization"])

                    // 1. Expect run-task before any binary frame
                    val (op1, payload1) = readWsFrame(input)
                    assertEquals(1, op1) // text frame
                    val runJsonStr = payload1.toString(Charsets.UTF_8)
                    receivedTextFrames.add(runJsonStr)
                    val taskId = Json.parseToJsonElement(runJsonStr)
                        .jsonObject["header"]!!.jsonObject["task_id"]!!.jsonPrimitive.content
                    taskIdRef.set(taskId)
                    firstRunTaskLatch.countDown()

                    // Wait until client queues pre-start PCM
                    assertTrue(allowTaskStartedLatch.await(5, TimeUnit.SECONDS))

                    sendWsTextFrame(
                        output,
                        """{"header":{"task_id":"$taskId","event":"task-started"},"payload":{}}"""
                    )

                    // Send heartbeat + partial + final + duplicate final while receiving binary audio & finish-task
                    while (true) {
                        val (opcode, data) = readWsFrame(input)
                        when (opcode) {
                            2 -> {
                                synchronized(receivedBinaryBytes) {
                                    receivedBinaryBytes.write(data)
                                }
                            }
                            1 -> {
                                val text = data.toString(Charsets.UTF_8)
                                receivedTextFrames.add(text)
                                if (text.contains("\"finish-task\"")) {
                                    finishReceivedLatch.countDown()
                                    assertTrue(allowFinishResponseLatch.await(5, TimeUnit.SECONDS))
                                    // Send trailing sentence 2 final AFTER finish-task, then task-finished
                                    sendWsTextFrame(
                                        output,
                                        """{"header":{"task_id":"$taskId","event":"result-generated"},"payload":{"output":{"sentence":{"sentence_id":2,"text":"再见。","sentence_end":true}}}}"""
                                    )
                                    sendWsTextFrame(
                                        output,
                                        """{"header":{"task_id":"$taskId","event":"task-finished"},"payload":{"output":{}}}"""
                                    )
                                    break
                                }
                            }
                            8 -> break // close
                        }
                    }
                    // Give client time to process task-finished before closing socket
                    serverDoneLatch.await(5, TimeUnit.SECONDS)
                }
            } finally {
                server.close()
            }
        }

        val events = Collections.synchronizedList(mutableListOf<QwenAsrWebSocketClient.Event>())
        val startedLatch = CountDownLatch(1)
        val firstFinalLatch = CountDownLatch(1)
        val stoppedLatch = CountDownLatch(1)
        val client = QwenAsrWebSocketClient()

        try {
            val cfg = QwenAsrConfig(
                apiKey = "sk-test-qwen",
                workspaceId = "",
                endpoint = "ws://127.0.0.1:${server.localPort}/api-ws/v1/inference",
            )
            client.start(cfg) { event ->
                events.add(event)
                when (event) {
                    is QwenAsrWebSocketClient.Event.Started -> startedLatch.countDown()
                    is QwenAsrWebSocketClient.Event.Final -> firstFinalLatch.countDown()
                    is QwenAsrWebSocketClient.Event.Stopped -> stoppedLatch.countDown()
                    else -> {}
                }
            }

            assertTrue(firstRunTaskLatch.await(5, TimeUnit.SECONDS))
            // Queue audio BEFORE task-started arrives (must be buffered and flushed only afterwards)
            client.sendAudioFrame(ByteArray(2000) { 1 })
            allowTaskStartedLatch.countDown()

            assertTrue(startedLatch.await(5, TimeUnit.SECONDS))
            // Send live audio (2000 + 2000 = 4000 bytes -> 1x 3200B frame + 800B tail flushed on stop)
            client.sendAudioFrame(ByteArray(2000) { 2 })
            client.stop()

            assertTrue(finishReceivedLatch.await(5, TimeUnit.SECONDS))
            allowFinishResponseLatch.countDown()
            assertTrue(stoppedLatch.await(5, TimeUnit.SECONDS))

            assertEquals("Bearer sk-test-qwen", receivedAuth.get())
            assertEquals(4000, receivedBinaryBytes.size())
            assertEquals(2, receivedTextFrames.size)
            val finishObj = Json.parseToJsonElement(receivedTextFrames[1]).jsonObject
            assertEquals("finish-task", finishObj["header"]!!.jsonObject["action"]!!.jsonPrimitive.content)
            assertEquals(taskIdRef.get(), finishObj["header"]!!.jsonObject["task_id"]!!.jsonPrimitive.content)

            assertTrue(events.contains(QwenAsrWebSocketClient.Event.Started))
            assertTrue(events.contains(QwenAsrWebSocketClient.Event.Final("再见。")))
            assertTrue(events.last() is QwenAsrWebSocketClient.Event.Stopped)
        } finally {
            serverDoneLatch.countDown()
            client.cancel { }
            serverThread.join(3000)
        }
    }

    @Test
    fun webSocketClientDeduplicatesFinalsAndHandlesHeartbeatAndTaskFailed() {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val stoppedLatch = CountDownLatch(1)
        val serverThread = thread(start = true) {
            try {
                server.accept().use { socket ->
                    val input = socket.getInputStream()
                    val output = socket.getOutputStream()
                    performWsHandshake(input, output)
                    val (_, payload) = readWsFrame(input)
                    val taskId = Json.parseToJsonElement(payload.toString(Charsets.UTF_8))
                        .jsonObject["header"]!!.jsonObject["task_id"]!!.jsonPrimitive.content
                    sendWsTextFrame(output, """{"header":{"task_id":"$taskId","event":"task-started"},"payload":{}}""")
                    sendWsTextFrame(
                        output,
                        """{"header":{"task_id":"$taskId","event":"result-generated"},"payload":{"output":{"sentence":{"sentence_id":0,"text":"","sentence_end":false,"heartbeat":true}}}}"""
                    )
                    sendWsTextFrame(
                        output,
                        """{"header":{"task_id":"$taskId","event":"result-generated"},"payload":{"output":{"sentence":{"sentence_id":1,"text":"你","sentence_end":false}}}}"""
                    )
                    sendWsTextFrame(
                        output,
                        """{"header":{"task_id":"$taskId","event":"result-generated"},"payload":{"output":{"sentence":{"sentence_id":1,"text":"你好。","sentence_end":true}}}}"""
                    )
                    // Duplicate sentence_id=1 final & stale partial must be ignored
                    sendWsTextFrame(
                        output,
                        """{"header":{"task_id":"$taskId","event":"result-generated"},"payload":{"output":{"sentence":{"sentence_id":1,"text":"你好。","sentence_end":true}}}}"""
                    )
                    sendWsTextFrame(
                        output,
                        """{"header":{"task_id":"$taskId","event":"result-generated"},"payload":{"output":{"sentence":{"sentence_id":1,"text":"旧中间","sentence_end":false}}}}"""
                    )
                    sendWsTextFrame(
                        output,
                        """{"header":{"task_id":"$taskId","event":"result-generated"},"payload":{"output":{"sentence":{"sentence_id":2,"text":"世界","sentence_end":false}}}}"""
                    )
                    sendWsTextFrame(
                        output,
                        """{"header":{"task_id":"$taskId","event":"task-failed","error_code":"UNSUPPORTED_FORMAT","error_message":"bad format"},"payload":{}}"""
                    )
                    stoppedLatch.await(5, TimeUnit.SECONDS)
                }
            } finally {
                server.close()
            }
        }

        val events = Collections.synchronizedList(mutableListOf<QwenAsrWebSocketClient.Event>())
        val client = QwenAsrWebSocketClient()
        try {
            val cfg = QwenAsrConfig(
                apiKey = "sk-test",
                workspaceId = "",
                endpoint = "ws://127.0.0.1:${server.localPort}/api-ws/v1/inference",
            )
            client.start(cfg) { event ->
                events.add(event)
                if (event is QwenAsrWebSocketClient.Event.Stopped) stoppedLatch.countDown()
            }
            assertTrue(stoppedLatch.await(5, TimeUnit.SECONDS))
            assertEquals(
                listOf(
                    QwenAsrWebSocketClient.Event.Started,
                    QwenAsrWebSocketClient.Event.Partial("你"),
                    QwenAsrWebSocketClient.Event.Final("你好。"),
                    QwenAsrWebSocketClient.Event.Partial("你好。世界"),
                    QwenAsrWebSocketClient.Event.Error("UNSUPPORTED_FORMAT", "bad format"),
                    QwenAsrWebSocketClient.Event.Stopped,
                ),
                events.toList()
            )
        } finally {
            client.cancel { }
            serverThread.join(3000)
        }
    }

    private fun performWsHandshake(input: InputStream, output: OutputStream): Map<String, String> {
        val headerBuf = ByteArrayOutputStream()
        var matched = 0
        val target = "\r\n\r\n".toByteArray(Charsets.US_ASCII)
        while (matched < target.size) {
            val b = input.read()
            if (b == -1) throw EOFException("Unexpected EOF during WS handshake")
            headerBuf.write(b)
            matched = if (b == target[matched].toInt()) matched + 1 else if (b == target[0].toInt()) 1 else 0
        }
        val lines = headerBuf.toString(Charsets.US_ASCII.name()).split("\r\n")
        val headers = mutableMapOf<String, String>()
        for (i in 1 until lines.size) {
            val line = lines[i]
            val colon = line.indexOf(':')
            if (colon > 0) {
                headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
            }
        }
        val key = headers["sec-websocket-key"] ?: error("Missing Sec-WebSocket-Key")
        val acceptRaw = MessageDigest.getInstance("SHA-1")
            .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(Charsets.US_ASCII))
        val accept = Base64.getEncoder().encodeToString(acceptRaw)
        val response = "HTTP/1.1 101 Switching Protocols\r\n" +
            "Upgrade: websocket\r\n" +
            "Connection: Upgrade\r\n" +
            "Sec-WebSocket-Accept: $accept\r\n\r\n"
        output.write(response.toByteArray(Charsets.US_ASCII))
        output.flush()
        return headers
    }

    private fun readWsFrame(input: InputStream): Pair<Int, ByteArray> {
        val b0 = input.read()
        val b1 = input.read()
        if (b0 == -1 || b1 == -1) throw EOFException("Unexpected EOF reading WS frame")
        val opcode = b0 and 0x0F
        val masked = (b1 and 0x80) != 0
        var length = (b1 and 0x7F).toLong()
        if (length == 126L) {
            length = (((input.read() and 0xFF) shl 8) or (input.read() and 0xFF)).toLong()
        } else if (length == 127L) {
            length = 0L
            repeat(8) {
                length = (length shl 8) or (input.read().toLong() and 0xFFL)
            }
        }
        val mask = if (masked) readExact(input, 4) else null
        val payload = readExact(input, length.toInt())
        if (mask != null) {
            for (i in payload.indices) {
                payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
            }
        }
        return opcode to payload
    }

    private fun readExact(input: InputStream, count: Int): ByteArray {
        val out = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val n = input.read(out, offset, count - offset)
            if (n == -1) throw EOFException("Unexpected EOF")
            offset += n
        }
        return out
    }

    private fun sendWsTextFrame(output: OutputStream, text: String) {
        val data = text.toByteArray(Charsets.UTF_8)
        output.write(0x81) // FIN + text opcode
        when {
            data.size < 126 -> output.write(data.size)
            data.size <= 0xFFFF -> {
                output.write(126)
                output.write((data.size ushr 8) and 0xFF)
                output.write(data.size and 0xFF)
            }
            else -> error("Frame too large for test helper")
        }
        output.write(data)
        output.flush()
    }
}
