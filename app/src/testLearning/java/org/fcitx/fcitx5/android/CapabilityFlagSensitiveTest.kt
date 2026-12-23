/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.fcitx.fcitx5.android.core.CapabilityFlag
import org.fcitx.fcitx5.android.core.CapabilityFlags
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CapabilityFlagSensitiveTest {

    @Test
    fun `email, url, number, and phone inputs are marked sensitive while preserving surrounding text`() {
        val email = CapabilityFlags.fromInputTypeAndImeOptions(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            0,
        )
        assertTrue(email.has(CapabilityFlag.Email))
        assertTrue(email.has(CapabilityFlag.Sensitive))
        assertTrue(email.has(CapabilityFlag.SurroundingText))

        val webEmail = CapabilityFlags.fromInputTypeAndImeOptions(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            0,
        )
        assertTrue(webEmail.has(CapabilityFlag.Email))
        assertTrue(webEmail.has(CapabilityFlag.Sensitive))
        assertTrue(webEmail.has(CapabilityFlag.SurroundingText))

        val uri = CapabilityFlags.fromInputTypeAndImeOptions(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            0,
        )
        assertTrue(uri.has(CapabilityFlag.Url))
        assertTrue(uri.has(CapabilityFlag.Sensitive))
        assertTrue(uri.has(CapabilityFlag.SurroundingText))

        val number = CapabilityFlags.fromInputTypeAndImeOptions(
            InputType.TYPE_CLASS_NUMBER,
            0,
        )
        assertTrue(number.has(CapabilityFlag.Number))
        assertTrue(number.has(CapabilityFlag.Sensitive))
        assertTrue(number.has(CapabilityFlag.SurroundingText))

        val phone = CapabilityFlags.fromInputTypeAndImeOptions(
            InputType.TYPE_CLASS_PHONE,
            0,
        )
        assertTrue(phone.has(CapabilityFlag.Dialable))
        assertTrue(phone.has(CapabilityFlag.Sensitive))
        assertTrue(phone.has(CapabilityFlag.SurroundingText))
    }

    @Test
    fun `normal text remains non-sensitive and password still clears surrounding text`() {
        val normal = CapabilityFlags.fromInputTypeAndImeOptions(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL,
            0,
        )
        assertFalse(normal.has(CapabilityFlag.Sensitive))
        assertFalse(normal.has(CapabilityFlag.Password))
        assertTrue(normal.has(CapabilityFlag.SurroundingText))

        val incognito = CapabilityFlags.fromInputTypeAndImeOptions(
            InputType.TYPE_CLASS_TEXT,
            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING,
        )
        assertTrue(incognito.has(CapabilityFlag.Sensitive))

        val password = CapabilityFlags.fromInputTypeAndImeOptions(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            0,
        )
        assertTrue(password.has(CapabilityFlag.Password))
        assertFalse(password.has(CapabilityFlag.SurroundingText))

        val numPassword = CapabilityFlags.fromInputTypeAndImeOptions(
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
            0,
        )
        assertTrue(numPassword.has(CapabilityFlag.Password))
        assertTrue(numPassword.has(CapabilityFlag.Sensitive))
        assertFalse(numPassword.has(CapabilityFlag.SurroundingText))
    }
}
