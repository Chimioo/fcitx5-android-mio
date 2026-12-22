/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2025 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.keyboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils
import org.fcitx.fcitx5.android.data.theme.Theme
import splitties.dimensions.dp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Renders soft, expanding glowing rings behind keyboard keys.
 * Each tap begins as a bright core orb and hollows out in the center as it
 * sweeps across and beyond the keyboard bounds.
 */
class KeyGlowRenderer(
    private val host: View,
    theme: Theme,
    private val minRadiusPx: Float,
    private val edgeOvershootPx: Float
) {
    private data class GlowInstance(
        val x: Float,
        val y: Float,
        val startTimeMs: Long,
        val maxRadius: Float
    )

    private val glows = ArrayList<GlowInstance>(8)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val isDarkTheme = theme.isDark
    private val themeAccentColor = theme.accentKeyBackgroundColor
    private var glowBaseColor = themeAccentColor
    private var coreBaseColor = blendCoreColor(glowBaseColor)

    private val colors5 = IntArray(5)
    private val stops5 = FloatArray(5)
    private val colors3 = IntArray(3)
    private val stops3 = FloatArray(3)

    fun updateColor(followTheme: Boolean, customColorHex: String) {
        val parsed = if (followTheme) {
            themeAccentColor
        } else {
            parseHexColor(customColorHex) ?: themeAccentColor
        }
        glowBaseColor = parsed
        coreBaseColor = blendCoreColor(parsed)
    }

    private fun blendCoreColor(@ColorInt base: Int): Int =
        ColorUtils.blendARGB(base, Color.WHITE, if (isDarkTheme) 0.72f else 0.85f)

    @ColorInt
    private fun parseHexColor(raw: String): Int? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val normalized = if (trimmed.startsWith("#")) trimmed else "#$trimmed"
        return runCatching { Color.parseColor(normalized) }.getOrNull()
    }

    fun spawn(x: Float, y: Float) {
        val w = host.width.toFloat()
        val h = host.height.toFloat()
        if (w <= 0f || h <= 0f) return

        val maxDist = hypot(max(x, w - x), max(y, h - y))
        if (glows.size >= MAX_ACTIVE_GLOWS) {
            glows.removeAt(0)
        }
        glows.add(
            GlowInstance(
                x = x,
                y = y,
                startTimeMs = SystemClock.uptimeMillis(),
                maxRadius = maxDist + edgeOvershootPx
            )
        )
        host.postInvalidateOnAnimation()
    }

    fun clear() {
        if (glows.isNotEmpty()) {
            glows.clear()
            host.invalidate()
        }
    }

    fun draw(canvas: Canvas) {
        if (glows.isEmpty()) return

        val now = SystemClock.uptimeMillis()
        var i = glows.size - 1
        while (i >= 0) {
            val g = glows[i]
            val elapsed = now - g.startTimeMs
            if (elapsed >= DURATION_MS) {
                glows.removeAt(i)
                i--
                continue
            }
            if (elapsed >= 0L) {
                val t = elapsed.toFloat() / DURATION_MS
                drawGlow(canvas, g, t)
            }
            i--
        }

        if (glows.isNotEmpty()) {
            host.postInvalidateOnAnimation()
        }
    }

    private fun drawGlow(canvas: Canvas, g: GlowInstance, t: Float) {
        val ease = 1f - (1f - t).pow(2.4f)
        val radius = minRadiusPx + (g.maxRadius - minRadiusPx) * ease
        if (radius <= 0f) return

        val fade = (1f - t).pow(1.25f)
        val centerSolid = (1f - t * 4.0f).coerceAtLeast(0f)
        val hollowStop = min(0.68f, t * 0.72f)
        val peakStop = hollowStop + (1f - hollowStop) * 0.42f

        val coreAlpha = (if (isDarkTheme) 0.70f else 0.82f) * centerSolid * fade
        val peakAlpha = (if (isDarkTheme) 0.65f else 0.72f) * fade

        val shader = if (hollowStop > 0.03f) {
            colors5[0] = withAlpha(coreBaseColor, coreAlpha)
            colors5[1] = withAlpha(glowBaseColor, (if (isDarkTheme) 0.12f else 0.16f) * centerSolid * fade)
            colors5[2] = withAlpha(glowBaseColor, 0.02f * fade)
            colors5[3] = withAlpha(glowBaseColor, peakAlpha)
            colors5[4] = withAlpha(glowBaseColor, 0f)

            stops5[0] = 0f
            stops5[1] = hollowStop * 0.75f
            stops5[2] = hollowStop
            stops5[3] = peakStop
            stops5[4] = 1f

            RadialGradient(g.x, g.y, radius, colors5, stops5, Shader.TileMode.CLAMP)
        } else {
            colors3[0] = withAlpha(coreBaseColor, coreAlpha)
            colors3[1] = withAlpha(glowBaseColor, peakAlpha)
            colors3[2] = withAlpha(glowBaseColor, 0f)

            stops3[0] = 0f
            stops3[1] = peakStop
            stops3[2] = 1f

            RadialGradient(g.x, g.y, radius, colors3, stops3, Shader.TileMode.CLAMP)
        }

        paint.shader = shader
        canvas.drawCircle(g.x, g.y, radius, paint)
        paint.shader = null
    }

    private fun withAlpha(@ColorInt color: Int, alphaFraction: Float): Int {
        val alpha = (alphaFraction.coerceIn(0f, 1f) * 255f).roundToInt()
        return ColorUtils.setAlphaComponent(color, alpha)
    }

    companion object {
        private const val DURATION_MS = 720L
        private const val MAX_ACTIVE_GLOWS = 16
    }
}

class KeyGlowView(context: Context, theme: Theme) : View(context) {
    private val renderer = KeyGlowRenderer(this, theme, dp(18f), dp(48f))

    fun updateColor(followTheme: Boolean, customColorHex: String) {
        renderer.updateColor(followTheme, customColorHex)
    }

    fun spawn(x: Float, y: Float) {
        renderer.spawn(x, y)
    }

    fun clear() {
        renderer.clear()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        renderer.draw(canvas)
    }
}
