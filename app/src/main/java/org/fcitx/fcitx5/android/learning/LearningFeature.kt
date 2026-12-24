/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.learning

import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import kotlinx.coroutines.CoroutineScope
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.CandidateWord
import org.fcitx.fcitx5.android.core.CapabilityFlags
import org.fcitx.fcitx5.android.core.FcitxEvent
import org.fcitx.fcitx5.android.core.RawConfig
import org.fcitx.fcitx5.android.daemon.FcitxConnection
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.candidates.rerank.RerankFusionEngine
import org.fcitx.fcitx5.android.input.cursor.CursorRange
import org.fcitx.fcitx5.android.input.status.StatusAreaEntry
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.fcitx.fcitx5.android.ui.main.learning.LearningDashboardActivity
import org.fcitx.fcitx5.android.ui.main.learning.LearningDashboardPresenter
import org.fcitx.fcitx5.android.ui.main.learning.createLearningDashboardView
import java.io.File

/**
 * Full [LearningBridge] compiled into the `learning` edition.
 */
object LearningFeature : LearningBridge {
    override val isEnabled: Boolean = true

    override fun onFcitxStarted(host: LearningFcitxHost) = LearningRuntime.onFcitxStarted(host)
    override fun onFcitxStopped() = LearningRuntime.onFcitxStopped()
    override fun onFcitxReady() = LearningRuntime.onFcitxReady()
    override fun onReloadConfig() = LearningRuntime.onReloadConfig()
    override fun onAddonConfigChanged(addon: String, config: RawConfig) =
        LearningRuntime.onAddonConfigChanged(addon, config)
    override fun onImConfigChanged(key: String, config: RawConfig) =
        LearningRuntime.onImConfigChanged(key, config)
    override fun onFocusChanged(focus: Boolean) = LearningRuntime.onFocusChanged(focus)
    override fun onActivateInputContext(pkgName: String) = LearningRuntime.onActivateInputContext(pkgName)
    override fun onCapabilityFlagsChanged(flags: CapabilityFlags) = LearningRuntime.onCapabilityFlagsChanged(flags)
    override fun onFcitxEvent(event: FcitxEvent<*>) = LearningRuntime.onFcitxEvent(event)

    override fun onServiceCreated(service: FcitxInputMethodService) =
        LearningServiceController.onServiceCreated(service)
    override fun onServiceDestroyed(service: FcitxInputMethodService) =
        LearningServiceController.onServiceDestroyed(service)
    override fun onBindApp(service: FcitxInputMethodService, pkgName: String) =
        LearningServiceController.onBindApp(pkgName)
    override fun onStartInput(
        service: FcitxInputMethodService,
        info: EditorInfo,
        flags: CapabilityFlags,
        restarting: Boolean,
        uid: Int,
        pkgChanged: Boolean,
    ) = LearningServiceController.onStartInput(service, info, flags, pkgChanged)
    override fun onStartInputView(
        service: FcitxInputMethodService,
        info: EditorInfo,
        flags: CapabilityFlags,
        restarting: Boolean,
        uid: Int,
        pkgChanged: Boolean,
    ) = LearningServiceController.onStartInputView(service, info, flags, pkgChanged)
    override fun onUpdateSelection(
        service: FcitxInputMethodService,
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
    ) = LearningServiceController.onUpdateSelection(service, oldSelStart, oldSelEnd, newSelStart, newSelEnd)
    override fun onConfigurationChanged(service: FcitxInputMethodService) =
        LearningServiceController.onConfigurationChanged(service)
    override fun onWindowHidden(service: FcitxInputMethodService) =
        LearningServiceController.onWindowHidden(service)
    override fun onFinishInput(service: FcitxInputMethodService) =
        LearningServiceController.onFinishInput(service)
    override fun onCursorUpdate(service: FcitxInputMethodService, newSelStart: Int, newSelEnd: Int) =
        LearningServiceController.onCursorUpdate(service, newSelStart, newSelEnd)

    override fun wrapQueuedJob(isComposeChar: Boolean): () -> Unit {
        val token = RerankFusionEngine.enqueueQueuedJob(isComposeChar = isComposeChar)
        return { RerankFusionEngine.releaseQueuedJob(token) }
    }

