/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase

import android.content.Context
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import org.fcitx.fcitx5.android.data.phrase.db.PhraseCategory
import org.fcitx.fcitx5.android.data.phrase.db.PhraseDao
import org.fcitx.fcitx5.android.data.phrase.db.PhraseDatabase
import org.fcitx.fcitx5.android.data.phrase.db.PhraseEntry
import java.util.Calendar
import kotlin.math.exp
import kotlin.math.ln

object PhraseManager {
    private lateinit var db: PhraseDatabase
    private lateinit var dao: PhraseDao

    private val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE ${PhraseEntry.TABLE_NAME} ADD COLUMN useCount INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE ${PhraseEntry.TABLE_NAME} ADD COLUMN lastUsedAt INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE ${PhraseEntry.TABLE_NAME} ADD COLUMN appAffinity TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE ${PhraseEntry.TABLE_NAME} ADD COLUMN timeBandMask INTEGER NOT NULL DEFAULT 0")
        }
    }

    fun init(context: Context) {
        db = Room
            .databaseBuilder(context, PhraseDatabase::class.java, "phrasedb")
            .addMigrations(MIGRATION_1_2)
            .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
            .build()
        dao = db.phraseDao()
    }

    fun isInitialized(): Boolean = ::dao.isInitialized

    fun entriesFlow(category: String? = null): Flow<List<PhraseEntry>> =
        if (category == null) {
            dao.allEntriesFlow()
        } else {
            dao.entriesByCategoryFlow(category)
        }

    fun categoriesFlow(): Flow<List<String>> =
        combine(dao.categoriesFromTableFlow(), dao.categoriesFromEntriesFlow()) { fromTable, fromEntries ->
            (fromTable + fromEntries).distinct().sortedBy { it.lowercase() }
        }

    suspend fun get(id: Int): PhraseEntry? = dao.get(id)

    suspend fun insert(
        text: String,
        category: String = "",
        pinned: Boolean = false,
        timestamp: Long = System.currentTimeMillis(),
        timeBandMask: Int = 0,
    ): Long = dao.insert(
        PhraseEntry(
            text = text,
            pinned = pinned,
            category = category,
            timestamp = timestamp,
            timeBandMask = timeBandMask and 0xFF,
        )
    )

    suspend fun recordUsage(
        id: Int,
        appPkg: String,
        nowMs: Long = System.currentTimeMillis(),
        extraTimeBandMask: Int = 0,
    ) {
        if (!isInitialized()) return
        val entry = dao.get(id) ?: return
        val pkg = appPkg.trim()
        val apps = entry.appAffinity
            .split('|')
            .filter { it.isNotBlank() }
            .toMutableList()
        if (pkg.isNotEmpty()) {
            apps.remove(pkg)
            apps.add(0, pkg)
            while (apps.size > 4) apps.removeLast()
        }
        val updatedMask =
            (entry.timeBandMask and 0xFF) or
                (extraTimeBandMask and 0xFF) or
                (1 shl computeTimeBand(nowMs))
        dao.updateUsage(
            id = id,
            useCount = (entry.useCount + 1).coerceAtMost(100_000),
            lastUsedAt = nowMs,
            appAffinity = apps.joinToString("|"),
            timeBandMask = updatedMask,
        )
    }

    /**
     * 8-band circadian bucket (0..7): (weekend ? 4 : 0) + quarterOfDay
     * Mirrors C++ PinyinUserTwin::computeTimeBand.
     */
    internal fun computeTimeBand(nowMs: Long): Int {
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val dow = cal.get(Calendar.DAY_OF_WEEK)
        val isWeekend = dow == Calendar.SATURDAY || dow == Calendar.SUNDAY
        val h = cal.get(Calendar.HOUR_OF_DAY)
        val q = when (h) {
            in 5..8 -> 0
            in 9..12 -> 1
            in 13..18 -> 2
            else -> 3
        }
        return (if (isWeekend) 4 else 0) + q
    }

    /**
     * Suggests up to [limit] contextually relevant user phrases for zero-keystroke surfacing,
     * ranking by app affinity, frecency, and pin status.
     */
    suspend fun suggestForContext(
        appPkg: String,
        limit: Int = 3,
        nowMs: Long = System.currentTimeMillis(),
    ): List<PhraseEntry> {
        if (!isInitialized() || limit <= 0) return emptyList()
        val all = dao.allEntriesOnce()
        if (all.isEmpty()) return emptyList()
        return rankEntriesForContext(all, appPkg, limit, nowMs)
    }

    internal fun rankEntriesForContext(
        entries: List<PhraseEntry>,
        appPkg: String,
        limit: Int,
        nowMs: Long = System.currentTimeMillis(),
    ): List<PhraseEntry> {
        if (entries.isEmpty() || limit <= 0) return emptyList()
        val pkg = appPkg.trim()
        val curBandBit = 1 shl computeTimeBand(nowMs)
        val tauMs = 7.0 * 24.0 * 3600.0 * 1000.0
        return entries
            .asSequence()
            .filter { it.text.isNotBlank() && it.text.length <= 28 && (it.useCount > 0 || it.pinned) }
            .map { e ->
                var score = 0f
                if (e.pinned) score += 1.25f
                if (e.useCount > 0) score += 0.85f * ln(e.useCount + 1.0).toFloat()
                if (e.lastUsedAt > 0L) {
                    val ageMs = (nowMs - e.lastUsedAt).coerceAtLeast(0L)
                    score += 1.15f * exp(-ageMs.toDouble() / tauMs).toFloat()
                }
                if (pkg.isNotEmpty() && e.appAffinity.split('|').any { it == pkg }) {
                    score += 2.20f
                }
                val mask = e.timeBandMask and 0xFF
                if ((mask and curBandBit) != 0) {
                    val activeBands = Integer.bitCount(mask)
                    score += if (activeBands <= 3) 1.15f else 0.55f
                }
                e to score
            }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
            .toList()
    }

    suspend fun updateText(id: Int, text: String) {
        dao.updateText(id, text)
    }

    suspend fun pin(id: Int) {
        dao.updatePinStatus(id, true)
    }

    suspend fun unpin(id: Int) {
        dao.updatePinStatus(id, false)
    }

    suspend fun updateCategory(id: Int, category: String) {
        if (category.isNotEmpty()) {
            dao.insertCategory(PhraseCategory(category))
        }
        dao.updateCategory(id, category)
    }

    suspend fun addCategory(name: String) {
        if (name.isNotBlank()) {
            dao.insertCategory(PhraseCategory(name.trim()))
        }
    }

    suspend fun deleteCategory(name: String) {
        db.withTransaction {
            dao.clearCategory(name)
            dao.deleteCategoryByName(name)
        }
    }

    suspend fun delete(id: Int) {
        dao.deleteById(id)
    }

    suspend fun deleteAll() {
        dao.deleteAll()
    }

    suspend fun resetLearnedUsage() {
        if (!isInitialized()) return
        dao.resetLearnedUsage()
    }

    fun checkpoint() {
        if (!::db.isInitialized) return
        runCatching {
            db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").close()
        }
    }
}
