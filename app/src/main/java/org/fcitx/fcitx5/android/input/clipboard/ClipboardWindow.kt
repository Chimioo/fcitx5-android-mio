/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.clipboard

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.PopupMenu
import androidx.annotation.Keep
import androidx.core.text.bold
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.lifecycleScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.google.android.material.snackbar.BaseTransientBottomBar.BaseCallback
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.snackbar.SnackbarContentLayout
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.clipboard.ClipboardManager
import org.fcitx.fcitx5.android.data.clipboard.db.ClipboardEntry
import org.fcitx.fcitx5.android.data.clipboard.sync.SyncClipboardManager
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.clipboard.ClipboardStateMachine.BooleanKey.ClipboardDbEmpty
import org.fcitx.fcitx5.android.input.clipboard.ClipboardStateMachine.BooleanKey.ClipboardListeningEnabled
import org.fcitx.fcitx5.android.input.clipboard.ClipboardStateMachine.State.AddMore
import org.fcitx.fcitx5.android.input.clipboard.ClipboardStateMachine.State.EnableListening
import org.fcitx.fcitx5.android.input.clipboard.ClipboardStateMachine.State.Normal
import org.fcitx.fcitx5.android.input.clipboard.ClipboardStateMachine.TransitionEvent.ClipboardDbUpdated
import org.fcitx.fcitx5.android.input.clipboard.ClipboardStateMachine.TransitionEvent.ClipboardListeningUpdated
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.input.dependency.theme
import org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow
import org.fcitx.fcitx5.android.input.wm.InputWindow
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.fcitx.fcitx5.android.utils.AppUtil
import org.fcitx.fcitx5.android.utils.EventStateMachine
import org.fcitx.fcitx5.android.utils.item
import org.fcitx.fcitx5.android.utils.styledColorOrDefault
import org.mechdancer.dependency.manager.must
import splitties.dimensions.dp
import splitties.views.dsl.core.withTheme

class ClipboardWindow : InputWindow.ExtendedInputWindow<ClipboardWindow>() {

    private val service: FcitxInputMethodService by manager.inputMethodService()
    private val windowManager: InputWindowManager by manager.must()
    private val theme by manager.theme()

    private val snackbarCtx by lazy {
        context.withTheme(R.style.InputViewSnackbarTheme)
    }
    private var snackbarInstance: Snackbar? = null

    private lateinit var stateMachine: EventStateMachine<ClipboardStateMachine.State, ClipboardStateMachine.TransitionEvent, ClipboardStateMachine.BooleanKey>

    @Keep
    private val clipboardEnabledListener = ManagedPreference.OnChangeListener<Boolean> { _, it ->
        stateMachine.push(
            ClipboardListeningUpdated, ClipboardListeningEnabled to it
        )
    }

    @Keep
    private val clipboardSingleColumnListener = ManagedPreference.OnChangeListener<Boolean> { _, singleColumn ->
        applyColumnLayout(singleColumn)
    }

    private val prefs = AppPrefs.getInstance().clipboard

    private val clipboardEnabledPref = prefs.clipboardListening
    private val clipboardSingleColumnPref = prefs.clipboardSingleColumn
    private val clipboardEntityRecognitionPref = prefs.clipboardEntityRecognition
    private val clipboardReturnAfterPaste by prefs.clipboardReturnAfterPaste
    private val clipboardMaskSensitive by prefs.clipboardMaskSensitive

    private val clipboardEntryRadius by ThemeManager.prefs.clipboardEntryRadius

    private var selectedCategory: String? = null
    private var adapterSubmitJob: Job? = null

    private val adapter: ClipboardAdapter by lazy {
        object : ClipboardAdapter(
            theme,
            context.dp(clipboardEntryRadius.toFloat()),
            clipboardMaskSensitive,
            clipboardEntityRecognitionPref.getValue()
        ) {
            override fun onPin(id: Int) {
                service.lifecycleScope.launch { ClipboardManager.pin(id) }
            }

            override fun onUnpin(id: Int) {
                service.lifecycleScope.launch { ClipboardManager.unpin(id) }
            }

            override fun onEdit(id: Int) {
                AppUtil.launchClipboardEdit(context, id)
            }

            override fun onCategory(entry: ClipboardEntry, anchor: View) {
                showCategoryMenu(entry, anchor)
            }

            override fun onShare(entry: ClipboardEntry) {
                val target = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, entry.text)
                }
                val chooser = Intent.createChooser(target, null).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                service.startActivity(chooser)
            }

