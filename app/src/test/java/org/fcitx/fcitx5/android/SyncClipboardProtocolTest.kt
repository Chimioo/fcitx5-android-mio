/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.fcitx.fcitx5.android.data.clipboard.sync.SyncClipboardClient
import org.fcitx.fcitx5.android.data.clipboard.sync.SyncClipboardHash
import org.fcitx.fcitx5.android.data.clipboard.sync.SyncClipboardProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.util.Base64

class SyncClipboardProtocolTest {

    @Test
    fun sha256TextUpperMatchesStandardVector() {
        assertEquals(
            "B94D27B9934D3E08A52E52D7DA7DABFAC484EFE37A5380EE9088F7ACE2EFCDE9",
            SyncClipboardHash.sha256TextUpper("hello world")
        )
        assertEquals(
            "75A8F7762B31C239897C8D5877771CD8E5EE5F1794CC2DECA3AE73B30B357A6D",
            SyncClipboardHash.sha256TextUpper("你好，SyncClipboard")
        )
    }

    @Test
    fun profileSerializationIgnoresUnknownKeys() {
        val raw = """
            {
              "type": "Text",
              "hash": "B94D27B9934D3E08A52E52D7DA7DABFAC484EFE37A5380EE9088F7ACE2EFCDE9",
              "text": "hello world",
              "hasData": false,
              "extraField": 123
            }
        """.trimIndent()
        val json = Json { ignoreUnknownKeys = true }
        val profile = json.decodeFromString(SyncClipboardProfile.serializer(), raw)
        assertEquals("Text", profile.type)
        assertEquals("hello world", profile.text)
        assertEquals(false, profile.hasData)
    }

    @Test
    fun clientPullPushAndTestConnectionWorkOverHttp() = runBlocking {
        var storedJson = ""
        var storedData: ByteArray? = null
        val expectedAuth = "Basic " + Base64.getEncoder().encodeToString("user:pass".toByteArray())

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/SyncClipboard.json") { exchange ->
            if (exchange.requestHeaders.getFirst("Authorization") != expectedAuth) {
                exchange.sendResponseHeaders(401, -1)
                exchange.close()
                return@createContext
            }
            when (exchange.requestMethod) {
                "GET" -> {
                    if (storedJson.isEmpty()) {
                        exchange.sendResponseHeaders(404, -1)
                    } else {
                        val bytes = storedJson.toByteArray(Charsets.UTF_8)
                        exchange.responseHeaders.add("Content-Type", "application/json")
                        exchange.sendResponseHeaders(200, bytes.size.toLong())
                        exchange.responseBody.use { it.write(bytes) }
                    }
                }
                "PUT" -> {
                    storedJson = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
                    exchange.sendResponseHeaders(200, -1)
                }
                else -> exchange.sendResponseHeaders(405, -1)
            }
            exchange.close()
        }
        server.createContext("/file/") { exchange ->
            if (exchange.requestHeaders.getFirst("Authorization") != expectedAuth) {
                exchange.sendResponseHeaders(401, -1)
                exchange.close()
                return@createContext
            }
            val data = storedData
            if (data == null) {
                exchange.sendResponseHeaders(404, -1)
            } else {
                exchange.sendResponseHeaders(200, data.size.toLong())
                exchange.responseBody.use { it.write(data) }
            }
            exchange.close()
        }
        server.start()

        try {
            val config = SyncClipboardClient.Config(
                serverUrl = "http://127.0.0.1:${server.address.port}/",
                username = "user",
                password = "pass"
            )

            // 1. 404 on fresh server -> testConnection succeeds with null, pull returns Empty
            val initialTest = SyncClipboardClient.testConnection(config)
            assertTrue(initialTest.isSuccess)
            assertNull(initialTest.getOrThrow())
            assertEquals(SyncClipboardClient.PullResult.Empty, SyncClipboardClient.pull(config).getOrThrow())

            // 2. Push text and pull it back
            val text = "Synced from fcitx5-android"
            val pushedHash = SyncClipboardClient.pushText(config, text).getOrThrow()
            assertEquals(SyncClipboardHash.sha256TextUpper(text), pushedHash)

            val pulled = SyncClipboardClient.pull(config).getOrThrow()
            assertTrue(pulled is SyncClipboardClient.PullResult.Text)
            val pulledText = pulled as SyncClipboardClient.PullResult.Text
            assertEquals(text, pulledText.text)
            assertEquals(pushedHash, pulledText.hash)

            // 3. Pull Text with hasData=true stored in /file/{dataName}
            val longText = "Long text stored in /file/data.txt"
            val longBytes = longText.toByteArray(Charsets.UTF_8)
            val longHash = SyncClipboardHash.sha256TextUpper(longText)
            storedData = longBytes
            storedJson = """
                {
                  "type": "Text",
                  "hash": "$longHash",
                  "text": "Long text...",
                  "hasData": true,
                  "dataName": "data.txt",
                  "transferDataHash": "$longHash"
                }
            """.trimIndent()
            val pulledFile = SyncClipboardClient.pull(config).getOrThrow() as SyncClipboardClient.PullResult.Text
            assertEquals(longText, pulledFile.text)

            // 4. Non-text profile returns UnsupportedType
            storedJson = """
                {
                  "type": "Image",
                  "hash": "ABC",
                  "text": "image.png",
                  "hasData": true,
                  "dataName": "image.png"
                }
            """.trimIndent()
            val unsupported = SyncClipboardClient.pull(config).getOrThrow()
            assertEquals(SyncClipboardClient.PullResult.UnsupportedType("Image"), unsupported)
        } finally {
            server.stop(0)
        }
    }
}
