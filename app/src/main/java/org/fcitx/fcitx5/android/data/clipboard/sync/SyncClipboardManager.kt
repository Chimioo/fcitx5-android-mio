/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.clipboard.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.fcitx.fcitx5.android.data.clipboard.ClipboardManager
import org.fcitx.fcitx5.android.data.clipboard.db.ClipboardEntry
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import timber.log.Timber

object SyncClipboardManager :
    CoroutineScope by CoroutineScope(SupervisorJob() + Dispatchers.IO) {

    sealed class SyncOutcome {
        data class Pulled(val text: String) : SyncOutcome()
        data class Pushed(val text: String) : SyncOutcome()
        data object UpToDate : SyncOutcome()
        data class SkippedUnsupported(val type: String) : SyncOutcome()
        data object NotConfigured : SyncOutcome()
        data class Error(val message: String) : SyncOutcome()
    }

    private val syncMutex = Mutex()
    private val clipboardPrefs = AppPrefs.getInstance().clipboard

    @Volatile
    private var lastRemoteHash: String? = null

    @Volatile
    private var lastUploadedHash: String? = null

    @Volatile
    private var pendingRemoteText: String? = null

    @Volatile
    private var pendingRemoteTimestamp: Long = 0L

    private fun currentConfig(): SyncClipboardClient.Config? {
        if (!clipboardPrefs.clipboardListening.getValue()) return null
        if (!clipboardPrefs.syncClipboardEnabled.getValue()) return null
        val serverUrl = clipboardPrefs.syncClipboardServerUrl.getValue().trim()
        if (serverUrl.isEmpty()) return null
        return SyncClipboardClient.Config(
            serverUrl = serverUrl,
            username = clipboardPrefs.syncClipboardUsername.getValue(),
            password = clipboardPrefs.syncClipboardPassword.getValue()
        )
    }

    fun markPendingRemoteText(text: String) {
        pendingRemoteText = text
        pendingRemoteTimestamp = System.currentTimeMillis()
    }

    private fun consumeIfPendingRemote(text: String): Boolean {
        val pending = pendingRemoteText ?: return false
        val withinWindow = System.currentTimeMillis() - pendingRemoteTimestamp < 5_000L
        if (withinWindow && pending == text) {
            pendingRemoteText = null
            return true
        }
        if (!withinWindow) {
            pendingRemoteText = null
        }
        return false
    }

    fun onLocalClipCaptured(entry: ClipboardEntry) {
        if (entry.sensitive) return
        if (!clipboardPrefs.syncClipboardAutoUpload.getValue()) return
        val config = currentConfig() ?: return
        if (consumeIfPendingRemote(entry.text)) return

        val hash = SyncClipboardHash.sha256TextUpper(entry.text)
        if (hash == lastUploadedHash || hash == lastRemoteHash) return

        launch {
            syncMutex.withLock {
                if (hash == lastUploadedHash || hash == lastRemoteHash) return@withLock
                SyncClipboardClient.pushText(config, entry.text)
                    .onSuccess { pushedHash ->
                        lastUploadedHash = pushedHash
                        lastRemoteHash = pushedHash
                        Timber.d("SyncClipboard auto-uploaded text (hash=$pushedHash)")
                    }
                    .onFailure { e ->
                        Timber.w(e, "SyncClipboard auto-upload failed")
                    }
            }
        }
    }

    suspend fun pullIfEnabled(): SyncOutcome {
        if (!clipboardPrefs.syncClipboardAutoPull.getValue()) return SyncOutcome.UpToDate
        val config = currentConfig() ?: return SyncOutcome.NotConfigured
        return syncMutex.withLock {
            pullInternal(config)
        }
    }

    suspend fun syncNow(): SyncOutcome {
        val config = currentConfig() ?: return SyncOutcome.NotConfigured
        return syncMutex.withLock {
            when (val pullOutcome = pullInternal(config)) {
                is SyncOutcome.Pulled,
                is SyncOutcome.Pushed,
                is SyncOutcome.Error -> pullOutcome
                is SyncOutcome.SkippedUnsupported -> {
                    // Remote holds a non-text item; if local has an unpushed entry, push it only on explicit sync
                    pushLatestIfNeeded(config, remoteHash = null) ?: pullOutcome
                }
                is SyncOutcome.UpToDate,
                SyncOutcome.NotConfigured -> {
                    pushLatestIfNeeded(config, remoteHash = lastRemoteHash) ?: SyncOutcome.UpToDate
                }
            }
        }
    }

    private suspend fun pullInternal(config: SyncClipboardClient.Config): SyncOutcome {
        val result = SyncClipboardClient.pull(config).getOrElse { e ->
            Timber.w(e, "SyncClipboard pull failed")
            return SyncOutcome.Error(e.message ?: e.javaClass.simpleName)
        }
        return when (result) {
            SyncClipboardClient.PullResult.Empty -> {
                lastRemoteHash = null
                SyncOutcome.UpToDate
            }
            is SyncClipboardClient.PullResult.UnsupportedType -> {
                SyncOutcome.SkippedUnsupported(result.type)
            }
            is SyncClipboardClient.PullResult.Text -> {
                val previousRemoteHash = lastRemoteHash
                lastRemoteHash = result.hash
                if (result.text.isBlank()) {
                    return SyncOutcome.UpToDate
                }
                if (result.hash == previousRemoteHash) {
                    return SyncOutcome.UpToDate
                }
                val applied = ClipboardManager.insertOrUpdateFromSync(
                    text = result.text,
                    updateSystemClipboard = clipboardPrefs.syncClipboardWriteSystem.getValue()
                )
                if (applied) SyncOutcome.Pulled(result.text) else SyncOutcome.UpToDate
            }
        }
    }

    private suspend fun pushLatestIfNeeded(
        config: SyncClipboardClient.Config,
        remoteHash: String?
    ): SyncOutcome? {
        val latest = ClipboardManager.latestEntry() ?: return null
        if (latest.sensitive || latest.text.isBlank()) return null
        val localHash = SyncClipboardHash.sha256TextUpper(latest.text)
        if (remoteHash != null && localHash == remoteHash) return null
        return SyncClipboardClient.pushText(config, latest.text).fold(
            onSuccess = { pushedHash ->
                lastUploadedHash = pushedHash
                lastRemoteHash = pushedHash
                SyncOutcome.Pushed(latest.text)
            },
            onFailure = { e ->
                Timber.w(e, "SyncClipboard push failed")
                SyncOutcome.Error(e.message ?: e.javaClass.simpleName)
            }
        )
    }
}
