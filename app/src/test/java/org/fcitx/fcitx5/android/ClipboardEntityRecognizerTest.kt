/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android

import org.fcitx.fcitx5.android.input.clipboard.ClipboardEntityRecognizer
import org.fcitx.fcitx5.android.input.clipboard.ClipboardEntityRecognizer.ClipboardEntity
import org.fcitx.fcitx5.android.input.clipboard.ClipboardEntityRecognizer.EntityType
import org.junit.Assert.assertEquals
import org.junit.Test

class ClipboardEntityRecognizerTest {

    @Test
    fun testChineseVerificationCode() {
        val text = "【某某平台】您的验证码是583920，5分钟内有效，请勿泄露。"
        val result = ClipboardEntityRecognizer.recognize(text)
        assertEquals(
            listOf(ClipboardEntity(EntityType.VERIFICATION_CODE, "583920")),
            result
        )
    }

    @Test
    fun testEnglishOtpAndCode() {
        val text = "Your verification code is 492018. Do not share this code."
        val result = ClipboardEntityRecognizer.recognize(text)
        assertEquals(
            listOf(ClipboardEntity(EntityType.VERIFICATION_CODE, "492018")),
            result
        )
    }

    @Test
    fun testUrlAndEmailAndNumber() {
        val text = "Contact test.user+1@example.com or visit https://example.com/order/123456, phone: 13800138000."
        val result = ClipboardEntityRecognizer.recognize(text)
        assertEquals(
            listOf(
                ClipboardEntity(EntityType.EMAIL, "test.user+1@example.com"),
                ClipboardEntity(EntityType.URL, "https://example.com/order/123456"),
                ClipboardEntity(EntityType.NUMBER, "13800138000")
            ),
            result
        )
    }

    @Test
    fun testUrlTrailingPunctuationAndParentheses() {
        val text = "详情见 https://zh.wikipedia.org/wiki/Kotlin_(编程语言)。"
        val result = ClipboardEntityRecognizer.recognize(text)
        assertEquals(
            listOf(ClipboardEntity(EntityType.URL, "https://zh.wikipedia.org/wiki/Kotlin_")),
            result
        )
    }

    @Test
    fun testNoOverlapOrDuplicate() {
        val text = "验证码：123456，订单号 9876543210，再说一遍验证码 123456"
        val result = ClipboardEntityRecognizer.recognize(text)
        assertEquals(
            listOf(
                ClipboardEntity(EntityType.VERIFICATION_CODE, "123456"),
                ClipboardEntity(EntityType.NUMBER, "9876543210")
            ),
            result
        )
    }
}
