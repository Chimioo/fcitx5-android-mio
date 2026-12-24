/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.ui.main.settings.miuix

import android.content.Context
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import top.yukonga.miuix.kmp.nav.core.NavBackStack
import top.yukonga.miuix.kmp.nav.core.NavKey
import top.yukonga.miuix.kmp.nav.core.navBackStackOf

enum class MiuixIconKind {
    Add,
    Edit,
    Delete,
    Settings,
    Refresh,
    Info,
    Drawable,
}

data class MiuixActionButton(
    val icon: MiuixIconKind,
    val contentDescription: String = "",
    val enabled: Boolean = true,
    val drawableRes: Int = 0,
    val onClick: () -> Unit,
)

data class MiuixMenuItem(
    val title: String,
    val onClick: () -> Unit,
)

sealed interface MiuixItem {
    val id: String

    data class Switch(
        override val id: String,
        val title: String,
        val summary: String? = null,
        val checked: Boolean,
        val enabled: Boolean = true,
        val onCheckedChange: (Boolean) -> Unit,
    ) : MiuixItem

    data class Checkbox(
        override val id: String,
        val title: String,
        val summary: String? = null,
        val checked: Boolean,
        val enabled: Boolean = true,
        val endActions: List<MiuixActionButton> = emptyList(),
        val onCheckedChange: (Boolean) -> Unit,
    ) : MiuixItem

    data class Arrow(
        override val id: String,
        val title: String,
        val summary: String? = null,
        val enabled: Boolean = true,
        val startIconRes: Int = 0,
        val showArrow: Boolean = true,
        val endActions: List<MiuixActionButton> = emptyList(),
        val onClick: () -> Unit,
    ) : MiuixItem

    data class Dropdown(
        override val id: String,
        val title: String,
        val summary: String? = null,
        val items: List<String>,
        val selectedIndex: Int,
        val enabled: Boolean = true,
        val onSelectedIndexChange: (Int) -> Unit,
    ) : MiuixItem
}

data class MiuixSection(
    val title: String? = null,
    val items: List<MiuixItem>,
)

data class MiuixThemeCardItem(
    val name: String,
    val backgroundColor: Int,
    val keyBackgroundColor: Int,
    val accentKeyBackgroundColor: Int,
    val isCustom: Boolean,
    val isActive: Boolean,
    val isLightOrDark: Boolean,
)

data class FieldSpec(
    val label: String,
    val initialValue: String = "",
    val singleLine: Boolean = true,
    val isNumber: Boolean = false,
    val filterLettersOnly: Boolean = false,
)

data class ChoiceItem(
    val id: String,
    val label: String,
    val colorBg: Int? = null,
    val colorAccent: Int? = null,
)

sealed interface MiuixDialogState {
    data class Confirm(
        val title: String,
        val summary: String? = null,
        val confirmText: String,
        val cancelText: String? = null,
        val onDismiss: () -> Unit,
        val onConfirm: () -> Unit,
    ) : MiuixDialogState

    data class TextInput(
        val title: String,
        val initialValue: String,
        val hint: String = "",
        val summary: String? = null,
        val isPassword: Boolean = false,
        val isNumber: Boolean = false,
        val cancelText: String,
        val okText: String,
        val validator: ((String) -> String?)? = null,
        val onDismiss: () -> Unit,
        val onConfirm: (String) -> Unit,
    ) : MiuixDialogState

    data class MultiFieldInput(
        val title: String,
        val fields: List<FieldSpec>,
        val cancelText: String,
        val okText: String,
        val extraButtonText: String? = null,
        val onExtraButton: (() -> Unit)? = null,
        val deleteButtonText: String? = null,
        val onDeleteButton: (() -> Unit)? = null,
        val validator: ((List<String>) -> String?)? = null,
        val onDismiss: () -> Unit,
        val onConfirm: (List<String>) -> Unit,
    ) : MiuixDialogState

    data class SeekBar(
        val title: String,
        val initialValue: Int,
        val defaultValue: Int,
        val min: Int,
        val max: Int,
        val step: Int = 1,
        val unit: String = "",
        val defaultLabel: String? = null,
        val defaultButtonText: String,
        val cancelText: String,
        val okText: String,
        val onDismiss: () -> Unit,
        val onConfirm: (Int) -> Unit,
    ) : MiuixDialogState

    data class TwinSeekBar(
        val title: String,
        val label1: String,
        val initial1: Int,
        val default1: Int,
        val label2: String,
        val initial2: Int,
        val default2: Int,
        val min: Int,
        val max: Int,
        val step: Int = 1,
        val unit: String = "",
        val defaultLabel: String? = null,
        val defaultButtonText: String,
        val cancelText: String,
        val okText: String,
        val onDismiss: () -> Unit,
        val onConfirm: (Int, Int) -> Unit,
    ) : MiuixDialogState

