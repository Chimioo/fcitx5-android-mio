/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.keyboard

import java.io.File
import java.util.Locale

/**
 * Key-cap initial/final hint tables and custom `sp.dat` parser for fcitx5 built-in Shuangpin.
 * Built-in mappings mirror `libime`'s `shuangpindata.h`.
 */
object ShuangpinHints {

    enum class Profile {
        Ziranma,
        MS,
        Ziguang,
        ABC,
        Zhongwenzhixing,
        PinyinJiajia,
        Xiaohe,
        GB,
        Custom
    }

    private val BuiltinNamesInCustomProfile = setOf(
        "自然码",
        "微软",
        "紫光",
        "拼音加加",
        "中文之星",
        "智能ABC",
        "小鹤"
    )

    private val ValidInitials = setOf(
        "b", "p", "m", "f", "d", "t", "n", "l",
        "g", "k", "h", "j", "q", "x",
        "zh", "ch", "sh", "r", "z", "c", "s", "y", "w"
    )

    private val ValidFinals = setOf(
        "a", "ai", "an", "ang", "ao",
        "e", "ei", "en", "eng", "er",
        "i", "ia", "ian", "iang", "iao", "ie", "in", "ing", "iong", "iu",
        "o", "ong", "ou",
        "u", "ua", "uai", "uan", "uang", "ue", "ui", "un", "uo",
        "v", "van", "ve", "vn", "ng"
    )

    private fun buildMap(
        initials: List<Pair<String, Char>>,
        finals: List<Pair<String, Char>>
    ): Map<Char, List<String>> {
        val grouped = LinkedHashMap<Char, MutableList<String>>()
        for ((initial, key) in initials) {
            val list = grouped.getOrPut(key.lowercaseChar()) { mutableListOf() }
            if (initial !in list) list.add(initial)
        }
        for ((final, key) in finals) {
            val list = grouped.getOrPut(key.lowercaseChar()) { mutableListOf() }
            if (final !in list) list.add(final)
        }
        return grouped.mapValues { it.value.toList() }
    }

    private val ZiranmaMap = buildMap(
        initials = listOf("ch" to 'i', "sh" to 'u', "zh" to 'v'),
        finals = listOf(
            "ai" to 'l', "an" to 'j', "ang" to 'h', "ao" to 'k', "ei" to 'z',
            "en" to 'f', "eng" to 'g', "er" to 'r', "ia" to 'w', "ian" to 'm',
            "iang" to 'd', "iao" to 'c', "ie" to 'x', "in" to 'n', "ing" to 'y',
            "iong" to 's', "iu" to 'q', "ong" to 's', "ou" to 'b', "ua" to 'w',
            "uai" to 'y', "uan" to 'r', "uang" to 'd', "ue" to 't', "ui" to 'v',
            "un" to 'p', "uo" to 'o', "ve" to 't', "v" to 'v'
        )
    )

    private val XiaoheMap = buildMap(
        initials = listOf("ch" to 'i', "sh" to 'u', "zh" to 'v'),
        finals = listOf(
            "ai" to 'd', "an" to 'j', "ang" to 'h', "ao" to 'c', "ei" to 'w',
            "en" to 'f', "eng" to 'g', "ia" to 'x', "ian" to 'm', "iang" to 'l',
            "iao" to 'n', "ie" to 'p', "in" to 'b', "ing" to 'k', "iong" to 's',
            "iu" to 'q', "ong" to 's', "ou" to 'z', "ua" to 'x', "uai" to 'k',
            "uan" to 'r', "uang" to 'l', "ue" to 't', "ui" to 'v', "un" to 'y',
            "uo" to 'o', "ve" to 't', "v" to 'v'
        )
    )

