/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import android.content.ClipData
import android.view.View
import android.widget.PopupMenu
import android.widget.Toast
import androidx.annotation.Keep
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.CapabilityFlag
import org.fcitx.fcitx5.android.core.CapabilityFlags
import org.fcitx.fcitx5.android.data.phrase.PhraseManager
import org.fcitx.fcitx5.android.data.phrase.db.PhraseEntry
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.input.dependency.theme
import org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow
import org.fcitx.fcitx5.android.input.wm.InputWindow
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.fcitx.fcitx5.android.utils.AppUtil
import org.fcitx.fcitx5.android.utils.clipboardManager
import org.fcitx.fcitx5.android.utils.item
import org.mechdancer.dependency.manager.must
import splitties.dimensions.dp
import splitties.views.dsl.core.withTheme

class PhraseWindow : InputWindow.ExtendedInputWindow<PhraseWindow>() {

    private val service: FcitxInputMethodService by manager.inputMethodService()
    private val windowManager: InputWindowManager by manager.must()
    private val theme by manager.theme()

    private val snackbarCtx by lazy {
        context.withTheme(R.style.InputViewSnackbarTheme)
    }
    private var snackbarInstance: Snackbar? = null
    private var categoryMenu: PopupMenu? = null

    private val prefs = AppPrefs.getInstance().commonPhrase
    private val phraseSingleColumnPref = prefs.phraseSingleColumn
    private val phraseReturnAfterInsert by prefs.phraseReturnAfterInsert
    private val entryRadius by ThemeManager.prefs.clipboardEntryRadius

    @Keep
    private val singleColumnListener = ManagedPreference.OnChangeListener<Boolean> { _, singleColumn ->
        applyColumnLayout(singleColumn)
    }

    private var selectedCategory: String? = null
    private var allCategories: List<String> = emptyList()
    private var entriesJob: Job? = null
    private var categoriesJob: Job? = null

    private val adapter: PhraseAdapter by lazy {
        object : PhraseAdapter(theme, context.dp(entryRadius.toFloat())) {
            override fun onInsert(entry: PhraseEntry) {
                service.commitText(entry.text)
                val info = service.currentInputEditorInfo
                val isSensitive = info != null &&
                    CapabilityFlags.fromEditorInfo(info).has(CapabilityFlag.PasswordOrSensitive)
                if (!isSensitive) {
                    val appPkg = info?.packageName.orEmpty()
                    service.lifecycleScope.launch {
                        PhraseManager.recordUsage(entry.id, appPkg)
                    }
                }
                if (phraseReturnAfterInsert) windowManager.attachWindow(KeyboardWindow)
            }

            override fun onPin(id: Int) {
                service.lifecycleScope.launch { PhraseManager.pin(id) }
            }

            override fun onUnpin(id: Int) {
                service.lifecycleScope.launch { PhraseManager.unpin(id) }
            }

            override fun onCategory(entry: PhraseEntry, anchor: View) {
                showCategoryMenu(entry, anchor)
            }

            override fun onEdit(id: Int) {
                AppUtil.launchPhraseEdit(context, id)
            }

            override fun onCopy(entry: PhraseEntry) {
                context.clipboardManager.setPrimaryClip(ClipData.newPlainText("", entry.text))
                Toast.makeText(context, R.string.phrase_copied, Toast.LENGTH_SHORT).show()
            }

            override fun onDelete(entry: PhraseEntry) {
                deleteWithUndo(entry)
            }
        }
    }

    private val staggeredLayoutManager by lazy {
        StaggeredGridLayoutManager(
            if (phraseSingleColumnPref.getValue()) 1 else 2,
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
        PhraseUi(context, theme).apply {
            recyclerView.apply {
                layoutManager = staggeredLayoutManager
                adapter = this@PhraseWindow.adapter
            }
            ItemTouchHelper(object : ItemTouchHelper.Callback() {
                override fun getMovementFlags(
                    recyclerView: RecyclerView,
                    viewHolder: RecyclerView.ViewHolder
                ): Int = makeMovementFlags(0, ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT)

                override fun onMove(
                    recyclerView: RecyclerView,
                    viewHolder: RecyclerView.ViewHolder,
                    target: RecyclerView.ViewHolder
                ): Boolean = false

                override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                    val entry = adapter.getEntryAt(viewHolder.bindingAdapterPosition)
                    deleteWithUndo(entry)
                }
            }).attachToRecyclerView(recyclerView)

            addPhraseButton.setOnClickListener {
                val category = selectedCategory?.takeIf { it.isNotEmpty() } ?: ""
                AppUtil.launchPhraseEdit(context, -1, category)
            }

            settingsButton.setOnClickListener {
                AppUtil.launchMainToCommonPhrase(context)
            }
        }
    }

