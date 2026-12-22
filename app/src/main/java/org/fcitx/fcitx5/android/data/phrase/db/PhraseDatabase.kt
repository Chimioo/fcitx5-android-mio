/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.db

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [PhraseEntry::class, PhraseCategory::class],
    version = 2
)
abstract class PhraseDatabase : RoomDatabase() {
    abstract fun phraseDao(): PhraseDao
}
