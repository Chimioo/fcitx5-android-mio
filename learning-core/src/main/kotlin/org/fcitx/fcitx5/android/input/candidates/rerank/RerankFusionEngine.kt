/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input.candidates.rerank

import org.fcitx.fcitx5.android.core.RerankResult
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.roundToInt

object RerankCandidateFlags {
    const val IS_PINYIN = 1 shl 0
    const val IS_EXACT = 1 shl 1
    const val IS_CORRECTION = 1 shl 2
    const val IS_PINNED = 1 shl 3
    const val IS_USER_DICT = 1 shl 4
    const val IS_PREDICT = 1 shl 5
    const val CORRECTION_LEARNING_DISABLED = 1 shl 6
    const val NO_ADAPT = 1 shl 7
    const val NO_HABIT_PREDICTION = 1 shl 8
    const val IS_EPHEMERAL = 1 shl 9
    const val IS_PREDICT_DICT = 1 shl 10
    const val HAS_REAL_PREDICT_SCORE = 1 shl 11
    const val IS_SPELL = 1 shl 12
    const val HAS_UNIGRAM_INFO = 1 shl 13

    private const val UNIGRAM_INFO_SHIFT = 16
    private const val UNIGRAM_INFO_MASK = 0xFF

    fun withUnigramSelfInfo(flags: Int, negLog10: Float): Int {
        val q = (negLog10 * 20f).roundToInt().coerceIn(0, UNIGRAM_INFO_MASK)
        return (flags and (UNIGRAM_INFO_MASK shl UNIGRAM_INFO_SHIFT).inv()) or
            HAS_UNIGRAM_INFO or (q shl UNIGRAM_INFO_SHIFT)
    }

    fun unigramSelfInfoOrNull(flags: Int): Float? {
        if ((flags and HAS_UNIGRAM_INFO) == 0) return null
        val q = (flags ushr UNIGRAM_INFO_SHIFT) and UNIGRAM_INFO_MASK
        return q / 20f
    }
}

data class CandidateScoreBreakdown(
    val text: String,
    val origRank: Int,
    val finalRank: Int,
    val baseTerm: Float,
    val personalTerm: Float,
    val copyTerm: Float,
    val finalScore: Float,
    val isCorrection: Boolean,
    val isUserDict: Boolean,
    val isPinned: Boolean,
)

data class RerankTraceEntry(
    val timestampMs: Long,
    val activeApp: String,
    val inputRole: Int,
    val contextTail: String,
    val elapsedMs: Double,
    val changed: Boolean,
    val changedTop: Boolean,
    val copyBoosted: Boolean,
    val candidates: List<CandidateScoreBreakdown>,
)

object RerankTraceStore {
    private const val MAX_ENTRIES = 24
    private val lock = Any()
    private val ring = ArrayDeque<RerankTraceEntry>(MAX_ENTRIES)

    fun record(entry: RerankTraceEntry) {
        synchronized(lock) {
            if (ring.size >= MAX_ENTRIES) {
                ring.removeFirst()
            }
            ring.addLast(entry)
        }
    }

    fun snapshot(): List<RerankTraceEntry> = synchronized(lock) {
        ring.toList().asReversed()
    }

    fun clear() {
        synchronized(lock) {
            ring.clear()
        }
    }
}

/**
 * Zero-Model Log10 Candidate Copy-Boost Engine.
 *
 * C++ `libime` is the single authority for persistent user habits, spatial correction,
 * ephemeral priming, and per-app preferences — all already baked into `baseScores`.
 * This engine preserves C++'s exact candidate ranking untouched unless [InContextCopyBooster]
 * detects a verbatim entity match in clipboard / editor / conversation context, and applies
 * exact-word protection via [CandidateRanking].
 */
object RerankFusionEngine {

    const val MAX_COMPETING_CANDIDATES = 20

    class QueuedJobToken(val isComposeChar: Boolean)

    private val pendingJobsLock = Any()
    private val pendingJobTokens = ArrayDeque<QueuedJobToken>(16)

    fun enqueueQueuedJob(isComposeChar: Boolean): QueuedJobToken {
        val token = QueuedJobToken(isComposeChar)
        synchronized(pendingJobsLock) {
            pendingJobTokens.addLast(token)
        }
        return token
    }

    fun releaseQueuedJob(token: QueuedJobToken) {
        synchronized(pendingJobsLock) {
            pendingJobTokens.remove(token)
        }
    }