    private fun deleteWithUndo(entry: PhraseEntry) {
        service.lifecycleScope.launch {
            PhraseManager.delete(entry.id)
            showUndoSnackbar(entry)
        }
    }

    private fun showUndoSnackbar(entry: PhraseEntry) {
        snackbarInstance?.dismiss()
        snackbarInstance = Snackbar.make(
            snackbarCtx,
            ui.root,
            context.getString(R.string.num_items_deleted, 1),
            Snackbar.LENGTH_LONG
        ).setAction(R.string.undo) {
            service.lifecycleScope.launch {
                PhraseManager.insert(
                    text = entry.text,
                    category = entry.category,
                    pinned = entry.pinned,
                    timestamp = entry.timestamp
                )
            }
        }.apply {
            show()
        }
    }

    private fun showCategoryMenu(entry: PhraseEntry, anchor: View) {
        categoryMenu?.dismiss()
        val popup = PopupMenu(context, anchor)
        val menu = popup.menu
        menu.item(context.getString(R.string.clipboard_uncategorized)) {
            service.lifecycleScope.launch { PhraseManager.updateCategory(entry.id, "") }
        }
        allCategories.forEach { cat ->
            menu.item(cat) {
                service.lifecycleScope.launch { PhraseManager.updateCategory(entry.id, cat) }
            }
        }
        menu.item("+ " + context.getString(R.string.clipboard_add_category)) {
            AppUtil.launchPhraseAddCategory(context)
        }
        popup.setOnDismissListener {
            if (it === categoryMenu) categoryMenu = null
        }
        categoryMenu = popup
        popup.show()
    }

    private fun observeEntries() {
        entriesJob?.cancel()
        entriesJob = service.lifecycleScope.launch {
            PhraseManager.entriesFlow(selectedCategory).collect { list ->
                adapter.submitList(list)
                ui.setEmpty(list.isEmpty())
            }
        }
    }

    private fun refreshCategoryChips() {
        ui.setCategories(
            categories = allCategories,
            selectedCategory = selectedCategory,
            onSelect = { category ->
                if (selectedCategory != category) {
                    selectedCategory = category
                    refreshCategoryChips()
                    observeEntries()
                }
            },
            onLongPressCategory = { category ->
                service.lifecycleScope.launch {
                    PhraseManager.deleteCategory(category)
                    if (selectedCategory == category) {
                        selectedCategory = null
                        observeEntries()
                    }
                }
            }
        )
    }

    override fun onCreateView(): View = ui.root

    override fun onCreateBarExtension(): View = ui.extension

    override fun onAttached() {
        applyColumnLayout(phraseSingleColumnPref.getValue())
        phraseSingleColumnPref.registerOnChangeListener(singleColumnListener)
        categoriesJob = service.lifecycleScope.launch {
            PhraseManager.categoriesFlow().collect { categories ->
                allCategories = categories
                if (selectedCategory != null && selectedCategory != "" && selectedCategory !in categories) {
                    selectedCategory = null
                    observeEntries()
                }
                refreshCategoryChips()
            }
        }
        refreshCategoryChips()
        observeEntries()
    }

    override fun onDetached() {
        phraseSingleColumnPref.unregisterOnChangeListener(singleColumnListener)
        categoriesJob?.cancel()
        categoriesJob = null
        entriesJob?.cancel()
        entriesJob = null
        adapter.onDetached()
        categoryMenu?.dismiss()
        categoryMenu = null
        snackbarInstance?.dismiss()
        snackbarInstance = null
    }

    override val title: String by lazy {
        context.getString(R.string.common_phrase)
    }
}
