/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input.candidates.rerank

import kotlin.math.max
import kotlin.math.min

/**
 * Zero-model, sub-50µs in-context copy mechanism and high-precision entity extractor.
 *
 * When a candidate verbatim-matches a non-stopword entity already present in the
 * current editor context, recent conversation turns, or recent non-sensitive clipboard,
 * it receives a bounded log10 copy boost so rare names, acronyms, and project terms
 * jump straight to Top-1 on the very first occurrence with zero neural model overhead.
 */
object InContextCopyBooster {

    const val CLIPBOARD_TTL_MS = 180_000L
    private const val MAX_CLIPBOARD_SLOTS = 4
    private const val MAX_CLIPBOARD_CHARS = 512
    private const val MAX_SCAN_CHARS = 4096
    private const val MAX_COPY_BOOST_LOG10 = 1.35f
    private const val MAX_SUBSEG_BOOST_LOG10 = 0.95f
    private const val MAX_PRIMED_ENTITIES = 24

    private val HAN_FUNCTION_BOUNDARY = hashSetOf(
        '的', '了', '是', '在', '我', '你', '他', '她', '它', '们', '这', '那',
        '个', '和', '与', '就', '都', '而', '及', '着', '把', '被', '让', '给',
        '从', '向', '对', '为', '地', '得', '啊', '呢', '吧', '吗', '呀', '哦',
        '哈', '嗯', '也', '还', '很', '太', '更', '最', '要', '会', '能', '可',
        '以', '不', '没', '有', '到', '说', '去', '来', '上', '下', '中', '里',
        '人', '一', '二', '三', '几', '些', '样', '么', '什', '怎',
    )

    // Static KenLM unigram self-information (-log10 P_static(w)) rarity ramp for Han candidates.
    // Common function words (~2.0..3.3) smoothly decay to 0 without any hardcoded stopword list,
    // while domain terms (~4.3..5.2) and proper nouns / OOV (>=5.2) scale up to full boost.
    private const val TAU_HAN_COMMON = 3.35f
    private const val TAU_HAN_RARE = 5.20f

    private data class ClipSlot(
        val text: String,
        val timestampMs: Long,
        val sourceApp: String = "",
    )

    private fun slotVisibleInApp(slot: ClipSlot, activeApp: String): Boolean =
        slot.sourceApp.isEmpty() || activeApp.isEmpty() || slot.sourceApp == activeApp

    private val lock = Any()
    private val recentClipboardRing = ArrayDeque<ClipSlot>(MAX_CLIPBOARD_SLOTS + 1)

    private val URL_REGEX = Regex("""(?:https?://|www\.)\S{1,256}""", RegexOption.IGNORE_CASE)
    private val EMAIL_REGEX = Regex("""[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9.-]{1,128}\.[A-Za-z]{2,24}""")
    private val ZH_CODE_REGEX = Regex(
        """(?:验证码|校验码|动态码|提取码|取件码|安全码|确认码|激活码|授权码|口令码|认证码|随机码|短信码)\s*(?:是|为|:|：|=)?\s*([A-Za-z0-9]{4,8}|(?:\d{1,3}-){1,3}\d{1,4})(?![A-Za-z0-9])"""
    )
    private val EN_CODE_REGEX = Regex(
        """(?i)\b(?:verification\s+code|security\s+code|auth(?:entication)?\s+code|passcode|pin\s+code|otp|code)(?:\s*(?::|：|=|\bis\b)\s*|\s+)([A-Za-z0-9]{4,8})(?![A-Za-z0-9])"""
    )
    private val SUFFIX_CODE_REGEX = Regex(
        """(?i)(?<![A-Za-z0-9])(\d{4,8})\s*(?:is\s+your\s+(?:verification|security|auth(?:entication)?|otp)\s+code|[（(]\s*(?:验证码|校验码|动态码)\s*[)）])"""
    )
    private val CODE_REGEXES = arrayOf(ZH_CODE_REGEX, EN_CODE_REGEX, SUFFIX_CODE_REGEX)

