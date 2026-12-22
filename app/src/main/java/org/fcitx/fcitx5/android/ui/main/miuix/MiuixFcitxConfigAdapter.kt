/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.ui.main.miuix

import android.content.Context
import android.os.Build
import arrow.core.getOrElse
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.Key
import org.fcitx.fcitx5.android.core.RawConfig
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ui.main.settings.FcitxRawConfigStore
import org.fcitx.fcitx5.android.ui.main.settings.KeyPreferenceUi
import org.fcitx.fcitx5.android.ui.main.settings.ListFragment
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.ui.main.settings.miuix.MiuixDialogState
import org.fcitx.fcitx5.android.ui.main.settings.miuix.MiuixItem
import org.fcitx.fcitx5.android.ui.main.settings.miuix.MiuixSection
import org.fcitx.fcitx5.android.ui.main.settings.miuix.MiuixSettingsController
import org.fcitx.fcitx5.android.utils.buildDocumentsProviderIntent
import org.fcitx.fcitx5.android.utils.buildPrimaryStorageIntent
import org.fcitx.fcitx5.android.utils.config.ConfigDescriptor
import org.fcitx.fcitx5.android.utils.config.ConfigDescriptor.ConfigBool
import org.fcitx.fcitx5.android.utils.config.ConfigDescriptor.ConfigCustom
import org.fcitx.fcitx5.android.utils.config.ConfigDescriptor.ConfigEnum
import org.fcitx.fcitx5.android.utils.config.ConfigDescriptor.ConfigEnumList
import org.fcitx.fcitx5.android.utils.config.ConfigDescriptor.ConfigExternal
import org.fcitx.fcitx5.android.utils.config.ConfigDescriptor.ConfigInt
import org.fcitx.fcitx5.android.utils.config.ConfigDescriptor.ConfigKey
import org.fcitx.fcitx5.android.utils.config.ConfigDescriptor.ConfigList
import org.fcitx.fcitx5.android.utils.config.ConfigDescriptor.ConfigString
import org.fcitx.fcitx5.android.utils.config.ConfigType
import org.fcitx.fcitx5.android.utils.toast

fun buildFcitxConfigSections(
    context: Context,
    controller: MiuixSettingsController,
    raw: RawConfig,
    navigate: (SettingsRoute) -> Unit,
    registerListCallback: (String, (Array<RawConfig>) -> Unit) -> Unit,
    onChanged: () -> Unit,
): List<MiuixSection> {
    val cfg = raw.findByName("cfg")
    val desc = raw.findByName("desc")
    if (cfg == null || desc == null) {
        return listOf(
            MiuixSection(
                items = listOf(
                    MiuixItem.Arrow(
                        id = "not_loaded",
                        title = context.getString(R.string.config_addon_not_loaded),
                        showArrow = false,
                        onClick = {},
                    )
                )
            )
        )
    }

    val topLevel = ConfigDescriptor.parseTopLevel(desc).getOrElse { null }
        ?: return listOf(
            MiuixSection(
                items = listOf(
                    MiuixItem.Arrow(
                        id = "parse_err",
                        title = context.getString(R.string.config_addon_not_loaded),
                        showArrow = false,
                        onClick = {},
                    )
                )
            )
        )

    val hideKeyConfig = AppPrefs.getInstance().advanced.hideKeyConfig.getValue()
    val visibleTop = topLevel.values.filterNot {
        hideKeyConfig && ConfigType.pretty(it.ty).contains("Key")
    }

    if (visibleTop.isEmpty()) {
        return listOf(
            MiuixSection(
                items = listOf(
                    MiuixItem.Arrow(
                        id = "empty",
                        title = context.getString(R.string.no_config_options),
                        showArrow = false,
                        onClick = {},
                    )
                )
            )
        )
    }

    val sections = mutableListOf<MiuixSection>()
    val topStore = FcitxRawConfigStore(cfg)
    val generalItems = visibleTop.filter { it !is ConfigCustom }.map { d ->
        buildDescriptorItem(
            context = context,
            controller = controller,
            descriptor = d,
            cfg = cfg.findByName(d.name),
            store = topStore,
            navigate = navigate,
            registerListCallback = registerListCallback,
            onChanged = onChanged,
        )
    }
    if (generalItems.isNotEmpty()) {
        sections.add(MiuixSection(items = generalItems))
    }

    visibleTop.filterIsInstance<ConfigCustom>().forEach { group ->
        val subCfg = cfg.findByName(group.name) ?: RawConfig()
        val subStore = FcitxRawConfigStore(subCfg)
        val subItems = (group.customTypeDef?.values ?: emptyList())
            .filterNot { hideKeyConfig && ConfigType.pretty(it.ty).contains("Key") }
            .map { d ->
                buildDescriptorItem(
                    context = context,
                    controller = controller,
                    descriptor = d,
                    cfg = subCfg.findByName(d.name),
                    store = subStore,
                    navigate = navigate,
                    registerListCallback = registerListCallback,
                    onChanged = onChanged,
                )
            }
        if (subItems.isNotEmpty()) {
            sections.add(MiuixSection(title = group.description ?: group.name, items = subItems))
        }
    }

    return sections
}

