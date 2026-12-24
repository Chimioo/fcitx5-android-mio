/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Chimioo
 */
package org.fcitx.fcitx5.android.ui.main

import android.content.Context
import android.graphics.Typeface
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.RawRes
import com.mikepenz.aboutlibraries.entity.Library
import com.mikepenz.aboutlibraries.entity.License
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.utils.Const
import splitties.dimensions.dp

object LicenseTextProvider {

    data class BundledLicense(
        val spdxId: String,
        val name: String,
        @RawRes val rawResId: Int,
        val url: String,
    )

    val bundledLicenses: List<BundledLicense> = listOf(
        BundledLicense(
            spdxId = "LGPL-2.1-or-later",
            name = "GNU Lesser General Public License v2.1 or later",
            rawResId = R.raw.license_lgpl_2_1,
            url = Const.licenseUrl,
        ),
        BundledLicense(
            spdxId = "GPL-2.0-or-later",
            name = "GNU General Public License v2.0 or later",
            rawResId = R.raw.license_gpl_2_0,
            url = "https://www.gnu.org/licenses/old-licenses/gpl-2.0",
        ),
        BundledLicense(
            spdxId = "Apache-2.0",
            name = "Apache License 2.0",
            rawResId = R.raw.license_apache_2_0,
            url = "https://spdx.org/licenses/Apache-2.0.html",
        ),
        BundledLicense(
            spdxId = "BSD-3-Clause",
            name = "BSD 3-Clause License",
            rawResId = R.raw.license_bsd_3_clause,
            url = "https://spdx.org/licenses/BSD-3-Clause.html",
        ),
        BundledLicense(
            spdxId = "BSL-1.0",
            name = "Boost Software License 1.0",
            rawResId = R.raw.license_bsl_1_0,
            url = "https://spdx.org/licenses/BSL-1.0.html",
        ),
        BundledLicense(
            spdxId = "MIT",
            name = "MIT License",
            rawResId = R.raw.license_mit,
            url = "https://spdx.org/licenses/MIT.html",
        ),
        BundledLicense(
            spdxId = "WTFPL",
            name = "Do What The F*ck You Want To Public License",
            rawResId = R.raw.license_wtfpl,
            url = "https://spdx.org/licenses/WTFPL.html",
        ),
    )

    @RawRes
    fun rawResForSpdx(spdxId: String?): Int? = when (spdxId?.trim()) {
        "LGPL-2.1-or-later", "LGPL-2.1-only", "LGPL-2.1" -> R.raw.license_lgpl_2_1
        "GPL-2.0-or-later", "GPL-2.0-only", "GPL-2.0" -> R.raw.license_gpl_2_0
        "Apache-2.0" -> R.raw.license_apache_2_0
        "BSD-3-Clause" -> R.raw.license_bsd_3_clause
        "BSL-1.0" -> R.raw.license_bsl_1_0
        "MIT" -> R.raw.license_mit
        "WTFPL" -> R.raw.license_wtfpl
        else -> null
    }

    fun loadText(context: Context, @RawRes rawResId: Int): String =
        context.resources.openRawResource(rawResId).bufferedReader().use { it.readText() }

    fun loadLicenseText(context: Context, license: License): String? {
        license.licenseContent?.takeIf { it.isNotBlank() }?.let { return it }
        val resId = rawResForSpdx(license.spdxId) ?: rawResForSpdx(license.name) ?: return null
        return loadText(context, resId)
    }

    fun loadLicenseTextOrFallback(context: Context, license: License): String =
        loadLicenseText(context, license)
            ?: context.getString(R.string.license_text_unavailable, license.spdxId ?: license.name)

    fun formatLibraryHeader(lib: Library, license: License): String = buildString {
        appendLine("${lib.uniqueId}:${lib.artifactVersion}")
        if (lib.name.isNotBlank() && lib.name != lib.uniqueId) {
            appendLine(lib.name)
        }
        lib.description?.takeIf { it.isNotBlank() }?.let { appendLine(it) }
        lib.website?.takeIf { it.isNotBlank() }?.let { appendLine("Website: $it") }
        appendLine("License: ${license.spdxId ?: license.name}")
        license.url?.takeIf { it.isNotBlank() }?.let { appendLine("URL: $it") }
        appendLine("=".repeat(40))
        appendLine()
    }

    fun createScrollableTextView(context: Context, text: String): ScrollView =
        ScrollView(context).apply {
            val hPad = dp(20)
            val vPad = dp(12)
            addView(TextView(context).apply {
                this.text = text
                typeface = Typeface.MONOSPACE
                textSize = 11f
                setTextIsSelectable(true)
                setPadding(hPad, vPad, hPad, vPad)
            })
        }
}
