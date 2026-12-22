/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ui.main.miuix.MiuixSettingsCoordinator
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.ui.main.settings.miuix.MiuixDialogState
import org.fcitx.fcitx5.android.ui.main.settings.miuix.attachMiuixSettings
import org.fcitx.fcitx5.android.ui.setup.SetupActivity
import org.fcitx.fcitx5.android.utils.parcelable
import org.fcitx.fcitx5.android.utils.startActivity

class MainActivity : AppCompatActivity() {

    private val viewModel: MainViewModel by viewModels()

    private lateinit var coordinator: MiuixSettingsCoordinator

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        coordinator = MiuixSettingsCoordinator(this, viewModel.fcitx)
        attachMiuixSettings(this, coordinator.controller)
        processIntent(intent)
        checkNotificationPermission()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        processIntent(intent)
    }

    private fun processIntent(intent: Intent?) {
        val action = intent?.action ?: return
        when (action) {
            Intent.ACTION_MAIN -> if (SetupActivity.shouldShowUp()) {
                startActivity<SetupActivity>()
            }
            Intent.ACTION_VIEW -> intent.data?.let { uri ->
                coordinator.controller.dialogState = MiuixDialogState.Confirm(
                    title = getString(R.string.pinyin_dict),
                    summary = getString(R.string.whether_import_dict),
                    confirmText = getString(android.R.string.ok),
                    cancelText = getString(android.R.string.cancel),
                    onDismiss = { coordinator.controller.dialogState = null },
                    onConfirm = {
                        coordinator.controller.dialogState = null
                        coordinator.popToIndexAndNavigate(SettingsRoute.PinyinDict(uri))
                    },
                )
            }
            Intent.ACTION_RUN -> {
                val route = intent.parcelable<SettingsRoute>(EXTRA_SETTINGS_ROUTE) ?: return
                coordinator.popToIndexAndNavigate(route)
            }
        }
    }

    private var needNotifications by AppPrefs.getInstance().internal.needNotifications

    private fun checkNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
                needNotifications = true
                return
            }
            if (!needNotifications) return
            coordinator.controller.dialogState = MiuixDialogState.Confirm(
                title = getString(R.string.notification_permission_title),
                summary = getString(R.string.notification_permission_message),
                confirmText = getString(R.string.grant_permission),
                cancelText = getString(R.string.i_do_not_need_it),
                onDismiss = {
                    needNotifications = false
                    coordinator.controller.dialogState = null
                },
                onConfirm = {
                    coordinator.controller.dialogState = null
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
                },
            )
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 0) return
        needNotifications = grantResults.getOrNull(0) == PackageManager.PERMISSION_GRANTED
    }

    override fun onStop() {
        viewModel.fcitx.runIfReady {
            save()
        }
        super.onStop()
    }

    companion object {
        const val EXTRA_SETTINGS_ROUTE = "${BuildConfig.APPLICATION_ID}.EXTRA_SETTINGS_ROUTE"
    }
}
