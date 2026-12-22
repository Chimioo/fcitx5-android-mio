/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.bar.ui.idle

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.utils.alphaPercent
import splitties.dimensions.dp
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.wrapContent

/**
 * Lightweight zero-keystroke smart opener & contextual phrase pill strip shown inside
 * the idle bar when the editor is empty and no clipboard/toolbar overlay is active.
 */
class SmartOpenersUi(
    override val ctx: Context,
    private val theme: Theme,
) : Ui {

    data class OpenerChip(
        val text: String,
        val phraseId: Int? = null,
    )

    private val chipContainer = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ctx.dp(4), 0, ctx.dp(4), 0)
    }

    override val root = HorizontalScrollView(ctx).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = HorizontalScrollView.OVER_SCROLL_NEVER
        addView(chipContainer, lParams(wrapContent, matchParent))
    }

    fun setChips(
        chips: List<OpenerChip>,
        onSelect: (OpenerChip) -> Unit,
        onLongClick: ((OpenerChip) -> Unit)? = null,
    ) {
        chipContainer.removeAllViews()
        if (chips.isEmpty()) return
        val chipBgColor = theme.keyBackgroundColor.alphaPercent(82)
        val chipRadius = ctx.dp(14f)
        val hPad = ctx.dp(10)
        val vPad = ctx.dp(4)
        val gap = ctx.dp(6)
        for (chip in chips) {
            val tv = TextView(ctx).apply {
                text = chip.text
                isSingleLine = true
                maxWidth = ctx.dp(120)
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                textSize = 13f
                setTextColor(theme.keyTextColor)
                setPadding(hPad, vPad, hPad, vPad)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = chipRadius
                    setColor(chipBgColor)
                }
                setOnClickListener { onSelect(chip) }
                if (onLongClick != null && chip.phraseId == null) {
                    setOnLongClickListener {
                        onLongClick(chip)
                        true
                    }
                }
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginEnd = gap
            }
            chipContainer.addView(tv, lp)
        }
    }

    fun clear() {
        chipContainer.removeAllViews()
    }
}
