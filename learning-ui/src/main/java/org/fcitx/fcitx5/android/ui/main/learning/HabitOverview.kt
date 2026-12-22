// SPDX-License-Identifier: LGPL-2.1-or-later
package org.fcitx.fcitx5.android.ui.main.learning

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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

@Composable
internal fun HabitOverview(
    data: HabitDashboard,
    labels: Map<String, String>,
    settings: () -> Unit,
    forget: (String) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val muted = colors.onSurfaceVariantSummary
    var expanded by remember { mutableStateOf(false) }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            SmallTitle(text = "个人预测", modifier = Modifier.weight(1f))
            Text(
                text = if (data.enabled) "设置" else "已暂停 · 设置",
                color = colors.primary, fontSize = 13.sp,
                modifier = Modifier.clickable(onClick = settings).padding(12.dp),
            )
        }
        Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    val rate = if (data.trials == 0L) "—" else
                        "%.1f%%".format(100.0 * data.hits / data.trials)
                    OverviewMetricColumn(rate, "前三项命中率", Modifier.weight(1.2f))
                    OverviewMetricColumn("${data.picked}", "联想选用次数", Modifier.weight(1f))
                    OverviewMetricColumn("${data.saved}", "预计节省按键数", Modifier.weight(1f))
                }
                if (data.trials == 0L) {
                    Text(
                        text = "暂无统计数据。下次输入的内容与前三项联想之一相符时，计为一次命中。",
                        fontSize = 13.sp, color = muted,
                    )
                } else {
                    Text(
                        text = "共评估 ${data.trials} 次，前三项命中 ${data.hits} 次，其中手动输入 ${data.manual} 次。",
                        fontSize = 13.sp, color = muted,
                    )
                }
                Text(
                    text = "已记录 ${data.durable} 条表达习惯",
                    fontSize = 12.sp, color = muted,
                )
                Text(
                    text = if (expanded) "收起详情" else "查看场景和推荐原因",
                    modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded }
                        .padding(vertical = 6.dp),
                    fontSize = 13.sp, fontWeight = FontWeight.Medium, color = colors.primary,
                )
                if (expanded) {
                    Text(
                        text = "使用简拼或补全 ${data.shortcutHits} 次，撤销 ${data.undos} 次。节省的按键数按全拼长度扣除实际输入和选词次数估算。",
                        fontSize = 12.sp, color = muted,
                    )
                    Text(
                        text = "与习惯排序前相比，联想首选由错变对 ${data.improved} 次，由对变错 ${data.worsened} 次。",
                        fontSize = 12.sp, color = muted,
                    )
                    if (data.reasons.isNotEmpty()) {
                        Text("近期推荐", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                    }
                    data.reasons.forEach { reason ->
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { forget(reason.word) }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(reason.word, fontSize = 15.sp)
                                Text(
                                    "${reason.explanation()} · 使用 ${reason.confirmations} 次",
                                    fontSize = 12.sp, color = muted,
                                )
                            }
                            Text("遗忘", fontSize = 13.sp, color = colors.primary)
                        }
                    }
                    val apps = data.byApp.filter { it.trials > 0 }.sortedByDescending { it.trials }
                    if (apps.isNotEmpty()) {
                        Text("各场景命中情况", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    }
                    apps.take(8).forEach { scope ->
                        val app = if (scope.appId == "*") "共享习惯" else
                            LearningLabels.appLabel(scope.appId, labels)
                        Row(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                "$app · ${LearningLabels.inputRoleName(scope.role)}",
                                fontSize = 13.sp, color = muted, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                            )
                            Text("${scope.hits} / ${scope.trials} · 首选 +${scope.improved} −${scope.worsened}", fontSize = 13.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun HabitSettings(
    data: HabitDashboard,
    living: LivingDashboard,
    callbacks: LearningDashboardCallbacks,
    clear: () -> Unit,
) {
    Column {
        SmallTitle(text = "个人预测")
        Card(modifier = Modifier.fillMaxWidth()) {
            SwitchPreference(
                checked = data.enabled,
                onCheckedChange = { callbacks.onHabitOption("enabled", it) },
                title = "学习表达习惯",
                summary = "按常用表达推荐词语和短语，关闭后保留记录",
            )
            if (data.enabled) {
                SwitchPreference(
                    checked = data.livingModel,
                    onCheckedChange = { callbacks.onHabitOption("livingModel", it) },
                    title = "活体神经预测（Living v2）",
                    summary = "端侧 5.8 MiB 神经编码与本地在线自适应，越用越贴合你的接话方式与新梗，支持撤销、遗忘和隐私隔离。" +
                        if (data.livingModel) {
                            when {
                                living.ready -> " 已就绪 · 已记录 ${living.episodes} 条个人情景 / ${living.updates} 次自适应（约 ${(living.bytes + 1023) / 1024} KiB）。"
                                living.loading -> " 正在后台加载模型…"
                                else -> " 等待首次输入后就绪。"
                            }
                        } else "",
                )
                SwitchPreference(
                    checked = data.scenes,
                    onCheckedChange = { callbacks.onHabitOption("scenes", it) },
                    title = "根据当前场景调整候选",
                    summary = "从刚输入的词判断话题，优先显示你在类似场景常用的表达。搜索框除外，关闭后保留记录。",
                )
                SwitchPreference(
                    checked = data.shortcuts,
                    onCheckedChange = { callbacks.onHabitOption("shortcuts", it) },
                    title = "简拼与混拼",
                    summary = "结合前文匹配简拼，支持与全拼混用",
                )
                SwitchPreference(
                    checked = data.phrases,
                    onCheckedChange = { callbacks.onHabitOption("phrases", it) },
                    title = "连续短语补全",
                    summary = "根据前文补全常用短语，搜索框除外",
                )
                if (data.phrases) {
                    SwitchPreference(
                        checked = data.trigrams,
                        onCheckedChange = { callbacks.onHabitOption("trigrams", it) },
                        title = "结合前两个词联想",
                        summary = "学习不同前文下常用的下一个词。关闭后保留已确认的记录。",
                    )
                    if (data.trigrams) {
                        SwitchPreference(
                            checked = data.variableOrder,
                            onCheckedChange = { callbacks.onHabitOption("variableOrder", it) },
                            title = "自适应变阶联想（实验）",
                            summary = "根据最近 1 到 5 个上屏词调整下一词排序，在本机保存重复出现的词组。关闭后保留记录。" +
                                if (data.variableOrder) " 当前模型约占 ${(data.orderBytes + 1023) / 1024} KiB。" else "",
                        )
                    }
                }
            }
            ArrowPreference(title = "清空个人预测记录", onClick = clear)
        }
    }
}
