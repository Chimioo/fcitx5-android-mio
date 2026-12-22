/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2024-2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.ui.main.settings.behavior

import androidx.preference.PreferenceScreen
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceFragment
import org.fcitx.fcitx5.android.learning.LearningFeature
import org.fcitx.fcitx5.android.utils.addPreference

class CandidatesSettingsFragment : ManagedPreferenceFragment(AppPrefs.getInstance().candidates) {

    override fun onPreferenceUiCreated(screen: PreferenceScreen) {
        LearningFeature.dashboardEntry(requireContext())?.let { entry ->
            screen.addPreference(
                title = entry.title,
                summary = entry.summary,
                onClick = { entry.open(requireContext()) }
            )
        }
    }
}