    private val MsMap = buildMap(
        initials = listOf("ch" to 'i', "sh" to 'u', "zh" to 'v'),
        finals = listOf(
            "ai" to 'l', "an" to 'j', "ang" to 'h', "ao" to 'k', "ei" to 'z',
            "en" to 'f', "eng" to 'g', "er" to 'r', "ia" to 'w', "ian" to 'm',
            "iang" to 'd', "iao" to 'c', "ie" to 'x', "in" to 'n', "ing" to ';',
            "iong" to 's', "iu" to 'q', "ong" to 's', "ou" to 'b', "ua" to 'w',
            "uai" to 'y', "uan" to 'r', "uang" to 'd', "ue" to 't', "ui" to 'v',
            "un" to 'p', "uo" to 'o', "ve" to 'v', "v" to 'y'
        )
    )

    private val ZiguangMap = buildMap(
        initials = listOf("ch" to 'a', "sh" to 'i', "zh" to 'u'),
        finals = listOf(
            "ai" to 'p', "an" to 'r', "ang" to 's', "ao" to 'q', "ei" to 'k',
            "en" to 'w', "eng" to 't', "er" to 'j', "ia" to 'x', "ian" to 'f',
            "iang" to 'g', "iao" to 'b', "ie" to 'd', "in" to 'y', "ing" to ';',
            "iong" to 'h', "iu" to 'j', "ong" to 'h', "ou" to 'z', "ua" to 'x',
            "uai" to 'y', "uan" to 'l', "uang" to 'g', "ue" to 'n', "ui" to 'n',
            "un" to 'm', "uo" to 'o', "ve" to 'n', "v" to 'v'
        )
    )

    private val AbcMap = buildMap(
        initials = listOf("ch" to 'e', "sh" to 'v', "zh" to 'a'),
        finals = listOf(
            "ai" to 'l', "an" to 'j', "ang" to 'h', "ao" to 'k', "ei" to 'q',
            "en" to 'f', "eng" to 'g', "er" to 'r', "ia" to 'd', "ian" to 'w',
            "iang" to 't', "iao" to 'z', "ie" to 'x', "in" to 'c', "ing" to 'y',
            "iong" to 's', "iu" to 'r', "ong" to 's', "ou" to 'b', "ua" to 'd',
            "uai" to 'c', "uan" to 'p', "uang" to 't', "ue" to 'm', "ui" to 'm',
            "un" to 'n', "uo" to 'o', "ve" to 'm', "v" to 'v'
        )
    )

    private val ZhongwenzhixingMap = buildMap(
        initials = listOf("ch" to 'u', "sh" to 'i', "zh" to 'v'),
        finals = listOf(
            "ai" to 's', "an" to 'f', "ang" to 'g', "ao" to 'd', "ei" to 'w',
            "en" to 'r', "eng" to 't', "er" to 'q', "ia" to 'b', "ian" to 'j',
            "iang" to 'h', "iao" to 'k', "ie" to 'm', "in" to 'l', "ing" to 'q',
            "iong" to 'y', "iu" to 'n', "ong" to 'y', "ou" to 'p', "ua" to 'b',
            "uai" to 'x', "uan" to 'c', "uang" to 'h', "ue" to 'x', "ui" to 'v',
            "un" to 'z', "uo" to 'o', "ve" to 'x', "v" to 'v'
        )
    )

    private val PinyinJiajiaMap = ZhongwenzhixingMap

    private val GbMap = buildMap(
        initials = listOf("ch" to 'i', "sh" to 'u', "zh" to 'v'),
        finals = listOf(
            "ai" to 'k', "an" to 'f', "ang" to 'g', "ao" to 'c', "ei" to 'b',
            "en" to 'r', "eng" to 'h', "er" to 'l', "ia" to 'q', "ian" to 'd',
            "iang" to 'n', "iao" to 'm', "ie" to 't', "in" to 'l', "ing" to 'j',
            "iong" to 's', "iu" to 'y', "ong" to 's', "ou" to 'p', "ua" to 'q',
            "uai" to 'y', "uan" to 'w', "uang" to 'n', "ue" to 'x', "ui" to 'v',
            "un" to 'z', "uo" to 'o', "ve" to 'x', "v" to 'v'
        )
    )

