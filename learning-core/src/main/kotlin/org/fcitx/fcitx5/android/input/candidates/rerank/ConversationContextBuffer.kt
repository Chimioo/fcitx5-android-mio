/*
 * SPDX-FileCopyrightText: 2026 Chimioo
 *
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.candidates.rerank

/**
 * Pure in-memory, per-app rolling conversation context buffer (zero disk persistence,
 * zero extra Android permissions).
 *
 * Keeps the last few committed/sent Chinese utterances (~15-minute TTL) for the
 * active app so that right after sending a chat message—when the editor's
 * `surroundingText` resets to empty—in-context copy boosting still receives
 * cross-turn context separated by `\n`.
 *
 * Automatically bypassed and suppressed on sensitive/password input fields.
 */
object ConversationContextBuffer {

    data class BufferStats(
        val activeApps: Int,
        val utteranceCount: Int,
    )

    private data class Utterance(
        val text: String,
        val timestampMs: Long,
    )

    private class AppBuffer {
        val committed = ArrayDeque<Utterance>(MAX_UTTERANCES_PER_APP + 1)
        val activeSentence = StringBuilder()
        var lastActiveMs: Long = 0L
        var lastCommitText: String = ""
        var lastCommitMs: Long = 0L
    }

    private const val MAX_APPS = 12
    private const val MAX_UTTERANCES_PER_APP = 12
    private const val MAX_UTTERANCE_CHARS = 96
    private const val MAX_PRIOR_CHARS = 600
    internal const val TTL_MS = 15L * 60L * 1000L // 15 minutes
    private const val DEDUP_WINDOW_MS = 120L

    private val lock = Any()
    private val buffers = LinkedHashMap<String, AppBuffer>()

    fun appendCommit(
        appId: String,
        text: String,
        isSensitive: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (isSensitive || text.isEmpty()) return
        val clean = sanitize(text)
        if (clean.isEmpty()) return

        val key = normalizeAppKey(appId)
        synchronized(lock) {
            pruneExpiredLocked(nowMs)
            val buf = buffers.getOrPut(key) { AppBuffer() }
            if (clean == buf.lastCommitText && nowMs - buf.lastCommitMs <= DEDUP_WINDOW_MS) {
                return
            }
            val hasHan = containsHan(clean)
            // Never start a fresh buffer utterance from bare ASCII/digit tokens unless
            // we already have conversation context in this app and the token is a clean word
            // (avoids buffering verification codes, URLs, or login usernames).
            if (buf.activeSentence.isEmpty() && !hasHan) {
                val allowCleanMixedFollowup = buf.committed.isNotEmpty() && isCleanEnglishWord(clean)
                if (!allowCleanMixedFollowup) {
                    return
                }
            }
            // If a long gap (> 90s) passed since previous typing, seal the old sentence first.
            if (buf.activeSentence.isNotEmpty() && buf.lastActiveMs > 0L &&
                nowMs - buf.lastActiveMs > 90_000L
            ) {
                flushActiveLocked(buf, buf.lastActiveMs)
            }
            buf.lastCommitText = clean
            buf.lastCommitMs = nowMs
            buf.lastActiveMs = nowMs
            buf.activeSentence.append(clean)

            val endsSentence = clean.lastOrNull()?.let { isSentenceBreak(it) } == true
            if (endsSentence || buf.activeSentence.length >= MAX_UTTERANCE_CHARS) {
                flushActiveLocked(buf, nowMs)
            }
            evictExcessAppsLocked()
        }
    }

    /**
     * Seals the currently buffered sentence as a completed turn (called when the
     * user hits Send/Return or when the editor's surrounding text drops from
     * non-empty to empty on the same app).
     */
    fun markMessageBoundary(
        appId: String,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val key = normalizeAppKey(appId)
        synchronized(lock) {
            val buf = buffers[key] ?: return
            if (buf.activeSentence.isNotEmpty()) {
                flushActiveLocked(buf, nowMs)
                buf.lastActiveMs = nowMs
            }
        }
    }