private fun buildDescriptorItem(
    context: Context,
    controller: MiuixSettingsController,
    descriptor: ConfigDescriptor<*, *>,
    cfg: RawConfig?,
    store: FcitxRawConfigStore,
    navigate: (SettingsRoute) -> Unit,
    registerListCallback: (String, (Array<RawConfig>) -> Unit) -> Unit,
    onChanged: () -> Unit,
): MiuixItem {
    val itemTitle = descriptor.description ?: descriptor.name
    val cancelStr = context.getString(android.R.string.cancel)
    val okStr = context.getString(android.R.string.ok)
    val defaultBtnStr = context.getString(R.string.default_)

    return when (descriptor) {
        is ConfigBool -> MiuixItem.Switch(
            id = descriptor.name,
            title = itemTitle,
            summary = descriptor.tooltip,
            checked = store.getBoolean(descriptor.name, descriptor.defaultValue ?: false),
            onCheckedChange = {
                store.putBoolean(descriptor.name, it)
                onChanged()
            },
        )

        is ConfigEnum -> {
            val labels = descriptor.entriesI18n ?: descriptor.entries
            val cur = store.getString(descriptor.name, descriptor.defaultValue ?: "")
            val idx = descriptor.entries.indexOf(cur).coerceAtLeast(0)
            MiuixItem.Dropdown(
                id = descriptor.name,
                title = itemTitle,
                summary = descriptor.tooltip,
                items = labels,
                selectedIndex = idx,
                onSelectedIndexChange = { newIdx ->
                    descriptor.entries.getOrNull(newIdx)?.let {
                        store.putString(descriptor.name, it)
                        onChanged()
                    }
                },
            )
        }

        is ConfigInt -> {
            val min = descriptor.intMin
            val max = descriptor.intMax
            val cur = store.getInt(descriptor.name, descriptor.defaultValue ?: 0)
            MiuixItem.Arrow(
                id = descriptor.name,
                title = itemTitle,
                summary = "$cur",
                onClick = {
                    if (min != null && max != null && max - min <= 100) {
                        controller.dialogState = MiuixDialogState.SeekBar(
                            title = itemTitle,
                            initialValue = cur,
                            defaultValue = descriptor.defaultValue ?: min,
                            min = min,
                            max = max,
                            defaultButtonText = defaultBtnStr,
                            cancelText = cancelStr,
                            okText = okStr,
                            onDismiss = { controller.dialogState = null },
                            onConfirm = {
                                store.putInt(descriptor.name, it)
                                controller.dialogState = null
                                onChanged()
                            },
                        )
                    } else {
                        val invalidMsg = context.getString(R.string.invalid_value)
                        controller.dialogState = MiuixDialogState.TextInput(
                            title = itemTitle,
                            initialValue = cur.toString(),
                            summary = descriptor.tooltip,
                            isNumber = true,
                            cancelText = cancelStr,
                            okText = okStr,
                            validator = { raw ->
                                val parsed = raw.trim().toIntOrNull()
                                if (parsed == null || (min != null && parsed < min) || (max != null && parsed > max)) {
                                    invalidMsg
                                } else {
                                    null
                                }
                            },
                            onDismiss = { controller.dialogState = null },
                            onConfirm = { raw ->
                                raw.trim().toIntOrNull()?.let { store.putInt(descriptor.name, it) }
                                controller.dialogState = null
                                onChanged()
                            },
                        )
                    }
                },
            )
        }

        is ConfigString -> {
            val cur = store.getString(descriptor.name, descriptor.defaultValue ?: "") ?: ""
            MiuixItem.Arrow(
                id = descriptor.name,
                title = itemTitle,
                summary = cur.ifEmpty { null },
                onClick = {
                    controller.dialogState = MiuixDialogState.TextInput(
                        title = itemTitle,
                        initialValue = cur,
                        summary = descriptor.tooltip,
                        cancelText = cancelStr,
                        okText = okStr,
                        onDismiss = { controller.dialogState = null },
                        onConfirm = {
                            store.putString(descriptor.name, it)
                            controller.dialogState = null
                            onChanged()
                        },
                    )
                },
            )
        }

        is ConfigKey -> {
            val cur = store.getString(descriptor.name, descriptor.defaultValue ?: "") ?: ""
            val summaryText = Key.parse(cur).localizedString.ifEmpty { context.getString(R.string.none) }
            MiuixItem.Arrow(
                id = descriptor.name,
                title = itemTitle,
                summary = summaryText,
                onClick = {
                    var keyUi: KeyPreferenceUi? = null
                    controller.dialogState = MiuixDialogState.AndroidViewDialog(
                        title = itemTitle,
                        viewFactory = { ctx ->
                            KeyPreferenceUi(ctx).apply {
                                setKey(Key.parse(cur))
                                keyUi = this
                            }.root
                        },
                        cancelText = cancelStr,
                        okText = okStr,
                        onDismiss = { controller.dialogState = null },
                        onConfirm = {
                            val newKey = keyUi?.lastKey?.portableString ?: cur
                            store.putString(descriptor.name, newKey)
                            controller.dialogState = null
                            onChanged()
                        },
                    )
                },
            )
        }

        is ConfigEnumList -> MiuixItem.Arrow(
            id = descriptor.name,
            title = itemTitle,
            onClick = {
                registerListCallback(descriptor.name) { subItems ->
                    cfg?.subItems = subItems
                    onChanged()
                }
                navigate(SettingsRoute.ListConfig(cfg ?: RawConfig(), descriptor))
            },
        )

        is ConfigList -> {
            if (descriptor.ty.subtype in ListFragment.supportedSubtypes) {
                val summaryText = if (descriptor.ty.subtype == ConfigType.TyKey) {
                    val keys = cfg?.subItems?.joinToString("\n") { Key.parse(it.value).localizedString }
                    if (keys.isNullOrEmpty()) context.getString(R.string.none) else keys
                } else null
                MiuixItem.Arrow(
                    id = descriptor.name,
                    title = itemTitle,
                    summary = summaryText,
                    onClick = {
                        registerListCallback(descriptor.name) { subItems ->
                            cfg?.subItems = subItems
                            onChanged()
                        }
                        navigate(SettingsRoute.ListConfig(cfg ?: RawConfig(), descriptor))
                    },
                )
            } else {
                MiuixItem.Arrow(
                    id = descriptor.name,
                    title = itemTitle,
                    summary = "${context.getString(R.string.unimplemented_type)} '${ConfigType.pretty(descriptor.ty)}'",
                    enabled = false,
                    showArrow = false,
                    onClick = {},
                )
            }
        }

        is ConfigExternal -> when (descriptor.knownType) {
            ConfigExternal.ETy.PinyinDict -> MiuixItem.Arrow(
                id = descriptor.name,
                title = itemTitle,
                onClick = { navigate(SettingsRoute.PinyinDict("")) },
            )
            ConfigExternal.ETy.Punctuation -> MiuixItem.Arrow(
                id = descriptor.name,
                title = itemTitle,
                onClick = {
                    navigate(SettingsRoute.Punctuation(itemTitle, descriptor.uri?.substringAfterLast('/')))
                },
            )
            ConfigExternal.ETy.QuickPhrase -> MiuixItem.Arrow(
                id = descriptor.name,
                title = itemTitle,
                onClick = { navigate(SettingsRoute.QuickPhraseList) },
            )
            ConfigExternal.ETy.Chttrans -> MiuixItem.Arrow(
                id = descriptor.name,
                title = itemTitle,
                onClick = { navigate(SettingsRoute.AddonConfig(itemTitle, "chttrans")) },
            )
            ConfigExternal.ETy.TableGlobal -> MiuixItem.Arrow(
                id = descriptor.name,
                title = itemTitle,
                onClick = { navigate(SettingsRoute.AddonConfig(itemTitle, "table")) },
            )
            ConfigExternal.ETy.AndroidTable -> MiuixItem.Arrow(
                id = descriptor.name,
                title = itemTitle,
                onClick = { navigate(SettingsRoute.TableInputMethods) },
            )
            ConfigExternal.ETy.PinyinCustomPhrase -> MiuixItem.Arrow(
                id = descriptor.name,
                title = itemTitle,
                onClick = { navigate(SettingsRoute.PinyinCustomPhrase) },
            )
            ConfigExternal.ETy.RimeUserDataDir -> MiuixItem.Arrow(
                id = descriptor.name,
                title = itemTitle,
                onClick = {
                    controller.dialogState = MiuixDialogState.Confirm(
                        title = itemTitle,
                        summary = context.getString(R.string.open_rime_user_data_dir),
                        confirmText = okStr,
                        cancelText = cancelStr,
                        onDismiss = { controller.dialogState = null },
                        onConfirm = {
                            controller.dialogState = null
                            try {
                                context.startActivity(buildDocumentsProviderIntent())
                            } catch (e: Exception) {
                                context.toast(e)
                            }
                        },
                    )
                },
            )
            else -> MiuixItem.Arrow(
                id = descriptor.name,
                title = itemTitle,
                summary = "${context.getString(R.string.unimplemented_type)} '${ConfigType.pretty(descriptor.ty)}'",
                enabled = false,
                showArrow = false,
                onClick = {},
            )
        }

        is ConfigCustom -> MiuixItem.Arrow(id = descriptor.name, title = itemTitle, onClick = {})
    }
}