            override fun onDelete(id: Int) {
                service.lifecycleScope.launch {
                    ClipboardManager.delete(id)
                    showUndoSnackbar(id)
                }
            }

            override fun onPaste(entry: ClipboardEntry) {
                service.commitText(entry.text)
                if (clipboardReturnAfterPaste) windowManager.attachWindow(KeyboardWindow)
            }

            override fun onEntityClick(text: String) {
                service.commitText(text)
                if (clipboardReturnAfterPaste) windowManager.attachWindow(KeyboardWindow)
            }
        }
    }

    private val staggeredLayoutManager by lazy {
        StaggeredGridLayoutManager(
            if (clipboardSingleColumnPref.getValue()) 1 else 2,
            StaggeredGridLayoutManager.VERTICAL
        )
    }

    private fun applyColumnLayout(singleColumn: Boolean) {
        val targetSpan = if (singleColumn) 1 else 2
        if (staggeredLayoutManager.spanCount != targetSpan) {
            staggeredLayoutManager.spanCount = targetSpan
            ui.recyclerView.invalidateItemDecorations()
            ui.recyclerView.requestLayout()
        }
    }

    private val ui by lazy {
        ClipboardUi(context, theme).apply {
            recyclerView.apply {
                layoutManager = staggeredLayoutManager
                adapter = this@ClipboardWindow.adapter
            }
            ItemTouchHelper(object : ItemTouchHelper.Callback() {
                override fun getMovementFlags(
                    recyclerView: RecyclerView,
                    viewHolder: RecyclerView.ViewHolder
                ): Int {
                    return makeMovementFlags(0, ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT)
                }

                override fun onMove(
                    recyclerView: RecyclerView,
                    viewHolder: RecyclerView.ViewHolder,
                    target: RecyclerView.ViewHolder
                ): Boolean {
                    return false
                }

                override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                    val entry = adapter.getEntryAt(viewHolder.bindingAdapterPosition) ?: return
                    service.lifecycleScope.launch {
                        ClipboardManager.delete(entry.id)
                        showUndoSnackbar(entry.id)
                    }
                }
            }).attachToRecyclerView(recyclerView)
            enableUi.enableButton.setOnClickListener {
                clipboardEnabledPref.setValue(true)
            }
            deleteAllButton.setOnClickListener {
                service.lifecycleScope.launch {
                    promptDeleteAll(ClipboardManager.haveUnpinned())
                }
            }
            addCategoryButton.setOnClickListener {
                showAddCategoryDialog()
            }
            syncButton.setOnClickListener {
                performManualSync()
            }
        }
    }

    override fun onCreateView(): View = ui.root

    private var promptMenu: PopupMenu? = null
