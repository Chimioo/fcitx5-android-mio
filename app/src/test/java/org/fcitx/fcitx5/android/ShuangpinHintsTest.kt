/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android

import org.fcitx.fcitx5.android.input.keyboard.ShuangpinHints
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShuangpinHintsTest {

    @Test
    fun `parseProfileName handles all built-in and GB Standard names`() {
        assertEquals(ShuangpinHints.Profile.Ziranma, ShuangpinHints.parseProfileName("Ziranma"))
        assertEquals(ShuangpinHints.Profile.MS, ShuangpinHints.parseProfileName("MS"))
        assertEquals(ShuangpinHints.Profile.Ziguang, ShuangpinHints.parseProfileName("Ziguang"))
        assertEquals(ShuangpinHints.Profile.ABC, ShuangpinHints.parseProfileName("ABC"))
        assertEquals(ShuangpinHints.Profile.Zhongwenzhixing, ShuangpinHints.parseProfileName("Zhongwenzhixing"))
        assertEquals(ShuangpinHints.Profile.PinyinJiajia, ShuangpinHints.parseProfileName("PinyinJiajia"))
        assertEquals(ShuangpinHints.Profile.Xiaohe, ShuangpinHints.parseProfileName("Xiaohe"))
        assertEquals(ShuangpinHints.Profile.GB, ShuangpinHints.parseProfileName("GB Standard"))
        assertEquals(ShuangpinHints.Profile.GB, ShuangpinHints.parseProfileName("GB"))
        assertEquals(ShuangpinHints.Profile.Custom, ShuangpinHints.parseProfileName("Custom"))
        assertNull(ShuangpinHints.parseProfileName("Unknown"))
    }

    @Test
    fun `builtin tables place initials before finals and match reference entries`() {
        val ziranma = ShuangpinHints.getBuiltinHints(ShuangpinHints.Profile.Ziranma)
        assertEquals(listOf("zh", "ui", "v"), ziranma['v'])
        assertEquals(listOf("ch"), ziranma['i'])
        assertEquals(listOf("sh"), ziranma['u'])
        assertEquals(listOf("iang", "uang"), ziranma['d'])
        assertEquals(listOf("iong", "ong"), ziranma['s'])

        val xiaohe = ShuangpinHints.getBuiltinHints(ShuangpinHints.Profile.Xiaohe)
        assertEquals(listOf("zh", "ui", "v"), xiaohe['v'])
        assertEquals(listOf("in"), xiaohe['b'])
        assertEquals(listOf("ing", "uai"), xiaohe['k'])
        assertEquals(listOf("iang", "uang"), xiaohe['l'])

        val ms = ShuangpinHints.getBuiltinHints(ShuangpinHints.Profile.MS)
        assertEquals(listOf("ing"), ms[';'])
        assertEquals(listOf("zh", "ui", "ve"), ms['v'])

        val ziguang = ShuangpinHints.getBuiltinHints(ShuangpinHints.Profile.Ziguang)
        assertEquals(listOf("ing"), ziguang[';'])
        assertEquals(listOf("ch"), ziguang['a'])
    }

    @Test
    fun `formatHints stays within two lines in portrait and one line in landscape`() {
        assertEquals("", ShuangpinHints.formatHints(emptyList(), singleLine = false))
        assertEquals("ang", ShuangpinHints.formatHints(listOf("ang"), singleLine = false))
        assertEquals("ia/ua", ShuangpinHints.formatHints(listOf("ia", "ua"), singleLine = false))
        assertEquals("iang\nuang", ShuangpinHints.formatHints(listOf("iang", "uang"), singleLine = false))
        assertEquals("zh\nui/v", ShuangpinHints.formatHints(listOf("zh", "ui", "v"), singleLine = false))
        assertEquals("zh/ui/v", ShuangpinHints.formatHints(listOf("zh", "ui", "v"), singleLine = true))

        for (profile in ShuangpinHints.Profile.entries) {
            if (profile == ShuangpinHints.Profile.Custom) continue
            val map = ShuangpinHints.getBuiltinHints(profile)
            assertTrue(map.isNotEmpty())
            for ((_, tokens) in map) {
                val portrait = ShuangpinHints.formatHints(tokens, singleLine = false)
                val landscape = ShuangpinHints.formatHints(tokens, singleLine = true)
                assertTrue(portrait.isNotEmpty())
                assertTrue(portrait.count { it == '\n' } <= 1)
                assertTrue('\n' !in landscape)
            }
        }
    }

    @Test
    fun `parseCustomProfile parses valid mappings and ignores comments and syllables`() {
        val sample = """
            # comment
            [方案]
            方案名称=自定义

            [零声母标识]
            =O*

            [声母]
            ch=I
            sh=U
            zh=V

            [韵母]
            ui=V
            ing=;
            v=V
            ui=V

            [音节]
            ju=jv
            shi=ui
        """.trimIndent()
        val parsed = ShuangpinHints.parseCustomProfile(sample)
        assertEquals(listOf("zh", "ui", "v"), parsed['v'])
        assertEquals(listOf("ch"), parsed['i'])
        assertEquals(listOf("sh"), parsed['u'])
        assertEquals(listOf("ing"), parsed[';'])
        assertNull(parsed['j'])
        assertNull(parsed['o'])
    }

    @Test
    fun `parseCustomProfile returns empty when profile name matches builtin`() {
        val sample = """
            [方案]
            方案名称=小鹤
            [声母]
            ch=I
            [韵母]
            ai=D
        """.trimIndent()
        assertTrue(ShuangpinHints.parseCustomProfile(sample).isEmpty())
    }
}
