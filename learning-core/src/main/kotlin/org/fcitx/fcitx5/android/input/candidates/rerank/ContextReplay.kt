/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input.candidates.rerank

internal class CandidateRanking(
    val indices: IntArray,
    private val flags: IntArray,
    private val personalTerms: FloatArray,
    private val exactProtectMargin: Float?,
    private val copyBoosts: FloatArray = FloatArray(0),
) {
    fun sort(scores: FloatArray): List<Int> {
        // Slot order is the stable tie-break used by the decoder.
        // Candidates without context copy boost (copyBoost <= 0) must keep
        // their C++-protected relative order; only copy-boosted candidates may
        // promote upward by fused score.
        val sorted = if (copyBoosts.isNotEmpty()) {
            val unboosted = scores.indices.filter { copyBoosts.getOrElse(it) { 0f } <= 0f }
            val boosted = scores.indices.filter { copyBoosts.getOrElse(it) { 0f } > 0f }
                .sortedWith { a, b ->
                    val cmp = scores[b].compareTo(scores[a])
                    if (cmp != 0) cmp else a.compareTo(b)
                }
            if (boosted.isEmpty()) {
                unboosted
            } else {
                val merged = unboosted.toMutableList()
                var minInsertPos = 0
                for (b in boosted) {
                    var insertPos = minInsertPos
                    while (insertPos < merged.size) {
                        val u = merged[insertPos]
                        val uIsBoosted = copyBoosts.getOrElse(u) { 0f } > 0f
                        if (!uIsBoosted && (b < u || scores[b] > scores[u])) {
                            break
                        }
                        insertPos++
                    }
                    merged.add(insertPos, b)
                    minInsertPos = insertPos + 1
                }
                merged
            }
        } else {
            scores.indices.sortedWith { a, b ->
                val cmp = scores[b].compareTo(scores[a])
                if (cmp != 0) cmp else a.compareTo(b)
            }
        }
        if (exactProtectMargin == null || sorted.size < 2) return sorted
        fun hasFlag(slot: Int, flag: Int) = flags.getOrElse(indices[slot]) { 0 } and flag != 0
        fun exact(slot: Int) = hasFlag(slot, RerankCandidateFlags.IS_EXACT) &&
            !hasFlag(slot, RerankCandidateFlags.IS_CORRECTION)

        val protectTop3Exact = indices.size >= 3 &&
            (0 until 3).all { !hasFlag(it, RerankCandidateFlags.IS_CORRECTION) }
        val bestExact = sorted.firstOrNull(::exact) ?: return sorted
        // Mirror the decoder on competing slots only. A close correction can
        // stay visible without several similar guesses displacing exact words.
        val result = sorted.toMutableList()
        var shownAlternative = false
        for (pos in 0 until minOf(3, result.size)) {
            val slot = result[pos]
            val slotCopy = copyBoosts.getOrElse(slot) { 0f }
            val marginOk = scores[slot] - scores[bestExact] >= exactProtectMargin
            val bypassByMargin = marginOk ||
                (!protectTop3Exact && personalTerms[slot] >= 1.2f)
            if (!hasFlag(slot, RerankCandidateFlags.IS_CORRECTION) ||
                (!(protectTop3Exact && slotCopy <= 0f) && bypassByMargin)
            ) continue
            if (!(protectTop3Exact && slotCopy <= 0f) && pos > 0 && !shownAlternative) {
                shownAlternative = true
                continue
            }
            val next = (pos + 1 until result.size).firstOrNull { exact(result[it]) } ?: break
            result.add(pos, result.removeAt(next))
        }
        return result
    }
}
