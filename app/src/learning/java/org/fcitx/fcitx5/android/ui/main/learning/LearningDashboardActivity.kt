/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.ui.main.learning

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import org.fcitx.fcitx5.android.daemon.FcitxConnection
import org.fcitx.fcitx5.android.daemon.FcitxDaemon

class LearningDashboardActivity : ComponentActivity() {

    private val daemonClientName = "${javaClass.name}@${System.identityHashCode(this)}"
    private lateinit var fcitx: FcitxConnection
    private lateinit var presenter: LearningDashboardPresenter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        fcitx = FcitxDaemon.connect(daemonClientName)
        presenter = LearningDashboardPresenter(
            context = this,
            fcitx = fcitx,
            scope = lifecycleScope,
            onBackAction = ::finish,
        )
        presenter.syncSettingsState()

        attachLearningDashboard(
            activity = this,
            controller = presenter.controller,
            callbacks = presenter.callbacks,
        )
    }

    override fun onResume() {
        super.onResume()
        presenter.syncSettingsState()
        presenter.refreshData()
    }

    override fun onDestroy() {
        FcitxDaemon.disconnect(daemonClientName)
        super.onDestroy()
    }
}