    override fun onKeyDownIntercept(
        service: FcitxInputMethodService,
        keyCode: Int,
        event: KeyEvent?,
        isComposing: Boolean,
    ) = LearningServiceController.onKeyDownIntercept(service, keyCode, isComposing)
    override fun onDeleteSurrounding(before: Int, after: Int) =
        LearningServiceController.onDeleteSurrounding(before)
    override fun onBackspaceKey(service: FcitxInputMethodService, lastSelection: CursorRange, isComposing: Boolean) =
        LearningServiceController.onBackspaceKey(service, lastSelection, isComposing)
    override fun onDeleteSelection(service: FcitxInputMethodService, lastSelection: CursorRange, isComposing: Boolean) =
        LearningServiceController.onDeleteSelection(service, lastSelection, isComposing)
    override fun onReturnKey(service: FcitxInputMethodService) = LearningServiceController.onReturnKey(service)
    override fun onBeforeCommitText(
        service: FcitxInputMethodService,
        start: Int,
        text: String,
        observeReplacement: Boolean,
        typedCharacter: Boolean,
    ): Any? = LearningServiceController.onBeforeCommitText(start, text, observeReplacement, typedCharacter)
    override fun onAfterCommitText(
        service: FcitxInputMethodService,
        token: Any?,
        start: Int,
        text: String,
        cursor: Int,
        committed: Boolean,
        observeReplacement: Boolean,
        recordInConversation: Boolean,
        pulseTwin: Boolean,
    ) = LearningServiceController.onAfterCommitText(
        service, token, start, text, cursor, committed, observeReplacement, recordInConversation, pulseTwin
    )
    override fun onExternalUndo(service: FcitxInputMethodService) = LearningServiceController.onExternalUndo(service)

    override fun createIdleBarHandle(
        context: Context,
        theme: Theme,
        service: FcitxInputMethodService,
        onStateChanged: () -> Unit,
    ): LearningIdleBarHandle = LearningServiceController.createIdleBarHandle(context, theme, service, onStateChanged)

    override fun getMovedCandidateIndices(candidates: Array<CandidateWord>): Set<Int> {
        if (!LearningPrefs.get().rerankIndicator.getValue() || candidates.isEmpty()) return emptySet()
        return RerankFusionEngine.getMovedIndices(Array(candidates.size) { candidates[it].text })
    }

    override fun appendStatusAreaEntries(
        service: FcitxInputMethodService,
        context: Context,
        entries: MutableList<StatusAreaEntry.Android>,
    ) = LearningServiceController.appendStatusAreaEntries(service, context, entries)

    override fun handleStatusAreaClick(
        service: FcitxInputMethodService,
        context: Context,
        anchor: View,
        windowManager: InputWindowManager,
    ) = LearningServiceController.showPeerMenu(service, context, anchor, windowManager)

    override fun prepareV5CompatHistory(externalDir: File, cacheDir: File): Pair<File, File>? {
        val userHistoryFile = File(externalDir, "data/pinyin/user.history")
        if (!userHistoryFile.exists()) return null
        val userHistoryTemp = File(cacheDir, "user_history_v4_temp")
        val converted = runCatching {
            LearningNative.exportV5CompatHistory(userHistoryFile.absolutePath, userHistoryTemp.absolutePath)
        }.getOrDefault(false)
        return if (converted && userHistoryTemp.exists()) userHistoryFile to userHistoryTemp else null
    }

    override fun shouldExportExternalFile(file: File, v5Compat: Boolean): Boolean =
        !v5Compat || (
            file.name != "user.personal" &&
                file.name != "user.living" &&
                file.name != "pinyin_personal.profile"
            )

    override fun cleanupAfterImport(importedExternalDir: File, externalDir: File) {
        if (!File(importedExternalDir, "data/pinyin/user.personal").exists()) {
            File(externalDir, "data/pinyin/user.personal").delete()
        }
        if (!File(importedExternalDir, "data/pinyin/user.living").exists()) {
            File(externalDir, "data/pinyin/user.living").delete()
        }
    }

    override fun dashboardEntry(context: Context): LearningDashboardEntry = LearningDashboardEntry(
        title = context.getString(R.string.learning_dashboard),
        summary = context.getString(R.string.learning_dashboard_summary),
        open = { openDashboard(it) },
    )

    override fun openDashboard(context: Context): Boolean {
        context.startActivity(Intent(context, LearningDashboardActivity::class.java))
        return true
    }

    override fun createDashboardPage(
        context: Context,
        fcitx: FcitxConnection,
        scope: CoroutineScope,
        onBack: () -> Unit,
    ): LearningDashboardPageHandle {
        val presenter = LearningDashboardPresenter(
            context = context,
            fcitx = fcitx,
            scope = scope,
            onBackAction = onBack,
        )
        presenter.syncSettingsState()
        val dashboardView = createLearningDashboardView(
            context = context,
            controller = presenter.controller,
            callbacks = presenter.callbacks,
        )
        return object : LearningDashboardPageHandle {
            override val view: View = dashboardView
            override fun onResume() {
                presenter.syncSettingsState()
                presenter.refreshData()
            }
        }
    }
}
