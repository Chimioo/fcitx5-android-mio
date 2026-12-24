/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android

import com.sun.net.httpserver.HttpServer
import org.fcitx.fcitx5.android.input.voice.engines.deepseek.DeepSeekAsrClient
import org.fcitx.fcitx5.android.input.voice.engines.deepseek.DeepSeekAsrConfig
import org.fcitx.fcitx5.android.input.voice.engines.deepseek.DeepSeekAsrProtocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class DeepSeekAsrProtocolTest {

    @Test
    fun wrapPcmAsWavProducesValidRiffHeaderAndAlignsSamples() {
        val pcm = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06)
        val wav = DeepSeekAsrProtocol.wrapPcmAsWav(pcm)
        assertEquals(44 + pcm.size, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))

        val bb = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + pcm.size, bb.getInt(4))
        assertEquals(16, bb.getInt(16))
        assertEquals(1, bb.getShort(20).toInt())
        assertEquals(1, bb.getShort(22).toInt())
        assertEquals(16000, bb.getInt(24))
        assertEquals(32000, bb.getInt(28))
        assertEquals(2, bb.getShort(32).toInt())
        assertEquals(16, bb.getShort(34).toInt())
        assertEquals(pcm.size, bb.getInt(40))
        assertArrayEquals(pcm, wav.copyOfRange(44, wav.size))

        // Odd byte trimmed cleanly to 16-bit sample boundary
        val oddWav = DeepSeekAsrProtocol.wrapPcmAsWav(byteArrayOf(1, 2, 3, 4, 5))
        assertEquals(44 + 4, oddWav.size)
        assertEquals(4, ByteBuffer.wrap(oddWav).order(ByteOrder.LITTLE_ENDIAN).getInt(40))
    }

    @Test
    fun parseTranscriptAndFormatHttpError() {
        val text = DeepSeekAsrProtocol.parseTranscript(
            """{"request_id":"req-1","text":"上海今天天气怎么样？","duration_ms":3200}"""
        )
        assertEquals("上海今天天气怎么样？", text)

        assertEquals(
            "HTTP 400: bad wav",
            DeepSeekAsrProtocol.formatHttpError(400, """{"error":{"message":"bad wav"}}""")
        )
        assertEquals(
            "HTTP 503: busy",
            DeepSeekAsrProtocol.formatHttpError(503, """{"message":"busy"}""")
        )
        assertEquals(
            "HTTP 413: Audio file exceeds 8 MiB",
            DeepSeekAsrProtocol.formatHttpError(413, "")
        )
        assertEquals(
            "HTTP 429: Too many concurrent requests",
            DeepSeekAsrProtocol.formatHttpError(429, null)
        )
    }

    @Test
    fun clientUploadsMultipartWavWithBearerAuthAndEmitsFinal() {
        val authHeader = AtomicReference<String>()
        val contentType = AtomicReference<String>()
        val rawBody = AtomicReference<ByteArray>()
        val requestCount = AtomicInteger(0)

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/tools/asr") { exchange ->
            requestCount.incrementAndGet()
            authHeader.set(exchange.requestHeaders.getFirst("Authorization"))
            contentType.set(exchange.requestHeaders.getFirst("Content-Type"))
            rawBody.set(exchange.requestBody.readBytes())
            val resp = """{"request_id":"r1","text":"上海今天天气怎么样？","duration_ms":3200}"""
                .toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, resp.size.toLong())
            exchange.responseBody.use { it.write(resp) }
            exchange.close()
        }
        server.start()

        try {
            val client = DeepSeekAsrClient()
            val events = Collections.synchronizedList(mutableListOf<DeepSeekAsrClient.Event>())
            val stoppedLatch = CountDownLatch(1)

            client.start(
                DeepSeekAsrConfig(
                    apiKey = "sk-test-ds",
                    endpoint = "http://127.0.0.1:${server.address.port}/v1/tools/asr",
                )
            ) { evt ->
                events.add(evt)
                if (evt is DeepSeekAsrClient.Event.Stopped) stoppedLatch.countDown()
            }

            val pcm = ByteArray(3200) { (it % 127).toByte() }
            client.appendAudio(pcm)
            client.stopAndRecognize()

            assertTrue(stoppedLatch.await(5, TimeUnit.SECONDS))
            assertEquals(1, requestCount.get())
            assertEquals("Bearer sk-test-ds", authHeader.get())
            assertTrue(contentType.get().startsWith("multipart/form-data;"))

            val bodyBytes = rawBody.get()
            val bodyAscii = String(bodyBytes, Charsets.ISO_8859_1)
            assertTrue(bodyAscii.contains("name=\"file\""))
            assertTrue(bodyAscii.contains("filename=\"speech.wav\""))
            val riffIdx = bodyAscii.indexOf("RIFF")
            assertTrue(riffIdx >= 0)
            assertEquals("WAVE", bodyAscii.substring(riffIdx + 8, riffIdx + 12))
            val expectedWav = DeepSeekAsrProtocol.wrapPcmAsWav(pcm)
            assertArrayEquals(expectedWav, bodyBytes.copyOfRange(riffIdx, riffIdx + expectedWav.size))

            assertEquals(
                listOf(
                    DeepSeekAsrClient.Event.Started,
                    DeepSeekAsrClient.Event.Final("上海今天天气怎么样？"),
                    DeepSeekAsrClient.Event.Stopped,
                ),
                events.toList()
            )
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun clientHandlesHttpErrorResponse() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/tools/asr") { exchange ->
            exchange.requestBody.readBytes()
            val resp = """{"error":{"message":"concurrency limit exceeded"}}""".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(429, resp.size.toLong())
            exchange.responseBody.use { it.write(resp) }
            exchange.close()
        }
        server.start()

        try {
            val client = DeepSeekAsrClient()
            val events = Collections.synchronizedList(mutableListOf<DeepSeekAsrClient.Event>())
            val stoppedLatch = CountDownLatch(1)

            client.start(
                DeepSeekAsrConfig(
                    apiKey = "sk-test-ds",
                    endpoint = "http://127.0.0.1:${server.address.port}/v1/tools/asr",
                )
            ) { evt ->
                events.add(evt)
                if (evt is DeepSeekAsrClient.Event.Stopped) stoppedLatch.countDown()
            }
            client.appendAudio(ByteArray(640) { 1 })
            client.stopAndRecognize()

            assertTrue(stoppedLatch.await(5, TimeUnit.SECONDS))
            assertEquals(
                listOf(
                    DeepSeekAsrClient.Event.Started,
                    DeepSeekAsrClient.Event.Error("HTTP_429", "HTTP 429: concurrency limit exceeded"),
                    DeepSeekAsrClient.Event.Stopped,
                ),
                events.toList()
            )
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun clientSkipsUploadWhenAudioEmpty() {
        val requestCount = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/tools/asr") { exchange ->
            requestCount.incrementAndGet()
            exchange.sendResponseHeaders(500, -1)
            exchange.close()
        }
        server.start()

        try {
            val client = DeepSeekAsrClient()
            val events = Collections.synchronizedList(mutableListOf<DeepSeekAsrClient.Event>())
            client.start(
                DeepSeekAsrConfig(
                    apiKey = "sk-test-ds",
                    endpoint = "http://127.0.0.1:${server.address.port}/v1/tools/asr",
                )
            ) { evt -> events.add(evt) }
            client.stopAndRecognize()

            assertEquals(0, requestCount.get())
            assertEquals(
                listOf(DeepSeekAsrClient.Event.Started, DeepSeekAsrClient.Event.Stopped),
                events.toList()
            )
        } finally {
            server.stop(0)
        }
    }
}