    fun hasImmediateNextComposeJob(): Boolean = synchronized(pendingJobsLock) {
        pendingJobTokens.firstOrNull()?.isComposeChar == true
    }

    private data class SnapshotRecord(
        val generation: Long,
        val texts: List<String>,
        val moved: Set<Int>,
    )

    private val snapshotGen = AtomicLong(0L)
    private val snapshotLock = Any()
    private val recentSnapshots = ArrayDeque<SnapshotRecord>(8)
    private const val MAX_RECENT_SNAPSHOTS = 6

    fun updateLastSnapshot(candidates: Array<String>, order: IntArray?, changed: Boolean = order != null) {
        val gen = snapshotGen.incrementAndGet()
        if (candidates.isEmpty()) {
            synchronized(snapshotLock) {
                recentSnapshots.clear()
            }
            return
        }
        val moved: Set<Int>
        val reorderedTexts: List<String>
        if (order == null || !changed) {
            moved = emptySet()
            reorderedTexts = candidates.toList()
        } else {
            val movedSet = HashSet<Int>()
            val texts = ArrayList<String>(order.size)
            for (i in order.indices) {
                texts.add(candidates[order[i]])
                // Highlight only promoted slots (moved upward from a lower rank),
                // not candidates merely pushed downward by another promotion.
                if (order[i] > i) {
                    movedSet.add(i)
                }
            }
            moved = movedSet
            reorderedTexts = texts
        }
        val next = SnapshotRecord(gen, reorderedTexts, moved)
        synchronized(snapshotLock) {
            // Preserve monotonic order even if two threads finish slightly out of order.
            if (recentSnapshots.isNotEmpty() && recentSnapshots.last().generation > gen) {
                return
            }
            while (recentSnapshots.size >= MAX_RECENT_SNAPSHOTS) {
                recentSnapshots.removeFirst()
            }
            recentSnapshots.addLast(next)
        }
    }

    fun getMovedIndices(candidateTexts: Array<String>): Set<Int> {
        if (candidateTexts.isEmpty()) return emptySet()
        val snapshots = synchronized(snapshotLock) {
            if (recentSnapshots.isEmpty()) return emptySet()
            recentSnapshots.toList()
        }
        for (sIdx in snapshots.indices.reversed()) {
            val snapshot = snapshots[sIdx]
            val texts = snapshot.texts
            if (texts.isEmpty()) continue
            val prefixLen = min(candidateTexts.size, texts.size)
            var match = true
            for (i in 0 until prefixLen) {
                if (candidateTexts[i] != texts[i]) {
                    match = false
                    break
                }
            }
            if (match) {
                val moved = snapshot.moved
                val maxTracked = texts.size.coerceAtMost(24)
                return if (moved.isEmpty()) emptySet() else moved.filterTo(HashSet()) { it < maxTracked }
            }
        }
        return emptySet()
    }

    data class FusionInput(
        val context: String,
        val texts: List<String>,
        val baseScores: FloatArray,
        val personalScores: FloatArray,
        val spanLengths: IntArray,
        val flags: IntArray,
        val hasMeta: Boolean,
        val activeApp: String,
        val inputRole: Int,
        val exactProtectMargin: Float,
        val isPredict: Boolean = false,
        val softPriorContext: String = "",
        val enableConversationContext: Boolean = true,
        val isSensitive: Boolean = false,
        val clipboardOverride: String? = null,
        val followingContext: String = "",
    )

    data class FusionOutput(
        val result: RerankResult?,
        val trace: RerankTraceEntry?,
    )

