/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android

import org.fcitx.fcitx5.android.input.keyboard.KeyboardSpatialModel
import org.fcitx.fcitx5.android.input.keyboard.TapSpatialData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class SpatialRolloverAndHitboxTest {

    @Test
    fun `chronological rollover dt stays exact regardless of out-of-order finger lift`() {
        // Rapid thumb rollover: down(A)=100ms, down(S)=150ms, up(S)=170ms, up(A)=190ms
        val dt = KeyboardSpatialModel.computeChronoRolloverDt(prevDownMs = 100L, curDownMs = 150L)
        assertEquals(50.0f, dt, 1e-4f)

        // First tap with no valid prior timestamp falls back to neutral 200ms
        val fallback = KeyboardSpatialModel.computeChronoRolloverDt(prevDownMs = 0L, curDownMs = 150L)
        assertEquals(200.0f, fallback, 1e-4f)

        // Very long pause clamps to 5000ms
        val longPause = KeyboardSpatialModel.computeChronoRolloverDt(prevDownMs = 1_000L, curDownMs = 30_000L)
        assertEquals(5000.0f, longPause, 1e-4f)
    }

    @Test
    fun `tap spatial data equality preserves raw normalized coordinates and physical signals`() {
        val a = TapSpatialData(
            chars = charArrayOf('u', 'i'),
            deltaCosts = floatArrayOf(0.0f, 0.12f),
            dtMs = 120.0f,
            overlapWithPrev = false,
            relDx = 0.44f,
            relDy = -0.05f,
            normX = 6.44f,
            normY = -0.05f,
            hasNormPos = true,
            dwellMs = 78.0f,
            touchSize = 0.08f,
            moveDist = 0.05f,
            hasPhysical = true,
        )
        val b = a.copy(chars = a.chars.copyOf(), deltaCosts = a.deltaCosts.copyOf())
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, a.copy(normX = 6.10f))
    }

    @Test
    fun `key pitch computation measures center-to-center spacing across inter-key gaps`() {
        val boxes = arrayOfNulls<KeyboardSpatialModel.KeyBox>(26)
        val rows = arrayOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
        val rowOffsets = floatArrayOf(0f, 50f, 150f)
        // Visual keycaps are 84x92 with 16px horizontal and 18px vertical gaps -> true pitch is 100x110
        for (r in rows.indices) {
            val cy = 60f + r * 110f
            for (i in rows[r].indices) {
                val ch = rows[r][i]
                val cx = 50f + rowOffsets[r] + i * 100f
                boxes[ch - 'a'] = KeyboardSpatialModel.KeyBox(
                    ch = ch,
                    cx = cx,
                    cy = cy,
                    width = 84f,
                    height = 92f,
                )
            }
        }
        val (pitchX, pitchY) = KeyboardSpatialModel.computeKeyPitch(boxes)
        assertEquals(100f, pitchX, 1e-3f)
        assertEquals(110f, pitchY, 1e-3f)
        assertEquals(true, KeyboardSpatialModel.detectStandardQwertyLayout(boxes))

        // Non-QWERTY layout (e.g. mirrored / AZERTY-like) is detected cleanly
        val altBoxes = arrayOfNulls<KeyboardSpatialModel.KeyBox>(26)
        altBoxes['q' - 'a'] = KeyboardSpatialModel.KeyBox('q', 950f, 60f, 84f, 92f)
        altBoxes['p' - 'a'] = KeyboardSpatialModel.KeyBox('p', 50f, 60f, 84f, 92f)
        altBoxes['a' - 'a'] = KeyboardSpatialModel.KeyBox('a', 100f, 170f, 84f, 92f)
        altBoxes['l' - 'a'] = KeyboardSpatialModel.KeyBox('l', 800f, 170f, 84f, 92f)
        altBoxes['z' - 'a'] = KeyboardSpatialModel.KeyBox('z', 200f, 280f, 84f, 92f)
        altBoxes['m' - 'a'] = KeyboardSpatialModel.KeyBox('m', 700f, 280f, 84f, 92f)
        assertEquals(false, KeyboardSpatialModel.detectStandardQwertyLayout(altBoxes))
    }
}
