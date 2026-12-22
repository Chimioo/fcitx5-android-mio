/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface PhraseDao {
    @Insert
    suspend fun insert(entry: PhraseEntry): Long

    @Query("UPDATE ${PhraseEntry.TABLE_NAME} SET pinned=:pinned WHERE id=:id")
    suspend fun updatePinStatus(id: Int, pinned: Boolean)

    @Query("UPDATE ${PhraseEntry.TABLE_NAME} SET text=:text WHERE id=:id")
    suspend fun updateText(id: Int, text: String)

    @Query("UPDATE ${PhraseEntry.TABLE_NAME} SET category=:category WHERE id=:id")
    suspend fun updateCategory(id: Int, category: String)

    @Query("UPDATE ${PhraseEntry.TABLE_NAME} SET useCount=:useCount, lastUsedAt=:lastUsedAt, appAffinity=:appAffinity, timeBandMask=:timeBandMask WHERE id=:id")
    suspend fun updateUsage(id: Int, useCount: Int, lastUsedAt: Long, appAffinity: String, timeBandMask: Int)

    @Query("UPDATE ${PhraseEntry.TABLE_NAME} SET useCount=0, lastUsedAt=0, appAffinity='', timeBandMask=0")
    suspend fun resetLearnedUsage()

    @Query("UPDATE ${PhraseEntry.TABLE_NAME} SET category='' WHERE category=:category")
    suspend fun clearCategory(category: String)

    @Query("SELECT * FROM ${PhraseEntry.TABLE_NAME} WHERE id=:id LIMIT 1")
    suspend fun get(id: Int): PhraseEntry?

    @Query("SELECT * FROM ${PhraseEntry.TABLE_NAME} ORDER BY pinned DESC, useCount DESC, lastUsedAt DESC, timestamp DESC")
    suspend fun allEntriesOnce(): List<PhraseEntry>

    @Query("SELECT * FROM ${PhraseEntry.TABLE_NAME} ORDER BY pinned DESC, timestamp DESC")
    fun allEntriesFlow(): Flow<List<PhraseEntry>>

    @Query("SELECT * FROM ${PhraseEntry.TABLE_NAME} WHERE category=:category ORDER BY pinned DESC, timestamp DESC")
    fun entriesByCategoryFlow(category: String): Flow<List<PhraseEntry>>

    @Query("SELECT DISTINCT category FROM ${PhraseEntry.TABLE_NAME} WHERE category<>'' ORDER BY category COLLATE NOCASE ASC")
    fun categoriesFromEntriesFlow(): Flow<List<String>>

    @Query("SELECT name FROM ${PhraseCategory.TABLE_NAME} ORDER BY name COLLATE NOCASE ASC")
    fun categoriesFromTableFlow(): Flow<List<String>>

    @Query("DELETE FROM ${PhraseEntry.TABLE_NAME} WHERE id=:id")
    suspend fun deleteById(id: Int)

    @Query("DELETE FROM ${PhraseEntry.TABLE_NAME}")
    suspend fun deleteAll()

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCategory(category: PhraseCategory): Long

    @Query("DELETE FROM ${PhraseCategory.TABLE_NAME} WHERE name=:name")
    suspend fun deleteCategoryByName(name: String)
}
