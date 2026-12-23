/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.learning

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.SystemClock
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.PopupMenu
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.CapabilityFlag
import org.fcitx.fcitx5.android.core.CapabilityFlags
import org.fcitx.fcitx5.android.core.LearningSession
import org.fcitx.fcitx5.android.data.clipboard.ClipboardManager
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.bar.ui.idle.SmartOpenersUi
import org.fcitx.fcitx5.android.input.candidates.rerank.ConversationContextBuffer
import org.fcitx.fcitx5.android.input.candidates.rerank.EditorEditTracker
import org.fcitx.fcitx5.android.input.candidates.rerank.InContextCopyBooster
import org.fcitx.fcitx5.android.input.candidates.rerank.RecentCommitUndoTracker
import org.fcitx.fcitx5.android.input.cursor.CursorRange
import org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow
import org.fcitx.fcitx5.android.input.status.StatusAreaEntry
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.fcitx.fcitx5.android.utils.toast

/**
 * Holds all editor-scoped smart learning state, clipboard L0 priming, surrounding-text
 * synchronization, Living peer switching, and Smart Openers logic outside [FcitxInputMethodService].
 */
internal object LearningServiceController {
    private val IM_PACKAGES = hashSetOf(
        "com.tencent.mm",
        "com.tencent.mobileqq",
        "com.tencent.tim",
        "com.tencent.wework",
        "org.telegram.messenger",
        "org.telegram.messenger.web",
        "tw.nekomimi.nekogram",
        "com.alibaba.android.rimet",
        "com.whatsapp",
        "com.discord",
        "com.slack",
        "com.ss.android.lark",
        "com.feishu.lark",
        "com.xingin.xhs",
        "com.ss.android.ugc.aweme",
        "com.zhiliaoapp.musically",
    )

    private var activeService: FcitxInputMethodService? = null
    private var inputEditorActive = false
    private var currentAppPackage = ""
    private var currentCapabilityFlags = CapabilityFlags.DefaultFlags
    private var livingPeer = 0
    private var pendingClipboardPrimeText: String? = null
    private var pendingClipboardPrimeApp: String? = null
    private val recentCommitUndo = RecentCommitUndoTracker()
    private var lastBackspaceUptimeMs = 0L
    private var lastBoundaryPulseUptimeMs = 0L
    private var pendingPostCommitSurroundingSync = false
    private var lastSurroundingSyncMs = 0L
    private var lastL0ExtractMs = 0L
    private var l0ExtractJob: Job? = null
    private var lastSyncedSelStart = -1
    private var lastSyncedSelEnd = -1
    private var lastSyncedSurroundingText: String? = null
    private var lastSyncedFollowingText = ""
    private var lastSyncedSelectedText = ""
    private val editorEdits = EditorEditTracker()
    private var clipboardPrimeListener: ClipboardManager.OnClipboardUpdateListener? = null
    private var activePopupMenu: PopupMenu? = null

    private fun editorLearningEnabled(): Boolean =
        (currentCapabilityFlags.flags and CapabilityFlag.PasswordOrSensitive.flag) == 0UL

    private fun currentInputSensitive(): Boolean = !editorLearningEnabled()

    private fun invalidateEditorLearning() {
        LearningSession.invalidate()
        l0ExtractJob?.cancel()
        l0ExtractJob = null
        lastL0ExtractMs = 0L
    }

    private fun postEngineJob(service: FcitxInputMethodService, block: suspend () -> Unit) {
        service.postFcitxJob { block() }
    }

    private fun postEditorLearning(service: FcitxInputMethodService, block: suspend () -> Unit) {
        if (!inputEditorActive || !editorLearningEnabled()) return
        val session = LearningSession(currentAppPackage)
        service.postFcitxJob { withContext(session) { block() } }
    }

    private fun resolveTouchPosture(service: FcitxInputMethodService): Int =
        if (service.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) 1 else 0

