/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.ViewAnimator
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.bar.ui.ToolButton
import org.fcitx.fcitx5.android.input.clipboard.SpacesItemDecoration
import splitties.dimensions.dp
import splitties.views.backgroundColor
import splitties.views.dsl.constraintlayout.before
import splitties.views.dsl.constraintlayout.bottomOfParent
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.endOfParent
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.startOfParent
import splitties.views.dsl.constraintlayout.topOfParent
import splitties.views.dsl.coordinatorlayout.coordinatorLayout
import splitties.views.dsl.coordinatorlayout.defaultLParams
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.horizontalLayout
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.textView
import splitties.views.dsl.core.view
import splitties.views.dsl.recyclerview.recyclerView

class PhraseUi(override val ctx: Context, private val theme: Theme) : Ui {

    val recyclerView = recyclerView {
        addItemDecoration(SpacesItemDecoration(dp(4)))
    }

    val emptyView = textView {
        gravity = Gravity.CENTER
        text = ctx.getString(R.string.common_phrase_empty)
        textSize = 15f
        setTextColor(theme.altKeyTextColor)
    }

    val viewAnimator = view(::ViewAnimator) {
        add(recyclerView, android.widget.FrameLayout.LayoutParams(matchParent, matchParent))
        add(emptyView, android.widget.FrameLayout.LayoutParams(matchParent, matchParent))
    }

    private val keyBorder by ThemeManager.prefs.keyBorder

    override val root = coordinatorLayout {
        if (!keyBorder) {
            backgroundColor = theme.barColor
        }
        add(viewAnimator, defaultLParams(matchParent, matchParent))
    }

    val addPhraseButton = ToolButton(ctx, R.drawable.ic_baseline_plus_24, theme).apply {
        contentDescription = ctx.getString(R.string.add_common_phrase)
    }

    val settingsButton = ToolButton(ctx, R.drawable.ic_baseline_settings_24, theme).apply {
        contentDescription = ctx.getString(R.string.common_phrase)
    }

    private val chipContainer = horizontalLayout {
        gravity = Gravity.CENTER_VERTICAL
    }

    val chipScrollView = HorizontalScrollView(ctx).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(
            chipContainer,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }

    val extension = constraintLayout {
        add(chipScrollView, lParams(0, dp(40)) {
            startOfParent()
            before(addPhraseButton, dp(4))
            topOfParent()
            bottomOfParent()
        })
        add(addPhraseButton, lParams(dp(40), dp(40)) {
            before(settingsButton, dp(0))
            topOfParent()
            bottomOfParent()
        })
        add(settingsButton, lParams(dp(40), dp(40)) {
            endOfParent()
            topOfParent()
            bottomOfParent()
        })
    }

    private fun createChipBackground(selected: Boolean): Drawable {
        val radius = ctx.dp(100).toFloat()
        val fill = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(
                if (selected) theme.genericActiveBackgroundColor
                else theme.keyPressHighlightColor
            )
        }
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(Color.WHITE)
        }
        return RippleDrawable(
            ColorStateList.valueOf(theme.genericActiveBackgroundColor),
            fill,
            mask
        )
    }

    private fun addChip(
        text: String,
        selected: Boolean,
        longClickable: Boolean,
        onClick: () -> Unit,
        onLongClick: (() -> Unit)? = null
    ) {
        val chip = TextView(ctx).apply {
            this.text = text
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(
                if (selected) Color.WHITE
                else theme.keyTextColor
            )
            setPadding(ctx.dp(12), ctx.dp(6), ctx.dp(12), ctx.dp(6))
            background = createChipBackground(selected)
            isClickable = true
            isFocusable = true
            isLongClickable = longClickable && onLongClick != null
            gravity = Gravity.CENTER
            setOnClickListener { onClick() }
            if (isLongClickable) setOnLongClickListener { onLongClick?.invoke(); true }
        }
        chipContainer.addView(
            chip,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = ctx.dp(6)
                gravity = Gravity.CENTER_VERTICAL
            }
        )
    }

    fun setCategories(
        categories: List<String>,
        selectedCategory: String?,
        onSelect: (String?) -> Unit,
        onLongPressCategory: ((String) -> Unit)? = null
    ) {
        chipContainer.removeAllViews()
        addChip(
            ctx.getString(R.string.clipboard_all_categories),
            selectedCategory == null,
            longClickable = false,
            onClick = { onSelect(null) }
        )
        addChip(
            ctx.getString(R.string.clipboard_uncategorized),
            selectedCategory == "",
            longClickable = false,
            onClick = { onSelect("") }
        )
        categories.forEach { category ->
            addChip(
                category,
                selectedCategory == category,
                longClickable = true,
                onClick = { onSelect(category) },
                onLongClick = { onLongPressCategory?.invoke(category) }
            )
        }
        chipScrollView.post { chipScrollView.scrollTo(0, 0) }
    }

    fun setEmpty(empty: Boolean) {
        viewAnimator.displayedChild = if (empty) 1 else 0
    }
}
