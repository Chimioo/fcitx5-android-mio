/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.clipboard.sync

import kotlinx.serialization.Serializable
import java.security.MessageDigest

@Serializable
data class SyncClipboardProfile(
    val type: String,
    val hash: String? = null,
    val text: String = "",
    val hasData: Boolean = false,
    val dataName: String? = null,
    val transferDataHash: String? = null,
    val size: Long? = null,
    val syncedAt: String? = null
)

object SyncClipboardHash {
    private val HEX_CHARS = "0123456789ABCDEF".toCharArray()

    fun sha256HexUpper(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val result = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            result[i * 2] = HEX_CHARS[v ushr 4]
            result[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(result)
    }

    fun sha256TextUpper(text: String): String {
        return sha256HexUpper(text.toByteArray(Charsets.UTF_8))
    }
}
