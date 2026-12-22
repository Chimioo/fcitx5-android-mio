/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.keyboard

import android.graphics.RectF
import android.util.SparseArray
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import kotlin.math.hypot
import kotlin.math.max

data class TapSpatialData(
    val chars: CharArray,
    val deltaCosts: FloatArray,
    val dtMs: Float,
    val overlapWithPrev: Boolean,
    val relDx: Float,
    val relDy: Float,
    val normX: Float = 0f,
    val normY: Float = 0f,
    val hasNormPos: Boolean = false,
    val dwellMs: Float = 80f,
    val touchSize: Float = 0f,
    val moveDist: Float = 0f,
    val hasPhysical: Boolean = false,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TapSpatialData) return false
        return dtMs == other.dtMs &&
            overlapWithPrev == other.overlapWithPrev &&
            relDx == other.relDx &&
            relDy == other.relDy &&
            normX == other.normX &&
            normY == other.normY &&
            hasNormPos == other.hasNormPos &&
            dwellMs == other.dwellMs &&
            touchSize == other.touchSize &&
            moveDist == other.moveDist &&
            hasPhysical == other.hasPhysical &&
            chars.contentEquals(other.chars) &&
            deltaCosts.contentEquals(other.deltaCosts)
    }

    override fun hashCode(): Int {
        var result = chars.contentHashCode()
        result = 31 * result + deltaCosts.contentHashCode()
        result = 31 * result + dtMs.hashCode()
        result = 31 * result + overlapWithPrev.hashCode()
        result = 31 * result + relDx.hashCode()
        result = 31 * result + relDy.hashCode()
        result = 31 * result + normX.hashCode()
        result = 31 * result + normY.hashCode()
        result = 31 * result + hasNormPos.hashCode()
        result = 31 * result + dwellMs.hashCode()
        result = 31 * result + touchSize.hashCode()
        result = 31 * result + moveDist.hashCode()
        result = 31 * result + hasPhysical.hashCode()
        return result
    }
}

/**
 * Pure Spatial Touch Sensor Model:
 * - Captures initial touch-down centroids (immune to thumb lift-off drift) and peak contact area.
 * - Tracks chronological multi-touch down-times so rapid thumb rollover (`down(A) < down(S) < up(S) < up(A)`)
 *   preserves exact `dtMs` and mutual overlap signals for transposition correction.
 * - Emits raw canonical touch coordinates and physical graze signals without mutating the pressed key;
 *   all per-posture 2D Gaussian adaptation and joint phonetic/LM disambiguation run once in the decoder.
 */
class KeyboardSpatialModel {

    internal data class KeyBox(
        val ch: Char,
        val cx: Float,
        val cy: Float,
        val width: Float,
        val height: Float,
    )

    private data class PointerSample(
        val id: Int,
        val downX: Float,
        val downY: Float,
        var lastX: Float,
        var lastY: Float,
        val downTimeMs: Long,
        var lastTimeMs: Long,
        val dtFromPrevDownMs: Float,
        var overlapWithPrev: Boolean,
        var touchSize: Float,
    )

    private val registeredKeyViews = HashMap<Char, View>(26)
    private val registeredAuxKeyViews = HashMap<Char, View>(4)
    private val keyBoxes = arrayOfNulls<KeyBox>(26)
    private val auxKeyBoxes = HashMap<Char, KeyBox>(4)
    private var keyBoxCount = 0
    private var auxBoxCount = 0
    private var isStandardQwertyLayout = true
    private var layoutOriginX = 0f
    private var layoutOriginY = 0f

    private val activePointers = SparseArray<PointerSample>(4)
    private val recentReleased = ArrayDeque<PointerSample>(8)
    private var dispatchReleasedPointerId = MotionEvent.INVALID_POINTER_ID

    private val scratchRect = RectF()
    private val topChars = CharArray(4)
    private val topMahals = FloatArray(4)

    private var layoutWidth = 0
    private var layoutHeight = 0
    private var keyPitchX = 0f
    private var keyPitchY = 0f
    private var density = 3.0f
    private var lastChronoDownTimeMs = -1L
    private var prevUpTimeMs = -1L

