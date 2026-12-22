/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = PhraseEntry.TABLE_NAME)
data class PhraseEntry(
    @PrimaryKey(autoGenerate = true)
    val id: Int = 0,
    val text: String,
    val pinned: Boolean = false,
    @ColumnInfo(defaultValue = "")
    val category: String = "",
    @ColumnInfo(defaultValue = "0")
    val timestamp: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "0")
    val useCount: Int = 0,
    @ColumnInfo(defaultValue = "0")
    val lastUsedAt: Long = 0L,
    @ColumnInfo(defaultValue = "")
    val appAffinity: String = "",
    @ColumnInfo(defaultValue = "0")
    val timeBandMask: Int = 0,
) {
    companion object {
        const val TABLE_NAME = "phrase"
    }
}
