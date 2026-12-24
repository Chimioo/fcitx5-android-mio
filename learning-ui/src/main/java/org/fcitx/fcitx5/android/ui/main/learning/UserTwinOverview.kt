/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Chimioo
 */
package org.fcitx.fcitx5.android.ui.main.learning

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UserTwinOverview(
    data: UserTwinDashboard,
    labels: Map<String, String>,
    onOpenSettings: () -> Unit,
    onForgetPersona: (Int) -> Unit,
    onRequestRenamePersona: (UserTwinPersonaData) -> Unit,
    onPinPersona: (Int, Boolean) -> Unit,
    onForgetPhonology: (Int) -> Unit,
    onUnblockPhonology: (Int) -> Unit,
    onAcceptPhraseProposal: (text: String, timeBandMask: Int) -> Unit,
    onDismissPhraseProposal: (text: String) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val muted = colors.onSurfaceVariantSummary
    var expanded by remember { mutableStateOf(false) }

    Column {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            SmallTitle(text = "输入习惯分析", modifier = Modifier.weight(1f))
            Text(
                text = if (data.enabled) "设置" else "已暂停 · 设置",
                color = colors.primary,
                fontSize = 13.sp,
                modifier = Modifier.clickable(onClick = onOpenSettings).padding(12.dp),
            )
        }
        Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    OverviewMetricColumn(
                        value = "${data.personas.size}",
                        label = "输入场景",
                        modifier = Modifier.weight(1f),
                    )
                    OverviewMetricColumn(
                        value = "${data.semanticVocab}",
                        label = "关联词数",
                        modifier = Modifier.weight(1f),
                    )
                    OverviewMetricColumn(
                        value = data.inferredGripLabel,
                        label = "握持方式",
                        modifier = Modifier.weight(1.2f),
                    )
                }

                Text(
                    text = "语义向量 ${data.semanticDim} 维 · 常用句式 ${data.slotTemplates} 条",
                    fontSize = 12.5.sp,
                    color = muted,
                )

                if (data.phraseProposals.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.secondaryContainer)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "常用语建议",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.onSurface,
                        )
                        data.phraseProposals.take(3).forEach { prop ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = prop.text,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = colors.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "累计使用 ${prop.hits} 次，分布在 ${prop.distinctDays} 天",
                                        fontSize = 11.5.sp,
                                        color = muted,
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text(
                                        text = "加入",
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = colors.primary,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable { onAcceptPhraseProposal(prop.text, prop.timeBandMask) }
                                            .padding(horizontal = 6.dp, vertical = 3.dp),
                                    )
                                    Text(
                                        text = "忽略",
                                        fontSize = 12.5.sp,
                                        color = muted,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable { onDismissPhraseProposal(prop.text) }
                                            .padding(horizontal = 6.dp, vertical = 3.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                Text(
                    text = if (expanded) "收起详情" else "查看分析详情",
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { expanded = !expanded }
                        .padding(vertical = 4.dp),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.primary,
                )

                if (expanded) {
                    // 1) Discovered Latent Personas
                    if (data.personas.isNotEmpty()) {
                        Text("常用输入场景", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            data.personas.forEach { persona ->
                                val isDominant = persona.id == data.activePersonaId
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(colors.secondaryContainer)
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        val titleText = persona.customLabel.ifBlank {
                                            "场景 ${persona.id} · ${persona.style}"
                                        }
                                        val pinnedSuffix = if (persona.pinned) " ★" else ""
                                        val matchSuffix =
                                            if (isDominant) "（匹配度 ${(persona.belief * 100f).roundToInt()}%）" else ""
                                        Text(
                                            text = "$titleText$pinnedSuffix$matchSuffix",
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = if (isDominant) colors.primary else colors.onSurface,
                                            modifier = Modifier.weight(1f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text(
                                                text = if (persona.pinned) "取消置顶" else "置顶",
                                                fontSize = 12.sp,
                                                color = if (persona.pinned) colors.primary else muted,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .clickable { onPinPersona(persona.id, !persona.pinned) }
                                                    .padding(horizontal = 5.dp, vertical = 2.dp),
                                            )
                                            Text(
                                                text = "命名",
                                                fontSize = 12.sp,
                                                color = colors.primary,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .clickable { onRequestRenamePersona(persona) }
                                                    .padding(horizontal = 5.dp, vertical = 2.dp),
                                            )
                                            Text(
                                                text = "删除",
                                                fontSize = 12.sp,
                                                color = colors.error,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .clickable { onForgetPersona(persona.id) }
                                                    .padding(horizontal = 5.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                    val appSummary = persona.topApps.take(2)
                                        .joinToString(" / ") { LearningLabels.appLabel(it, labels) }
                                    Text(
                                        text = "${persona.peakTimeBand} · ${persona.commits} 次 · 平均 ${"%.1f".format(persona.avgChars)} 字" +
                                            if (appSummary.isNotEmpty()) " · $appSummary" else "",
                                        fontSize = 11.5.sp,
                                        color = muted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (persona.topWords.isNotEmpty()) {
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            persona.topWords.forEach { w ->
                                                Box(
                                                    modifier = Modifier
                                                        .clip(RoundedCornerShape(8.dp))
                                                        .background(colors.surface)
                                                        .padding(horizontal = 8.dp, vertical = 3.dp),
                                                ) {
                                                    Text(text = w, fontSize = 12.sp, color = colors.onSurface)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // 2) Active Semantic Field
                    if (data.activeTopics.isNotEmpty()) {
                        Text("近期话题关联词", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            data.activeTopics.forEach { t ->
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(colors.secondaryContainer)
                                        .padding(horizontal = 10.dp, vertical = 5.dp),
                                ) {
                                    Text(
                                        text = "${t.word} +${"%.2f".format(t.score)}",
                                        fontSize = 12.5.sp,
                                        color = colors.onSurface,
                                    )
                                }
                            }
                        }
                    }

                    // 3) Asymmetric Soft Phonology Rules
                    if (data.phonologyRules.isNotEmpty()) {
                        Text("常见拼音混淆", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            data.phonologyRules.forEach { rule ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        val statusLabel = when {
                                            rule.blocked -> " · 已屏蔽"
                                            rule.active -> " · 已生效"
                                            else -> " · 观察中"
                                        }
                                        Text(
                                            text = "${rule.label}$statusLabel",
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = when {
                                                rule.blocked -> muted
                                                rule.active -> colors.primary
                                                else -> colors.onSurface
                                            },
                                        )
                                        Text(
                                            text = "混淆率 ${(rule.rate * 100f).roundToInt()}% (${rule.errors.roundToInt()}/${rule.opportunities.roundToInt()} 次 · 覆盖 ${rule.distinctWords} 词)",
                                            fontSize = 11.5.sp,
                                            color = muted,
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    if (rule.blocked) {
                                        Text(
                                            text = "恢复",
                                            fontSize = 12.sp,
                                            color = colors.primary,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .clickable { onUnblockPhonology(rule.id) }
                                                .padding(horizontal = 6.dp, vertical = 2.dp),
                                        )
                                    } else {
                                        Text(
                                            text = "屏蔽",
                                            fontSize = 12.sp,
                                            color = colors.error,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .clickable { onForgetPhonology(rule.id) }
                                                .padding(horizontal = 6.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 4) Counterfactual Safety Lock Channel Trust (with progress bars & win telemetry)
                    if (data.channels.isNotEmpty()) {
                        Text("自适应通道可信度", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            data.channels.forEach { ch ->
                                val trustPct = (ch.trust * 100f).roundToInt()
                                val barFrac = (ch.trust / 1.35f).coerceIn(0f, 1f)
                                val winInfo = if (ch.trials > 0) {
                                    val wr = ((ch.wins.toFloat() / ch.trials.toFloat()) * 100f).roundToInt()
                                    " · ${ch.wins}胜/${ch.hurts}误 ($wr%)"
                                } else {
                                    ""
                                }
                                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = ch.displayName() + if (!ch.enabled) "（已关闭）" else winInfo,
                                            fontSize = 12.sp,
                                            color = muted,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "$trustPct%",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = if (!ch.enabled || ch.trust <= 0.10f) muted else colors.onSurface,
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(4.dp)
                                            .clip(RoundedCornerShape(2.dp))
                                            .background(colors.secondaryContainer),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth(barFrac)
                                                .height(4.dp)
                                                .clip(RoundedCornerShape(2.dp))
                                                .background(
                                                    if (!ch.enabled || ch.trust <= 0.10f) {
                                                        muted.copy(alpha = 0.45f)
                                                    } else {
                                                        colors.primary
                                                    }
                                                ),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "平均按键间隔 ${data.intraDtMean.roundToInt()} 毫秒",
                        fontSize = 11.5.sp,
                        color = muted,
                    )
                }
            }
        }
    }
}

@Composable
internal fun UserTwinSettings(
    data: UserTwinDashboard,
    callbacks: LearningDashboardCallbacks,
    onRequestResetTwin: () -> Unit,
) {
    fun channelOn(name: String): Boolean =
        data.channels.firstOrNull { it.name == name }?.enabled ?: true

    Column {
        SmallTitle(text = "输入习惯分析")
        Card(modifier = Modifier.fillMaxWidth()) {
            SwitchPreference(
                checked = data.enabled,
                onCheckedChange = callbacks::onToggleTwin,
                title = "启用输入习惯分析",
                summary = "按习惯调整排序与纠错",
            )
            if (data.enabled) {
                SwitchPreference(
                    checked = channelOn("persona"),
                    onCheckedChange = { callbacks.onToggleTwinChannel("persona", it) },
                    title = "识别输入场景",
                    summary = "按应用和用词推荐",
                )
                SwitchPreference(
                    checked = channelOn("topic"),
                    onCheckedChange = { callbacks.onToggleTwinChannel("topic", it) },
                    title = "话题联想",
                    summary = "关联近期话题",
                )
                SwitchPreference(
                    checked = channelOn("phonology"),
                    onCheckedChange = { callbacks.onToggleTwinChannel("phonology", it) },
                    title = "拼音纠错",
                    summary = "纠正易混淆读音",
                )
                SwitchPreference(
                    checked = channelOn("kalman"),
                    onCheckedChange = { callbacks.onToggleTwinChannel("kalman", it) },
                    title = "握姿适配",
                    summary = "按握姿校正按键偏差",
                )
                SwitchPreference(
                    checked = channelOn("slots"),
                    onCheckedChange = { callbacks.onToggleTwinChannel("slots", it) },
                    title = "常用句式补全",
                    summary = "补全含数字或英文句式",
                )
            }
            ArrowPreference(title = "清空输入习惯分析记录", onClick = onRequestResetTwin)
        }
    }
}
