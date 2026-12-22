/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.phrase.PhraseManager
import org.fcitx.fcitx5.android.databinding.ActivityPhraseEditBinding
import org.fcitx.fcitx5.android.utils.inputMethodManager
import org.fcitx.fcitx5.android.utils.str

class PhraseEditActivity : Activity() {

    private val scope: CoroutineScope = MainScope()

    private lateinit var editText: EditText

    private var entryId: Int = -1
    private var defaultCategory: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.attributes.gravity = Gravity.TOP
        val binding = ActivityPhraseEditBinding.inflate(layoutInflater).apply {
            editText = phraseEditText
            phraseEditCancel.setOnClickListener { finish() }
            phraseEditOk.setOnClickListener { finishEditing() }
        }
        setContentView(binding.root)
        inputMethodManager.showSoftInput(editText, InputMethodManager.SHOW_IMPLICIT)
        processIntent(intent)
    }

    private fun finishEditing() {
        val str = editText.str
        if (str.isNotBlank()) {
            scope.launch {
                if (entryId >= 0) {
                    PhraseManager.updateText(entryId, str)
                } else {
                    PhraseManager.insert(str, category = defaultCategory)
                }
            }
        }
        finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        processIntent(intent)
    }

    private fun processIntent(intent: Intent) {
        entryId = intent.getIntExtra(ENTRY_ID, -1)
        defaultCategory = intent.getStringExtra(CATEGORY) ?: ""
        if (entryId >= 0) {
            setTitle(R.string.edit_common_phrase)
            scope.launch {
                PhraseManager.get(entryId)?.let { entry ->
                    editText.setText(entry.text)
                    editText.setSelection(entry.text.length)
                }
            }
        } else {
            setTitle(R.string.add_common_phrase)
            editText.setText("")
        }
    }

    override fun onStop() {
        super.onStop()
        finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    companion object {
        const val ENTRY_ID = "id"
        const val CATEGORY = "category"
    }
}
