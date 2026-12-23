/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.TabRow
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.icon.extended.ChevronForward
import top.yukonga.miuix.kmp.icon.extended.Refresh
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import top.yukonga.miuix.kmp.window.WindowBottomSheet
import top.yukonga.miuix.kmp.window.WindowDialog
import kotlin.math.roundToInt

data class LearningSettingsState(
    val tapToRevertEnabled: Boolean = true,
    val indicatorEnabled: Boolean = true,
    val conversationContextEnabled: Boolean = true,
)

interface LearningDashboardCallbacks {
    fun onBack()
    fun onRefresh()
    fun onToggleTapToRevert(enabled: Boolean)
    fun onToggleIndicator(enabled: Boolean)
    fun onToggleConversationContext(enabled: Boolean)
    fun onToggleLearningSwitch(key: String, enabled: Boolean)
    fun onSetAppIsolated(appId: String, isolated: Boolean)
    fun onSetPredictionIsolated(appId: String, isolated: Boolean)
    fun onSetAppPeer(appId: String, enabled: Boolean)
    fun onMergeApp(sourceAppId: String, targetAppId: String)
    fun onClearApp(appId: String)
    fun onForgetWord(word: String, pinyin: String)
    fun onForgetContextPref(prevWord: String, pinyin: String, word: String)
    fun onHabitOption(option: String, enabled: Boolean)
    fun onForgetHabit(word: String)
    fun onClearHabits()
    fun onToggleTwin(enabled: Boolean)
    fun onToggleTwinChannel(channel: String, enabled: Boolean)
    fun onForgetPersona(personaId: Int)
    fun onRenamePersona(personaId: Int, label: String)
    fun onPinPersona(personaId: Int, pinned: Boolean)
    fun onForgetPhonology(ruleId: Int)
    fun onUnblockPhonology(ruleId: Int)
    fun onAcceptPhraseProposal(text: String, timeBandMask: Int)
    fun onDismissPhraseProposal(text: String)
    fun onResetTwin()
    fun onPromoteStaging(pinyin: String, word: String)
    fun onRemoveStaging(pinyin: String, word: String)
    fun onClearEphemeralCache()
    fun onClearConversationBuffer()
    fun onClearTraces()
    fun onResetSpatialModel()
    fun onClearAllLearning()
}

private enum class SettingsSheetKind {
    Cache,
    Reset,
}