    private fun extractVerificationCodes(text: String): List<String> {
        val codes = ArrayList<String>()
        for (regex in CODE_REGEXES) {
            for (m in regex.findAll(text)) {
                val code = m.groups[1]?.value ?: continue
                if (code.any { it.isDigit() }) codes.add(code)
            }
        }
        return codes
    }

    private val LEGAL_REDUPLICABLE_DOUBLE_HAN = hashSetOf(
        "休息", "放松", "考虑", "研究", "商量", "讨论", "沟通", "交流",
        "了解", "学习", "练习", "锻炼", "调整", "整理", "清理", "检查",
        "核对", "确认", "测试", "体验", "尝试", "感受", "体会", "思考",
        "琢磨", "打听", "观察", "照顾", "收拾", "打扫", "活动", "溜达",
        "散步", "热闹", "高兴", "开心", "舒服", "明白", "清楚", "仔细",
        "认真", "好好", "慢慢", "轻轻", "悄悄", "哈哈", "呵呵", "嘿嘿",
        "嘻嘻", "谢谢", "拜拜", "辛苦", "帮忙", "解释", "介绍", "说明",
        "汇报", "总结", "复盘", "反思", "对比", "比较", "评估", "规划",
        "安排", "准备", "复习", "预习", "巩固", "消化", "适应", "配合",
        "协调", "平衡", "优化", "改进", "改善", "完善", "梳理", "排查",
        "验证", "校验", "演示", "展示", "表现", "培养", "提醒", "鼓励",
        "安慰", "陪伴", "招待", "感谢", "欣赏", "品尝", "回味", "回忆",
    )

    private fun trimTrailingSpaceAndPunc(raw: String): String {
        var end = raw.length
        while (end > 0) {
            val cp = raw.codePointBefore(end)
            val type = Character.getType(cp)
            val isSpaceOrPunc = Character.isWhitespace(cp) ||
                type == Character.CONNECTOR_PUNCTUATION.toInt() ||
                type == Character.DASH_PUNCTUATION.toInt() ||
                type == Character.START_PUNCTUATION.toInt() ||
                type == Character.END_PUNCTUATION.toInt() ||
                type == Character.INITIAL_QUOTE_PUNCTUATION.toInt() ||
                type == Character.FINAL_QUOTE_PUNCTUATION.toInt() ||
                type == Character.OTHER_PUNCTUATION.toInt()
            if (!isSpaceOrPunc) break
            end -= Character.charCount(cp)
        }
        return if (end == raw.length) raw else raw.substring(0, end)
    }

    internal fun isImmediateTailEcho(editorTrimmed: String, cand: String): Boolean {
        if (editorTrimmed.isEmpty() || cand.isEmpty()) return false
        if (!editorTrimmed.endsWith(cand)) return false
        // Allow genuine 2-char ABAB Chinese reduplication (e.g. "考虑" -> "考虑")
        // unless it already ends with "考虑考虑" (triple stutter).
        if (cand in LEGAL_REDUPLICABLE_DOUBLE_HAN &&
            !editorTrimmed.endsWith(cand + cand)
        ) {
            return false
        }
        return true
    }

    private fun clampScanText(raw: String): String =
        if (raw.length > MAX_SCAN_CHARS) raw.substring(0, MAX_SCAN_CHARS) else raw

    private fun sanitizeMessage(raw: String): String {
        val bounded = clampScanText(raw)
        var stripped = bounded
        if (stripped.contains("://") || stripped.contains("www.", ignoreCase = true)) {
            stripped = URL_REGEX.replace(stripped, " ")
        }
        if (stripped.contains('@')) {
            stripped = EMAIL_REGEX.replace(stripped, " ")
        }
        for (code in extractVerificationCodes(stripped)) {
            stripped = stripped.replace(code, " ")
        }
        return stripped.trim()
    }

