/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.core

class RerankResult(
    @JvmField val order: IntArray,
    @JvmField val changed: Boolean,
    @JvmField val changedTop: Boolean,
)