@Composable
fun LearningDashboardScreen(
    data: LearningDashboardData,
    conversationStats: ConversationStatsUi,
    appLabels: Map<String, String>,
    traces: List<RerankTraceUi>,
    settings: LearningSettingsState,
    callbacks: LearningDashboardCallbacks,
) {
    val colors = MiuixTheme.colorScheme
    val scrollBehavior = MiuixScrollBehavior()
    val listState = rememberLazyListState()

    var selectedPage by rememberSaveable { mutableIntStateOf(0) }
    var inspectTrace by remember { mutableStateOf<RerankTraceUi?>(null) }
    var inspectAppId by remember { mutableStateOf<String?>(null) }
    var mergeSourceAppId by remember { mutableStateOf<String?>(null) }
    var activeSettingsSheet by remember { mutableStateOf<SettingsSheetKind?>(null) }
    var confirmDialogKind by remember { mutableStateOf<String?>(null) }
    var forgetHabit by remember { mutableStateOf<String?>(null) }
    var renamePersonaTarget by remember { mutableStateOf<UserTwinPersonaData?>(null) }
    var renamePersonaInput by remember { mutableStateOf("") }

    LaunchedEffect(selectedPage) {
        listState.scrollToItem(0)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = "个性化学习",
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    IconButton(
                        onClick = callbacks::onBack,
                        modifier = Modifier.padding(start = 12.dp),
                    ) {
                        Icon(
                            imageVector = MiuixIcons.Back,
                            contentDescription = "返回",
                            tint = colors.onBackground,
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = callbacks::onRefresh,
                        modifier = Modifier.padding(end = 12.dp),
                    ) {
                        Icon(
                            imageVector = MiuixIcons.Refresh,
                            contentDescription = "刷新",
                            tint = colors.onBackground,
                        )
                    }
                },
                bottomContent = {
                    TabRow(
                        tabs = listOf("概览", "设置"),
                        selectedTabIndex = selectedPage,
                        onTabSelected = { selectedPage = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                },
            )
        },
    ) { innerPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .scrollEndHaptic()
                .overScrollVertical()
                .nestedScroll(scrollBehavior.nestedScrollConnection)
                .padding(top = innerPadding.calculateTopPadding()),
            overscrollEffect = null,
            contentPadding = PaddingValues(
                start = 12.dp,
                end = 12.dp,
                top = 6.dp,
                bottom = innerPadding.calculateBottomPadding() + 28.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (selectedPage == 0) {
                // =============================================================
                // Page 1: 展示
                // =============================================================
                item(key = "overview_hero") {
                    OverviewHeroCard(
                        data = data,
                        conversationStats = conversationStats,
                    )
                }

                item(key = "habits") {
                    HabitOverview(data.habits, appLabels, { selectedPage = 1 }) {
                        forgetHabit = it
                        confirmDialogKind = "forget_habit"
                    }
                }

                item(key = "user_twin") {
                    UserTwinOverview(
                        data = data.userTwin,
                        labels = appLabels,
                        onOpenSettings = { selectedPage = 1 },
                        onForgetPersona = callbacks::onForgetPersona,
                        onRequestRenamePersona = { p ->
                            renamePersonaTarget = p
                            renamePersonaInput = p.customLabel
                        },
                        onPinPersona = callbacks::onPinPersona,
                        onForgetPhonology = callbacks::onForgetPhonology,
                        onUnblockPhonology = callbacks::onUnblockPhonology,
                        onAcceptPhraseProposal = callbacks::onAcceptPhraseProposal,
                        onDismissPhraseProposal = callbacks::onDismissPhraseProposal,
                    )
                }

                item(key = "recent_traces") {
                    RecentTracesSection(
                        traces = traces,
                        onClearTraces = callbacks::onClearTraces,
                        onInspectTrace = { inspectTrace = it },
                    )
                }

                item(key = "memory_and_apps") {
                    MemoryAndAppsSection(
                        data = data,
                        appLabels = appLabels,
                        onForgetWord = callbacks::onForgetWord,
                        onForgetContextPref = callbacks::onForgetContextPref,
                        onPromoteStaging = callbacks::onPromoteStaging,
                        onRemoveStaging = callbacks::onRemoveStaging,
                        onInspectApp = { inspectAppId = it.appId },
                    )
                }

                item(key = "touch_calibration") {
                    TouchCalibrationSection(
                        data = data,
                    )
                }
            } else {
                // =============================================================
                // Page 2: 设置
                // =============================================================
                item(key = "core_learning_switches") {
                    CoreLearningSwitchesSection(
                        switches = data.switches,
                        onToggle = callbacks::onToggleLearningSwitch,
                    )
                }

                item(key = "habit_settings") {
                    HabitSettings(data.habits, data.living, callbacks) { confirmDialogKind = "clear_habits" }
                }

                item(key = "user_twin_settings") {
                    UserTwinSettings(data.userTwin, callbacks) { confirmDialogKind = "reset_twin" }
                }

                item(key = "smart_learning_settings") {
                    SmartLearningSettingsSection(
                        settings = settings,
                        callbacks = callbacks,
                    )
                }

                item(key = "advanced_and_data_settings") {
                    AdvancedAndDataSettingsSection(
                        onOpenCache = { activeSettingsSheet = SettingsSheetKind.Cache },
                        onOpenReset = { activeSettingsSheet = SettingsSheetKind.Reset },
                    )
                }
            }
        }
    }

    // =========================================================================
    // Bottom Sheets & Dialogs
    // =========================================================================

    val traceForSheet = inspectTrace
    if (traceForSheet != null) {
        TraceBreakdownBottomSheet(
            entry = traceForSheet,
            onDismiss = { inspectTrace = null },
        )
    }

    val activeInspectApp = remember(inspectAppId, data.appProfiles) {
        inspectAppId?.let { id -> data.appProfiles.firstOrNull { it.appId == id } }
    }
    if (activeInspectApp != null) {
        val hasMergeTargets = remember(data.appProfiles, activeInspectApp.appId) {
            data.appProfiles.any { it.commits > 0 && it.appId != activeInspectApp.appId && it.mergedTarget.isEmpty() }
        }
        AppDetailBottomSheet(
            profile = activeInspectApp,
            appLabels = appLabels,
            hasMergeTargets = hasMergeTargets,
            onDismiss = { inspectAppId = null },
            onSetAppIsolated = { iso -> callbacks.onSetAppIsolated(activeInspectApp.appId, iso) },
            onSetPredictionIsolated = { callbacks.onSetPredictionIsolated(activeInspectApp.appId, it) },
            onSetAppPeer = { callbacks.onSetAppPeer(activeInspectApp.appId, it) },
            onRequestMerge = {
                val src = activeInspectApp.appId
                inspectAppId = null
                mergeSourceAppId = src
            },
            onUnmerge = {
                callbacks.onMergeApp(activeInspectApp.appId, "")
                inspectAppId = null
            },
            onClearApp = {
                callbacks.onClearApp(activeInspectApp.appId)
                inspectAppId = null
            },
        )
    }

    when (activeSettingsSheet) {
        SettingsSheetKind.Cache -> {
            CacheCleanupSheet(
                onDismiss = { activeSettingsSheet = null },
                onClearEphemeral = {
                    activeSettingsSheet = null
                    callbacks.onClearEphemeralCache()
                },
                onClearConversation = {
                    activeSettingsSheet = null
                    callbacks.onClearConversationBuffer()
                },
            )
        }

        SettingsSheetKind.Reset -> {
            ResetDataSheet(
                onDismiss = { activeSettingsSheet = null },
                onRequestResetSpatial = {
                    activeSettingsSheet = null
                    confirmDialogKind = "reset_spatial"
                },
                onRequestClearAll = {
                    activeSettingsSheet = null
                    confirmDialogKind = "clear_all"
                },
            )
        }

        null -> Unit
    }

    // Danger reset confirmation dialog
    WindowDialog(
        show = confirmDialogKind != null,
        title = when (confirmDialogKind) {
            "forget_habit" -> "遗忘「${forgetHabit.orEmpty()}」？"
            "clear_habits" -> "清空个人预测记录？"
            "reset_twin" -> "清空输入习惯分析记录？"
            "clear_all" -> "清空全部学习数据？"
            else -> "重置触控校准？"
        },
        summary = when (confirmDialogKind) {
            "forget_habit" -> "删除包含该词的简拼、补全和活体预测记录，保留词典中的词条。"
            "clear_habits" -> "删除简拼、短语补全、活体神经预测（Living v2）在线记忆与预测统计记录，保留用户词典和触控校准数据。"
            "reset_twin" -> "删除输入场景、话题关联、拼音纠错、常用句式和握姿适配记录，保留用户词典。"
            "clear_all" -> "将删除用户词典中的词条、个人词频、各应用学习记录、活体预测记忆、常用语智能排序记录和触控校准数据。此操作无法撤销。"
            else -> "清除横屏和竖屏的按键校准数据，保留个人词频。"
        },
        onDismissRequest = { confirmDialogKind = null },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TextButton(
                text = "取消",
                onClick = { confirmDialogKind = null },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.textButtonColors(),
            )
            TextButton(
                text = when (confirmDialogKind) {
                    "forget_habit" -> "遗忘"
                    "reset_spatial" -> "重置"
                    else -> "清空"
                },
                onClick = {
                    val kind = confirmDialogKind
                    confirmDialogKind = null
                    when (kind) {
                        "forget_habit" -> forgetHabit?.let(callbacks::onForgetHabit)
                        "clear_habits" -> callbacks.onClearHabits()
                        "reset_twin" -> callbacks.onResetTwin()
                        "clear_all" -> callbacks.onClearAllLearning()
                        "reset_spatial" -> callbacks.onResetSpatialModel()
                    }
                },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
        }
    }

    // Merge app dialog
    val mergeSrc = mergeSourceAppId
    val mergeTargets = remember(mergeSrc, data.appProfiles) {
        if (mergeSrc == null) emptyList()
        else data.appProfiles.filter { it.commits > 0 && it.appId != mergeSrc && it.mergedTarget.isEmpty() }
    }
    WindowDialog(
        show = mergeSrc != null,
        title = "合并应用学习记录",
        summary = if (mergeSrc != null) {
            "请选择要与「${LearningLabels.appLabel(mergeSrc, appLabels)}」合并的应用。合并后，两者共享学习记录。"
        } else "",
        onDismissRequest = { mergeSourceAppId = null },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (mergeTargets.isEmpty()) {
                Text(
                    text = "暂无可合并的应用。",
                    fontSize = 13.sp,
                    color = colors.onSurfaceVariantSummary,
                )
            } else {
                mergeTargets.take(8).forEach { target ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.secondaryContainer)
                            .clickable {
                                if (mergeSrc != null) {
                                    callbacks.onMergeApp(mergeSrc, target.appId)
                                }
                                mergeSourceAppId = null
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = LearningLabels.appLabel(target.appId, appLabels),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${target.commits} 次上屏",
                                fontSize = 11.5.sp,
                                color = colors.onSurfaceVariantSummary,
                            )
                        }
                        Text(
                            text = "合并",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.primary,
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            TextButton(
                text = "取消",
                onClick = { mergeSourceAppId = null },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.textButtonColors(),
            )
        }
    }

    // Rename Persona dialog
    val renameTarget = renamePersonaTarget
    WindowDialog(
        show = renameTarget != null,
        title = if (renameTarget != null) "重命名场景 ${renameTarget.id}" else "重命名场景",
        summary = "留空将恢复自动生成的风格名称（最长 24 字符）。",
        onDismissRequest = { renamePersonaTarget = null },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.secondaryContainer)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                BasicTextField(
                    value = renamePersonaInput,
                    onValueChange = { if (it.length <= 24) renamePersonaInput = it },
                    singleLine = true,
                    textStyle = TextStyle(color = colors.onSurface, fontSize = 14.sp),
                    cursorBrush = SolidColor(colors.primary),
                    modifier = Modifier.fillMaxWidth(),
                    decorationBox = { inner ->
                        if (renamePersonaInput.isEmpty()) {
                            Text(
                                text = renameTarget?.style ?: "例如：工作沟通 / 代码开发",
                                fontSize = 14.sp,
                                color = colors.onSurfaceVariantSummary,
                            )
                        }
                        inner()
                    },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TextButton(
                    text = "取消",
                    onClick = { renamePersonaTarget = null },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColors(),
                )
                TextButton(
                    text = "保存",
                    onClick = {
                        renameTarget?.let { p ->
                            callbacks.onRenamePersona(p.id, renamePersonaInput.trim())
                        }
                        renamePersonaTarget = null
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
    }
}

// =============================================================================
// Page 1: 展示 — Components (No Inter-Item Dividers, No Decorative Badges)
// =============================================================================

@Composable
private fun OverviewHeroCard(
    data: LearningDashboardData,
    conversationStats: ConversationStatsUi,
) {
    val colors = MiuixTheme.colorScheme
    val stats = data.stats
    val hitText = if (stats.totalCommits > 0L) {
        "${"%.1f".format(stats.top1HitRate.coerceIn(0f, 1f) * 100f)}%"
    } else {
        "--"
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        insideMargin = PaddingValues(18.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = "首选命中率",
                        fontSize = 12.sp,
                        color = colors.onSurfaceVariantSummary,
                    )
                    Text(
                        text = hitText,
                        fontSize = 32.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                    )
                }
                Text(
                    text = if (data.habits.enabled) "个人预测已开启" else "个人预测已暂停",
                    fontSize = 12.sp,
                    color = colors.onSurfaceVariantSummary,
                )
            }

            val activePostureName = LearningLabels.postureNames.getOrElse(data.activePosture) { "竖屏" }
            Row(modifier = Modifier.fillMaxWidth()) {
                OverviewMetricColumn(
                    value = stats.totalCommits.toString(),
                    label = "累计上屏次数",
                    modifier = Modifier.weight(1f),
                )
                OverviewMetricColumn(
                    value = stats.candidatePrefCount.toString(),
                    label = "选词偏好记录",
                    modifier = Modifier.weight(1f),
                )
                OverviewMetricColumn(
                    value = "${stats.learnedSpatialKeys}/26",
                    label = "${activePostureName}校准按键",
                    modifier = Modifier.weight(1f),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "新词入库 ${stats.stagingPromoted}",
                    fontSize = 11.5.sp,
                    color = colors.onSurfaceVariantSummary,
                )
                Text(
                    text = "退格纠错 ${stats.backtrackCount}",
                    fontSize = 11.5.sp,
                    color = colors.onSurfaceVariantSummary,
                )
                Text(
                    text = "撤销 ${stats.postCommitUndos}",
                    fontSize = 11.5.sp,
                    color = colors.onSurfaceVariantSummary,
                )
                Text(
                    text = "对话缓存 ${conversationStats.utteranceCount} 句",
                    fontSize = 11.5.sp,
                    color = colors.onSurfaceVariantSummary,
                )
            }

            val sl = data.stageLoss
            if (sl.total() > 0L) {
                val parts = buildList {
                    if (sl.rerank > 0L) add("重排 ${sl.rerank}")
                    if (sl.lattice > 0L) add("网格 ${sl.lattice}")
                    if (sl.undo > 0L) add("撤销 ${sl.undo}")
                    if (sl.graph > 0L) add("切分 ${sl.graph}")
                    if (sl.trie > 0L) add("词典 ${sl.trie}")
                }
                if (parts.isNotEmpty()) {
                    Text(
                        text = "阶段损耗归因：${parts.joinToString(" · ")}",
                        fontSize = 11.5.sp,
                        color = colors.onSurfaceVariantSummary,
                    )
                }
            }
        }
    }
}