    fun registerAlphaKeyView(ch: Char, view: View) {
        val lower = ch.lowercaseChar()
        if (lower in 'a'..'z') {
            registeredKeyViews[lower] = view
            val idx = lower - 'a'
            if (keyBoxes[idx] != null) {
                keyBoxes[idx] = null
                keyBoxCount = (keyBoxCount - 1).coerceAtLeast(0)
            }
        } else if (ch == ';' || ch == ' ' || ch == '\b') {
            registerAuxKeyView(ch, view)
        }
    }

    fun registerAuxKeyView(ch: Char, view: View) {
        registeredAuxKeyViews[ch] = view
        if (auxKeyBoxes.remove(ch) != null) {
            auxBoxCount = (auxBoxCount - 1).coerceAtLeast(0)
        }
    }

    fun invalidateLayout() {
        keyBoxes.fill(null)
        auxKeyBoxes.clear()
        keyBoxCount = 0
        auxBoxCount = 0
        isStandardQwertyLayout = true
        layoutOriginX = 0f
        layoutOriginY = 0f
        layoutWidth = 0
        layoutHeight = 0
        keyPitchX = 0f
        keyPitchY = 0f
        activePointers.clear()
        recentReleased.clear()
        dispatchReleasedPointerId = MotionEvent.INVALID_POINTER_ID
        lastChronoDownTimeMs = -1L
        prevUpTimeMs = -1L
    }

    fun endDispatchTouchEvent() {
        dispatchReleasedPointerId = MotionEvent.INVALID_POINTER_ID
    }