    internal fun resolveInputRole(info: EditorInfo): Int {
        val inputType = info.inputType
        val cls = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        val flags = inputType and InputType.TYPE_MASK_FLAGS
        val action = info.imeOptions and EditorInfo.IME_MASK_ACTION
        val hintLower = info.hintText?.toString()?.lowercase().orEmpty()
        if (action == EditorInfo.IME_ACTION_SEARCH ||
            action == EditorInfo.IME_ACTION_GO ||
            (cls == InputType.TYPE_CLASS_TEXT && (
                variation == InputType.TYPE_TEXT_VARIATION_URI ||
                    variation == InputType.TYPE_TEXT_VARIATION_FILTER
                )) ||
            hintLower.contains("搜索") || hintLower.contains("search")
        ) {
            return 1 // SearchQuery
        }
        if (action == EditorInfo.IME_ACTION_SEND ||
            (cls == InputType.TYPE_CLASS_TEXT &&
                variation == InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE)
        ) {
            return 2 // ShortMessage
        }
        val pkg = (info.packageName?.takeIf { it.isNotBlank() } ?: currentAppPackage).lowercase()
        if (pkg in IM_PACKAGES && cls == InputType.TYPE_CLASS_TEXT &&
            variation != InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT
        ) {
            return 2 // ShortMessage
        }
        if (cls == InputType.TYPE_CLASS_TEXT && (
                (flags and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0 ||
                    (flags and InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE) != 0 ||
                    variation == InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE ||
                    variation == InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT
                )
        ) {
            return 3 // LongText
        }
        return 0 // General
    }

    private fun primeClipboardEntities(service: FcitxInputMethodService, text: String) {
        if (!LearningRuntime.pinyinLearningEnabled) return
        val entities = InContextCopyBooster.extractEntitiesForPriming(text, isClipboard = true)
        if (entities.isNotEmpty()) {
            postEditorLearning(service) {
                LearningRuntime.primeEphemeralEntitiesOnEngine(entities.toTypedArray(), boost = 1.45f, ttlSec = 240)
            }
        }
    }

    fun onServiceCreated(service: FcitxInputMethodService) {
        activeService = service
        val listener = ClipboardManager.OnClipboardUpdateListener { entry ->
            val fieldSensitive = inputEditorActive && currentInputSensitive()
            if (entry.sensitive || fieldSensitive || !LearningRuntime.pinyinLearningEnabled) {
                pendingClipboardPrimeText = null
                pendingClipboardPrimeApp = null
                InContextCopyBooster.onClipboardUpdated(
                    entry.text,
                    isSensitive = true,
                    sourceApp = currentAppPackage,
                )
                return@OnClipboardUpdateListener
            }
            if (!inputEditorActive) {
                pendingClipboardPrimeText = entry.text
                pendingClipboardPrimeApp = currentAppPackage
                return@OnClipboardUpdateListener
            }
            pendingClipboardPrimeText = null
            pendingClipboardPrimeApp = null
            InContextCopyBooster.onClipboardUpdated(
                entry.text,
                isSensitive = false,
                sourceApp = currentAppPackage,
            )
            primeClipboardEntities(service, entry.text)
        }
        clipboardPrimeListener = listener
        ClipboardManager.addOnUpdateListener(listener)
    }

    fun onServiceDestroyed(service: FcitxInputMethodService) {
        invalidateEditorLearning()
        activePopupMenu?.dismiss()
        activePopupMenu = null
        clipboardPrimeListener?.let { ClipboardManager.removeOnUpdateListener(it) }
        clipboardPrimeListener = null
        if (activeService === service) {
            activeService = null
        }
    }

    fun onBindApp(pkgName: String) {
        currentAppPackage = pkgName
    }

    fun onStartInput(
        service: FcitxInputMethodService,
        info: EditorInfo,
        flags: CapabilityFlags,
        pkgChanged: Boolean,
    ) {
        invalidateEditorLearning()
        livingPeer = 0
        editorEdits.clear()
        recentCommitUndo.clear()
        lastSyncedSurroundingText = null
        lastSyncedFollowingText = ""
        lastSyncedSelectedText = ""
        lastSurroundingSyncMs = 0L
        LearningRuntime.clearSessionFeedback()
        val attrPkg = info.packageName?.trim().orEmpty()
        if (pkgChanged && attrPkg.isNotEmpty()) {
            currentAppPackage = attrPkg
        }
        currentCapabilityFlags = flags
        inputEditorActive = true
        val inputRole = resolveInputRole(info)
        postEngineJob(service) {
            LearningRuntime.setInputRoleOnEngine(inputRole)
            LearningRuntime.manageLearningActionOnEngine("reset_living_peer", "", "", 0f)
        }
        LearningRuntime.currentFollowingContext = ""
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !currentInputSensitive()) {
            val initBefore = info.getInitialTextBeforeCursor(512, 0)?.toString().orEmpty()
            val initAfter = info.getInitialTextAfterCursor(64, 0)?.toString().orEmpty()
            if (initAfter.isNotEmpty()) {
                LearningRuntime.currentFollowingContext = initAfter
            }
            if (initBefore.isNotEmpty()) {
                val cp = initBefore.codePointCount(0, initBefore.length)
                postEditorLearning(service) {
                    LearningRuntime.setSurroundingTextOnEngine(initBefore, cp, cp)
                }
            }
        }
        val pendingClip = pendingClipboardPrimeText
        val pendingApp = pendingClipboardPrimeApp
        pendingClipboardPrimeText = null
        pendingClipboardPrimeApp = null
        if (pendingClip != null) {
            val sameApp = !pkgChanged && !pendingApp.isNullOrEmpty() &&
                pendingApp == currentAppPackage
            if (currentInputSensitive()) {
                InContextCopyBooster.onClipboardUpdated(
                    pendingClip,
                    isSensitive = true,
                    sourceApp = currentAppPackage,
                )
            } else if (sameApp) {
                InContextCopyBooster.onClipboardUpdated(
                    pendingClip,
                    isSensitive = false,
                    sourceApp = currentAppPackage,
                )
                primeClipboardEntities(service, pendingClip)
            }
        }
    }

