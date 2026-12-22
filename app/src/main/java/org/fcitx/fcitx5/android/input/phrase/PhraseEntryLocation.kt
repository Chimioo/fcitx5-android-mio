/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceEnum

enum class PhraseEntryLocation(override val stringRes: Int) : ManagedPreferenceEnum {
    Toolbar(R.string.phrase_entry_toolbar),
    MoreMenu(R.string.phrase_entry_more_menu)
}