private var categoryDialog: AlertDialog? = null

    private fun reloadEntries() {
        adapterSubmitJob?.cancel()
        adapterSubmitJob = service.lifecycleScope.launch {
            Pager(PagingConfig(pageSize = 16)) {
                ClipboardManager.allEntries(selectedCategory)
            }.flow.collect {
                adapter.submitData(it)
            }
        }
    }

    private fun refreshCategories() {
        service.lifecycleScope.launch {
            val categories = ClipboardManager.categories()
            ui.setCategories(
                categories,
                selectedCategory,
                onSelect = { newSelection ->
                    if (selectedCategory != newSelection) {
                        selectedCategory = newSelection
                        refreshCategories()
                        reloadEntries()
                    }
                },
                onLongPressCategory = { category -> showDeleteCategoryDialog(category) }
            )
        }
    }

    private fun showDeleteCategoryDialog(category: String) {
        // Confirmation dialog — no EditText, no IME conflict, default path is fine.
        val dialog = AlertDialog.Builder(context)
            .setTitle(R.string.clipboard_delete_category)
            .setMessage(context.getString(R.string.clipboard_delete_category_confirm, category))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                service.lifecycleScope.launch {
                    if (selectedCategory == category) {
                        selectedCategory = null
                    }
                    ClipboardManager.clearCategory(category)
                    adapter.refresh()
                    refreshCategories()
                    reloadEntries()
                }
            }
            .create()
        service.showDialog(dialog)
        categoryDialog = dialog
        dialog.setOnDismissListener {
            if (dialog === categoryDialog) categoryDialog = null
        }
    }

    private fun showAddCategoryDialog() {
        AppUtil.launchClipboardAddCategory(context)
    }

    private fun showCategoryMenu(entry: ClipboardEntry, anchor: View) {
        service.lifecycleScope.launch {
            val categories = ClipboardManager.categories()
            promptMenu?.dismiss()
            promptMenu = PopupMenu(context, anchor).apply {
                menu.item(R.string.clipboard_uncategorized) {
                    service.lifecycleScope.launch {
                        ClipboardManager.updateCategory(entry.id, "")
                        adapter.refresh()
                        refreshCategories()
                    }
                }
                categories.filter { it != entry.category }.forEach { category ->
                    menu.item(category) {
                        service.lifecycleScope.launch {
                            ClipboardManager.updateCategory(entry.id, category)
                            adapter.refresh()
                            refreshCategories()
                        }
                    }
                }
                setOnDismissListener {
                    if (it === promptMenu) promptMenu = null
                }
                show()
            }
        }
    }

    private fun promptDeleteAll(skipPinned: Boolean) {
        promptMenu?.dismiss()
        promptMenu = PopupMenu(context, ui.deleteAllButton).apply {
            menu.add(buildSpannedString {
                bold {
                    color(context.styledColorOrDefault(android.R.attr.colorAccent, theme.genericActiveForegroundColor)) {
                        append(context.getString(if (skipPinned) R.string.delete_all_except_pinned else R.string.delete_all_pinned_items))
                    }
                }
            }).isEnabled = false
            menu.add(android.R.string.cancel)
            menu.item(android.R.string.ok) {
                service.lifecycleScope.launch {
                    val ids = ClipboardManager.deleteAll(skipPinned)
                    showUndoSnackbar(*ids)
                }
            }
            setOnDismissListener {
                if (it === promptMenu) promptMenu = null
            }
            show()
        }
    }

    private val pendingDeleteIds = arrayListOf<Int>()

    @SuppressLint("RestrictedApi")
    private fun showUndoSnackbar(vararg id: Int) {
        id.forEach { pendingDeleteIds.add(it) }
        val str = context.resources.getString(R.string.num_items_deleted, pendingDeleteIds.size)
        snackbarInstance = Snackbar.make(snackbarCtx, ui.root, str, Snackbar.LENGTH_LONG)
            .setBackgroundTint(theme.popupBackgroundColor)
            .setTextColor(theme.popupTextColor)
            .setActionTextColor(theme.genericActiveBackgroundColor)
            .setAction(R.string.undo) {
                service.lifecycleScope.launch {
                    ClipboardManager.undoDelete(*pendingDeleteIds.toIntArray())
                    pendingDeleteIds.clear()
                }
            }
            .addCallback(object : Snackbar.Callback() {
                override fun onDismissed(transientBottomBar: Snackbar, event: Int) {
                    if (snackbarInstance === transientBottomBar) {
                        snackbarInstance = null
                    }
                    when (event) {
                        BaseCallback.DISMISS_EVENT_SWIPE,
                        BaseCallback.DISMISS_EVENT_MANUAL,
                        BaseCallback.DISMISS_EVENT_TIMEOUT -> {
                            service.lifecycleScope.launch {
                                ClipboardManager.realDelete()
                                pendingDeleteIds.clear()
                            }
                        }
                        BaseCallback.DISMISS_EVENT_ACTION,
                        BaseCallback.DISMISS_EVENT_CONSECUTIVE -> {
                            // user clicked "undo" or deleted more items which makes a new snackbar
                        }
                    }
                }
            }).apply {
                val hMargin = snackbarCtx.dp(24)
                val vMargin = snackbarCtx.dp(16)
                view.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                    leftMargin = hMargin
                    rightMargin = hMargin
                    bottomMargin = vMargin
                }
                ((view as FrameLayout).getChildAt(0) as SnackbarContentLayout).apply {
                    messageView.letterSpacing = 0f
                    actionView.letterSpacing = 0f
                }
                show()
            }
    }

    @SuppressLint("RestrictedApi")
    private fun showStatusSnackbar(message: String) {
        snackbarInstance?.dismiss()
        snackbarInstance = Snackbar.make(snackbarCtx, ui.root, message, Snackbar.LENGTH_SHORT)
            .setBackgroundTint(theme.popupBackgroundColor)
            .setTextColor(theme.popupTextColor)
            .addCallback(object : Snackbar.Callback() {
                override fun onDismissed(transientBottomBar: Snackbar, event: Int) {
                    if (snackbarInstance === transientBottomBar) {
                        snackbarInstance = null
                    }
                }
            }).apply {
                val hMargin = snackbarCtx.dp(24)
                val vMargin = snackbarCtx.dp(16)
                view.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                    leftMargin = hMargin
                    rightMargin = hMargin
                    bottomMargin = vMargin
                }
                ((view as FrameLayout).getChildAt(0) as SnackbarContentLayout).apply {
                    messageView.letterSpacing = 0f
                    actionView.letterSpacing = 0f
                }
                show()
            }
    }

    private fun performManualSync() {
        ui.syncButton.isEnabled = false
        service.lifecycleScope.launch {
            try {
                when (val outcome = SyncClipboardManager.syncNow()) {
                    is SyncClipboardManager.SyncOutcome.Pulled -> {
                        adapter.refresh()
                        showStatusSnackbar(context.getString(R.string.sync_clipboard_pulled))
                    }
                    is SyncClipboardManager.SyncOutcome.Pushed -> {
                        showStatusSnackbar(context.getString(R.string.sync_clipboard_pushed))
                    }
                    SyncClipboardManager.SyncOutcome.UpToDate -> {
                        showStatusSnackbar(context.getString(R.string.sync_clipboard_up_to_date))
                    }
                    is SyncClipboardManager.SyncOutcome.SkippedUnsupported -> {
                        showStatusSnackbar(
                            context.getString(R.string.sync_clipboard_unsupported_type, outcome.type)
                        )
                    }
                    SyncClipboardManager.SyncOutcome.NotConfigured -> {
                        showStatusSnackbar(context.getString(R.string.sync_clipboard_not_configured))
                    }
                    is SyncClipboardManager.SyncOutcome.Error -> {
                        showStatusSnackbar(
                            context.getString(R.string.sync_clipboard_error, outcome.message)
                        )
                    }
                }
            } finally {
                ui.syncButton.isEnabled = true
            }
        }
    }

    override fun onAttached() {
        val isEmpty = ClipboardManager.itemCount == 0
        val isListening = clipboardEnabledPref.getValue()
        val initialState = when {
            !isListening -> EnableListening
            isEmpty -> AddMore
            else -> Normal
        }
        stateMachine = ClipboardStateMachine.new(initialState, isEmpty, isListening) {
            ui.switchUiByState(it)
        }
        // manually switch to initial ui
        ui.switchUiByState(initialState)
        adapter.addLoadStateListener {
            val empty = it.append.endOfPaginationReached && adapter.itemCount < 1
            stateMachine.push(ClipboardDbUpdated, ClipboardDbEmpty to empty)
        }
        val entityEnabled = clipboardEntityRecognitionPref.getValue()
        if (adapter.entityRecognitionEnabled != entityEnabled) {
            adapter.entityRecognitionEnabled = entityEnabled
            adapter.notifyDataSetChanged()
        }
        applyColumnLayout(clipboardSingleColumnPref.getValue())
        reloadEntries()
        refreshCategories()
        clipboardEnabledPref.registerOnChangeListener(clipboardEnabledListener)
        clipboardSingleColumnPref.registerOnChangeListener(clipboardSingleColumnListener)
        val syncEnabled = isListening && prefs.syncClipboardEnabled.getValue()
        ui.syncButton.isVisible = syncEnabled
        if (syncEnabled) {
            service.lifecycleScope.launch {
                val outcome = SyncClipboardManager.pullIfEnabled()
                if (outcome is SyncClipboardManager.SyncOutcome.Pulled) {
                    adapter.refresh()
                }
            }
        }
    }

    override fun onDetached() {
        clipboardEnabledPref.unregisterOnChangeListener(clipboardEnabledListener)
        clipboardSingleColumnPref.unregisterOnChangeListener(clipboardSingleColumnListener)
        adapter.onDetached()
        adapterSubmitJob?.cancel()
        promptMenu?.dismiss()
        categoryDialog?.dismiss()
        snackbarInstance?.dismiss()
    }

    override val title: String by lazy {
        context.getString(R.string.clipboard)
    }

    override fun onCreateBarExtension(): View = ui.extension
}

