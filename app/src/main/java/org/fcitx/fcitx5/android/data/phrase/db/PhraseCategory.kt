/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.db

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = PhraseCategory.TABLE_NAME)
data class PhraseCategory(
    @PrimaryKey
    val name: String
) {
    companion object {
        const val TABLE_NAME = "phrase_category"
    }
}