    fun onDispatchTouchEvent(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointers.clear()
                val pid = event.getPointerId(0)
                val downTime = event.downTime
                val dt = computeChronoDtMs(downTime)
                val overlapped = prevUpTimeMs in 1..Long.MAX_VALUE && event.eventTime < prevUpTimeMs
                activePointers.put(
                    pid,
                    PointerSample(
                        id = pid,
                        downX = event.x,
                        downY = event.y,
                        lastX = event.x,
                        lastY = event.y,
                        downTimeMs = downTime,
                        lastTimeMs = event.eventTime,
                        dtFromPrevDownMs = dt,
                        overlapWithPrev = overlapped,
                        touchSize = event.getSize(0).coerceIn(0f, 1f),
                    )
                )
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = event.actionIndex
                val pid = event.getPointerId(idx)
                val x = event.getX(idx)
                val y = event.getY(idx)
                val downTime = event.eventTime
                val dt = computeChronoDtMs(downTime)
                val hasActive = activePointers.size() > 0
                val overlapped = hasActive ||
                    (prevUpTimeMs in 1..Long.MAX_VALUE && downTime < prevUpTimeMs)
                // Mark already-down pointers as overlapping too so out-of-order thumb rollover
                // (down(A) < down(S) < up(S) < up(A)) flags BOTH keys accurately!
                if (hasActive) {
                    for (i in 0 until activePointers.size()) {
                        activePointers.valueAt(i).overlapWithPrev = true
                    }
                }
                activePointers.put(
                    pid,
                    PointerSample(
                        id = pid,
                        downX = x,
                        downY = y,
                        lastX = x,
                        lastY = y,
                        downTimeMs = downTime,
                        lastTimeMs = downTime,
                        dtFromPrevDownMs = dt,
                        overlapWithPrev = overlapped,
                        touchSize = event.getSize(idx).coerceIn(0f, 1f),
                    )
                )
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    val pid = event.getPointerId(i)
                    val sample = activePointers.get(pid) ?: continue
                    sample.lastX = event.getX(i)
                    sample.lastY = event.getY(i)
                    sample.lastTimeMs = event.eventTime
                    // Track peak contact area (initial ACTION_DOWN size is often near 0 before thumb flattens).
                    val sz = event.getSize(i).coerceIn(0f, 1f)
                    if (sz > sample.touchSize) sample.touchSize = sz
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val idx = event.actionIndex
                val pid = event.getPointerId(idx)
                dispatchReleasedPointerId = pid
                val pIdx = activePointers.indexOfKey(pid)
                val sample = if (pIdx >= 0) activePointers.valueAt(pIdx).also { activePointers.removeAt(pIdx) } else null
                if (sample != null) {
                    sample.lastX = event.getX(idx)
                    sample.lastY = event.getY(idx)
                    sample.lastTimeMs = event.eventTime
                    val sz = event.getSize(idx).coerceIn(0f, 1f)
                    if (sz > sample.touchSize) sample.touchSize = sz
                    pushReleased(sample)
                }
                prevUpTimeMs = event.eventTime
            }
            MotionEvent.ACTION_UP -> {
                val pid = event.getPointerId(0)
                dispatchReleasedPointerId = pid
                val pIdx = activePointers.indexOfKey(pid)
                val sample = if (pIdx >= 0) activePointers.valueAt(pIdx).also { activePointers.removeAt(pIdx) } else null
                if (sample != null) {
                    sample.lastX = event.x
                    sample.lastY = event.y
                    sample.lastTimeMs = event.eventTime
                    val sz = event.getSize(0).coerceIn(0f, 1f)
                    if (sz > sample.touchSize) sample.touchSize = sz
                    pushReleased(sample)
                }
                for (i in 0 until activePointers.size()) {
                    pushReleased(activePointers.valueAt(i))
                }
                activePointers.clear()
                prevUpTimeMs = event.eventTime
            }
            MotionEvent.ACTION_CANCEL -> {
                dispatchReleasedPointerId = MotionEvent.INVALID_POINTER_ID
                activePointers.clear()
            }
        }
    }

    private fun computeChronoDtMs(downTimeMs: Long): Float {
        val dt = if (lastChronoDownTimeMs in 1..downTimeMs) {
            (downTimeMs - lastChronoDownTimeMs).coerceAtMost(5000L).toFloat()
        } else {
            200.0f
        }
        if (downTimeMs > lastChronoDownTimeMs) {
            lastChronoDownTimeMs = downTimeMs
        }
        return dt
    }

    private fun pushReleased(sample: PointerSample) {
        if (recentReleased.size >= 8) {
            recentReleased.removeFirst()
        }
        recentReleased.addLast(sample)
    }

    private fun ensureKeyGeometry(root: ViewGroup) {
        val w = root.width
        val h = root.height
        if (w <= 0 || h <= 0) return
        if (w == layoutWidth && h == layoutHeight &&
            keyBoxCount == registeredKeyViews.size && keyBoxCount > 0 &&
            auxBoxCount == registeredAuxKeyViews.size
        ) {
            return
        }
        density = root.resources.displayMetrics.density.coerceAtLeast(1.0f)
        keyBoxes.fill(null)
        auxKeyBoxes.clear()
        keyBoxCount = 0
        auxBoxCount = 0
        for ((ch, view) in registeredKeyViews) {
            if (view.visibility == View.GONE || view.width <= 0 || view.height <= 0) continue
            if (keyBoundsInRoot(root, view, scratchRect)) {
                keyBoxes[ch - 'a'] = KeyBox(
                    ch = ch,
                    cx = scratchRect.centerX(),
                    cy = scratchRect.centerY(),
                    width = scratchRect.width(),
                    height = scratchRect.height(),
                )
                keyBoxCount++
            }
        }
        for ((ch, view) in registeredAuxKeyViews) {
            if (view.visibility == View.GONE || view.width <= 0 || view.height <= 0) continue
            if (keyBoundsInRoot(root, view, scratchRect)) {
                auxKeyBoxes[ch] = KeyBox(
                    ch = ch,
                    cx = scratchRect.centerX(),
                    cy = scratchRect.centerY(),
                    width = scratchRect.width(),
                    height = scratchRect.height(),
                )
                auxBoxCount++
            }
        }
        if (keyBoxCount > 0) {
            layoutWidth = w
            layoutHeight = h
            val (px, py) = computeKeyPitch(keyBoxes)
            keyPitchX = px
            keyPitchY = py
            isStandardQwertyLayout = detectStandardQwertyLayout(keyBoxes)
            var minX = Float.MAX_VALUE
            var minY = Float.MAX_VALUE
            for (b in keyBoxes) {
                if (b != null) {
                    if (b.cx < minX) minX = b.cx
                    if (b.cy < minY) minY = b.cy
                }
            }
            layoutOriginX = if (minX < Float.MAX_VALUE) minX else 0f
            layoutOriginY = if (minY < Float.MAX_VALUE) minY else 0f
        }
    }

    fun buildTapSpatialData(
        root: ViewGroup,
        keyView: View?,
        pressedChar: Char?,
        eventTimeMs: Long,
    ): TapSpatialData? {
        ensureKeyGeometry(root)
        val lowerPressed = pressedChar?.lowercaseChar()?.takeIf { it in 'a'..'z' }
        val targetBox = lowerPressed?.let { keyBoxes[it - 'a'] }
            ?: pressedChar?.let { auxKeyBoxes[it] }

        val hasTargetRect = keyView != null && keyBoundsInRoot(root, keyView, scratchRect)
        val refX = if (hasTargetRect) scratchRect.centerX() else targetBox?.cx
        val refY = if (hasTargetRect) scratchRect.centerY() else targetBox?.cy

        var bestSample: PointerSample? = null
        var bestInRecent = false
        // Prefer exact pointerId matching during synchronous ACTION_UP/ACTION_POINTER_UP
        // dispatch so rapid multi-thumb rollover never steals the other finger's sample.
        val exactPid = dispatchReleasedPointerId
        if (exactPid != MotionEvent.INVALID_POINTER_ID) {
            for (i in recentReleased.size - 1 downTo 0) {
                val s = recentReleased[i]
                if (s.id == exactPid && eventTimeMs - s.lastTimeMs <= 1500L) {
                    bestSample = s
                    bestInRecent = true
                    break
                }
            }
            if (bestSample == null) {
                val active = activePointers.get(exactPid)
                if (active != null && eventTimeMs - active.lastTimeMs <= 1500L) {
                    bestSample = active
                }
            }
        }
        if (bestSample == null && refX != null && refY != null) {
            var bestDistSq = Float.MAX_VALUE
            fun consider(s: PointerSample, fromRecent: Boolean) {
                if (eventTimeMs - s.lastTimeMs <= 1500L) {
                    val dx = s.downX - refX
                    val dy = s.downY - refY
                    val d2 = dx * dx + dy * dy
                    if (d2 < bestDistSq) {
                        bestDistSq = d2
                        bestSample = s
                        bestInRecent = fromRecent
                    }
                }
            }
            for (s in recentReleased) consider(s, true)
            for (i in 0 until activePointers.size()) {
                consider(activePointers.valueAt(i), false)
            }
        }
        if (bestInRecent && bestSample != null) {
            recentReleased.remove(bestSample)
        }

        val sample = bestSample
        val dtMs = sample?.dtFromPrevDownMs ?: computeChronoDtMs(eventTimeMs)

        if (sample == null || keyBoxCount == 0) {
            return TapSpatialData(
                chars = CharArray(0),
                deltaCosts = FloatArray(0),
                dtMs = dtMs,
                overlapWithPrev = sample?.overlapWithPrev ?: false,
                relDx = 0f,
                relDy = 0f,
                normX = 0f,
                normY = 0f,
                hasNormPos = false,
            )
        }

        // Always use RAW initial touch-down coordinate (never distorted by lift-off or hitbox warp).
        val tx = sample.downX
        val ty = sample.downY

        var topCount = 0
        for (idx in 0 until 26) {
            val box = keyBoxes[idx] ?: continue
            val pitchW = if (keyPitchX > 0f) keyPitchX else box.width
            val pitchH = if (keyPitchY > 0f) keyPitchY else box.height
            val sx = (pitchW * 0.42f).coerceAtLeast(10f * density)
            val sy = (pitchH * 0.48f).coerceAtLeast(12f * density)
            val nx = (tx - box.cx) / sx
            val ny = (ty - box.cy) / sy
            val mahal = 0.5f * (nx * nx + ny * ny)
            if (topCount < 4) {
                var pos = topCount
                while (pos > 0 && mahal < topMahals[pos - 1]) {
                    topMahals[pos] = topMahals[pos - 1]
                    topChars[pos] = topChars[pos - 1]
                    pos--
                }
                topMahals[pos] = mahal
                topChars[pos] = box.ch
                topCount++
            } else if (mahal < topMahals[3]) {
                var pos = 3
                while (pos > 0 && mahal < topMahals[pos - 1]) {
                    topMahals[pos] = topMahals[pos - 1]
                    topChars[pos] = topChars[pos - 1]
                    pos--
                }
                topMahals[pos] = mahal
                topChars[pos] = box.ch
            }
        }

        val minMahal = if (topCount > 0) topMahals[0] else 0f
        val outChars = CharArray(topCount)
        val outDeltas = FloatArray(topCount)
        for (i in 0 until topCount) {
            outChars[i] = topChars[i]
            outDeltas[i] = (topMahals[i] - minMahal).coerceIn(0f, 10f)
        }

        val relDx: Float
        val relDy: Float
        val normX: Float
        val normY: Float
        val hasNormPos: Boolean
        val anchorBox = targetBox ?: (if (topCount > 0) keyBoxes[topChars[0] - 'a'] else null)
        if (anchorBox != null && anchorBox.width > 0f && anchorBox.height > 0f) {
            val pitchW = if (keyPitchX > 0f) keyPitchX else anchorBox.width
            val pitchH = if (keyPitchY > 0f) keyPitchY else anchorBox.height
            val rawRelDx = (tx - anchorBox.cx) / pitchW
            val rawRelDy = (ty - anchorBox.cy) / pitchH
            relDx = rawRelDx.coerceIn(-1f, 1f)
            relDy = rawRelDy.coerceIn(-1f, 1f)
            if (isStandardQwertyLayout && anchorBox.ch in 'a'..'z') {
                val anchorIdx = anchorBox.ch - 'a'
                normX = CANONICAL_X[anchorIdx] + rawRelDx.coerceIn(-1.5f, 1.5f)
                normY = CANONICAL_Y[anchorIdx] + rawRelDy.coerceIn(-1.5f, 1.5f)
            } else {
                // Layout-relative canonical coordinates for non-QWERTY layouts or auxiliary keys (e.g. Shuangpin ';').
                normX = ((tx - layoutOriginX) / pitchW).coerceIn(-1.5f, 11.5f)
                normY = ((ty - layoutOriginY) / pitchH).coerceIn(-1.5f, 4.5f)
            }
            hasNormPos = true
        } else {
            relDx = 0f
            relDy = 0f
            normX = 0f
            normY = 0f
            hasNormPos = false
        }

        val rawEndMs = if (sample.lastTimeMs > sample.downTimeMs) sample.lastTimeMs else eventTimeMs
        val dwellMs = (rawEndMs - sample.downTimeMs).coerceIn(0L, 2000L).toFloat()
        val moveDist = if (anchorBox != null && anchorBox.width > 0f) {
            val pitchW = if (keyPitchX > 0f) keyPitchX else anchorBox.width
            (hypot(sample.lastX - sample.downX, sample.lastY - sample.downY) / pitchW)
                .coerceIn(0f, 3f)
        } else {
            0f
        }

        return TapSpatialData(
            chars = outChars,
            deltaCosts = outDeltas,
            dtMs = dtMs,
            overlapWithPrev = sample.overlapWithPrev,
            relDx = relDx,
            relDy = relDy,
            normX = normX,
            normY = normY,
            hasNormPos = hasNormPos,
            dwellMs = dwellMs,
            touchSize = sample.touchSize,
            moveDist = moveDist,
            hasPhysical = true,
        )
    }

    companion object {
        private val CANONICAL_X = FloatArray(26)
        private val CANONICAL_Y = FloatArray(26)

        init {
            val row0 = "qwertyuiop"
            val row1 = "asdfghjkl"
            val row2 = "zxcvbnm"
            for (i in row0.indices) {
                val idx = row0[i] - 'a'
                CANONICAL_X[idx] = i.toFloat()
                CANONICAL_Y[idx] = 0f
            }
            for (i in row1.indices) {
                val idx = row1[i] - 'a'
                CANONICAL_X[idx] = i.toFloat() + 0.5f
                CANONICAL_Y[idx] = 1f
            }
            for (i in row2.indices) {
                val idx = row2[i] - 'a'
                CANONICAL_X[idx] = i.toFloat() + 1.5f
                CANONICAL_Y[idx] = 2f
            }
        }

        /**
         * Compute center-to-center horizontal and vertical QWERTY key pitch so
         * canonical touch normalization (`normX`, `normY`) matches exact 1.0-unit
         * canonical spacing even when keycap views have inter-key margins/padding.
         */
        internal fun computeKeyPitch(boxes: Array<KeyBox?>): Pair<Float, Float> {
            val rows = arrayOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
            val dxSamples = ArrayList<Float>(24)
            val rowCy = FloatArray(3)
            val rowCounts = IntArray(3)
            for (r in rows.indices) {
                val row = rows[r]
                for (i in row.indices) {
                    val b = boxes[row[i] - 'a'] ?: continue
                    rowCy[r] += b.cy
                    rowCounts[r]++
                    if (i + 1 < row.length) {
                        val next = boxes[row[i + 1] - 'a']
                        if (next != null) {
                            val d = next.cx - b.cx
                            if (d > 1f) dxSamples.add(d)
                        }
                    }
                }
            }
            val pitchX = if (dxSamples.isNotEmpty()) {
                dxSamples.sort()
                dxSamples[dxSamples.size / 2]
            } else {
                val widths = boxes.mapNotNull { it?.width?.takeIf { w -> w > 1f } }.sorted()
                if (widths.isNotEmpty()) widths[widths.size / 2] else 0f
            }
            val dySamples = ArrayList<Float>(2)
            for (r in 0..1) {
                if (rowCounts[r] > 0 && rowCounts[r + 1] > 0) {
                    val d = (rowCy[r + 1] / rowCounts[r + 1]) - (rowCy[r] / rowCounts[r])
                    if (d > 1f) dySamples.add(d)
                }
            }
            val pitchY = if (dySamples.isNotEmpty()) {
                dySamples.sum() / dySamples.size
            } else {
                val heights = boxes.mapNotNull { it?.height?.takeIf { h -> h > 1f } }.sorted()
                if (heights.isNotEmpty()) heights[heights.size / 2] else 0f
            }
            return pitchX to pitchY
        }

        internal fun detectStandardQwertyLayout(boxes: Array<KeyBox?>): Boolean {
            val q = boxes['q' - 'a'] ?: return true
            val p = boxes['p' - 'a'] ?: return true
            val a = boxes['a' - 'a'] ?: return true
            val l = boxes['l' - 'a'] ?: return true
            val z = boxes['z' - 'a'] ?: return true
            val m = boxes['m' - 'a'] ?: return true
            return q.cx < p.cx && a.cx < l.cx && z.cx < m.cx &&
                q.cy < a.cy && a.cy < z.cy
        }

        /**
         * Pure rollover timing simulation helper for JVM unit testing.
         */
        internal fun computeChronoRolloverDt(prevDownMs: Long, curDownMs: Long): Float {
            return if (prevDownMs in 1..curDownMs) {
                max(0L, curDownMs - prevDownMs).coerceAtMost(5000L).toFloat()
            } else {
                200.0f
            }
        }

        fun keyBoundsInRoot(root: ViewGroup, target: View, out: RectF): Boolean {
            if (target.width <= 0 || target.height <= 0) return false
            var x = 0f
            var y = 0f
            var cur: View? = target
            while (cur != null && cur !== root) {
                x += cur.left + cur.translationX
                y += cur.top + cur.translationY
                val p = cur.parent
                cur = if (p is View) p else null
            }
            if (cur !== root) return false
            out.set(x, y, x + target.width, y + target.height)
            return true
        }
    }
}