    fun onStartInputView(
        service: FcitxInputMethodService,
        info: EditorInfo,
        flags: CapabilityFlags,
        pkgChanged: Boolean,
    ) {
        val attrPkg = info.packageName?.trim().orEmpty()
        if (pkgChanged && attrPkg.isNotEmpty()) {
            currentAppPackage = attrPkg
        }
        val sensitivityChanged =
            ((currentCapabilityFlags.flags xor flags.flags) and CapabilityFlag.PasswordOrSensitive.flag) != 0UL
        currentCapabilityFlags = flags
        if (sensitivityChanged || (flags.flags and CapabilityFlag.PasswordOrSensitive.flag) != 0UL) {
            LearningRuntime.clearSessionFeedback()
            editorEdits.clear()
            recentCommitUndo.clear()
        }
        val touchPosture = resolveTouchPosture(service)
        val inputRole = resolveInputRole(info)
        val resetPeer = pkgChanged || sensitivityChanged || inputRole == 1
        if (resetPeer) livingPeer = 0
        postEngineJob(service) {
            LearningRuntime.setTouchPostureOnEngine(touchPosture)
            LearningRuntime.setInputRoleOnEngine(inputRole)
            if (resetPeer) {
                LearningRuntime.manageLearningActionOnEngine("reset_living_peer", "", "", 0f)
            }
        }
        syncSurroundingTextToFcitx(service, force = true)
    }

    fun onUpdateSelection(
        service: FcitxInputMethodService,
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
    ) {
        val afterCommit = pendingPostCommitSurroundingSync
        if (afterCommit) pendingPostCommitSurroundingSync = false
        val isRecentBackspace = SystemClock.uptimeMillis() - lastBackspaceUptimeMs <= 400L
        val isSingleCharBackspace = isRecentBackspace && oldSelStart == oldSelEnd &&
            newSelStart == newSelEnd && oldSelStart - newSelStart == 1
        val repositioned = (!isSingleCharBackspace && newSelStart < oldSelStart) ||
            newSelStart > oldSelEnd + 4 || newSelStart != newSelEnd
        syncSurroundingTextToFcitx(
            service,
            force = repositioned || afterCommit,
            selStart = newSelStart,
            selEnd = newSelEnd,
        )
    }

