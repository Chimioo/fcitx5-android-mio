/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input.candidates.rerank

/**
 * Tracks up to [MAX_DEPTH] recent committed words' tail cursors within a [TTL_MS]
 * window so consecutive backspaces across multi-character words and multiple
 * adjacent commits accurately notify the C++ undo stack, while edits elsewhere
 * in the editor (such as cutting old text) never trigger false learning undos.
 */
class RecentCommitUndoTracker(
    private val maxDepth: Int = MAX_DEPTH,
    private val ttlMs: Long = TTL_MS,
) {
    companion object {
        const val MAX_DEPTH = 4
        const val TTL_MS = 15_000L
    }

    private data class Entry(
        var endCursor: Int,
        var remainingChars: Int,
        val uptimeMs: Long,
        var unlearned: Boolean = false,
    )

    private val stack = ArrayDeque<Entry>(maxDepth + 1)

    private fun pruneExpired(nowMs: Long) {
        while (stack.isNotEmpty()) {
            val elapsed = nowMs - stack.first().uptimeMs
            if (elapsed !in 0L..ttlMs) {
                stack.removeFirst()
            } else {
                break
            }
        }
    }

    fun clear() {
        stack.clear()
    }

    fun recordCommit(endCursor: Int, charLength: Int, nowMs: Long) {
        pruneExpired(nowMs)
        if (endCursor < 0 || charLength <= 0) {
            stack.clear()
            return
        }
        // If the new commit did not continue at or after the prior tail, start fresh.
        val prev = stack.lastOrNull()
        if (prev != null && endCursor - charLength != prev.endCursor) {
            stack.clear()
        }
        stack.addLast(Entry(endCursor = endCursor, remainingChars = charLength, uptimeMs = nowMs))
        while (stack.size > maxDepth) {
            stack.removeFirst()
        }
    }

    /**
     * Handles a single-character backspace at `[selStart, selEnd]`.
     * Returns `true` when the engine should pop and unlearn one recent commit.
     */
    fun onBackspace(selStart: Int, selEnd: Int, nowMs: Long): Boolean {
        pruneExpired(nowMs)
        if (selStart != selEnd || stack.isEmpty()) return false
        val top = stack.last()
        if (selEnd != top.endCursor) return false
        val shouldUnlearn = !top.unlearned
        top.unlearned = true
        top.endCursor -= 1
        top.remainingChars -= 1
        if (top.remainingChars <= 0) {
            stack.removeLast()
        }
        return shouldUnlearn
    }

    /**
     * Handles deleting or cutting an active selection `[selStart, selEnd]`.
     * Returns how many distinct recent commits at the tail should be unlearned
     * (0 when the selection does not end at the recent commit tail).
     */
    fun onDeleteSelection(selStart: Int, selEnd: Int, nowMs: Long): Int {
        pruneExpired(nowMs)
        if (selEnd <= selStart || stack.isEmpty()) return 0
        val top = stack.last()
        if (selEnd != top.endCursor) {
            return 0
        }
        var toDelete = selEnd - selStart
        var unlearnCount = 0
        while (toDelete > 0 && stack.isNotEmpty()) {
            val cur = stack.last()
            if (!cur.unlearned) {
                cur.unlearned = true
                unlearnCount++
            }
            if (toDelete >= cur.remainingChars) {
                toDelete -= cur.remainingChars
                stack.removeLast()
            } else {
                cur.remainingChars -= toDelete
                cur.endCursor -= toDelete
                toDelete = 0
            }
        }
        return unlearnCount
    }
}
