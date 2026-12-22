/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.ui.main.miuix

import android.content.Context
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceProvider
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceUi
import org.fcitx.fcitx5.android.data.theme.ManagedThemePreference
import org.fcitx.fcitx5.android.data.theme.ManagedThemePreferenceUi
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.ui.main.settings.miuix.ChoiceItem
import org.fcitx.fcitx5.android.ui.main.settings.miuix.MiuixDialogState
import org.fcitx.fcitx5.android.ui.main.settings.miuix.MiuixItem
import org.fcitx.fcitx5.android.ui.main.settings.miuix.MiuixSettingsController
import org.fcitx.fcitx5.android.utils.InputMethodUtil

@Suppress("UNCHECKED_CAST")
fun buildManagedPrefItems(
    context: Context,
    controller: MiuixSettingsController,
    provider: ManagedPreferenceProvider,
    hiddenKeys: Set<String> = emptySet(),
    passwordKeys: Set<String> = emptySet(),
    hints: Map<String, String> = emptyMap(),
    onBeforeBoolChange: ((key: String, newValue: Boolean) -> Boolean)? = null,
    onRefresh: () -> Unit,
): List<MiuixItem> {
    val cancelStr = context.getString(android.R.string.cancel)
    val okStr = context.getString(android.R.string.ok)
    val defaultBtnStr = context.getString(R.string.default_)

    return provider.managedPreferencesUi
        .filter { it.key !in hiddenKeys }
        .map { ui ->
            val enabled = ui.isEnabled()
            val pref = provider.managedPreferences[ui.key]
            when (ui) {
                is ManagedPreferenceUi.Switch -> {
                    val pBool = pref as? ManagedPreference.PBool
                    val checked = pBool?.getValue() ?: ui.defaultValue
                    MiuixItem.Switch(
                        id = ui.key,
                        title = context.getString(ui.title),
                        summary = ui.summary?.let { context.getString(it) },
                        checked = checked,
                        enabled = enabled,
                        onCheckedChange = { newVal ->
                            if (onBeforeBoolChange?.invoke(ui.key, newVal) != false) {
                                pBool?.setValue(newVal)
                                onRefresh()
                            }
                        },
                    )
                }

                is ManagedPreferenceUi.EditTextString -> {
                    val pStr = pref as? ManagedPreference.PString
                    val value = pStr?.getValue() ?: ui.defaultValue
                    val isPwd = ui.key in passwordKeys
                    val summary = when {
                        isPwd -> if (value.isEmpty()) context.getString(R.string.sync_clipboard_password_not_set) else "••••••"
                        else -> value.ifEmpty { null }
                    }
                    val title = context.getString(ui.title)
                    MiuixItem.Arrow(
                        id = ui.key,
                        title = title,
                        summary = summary,
                        enabled = enabled,
                        onClick = {
                            controller.dialogState = MiuixDialogState.TextInput(
                                title = title,
                                initialValue = value,
                                hint = hints[ui.key] ?: "",
                                isPassword = isPwd,
                                cancelText = cancelStr,
                                okText = okStr,
                                onDismiss = { controller.dialogState = null },
                                onConfirm = {
                                    pStr?.setValue(it)
                                    controller.dialogState = null
                                    onRefresh()
                                },
                            )
                        },
                    )
                }

                is ManagedPreferenceUi.EditTextInt -> {
                    val pInt = pref as? ManagedPreference.PInt
                    val value = pInt?.getValue() ?: ui.defaultValue
                    val unitSuffix = if (ui.unit.isNotEmpty()) " ${ui.unit}" else ""
                    val title = context.getString(ui.title)
                    val invalidMsg = context.getString(R.string.invalid_value)
                    MiuixItem.Arrow(
                        id = ui.key,
                        title = title,
                        summary = "$value$unitSuffix",
                        enabled = enabled,
                        onClick = {
                            controller.dialogState = MiuixDialogState.TextInput(
                                title = title,
                                initialValue = value.toString(),
                                isNumber = true,
                                cancelText = cancelStr,
                                okText = okStr,
                                validator = { raw ->
                                    val parsed = raw.trim().toIntOrNull()
                                    if (parsed == null || parsed < ui.min || parsed > ui.max) invalidMsg else null
                                },
                                onDismiss = { controller.dialogState = null },
                                onConfirm = { raw ->
                                    raw.trim().toIntOrNull()?.let { pInt?.setValue(it) }
                                    controller.dialogState = null
                                    onRefresh()
                                },
                            )
                        },
                    )
                }

                is ManagedPreferenceUi.StringList<*> -> {
                    val pStrLike = pref as? ManagedPreference.PStringLike<Any>
                    val currentVal = pStrLike?.getValue() ?: ui.defaultValue
                    val labels = ui.entryLabels.map { context.getString(it) }
                    val selectedIdx = ui.entryValues.indexOf(currentVal).coerceAtLeast(0)
                    MiuixItem.Dropdown(
                        id = ui.key,
                        title = context.getString(ui.title),
                        items = labels,
                        selectedIndex = selectedIdx,
                        enabled = enabled,
                        onSelectedIndexChange = { idx ->
                            ui.entryValues.getOrNull(idx)?.let { pStrLike?.setValue(it) }
                            onRefresh()
                        },
                    )
                }

                is ManagedPreferenceUi.VoiceInputList -> {
                    val pStr = pref as? ManagedPreference.PString
                    val currentId = pStr?.getValue() ?: ui.defaultValue
                    val voiceInputMethods = InputMethodUtil.listVoiceInputMethods()
                    val entryValues = listOf("") + voiceInputMethods.map { it.first.id }
                    val entryLabels = listOf(context.getString(R.string.system_default)) +
                        voiceInputMethods.map { it.first.loadLabel(context.packageManager).toString() }
                    val selectedIdx = entryValues.indexOf(currentId)
                    val summary = if (selectedIdx >= 0) entryLabels[selectedIdx] else context.getString(R.string._not_available_)
                    MiuixItem.Dropdown(
                        id = ui.key,
                        title = context.getString(ui.title),
                        summary = summary,
                        items = entryLabels,
                        selectedIndex = selectedIdx.coerceAtLeast(0),
                        enabled = enabled,
                        onSelectedIndexChange = { idx ->
                            entryValues.getOrNull(idx)?.let { pStr?.setValue(it) }
                            onRefresh()
                        },
                    )
                }

                is ManagedPreferenceUi.SeekBarInt -> {
                    val pInt = pref as? ManagedPreference.PInt
                    val value = pInt?.getValue() ?: ui.defaultValue
                    val defLabel = ui.defaultLabel?.let { context.getString(it) }
                    val unitSuffix = if (ui.unit.isNotEmpty()) " ${ui.unit}" else ""
                    val summary = if (value == ui.defaultValue && defLabel != null) defLabel else "$value$unitSuffix"
                    val title = context.getString(ui.title)
                    MiuixItem.Arrow(
                        id = ui.key,
                        title = title,
                        summary = summary,
                        enabled = enabled,
                        onClick = {
                            controller.dialogState = MiuixDialogState.SeekBar(
                                title = title,
                                initialValue = value,
                                defaultValue = ui.defaultValue,
                                min = ui.min,
                                max = ui.max,
                                step = ui.step,
                                unit = ui.unit,
                                defaultLabel = defLabel,
                                defaultButtonText = defaultBtnStr,
                                cancelText = cancelStr,
                                okText = okStr,
                                onDismiss = { controller.dialogState = null },
                                onConfirm = {
                                    pInt?.setValue(it)
                                    controller.dialogState = null
                                    onRefresh()
                                },
                            )
                        },
                    )
                }

                is ManagedPreferenceUi.TwinSeekBarInt -> {
                    val pPrimary = pref as? ManagedPreference.PInt
                    val pSecondary = provider.managedPreferences[ui.secondaryKey] as? ManagedPreference.PInt
                    val v1 = pPrimary?.getValue() ?: ui.defaultValue
                    val v2 = pSecondary?.getValue() ?: ui.secondaryDefaultValue
                    val defLabel = ui.defaultLabel?.let { context.getString(it) }
                    val unitSuffix = if (ui.unit.isNotEmpty()) " ${ui.unit}" else ""
                    fun fmt(v: Int, def: Int) = if (v == def && defLabel != null) defLabel else "$v$unitSuffix"
                    val label1 = context.getString(ui.label)
                    val label2 = context.getString(ui.secondaryLabel)
                    val title = context.getString(ui.title)
                    MiuixItem.Arrow(
                        id = ui.key,
                        title = title,
                        summary = "$label1: ${fmt(v1, ui.defaultValue)}, $label2: ${fmt(v2, ui.secondaryDefaultValue)}",
                        enabled = enabled,
                        onClick = {
                            controller.dialogState = MiuixDialogState.TwinSeekBar(
                                title = title,
                                label1 = label1,
                                initial1 = v1,
                                default1 = ui.defaultValue,
                                label2 = label2,
                                initial2 = v2,
                                default2 = ui.secondaryDefaultValue,
                                min = ui.min,
                                max = ui.max,
                                step = ui.step,
                                unit = ui.unit,
                                defaultLabel = defLabel,
                                defaultButtonText = defaultBtnStr,
                                cancelText = cancelStr,
                                okText = okStr,
                                onDismiss = { controller.dialogState = null },
                                onConfirm = { n1, n2 ->
                                    pPrimary?.setValue(n1)
                                    pSecondary?.setValue(n2)
                                    controller.dialogState = null
                                    onRefresh()
                                },
                            )
                        },
                    )
                }

                is ManagedThemePreferenceUi -> {
                    val pTheme = pref as? ManagedThemePreference
                    val currentTheme = pTheme?.getValue() ?: ui.defaultValue
                    val title = context.getString(ui.title)
                    MiuixItem.Arrow(
                        id = ui.key,
                        title = title,
                        summary = currentTheme.name,
                        enabled = enabled,
                        onClick = {
                            val allThemes = ThemeManager.getAllThemes()
                            controller.dialogState = MiuixDialogState.SingleChoiceList(
                                title = title,
                                items = allThemes.map { t ->
                                    ChoiceItem(
                                        id = t.name,
                                        label = t.name,
                                        colorBg = t.backgroundColor,
                                        colorAccent = t.accentKeyBackgroundColor,
                                    )
                                },
                                selectedId = currentTheme.name,
                                cancelText = cancelStr,
                                okText = okStr,
                                onDismiss = { controller.dialogState = null },
                                onSelect = { selectedName ->
                                    allThemes.find { it.name == selectedName }?.let { pTheme?.setValue(it) }
                                    controller.dialogState = null
                                    onRefresh()
                                },
                            )
                        },
                    )
                }

                else -> MiuixItem.Arrow(id = ui.key, title = ui.key, enabled = enabled, onClick = {})
            }
        }
}