    fun onConfigurationChanged(service: FcitxInputMethodService) {
        val posture = resolveTouchPosture(service)
        postEngineJob(service) {
            LearningRuntime.setTouchPostureOnEngine(posture)
        }
    }

    fun onWindowHidden(service: FcitxInputMethodService) {
        val sensitive = currentInputSensitive()
        if (!sensitive && currentAppPackage.isNotEmpty()) {
            ConversationContextBuffer.markMessageBoundary(currentAppPackage)
        }
        postEngineJob(service) {
            val saved = LearningRuntime.savePersonalIfDirtyOnEngine(minIntervalSec = 60, minCommits = 15)
            if (!saved && !sensitive) {
                LearningRuntime.manageLearningActionOnEngine("consolidate_twin", "", "", 0f)
            }
        }
    }

    fun onFinishInput(service: FcitxInputMethodService) {
        invalidateEditorLearning()
        livingPeer = 0
        inputEditorActive = false
        editorEdits.clear()
        recentCommitUndo.clear()
        postEngineJob(service) {
            LearningRuntime.manageLearningActionOnEngine("reset_living_peer", "", "", 0f)
        }
    }

    fun onCursorUpdate(service: FcitxInputMethodService, newSelStart: Int, newSelEnd: Int) {
        // Minor cursor moves no longer wipe recentCommitUndo; the tracker
        // enforces tail-cursor alignment and a 15s TTL on actual deletion.
    }

    fun onKeyDownIntercept(
        service: FcitxInputMethodService,
        keyCode: Int,
        isComposing: Boolean,
    ) {
        if (isComposing) return
        if (keyCode == KeyEvent.KEYCODE_ENTER) {
            if (!currentInputSensitive() && currentAppPackage.isNotEmpty()) {
                ConversationContextBuffer.markMessageBoundary(currentAppPackage)
                lastBoundaryPulseUptimeMs = SystemClock.uptimeMillis()
                postEditorLearning(service) {
                    val imName = LearningRuntime.activeImUniqueName
                    if (imName == "pinyin" || imName == "shuangpin") {
                        LearningRuntime.manageLearningActionOnEngine("pulse_context", "", "1", 0f)
                    }
                }
            }
        } else if (keyCode == KeyEvent.KEYCODE_DEL) {
            onBackspaceKey(service, service.selection.latest, isComposing = false)
        }
    }

    fun onDeleteSurrounding(before: Int) {
        editorEdits.clear()
        if (before > 0) {
            lastBackspaceUptimeMs = SystemClock.uptimeMillis()
        }
    }

    fun onBackspaceKey(service: FcitxInputMethodService, lastSelection: CursorRange, isComposing: Boolean) {
        val now = SystemClock.uptimeMillis()
        lastBackspaceUptimeMs = now
        if (isComposing) return
        if (editorLearningEnabled()) {
            editorEdits.onBackspace(lastSelection.start, lastSelection.end, now)
        }
        if (lastSelection.isEmpty()) {
            if (recentCommitUndo.onBackspace(lastSelection.start, lastSelection.end, now)) {
                postEngineJob(service) { LearningRuntime.notifyCommittedDeletedOnEngine(1) }
            }
        } else {
            val count = recentCommitUndo.onDeleteSelection(lastSelection.start, lastSelection.end, now)
            if (count > 0) {
                postEngineJob(service) {
                    repeat(count) { LearningRuntime.notifyCommittedDeletedOnEngine(1) }
                }
            }
        }
    }

    fun onDeleteSelection(service: FcitxInputMethodService, lastSelection: CursorRange, isComposing: Boolean) {
        if (lastSelection.isEmpty() || isComposing) return
        val now = SystemClock.uptimeMillis()
        if (editorLearningEnabled()) {
            editorEdits.onBackspace(lastSelection.start, lastSelection.end, now)
        }
        val count = recentCommitUndo.onDeleteSelection(lastSelection.start, lastSelection.end, now)
        if (count > 0) {
            postEngineJob(service) {
                repeat(count) { LearningRuntime.notifyCommittedDeletedOnEngine(1) }
            }
        }
    }