@Composable
internal fun OverviewMetricColumn(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = value,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.onSurface,
        )
        Text(
            text = label,
            fontSize = 11.5.sp,
            color = colors.onSurfaceVariantSummary,
        )
    }
}

@Composable
private fun RecentTracesSection(
    traces: List<RerankTraceUi>,
    onClearTraces: () -> Unit,
    onInspectTrace: (RerankTraceUi) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SmallTitle(text = "近期候选排序调整")
            if (traces.isNotEmpty()) {
                Text(
                    text = "清空",
                    fontSize = 12.sp,
                    color = colors.onSurfaceVariantSummary,
                    modifier = Modifier
                        .padding(end = 12.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onClearTraces)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
        Card(
            modifier = Modifier.fillMaxWidth(),
            insideMargin = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        ) {
            if (traces.isEmpty()) {
                Text(
                    text = "暂无候选排序调整记录",
                    fontSize = 12.5.sp,
                    color = colors.onSurfaceVariantSummary,
                    modifier = Modifier.padding(vertical = 6.dp),
                )
            } else {
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        traces.take(5).forEach { trace ->
                            val top = trace.candidates.firstOrNull()
                            val promoted = trace.changedTop || (top != null && top.finalRank < top.origRank)
                            val badgeText = when {
                                top != null && trace.changedTop -> "#${top.origRank + 1} → #1"
                                top != null && top.finalRank < top.origRank -> "#${top.origRank + 1} → #${top.finalRank + 1}"
                                trace.changed -> "次选重排"
                                else -> "首选未变"
                            }
                            val appName = trace.activeAppLabel.ifEmpty { trace.activeApp.ifEmpty { "全局" } }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { onInspectTrace(trace) }
                                    .padding(vertical = 2.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = top?.text ?: "—",
                                            fontSize = 14.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = colors.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = badgeText,
                                            fontSize = 11.5.sp,
                                            color = if (promoted) colors.primary else colors.onSurfaceVariantSummary,
                                        )
                                    }
                                    Text(
                                        text = if (trace.contextTail.isNotEmpty()) "「${trace.contextTail}」" else "句首输入",
                                        fontSize = 12.sp,
                                        color = colors.onSurfaceVariantSummary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = appName,
                                        fontSize = 12.sp,
                                        color = colors.onSurfaceVariantSummary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Icon(
                                        imageVector = MiuixIcons.ChevronForward,
                                        contentDescription = null,
                                        tint = colors.onSurfaceVariantSummary.copy(alpha = 0.6f),
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                            }
                        }
                    }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MemoryAndAppsSection(
    data: LearningDashboardData,
    appLabels: Map<String, String>,
    onForgetWord: (word: String, pinyin: String) -> Unit,
    onForgetContextPref: (prevWord: String, pinyin: String, word: String) -> Unit,
    onPromoteStaging: (pinyin: String, word: String) -> Unit,
    onRemoveStaging: (pinyin: String, word: String) -> Unit,
    onInspectApp: (AppProfileData) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var selectedWordKey by remember { mutableStateOf<String?>(null) }
    var selectedCtxKey by remember { mutableStateOf<String?>(null) }

    val activeApps = remember(data.appProfiles) {
        data.appProfiles
            .filter { it.commits > 0L || it.peer || it.mergedTarget.isNotEmpty() }
            .sortedByDescending { it.commits }
    }

    Column {
        SmallTitle(text = "词库与场景")
        Card(
            modifier = Modifier.fillMaxWidth(),
            insideMargin = PaddingValues(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                TabRowWithContour(
                    tabs = listOf(
                        "高频词 ${data.topWords.size}",
                        "待确认 ${data.stagingPhrases.size}",
                        "应用 ${activeApps.size}",
                    ),
                    selectedTabIndex = selectedTab,
                    onTabSelected = { selectedTab = it },
                    modifier = Modifier.fillMaxWidth(),
                )

                when (selectedTab) {
                    0 -> {
                        if (data.topWords.isEmpty()) {
                            Text(
                                text = "暂无高频词",
                                fontSize = 12.5.sp,
                                color = colors.onSurfaceVariantSummary,
                                modifier = Modifier.padding(vertical = 8.dp, horizontal = 2.dp),
                            )
                        } else {
                            val words = remember(data.topWords) { data.topWords.take(24) }
                            val selectedItem = words.firstOrNull { "${it.pinyin}|${it.word}" == selectedWordKey }
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                words.forEach { item ->
                                    val key = "${item.pinyin}|${item.word}"
                                    val isSel = key == selectedWordKey
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(if (isSel) colors.primary else colors.secondaryContainer)
                                            .clickable { selectedWordKey = if (isSel) null else key }
                                            .padding(horizontal = 12.dp, vertical = 7.dp),
                                    ) {
                                        Text(
                                            text = item.word,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = if (isSel) colors.onPrimary else colors.onSurface,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                            if (selectedItem != null) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(colors.secondaryContainer)
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "${selectedItem.word} · ${selectedItem.pinyin} · 权重 ${"%.1f".format(selectedItem.score)}",
                                        fontSize = 12.sp,
                                        color = colors.onSurfaceVariantSummary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(
                                        text = "遗忘",
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = colors.error,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable {
                                                onForgetWord(selectedItem.word, selectedItem.pinyin)
                                                selectedWordKey = null
                                            }
                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }
                        if (data.contextPrefs.isNotEmpty()) {
                            val ctxItems = remember(data.contextPrefs) { data.contextPrefs.take(12) }
                            val selectedCtx = ctxItems.firstOrNull { "${it.prevWord}|${it.pinyin}|${it.word}" == selectedCtxKey }
                            Text(
                                text = "上下文消歧记忆（${data.stats.contextPrefCount.coerceAtLeast(data.contextPrefs.size)} 条）",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = colors.onSurfaceVariantSummary,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                ctxItems.forEach { cp ->
                                    val cKey = "${cp.prevWord}|${cp.pinyin}|${cp.word}"
                                    val isSel = cKey == selectedCtxKey
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (isSel) colors.primary else colors.secondaryContainer)
                                            .clickable { selectedCtxKey = if (isSel) null else cKey }
                                            .padding(horizontal = 9.dp, vertical = 5.dp),
                                    ) {
                                        Text(
                                            text = "${cp.prevWord} → ${cp.word}",
                                            fontSize = 12.sp,
                                            color = if (isSel) colors.onPrimary else colors.onSurface,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                            if (selectedCtx != null) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(colors.secondaryContainer)
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "「${selectedCtx.prevWord}」+ ${selectedCtx.pinyin} → ${selectedCtx.word} · 权重 ${"%.1f".format(selectedCtx.score)}",
                                        fontSize = 12.sp,
                                        color = colors.onSurfaceVariantSummary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(
                                        text = "遗忘此条",
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = colors.error,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable {
                                                onForgetContextPref(
                                                    selectedCtx.prevWord,
                                                    selectedCtx.pinyin,
                                                    selectedCtx.word,
                                                )
                                                selectedCtxKey = null
                                            }
                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }
                        if (data.ephemeralEntities.isNotEmpty()) {
                            Text(
                                text = "临时上下文词语（${data.stats.ephemeralEntityCount.coerceAtLeast(data.ephemeralEntities.size)} 个）",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = colors.onSurfaceVariantSummary,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                data.ephemeralEntities.take(10).forEach { ep ->
                                    val ttlText = if (ep.remainSec >= 60L) "${ep.remainSec / 60}m" else "${ep.remainSec}s"
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(colors.secondaryContainer)
                                            .padding(horizontal = 9.dp, vertical = 5.dp),
                                    ) {
                                        Text(
                                            text = "${ep.word} · $ttlText",
                                            fontSize = 12.sp,
                                            color = colors.onSurface,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    1 -> {
                        if (data.stagingPhrases.isEmpty()) {
                            Text(
                                text = "暂无待确认的新词。确认两次后，新词将自动加入用户词典。",
                                fontSize = 12.5.sp,
                                color = colors.onSurfaceVariantSummary,
                                modifier = Modifier.padding(vertical = 8.dp, horizontal = 2.dp),
                            )
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                data.stagingPhrases.take(16).forEach { item ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            Text(
                                                text = item.word,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = colors.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = "${item.pinyin} · 确认 ${item.confirmCount}/2",
                                                fontSize = 11.5.sp,
                                                color = colors.onSurfaceVariantSummary,
                                            )
                                        }
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = "加入词典",
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = colors.primary,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .clickable { onPromoteStaging(item.pinyin, item.word) }
                                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                                            )
                                            Text(
                                                text = "移除",
                                                fontSize = 12.5.sp,
                                                color = colors.onSurfaceVariantSummary,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .clickable { onRemoveStaging(item.pinyin, item.word) }
                                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    else -> {
                        if (activeApps.isEmpty()) {
                            Text(
                                text = "暂无应用学习记录",
                                fontSize = 12.5.sp,
                                color = colors.onSurfaceVariantSummary,
                                modifier = Modifier.padding(vertical = 8.dp, horizontal = 2.dp),
                            )
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                activeApps.forEach { app ->
                                    val appName = LearningLabels.appLabel(app.appId, appLabels)
                                    val modeText = when {
                                        app.mergedTarget.isNotEmpty() -> "已合并至 ${LearningLabels.appLabel(app.mergedTarget, appLabels)}"
                                        app.isolated && !app.predictionIsolated -> "独立词频 · 共享预测"
                                        app.isolated && app.peer -> "独立学习 · 跨应用参考"
                                        app.isolated -> "独立学习"
                                        else -> "共享学习"
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable { onInspectApp(app) }
                                            .padding(vertical = 2.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            Text(
                                                text = appName,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = colors.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = "${app.commits} 次 · $modeText",
                                                fontSize = 11.5.sp,
                                                color = colors.onSurfaceVariantSummary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Icon(
                                            imageVector = MiuixIcons.ChevronForward,
                                            contentDescription = null,
                                            tint = colors.onSurfaceVariantSummary.copy(alpha = 0.6f),
                                            modifier = Modifier.size(14.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TouchCalibrationSection(
    data: LearningDashboardData,
) {
    val colors = MiuixTheme.colorScheme
    var postureIdx by remember(data.activePosture) {
        mutableIntStateOf(data.activePosture.coerceIn(0, LearningLabels.postureNames.lastIndex))
    }
    var selectedKey by remember { mutableStateOf<Char?>(null) }
    val postureData = data.spatialPostures.getOrNull(postureIdx)
    val postureLabel = LearningLabels.postureNames.getOrElse(postureIdx) { LearningLabels.postureNames.first() }

    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SmallTitle(text = "触控校准")
            Text(
                text = "$postureLabel ▾",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = colors.primary,
                modifier = Modifier
                    .padding(end = 12.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable {
                        postureIdx = (postureIdx + 1) % LearningLabels.postureNames.size
                        selectedKey = null
                    }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
        Card(
            modifier = Modifier.fillMaxWidth(),
            insideMargin = PaddingValues(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                QwertySpatialHeatmap(
                    postureData = postureData,
                    selectedKey = selectedKey,
                    onSelectKey = { ch -> selectedKey = if (selectedKey == ch) null else ch },
                )
                val activeKey = selectedKey
                val keyDetail = activeKey?.let { ch ->
                    postureData?.keys?.firstOrNull { it.ch.equals(ch.toString(), ignoreCase = true) }
                }
                Text(
                    text = if (activeKey != null) {
                        diagnoseSpatialKeySummary(activeKey, keyDetail)
                    } else {
                        "握姿：${data.userTwin.inferredGripLabel} · 节奏 ${data.userTwin.intraDtMean.roundToInt()}ms · 点按按键查看偏移"
                    },
                    fontSize = 12.sp,
                    color = colors.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (data.keyOps.isNotEmpty()) {
                    Text(
                        text = "高频错键修正（${data.stats.keyOpCount.coerceAtLeast(data.keyOps.size)} 条）",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.onSurfaceVariantSummary,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        data.keyOps.take(10).forEach { op ->
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(colors.secondaryContainer)
                                    .padding(horizontal = 9.dp, vertical = 5.dp),
                            ) {
                                Text(
                                    text = "${op.displayLabel()} · ${"%+.2f".format(op.score)}",
                                    fontSize = 11.5.sp,
                                    color = if (op.score >= 0f) colors.onSurface else colors.onSurfaceVariantSummary,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// =============================================================================
// Page 2: 设置 — Components (Pure MIUIX Preferences, Zero Inter-Item Dividers)
// =============================================================================

@Composable
private fun CoreLearningSwitchesSection(
    switches: LearningSwitchesData,
    onToggle: (String, Boolean) -> Unit,
) {
    Column {
        SmallTitle(text = "核心学习开关")
        Card(modifier = Modifier.fillMaxWidth()) {
            SwitchPreference(
                checked = switches.learning,
                onCheckedChange = { onToggle("learning", it) },
                title = "启用个性化学习",
                summary = "总开关，关闭后暂停所有学习记录与上下文记忆",
            )
            if (switches.learning) {
                SwitchPreference(
                    checked = switches.candidate,
                    onCheckedChange = { onToggle("candidate", it) },
                    title = "个性化候选排序学习",
                    summary = "按个人词频、输入场景与话题优先推荐词语",
                )
                SwitchPreference(
                    checked = switches.correction,
                    onCheckedChange = { onToggle("correction", it) },
                    title = "个性化按键纠错学习",
                    summary = "学习触控位置偏差与高频错键偏好",
                )
                SwitchPreference(
                    checked = switches.backspace,
                    onCheckedChange = { onToggle("backspace", it) },
                    title = "退格纠错学习",
                    summary = "退格重打后记住你的真实拼音与目标词",
                )
            }
        }
    }
}

@Composable
private fun SmartLearningSettingsSection(
    settings: LearningSettingsState,
    callbacks: LearningDashboardCallbacks,
) {
    Column {
        SmallTitle(text = "输入设置")
        Card(modifier = Modifier.fillMaxWidth()) {
            SwitchPreference(
                checked = settings.tapToRevertEnabled,
                onCheckedChange = callbacks::onToggleTapToRevert,
                title = "退格恢复拼音",
                summary = "纠错结果或多字词上屏后，立即退格可恢复原拼音",
            )

            SwitchPreference(
                checked = settings.conversationContextEnabled,
                onCheckedChange = callbacks::onToggleConversationContext,
                title = "对话上下文",
                summary = "根据本应用的近期输入推荐词语。记录仅保存在内存中，敏感输入框停用此功能。",
            )

            SwitchPreference(
                checked = settings.indicatorEnabled,
                onCheckedChange = callbacks::onToggleIndicator,
                title = "标记优先推荐词",
                summary = "用圆点标记根据上下文优先推荐的词语",
            )
        }
    }
}

@Composable
private fun AdvancedAndDataSettingsSection(
    onOpenCache: () -> Unit,
    onOpenReset: () -> Unit,
) {
    val dangerTitleColors = BasicComponentDefaults.titleColor(
        color = MiuixTheme.colorScheme.error,
    )
    Column {
        SmallTitle(text = "缓存与数据")
        Card(modifier = Modifier.fillMaxWidth()) {
            ArrowPreference(
                title = "清理临时缓存",
                summary = "管理临时词语和对话缓存",
                onClick = onOpenCache,
            )
            ArrowPreference(
                title = "重置学习数据",
                titleColor = dangerTitleColors,
                summary = "重置触控校准或清空全部学习数据",
                onClick = onOpenReset,
            )
        }
    }
}

// =============================================================================
// Bottom Sheets (Clean, Divider-Free MIUIX Sheets)
// =============================================================================

@Composable
private fun TraceBreakdownBottomSheet(
    entry: RerankTraceUi,
    onDismiss: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val appBadge = entry.activeAppLabel.ifEmpty { entry.activeApp.ifEmpty { "全局" } }
    WindowBottomSheet(
        show = true,
        title = "得分明细",
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = "「${entry.contextTail.ifEmpty { "句首输入" }}」 · $appBadge · ${"%.2f".format(entry.elapsedMs)}ms",
                fontSize = 12.sp,
                color = colors.onSurfaceVariantSummary,
            )
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                entry.candidates.take(5).forEach { c ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(colors.secondaryContainer)
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "${c.finalRank + 1}. ${c.text}",
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.onSurface,
                                )
                                if (c.origRank != c.finalRank) {
                                    Text(
                                        text = "原 #${c.origRank + 1}",
                                        fontSize = 11.5.sp,
                                        color = colors.primary,
                                    )
                                }
                            }
                            Text(
                                text = "%.2f".format(c.finalScore),
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.onSurface,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("基础(含习惯) ${"%+.2f".format(c.baseTerm)}", fontSize = 11.5.sp, color = colors.onSurfaceVariantSummary)
                            Text("习惯 ${"%+.2f".format(c.personalTerm)}", fontSize = 11.5.sp, color = colors.onSurfaceVariantSummary)
                            if (c.copyTerm > 0.01f) {
                                Text("上下文 +${"%.2f".format(c.copyTerm)}", fontSize = 11.5.sp, color = colors.primary)
                            }
                        }
                    }
                }
            }
            TextButton(
                text = "完成",
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.textButtonColors(),
            )
        }
    }
}

@Composable
private fun AppDetailBottomSheet(
    profile: AppProfileData,
    appLabels: Map<String, String>,
    hasMergeTargets: Boolean,
    onDismiss: () -> Unit,
    onSetAppIsolated: (Boolean) -> Unit,
    onSetPredictionIsolated: (Boolean) -> Unit,
    onSetAppPeer: (Boolean) -> Unit,
    onRequestMerge: () -> Unit,
    onUnmerge: () -> Unit,
    onClearApp: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val label = LearningLabels.appLabel(profile.appId, appLabels)

    WindowBottomSheet(
        show = true,
        title = label,
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "${profile.appId} · ${profile.commits} 次上屏",
                fontSize = 12.sp,
                color = colors.onSurfaceVariantSummary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.secondaryContainer)
                    .clickable { onSetAppIsolated(!profile.isolated) }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "独立学习",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.onSurface,
                    )
                    Text(
                        text = "单独记录词频、选词偏好和退格纠错。手动开启时也会打开独立预测。关闭后保留独立记录，改用共享记录。",
                        fontSize = 11.5.sp,
                        color = colors.onSurfaceVariantSummary,
                    )
                }
                Switch(
                    checked = profile.isolated,
                    onCheckedChange = onSetAppIsolated,
                )
            }

            if (profile.isolated && profile.mergedTarget.isEmpty()) {
                SwitchPreference(
                    checked = profile.predictionIsolated,
                    onCheckedChange = onSetPredictionIsolated,
                    title = "独立预测",
                    summary = "默认按应用隔离联想和补全记录，保护不同场景隐私。关闭后将改用跨应用共享预测池，原有记录不会合并。指定的交流对象始终单独学习。",
                )
                SwitchPreference(
                    checked = profile.peer,
                    onCheckedChange = onSetAppPeer,
                    title = "跨应用参考（实验）",
                    summary = buildString {
                        append("根据共同常用词自动关联已开启的应用。聊天时，前文相同且简拼得分接近，才会调整本应用用过的词。")
                        if (profile.peer) {
                            append("\n")
                            if (profile.closestPeer.isEmpty()) {
                                append("暂未找到用词相近的应用")
                            } else {
                                append("用词最相近的应用是")
                                append(LearningLabels.appLabel(profile.closestPeer, appLabels))
                            }
                        }
                    },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (profile.mergedTarget.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(colors.secondaryContainer)
                            .clickable(onClick = onUnmerge)
                            .padding(vertical = 11.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "解除合并",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.onSurface,
                        )
                    }
                } else if (hasMergeTargets) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(colors.secondaryContainer)
                            .clickable(onClick = onRequestMerge)
                            .padding(vertical = 11.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "合并到其他应用",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.onSurface,
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(colors.errorContainer)
                        .clickable(onClick = onClearApp)
                        .padding(vertical = 11.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "清空此应用的独立记录",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.error,
                    )
                }
            }
        }
    }
}

@Composable
private fun CacheCleanupSheet(
    onDismiss: () -> Unit,
    onClearEphemeral: () -> Unit,
    onClearConversation: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    WindowBottomSheet(
        show = true,
        title = "清理临时缓存",
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 22.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(colors.secondaryContainer),
        ) {
            ArrowPreference(
                title = "清除临时词语",
                summary = "仅清除从剪贴板和上下文中提取的词语",
                onClick = onClearEphemeral,
            )
            ArrowPreference(
                title = "清除对话缓存",
                summary = "清除各应用缓存在内存中的近期输入",
                onClick = onClearConversation,
            )
        }
    }
}

@Composable
private fun ResetDataSheet(
    onDismiss: () -> Unit,
    onRequestResetSpatial: () -> Unit,
    onRequestClearAll: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val dangerTitleColors = BasicComponentDefaults.titleColor(color = colors.error)
    WindowBottomSheet(
        show = true,
        title = "重置学习数据",
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 22.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(colors.secondaryContainer),
        ) {
            ArrowPreference(
                title = "重置触控校准",
                titleColor = dangerTitleColors,
                summary = "清除横竖屏按键校准数据，保留词频记录",
                onClick = onRequestResetSpatial,
            )
            ArrowPreference(
                title = "清空全部学习数据",
                titleColor = dangerTitleColors,
                summary = "清空用户词典、个人词频、应用学习、活体预测、常用语排序和触控校准数据",
                onClick = onRequestClearAll,
            )
        }
    }
}