    fun parseProfileName(raw: String?): Profile? = when (raw) {
        "Ziranma" -> Profile.Ziranma
        "MS" -> Profile.MS
        "Ziguang" -> Profile.Ziguang
        "ABC" -> Profile.ABC
        "Zhongwenzhixing" -> Profile.Zhongwenzhixing
        "PinyinJiajia" -> Profile.PinyinJiajia
        "Xiaohe" -> Profile.Xiaohe
        "GB Standard", "GB" -> Profile.GB
        "Custom" -> Profile.Custom
        else -> null
    }

    fun getBuiltinHints(profile: Profile): Map<Char, List<String>> = when (profile) {
        Profile.Ziranma -> ZiranmaMap
        Profile.MS -> MsMap
        Profile.Ziguang -> ZiguangMap
        Profile.ABC -> AbcMap
        Profile.Zhongwenzhixing -> ZhongwenzhixingMap
        Profile.PinyinJiajia -> PinyinJiajiaMap
        Profile.Xiaohe -> XiaoheMap
        Profile.GB -> GbMap
        Profile.Custom -> emptyMap()
    }

    fun parseCustomProfile(content: String): Map<Char, List<String>> {
        val initials = mutableListOf<Pair<String, Char>>()
        val finals = mutableListOf<Pair<String, Char>>()
        var isBuiltinName = false
        for (rawLine in content.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith('#')) continue
            if (line.startsWith("方案名称=")) {
                val name = line.removePrefix("方案名称=")
                isBuiltinName = name in BuiltinNamesInCustomProfile
                continue
            }
            if (isBuiltinName) continue
            if (line.startsWith('=')) continue
            val eq = line.indexOf('=')
            if (eq <= 0 || eq + 2 != line.length) continue
            val pinyin = line.substring(0, eq).lowercase(Locale.ROOT)
            val key = line[eq + 1].lowercaseChar()
            if (pinyin in ValidFinals) {
                finals.add(pinyin to key)
            } else if (pinyin in ValidInitials) {
                initials.add(pinyin to key)
            }
        }
        return if (isBuiltinName) emptyMap() else buildMap(initials, finals)
    }

    fun loadHints(profileName: String?, customProfileFile: File? = null): Map<Char, List<String>> {
        val profile = parseProfileName(profileName) ?: return emptyMap()
        if (profile != Profile.Custom) {
            return getBuiltinHints(profile)
        }
        val file = customProfileFile ?: return emptyMap()
        return runCatching {
            if (file.isFile) parseCustomProfile(file.readText(Charsets.UTF_8)) else emptyMap()
        }.getOrDefault(emptyMap())
    }

    fun formatHints(hints: List<String>, singleLine: Boolean): String {
        if (hints.isEmpty()) return ""
        if (singleLine || hints.size == 1) return hints.joinToString("/")
        if (hints.size == 2) {
            val joined = "${hints[0]}/${hints[1]}"
            return if (joined.length <= 5) joined else "${hints[0]}\n${hints[1]}"
        }
        val rest = hints.drop(1).joinToString("/")
        if (rest.length <= 6) {
            return "${hints[0]}\n$rest"
        }
        // Balance 3+ long tokens across 2 lines to minimize maximum line width.
        var bestSplit = 1
        var bestMax = Int.MAX_VALUE
        for (i in 1 until hints.size) {
            val leftLen = hints.subList(0, i).sumOf { it.length } + (i - 1)
            val rightLen = hints.subList(i, hints.size).sumOf { it.length } + (hints.size - i - 1)
            val maxLen = maxOf(leftLen, rightLen)
            if (maxLen < bestMax) {
                bestMax = maxLen
                bestSplit = i
            }
        }
        return "${hints.subList(0, bestSplit).joinToString("/")}\n${hints.subList(bestSplit, hints.size).joinToString("/")}"
    }
}
