/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.clipboard

object ClipboardEntityRecognizer {

    enum class EntityType {
        VERIFICATION_CODE,
        URL,
        EMAIL,
        NUMBER
    }

    data class ClipboardEntity(
        val type: EntityType,
        val value: String
    )

    private data class MatchedEntity(
        val type: EntityType,
        val value: String,
        val start: Int,
        val end: Int
    )

    private val EMAIL_REGEX = Regex(
        """\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b"""
    )

    private val URL_REGEX = Regex(
        """(?i)(?:https?://|www\.)[^\s\u4e00-\u9fa5<>"'（）()【】\[\]{}]+"""
    )

    private val ZH_CODE_REGEX = Regex(
        """(?:验证码|校验码|动态码|提取码|取件码|安全码|确认码|激活码|授权码|口令码|认证码|随机码|短信码)\s*(?:是|为|:|：|=)?\s*([A-Za-z0-9]{4,8}|(?:\d{1,3}-){1,3}\d{1,4})(?![A-Za-z0-9])"""
    )

    private val EN_CODE_REGEX = Regex(
        """(?i)\b(?:verification\s+code|security\s+code|auth(?:entication)?\s+code|passcode|pin\s+code|otp|code)(?:\s*(?::|：|=|\bis\b)\s*|\s+)([A-Za-z0-9]{4,8})(?![A-Za-z0-9])"""
    )

    private val SUFFIX_CODE_REGEX = Regex(
        """(?i)(?<![A-Za-z0-9])(\d{4,8})\s*(?:is\s+your\s+(?:verification|security|auth(?:entication)?|otp)\s+code|[（(]\s*(?:验证码|校验码|动态码)\s*[)）])"""
    )

    private const val MAX_SCAN_CHARS = 4096

    private val CODE_REGEXES = arrayOf(ZH_CODE_REGEX, EN_CODE_REGEX, SUFFIX_CODE_REGEX)

    private val NUMBER_REGEX = Regex(
        """(?<!\d)\d{4,}(?!\d)"""
    )

    private val TRAILING_URL_PUNCT = setOf(
        '.', ',', ';', ':', '!', '?', '。', '，', '；', '：', '！', '？',
        '】', '』', '》', '」', '"', '\'', '>', ']'
    )

    fun recognize(text: String): List<ClipboardEntity> {
        if (text.isBlank()) return emptyList()
        val scanText = if (text.length > MAX_SCAN_CHARS) text.substring(0, MAX_SCAN_CHARS) else text

        val matched = mutableListOf<MatchedEntity>()
        val seenValues = HashSet<String>()

        fun overlaps(start: Int, end: Int): Boolean =
            matched.any { start < it.end && end > it.start }

        fun tryAdd(type: EntityType, value: String, start: Int, end: Int) {
            if (value.isEmpty()) return
            if (overlaps(start, end)) return
            if (!seenValues.add(value)) return
            matched.add(MatchedEntity(type, value, start, end))
        }

        // 1. Emails
        for (m in EMAIL_REGEX.findAll(scanText)) {
            tryAdd(EntityType.EMAIL, m.value, m.range.first, m.range.last + 1)
        }

        // 2. URLs
        for (m in URL_REGEX.findAll(scanText)) {
            val cleaned = trimUrlTrailingPunctuation(m.value)
            if (cleaned.isNotEmpty()) {
                tryAdd(EntityType.URL, cleaned, m.range.first, m.range.first + cleaned.length)
            }
        }

        // 3. Verification codes (Chinese, English, and suffix forms)
        for (regex in CODE_REGEXES) {
            for (m in regex.findAll(scanText)) {
                val group = m.groups[1] ?: continue
                val code = group.value
                if (code.any { it.isDigit() }) {
                    tryAdd(
                        EntityType.VERIFICATION_CODE,
                        code,
                        group.range.first,
                        group.range.last + 1
                    )
                }
            }
        }

        // 4. Consecutive numbers (4+ digits)
        for (m in NUMBER_REGEX.findAll(scanText)) {
            tryAdd(EntityType.NUMBER, m.value, m.range.first, m.range.last + 1)
        }

        return matched
            .sortedBy { it.start }
            .map { ClipboardEntity(it.type, it.value) }
    }

    /**
     * Selects the single highest-priority actionable entity from clipboard [text] tailored
     * to the active Android [inputType] (e.g. OTP verification codes on number/general fields,
     * emails on email fields, URLs on URI fields).
     */
    fun selectBestEntityForEditor(text: String, inputType: Int): ClipboardEntity? {
        val entities = recognize(text)
        if (entities.isEmpty()) return null
        val cls = inputType and android.text.InputType.TYPE_MASK_CLASS
        val variation = inputType and android.text.InputType.TYPE_MASK_VARIATION
        val priority: List<EntityType> = when {
            cls == android.text.InputType.TYPE_CLASS_NUMBER ||
                cls == android.text.InputType.TYPE_CLASS_PHONE ->
                listOf(EntityType.VERIFICATION_CODE, EntityType.NUMBER)
            cls == android.text.InputType.TYPE_CLASS_TEXT &&
                (variation == android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                    variation == android.text.InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS) ->
                listOf(EntityType.EMAIL)
            cls == android.text.InputType.TYPE_CLASS_TEXT &&
                variation == android.text.InputType.TYPE_TEXT_VARIATION_URI ->
                listOf(EntityType.URL)
            else ->
                listOf(EntityType.VERIFICATION_CODE, EntityType.EMAIL, EntityType.URL)
        }
        for (targetType in priority) {
            entities.firstOrNull { it.type == targetType }?.let { found ->
                // Only override raw clipboard text if the clipboard contains extra surrounding text
                // (e.g. SMS wrapper) or matches a specialized field.
                if (found.value.length < text.trim().length || found.type == EntityType.VERIFICATION_CODE) {
                    return found
                }
            }
        }
        return null
    }

    private fun trimUrlTrailingPunctuation(raw: String): String {
        var end = raw.length
        var openParens = 0
        var closeParens = 0
        var parenCounted = false
        while (end > 0) {
            val ch = raw[end - 1]
            if (ch in TRAILING_URL_PUNCT) {
                end--
            } else if (ch == ')') {
                if (!parenCounted) {
                    for (i in 0 until end) {
                        when (raw[i]) {
                            '(' -> openParens++
                            ')' -> closeParens++
                        }
                    }
                    parenCounted = true
                }
                if (openParens < closeParens) {
                    closeParens--
                    end--
                } else {
                    break
                }
            } else {
                break
            }
        }
        return if (end == raw.length) raw else raw.substring(0, end)
    }
}