    /**
     * Removes a just-undone commit from the tail of the in-memory buffer so an
     * accidentally committed word does not leak into cross-turn context.
     */
    fun undoLatestCommit(
        appId: String,
        undoneText: String,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val clean = sanitize(undoneText)
        if (clean.isEmpty()) return
        val key = normalizeAppKey(appId)
        synchronized(lock) {
            val buf = buffers[key] ?: return
            if (buf.activeSentence.endsWith(clean)) {
                buf.activeSentence.setLength(buf.activeSentence.length - clean.length)
                return
            }
            val last = buf.committed.lastOrNull() ?: return
            if (nowMs - last.timestampMs <= 15_000L && last.text.endsWith(clean)) {
                buf.committed.removeLast()
                val trimmed = last.text.removeSuffix(clean).trim()
                if (trimmed.isNotEmpty() && containsHan(trimmed)) {
                    buf.committed.addLast(Utterance(trimmed, last.timestampMs))
                }
            }
        }
    }

    /**
     * Returns recent prior utterances for `appId` joined by `\n`, omitting text
     * already present in `currentSurrText`. Always returns `""` on sensitive fields.
     */
    fun getSoftPriorContext(
        appId: String,
        currentSurrText: String,
        isSensitive: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        maxChars: Int = MAX_PRIOR_CHARS,
    ): String {
        if (isSensitive) return ""
        val key = normalizeAppKey(appId)
        synchronized(lock) {
            val buf = buffers[key] ?: return ""
            pruneAppLocked(buf, nowMs)
            if (buf.committed.isEmpty() && buf.activeSentence.isEmpty()) {
                return ""
            }
            val normSurr = currentSurrText.trim()
            val parts = ArrayList<String>(buf.committed.size + 1)
            for (u in buf.committed) {
                if (isRedundantWithSurr(u.text, normSurr)) {
                    continue
                }
                parts.add(u.text)
            }
            val active = buf.activeSentence.toString().trim()
            if (active.isNotEmpty() && containsHan(active) &&
                (nowMs - buf.lastActiveMs <= TTL_MS) &&
                !isRedundantWithSurr(active, normSurr)
            ) {
                parts.add(active)
            }
            if (parts.isEmpty()) return ""

            // Keep the most recent turns within budget.
            val budget = maxChars.coerceIn(32, MAX_PRIOR_CHARS)
            val selected = ArrayList<String>(parts.size)
            var totalChars = 0
            for (i in parts.indices.reversed()) {
                val p = parts[i]
                val extra = if (selected.isEmpty()) p.length else p.length + 1
                if (totalChars + extra > budget) {
                    if (selected.isEmpty()) {
                        selected.add(tailSafe(p, budget))
                    }
                    break
                }
                selected.add(p)
                totalChars += extra
            }
            selected.reverse()
            return selected.joinToString("\n")
        }
    }

    fun clearApp(appId: String) {
        val key = normalizeAppKey(appId)
        synchronized(lock) {
            buffers.remove(key)
        }
    }

    fun clearAll() {
        synchronized(lock) {
            buffers.clear()
        }
    }

    fun forgetWord(word: String) {
        if (word.isEmpty()) return
        synchronized(lock) {
            for ((_, buf) in buffers) {
                val filtered = buf.committed.filterNot { it.text.contains(word) }
                if (filtered.size != buf.committed.size) {
                    buf.committed.clear()
                    filtered.forEach { buf.committed.addLast(it) }
                }
                if (buf.activeSentence.contains(word)) {
                    buf.activeSentence.setLength(0)
                }
            }
        }
    }

