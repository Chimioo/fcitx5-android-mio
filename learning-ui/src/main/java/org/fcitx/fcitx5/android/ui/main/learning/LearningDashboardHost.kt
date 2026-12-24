/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.ui.main.learning

import android.content.Context
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

class LearningDashboardController {
    internal var dashboardData by mutableStateOf(LearningDashboardData())
    internal var conversationStats by mutableStateOf(ConversationStatsUi())
    internal var appLabels by mutableStateOf<Map<String, String>>(emptyMap())
    internal var liveTraces by mutableStateOf<List<RerankTraceUi>>(emptyList())
    internal var settingsState by mutableStateOf(LearningSettingsState())

    fun updateDashboard(data: LearningDashboardData) {
        dashboardData = data
    }

    fun updateConversationStats(stats: ConversationStatsUi) {
        conversationStats = stats
    }

    fun updateAppLabels(labels: Map<String, String>) {
        appLabels = labels
    }

    fun updateTraces(traces: List<RerankTraceUi>) {
        liveTraces = traces
    }

    fun updateSettings(settings: LearningSettingsState) {
        settingsState = settings
    }
}

fun attachLearningDashboard(
    activity: ComponentActivity,
    controller: LearningDashboardController,
    callbacks: LearningDashboardCallbacks,
) {
    activity.setContent {
        val themeController = remember {
            ThemeController(colorSchemeMode = ColorSchemeMode.System)
        }
        MiuixTheme(controller = themeController) {
            LearningDashboardHostContent(
                controller = controller,
                callbacks = callbacks,
            )
        }
    }
}

fun createLearningDashboardView(
    context: Context,
    controller: LearningDashboardController,
    callbacks: LearningDashboardCallbacks,
): View = ComposeView(context).apply {
    setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
    setContent {
        val themeController = remember {
            ThemeController(colorSchemeMode = ColorSchemeMode.System)
        }
        MiuixTheme(controller = themeController) {
            LearningDashboardHostContent(
                controller = controller,
                callbacks = callbacks,
            )
        }
    }
}

@Composable
fun LearningDashboardHostContent(
    controller: LearningDashboardController,
    callbacks: LearningDashboardCallbacks,
) {
    LearningDashboardScreen(
        data = controller.dashboardData,
        conversationStats = controller.conversationStats,
        appLabels = controller.appLabels,
        traces = controller.liveTraces,
        settings = controller.settingsState,
        callbacks = callbacks,
    )
}
