/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.learning

import android.content.Context
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import org.fcitx.fcitx5.android.core.CandidateWord
import org.fcitx.fcitx5.android.core.CapabilityFlags
import org.fcitx.fcitx5.android.core.FcitxEvent
import org.fcitx.fcitx5.android.core.RawConfig
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.cursor.CursorRange
import org.fcitx.fcitx5.android.input.status.StatusAreaEntry
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import java.io.File

/**
 * No-op [LearningBridge] compiled into the `standard` edition.
 */
object LearningFeature : LearningBridge {
    private val noOpRelease: () -> Unit = {}

    override val isEnabled: Boolean = false

    override fun onFcitxStarted(host: LearningFcitxHost) {}
    override fun onFcitxStopped() {}
    override fun onFcitxReady() {}
    override fun onReloadConfig() {}
    override fun onAddonConfigChanged(addon: String, config: RawConfig) {}
    override fun onImConfigChanged(key: String, config: RawConfig) {}
    override fun onFocusChanged(focus: Boolean) {}
    override fun onActivateInputContext(pkgName: String) {}
    override fun onCapabilityFlagsChanged(flags: CapabilityFlags) {}
    override fun onFcitxEvent(event: FcitxEvent<*>) {}

    override fun onServiceCreated(service: FcitxInputMethodService) {}
    override fun onServiceDestroyed(service: FcitxInputMethodService) {}
    override fun onBindApp(service: FcitxInputMethodService, pkgName: String) {}
    override fun onStartInput(
        service: FcitxInputMethodService,
        info: EditorInfo,
        flags: CapabilityFlags,
        restarting: Boolean,
        uid: Int,
        pkgChanged: Boolean,
    ) {}
    override fun onStartInputView(
        service: FcitxInputMethodService,
        info: EditorInfo,
        flags: CapabilityFlags,
        restarting: Boolean,
        uid: Int,
        pkgChanged: Boolean,
    ) {}
    override fun onUpdateSelection(
        service: FcitxInputMethodService,
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
    ) {}
    override fun onConfigurationChanged(service: FcitxInputMethodService) {}
    override fun onWindowHidden(service: FcitxInputMethodService) {}
    override fun onFinishInput(service: FcitxInputMethodService) {}
    override fun onCursorUpdate(service: FcitxInputMethodService, newSelStart: Int, newSelEnd: Int) {}

    override fun wrapQueuedJob(isComposeChar: Boolean): () -> Unit = noOpRelease
    override fun onKeyDownIntercept(
        service: FcitxInputMethodService,
        keyCode: Int,
        event: KeyEvent?,
        isComposing: Boolean,
    ) {}
    override fun onDeleteSurrounding(before: Int, after: Int) {}
    override fun onBackspaceKey(service: FcitxInputMethodService, lastSelection: CursorRange, isComposing: Boolean) {}
    override fun onDeleteSelection(service: FcitxInputMethodService, lastSelection: CursorRange, isComposing: Boolean) {}
    override fun onReturnKey(service: FcitxInputMethodService) {}
    override fun onBeforeCommitText(
        service: FcitxInputMethodService,
        start: Int,
        text: String,
        observeReplacement: Boolean,
        typedCharacter: Boolean,
    ): Any? = null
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
    ) {}
    override fun onExternalUndo(service: FcitxInputMethodService) {}

    override fun createIdleBarHandle(
        context: Context,
        theme: Theme,
        service: FcitxInputMethodService,
        onStateChanged: () -> Unit,
    ): LearningIdleBarHandle? = null

    override fun getMovedCandidateIndices(candidates: Array<CandidateWord>): Set<Int> = emptySet()
    override fun appendStatusAreaEntries(
        service: FcitxInputMethodService,
        context: Context,
        entries: MutableList<StatusAreaEntry.Android>,
    ) {}
    override fun handleStatusAreaClick(
        service: FcitxInputMethodService,
        context: Context,
        anchor: View,
        windowManager: InputWindowManager,
    ) {}

    override fun prepareV5CompatHistory(externalDir: File, cacheDir: File): Pair<File, File>? = null
    override fun shouldExportExternalFile(file: File, v5Compat: Boolean): Boolean = true
    override fun cleanupAfterImport(importedExternalDir: File, externalDir: File) {}

    override fun dashboardEntry(context: Context): LearningDashboardEntry? = null
    override fun openDashboard(context: Context): Boolean = false
}
