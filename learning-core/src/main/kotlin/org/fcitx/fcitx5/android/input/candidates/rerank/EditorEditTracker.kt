/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input.candidates.rerank

/**
 * Tracks explicit in-editor replacements (`before -> after`) made through this keyboard,
 * supporting both Chinese Han phrases and character-by-character ASCII / mixed-script edits
 * (e.g. backspacing "ios" one letter at a time and retyping "iOS").
 */
class EditorEditTracker {
    private data class Retype(val original: String, val prefix: String, val next: Int, val since: Long)
    private var retype: Retype? = null
    private var beforeCursor = ""
    private var selectedText = ""
    private var selectionStart = -1
    private var selectionEnd = -1
    private var deletedText = ""
    private var deletionStart = -1
    private var deletionTime = 0L
    private var deletionAnchorCursor = -1
    private var deletionAnchorBefore = ""

    fun observe(before: String, selected: String, start: Int, end: Int) {
        retype?.let {
            if (start != it.next || end != start || !before.endsWith(it.prefix)) retype = null
        }
        if (deletionStart >= 0 && start == end && start != deletionStart) {
            if (start in (deletionStart + 1)..deletionAnchorCursor) {
                val drop = deletionAnchorCursor - start
                val anchorMatch = if (drop <= deletionAnchorBefore.length) {
                    val expectedTail = deletionAnchorBefore.dropLast(drop)
                    if (expectedTail.length <= before.length) {
                        before.endsWith(expectedTail)
                    } else {
                        expectedTail.endsWith(before)
                    }
                } else {
                    false
                }
                if (anchorMatch) {
                    return
                }
            }
        }
        if (start != deletionStart || start != end) clearDeletion()
        beforeCursor = before
        selectedText = selected
        selectionStart = start
        selectionEnd = end
    }

    fun onBackspace(start: Int, end: Int, now: Long) {
        retype = null
        if (start < 0 || start != selectionStart || end != selectionEnd) {
            clearDeletion()
            return
        }
        val removed = if (start != end) {
            selectedText.takeIf { it.length == end - start }.orEmpty()
        } else if (beforeCursor.isNotEmpty()) {
            beforeCursor.substring(beforeCursor.offsetByCodePoints(beforeCursor.length, -1))
        } else {
            ""
        }
        val validRemoved = if (start != end) {
            isShortLearnableWord(removed)
        } else {
            isLearnableEditPiece(removed)
        }
        if (!validRemoved) {
            clearDeletion()
            return
        }
        val newStart = if (start == end) start - removed.length else start
        if (newStart < 0) return
        val previous = deletedText.takeIf { start == deletionStart && now - deletionTime in 0..5_000 }.orEmpty()
        val combined = removed + previous
        if (isLearnableEditPiece(combined) && combined.codePointCount(0, combined.length) <= 16) {
            if (previous.isEmpty()) {
                deletionAnchorCursor = start
                deletionAnchorBefore = beforeCursor
            }
            deletedText = combined
            deletionStart = newStart
            deletionTime = now
        } else {
            clearDeletion()
        }
        if (start == end) beforeCursor = beforeCursor.dropLast(removed.length)
        selectedText = ""
        selectionStart = newStart
        selectionEnd = newStart
    }

    fun onCommit(start: Int, text: String, now: Long): Pair<String, String>? {
        val pending = retype?.takeIf { start == it.next && now - it.since in 0..5_000 }
        val original = when {
            pending != null -> pending.original
            start < 0 -> ""
            start == selectionStart && selectionEnd > start && selectedText.length == selectionEnd - start -> selectedText
            start == deletionStart && now - deletionTime in 0..5_000 -> deletedText
            else -> ""
        }
        clear()
        // Only accumulate matching casing corrections. Never join arbitrary
        // subsequent input to a deletion or emit an incomplete prefix.
        if (pending != null || (text.length == 1 && text[0].code < 128 &&
                isShortLearnableWord(original))) {
            val typed = pending?.prefix.orEmpty() + text
            if (text.isEmpty() || !original.startsWith(typed, ignoreCase = true)) return null
            if (typed.length < original.length) {
                retype = Retype(original, typed, start + text.length, pending?.since ?: now)
                return null
            }
            return if (typed != original && isShortLearnableWord(typed)) original to typed else null
        }
        return if (original != text && isShortLearnableWord(original) && isShortLearnableWord(text)) {
            original to text
        } else {
            null
        }
    }

    fun clear() {
        retype = null
        beforeCursor = ""
        selectedText = ""
        selectionStart = -1
        selectionEnd = -1
        clearDeletion()
    }

    private fun clearDeletion() {
        deletedText = ""
        deletionStart = -1
        deletionTime = 0L
        deletionAnchorCursor = -1
        deletionAnchorBefore = ""
    }

    private fun isLearnableEditPiece(text: String): Boolean {
        if (text.isEmpty() || text.codePointCount(0, text.length) > 16) return false
        var off = 0
        while (off < text.length) {
            val cp = text.codePointAt(off)
            val isHan = Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN
            val isAscii = (cp in 'a'.code..'z'.code) || (cp in 'A'.code..'Z'.code) ||
                (cp in '0'.code..'9'.code) || cp == '+'.code || cp == '#'.code ||
                cp == '-'.code || cp == '_'.code || cp == '.'.code
            if (!isHan && !isAscii) return false
            off += Character.charCount(cp)
        }
        return true
    }
}

internal fun isShortHanWord(text: String): Boolean {
    if (text.isEmpty() || text.codePointCount(0, text.length) > 8) return false
    var index = 0
    while (index < text.length) {
        val cp = text.codePointAt(index)
        if (Character.UnicodeScript.of(cp) != Character.UnicodeScript.HAN) return false
        index += Character.charCount(cp)
    }
    return true
}

/**
 * Matches either a 1..8 Han word or a 2..16 mixed Han+Latin/tech token (e.g. "iOS", "GitHub", "B站"),
 * rejecting whitespace, pure numbers, and URLs.
 */
internal fun isShortLearnableWord(text: String): Boolean {
    if (text.isEmpty()) return false
    if (isShortHanWord(text)) return true
    val cpCount = text.codePointCount(0, text.length)
    if (cpCount !in 2..16) return false
    var hasLetterOrHan = false
    var index = 0
    while (index < text.length) {
        val cp = text.codePointAt(index)
        val isHan = Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN
        val isLetter = (cp in 'a'.code..'z'.code) || (cp in 'A'.code..'Z'.code)
        val isAllowedOther = (cp in '0'.code..'9'.code) || cp == '+'.code ||
            cp == '#'.code || cp == '-'.code || cp == '_'.code || cp == '.'.code
        if (!isHan && !isLetter && !isAllowedOther) return false
        if (isHan || isLetter) hasLetterOrHan = true
        index += Character.charCount(cp)
    }
    return hasLetterOrHan
}
