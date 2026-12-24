/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Chimioo
 */
package org.fcitx.fcitx5.android

import org.fcitx.fcitx5.android.core.LearningSession
import org.fcitx.fcitx5.android.input.candidates.rerank.ConversationContextBuffer
import org.fcitx.fcitx5.android.input.candidates.rerank.EditorEditTracker
import org.fcitx.fcitx5.android.input.candidates.rerank.InContextCopyBooster
import org.fcitx.fcitx5.android.input.candidates.rerank.RecentCommitUndoTracker
import org.junit.Assert.*
import org.junit.Test

class LearningRegressionTest {
    @Test
    fun staleEditorWorkCannotFollowFocusOrClear() {
        val session = LearningSession("app.a")
        assertTrue(session.matches("app.a", false))
        assertFalse(session.matches("app.b", false))
        assertFalse(session.matches("app.a", true))
        LearningSession.invalidate()
        assertFalse(session.matches("app.a", false))
        assertTrue(LearningSession("app.a").matches("app.a", false))
    }

    private fun beginRetype() = EditorEditTracker().apply {
        observe("ios", "", 3, 3)
        for (pos in 3 downTo 1) onBackspace(pos, pos, 1000L - pos)
        assertNull(onCommit(0, "i", 1100))
        observe("i", "", 1, 1)
        assertNull(onCommit(1, "O", 1200))
    }

    @Test
    fun characterCommitsProduceOneCompleteCorrection() {
        val tracker = beginRetype()
        tracker.observe("iO", "", 2, 2)
        assertEquals("ios" to "iOS", tracker.onCommit(2, "S", 1300))
        assertNull(tracker.onCommit(3, "S", 1400))
    }

    @Test
    fun interruptedCorrectionsAreDiscarded() {
        assertNull(beginRetype().onCommit(2, "S", 7000))
        assertNull(beginRetype().onCommit(1, "S", 1300))
        assertNull(beginRetype().onCommit(2, "X", 1300))
        assertNull(beginRetype().apply { clear() }.onCommit(2, "S", 1300))
        assertNull(beginRetype().apply { observe("xx", "", 2, 2) }.onCommit(2, "S", 1300))
    }

    @Test
    fun longDocumentSlidingWindowPreservesRapidBackspaceReplacement() {
        // Simulates a 600-char document where getTextBeforeCursor(512, 0) shifts left on backspace
        val fullDoc = "甲".repeat(598) + "世界"
        val tracker = EditorEditTracker()
        tracker.observe(fullDoc.substring(88, 600), "", 600, 600)
        // Rapidly backspace both chars of "世界" before editor sends intermediate observe
        tracker.onBackspace(600, 600, 1000L)
        tracker.onBackspace(599, 599, 1010L)
        // Delayed Android onUpdateSelection arrives for intermediate cursor 599 with shifted 512-char window
        tracker.observe(fullDoc.substring(87, 599), "", 599, 599)
        // Final commit replaces "世界" with "视界"
        assertEquals("世界" to "视界", tracker.onCommit(598, "视界", 1200L))
    }

    @Test
    fun conversationBufferPartialSuffixUndoPreservesRemainingText() {
        ConversationContextBuffer.clearAll()
        val now = 1_000_000L
        ConversationContextBuffer.appendCommit("com.test.chat", "苹果手机", isSensitive = false, nowMs = now)
        // Deleting only the trailing character trims suffix without erasing the whole phrase
        ConversationContextBuffer.undoLatestCommit("com.test.chat", "机", nowMs = now + 100L)
        val remaining = ConversationContextBuffer.getSoftPriorContext(
            appId = "com.test.chat",
            currentSurrText = "",
            isSensitive = false,
            nowMs = now + 200L,
        )
        assertEquals("苹果手", remaining)
        ConversationContextBuffer.clearAll()
    }