    fun onClipboardUpdated(
        text: String,
        isSensitive: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        sourceApp: String = "",
    ) {
        synchronized(lock) {
            pruneClipboardLocked(nowMs)
            if (isSensitive) {
                // Explicit sensitive clipboard clears cached clipboard slots.
                recentClipboardRing.clear()
                return
            }
            if (text.isBlank()) return
            // Ignore OTP / verification-code / URL-only / token clips WITHOUT
            // erasing earlier valid entity clips still within TTL.
            val bounded = clampScanText(text)
            if (extractVerificationCodes(bounded).isNotEmpty()) {
                return
            }
            val clean = sanitizeMessage(bounded)
            if (clean.length < 2 || looksLikeSensitiveToken(clean)) {
                return
            }
            val capped = if (clean.length > MAX_CLIPBOARD_CHARS) {
                clean.substring(0, MAX_CLIPBOARD_CHARS)
            } else {
                clean
            }
            recentClipboardRing.removeAll { it.text == capped && it.sourceApp == sourceApp }
            recentClipboardRing.addLast(ClipSlot(capped, nowMs, sourceApp))
            while (recentClipboardRing.size > MAX_CLIPBOARD_SLOTS) {
                recentClipboardRing.removeFirst()
            }
        }
    }

    private fun pruneClipboardLocked(nowMs: Long) {
        while (recentClipboardRing.isNotEmpty() &&
            nowMs - recentClipboardRing.first().timestampMs > CLIPBOARD_TTL_MS
        ) {
            recentClipboardRing.removeFirst()
        }
    }

    fun getActiveClipboard(
        nowMs: Long = System.currentTimeMillis(),
        activeApp: String = "",
    ): String {
        synchronized(lock) {
            pruneClipboardLocked(nowMs)
            val visible = recentClipboardRing.filter { slotVisibleInApp(it, activeApp) }
            if (visible.isEmpty()) return ""
            return if (visible.size == 1) {
                visible.last().text
            } else {
                visible.joinToString("\n") { it.text }
            }
        }
    }

    private fun getLatestClipboardSlot(
        nowMs: Long = System.currentTimeMillis(),
        activeApp: String = "",
    ): String {
        synchronized(lock) {
            pruneClipboardLocked(nowMs)
            return recentClipboardRing.lastOrNull { slotVisibleInApp(it, activeApp) }?.text.orEmpty()
        }
    }

    fun clearClipboard() {
        synchronized(lock) {
            recentClipboardRing.clear()
        }
    }

    fun forgetWord(word: String) {
        if (word.isEmpty()) return
        synchronized(lock) {
            recentClipboardRing.removeAll { it.text.contains(word) }
        }
    }

    fun hasActiveSource(
        editorContext: String,
        softPriorContext: String,
        clipboardOverride: String? = null,
        nowMs: Long = System.currentTimeMillis(),
        followingContext: String = "",
        activeApp: String = "",
    ): Boolean {
        if (editorContext.isNotEmpty() || softPriorContext.isNotEmpty() ||
            followingContext.isNotEmpty()
        ) {
            return true
        }
        val clipboard = clipboardOverride ?: getActiveClipboard(nowMs, activeApp)
        return clipboard.isNotEmpty()
    }