    data class SingleChoiceList(
        val title: String,
        val items: List<ChoiceItem>,
        val selectedId: String? = null,
        val cancelText: String,
        val okText: String? = null,
        val onDismiss: () -> Unit,
        val onSelect: (String) -> Unit,
    ) : MiuixDialogState

    data class ActionSheet(
        val title: String,
        val actions: List<MiuixMenuItem>,
        val cancelText: String,
        val onDismiss: () -> Unit,
    ) : MiuixDialogState

    data class Progress(
        val title: String,
        val summary: String? = null,
        val progress: Float? = null,
    ) : MiuixDialogState

    data class ExportUserData(
        val title: String,
        val summary: String,
        val checkboxTitle: String,
        val cancelText: String,
        val okText: String,
        val onDismiss: () -> Unit,
        val onConfirm: (Boolean) -> Unit,
    ) : MiuixDialogState

    data class NetworkDictDialog(
        val title: String,
        val summary: String? = null,
        val initialUrl: String,
        val showUrlField: Boolean,
        val intervalLabels: List<String>,
        val intervalIndex: Int,
        val wifiOnly: Boolean,
        val intervalTitle: String,
        val wifiOnlyTitle: String,
        val cancelText: String,
        val okText: String,
        val onDismiss: () -> Unit,
        val onConfirm: (url: String, intervalIdx: Int, wifiOnly: Boolean) -> Unit,
    ) : MiuixDialogState

    data class TableConfDictDialog(
        val title: String,
        val confTitle: String,
        val confName: String?,
        val dictTitle: String,
        val dictName: String?,
        val canConfirm: Boolean,
        val cancelText: String,
        val okText: String,
        val onPickConf: () -> Unit,
        val onPickDict: () -> Unit,
        val onDismiss: () -> Unit,
        val onConfirm: () -> Unit,
    ) : MiuixDialogState

    data class AndroidViewDialog(
        val title: String,
        val viewFactory: (Context) -> View,
        val cancelText: String,
        val okText: String,
        val onDismiss: () -> Unit,
        val onConfirm: () -> Unit,
    ) : MiuixDialogState
}

sealed interface MiuixPageState {
    val title: String

    data class Loading(
        override val title: String,
        val showBack: Boolean = true,
    ) : MiuixPageState

    data class StandardList(
        override val title: String,
        val showBack: Boolean = true,
        val sections: List<MiuixSection>,
        val overflowMenu: List<MiuixMenuItem> = emptyList(),
        val topActions: List<MiuixActionButton> = emptyList(),
        val fabAction: (() -> Unit)? = null,
    ) : MiuixPageState

    data class ThemePage(
        override val title: String,
        val selectedTab: Int,
        val tabLabels: Pair<String, String>,
        val newThemeLabel: String,
        val previewFactory: (Context) -> View,
        val previewBind: (View) -> Unit,
        val themes: List<MiuixThemeCardItem>,
        val configSections: List<MiuixSection>,
        val onTabSelected: (Int) -> Unit,
        val onAddTheme: () -> Unit,
        val onSelectTheme: (String) -> Unit,
        val onEditTheme: (String) -> Unit,
        val onExportTheme: (String) -> Unit,
    ) : MiuixPageState

    data class EmbeddedView(
        override val title: String,
        val factory: (Context) -> View,
    ) : MiuixPageState

    data class TextDocument(
        override val title: String,
        val subtitle: String? = null,
        val text: String,
        val overflowMenu: List<MiuixMenuItem> = emptyList(),
    ) : MiuixPageState
}

class SettingsNavKey(
    val id: String,
    val isRoot: Boolean = false,
    initialPage: MiuixPageState = MiuixPageState.Loading("", showBack = !isRoot),
) : NavKey {
    var pageState by mutableStateOf(initialPage)

    override fun equals(other: Any?): Boolean = other is SettingsNavKey && other.id == id
    override fun hashCode(): Int = id.hashCode()
}

class MiuixSettingsController {
    val navBackStack: NavBackStack = navBackStackOf(SettingsNavKey("root_0", isRoot = true))

    var pageState: MiuixPageState
        get() = (navBackStack.lastOrNull() as? SettingsNavKey)?.pageState ?: MiuixPageState.Loading("")
        set(value) {
            (navBackStack.lastOrNull() as? SettingsNavKey)?.pageState = value
        }

    var dialogState by mutableStateOf<MiuixDialogState?>(null)

    var onBack: () -> Boolean = { false }

    private var seq = 1

    fun pushNewPage(idPrefix: String) {
        navBackStack.add(SettingsNavKey("${idPrefix}_${seq++}", isRoot = false))
    }

    fun popCurrentPage() {
        if (navBackStack.size > 1) {
            navBackStack.removeAt(navBackStack.lastIndex)
        }
    }

    fun resetToRootAndPush(idPrefix: String?) {
        while (navBackStack.size > 1) {
            navBackStack.removeAt(navBackStack.lastIndex)
        }
        if (idPrefix != null) {
            pushNewPage(idPrefix)
        }
    }
}