    fun selectCompetingIndices(
        texts: List<String>,
        spanLengths: IntArray,
        flags: IntArray,
        hasMeta: Boolean,
        isPredict: Boolean = false,
        maxCompeting: Int = MAX_COMPETING_CANDIDATES,
    ): IntArray {
        val n = texts.size
        if (n < 2) return IntArray(0)

        if (isPredict) {
            val indices = ArrayList<Int>(min(n, maxCompeting))
            for (i in 0 until n) {
                val f = if (i < flags.size) flags[i] else 0
                if ((f and RerankCandidateFlags.IS_PINNED) != 0) continue
                val c = texts[i]
                if (c.isNotEmpty() && (containsHan(c) || isMixedOrEnglishCandidate(c))) {
                    indices.add(i)
                    if (indices.size >= maxCompeting) break
                }
            }
            return if (indices.size >= 2) indices.toIntArray() else IntArray(0)
        }

        var anchorIdx = -1
        for (i in 0 until n) {
            val f = if (i < flags.size) flags[i] else 0
            if ((f and RerankCandidateFlags.IS_PINNED) != 0) continue
            anchorIdx = i
            break
        }
        if (anchorIdx < 0) return IntArray(0)
        val anchorText = texts[anchorIdx]
        if (anchorText.isEmpty() || (!containsHan(anchorText) && !isMixedOrEnglishCandidate(anchorText))) {
            return IntArray(0)
        }

        val targetSpan = if (hasMeta && anchorIdx < spanLengths.size) spanLengths[anchorIdx] else -1
        var hanTargetCpLen = -1
        for (i in anchorIdx until n) {
            val f = if (i < flags.size) flags[i] else 0
            if ((f and RerankCandidateFlags.IS_PINNED) != 0) continue
            if (hasMeta && targetSpan > 0 && i < spanLengths.size && spanLengths[i] != targetSpan) continue
            val c = texts[i]
            if (c.isNotEmpty() && containsHan(c)) {
                hanTargetCpLen = c.codePointCount(0, c.length)
                break
            }
        }
        val targetCpLen = if (hanTargetCpLen > 0) hanTargetCpLen else anchorText.codePointCount(0, anchorText.length)

        val indices = ArrayList<Int>(min(n, maxCompeting))
        for (i in anchorIdx until n) {
            val f = if (i < flags.size) flags[i] else 0
            if ((f and RerankCandidateFlags.IS_PINNED) != 0) continue
            val c = texts[i]
            if (c.isEmpty()) continue
            if (hasMeta && targetSpan > 0 && i < spanLengths.size) {
                if (spanLengths[i] != targetSpan) continue
                val cpLen = c.codePointCount(0, c.length)
                val isSpell = (f and RerankCandidateFlags.IS_SPELL) != 0
                if (!containsHan(c) && (!isSpell && !isMixedOrEnglishCandidate(c) || cpLen > targetSpan + 4)) continue
                if (containsHan(c) && cpLen != targetCpLen &&
                    (targetCpLen == 1 || cpLen == 1 || abs(cpLen - targetCpLen) > 1)
                ) continue
            } else {
                if (!containsHan(c)) continue
                if (c.codePointCount(0, c.length) != targetCpLen) continue
            }
            indices.add(i)
            if (indices.size >= maxCompeting) break
        }
        return if (indices.size >= 2) indices.toIntArray() else IntArray(0)
    }