    /**
     * Computes bounded log10 copy boosts for each competing candidate.
     *
     * Uses continuous static-LM self-information gating (bit-packed into [flags] by C++
     * `queryRerankMeta`) for Han words and strict morphological distinctiveness + word
     * boundaries for ASCII/mixed tokens, with zero hardcoded stopword lists.
     */
    fun computeCopyBoosts(
        texts: List<String>,
        competingIndices: IntArray,
        editorContext: String,
        softPriorContext: String,
        isPredict: Boolean,
        isSensitive: Boolean,
        clipboardOverride: String? = null,
        nowMs: Long = System.currentTimeMillis(),
        flags: IntArray? = null,
        followingContext: String = "",
        activeApp: String = "",
    ): FloatArray {
        val out = FloatArray(competingIndices.size)
        // Copying words already present in the editor, recent messages, or clipboard
        // is only valid during phonetic composing; in unconstrained next-word
        // prediction it regurgitates previously typed text without grammatical fit.
        if (isSensitive || isPredict || competingIndices.isEmpty()) return out

        val clipboard = clipboardOverride ?: getActiveClipboard(nowMs, activeApp)
        if (editorContext.isEmpty() && softPriorContext.isEmpty() &&
            clipboard.isEmpty() && followingContext.isEmpty()
        ) {
            return out
        }
        val editorLower = if (containsAsciiLetter(editorContext)) editorContext.lowercase() else ""
        val priorLower = if (containsAsciiLetter(softPriorContext)) softPriorContext.lowercase() else ""
        val clipLower = if (containsAsciiLetter(clipboard)) clipboard.lowercase() else ""
        val followLower = if (containsAsciiLetter(followingContext)) followingContext.lowercase() else ""
        val latestClip = clipboardOverride ?: getLatestClipboardSlot(nowMs, activeApp)
        val trimmedClipboard = if (latestClip.length <= 24) latestClip.trim() else ""

        // Strip trailing sentence-local immediate duplication guard:
        // if the editor literally ends with candidate `w` (or its suffix after
        // stripping trailing spaces/punctuation), don't boost repeating `w`
        // unless it is a legitimate Chinese reduplication.
        val editorTrimmed = trimTrailingSpaceAndPunc(editorContext)

        // Lazily extract salient entities for sub-segment matching on long
        // multi-word candidates (e.g. "去玩黑神话" when clipboard has "黑神话").
        var subEntitiesComputed = false
        var subEntities: List<Pair<String, Float>> = emptyList()
        fun getSubEntities(): List<Pair<String, Float>> {
            if (subEntitiesComputed) return subEntities
            subEntitiesComputed = true
            val collected = LinkedHashMap<String, Float>()
            fun collect(src: String, isClip: Boolean, baseW: Float) {
                if (src.isEmpty()) return
                for (ent in extractEntitiesForPriming(src, isClipboard = isClip)) {
                    val eCp = ent.codePointCount(0, ent.length)
                    if (eCp < 2 || eCp > 12) continue
                    val prev = collected[ent]
                    if (prev == null || baseW > prev) {
                        collected[ent] = baseW
                    }
                }
            }
            collect(clipboard, true, 0.92f)
            collect(editorContext, false, 0.78f)
            collect(softPriorContext, false, 0.68f)
            collect(followingContext, false, 0.64f)
            subEntities = collected.entries
                .sortedByDescending { it.key.length }
                .map { it.key to it.value }
            return subEntities
        }

        for (slot in competingIndices.indices) {
            val origIdx = competingIndices[slot]
            val cand = texts[origIdx]
            if (!isEligibleCopyCandidate(cand)) continue

            // Avoid nudging immediate word-for-word or suffix-overlap stuttering
            // right after committing the same word (while keeping legal Chinese
            // reduplications like "看→看", "考虑→考虑").
            if (isImmediateTailEcho(editorTrimmed, cand)) continue

            val hasHan = containsHan(cand)
            val hasAscii = containsAsciiLetter(cand)
            val cpLen = cand.codePointCount(0, cand.length)
            val isExactWholeClipboard = trimmedClipboard.isNotEmpty() && trimmedClipboard == cand

            val rarityMultiplier: Float
            var clipboardExactOnly = false
            when {
                hasHan && hasAscii -> {
                    // Mixed Chinese-English entity (e.g. B站, GPT模型, K8s集群)
                    rarityMultiplier = 1.15f
                }
                hasHan -> {
                    val selfInfo = flags?.getOrNull(origIdx)
                        ?.let { RerankCandidateFlags.unigramSelfInfoOrNull(it) }
                    rarityMultiplier = if (selfInfo != null) {
                        val gate = ((selfInfo - TAU_HAN_COMMON) / (TAU_HAN_RARE - TAU_HAN_COMMON))
                            .coerceIn(0f, 1f)
                        if (gate <= 0f) continue
                        gate * (if (cpLen >= 3) 1.12f else 0.95f)
                    } else {
                        if (cpLen >= 3) 1.10f else 0.75f
                    }
                }
                hasDistinctiveCaseOrSymbol(cand) -> {
                    // Acronyms (API, PR, LLM), CamelCase (iOS, GitHub, PyTorch), or tech tokens (C++, Qwen2.5)
                    rarityMultiplier = 1.15f
                }
                cand.length <= 3 -> {
                    // Short non-distinctive ASCII words (2..3 chars: the, and, to, he, in, com, etc.)
                    // only boost when verbatim-copied as the entire clipboard entry.
                    if (!isExactWholeClipboard) continue
                    clipboardExactOnly = true
                    rarityMultiplier = 0.80f
                }
                cand.length <= 5 -> {
                    // Short ordinary English words (4..5 chars): conservative so casual words never hijack Han.
                    rarityMultiplier = 0.62f
                }
                else -> {
                    // Longer English words (6+ chars, e.g. Kubernetes, Android, Python): higher natural IDF.
                    rarityMultiplier = 0.85f
                }
            }

            var best = 0f

            // 1. Recent non-sensitive clipboard (strongest intent signal)
            if (clipboard.isNotEmpty()) {
                val clipHit = if (clipboardExactOnly) {
                    1.0f
                } else {
                    matchStrength(cand, hasAscii, clipboard, clipLower)
                }
                if (clipHit > 0f) {
                    val base = if (isExactWholeClipboard) 1.25f else 1.05f
                    best = max(best, base * clipHit * rarityMultiplier)
                }
            }

            if (!clipboardExactOnly) {
                // 2. Current editor text before cursor
                if (editorContext.isNotEmpty()) {
                    val edHit = matchStrength(cand, hasAscii, editorContext, editorLower)
                    if (edHit > 0f) {
                        best = max(best, 0.90f * edHit * rarityMultiplier)
                    }
                }

                // 3. Recent cross-turn conversation buffer
                if (softPriorContext.isNotEmpty()) {
                    val priorHit = matchStrength(cand, hasAscii, softPriorContext, priorLower)
                    if (priorHit > 0f) {
                        best = max(best, 0.78f * priorHit * rarityMultiplier)
                    }
                }

                // 4. Right-side surrounding text after cursor (mid-sentence editing)
                if (followingContext.isNotEmpty()) {
                    val followHit = matchStrength(cand, hasAscii, followingContext, followLower)
                    if (followHit > 0f) {
                        best = max(best, 0.72f * followHit * rarityMultiplier)
                    }
                }

                // 5. Sub-segment entity boost for multi-word candidates (cpLen >= 4)
                // containing a salient rare entity from clipboard/context.
                if (best <= 0f && cpLen >= 4) {
                    val entities = getSubEntities()
                    val candLower = if (hasAscii) cand.lowercase() else ""
                    for ((ent, entBase) in entities) {
                        val entCp = ent.codePointCount(0, ent.length)
                        if (entCp >= cpLen || isImmediateTailEcho(editorTrimmed, ent)) continue
                        val entHasAscii = containsAsciiLetter(ent)
                        val hit = matchStrength(ent, entHasAscii, cand, candLower)
                        if (hit > 0f) {
                            val spanFrac = entCp.toFloat() / cpLen.toFloat()
                            val subBoost = entBase * hit * (0.55f + 0.35f * spanFrac) *
                                min(rarityMultiplier, 1.05f)
                            best = max(best, min(subBoost, MAX_SUBSEG_BOOST_LOG10))
                            break
                        }
                    }
                }
            }

            if (best > 0f) {
                out[slot] = min(best, MAX_COPY_BOOST_LOG10)
            }
        }
        return out
    }

