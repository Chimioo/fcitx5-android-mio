/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 * Modified by Chimioo (2026-12-24) under LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.ui.main

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.mikepenz.aboutlibraries.Libs
import com.mikepenz.aboutlibraries.entity.Library
import com.mikepenz.aboutlibraries.entity.License
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ui.common.PaddingPreferenceFragment
import org.fcitx.fcitx5.android.utils.addCategory
import org.fcitx.fcitx5.android.utils.addPreference

class LicensesFragment : PaddingPreferenceFragment() {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        lifecycleScope.launch {
            val libraries = withContext(Dispatchers.IO) {
                val jsonString = resources.openRawResource(R.raw.aboutlibraries)
                    .bufferedReader()
                    .use { it.readText() }
                Libs.Builder()
                    .withJson(jsonString)
                    .build()
                    .libraries
                    .sortedBy {
                        if (it.tag == "native") it.uniqueId.uppercase() else it.uniqueId.lowercase()
                    }
            }
            if (!isAdded) return@launch
            preferenceScreen = preferenceManager.createPreferenceScreen(requireContext()).apply {
                addCategory(R.string.bundled_licenses) {
                    isIconSpaceReserved = false
                    LicenseTextProvider.bundledLicenses.forEach { bundled ->
                        addPreference(
                            title = bundled.spdxId,
                            summary = bundled.name
                        ) {
                            showLicenseTextDialog(
                                title = bundled.spdxId,
                                text = LicenseTextProvider.loadText(requireContext(), bundled.rawResId),
                                onlineUrl = bundled.url,
                            )
                        }
                    }
                }
                addCategory(R.string.licenses_of_third_party_libraries) {
                    isIconSpaceReserved = false
                    libraries.forEach { lib ->
                        addPreference(
                            title = "${lib.uniqueId}:${lib.artifactVersion}",
                            summary = lib.licenses.joinToString { l -> l.spdxId ?: l.name }
                        ) {
                            showLicenseDialog(lib)
                        }
                    }
                }
            }
        }
    }

    private fun showLicenseDialog(library: Library): Boolean {
        val licenses = library.licenses
        when (licenses.size) {
            0 -> {}
            1 -> showLicenseContent(library, licenses.first())
            else -> {
                val licenseArray = licenses.toTypedArray()
                val licenseNames = licenseArray.map { it.spdxId ?: it.name }.toTypedArray()
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(library.uniqueId)
                    .setItems(licenseNames) { _, idx ->
                        showLicenseContent(library, licenseArray[idx])
                    }
                    .setPositiveButton(android.R.string.cancel, null)
                    .show()
            }
        }
        return true
    }

    private fun showLicenseContent(library: Library, license: License) {
        val text = buildString {
            append(LicenseTextProvider.formatLibraryHeader(library, license))
            append(LicenseTextProvider.loadLicenseTextOrFallback(requireContext(), license))
        }
        showLicenseTextDialog(
            title = "${library.uniqueId} (${license.spdxId ?: license.name})",
            text = text,
            onlineUrl = license.url,
        )
    }

    private fun showLicenseTextDialog(title: String, text: String, onlineUrl: String?) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(title)
            .setView(LicenseTextProvider.createScrollableTextView(requireContext(), text))
            .apply {
                if (!onlineUrl.isNullOrBlank()) {
                    setNeutralButton(R.string.open_online) { _, _ ->
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(onlineUrl)))
                    }
                }
            }
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

}

