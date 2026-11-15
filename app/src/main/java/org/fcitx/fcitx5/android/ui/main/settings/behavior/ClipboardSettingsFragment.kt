/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.behavior

import android.text.InputType
import androidx.lifecycle.lifecycleScope
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.clipboard.sync.SyncClipboardClient
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceFragment

class ClipboardSettingsFragment : ManagedPreferenceFragment(AppPrefs.getInstance().clipboard) {

    private val clipboardPrefs = AppPrefs.getInstance().clipboard
    private var testConnectionPref: Preference? = null

    private val syncToggleListener = ManagedPreference.OnChangeListener<Boolean> { _, _ ->
        updateTestConnectionEnabled()
    }

    override fun onPreferenceUiCreated(screen: PreferenceScreen) {
        screen.findPreference<EditTextPreference>(clipboardPrefs.syncClipboardServerUrl.key)?.apply {
            setOnBindEditTextListener { editText ->
                editText.hint = "http://192.168.1.100:5033"
                editText.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                editText.setSelection(editText.text?.length ?: 0)
            }
        }

        screen.findPreference<EditTextPreference>(clipboardPrefs.syncClipboardPassword.key)?.apply {
            setOnBindEditTextListener { editText ->
                editText.inputType =
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                editText.setSelection(editText.text?.length ?: 0)
            }
            summaryProvider = Preference.SummaryProvider<EditTextPreference> { pref ->
                if (pref.text.isNullOrEmpty()) {
                    getString(R.string.sync_clipboard_password_not_set)
                } else {
                    "••••••"
                }
            }
        }

        val testPref = Preference(requireContext()).apply {
            key = "sync_clipboard_test_connection"
            title = getString(R.string.sync_clipboard_test_connection)
            summary = getString(R.string.sync_clipboard_test_connection_summary)
            isPersistent = false
            setIconSpaceReserved(false)
            setOnPreferenceClickListener {
                runConnectionTest()
                true
            }
        }
        screen.addPreference(testPref)
        testConnectionPref = testPref
        updateTestConnectionEnabled()

        clipboardPrefs.clipboardListening.registerOnChangeListener(syncToggleListener)
        clipboardPrefs.syncClipboardEnabled.registerOnChangeListener(syncToggleListener)
    }

    override fun onDestroy() {
        clipboardPrefs.clipboardListening.unregisterOnChangeListener(syncToggleListener)
        clipboardPrefs.syncClipboardEnabled.unregisterOnChangeListener(syncToggleListener)
        super.onDestroy()
    }

    private fun updateTestConnectionEnabled() {
        testConnectionPref?.isEnabled =
            clipboardPrefs.clipboardListening.getValue() &&
                clipboardPrefs.syncClipboardEnabled.getValue()
    }

    private fun runConnectionTest() {
        val url = clipboardPrefs.syncClipboardServerUrl.getValue().trim()
        if (url.isEmpty()) {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.sync_clipboard_test_connection)
                .setMessage(R.string.sync_clipboard_not_configured)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        val config = SyncClipboardClient.Config(
            serverUrl = url,
            username = clipboardPrefs.syncClipboardUsername.getValue(),
            password = clipboardPrefs.syncClipboardPassword.getValue()
        )
        testConnectionPref?.isEnabled = false
        lifecycleScope.launch {
            val result = SyncClipboardClient.testConnection(config)
            if (!isAdded) return@launch
            updateTestConnectionEnabled()
            val message = result.fold(
                onSuccess = { profile ->
                    if (profile == null) {
                        getString(R.string.sync_clipboard_test_success_empty)
                    } else {
                        val preview = profile.text.take(80).let {
                            if (profile.text.length > 80) "$it…" else it
                        }
                        getString(
                            R.string.sync_clipboard_test_success_profile,
                            profile.type,
                            preview
                        )
                    }
                },
                onFailure = { e ->
                    getString(
                        R.string.sync_clipboard_test_failed,
                        e.message ?: e.javaClass.simpleName
                    )
                }
            )
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.sync_clipboard_test_connection)
                .setMessage(message)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
    }
}