    /**
     * High-precision entity extraction for C++ ephemeral priming (replaces noisy sliding bigrams).
     * Extracts:
     * 1) Whole short clipboard phrases (2..8 chars) when `isClipboard == true` (common Han words are gated in C++ by KenLM frequency)
     * 2) Quoted / bracketed spans (`《》`, `「」`, `『』`, `【】`, `“”`)
     * 3) Distinctive mixed-script / CamelCase / acronym / mid-sentence proper-noun tokens (`GitHub`, `iOS`, `Qwen2.5`, `Kubernetes`)
     */
    fun extractEntitiesForPriming(text: String, isClipboard: Boolean = false): List<String> {
        val bounded = clampScanText(text)
        val rawClean = sanitizeMessage(bounded)
        if (rawClean.length < 2) return emptyList()
        if (isClipboard && looksLikeSensitiveToken(rawClean)) return emptyList()
        var clean = rawClean
        if (clean.contains("://") || clean.contains("www.", ignoreCase = true)) {
            clean = URL_REGEX.replace(clean, " ")
        }
        if (clean.contains('@')) {
            clean = EMAIL_REGEX.replace(clean, " ")
        }
        clean = clean.trim()
        if (clean.length < 2 || looksLikeSensitiveToken(clean)) return emptyList()

        val result = LinkedHashSet<String>(MAX_PRIMED_ENTITIES)

        // 1. Short clean clipboard phrase verbatim (e.g. user copied a person/place/brand name)
        if (isClipboard && rawClean == clean) {
            val cpLen = clean.codePointCount(0, clean.length)
            if (cpLen in 2..8 && isCleanSinglePhrase(clean)) {
                val hasHan = containsHan(clean)
                val hasAscii = containsAsciiLetter(clean)
                if (hasHan || hasDistinctiveCaseOrSymbol(clean) || clean.length >= 4) {
                    result.add(clean)
                }
            }
        }

        // 2. Quoted / bracketed spans
        extractBracketed(clean, '《', '》', result)
        extractBracketed(clean, '「', '」', result)
        extractBracketed(clean, '『', '』', result)
        extractBracketed(clean, '【', '】', result)
        extractBracketed(clean, '“', '”', result)

        // 3. Distinctive Latin / mixed-script tokens (skip URLs/emails/pure digits)
        var i = 0
        while (i < clean.length && result.size < MAX_PRIMED_ENTITIES) {
            val ch = clean[i]
            if (isTokenChar(ch)) {
                val start = i
                while (i < clean.length && isTokenChar(clean[i])) i++
                val token = clean.substring(start, i).trim('.')
                val cpLen = token.codePointCount(0, token.length)
                if (cpLen in 2..16 &&
                    containsAsciiLetter(token) &&
                    !looksLikeSensitiveToken(token) &&
                    (containsHan(token) || hasDistinctiveCaseOrSymbol(token) ||
                        isMidSentenceProperNoun(clean, start, token))
                ) {
                    result.add(token)
                }
            } else {
                i++
            }
        }

        // 4. Long-context Chinese entities / repeated domain terms (2..4 Han chars).
        // C++ `primeEphemeralEntities` further gates all Han words via KenLM self-info >= 3.55,
        // so common words are automatically dropped while names/terms/jargon enter L0 cleanly.
        if (result.size < MAX_PRIMED_ENTITIES) {
            extractSalientChineseEntities(clean, result)
        }

        return result.take(MAX_PRIMED_ENTITIES)
    }

