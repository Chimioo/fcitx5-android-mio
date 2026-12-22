/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToStream
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.clipboard.ClipboardManager
import org.fcitx.fcitx5.android.data.clipboard.CompatDbExporter
import org.fcitx.fcitx5.android.data.phrase.PhraseManager
import org.fcitx.fcitx5.android.learning.LearningFeature
import org.fcitx.fcitx5.android.utils.Const
import org.fcitx.fcitx5.android.utils.appContext
import org.fcitx.fcitx5.android.utils.errorRuntime
import org.fcitx.fcitx5.android.utils.extract
import org.fcitx.fcitx5.android.utils.versionCodeCompat
import org.fcitx.fcitx5.android.utils.withTempDir
import timber.log.Timber
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

object UserDataManager {

    private val json = Json { prettyPrint = true }

    @Serializable
    data class Metadata(
        val packageName: String,
        val versionCode: Long,
        val versionName: String,
        val exportTime: Long
    )

    private fun writeFileTree(srcDir: File, destPrefix: String, dest: ZipOutputStream) {
        writeFileTreeFiltered(srcDir, destPrefix, dest, ::allowAll)
    }

    private fun writeFileTreeFiltered(
        srcDir: File,
        destPrefix: String,
        dest: ZipOutputStream,
        fileFilter: (File) -> Boolean
    ) {
        dest.putNextEntry(ZipEntry("$destPrefix/"))
        srcDir.walkTopDown().forEach { f ->
            val related = f.relativeTo(srcDir)
            if (related.path != "" && fileFilter(f)) {
                if (f.isDirectory) {
                    dest.putNextEntry(ZipEntry("$destPrefix/${related.path}/"))
                } else if (f.isFile) {
                    dest.putNextEntry(ZipEntry("$destPrefix/${related.path}"))
                    f.inputStream().use { it.copyTo(dest) }
                }
            }
        }
    }

    private fun allowAll(f: File) = true

    private fun writeFile(zipEntry: String, source: File, dest: ZipOutputStream) {
        dest.putNextEntry(ZipEntry(zipEntry))
        source.inputStream().use { it.copyTo(dest) }
        dest.closeEntry()
    }

    private val sharedPrefsDir = File(appContext.applicationInfo.dataDir, "shared_prefs")
    private val dataBasesDir = File(appContext.applicationInfo.dataDir, "databases")
    private val externalDir = appContext.getExternalFilesDir(null) ?: appContext.filesDir
    private val recentlyUsedDir = appContext.filesDir.resolve(RecentlyUsed.DIR_NAME)
    private val clipboardDb = File(dataBasesDir, "clbdb")
    private val clipboardDbTemp = File(appContext.cacheDir, "clbdb_export_temp")
    private const val CLIPBOARD_DB_ENTRY = "databases/clbdb"

    @OptIn(ExperimentalSerializationApi::class)
    fun export(
        dest: OutputStream,
        timestamp: Long = System.currentTimeMillis(),
        v5Compat: Boolean = false
    ) = runCatching {
        // Flush Room WAL journals so exported SQLite files contain all recent commits.
        ClipboardManager.checkpoint()
        PhraseManager.checkpoint()
        ZipOutputStream(dest.buffered()).use { zipStream ->
            // shared_prefs
            writeFileTree(sharedPrefsDir, "shared_prefs", zipStream)
            // databases: every db file under databases/ goes in, but `clbdb`
            // is replaced by a v5-schema copy when v5Compat is requested so
            // the resulting zip is directly importable by the upstream v5
            // build. clipboard_category rows are intentionally dropped in
            // that case.
            writeFileTreeFiltered(dataBasesDir, "databases", zipStream) { f ->
                val isClbWal = v5Compat && (
                    f.name == "${clipboardDb.name}-wal" ||
                        f.name == "${clipboardDb.name}-shm"
                    )
                val isPhraseDb = v5Compat && (
                    f.name == "phrasedb" ||
                        f.name == "phrasedb-wal" ||
                        f.name == "phrasedb-shm"
                    )
                f.name != clipboardDb.name && !isClbWal && !isPhraseDb
            }
            if (clipboardDb.exists()) {
                if (v5Compat) {
                    CompatDbExporter.buildV5Compat(clipboardDb, clipboardDbTemp)
                    writeFile(CLIPBOARD_DB_ENTRY, clipboardDbTemp, zipStream)
                    clipboardDbTemp.delete()
                } else {
                    writeFile(CLIPBOARD_DB_ENTRY, clipboardDb, zipStream)
                }
            }
            // external
            if (v5Compat) {
                val historySwap = LearningFeature.prepareV5CompatHistory(externalDir, appContext.cacheDir)
                writeFileTreeFiltered(externalDir, "external", zipStream) { f ->
                    LearningFeature.shouldExportExternalFile(f, v5Compat = true) &&
                        (historySwap == null || f.absolutePath != historySwap.first.absolutePath)
                }
                if (historySwap != null) {
                    writeFile("external/data/pinyin/user.history", historySwap.second, zipStream)
                    historySwap.second.delete()
                }
            } else {
                writeFileTree(externalDir, "external", zipStream)
            }
            // recently_used moved to SharedPreference and shoud not be exported
            // metadata
            zipStream.putNextEntry(ZipEntry("metadata.json"))
            val pkgInfo = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
            val metadata = Metadata(
                pkgInfo.packageName,
                pkgInfo.versionCodeCompat,
                Const.versionName,
                timestamp
            )
            json.encodeToStream(metadata, zipStream)
            zipStream.closeEntry()
        }
    }

    private fun copyDir(source: File, target: File) {
        val exists = source.exists()
        val isDir = source.isDirectory
        if (exists && isDir) {
            source.copyRecursively(target, overwrite = true)
        } else {
            Timber.w("Cannot import user data: path='${source.path}', exists=$exists, isDir=$isDir")
        }
    }

    fun import(src: InputStream) = runCatching {
        ZipInputStream(src).use { zipStream ->
            withTempDir { tempDir ->
                val extracted = zipStream.extract(tempDir)
                val metadataFile = extracted.find { it.name == "metadata.json" }
                    ?: errorRuntime(R.string.exception_user_data_metadata)
                val metadata = json.decodeFromString<Metadata>(metadataFile.readText())
                if (metadata.packageName != BuildConfig.APPLICATION_ID)
                    errorRuntime(R.string.exception_user_data_package_name_mismatch)
                copyDir(File(tempDir, "shared_prefs"), sharedPrefsDir)
                val importedDbs = File(tempDir, "databases")
                // Remove stale local WAL/SHM files when archive carries base DBs without WAL.
                for (dbName in arrayOf("clbdb", "phrasedb")) {
                    if (File(importedDbs, dbName).exists()) {
                        for (suffix in arrayOf("-wal", "-shm")) {
                            if (!File(importedDbs, dbName + suffix).exists()) {
                                File(dataBasesDir, dbName + suffix).delete()
                            }
                        }
                    }
                }
                copyDir(importedDbs, dataBasesDir)
                val importedExternal = File(tempDir, "external")
                LearningFeature.cleanupAfterImport(importedExternal, externalDir)
                copyDir(importedExternal, externalDir)
                // keep importing recently_used for backwords compatibility
                copyDir(File(tempDir, "recently_used"), recentlyUsedDir)
                metadata
            }
        }
    }
}