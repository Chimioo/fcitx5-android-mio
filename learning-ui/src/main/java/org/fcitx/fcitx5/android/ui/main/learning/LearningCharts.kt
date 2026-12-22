/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.ui.main.learning

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal fun diagnoseSpatialKeySummary(ch: Char, keyDetail: SpatialKeyData?): String {
    val label = ch.uppercaseChar()
    if (keyDetail == null || keyDetail.samples <= 0f) {
        return "$label 键 · 暂无触控记录"
    }
    val hDir = when {
        keyDetail.dx > 0.05f -> "偏右 ${(abs(keyDetail.dx) * 100f).roundToInt()}%"
        keyDetail.dx < -0.05f -> "偏左 ${(abs(keyDetail.dx) * 100f).roundToInt()}%"
        else -> ""
    }
    val vDir = when {
        keyDetail.dy > 0.04f -> "偏下 ${(abs(keyDetail.dy) * 100f).roundToInt()}%"
        keyDetail.dy < -0.04f -> "偏上 ${(abs(keyDetail.dy) * 100f).roundToInt()}%"
        else -> ""
    }
    val dir = listOf(hDir, vDir).filter { it.isNotEmpty() }.joinToString(" ")
    val count = keyDetail.samples.toInt()
    return if (dir.isEmpty()) {
        "$label 键 · 触控位置居中（$count 次采样）"
    } else {
        "$label 键 · $dir（$count 次采样）"
    }
}

@Composable
fun QwertySpatialHeatmap(
    postureData: SpatialPostureData?,
    selectedKey: Char?,
    onSelectKey: (Char) -> Unit,
    modifier: Modifier = Modifier,
) {
    val keyMap = postureData?.keys?.associateBy { it.ch.firstOrNull()?.lowercaseChar() ?: 'a' } ?: emptyMap()
    val rows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
    val colors = MiuixTheme.colorScheme
    val primary = colors.primary

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        rows.forEachIndexed { rowIdx, row ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = when (rowIdx) {
                            1 -> 12.dp
                            2 -> 30.dp
                            else -> 0.dp
                        }
                    ),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for (ch in row) {
                    val data = keyMap[ch]
                    val samples = data?.samples ?: 0f
                    val isSelected = selectedKey == ch
                    val tileBg = if (isSelected) {
                        colors.tertiaryContainer
                    } else {
                        colors.secondaryContainer
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(40.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(tileBg)
                            .then(
                                if (isSelected) {
                                    Modifier.border(1.dp, primary, RoundedCornerShape(8.dp))
                                } else {
                                    Modifier
                                }
                            )
                            .clickable { onSelectKey(ch) },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (data != null && samples > 0f) {
                            Canvas(modifier = Modifier.matchParentSize()) {
                                val cx = size.width / 2f
                                val cy = size.height / 2f
                                val vx = (data.sx * data.sx).toDouble()
                                val vy = (data.sy * data.sy).toDouble()
                                val cov = data.corr.toDouble() * data.sx.toDouble() * data.sy.toDouble()
                                val trace = vx + vy
                                val disc = sqrt((vx - vy) * (vx - vy) + 4.0 * cov * cov)
                                val majorStd = sqrt(max(1e-4, 0.5 * (trace + disc))).toFloat()
                                val minorStd = sqrt(max(1e-4, 0.5 * (trace - disc))).toFloat()
                                val rx = (majorStd * size.width * 0.62f).coerceIn(4f, size.width * 0.44f)
                                val ry = (minorStd * size.height * 0.52f).coerceIn(3f, size.height * 0.42f)
                                val ox = (cx + data.dx * size.width * 0.72f).coerceIn(4f, size.width - 4f)
                                val oy = (cy + data.dy * size.height * 0.72f).coerceIn(4f, size.height - 4f)
                                val angleRad = 0.5 * atan2(2.0 * cov, vx - vy)
                                val angleDeg = Math.toDegrees(angleRad).toFloat()
                                rotate(degrees = angleDeg, pivot = Offset(ox, oy)) {
                                    drawOval(
                                        color = primary.copy(alpha = if (isSelected) 0.18f else 0.11f),
                                        topLeft = Offset(ox - rx, oy - ry),
                                        size = Size(rx * 2f, ry * 2f),
                                    )
                                }
                                // Directional drift vector from canonical key center to learned centroid
                                val driftPx = hypot(ox - cx, oy - cy)
                                if (driftPx >= 2.2.dp.toPx()) {
                                    drawLine(
                                        color = primary.copy(alpha = if (isSelected) 0.72f else 0.38f),
                                        start = Offset(cx, cy),
                                        end = Offset(ox, oy),
                                        strokeWidth = (if (isSelected) 1.5.dp else 1.1.dp).toPx(),
                                        cap = StrokeCap.Round,
                                    )
                                }
                                drawCircle(
                                    color = primary.copy(alpha = if (isSelected) 0.95f else 0.58f),
                                    radius = 2.2.dp.toPx(),
                                    center = Offset(ox, oy),
                                )
                            }
                        }
                        Text(
                            text = ch.uppercaseChar().toString(),
                            fontSize = 12.sp,
                            fontWeight = if (isSelected || samples > 0f) FontWeight.Medium else FontWeight.Normal,
                            color = when {
                                isSelected -> primary
                                samples > 0f -> colors.onSurface
                                else -> colors.onSurfaceVariantSummary.copy(alpha = 0.6f)
                            },
                        )
                    }
                }
            }
        }
    }
}
