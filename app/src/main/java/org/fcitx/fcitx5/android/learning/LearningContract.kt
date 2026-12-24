/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.learning

import android.content.Context
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import kotlinx.coroutines.CoroutineScope
import org.fcitx.fcitx5.android.core.CandidateWord
import org.fcitx.fcitx5.android.core.CapabilityFlags
import org.fcitx.fcitx5.android.core.FcitxEvent
import org.fcitx.fcitx5.android.core.RawConfig
import org.fcitx.fcitx5.android.daemon.FcitxConnection
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.cursor.CursorRange
import org.fcitx.fcitx5.android.input.status.StatusAreaEntry
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import java.io.File

/**
 * Host callbacks exposed by [org.fcitx.fcitx5.android.core.Fcitx] to the
 * optional learning implementation so `FcitxAPI` stays free of learning methods.
 */
interface LearningFcitxHost {
    val isReady: Boolean
    val activeImUniqueName: String
    fun launchWhenReady(block: suspend () -> Unit)
    suspend fun <T> withFcitxContext(block: () -> T): T
}

/**
 * Optional idle-bar overlay (e.g., Smart Openers strip) contributed by the learning edition.
 */
interface LearningIdleBarHandle {
    val view: View
    val hasContent: Boolean
    fun clear()
    fun refresh(info: EditorInfo?, isSensitive: Boolean, isPassword: Boolean)
    fun onDetached()
}

/**
 * Entry metadata for launching the optional learning dashboard from Settings / Main UI.
 */
data class LearningDashboardEntry(
    val title: String,
    val summary: String,
    val open: (Context) -> Unit,
)

/**
 * Embedded dashboard page hosted inside Settings NavDisplay for matching navigation transitions.
 */
interface LearningDashboardPageHandle {
    val view: View
    fun onResume()
    fun onDispose() {}
}

/**
 * Stable boundary implemented separately in `src/standard` (no-op) and `src/learning` (full).
 * Host files in `src/main` only call methods on `LearningFeature`.
 */
interface LearningBridge {
    val isEnabled: Boolean

    // --- Fcitx core lifecycle & events ---
    fun onFcitxStarted(host: LearningFcitxHost)
    fun onFcitxStopped()
    fun onFcitxReady()
    fun onReloadConfig()
    fun onAddonConfigChanged(addon: String, config: RawConfig)
    fun onImConfigChanged(key: String, config: RawConfig)
    fun onFocusChanged(focus: Boolean)
    fun onActivateInputContext(pkgName: String)
    fun onCapabilityFlagsChanged(flags: CapabilityFlags)
    fun onFcitxEvent(event: FcitxEvent<*>)

    // --- InputMethodService lifecycle & editor hooks ---
    fun onServiceCreated(service: FcitxInputMethodService)
    fun onServiceDestroyed(service: FcitxInputMethodService)
    fun onBindApp(service: FcitxInputMethodService, pkgName: String)
    fun onStartInput(
        service: FcitxInputMethodService,
        info: EditorInfo,
        flags: CapabilityFlags,
        restarting: Boolean,
        uid: Int,
        pkgChanged: Boolean,
    )
    fun onStartInputView(
        service: FcitxInputMethodService,
        info: EditorInfo,
        flags: CapabilityFlags,
        restarting: Boolean,
        uid: Int,
        pkgChanged: Boolean,
    )
    fun onUpdateSelection(
        service: FcitxInputMethodService,
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
    )
    fun onConfigurationChanged(service: FcitxInputMethodService)
    fun onWindowHidden(service: FcitxInputMethodService)
    fun onFinishInput(service: FcitxInputMethodService)
    fun onCursorUpdate(service: FcitxInputMethodService, newSelStart: Int, newSelEnd: Int)

    // --- Key & commit hooks ---
    fun wrapQueuedJob(isComposeChar: Boolean): () -> Unit
    fun onKeyDownIntercept(
        service: FcitxInputMethodService,
        keyCode: Int,
        event: KeyEvent?,
        isComposing: Boolean,
    )
    fun onDeleteSurrounding(before: Int, after: Int)
    fun onBackspaceKey(service: FcitxInputMethodService, lastSelection: CursorRange, isComposing: Boolean)
    fun onDeleteSelection(service: FcitxInputMethodService, lastSelection: CursorRange, isComposing: Boolean)
    fun onReturnKey(service: FcitxInputMethodService)
    fun onBeforeCommitText(
        service: FcitxInputMethodService,
        start: Int,
        text: String,
        observeReplacement: Boolean,
        typedCharacter: Boolean,
    ): Any?
    fun onAfterCommitText(
        service: FcitxInputMethodService,
        token: Any?,
        start: Int,
        text: String,
        cursor: Int,
        committed: Boolean,
        observeReplacement: Boolean,
        recordInConversation: Boolean,
        pulseTwin: Boolean,
    )
    fun onExternalUndo(service: FcitxInputMethodService)

    // --- UI hooks ---
    fun createIdleBarHandle(
        context: Context,
        theme: Theme,
        service: FcitxInputMethodService,
        onStateChanged: () -> Unit,
    ): LearningIdleBarHandle?
    fun getMovedCandidateIndices(candidates: Array<CandidateWord>): Set<Int>
    fun appendStatusAreaEntries(
        service: FcitxInputMethodService,
        context: Context,
        entries: MutableList<StatusAreaEntry.Android>,
    )
    fun handleStatusAreaClick(
        service: FcitxInputMethodService,
        context: Context,
        anchor: View,
        windowManager: InputWindowManager,
    )

    // --- UserData export/import hooks ---
    fun prepareV5CompatHistory(externalDir: File, cacheDir: File): Pair<File, File>?
    fun shouldExportExternalFile(file: File, v5Compat: Boolean): Boolean
    fun cleanupAfterImport(importedExternalDir: File, externalDir: File)

    // --- Settings / Dashboard ---
    fun dashboardEntry(context: Context): LearningDashboardEntry?
    fun openDashboard(context: Context): Boolean
    fun createDashboardPage(
        context: Context,
        fcitx: FcitxConnection,
        scope: CoroutineScope,
        onBack: () -> Unit,
    ): LearningDashboardPageHandle? = null
}
