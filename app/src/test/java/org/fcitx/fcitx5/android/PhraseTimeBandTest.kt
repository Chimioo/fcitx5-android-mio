/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android

import org.fcitx.fcitx5.android.data.phrase.PhraseManager
import org.fcitx.fcitx5.android.data.phrase.db.PhraseEntry
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar

class PhraseTimeBandTest {

    @Test
    fun `phrase ranking prioritizes matching circadian timeBandMask`() {
        val morningCal = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 17, 7, 30, 0) // Thursday 07:30 -> band 0
        }
        val nightCal = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 17, 22, 30, 0) // Thursday 22:30 -> band 3
        }
        val morningBand = PhraseManager.computeTimeBand(morningCal.timeInMillis)
        val nightBand = PhraseManager.computeTimeBand(nightCal.timeInMillis)
        assertEquals(0, morningBand)
        assertEquals(3, nightBand)

        val entries = listOf(
            PhraseEntry(
                id = 1,
                text = "早安出发了",
                useCount = 4,
                lastUsedAt = morningCal.timeInMillis - 3600_000L,
                appAffinity = "com.tencent.mm",
                timeBandMask = 1 shl morningBand,
            ),
            PhraseEntry(
                id = 2,
                text = "晚安好梦",
                useCount = 4,
                lastUsedAt = morningCal.timeInMillis - 3600_000L,
                appAffinity = "com.tencent.mm",
                timeBandMask = 1 shl nightBand,
            ),
        )

        val morningTop = PhraseManager.rankEntriesForContext(
            entries = entries,
            appPkg = "com.tencent.mm",
            limit = 2,
            nowMs = morningCal.timeInMillis,
        )
        assertEquals("早安出发了", morningTop.first().text)

        val nightTop = PhraseManager.rankEntriesForContext(
            entries = entries,
            appPkg = "com.tencent.mm",
            limit = 2,
            nowMs = nightCal.timeInMillis,
        )
        assertEquals("晚安好梦", nightTop.first().text)
    }
}