    @Test
    fun inContextCopyBoosterBlocksImmediateAndSuffixEchoesButKeepsLegalReduplication() {
        InContextCopyBooster.clearClipboard()
        // Direct immediate-tail echo helper checks
        assertTrue(InContextCopyBooster.isImmediateTailEcho("今天没问题", "问题"))
        assertTrue(InContextCopyBooster.isImmediateTailEcho("今天没问题", "没问题"))
        assertTrue(InContextCopyBooster.isImmediateTailEcho("启动项目", "项目"))
        assertTrue(InContextCopyBooster.isImmediateTailEcho("考虑考虑", "考虑"))
        // Legal ABAB Chinese reduplication is allowed once, blocked on triple stutter
        assertFalse(InContextCopyBooster.isImmediateTailEcho("先考虑", "考虑"))
        assertFalse(InContextCopyBooster.isImmediateTailEcho("你先休息", "休息"))

        // End-to-end computeCopyBoosts: suffix/exact echoes after trailing punctuation get 0 boost,
        // while a distinct entity from clipboard/editor still receives copy boost.
        val texts = listOf("问题", "没问题", "量子芯片", "考虑")
        val boosts = InContextCopyBooster.computeCopyBoosts(
            texts = texts,
            competingIndices = intArrayOf(0, 1, 2, 3),
            editorContext = "刚才讨论量子芯片，没问题。",
            softPriorContext = "",
            isPredict = false,
            isSensitive = false,
            clipboardOverride = "量子芯片 没问题 问题 考虑",
            nowMs = 1_000_000L,
        )
        assertEquals(0f, boosts[0], 1e-6f) // "问题" suffix-overlap echo of "没问题。"
        assertEquals(0f, boosts[1], 1e-6f) // "没问题" exact echo of "没问题。"
        assertTrue(boosts[2] > 0f)         // "量子芯片" earlier entity in editor/clipboard still boosts

        // Legal ABAB reduplication ("先考虑" -> "考虑") is not blocked as an echo
        val redupBoosts = InContextCopyBooster.computeCopyBoosts(
            texts = listOf("考虑"),
            competingIndices = intArrayOf(0),
            editorContext = "这件事先考虑",
            softPriorContext = "",
            isPredict = false,
            isSensitive = false,
            clipboardOverride = "考虑",
            nowMs = 1_000_000L,
        )
        assertTrue(redupBoosts[0] > 0f)

        // Triple stutter ("先考虑考虑" -> "考虑") IS blocked
        val tripleBoosts = InContextCopyBooster.computeCopyBoosts(
            texts = listOf("考虑"),
            competingIndices = intArrayOf(0),
            editorContext = "这件事先考虑考虑",
            softPriorContext = "",
            isPredict = false,
            isSensitive = false,
            clipboardOverride = "考虑",
            nowMs = 1_000_000L,
        )
        assertEquals(0f, tripleBoosts[0], 1e-6f)
    }

    @Test
    fun inContextCopyBoosterIsolatesClipboardBySourceApp() {
        InContextCopyBooster.clearClipboard()
        val now = 2_000_000L
        InContextCopyBooster.onClipboardUpdated(
            text = "量子纠错芯片",
            isSensitive = false,
            nowMs = now,
            sourceApp = "com.app.alpha",
        )
        val sameAppBoosts = InContextCopyBooster.computeCopyBoosts(
            texts = listOf("量子纠错芯片", "天气"),
            competingIndices = intArrayOf(0, 1),
            editorContext = "",
            softPriorContext = "",
            isPredict = false,
            isSensitive = false,
            nowMs = now + 100L,
            activeApp = "com.app.alpha",
        )
        assertTrue(sameAppBoosts[0] > 0f)

        val otherAppBoosts = InContextCopyBooster.computeCopyBoosts(
            texts = listOf("量子纠错芯片", "天气"),
            competingIndices = intArrayOf(0, 1),
            editorContext = "",
            softPriorContext = "",
            isPredict = false,
            isSensitive = false,
            nowMs = now + 100L,
            activeApp = "com.app.beta",
        )
        assertEquals(0f, otherAppBoosts[0], 1e-6f)
        InContextCopyBooster.clearClipboard()
    }

    @Test
    fun recentCommitUndoTrackerSupportsMultiStepBackspaceAndIgnoresNonTailCut() {
        val tracker = RecentCommitUndoTracker()
        val t0 = 10_000L
        // Commit "今天" (0..2) then "天气" (2..4)
        tracker.recordCommit(endCursor = 2, charLength = 2, nowMs = t0)
        tracker.recordCommit(endCursor = 4, charLength = 2, nowMs = t0 + 500L)

        // Cutting earlier text [0, 1] does NOT touch tail cursor 4 -> must NOT undo!
        assertEquals(0, tracker.onDeleteSelection(0, 1, t0 + 600L))

        // Backspace #1 at cursor 4 -> unlearns "天气" (cursor moves 4 -> 3)
        assertTrue(tracker.onBackspace(4, 4, t0 + 700L))
        // Backspace #2 at cursor 3 -> finishes deleting "天气" without double-undoing "今天"
        assertFalse(tracker.onBackspace(3, 3, t0 + 800L))
        // Backspace #3 at cursor 2 -> unlearns "今天" (within 15s window!)
        assertTrue(tracker.onBackspace(2, 2, t0 + 11_000L))
        // Backspace #4 at cursor 1 -> finishes deleting "今天"
        assertFalse(tracker.onBackspace(1, 1, t0 + 11_100L))
        // Nothing left to unlearn
        assertFalse(tracker.onBackspace(0, 0, t0 + 11_200L))

        // Selecting and deleting across two committed words at the tail unlearns both
        tracker.recordCommit(endCursor = 2, charLength = 2, nowMs = t0 + 20_000L)
        tracker.recordCommit(endCursor = 5, charLength = 3, nowMs = t0 + 20_200L)
        assertEquals(2, tracker.onDeleteSelection(0, 5, t0 + 20_500L))

        // Expired entry (> 15s) is ignored
        tracker.recordCommit(endCursor = 3, charLength = 3, nowMs = t0 + 30_000L)
        assertFalse(tracker.onBackspace(3, 3, t0 + 46_000L))
    }
}