    /**
     * Extracts high-salience Chinese content entities from long context:
     * 1) 2..4 Han spans repeated >= 2 times (strongest document-topic / entity signal)
     * 2) 2..4 Han spans delimited cleanly by punctuation, whitespace, Latin tokens, or function words.
     */
    internal fun extractSalientChineseEntities(
        text: String,
        out: MutableSet<String>,
        limit: Int = MAX_PRIMED_ENTITIES,
    ) {
        if (text.length < 4 || out.size >= limit) return
        val segments = ArrayList<String>()
        val cur = StringBuilder()
        var idx = 0
        while (idx < text.length) {
            val cp = text.codePointAt(idx)
            val charLen = Character.charCount(cp)
            val isHan = Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN
            if (isHan && (charLen > 1 || text[idx] !in HAN_FUNCTION_BOUNDARY)) {
                cur.appendCodePoint(cp)
            } else {
                if (cur.length >= 2) {
                    segments.add(cur.toString())
                }
                cur.setLength(0)
            }
            idx += charLen
        }
        if (cur.length >= 2) {
            segments.add(cur.toString())
        }
        if (segments.isEmpty()) return

        // Count occurrences of clean segments (2..4 cp) and repeated 2..4 cp n-grams.
        val counts = LinkedHashMap<String, Int>()
        val cleanSegments = LinkedHashSet<String>()
        for (seg in segments) {
            val cpLen = seg.codePointCount(0, seg.length)
            if (cpLen in 2..4) {
                cleanSegments.add(seg)
                counts[seg] = (counts[seg] ?: 0) + 1
            } else if (cpLen in 5..24) {
                // Collect internal 2..4 char windows to detect repeated domain terms across long paragraphs.
                val offsets = IntArray(cpLen + 1)
                var pos = 0
                for (k in 0 until cpLen) {
                    offsets[k] = pos
                    pos += Character.charCount(seg.codePointAt(pos))
                }
                offsets[cpLen] = seg.length
                val maxWin = min(4, cpLen)
                for (len in 2..maxWin) {
                    for (start in 0..(cpLen - len)) {
                        val sub = seg.substring(offsets[start], offsets[start + len])
                        counts[sub] = (counts[sub] ?: 0) + 1
                    }
                }
            }
        }

        // Priority 1: Repeated Chinese terms (>= 2 occurrences), prefer longer (3-4 cp) over sub-bigrams.
        val repeated = counts.entries
            .filter { it.value >= 2 }
            .sortedWith(
                compareByDescending<Map.Entry<String, Int>> { it.value }
                    .thenByDescending { it.key.codePointCount(0, it.key.length) }
            )
        for ((term, _) in repeated) {
            if (out.size >= limit) return
            if (out.none { existing -> existing.length > term.length && existing.contains(term) }) {
                out.add(term)
            }
        }

        // Priority 2: Recent cleanly bounded 2..4 char Han content spans (e.g. names/terms between function chars).
        val recentClean = cleanSegments.toList().asReversed()
        for (seg in recentClean) {
            if (out.size >= limit) return
            out.add(seg)
        }
    }

