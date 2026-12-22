/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.learning

import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceCategory

/**
 * Learning-only preferences stored in the existing default SharedPreferences
 * keys so upgrades keep user choices intact without migration.
 */
object LearningPrefs {
    class Category : ManagedPreferenceCategory(
        R.string.learning_dashboard,
        AppPrefs.getInstance().sharedPreferences,
    ) {
        val rerankIndicator = switch(
            R.string.candidate_rerank_indicator,
            "candidate_rerank_indicator",
            true,
            summary = R.string.candidate_rerank_indicator_summary,
        )

        val rerankConversationContext = switch(
            R.string.candidate_rerank_conversation_context,
            "candidate_rerank_conversation_context",
            true,
            summary = R.string.candidate_rerank_conversation_context_summary,
        )

        val tapToRevert = switch(
            R.string.tap_to_revert,
            "tap_to_revert",
            true,
            summary = R.string.tap_to_revert_summary,
        )
    }

    @Volatile
    private var cached: Category? = null

    fun get(): Category = cached ?: synchronized(this) {
        cached ?: Category().also {
            AppPrefs.getInstance().registerExternalCategory(it)
            cached = it
        }
    }
}
