/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 * Modified by Chimioo (2026-12-24) under LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.ui.main

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ui.common.PaddingPreferenceFragment
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.Const
import org.fcitx.fcitx5.android.utils.addCategory
import org.fcitx.fcitx5.android.utils.addPreference
import org.fcitx.fcitx5.android.utils.formatDateTime
import org.fcitx.fcitx5.android.utils.navigateWithAnim

class AboutFragment : PaddingPreferenceFragment() {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext()).apply {
            addPreference(
                getString(R.string.modified_version_notice),
                getString(R.string.modified_version_notice_summary)
            )
            addPreference(
                getString(R.string.privacy_policy),
                getString(R.string.privacy_policy_upstream_summary, Const.privacyPolicyUrl)
            ) {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Const.privacyPolicyUrl)))
            }
            addPreference(
                R.string.open_source_licenses,
                R.string.licenses_of_third_party_libraries
            ) {
                navigateWithAnim(SettingsRoute.License)
            }
            addPreference(
                getString(R.string.source_code),
                "${Const.githubRepo} (${Const.sourceBranch})"
            ) {
                startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse("${Const.githubRepo}/tree/${Const.sourceBranch}"))
                )
            }
            addPreference(
                getString(R.string.upstream_source_code),
                Const.upstreamGithubRepo
            ) {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Const.upstreamGithubRepo)))
            }
            addPreference(R.string.license, Const.licenseSpdxId) {
                val text = LicenseTextProvider.loadText(requireContext(), R.raw.license_lgpl_2_1)
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(Const.licenseSpdxId)
                    .setView(LicenseTextProvider.createScrollableTextView(requireContext(), text))
                    .setNeutralButton(R.string.open_online) { _, _ ->
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Const.licenseUrl)))
                    }
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
            addCategory(R.string.version) {
                isIconSpaceReserved = false
                addPreference(R.string.current_version, Const.versionName)
                addPreference(R.string.build_git_hash, BuildConfig.BUILD_GIT_HASH) {
                    val commit = BuildConfig.BUILD_GIT_HASH.substringBefore('-')
                    val uri = Uri.parse("${Const.githubRepo}/commit/${commit}")
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                }
                addPreference(R.string.build_time, formatDateTime(BuildConfig.BUILD_TIME))
            }
        }
    }
}
