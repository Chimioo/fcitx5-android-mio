/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.clipboard

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.clipboard.ClipboardEntityRecognizer.ClipboardEntity
import org.fcitx.fcitx5.android.input.clipboard.ClipboardEntityRecognizer.EntityType
import org.fcitx.fcitx5.android.input.keyboard.CustomGestureView
import splitties.dimensions.dp
import splitties.resources.drawable
import splitties.views.dsl.constraintlayout.before
import splitties.views.dsl.constraintlayout.below
import splitties.views.dsl.constraintlayout.bottomOfParent
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.endOfParent
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.startOfParent
import splitties.views.dsl.constraintlayout.topOfParent
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.horizontalLayout
import splitties.views.dsl.core.imageView
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.textView
import splitties.views.dsl.core.wrapContent
import splitties.views.imageDrawable
import splitties.views.setPaddingDp
import kotlin.math.abs

class ClipboardEntryUi(override val ctx: Context, private val theme: Theme, radius: Float) : Ui {

    private class EntityHorizontalScrollView(ctx: Context) : HorizontalScrollView(ctx) {
        private val touchSlop = ViewConfiguration.get(ctx).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.x
                    downY = ev.y
                    // Prevent ItemTouchHelper on parent RecyclerView from hijacking horizontal drags
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = abs(ev.x - downX)
                    val dy = abs(ev.y - downY)
                    if (dy > touchSlop && dy > dx) {
                        parent?.requestDisallowInterceptTouchEvent(false)
                    } else {
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
            return super.dispatchTouchEvent(ev)
        }
    }

    val textView = textView {
        minLines = 1
        maxLines = 4
        textSize = 14f
        setPaddingDp(8, 4, 8, 4)
        ellipsize = TextUtils.TruncateAt.END
        setTextColor(theme.keyTextColor)
    }

    val pin = imageView {
        imageDrawable = drawable(R.drawable.ic_baseline_push_pin_24)!!.apply {
            setTint(theme.altKeyTextColor)
            setAlpha(0.3f)
        }
    }

    val categoryView = textView {
        maxLines = 1
        textSize = 11f
        setPaddingDp(8, 0, 20, 4)
        ellipsize = TextUtils.TruncateAt.END
        setTextColor(theme.altKeyTextColor)
    }

    private val entityContainer = horizontalLayout {
        gravity = Gravity.CENTER_VERTICAL
    }

    private val entityScrollView = EntityHorizontalScrollView(ctx).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        clipToPadding = false
        setPaddingDp(8, 2, 8, 4)
        visibility = View.GONE
        addView(
            entityContainer,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
    }

    val layout = constraintLayout {
        add(textView, lParams(matchParent, wrapContent) {
            topOfParent(dp(2))
        })
        add(categoryView, lParams(matchParent, wrapContent) {
            below(textView)
        })
        add(pin, lParams(dp(12), dp(12)) {
            bottomOfParent(dp(2))
            endOfParent(dp(2))
        })
        add(entityScrollView, lParams(0, wrapContent) {
            below(categoryView)
            startOfParent()
            before(pin, dp(2))
            bottomOfParent(dp(2))
        })
    }

    override val root = CustomGestureView(ctx).apply {
        isClickable = true
        minimumHeight = dp(30)
        foreground = RippleDrawable(
            ColorStateList.valueOf(theme.keyPressHighlightColor), null,
            GradientDrawable().apply {
                cornerRadius = radius
                setColor(Color.WHITE)
            }
        )
        background = GradientDrawable().apply {
            cornerRadius = radius
            setColor(theme.clipboardEntryColor)
        }
        add(layout, lParams(matchParent, matchParent))
    }