    fun onReturnKey(service: FcitxInputMethodService) {
        if (!currentInputSensitive()) {
            ConversationContextBuffer.markMessageBoundary(currentAppPackage)
            lastBoundaryPulseUptimeMs = SystemClock.uptimeMillis()
            postEditorLearning(service) {
                val imName = LearningRuntime.activeImUniqueName
                if (imName == "pinyin" || imName == "shuangpin") {
                    LearningRuntime.manageLearningActionOnEngine("pulse_context", "", "1", 0f)
                }
            }
        }
    }

    fun onBeforeCommitText(
        start: Int,
        text: String,
        observeReplacement: Boolean,
        typedCharacter: Boolean,
    ): Any? = if ((observeReplacement || typedCharacter) && editorLearningEnabled()) {
        editorEdits.onCommit(start, text, SystemClock.uptimeMillis())
    } else {
        editorEdits.clear()
        null
    }

    @Suppress("UNCHECKED_CAST")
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
    ) {
        if (!committed) {
            editorEdits.clear()
            return
        }
        pendingPostCommitSurroundingSync = true
        val learnedEdit = token as? Pair<String, String>
        if (learnedEdit != null) {
            postEditorLearning(service) {
                LearningRuntime.recordEditorReplacementOnEngine(learnedEdit.first, learnedEdit.second)
            }
        }
        if (observeReplacement) {
            val endCur = if (cursor == -1) start + text.length else start + cursor
            recentCommitUndo.recordCommit(endCur, text.length, SystemClock.uptimeMillis())
        } else {
            if (recordInConversation) {
                val endCur = if (cursor == -1) start + text.length else start + cursor
                recentCommitUndo.recordCommit(endCur, text.length, SystemClock.uptimeMillis())
            } else {
                recentCommitUndo.clear()
            }
            LearningRuntime.notifyExternalCommit(text, recordInConversation)
            if (pulseTwin && text.length >= 2 && LearningRuntime.pinyinLearningEnabled && !currentInputSensitive()) {
                pulseExternalContext(service, text)
                val l0 = InContextCopyBooster.extractEntitiesForPriming(text, isClipboard = false)
                if (l0.isNotEmpty()) {
                    postEditorLearning(service) {
                        val imName = LearningRuntime.activeImUniqueName
                        if (imName == "pinyin" || imName == "shuangpin") {
                            LearningRuntime.primeEphemeralEntitiesOnEngine(l0.toTypedArray(), boost = 1.35f, ttlSec = 240)
                        }
                    }
                }
            }
        }
    }

    fun onExternalUndo(service: FcitxInputMethodService) {
        if (currentInputSensitive()) return
        lastBackspaceUptimeMs = SystemClock.uptimeMillis()
        editorEdits.clear()
        postEngineJob(service) { LearningRuntime.notifyCommittedDeletedOnEngine(1) }
    }

    private fun pulseExternalContext(service: FcitxInputMethodService, text: String) {
        if (text.isBlank() || !LearningRuntime.pinyinLearningEnabled || currentInputSensitive()) return
        val tail = if (text.length > 160) text.takeLast(160) else text
        postEditorLearning(service) {
            val imName = LearningRuntime.activeImUniqueName
            if (imName == "pinyin" || imName == "shuangpin") {
                LearningRuntime.manageLearningActionOnEngine("pulse_context", tail, "0", 0f)
            }
        }
    }

    private fun syncSurroundingTextToFcitx(
        service: FcitxInputMethodService,
        force: Boolean = false,
        selStart: Int = -1,
        selEnd: Int = -1,
    ) {
        if (service.composing.isNotEmpty()) return
        val now = SystemClock.uptimeMillis()
        if (!force) {
            if (now - lastSurroundingSyncMs < 80L) return
            if (selStart >= 0 && selStart == lastSyncedSelStart &&
                selEnd == lastSyncedSelEnd && now - lastSurroundingSyncMs < 300L
            ) {
                return
            }
        }
        val ic = service.currentInputConnection ?: return
        if (currentInputSensitive()) return
        val learning = editorLearningEnabled()
        val start = selStart.takeIf { it >= 0 } ?: service.selection.latest.start
        val end = selEnd.takeIf { it >= 0 } ?: service.selection.latest.end
        val surrounding = if (learning && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ic.getSurroundingText(512, 32, 0)?.takeIf {
                it.selectionStart in 0..it.text.length && it.selectionEnd in it.selectionStart..it.text.length
            }
        } else {
            null
        }
        val before = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && surrounding != null) {
            surrounding.text.subSequence(0, surrounding.selectionStart).toString()
        } else {
            ic.getTextBeforeCursor(512, 0)?.toString().orEmpty()
        }
        val following = when {
            !learning -> ""
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && surrounding != null ->
                surrounding.text.subSequence(surrounding.selectionEnd, surrounding.text.length).toString()
            force || lastSyncedFollowingText.isNotEmpty() -> ic.getTextAfterCursor(32, 0)?.toString().orEmpty()
            else -> ""
        }
        val selectedText = when {
            end <= start -> ""
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && surrounding != null ->
                surrounding.text.subSequence(surrounding.selectionStart, surrounding.selectionEnd).toString()
            else -> ic.getSelectedText(0)?.toString().orEmpty()
        }
        if (learning) {
            val selected = if (end - start in 1..16) selectedText else ""
            val verified = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || surrounding == null ||
                surrounding.offset == -1 ||
                (surrounding.offset + surrounding.selectionStart == start &&
                    surrounding.offset + surrounding.selectionEnd == end)
            if (verified) editorEdits.observe(before, selected, start, end) else editorEdits.clear()
        }
        lastSurroundingSyncMs = now
        if (selStart >= 0) {
            lastSyncedSelStart = selStart
            lastSyncedSelEnd = selEnd
        }
        if (!force && before == lastSyncedSurroundingText && following == lastSyncedFollowingText &&
            selectedText == lastSyncedSelectedText
        ) return
        val prevBefore = lastSyncedSurroundingText
        lastSyncedSurroundingText = before
        lastSyncedFollowingText = following
        lastSyncedSelectedText = selectedText
        LearningRuntime.currentFollowingContext = if (learning) following else ""
        val syncedText = if (selectedText.isNotEmpty()) before + selectedText else before
        val anchorCp = before.codePointCount(0, before.length)
        val cursorCp = if (selectedText.isNotEmpty()) {
            anchorCp + selectedText.codePointCount(0, selectedText.length)
        } else {
            anchorCp
        }
        val isMsgBoundary = !prevBefore.isNullOrEmpty() && before.isEmpty() && following.isEmpty() &&
            (now - lastBackspaceUptimeMs > 500L)
        if (isMsgBoundary) {
            ConversationContextBuffer.markMessageBoundary(currentAppPackage)
            service.notifyLearningOverlayRefresh()
        }
        val softPriorOnBoundary = if (isMsgBoundary &&
            LearningRuntime.pinyinLearningEnabled &&
            LearningPrefs.get().rerankConversationContext.getValue()
        ) {
            ConversationContextBuffer.getSoftPriorContext(
                appId = currentAppPackage,
                currentSurrText = "",
                isSensitive = false,
                maxChars = 160,
            )
        } else {
            ""
        }
        val shouldExtractL0 = before.isNotEmpty() && now - lastL0ExtractMs >= 250L
        if (shouldExtractL0) lastL0ExtractMs = now
        val boundaryAlreadyPulsed = isMsgBoundary && (now - lastBoundaryPulseUptimeMs < 400L)
        if (isMsgBoundary && !boundaryAlreadyPulsed) lastBoundaryPulseUptimeMs = now
        postEditorLearning(service) {
            LearningRuntime.setSurroundingTextOnEngine(syncedText, cursorCp, anchorCp)
            val imName = LearningRuntime.activeImUniqueName
            if (imName != "pinyin" && imName != "shuangpin") return@postEditorLearning
            if (isMsgBoundary) {
                if (!boundaryAlreadyPulsed) {
                    LearningRuntime.manageLearningActionOnEngine("pulse_context", softPriorOnBoundary, "1", 0f)
                } else if (softPriorOnBoundary.isNotEmpty()) {
                    LearningRuntime.manageLearningActionOnEngine("pulse_context", softPriorOnBoundary, "0", 0f)
                }
            } else if (shouldExtractL0) {
                val tailCtx = if (before.length > 160) before.takeLast(160) else before
                LearningRuntime.manageLearningActionOnEngine("pulse_context", tailCtx, "0", 0f)
            }
        }
        val l0SourceText = when {
            !isMsgBoundary && shouldExtractL0 -> before
            isMsgBoundary && softPriorOnBoundary.isNotEmpty() -> softPriorOnBoundary
            else -> ""
        }
        if (l0SourceText.isNotEmpty()) {
            val l0Boost = if (isMsgBoundary) 1.25f else 1.35f
            val l0Ttl = if (isMsgBoundary) 300 else 240
            l0ExtractJob?.cancel()
            val session = LearningSession(currentAppPackage)
            l0ExtractJob = service.lifecycleScope.launch(session) {
                val l0Entities = InContextCopyBooster.extractEntitiesForPriming(l0SourceText, isClipboard = false)
                if (l0Entities.isNotEmpty()) {
                    service.postFcitxJob {
                        withContext(session) {
                            val imName = LearningRuntime.activeImUniqueName
                            if (imName == "pinyin" || imName == "shuangpin") {
                                LearningRuntime.primeEphemeralEntitiesOnEngine(
                                    l0Entities.toTypedArray(), boost = l0Boost, ttlSec = l0Ttl
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // --- Living peer switcher (StatusAreaWindow) ---

    fun appendStatusAreaEntries(
        service: FcitxInputMethodService,
        context: Context,
        entries: MutableList<StatusAreaEntry.Android>,
    ) {
        if (!currentInputSensitive() && service.currentInputEditorInfo?.let { resolveInputRole(it) != 1 } == true) {
            entries.add(
                StatusAreaEntry.Android(
                    context.getString(R.string.living_peer),
                    R.drawable.ic_baseline_emoji_people_24,
                    StatusAreaEntry.Android.Type.LearningExtension,
                )
            )
        }
    }

    fun showPeerMenu(
        service: FcitxInputMethodService,
        context: Context,
        anchor: View,
        windowManager: InputWindowManager,
    ) {
        val active = livingPeer
        val popup = PopupMenu(context, anchor)
        fun select(slot: Int, clear: Boolean = false) {
            chooseLivingPeer(service, slot, clear) { ok ->
                if (ok) windowManager.attachWindow(KeyboardWindow)
                else Toast.makeText(context, R.string.living_peer_unavailable, Toast.LENGTH_SHORT).show()
            }
        }
        popup.menu.add(R.string.living_peer_hint).isEnabled = false
        for (slot in 0..6) {
            val label = if (slot == 0) context.getString(R.string.living_peer_default)
            else context.getString(R.string.living_peer_number, slot)
            popup.menu.add(1, slot + 1, slot, label).apply {
                isCheckable = true
                isChecked = slot == active
                setOnMenuItemClickListener { select(slot); true }
            }
        }
        if (active != 0) {
            popup.menu.addSubMenu(context.getString(R.string.living_peer_clear, active))
                .add(R.string.living_peer_confirm)
                .setOnMenuItemClickListener { select(active, clear = true); true }
        }
        activePopupMenu?.dismiss()
        activePopupMenu = popup
        popup.show()
    }

    private fun chooseLivingPeer(
        service: FcitxInputMethodService,
        slot: Int,
        clear: Boolean,
        done: (Boolean) -> Unit,
    ) {
        if (!inputEditorActive || !editorLearningEnabled() || slot !in 0..6 ||
            service.composing.isNotEmpty() || (clear && slot != livingPeer)
        ) {
            done(false)
            return
        }
        invalidateEditorLearning()
        editorEdits.clear()
        val session = LearningSession(currentAppPackage)
        val action = if (clear) "clear_living_peer" else "set_living_peer"
        postEngineJob(service) {
            val ok = withContext(session) {
                LearningRuntime.manageLearningActionOnEngine(action, slot.toString(), "", 0f)
            }
            service.lifecycleScope.launch {
                if (session.matches(currentAppPackage, currentInputSensitive())) {
                    if (ok) {
                        livingPeer = slot
                        LearningRuntime.clearSessionFeedback()
                        ConversationContextBuffer.clearApp(currentAppPackage)
                    }
                    done(ok)
                }
            }
        }
    }

    // --- Smart Openers idle bar handle ---

    fun createIdleBarHandle(
        context: Context,
        theme: org.fcitx.fcitx5.android.data.theme.Theme,
        service: FcitxInputMethodService,
        onStateChanged: () -> Unit,
    ): LearningIdleBarHandle = object : LearningIdleBarHandle {
        private val ui = SmartOpenersUi(context, theme)
        private var generation = 0L
        override val view: View get() = ui.root
        override var hasContent: Boolean = false
            private set

        override fun clear() {
            generation++
            hasContent = false
            ui.clear()
        }

        override fun onDetached() {
            generation++
        }

        override fun refresh(info: EditorInfo?, isSensitive: Boolean, isPassword: Boolean) {
            val gen = ++generation
            hasContent = false
            ui.clear()
            onStateChanged()
            if (isSensitive || isPassword || !LearningRuntime.pinyinLearningEnabled) return
            val appPkg = currentAppPackage
            val editor = info ?: service.currentInputEditorInfo ?: return
            val cls = editor.inputType and InputType.TYPE_MASK_CLASS
            if (cls != InputType.TYPE_CLASS_TEXT) return
            if (resolveInputRole(editor) == 1) return
            val connection = service.currentInputConnection ?: return
            suspend fun stillEmpty(): Boolean {
                if (gen != generation || currentAppPackage != appPkg ||
                    isSensitive || connection !== service.currentInputConnection
                ) {
                    return false
                }
                return withContext(Dispatchers.IO) {
                    runCatching {
                        connection.getTextBeforeCursor(1, 0)?.isEmpty() == true &&
                            connection.getTextAfterCursor(1, 0)?.isEmpty() == true &&
                            connection.getSelectedText(0).isNullOrEmpty()
                    }.getOrDefault(false)
                }
            }
            service.lifecycleScope.launch {
                val chips = ArrayList<SmartOpenersUi.OpenerChip>(4)
                val seen = HashSet<String>(8)
                if (!stillEmpty()) return@launch
                val nativeOpeners = runCatching {
                    LearningRuntime.withFcitxContext { LearningRuntime.getZeroPrefixOpenersOnEngine(4) }
                        ?: emptyArray()
                }.getOrElse { emptyArray() }
                if (!stillEmpty()) return@launch
                for (o in nativeOpeners) {
                    if (o.isNotBlank() && seen.add(o)) {
                        chips.add(SmartOpenersUi.OpenerChip(o, phraseId = null))
                    }
                }
                if (!stillEmpty()) return@launch
                fun renderChips(current: MutableList<SmartOpenersUi.OpenerChip>) {
                    hasContent = current.isNotEmpty()
                    if (hasContent) {
                        ui.setChips(
                            chips = current,
                            onSelect = { chip ->
                                if (gen != generation || currentAppPackage != appPkg ||
                                    isSensitive || connection !== service.currentInputConnection
                                ) {
                                    return@setChips
                                }
                                if (!service.commitText(chip.text, recordInConversation = true)) return@setChips
                                generation++
                                postEngineJob(service) {
                                    LearningRuntime.acceptZeroPrefixOpenerOnEngine(chip.text)
                                }
                                hasContent = false
                                ui.clear()
                                onStateChanged()
                            },
                            onLongClick = { chip ->
                                postEngineJob(service) {
                                    LearningRuntime.manageLearningActionOnEngine("forget_opener", chip.text, "", 0f)
                                }
                                current.removeAll { it.text == chip.text }
                                context.toast("已不再推荐「${chip.text}」")
                                renderChips(current)
                            },
                        )
                    } else {
                        ui.clear()
                    }
                    onStateChanged()
                }
                renderChips(chips)
            }
        }
    }
}
