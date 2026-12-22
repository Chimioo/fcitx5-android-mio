/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.PopupMenu
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.phrase.db.PhraseEntry
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.utils.DeviceUtil
import org.fcitx.fcitx5.android.utils.item

abstract class PhraseAdapter(
    private val theme: Theme,
    private val entryRadius: Float
) : ListAdapter<PhraseEntry, PhraseAdapter.ViewHolder>(diffCallback) {

    companion object {
        private val diffCallback = object : DiffUtil.ItemCallback<PhraseEntry>() {
            override fun areItemsTheSame(oldItem: PhraseEntry, newItem: PhraseEntry): Boolean =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: PhraseEntry, newItem: PhraseEntry): Boolean =
                oldItem == newItem
        }
    }

    private var popupMenu: PopupMenu? = null

    class ViewHolder(val entryUi: PhraseEntryUi) : RecyclerView.ViewHolder(entryUi.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        ViewHolder(PhraseEntryUi(parent.context, theme, entryRadius))

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val entry = getItem(position)
        with(holder.entryUi) {
            setEntry(entry.text, entry.category, entry.pinned)
            root.setOnClickListener {
                onInsert(entry)
            }
            root.setOnLongClickListener {
                val popup = PopupMenu(ctx, root)
                val menu = popup.menu
                if (entry.pinned) {
                    menu.item(R.string.unpin, R.drawable.ic_outline_push_pin_24) {
                        onUnpin(entry.id)
                    }
                } else {
                    menu.item(R.string.pin, R.drawable.ic_baseline_push_pin_24) {
                        onPin(entry.id)
                    }
                }
                menu.item(R.string.clipboard_set_category, R.drawable.ic_baseline_list_alt_24) {
                    onCategory(entry, root)
                }
                menu.item(R.string.edit, R.drawable.ic_baseline_edit_24) {
                    onEdit(entry.id)
                }
                menu.item(android.R.string.copy, R.drawable.ic_baseline_content_copy_24) {
                    onCopy(entry)
                }
                menu.item(R.string.delete, R.drawable.ic_baseline_delete_24) {
                    onDelete(entry)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !DeviceUtil.isSamsungOneUI && !DeviceUtil.isFlyme) {
                    popup.setForceShowIcon(true)
                }
                popup.setOnDismissListener {
                    if (it === popupMenu) popupMenu = null
                }
                popupMenu?.dismiss()
                popupMenu = popup
                popup.show()
                true
            }
        }
    }

    fun getEntryAt(position: Int): PhraseEntry = getItem(position)

    fun onDetached() {
        popupMenu?.dismiss()
        popupMenu = null
    }

    abstract fun onInsert(entry: PhraseEntry)

    abstract fun onPin(id: Int)

    abstract fun onUnpin(id: Int)

    abstract fun onCategory(entry: PhraseEntry, anchor: View)

    abstract fun onEdit(id: Int)

    abstract fun onCopy(entry: PhraseEntry)

    abstract fun onDelete(entry: PhraseEntry)
}