    fun stats(nowMs: Long = System.currentTimeMillis()): BufferStats {
        synchronized(lock) {
            pruneExpiredLocked(nowMs)
            var count = 0
            var apps = 0
            for ((_, buf) in buffers) {
                val n = buf.committed.size + if (buf.activeSentence.isNotEmpty()) 1 else 0
                if (n > 0) {
                    apps++
                    count += n
                }
            }
            return BufferStats(activeApps = apps, utteranceCount = count)
        }
    }

    private fun flushActiveLocked(buf: AppBuffer, nowMs: Long) {
        val s = buf.activeSentence.toString().trim()
        buf.activeSentence.setLength(0)
        if (s.isEmpty() || !containsHan(s)) return
        val capped = if (s.length > MAX_UTTERANCE_CHARS) tailSafe(s, MAX_UTTERANCE_CHARS) else s
        if (buf.committed.lastOrNull()?.text == capped) {
            buf.committed.removeLast()
        }
        buf.committed.addLast(Utterance(capped, nowMs))
        while (buf.committed.size > MAX_UTTERANCES_PER_APP) {
            buf.committed.removeFirst()
        }
    }

    private fun pruneAppLocked(buf: AppBuffer, nowMs: Long) {
        while (buf.committed.isNotEmpty() && nowMs - buf.committed.first().timestampMs > TTL_MS) {
            buf.committed.removeFirst()
        }
        if (buf.activeSentence.isNotEmpty() && buf.lastActiveMs > 0L && nowMs - buf.lastActiveMs > TTL_MS) {
            buf.activeSentence.setLength(0)
        }
    }

    private fun pruneExpiredLocked(nowMs: Long) {
        val it = buffers.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            pruneAppLocked(entry.value, nowMs)
            if (entry.value.committed.isEmpty() && entry.value.activeSentence.isEmpty()) {
                it.remove()
            }
        }
    }

    private fun evictExcessAppsLocked() {
        while (buffers.size > MAX_APPS) {
            var oldestKey: String? = null
            var oldestMs = Long.MAX_VALUE
            for ((k, v) in buffers) {
                if (v.lastActiveMs < oldestMs) {
                    oldestMs = v.lastActiveMs
                    oldestKey = k
                }
            }
            if (oldestKey != null) buffers.remove(oldestKey) else break
        }
    }

    private fun normalizeAppKey(appId: String): String =
        appId.trim().ifEmpty { "_global_" }

    private fun sanitize(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            when {
                ch == '\r' || ch == '\n' || ch == '\t' -> sb.append(' ')
                ch.code < 0x20 -> continue
                else -> sb.append(ch)
            }
        }
        return sb.toString().trim()
    }

    private fun isRedundantWithSurr(utterance: String, normSurr: String): Boolean {
        if (normSurr.isEmpty()) return false
        if (normSurr == utterance || normSurr.contains(utterance)) return true
        // Avoid dropping a prior turn just because the new sentence starts with a common
        // 1-3 character word (e.g. "我") that happened to end the previous turn.
        return normSurr.length >= 4 && utterance.endsWith(normSurr)
    }

    private fun isCleanEnglishWord(s: String): Boolean {
        if (s.length !in 2..20) return false
        var hasLetter = false
        for (ch in s) {
            when {
                ch in 'a'..'z' || ch in 'A'..'Z' -> hasLetter = true
                ch == '+' || ch == '#' || ch == '-' || ch == '_' -> {}
                else -> return false
            }
        }
        return hasLetter
    }

    private fun containsHan(s: String): Boolean {
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN) {
                return true
            }
            i += Character.charCount(cp)
        }
        return false
    }

    private fun isSentenceBreak(ch: Char): Boolean = when (ch) {
        '。', '！', '？', '!', '?', '；', ';' -> true
        else -> false
    }

    private fun tailSafe(s: String, maxChars: Int): String {
        if (s.length <= maxChars) return s
        var start = s.length - maxChars
        if (start > 0 && Character.isLowSurrogate(s[start])) {
            start++
        }
        return s.substring(start)
    }
}