    private fun createEntityChipBackground(): Drawable {
        val chipRadius = ctx.dp(6).toFloat()
        val fill = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = chipRadius
            setColor(theme.keyPressHighlightColor)
        }
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = chipRadius
            setColor(Color.WHITE)
        }
        return RippleDrawable(
            ColorStateList.valueOf(theme.genericActiveBackgroundColor),
            fill,
            mask
        )
    }

    private fun entityTypeIconRes(type: EntityType): Int = when (type) {
        EntityType.VERIFICATION_CODE -> R.drawable.ic_baseline_vpn_key_24
        EntityType.URL -> R.drawable.ic_baseline_link_24
        EntityType.EMAIL -> R.drawable.ic_baseline_email_24
        EntityType.NUMBER -> R.drawable.ic_baseline_tag_24
    }

    private fun entityTypeLabel(type: EntityType): String = when (type) {
        EntityType.VERIFICATION_CODE -> ctx.getString(R.string.clipboard_entity_code)
        EntityType.URL -> ctx.getString(R.string.clipboard_entity_url)
        EntityType.EMAIL -> ctx.getString(R.string.clipboard_entity_email)
        EntityType.NUMBER -> ctx.getString(R.string.clipboard_entity_number)
    }

    fun setEntry(text: String, category: String, pinned: Boolean) {
        textView.text = text
        categoryView.text = category
        categoryView.visibility = if (category.isBlank()) View.GONE else View.VISIBLE
        pin.visibility = if (pinned) View.VISIBLE else View.GONE
    }

    private class ChipSlot(
        val view: TextView,
        var type: EntityType? = null,
        var value: String = ""
    )

    private val chipSlots = ArrayList<ChipSlot>(4)
    private var onEntityClickCallback: ((String) -> Unit)? = null
    private val chipIconSize = ctx.dp(14)
    private val chipMaxWidth = ctx.dp(200)
    private val chipDrawablePadding = ctx.dp(4)
    private val chipPadH = ctx.dp(8)
    private val chipPadV = ctx.dp(3)
    private val chipMarginEnd = ctx.dp(6)

    private fun obtainChipSlot(index: Int): ChipSlot {
        if (index < chipSlots.size) {
            return chipSlots[index]
        }
        val slot = ChipSlot(
            TextView(ctx).apply {
                setTextColor(theme.keyTextColor)
                textSize = 12f
                maxLines = 1
                maxWidth = chipMaxWidth
                ellipsize = TextUtils.TruncateAt.END
                compoundDrawablePadding = chipDrawablePadding
                setPadding(chipPadH, chipPadV, chipPadH, chipPadV)
                background = createEntityChipBackground()
                isClickable = true
                isFocusable = true
                gravity = Gravity.CENTER_VERTICAL
            }
        )
        slot.view.setOnClickListener {
            onEntityClickCallback?.invoke(slot.value)
        }
        entityContainer.addView(
            slot.view,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = chipMarginEnd
            }
        )
        chipSlots.add(slot)
        return slot
    }

    fun setEntities(entities: List<ClipboardEntity>, onEntityClick: (String) -> Unit) {
        onEntityClickCallback = onEntityClick
        if (entities.isEmpty()) {
            for (i in chipSlots.indices) {
                chipSlots[i].view.visibility = View.GONE
            }
            entityScrollView.visibility = View.GONE
            return
        }
        entityScrollView.visibility = View.VISIBLE
        for (i in entities.indices) {
            val entity = entities[i]
            val slot = obtainChipSlot(i)
            slot.value = entity.value
            val chip = slot.view
            if (slot.type != entity.type) {
                slot.type = entity.type
                val icon = ctx.drawable(entityTypeIconRes(entity.type))?.mutate()?.apply {
                    setBounds(0, 0, chipIconSize, chipIconSize)
                    setTint(theme.genericActiveBackgroundColor)
                }
                chip.setCompoundDrawablesRelative(icon, null, null, null)
            }
            if (chip.text != entity.value) {
                chip.text = entity.value
            }
            chip.contentDescription = "${entityTypeLabel(entity.type)}: ${entity.value}"
            chip.visibility = View.VISIBLE
        }
        for (i in entities.size until chipSlots.size) {
            chipSlots[i].view.visibility = View.GONE
        }
        entityScrollView.scrollTo(0, 0)
    }
}
