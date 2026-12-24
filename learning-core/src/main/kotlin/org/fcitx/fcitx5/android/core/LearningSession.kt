/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Chimioo
 */
package org.fcitx.fcitx5.android.core

// Carried across dispatcher switches. Check at the JNI boundary, after
// any suspension waiting for the engine or the previous editor.
class LearningSession(val app: String) :
    kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<LearningSession> {
        @Volatile private var generation = Any()
        fun invalidate() { generation = Any() }
    }
    private val captured = generation
    fun matches(activeApp: String, sensitive: Boolean) =
        captured === generation && !sensitive && app.isNotBlank() && app == activeApp
}