    /**
     * Zero-model copy-boost pass.
     * Preserves C++'s exact candidate ranking untouched unless [InContextCopyBooster]
     * detects a verbatim entity match in clipboard / editor / conversation context.
     */
    fun fuseCopyOnly(input: FusionInput): FusionOutput {
        if (input.isSensitive || input.isPredict || input.texts.size < 2) {
            return FusionOutput(result = null, trace = null)
        }
        val softPrior = if (input.enableConversationContext && input.inputRole != 1) {
            input.softPriorContext
        } else {
            ""
        }
        if (!InContextCopyBooster.hasActiveSource(
                input.context, softPrior, input.clipboardOverride,
                followingContext = input.followingContext,
                activeApp = input.activeApp,
            )
        ) {
            return FusionOutput(result = null, trace = null)
        }
        val startNs = System.nanoTime()
        val competingIndices = selectCompetingIndices(
            texts = input.texts,
            spanLengths = input.spanLengths,
            flags = input.flags,
            hasMeta = input.hasMeta,
            isPredict = false,
        )
        if (competingIndices.size < 2) {
            return FusionOutput(result = null, trace = null)
        }
        val rawCopyBoosts = InContextCopyBooster.computeCopyBoosts(
            texts = input.texts,
            competingIndices = competingIndices,
            editorContext = input.context,
            softPriorContext = softPrior,
            isPredict = false,
            isSensitive = false,
            clipboardOverride = input.clipboardOverride,
            flags = input.flags,
            followingContext = input.followingContext,
            activeApp = input.activeApp,
        )
        if (rawCopyBoosts.all { it <= 0.05f }) {
            return FusionOutput(result = null, trace = null)
        }

        val n = input.texts.size
        val k = competingIndices.size

        // Deduplicate C++ L0 ephemeral & UserTwin topic/personal boost vs Kotlin copy boost,
        // and respect negative personalScore (recently undone/rejected candidates).
        val copyBoosts = FloatArray(k) { slot ->
            val origIdx = competingIndices[slot]
            val f = if (origIdx < input.flags.size) input.flags[origIdx] else 0
            val personalScore = if (origIdx < input.personalScores.size) input.personalScores[origIdx] else 0f
            val raw = rawCopyBoosts[slot]
            when {
                personalScore < -0.15f -> 0f
                (f and RerankCandidateFlags.IS_EPHEMERAL) != 0 -> min(raw, 0.35f)
                personalScore >= 0.85f -> min(raw, 0.35f)
                personalScore >= 0.55f -> min(raw, 0.65f)
                else -> raw
            }
        }

        val anchorBase = if (input.hasMeta && competingIndices[0] < input.baseScores.size) {
            input.baseScores[competingIndices[0]]
        } else {
            0f
        }

        val finalScores = FloatArray(k)
        val baseTerms = FloatArray(k)
        val personalTerms = FloatArray(k)

        for (slot in 0 until k) {
            val origIdx = competingIndices[slot]
            val personalScore = if (origIdx < input.personalScores.size) input.personalScores[origIdx] else 0f

            // C++ baseScores already incorporates all persistent learning, habits, spatial, and ephemeral scores.
            val baseTerm = if (input.hasMeta && origIdx < input.baseScores.size) {
                input.baseScores[origIdx] - anchorBase
            } else {
                -0.42f * ln(origIdx + 1.0f) + personalScore * 0.72f
            }

            val copyTerm = copyBoosts[slot]
            baseTerms[slot] = baseTerm
            personalTerms[slot] = personalScore
            finalScores[slot] = baseTerm + copyTerm
        }

        val ranking = CandidateRanking(
            indices = competingIndices,
            flags = input.flags,
            personalTerms = personalTerms,
            exactProtectMargin = if (input.hasMeta) {
                input.exactProtectMargin.coerceIn(0.05f, 2.2f)
            } else {
                null
            },
            copyBoosts = copyBoosts,
        )
        val sortedSlots = ranking.sort(finalScores)

        var changed = false
        for (pos in 0 until k) {
            if (sortedSlots[pos] != pos) {
                changed = true
                break
            }
        }

        val order = IntArray(n) { it }
        for (pos in 0 until k) {
            order[competingIndices[pos]] = competingIndices[sortedSlots[pos]]
        }
        val changedTop = order.isNotEmpty() && order[0] != 0

        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        val traceCandidates = sortedSlots.take(6).mapIndexed { displayPos, slot ->
            val origIdx = competingIndices[slot]
            val f = if (origIdx < input.flags.size) input.flags[origIdx] else 0
            CandidateScoreBreakdown(
                text = input.texts[origIdx],
                origRank = origIdx,
                finalRank = competingIndices[displayPos],
                baseTerm = baseTerms[slot],
                personalTerm = personalTerms[slot],
                copyTerm = copyBoosts[slot],
                finalScore = finalScores[slot],
                isCorrection = (f and RerankCandidateFlags.IS_CORRECTION) != 0,
                isUserDict = (f and RerankCandidateFlags.IS_USER_DICT) != 0,
                isPinned = (f and RerankCandidateFlags.IS_PINNED) != 0,
            )
        }
        val ctxTail = when {
            input.context.length > 18 -> "…" + input.context.takeLast(18)
            input.context.isNotEmpty() -> input.context
            softPrior.isNotEmpty() -> "[对话]…" + softPrior.takeLast(14)
            else -> ""
        }
        val trace = RerankTraceEntry(
            timestampMs = System.currentTimeMillis(),
            activeApp = input.activeApp,
            inputRole = input.inputRole,
            contextTail = ctxTail,
            elapsedMs = elapsedMs,
            changed = changed,
            changedTop = changedTop,
            copyBoosted = copyBoosts.any { it > 0.05f },
            candidates = traceCandidates,
        )

        return FusionOutput(
            result = RerankResult(
                order = order,
                changed = changed,
                changedTop = changedTop,
            ),
            trace = trace,
        )
    }

    private fun isMixedOrEnglishCandidate(text: String): Boolean {
        if (text.length !in 2..20) return false
        var hasLetter = false
        for (ch in text) {
            when {
                ch in 'a'..'z' || ch in 'A'..'Z' -> hasLetter = true
                ch in '0'..'9' || ch == '+' || ch == '#' || ch == '-' || ch == '_' || ch == '.' -> {}
                else -> return false
            }
        }
        return hasLetter
    }

    private fun containsHan(text: String): Boolean {
        var offset = 0
        while (offset < text.length) {
            val cp = text.codePointAt(offset)
            if (Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN) {
                return true
            }
            offset += Character.charCount(cp)
        }
        return false
    }
}
