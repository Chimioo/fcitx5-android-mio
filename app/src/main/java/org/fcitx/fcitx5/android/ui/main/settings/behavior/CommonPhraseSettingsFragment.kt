/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.behavior

import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceScreen
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.phrase.PhraseManager
import org.fcitx.fcitx5.android.data.phrase.db.PhraseEntry
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceFragment
import splitties.dimensions.dp

class CommonPhraseSettingsFragment :
    ManagedPreferenceFragment(AppPrefs.getInstance().commonPhrase) {

    private lateinit var phrasesCategory: PreferenceCategory
    private val entryPreferences = mutableListOf<Preference>()

    override fun onPreferenceUiCreated(screen: PreferenceScreen) {
        val ctx = screen.context
        phrasesCategory = PreferenceCategory(ctx).apply {
            title = getString(R.string.common_phrase_list)
            isIconSpaceReserved = false
        }
        screen.addPreference(phrasesCategory)

        val addPref = Preference(ctx).apply {
            key = "add_common_phrase"
            title = getString(R.string.add_common_phrase)
            setIcon(R.drawable.ic_baseline_plus_24)
            isPersistent = false
            setOnPreferenceClickListener {
                showAddDialog()
                true
            }
        }
        phrasesCategory.addPreference(addPref)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch {
            PhraseManager.entriesFlow(null).collect { entries ->
                renderEntries(entries)
            }
        }
    }

    private fun renderEntries(entries: List<PhraseEntry>) {
        if (!::phrasesCategory.isInitialized) return
        entryPreferences.forEach { phrasesCategory.removePreference(it) }
        entryPreferences.clear()

        val ctx = requireContext()
        entries.forEach { entry ->
            val pref = Preference(ctx).apply {
                isPersistent = false
                isIconSpaceReserved = false
                title = entry.text
                val summaryParts = buildList {
                    if (entry.pinned) add(getString(R.string.pin))
                    if (entry.category.isNotEmpty()) add(entry.category)
                }
                if (summaryParts.isNotEmpty()) {
                    summary = summaryParts.joinToString(" · ")
                }
                setOnPreferenceClickListener {
                    showEditDialog(entry)
                    true
                }
            }
            phrasesCategory.addPreference(pref)
            entryPreferences.add(pref)
        }
    }

    private fun showAddDialog() {
        val ctx = requireContext()
        val pad = ctx.dp(20)
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, ctx.dp(8), pad, 0)
        }
        val textInput = EditText(ctx).apply {
            hint = getString(R.string.common_phrase_text_hint)
            minLines = 2
            maxLines = 6
        }
        val categoryInput = EditText(ctx).apply {
            hint = getString(R.string.clipboard_category)
            setSingleLine()
        }
        container.addView(textInput)
        container.addView(categoryInput)

        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.add_common_phrase)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val text = textInput.text?.toString() ?: ""
                val category = categoryInput.text?.toString()?.trim() ?: ""
                if (text.isNotBlank()) {
                    lifecycleScope.launch {
                        if (category.isNotEmpty()) {
                            PhraseManager.addCategory(category)
                        }
                        PhraseManager.insert(text, category = category)
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showEditDialog(entry: PhraseEntry) {
        val ctx = requireContext()
        val pad = ctx.dp(20)
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, ctx.dp(8), pad, 0)
        }
        val textInput = EditText(ctx).apply {
            setText(entry.text)
            setSelection(entry.text.length)
            hint = getString(R.string.common_phrase_text_hint)
            minLines = 2
            maxLines = 6
        }
        val categoryInput = EditText(ctx).apply {
            setText(entry.category)
            hint = getString(R.string.clipboard_category)
            setSingleLine()
        }
        container.addView(textInput)
        container.addView(categoryInput)

        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.edit_common_phrase)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val newText = textInput.text?.toString() ?: ""
                val newCategory = categoryInput.text?.toString()?.trim() ?: ""
                if (newText.isNotBlank()) {
                    lifecycleScope.launch {
                        if (newText != entry.text) {
                            PhraseManager.updateText(entry.id, newText)
                        }
                        if (newCategory != entry.category) {
                            PhraseManager.updateCategory(entry.id, newCategory)
                        }
                    }
                }
            }
            .setNeutralButton(if (entry.pinned) R.string.unpin else R.string.pin) { _, _ ->
                lifecycleScope.launch {
                    if (entry.pinned) PhraseManager.unpin(entry.id)
                    else PhraseManager.pin(entry.id)
                }
            }
            .setNegativeButton(R.string.delete) { _, _ ->
                lifecycleScope.launch {
                    PhraseManager.delete(entry.id)
                }
            }
            .show()
    }
}