    private fun extractBracketed(
        text: String,
        open: Char,
        close: Char,
        out: MutableSet<String>,
    ) {
        var idx = text.indexOf(open)
        while (idx >= 0 && out.size < MAX_PRIMED_ENTITIES) {
            val end = text.indexOf(close, idx + 1)
            if (end < 0) break
            val inner = text.substring(idx + 1, end).trim()
            val cpLen = inner.codePointCount(0, inner.length)
            if (cpLen in 2..10 && isCleanSinglePhrase(inner)) {
                out.add(inner)
            }
            idx = text.indexOf(open, end + 1)
        }
    }

    private fun isAsciiAlphaNum(ch: Char): Boolean =
        ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9'

    private fun containsWithAsciiBoundary(haystack: String, needle: String): Boolean {
        if (needle.isEmpty() || haystack.length < needle.length) return false
        val checkLeft = isAsciiAlphaNum(needle.first())
        val checkRight = isAsciiAlphaNum(needle.last())
        var from = 0
        while (from <= haystack.length - needle.length) {
            val idx = haystack.indexOf(needle, from)
            if (idx < 0) return false
            val leftOk = !checkLeft || idx == 0 || !isAsciiAlphaNum(haystack[idx - 1])
            val end = idx + needle.length
            val rightOk = !checkRight || end == haystack.length || !isAsciiAlphaNum(haystack[end])
            if (leftOk && rightOk) return true
            from = idx + 1
        }
        return false
    }

    private fun matchStrength(
        cand: String,
        hasAscii: Boolean,
        haystack: String,
        haystackLower: String,
    ): Float {
        if (!hasAscii) {
            return if (haystack.contains(cand)) 1.0f else 0f
        }
        if (containsWithAsciiBoundary(haystack, cand)) return 1.0f
        if (haystackLower.isNotEmpty()) {
            val lower = cand.lowercase()
            if (containsWithAsciiBoundary(haystackLower, lower)) return 0.78f
        }
        return 0f
    }

    private fun isEligibleCopyCandidate(cand: String): Boolean {
        if (cand.length < 2 || cand.length > 24) return false
        val cpLen = cand.codePointCount(0, cand.length)
        if (cpLen < 2) return false
        var hasLetterOrHan = false
        var offset = 0
        while (offset < cand.length) {
            val cp = cand.codePointAt(offset)
            if (Character.isWhitespace(cp)) return false
            if (Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN ||
                (cp in 'a'.code..'z'.code) || (cp in 'A'.code..'Z'.code)
            ) {
                hasLetterOrHan = true
            }
            offset += Character.charCount(cp)
        }
        return hasLetterOrHan
    }

    private fun isCleanSinglePhrase(s: String): Boolean {
        if (s.isEmpty()) return false
        var hasHanOrLetter = false
        var offset = 0
        while (offset < s.length) {
            val cp = s.codePointAt(offset)
            if (Character.isWhitespace(cp)) return false
            val isHan = Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN
            val isAscii = (cp in 'a'.code..'z'.code) || (cp in 'A'.code..'Z'.code) ||
                (cp in '0'.code..'9'.code) || cp == '+'.code || cp == '#'.code ||
                cp == '-'.code || cp == '_'.code || cp == '.'.code
            if (!isHan && !isAscii) return false
            if (isHan || (cp in 'a'.code..'z'.code) || (cp in 'A'.code..'Z'.code)) {
                hasHanOrLetter = true
            }
            offset += Character.charCount(cp)
        }
        return hasHanOrLetter
    }

    private fun isTokenChar(ch: Char): Boolean =
        ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' ||
            ch == '+' || ch == '#' || ch == '_' || ch == '-' || ch == '.' ||
            Character.UnicodeScript.of(ch.code) == Character.UnicodeScript.HAN

    /**
     * True for genuinely distinctive technical/entity tokens:
     * - Acronyms: all-uppercase ASCII letters, length >= 2 (API, PR, LLM, GPU)
     * - CamelCase / internal uppercase: uppercase at index >= 1 (iOS, GitHub, PyTorch, macOS)
     * - Alphanumeric or tech-symbol tokens: contains digit or `+#_-` alongside letters (Qwen2.5, C++, GPT4)
     *
     * Deliberately false for ordinary Title-Case sentence-initial words (e.g. "The", "Hello", "Please").
     */
    fun hasDistinctiveCaseOrSymbol(s: String): Boolean {
        if (s.length < 2) return false
        var letterCount = 0
        var upperCount = 0
        var hasInternalUpper = false
        var hasDigitOrSym = false
        for (i in s.indices) {
            val ch = s[i]
            when {
                ch in 'A'..'Z' -> {
                    letterCount++
                    upperCount++
                    if (i > 0) hasInternalUpper = true
                }
                ch in 'a'..'z' -> {
                    letterCount++
                }
                ch in '0'..'9' || ch == '+' || ch == '#' || ch == '_' || ch == '-' ||
                    (ch == '.' && i > 0 && i < s.lastIndex) -> {
                    hasDigitOrSym = true
                }
            }
        }
        if (hasDigitOrSym && letterCount > 0) return true
        if (hasInternalUpper) return true
        if (upperCount >= 2 && upperCount == letterCount) return true
        return false
    }

    /**
     * Captures mid-sentence Title-Case proper nouns (e.g. "部署 Kubernetes 集群", "用 Python 写脚本")
     * while rejecting sentence-initial capitalized words ("The ...", "Please ...", "Hello ...").
     */
    private fun isMidSentenceProperNoun(text: String, start: Int, token: String): Boolean {
        if (token.length < 5 || token[0] !in 'A'..'Z') return false
        for (i in 1 until token.length) {
            if (token[i] !in 'a'..'z') return false
        }
        var p = start - 1
        while (p >= 0 && text[p].isWhitespace()) p--
        if (p < 0) return false
        return when (text[p]) {
            '.', '!', '?', '。', '！', '？', '\n', '\r', ':', '：' -> false
            else -> true
        }
    }

    private fun looksLikeSensitiveToken(s: String): Boolean {
        val lower = s.lowercase()
        if (lower.contains("http://") || lower.contains("https://") ||
            lower.contains("www.") || lower.contains("@")
        ) {
            return true
        }
        // Reject pure digits / verification codes / long hex tokens
        var digits = 0
        var hex = 0
        for (ch in s) {
            if (ch in '0'..'9') {
                digits++
                hex++
            } else if (ch in 'a'..'f' || ch in 'A'..'F') {
                hex++
            }
        }
        if (digits == s.length) return true
        if (s.length >= 12 && hex == s.length) return true
        return false
    }

    private fun containsHan(s: String): Boolean {
        var offset = 0
        while (offset < s.length) {
            val cp = s.codePointAt(offset)
            if (Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN) return true
            offset += Character.charCount(cp)
        }
        return false
    }

    private fun containsAsciiLetter(s: String): Boolean {
        for (ch in s) {
            if (ch in 'a'..'z' || ch in 'A'..'Z') return true
        }
        return false
    }
}
