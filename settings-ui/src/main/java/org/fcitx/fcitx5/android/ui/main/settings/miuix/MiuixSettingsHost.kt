/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.ui.main.settings.miuix

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.DropdownImpl
import top.yukonga.miuix.kmp.basic.FloatingActionButton
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.ListPopupColumn
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.PopupPositionProvider
import top.yukonga.miuix.kmp.basic.RadioButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TabRow
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Add
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.icon.extended.Delete
import top.yukonga.miuix.kmp.icon.extended.Edit
import top.yukonga.miuix.kmp.icon.extended.Info
import top.yukonga.miuix.kmp.icon.extended.More
import top.yukonga.miuix.kmp.icon.extended.Refresh
import top.yukonga.miuix.kmp.icon.extended.Settings
import top.yukonga.miuix.kmp.nav.core.NavCornerClipMode
import top.yukonga.miuix.kmp.nav.core.NavDisplay
import top.yukonga.miuix.kmp.nav.core.NavDisplayEffects
import top.yukonga.miuix.kmp.nav.core.rememberNavSystemCornerRadius
import top.yukonga.miuix.kmp.nav.transition.NavSwipeDirection
import top.yukonga.miuix.kmp.nav.transition.NavTransitions
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.CheckboxPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.preference.WindowDropdownPreference
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import top.yukonga.miuix.kmp.window.WindowDialog
import top.yukonga.miuix.kmp.window.WindowListPopup
import kotlin.math.roundToInt

fun attachMiuixSettings(
    activity: ComponentActivity,
    controller: MiuixSettingsController,
) {
    activity.setContent {
        val themeController = remember {
            ThemeController(colorSchemeMode = ColorSchemeMode.System)
        }
        MiuixTheme(controller = themeController) {
            val navCornerRadius = rememberNavSystemCornerRadius()
            val surfaceColor = MiuixTheme.colorScheme.surface
            val effects = remember(navCornerRadius, surfaceColor) {
                NavDisplayEffects(
                    enableCornerClip = true,
                    cornerClipRadius = navCornerRadius,
                    cornerClipMode = NavCornerClipMode.Leading,
                    dimAmount = 0.5f,
                    blockInputDuringTransition = true,
                    backdropColor = surfaceColor,
                )
            }
            val swipeBackDirection = if (LocalLayoutDirection.current == LayoutDirection.Rtl) {
                NavSwipeDirection.RightToLeft
            } else {
                NavSwipeDirection.LeftToRight
            }

            NavDisplay(
                backStack = controller.navBackStack,
                modifier = Modifier.fillMaxSize(),
                onBack = { controller.onBack() },
                transition = NavTransitions.MiuixDefault,
                effects = effects,
            ) {
                entry<SettingsNavKey>(
                    contentKey = { it.id },
                    swipeDismiss = swipeBackDirection,
                ) { navKey ->
                    when (val page = navKey.pageState) {
                        is MiuixPageState.Loading -> LoadingPage(page, onBack = { controller.onBack() })
                        is MiuixPageState.StandardList -> StandardListPage(page, onBack = { controller.onBack() })
                        is MiuixPageState.ThemePage -> ThemePageContent(page, onBack = { controller.onBack() })
                        is MiuixPageState.EmbeddedView -> EmbeddedViewPage(page)
                        is MiuixPageState.TextDocument -> TextDocumentPage(page, onBack = { controller.onBack() })
                    }
                }
            }
            controller.dialogState?.let { dialog ->
                RenderDialog(dialog)
            }
        }
    }
}

@Composable
private fun RenderActionIcon(
    action: MiuixActionButton,
    tint: Color,
    iconSize: androidx.compose.ui.unit.Dp = 22.dp,
) {
    when (action.icon) {
        MiuixIconKind.Add -> Icon(MiuixIcons.Add, action.contentDescription, tint = tint, modifier = Modifier.size(iconSize))
        MiuixIconKind.Edit -> Icon(MiuixIcons.Edit, action.contentDescription, tint = tint, modifier = Modifier.size(iconSize))
        MiuixIconKind.Delete -> Icon(MiuixIcons.Delete, action.contentDescription, tint = tint, modifier = Modifier.size(iconSize))
        MiuixIconKind.Settings -> Icon(MiuixIcons.Settings, action.contentDescription, tint = tint, modifier = Modifier.size(iconSize))
        MiuixIconKind.Refresh -> Icon(MiuixIcons.Refresh, action.contentDescription, tint = tint, modifier = Modifier.size(iconSize))
        MiuixIconKind.Info -> Icon(MiuixIcons.Info, action.contentDescription, tint = tint, modifier = Modifier.size(iconSize))
        MiuixIconKind.Drawable -> Icon(
            painter = painterResource(action.drawableRes),
            contentDescription = action.contentDescription,
            tint = tint,
            modifier = Modifier.size(iconSize),
        )
    }
}

@Composable
private fun EmbeddedViewPage(page: MiuixPageState.EmbeddedView) {
    AndroidView(
        factory = page.factory,
        modifier = Modifier.fillMaxSize(),
    )
}

@Composable
private fun TextDocumentPage(
    page: MiuixPageState.TextDocument,
    onBack: () -> Unit,
) {
    val scrollBehavior = MiuixScrollBehavior()
    val scrollState = rememberScrollState()
    var showOverflow by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = page.title,
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.padding(start = 12.dp)) {
                        Icon(MiuixIcons.Back, contentDescription = "Back", tint = MiuixTheme.colorScheme.onBackground)
                    }
                },
                actions = {
                    if (page.overflowMenu.isNotEmpty()) {
                        Box(modifier = Modifier.padding(end = 8.dp)) {
                            IconButton(onClick = { showOverflow = true }) {
                                Icon(MiuixIcons.More, contentDescription = "More", tint = MiuixTheme.colorScheme.onBackground)
                            }
                            WindowListPopup(
                                show = showOverflow,
                                alignment = PopupPositionProvider.Align.TopEnd,
                                onDismissRequest = { showOverflow = false },
                            ) {
                                ListPopupColumn {
                                    page.overflowMenu.forEachIndexed { idx, item ->
                                        DropdownImpl(
                                            text = item.title,
                                            optionSize = page.overflowMenu.size,
                                            isSelected = false,
                                            index = idx,
                                            onSelectedIndexChange = {
                                                showOverflow = false
                                                item.onClick()
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .scrollEndHaptic()
                .overScrollVertical()
                .nestedScroll(scrollBehavior.nestedScrollConnection)
                .verticalScroll(scrollState)
                .padding(innerPadding)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!page.subtitle.isNullOrBlank()) {
                SmallTitle(text = page.subtitle)
            }
            Card(modifier = Modifier.fillMaxWidth()) {
                SelectionContainer {
                    Text(
                        text = page.text,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        color = MiuixTheme.colorScheme.onSurface,
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun LoadingPage(
    page: MiuixPageState.Loading,
    onBack: () -> Unit,
) {
    val scrollBehavior = MiuixScrollBehavior()
    Scaffold(
        topBar = {
            TopAppBar(
                title = page.title,
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    if (page.showBack) {
                        IconButton(onClick = onBack, modifier = Modifier.padding(start = 12.dp)) {
                            Icon(MiuixIcons.Back, contentDescription = "Back", tint = MiuixTheme.colorScheme.onBackground)
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            contentAlignment = Alignment.Center,
        ) {
            InfiniteProgressIndicator()
        }
    }
}

@Composable
private fun StandardListPage(
    page: MiuixPageState.StandardList,
    onBack: () -> Unit,
) {
    val scrollBehavior = MiuixScrollBehavior()
    var showOverflow by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = page.title,
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    if (page.showBack) {
                        IconButton(onClick = onBack, modifier = Modifier.padding(start = 12.dp)) {
                            Icon(MiuixIcons.Back, contentDescription = "Back", tint = MiuixTheme.colorScheme.onBackground)
                        }
                    }
                },
                actions = {
                    page.topActions.forEach { action ->
                        IconButton(
                            onClick = action.onClick,
                            enabled = action.enabled,
                            modifier = Modifier.padding(end = 6.dp),
                        ) {
                            RenderActionIcon(action, MiuixTheme.colorScheme.onBackground)
                        }
                    }
                    if (page.overflowMenu.isNotEmpty()) {
                        Box(modifier = Modifier.padding(end = 8.dp)) {
                            IconButton(onClick = { showOverflow = true }) {
                                Icon(MiuixIcons.More, contentDescription = "More", tint = MiuixTheme.colorScheme.onBackground)
                            }
                            WindowListPopup(
                                show = showOverflow,
                                alignment = PopupPositionProvider.Align.TopEnd,
                                onDismissRequest = { showOverflow = false },
                            ) {
                                ListPopupColumn {
                                    page.overflowMenu.forEachIndexed { idx, item ->
                                        DropdownImpl(
                                            text = item.title,
                                            optionSize = page.overflowMenu.size,
                                            isSelected = false,
                                            index = idx,
                                            onSelectedIndexChange = {
                                                showOverflow = false
                                                item.onClick()
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            page.fabAction?.let { onAdd ->
                FloatingActionButton(onClick = onAdd) {
                    Icon(MiuixIcons.Add, contentDescription = "Add", tint = MiuixTheme.colorScheme.onPrimary)
                }
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .scrollEndHaptic()
                .overScrollVertical()
                .nestedScroll(scrollBehavior.nestedScrollConnection)
                .padding(innerPadding),
            overscrollEffect = null,
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(page.sections.size) { secIdx ->
                val section = page.sections[secIdx]
                RenderSection(section)
            }
        }
    }
}

@Composable
private fun RenderSection(section: MiuixSection) {
    Column(modifier = Modifier.fillMaxWidth()) {
        if (!section.title.isNullOrEmpty()) {
            SmallTitle(text = section.title)
        }
        if (section.items.isNotEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                section.items.forEach { item ->
                    when (item) {
                        is MiuixItem.Switch -> {
                            SwitchPreference(
                                checked = item.checked,
                                onCheckedChange = item.onCheckedChange,
                                title = item.title,
                                summary = item.summary,
                                enabled = item.enabled,
                            )
                        }
                        is MiuixItem.Checkbox -> {
                            CheckboxPreference(
                                checked = item.checked,
                                onCheckedChange = item.onCheckedChange,
                                title = item.title,
                                summary = item.summary,
                                enabled = item.enabled,
                                endActions = {
                                    item.endActions.forEach { act ->
                                        IconButton(
                                            onClick = act.onClick,
                                            enabled = act.enabled,
                                            modifier = Modifier.size(34.dp),
                                        ) {
                                            RenderActionIcon(act, MiuixTheme.colorScheme.onSurfaceVariantSummary, 18.dp)
                                        }
                                    }
                                },
                            )
                        }
                        is MiuixItem.Arrow -> {
                            val startActionSlot: (@Composable () -> Unit)? = if (item.startIconRes != 0) {
                                {
                                    Icon(
                                        painter = painterResource(item.startIconRes),
                                        contentDescription = null,
                                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        modifier = Modifier.padding(end = 16.dp).size(24.dp),
                                    )
                                }
                            } else null

                            if (item.endActions.isNotEmpty()) {
                                ArrowPreference(
                                    title = item.title,
                                    summary = item.summary,
                                    enabled = item.enabled,
                                    startAction = startActionSlot,
                                    endActions = {
                                        item.endActions.forEach { act ->
                                            IconButton(
                                                onClick = act.onClick,
                                                enabled = act.enabled,
                                                modifier = Modifier.size(34.dp),
                                            ) {
                                                RenderActionIcon(act, MiuixTheme.colorScheme.onSurfaceVariantSummary, 18.dp)
                                            }
                                        }
                                    },
                                    onClick = item.onClick,
                                )
                            } else if (!item.showArrow) {
                                ArrowPreference(
                                    title = item.title,
                                    summary = item.summary,
                                    enabled = item.enabled,
                                    startAction = startActionSlot,
                                    endActions = {},
                                    onClick = item.onClick,
                                )
                            } else {
                                ArrowPreference(
                                    title = item.title,
                                    summary = item.summary,
                                    enabled = item.enabled,
                                    startAction = startActionSlot,
                                    onClick = item.onClick,
                                )
                            }
                        }
                        is MiuixItem.Dropdown -> {
                            WindowDropdownPreference(
                                items = item.items,
                                selectedIndex = item.selectedIndex.coerceIn(0, (item.items.size - 1).coerceAtLeast(0)),
                                title = item.title,
                                summary = item.summary,
                                enabled = item.enabled,
                                onSelectedIndexChange = item.onSelectedIndexChange,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ThemePageContent(
    page: MiuixPageState.ThemePage,
    onBack: () -> Unit,
) {
    val scrollBehavior = MiuixScrollBehavior()
    Scaffold(
        topBar = {
            TopAppBar(
                title = page.title,
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.padding(start = 12.dp)) {
                        Icon(MiuixIcons.Back, contentDescription = "Back", tint = MiuixTheme.colorScheme.onBackground)
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(170.dp)
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .clip(RoundedCornerShape(16.dp)),
                contentAlignment = Alignment.Center,
            ) {
                AndroidView(
                    factory = page.previewFactory,
                    update = page.previewBind,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            TabRow(
                tabs = listOf(page.tabLabels.first, page.tabLabels.second),
                selectedTabIndex = page.selectedTab,
                onTabSelected = page.onTabSelected,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            )

            if (page.selectedTab == 0) {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 148.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .scrollEndHaptic()
                        .overScrollVertical()
                        .nestedScroll(scrollBehavior.nestedScrollConnection),
                    overscrollEffect = null,
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 32.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item(key = "add_new_theme") {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(1.25f)
                                .clickable(onClick = page.onAddTheme),
                        ) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(
                                        imageVector = MiuixIcons.Add,
                                        contentDescription = page.newThemeLabel,
                                        tint = MiuixTheme.colorScheme.primary,
                                        modifier = Modifier.size(32.dp),
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        text = page.newThemeLabel,
                                        style = MiuixTheme.textStyles.body2,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                            }
                        }
                    }

                    items(page.themes, key = { it.name }) { theme ->
                        val borderColor = when {
                            theme.isActive -> MiuixTheme.colorScheme.primary
                            theme.isLightOrDark -> MiuixTheme.colorScheme.secondary
                            else -> Color.Transparent
                        }
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(1.25f)
                                .border(2.dp, borderColor, RoundedCornerShape(16.dp))
                                .clickable { page.onSelectTheme(theme.name) },
                        ) {
                            Column(
                                modifier = Modifier.fillMaxSize().padding(10.dp),
                                verticalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color(theme.backgroundColor))
                                        .padding(8.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.align(Alignment.BottomEnd),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier.size(18.dp).clip(CircleShape).background(Color(theme.keyBackgroundColor)),
                                        )
                                        Box(
                                            modifier = Modifier.size(18.dp).clip(CircleShape).background(Color(theme.accentKeyBackgroundColor)),
                                        )
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = theme.name,
                                        style = MiuixTheme.textStyles.body2,
                                        fontWeight = if (theme.isActive) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (theme.isCustom) {
                                        Row {
                                            IconButton(
                                                onClick = { page.onEditTheme(theme.name) },
                                                modifier = Modifier.size(28.dp),
                                            ) {
                                                Icon(
                                                    MiuixIcons.Edit,
                                                    contentDescription = "Edit",
                                                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            }
                                            IconButton(
                                                onClick = { page.onExportTheme(theme.name) },
                                                modifier = Modifier.size(28.dp),
                                            ) {
                                                Icon(
                                                    MiuixIcons.More,
                                                    contentDescription = "Export",
                                                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .scrollEndHaptic()
                        .overScrollVertical()
                        .nestedScroll(scrollBehavior.nestedScrollConnection),
                    overscrollEffect = null,
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(page.configSections.size) { idx ->
                        RenderSection(page.configSections[idx])
                    }
                }
            }
        }
    }
}

@Composable
private fun RenderDialog(dialog: MiuixDialogState) {
    when (dialog) {
        is MiuixDialogState.Confirm -> {
            WindowDialog(
                show = true,
                title = dialog.title,
                summary = dialog.summary,
                onDismissRequest = dialog.onDismiss,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    dialog.cancelText?.let { cancel ->
                        TextButton(text = cancel, onClick = dialog.onDismiss, modifier = Modifier.weight(1f))
                    }
                    TextButton(
                        text = dialog.confirmText,
                        onClick = dialog.onConfirm,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                    )
                }
            }
        }

        is MiuixDialogState.TextInput -> {
            var text by remember(dialog) { mutableStateOf(dialog.initialValue) }
            var errorMsg by remember(dialog) { mutableStateOf<String?>(null) }
            WindowDialog(
                show = true,
                title = dialog.title,
                summary = dialog.summary,
                onDismissRequest = dialog.onDismiss,
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    TextField(
                        value = text,
                        onValueChange = {
                            text = it
                            errorMsg = dialog.validator?.invoke(it)
                        },
                        label = dialog.hint,
                        singleLine = true,
                        visualTransformation = if (dialog.isPassword) PasswordVisualTransformation() else VisualTransformation.None,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = if (dialog.isNumber) KeyboardType.Number else KeyboardType.Text
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (errorMsg != null) {
                        Spacer(Modifier.height(6.dp))
                        Text(errorMsg!!, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.error)
                    }
                    Spacer(Modifier.height(16.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TextButton(text = dialog.cancelText, onClick = dialog.onDismiss, modifier = Modifier.weight(1f))
                        TextButton(
                            text = dialog.okText,
                            enabled = errorMsg == null,
                            onClick = {
                                val err = dialog.validator?.invoke(text)
                                if (err != null) errorMsg = err else dialog.onConfirm(text)
                            },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                        )
                    }
                }
            }
        }

        is MiuixDialogState.MultiFieldInput -> {
            val values = remember(dialog) {
                mutableStateListOf<String>().apply { addAll(dialog.fields.map { it.initialValue }) }
            }
            var errorMsg by remember(dialog) { mutableStateOf<String?>(null) }
            WindowDialog(
                show = true,
                title = dialog.title,
                onDismissRequest = dialog.onDismiss,
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    dialog.fields.forEachIndexed { idx, spec ->
                        if (idx > 0) Spacer(Modifier.height(8.dp))
                        TextField(
                            value = values[idx],
                            onValueChange = { raw ->
                                values[idx] = if (spec.filterLettersOnly) {
                                    raw.filter { it in 'a'..'z' || it in 'A'..'Z' }
                                } else {
                                    raw
                                }
                                errorMsg = null
                            },
                            label = spec.label,
                            singleLine = spec.singleLine,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = if (spec.isNumber) KeyboardType.Number else KeyboardType.Text
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (errorMsg != null) {
                        Spacer(Modifier.height(6.dp))
                        Text(errorMsg!!, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.error)
                    }
                    Spacer(Modifier.height(16.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (dialog.deleteButtonText != null && dialog.onDeleteButton != null) {
                            TextButton(text = dialog.deleteButtonText, onClick = dialog.onDeleteButton, modifier = Modifier.weight(1f))
                        }
                        if (dialog.extraButtonText != null && dialog.onExtraButton != null) {
                            TextButton(text = dialog.extraButtonText, onClick = dialog.onExtraButton, modifier = Modifier.weight(1f))
                        } else if (dialog.deleteButtonText == null) {
                            TextButton(text = dialog.cancelText, onClick = dialog.onDismiss, modifier = Modifier.weight(1f))
                        }
                        TextButton(
                            text = dialog.okText,
                            onClick = {
                                val list = values.toList()
                                val err = dialog.validator?.invoke(list)
                                if (err != null) errorMsg = err else dialog.onConfirm(list)
                            },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                        )
                    }
                }
            }
        }

        is MiuixDialogState.SeekBar -> {
            var current by remember(dialog) { mutableIntStateOf(dialog.initialValue) }
            val unitSuffix = if (dialog.unit.isNotEmpty()) " ${dialog.unit}" else ""
            val valueText = if (current == dialog.defaultValue && dialog.defaultLabel != null) dialog.defaultLabel else "$current$unitSuffix"
            WindowDialog(show = true, title = dialog.title, onDismissRequest = dialog.onDismiss) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = valueText,
                        style = MiuixTheme.textStyles.headline1,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.height(12.dp))
                    Slider(
                        value = ((current - dialog.min).toFloat() / (dialog.max - dialog.min).coerceAtLeast(1).toFloat()).coerceIn(0f, 1f),
                        onValueChange = { frac ->
                            val raw = dialog.min + (frac * (dialog.max - dialog.min)).roundToInt()
                            val snapped = ((raw - dialog.min + dialog.step / 2) / dialog.step) * dialog.step + dialog.min
                            current = snapped.coerceIn(dialog.min, dialog.max)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(16.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(text = dialog.defaultButtonText, onClick = { current = dialog.defaultValue }, modifier = Modifier.weight(1f))
                        TextButton(text = dialog.cancelText, onClick = dialog.onDismiss, modifier = Modifier.weight(1f))
                        TextButton(
                            text = dialog.okText,
                            onClick = { dialog.onConfirm(current) },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                        )
                    }
                }
            }
        }

        is MiuixDialogState.TwinSeekBar -> {
            var v1 by remember(dialog) { mutableIntStateOf(dialog.initial1) }
            var v2 by remember(dialog) { mutableIntStateOf(dialog.initial2) }
            val unitSuffix = if (dialog.unit.isNotEmpty()) " ${dialog.unit}" else ""
            fun fmt(v: Int, def: Int) = if (v == def && dialog.defaultLabel != null) dialog.defaultLabel else "$v$unitSuffix"
            fun snap(frac: Float): Int {
                val raw = dialog.min + (frac * (dialog.max - dialog.min)).roundToInt()
                return (((raw - dialog.min + dialog.step / 2) / dialog.step) * dialog.step + dialog.min).coerceIn(dialog.min, dialog.max)
            }
            WindowDialog(show = true, title = dialog.title, onDismissRequest = dialog.onDismiss) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text("${dialog.label1}: ${fmt(v1, dialog.default1)}", style = MiuixTheme.textStyles.body1, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(6.dp))
                    Slider(
                        value = ((v1 - dialog.min).toFloat() / (dialog.max - dialog.min).coerceAtLeast(1).toFloat()).coerceIn(0f, 1f),
                        onValueChange = { v1 = snap(it) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(14.dp))
                    Text("${dialog.label2}: ${fmt(v2, dialog.default2)}", style = MiuixTheme.textStyles.body1, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(6.dp))
                    Slider(
                        value = ((v2 - dialog.min).toFloat() / (dialog.max - dialog.min).coerceAtLeast(1).toFloat()).coerceIn(0f, 1f),
                        onValueChange = { v2 = snap(it) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(16.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            text = dialog.defaultButtonText,
                            onClick = { v1 = dialog.default1; v2 = dialog.default2 },
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(text = dialog.cancelText, onClick = dialog.onDismiss, modifier = Modifier.weight(1f))
                        TextButton(
                            text = dialog.okText,
                            onClick = { dialog.onConfirm(v1, v2) },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                        )
                    }
                }
            }
        }

        is MiuixDialogState.SingleChoiceList -> {
            var selected by remember(dialog) { mutableStateOf(dialog.selectedId) }
            WindowDialog(show = true, title = dialog.title, onDismissRequest = dialog.onDismiss) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                        items(dialog.items, key = { it.id }) { item ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (dialog.okText == null) {
                                            dialog.onSelect(item.id)
                                        } else {
                                            selected = item.id
                                        }
                                    }
                                    .padding(vertical = 10.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                if (item.colorBg != null && item.colorAccent != null) {
                                    Box(
                                        modifier = Modifier
                                            .size(24.dp)
                                            .clip(CircleShape)
                                            .background(Color(item.colorBg))
                                            .border(1.5.dp, Color(item.colorAccent), CircleShape),
                                    )
                                }
                                Text(item.label, style = MiuixTheme.textStyles.body1, modifier = Modifier.weight(1f))
                                if (dialog.okText != null) {
                                    RadioButton(selected = item.id == selected, onClick = { selected = item.id })
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TextButton(text = dialog.cancelText, onClick = dialog.onDismiss, modifier = Modifier.weight(1f))
                        dialog.okText?.let { ok ->
                            TextButton(
                                text = ok,
                                enabled = selected != null,
                                onClick = { selected?.let(dialog.onSelect) },
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                            )
                        }
                    }
                }
            }
        }

        is MiuixDialogState.ActionSheet -> {
            WindowDialog(show = true, title = dialog.title, onDismissRequest = dialog.onDismiss) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    dialog.actions.forEach { act ->
                        Text(
                            text = act.title,
                            style = MiuixTheme.textStyles.body1,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClick = act.onClick)
                                .padding(vertical = 12.dp),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    TextButton(text = dialog.cancelText, onClick = dialog.onDismiss, modifier = Modifier.fillMaxWidth())
                }
            }
        }

        is MiuixDialogState.Progress -> {
            WindowDialog(show = true, title = dialog.title, summary = dialog.summary, onDismissRequest = {}) {
                if (dialog.progress != null) {
                    LinearProgressIndicator(progress = dialog.progress, modifier = Modifier.fillMaxWidth())
                } else {
                    Box(modifier = Modifier.fillMaxWidth().height(64.dp), contentAlignment = Alignment.Center) {
                        InfiniteProgressIndicator()
                    }
                }
            }
        }

        is MiuixDialogState.ExportUserData -> {
            var v5Compat by remember(dialog) { mutableStateOf(false) }
            WindowDialog(show = true, title = dialog.title, summary = dialog.summary, onDismissRequest = dialog.onDismiss) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    CheckboxPreference(checked = v5Compat, onCheckedChange = { v5Compat = it }, title = dialog.checkboxTitle)
                    Spacer(Modifier.height(12.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TextButton(text = dialog.cancelText, onClick = dialog.onDismiss, modifier = Modifier.weight(1f))
                        TextButton(
                            text = dialog.okText,
                            onClick = { dialog.onConfirm(v5Compat) },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                        )
                    }
                }
            }
        }

        is MiuixDialogState.NetworkDictDialog -> {
            var url by remember(dialog) { mutableStateOf(dialog.initialUrl) }
            var intervalIdx by remember(dialog) { mutableIntStateOf(dialog.intervalIndex) }
            var wifiOnly by remember(dialog) { mutableStateOf(dialog.wifiOnly) }
            WindowDialog(show = true, title = dialog.title, summary = dialog.summary, onDismissRequest = dialog.onDismiss) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (dialog.showUrlField) {
                        TextField(
                            value = url,
                            onValueChange = { url = it },
                            label = "https://...",
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    WindowDropdownPreference(
                        items = dialog.intervalLabels,
                        selectedIndex = intervalIdx,
                        title = dialog.intervalTitle,
                        onSelectedIndexChange = { intervalIdx = it },
                    )
                    CheckboxPreference(checked = wifiOnly, onCheckedChange = { wifiOnly = it }, title = dialog.wifiOnlyTitle)
                    Spacer(Modifier.height(12.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TextButton(text = dialog.cancelText, onClick = dialog.onDismiss, modifier = Modifier.weight(1f))
                        TextButton(
                            text = dialog.okText,
                            enabled = !dialog.showUrlField || url.isNotBlank(),
                            onClick = { dialog.onConfirm(url.trim(), intervalIdx, wifiOnly) },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                        )
                    }
                }
            }
        }

        is MiuixDialogState.TableConfDictDialog -> {
            WindowDialog(show = true, title = dialog.title, onDismissRequest = dialog.onDismiss) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    ArrowPreference(title = dialog.confTitle, summary = dialog.confName, onClick = dialog.onPickConf)
                    ArrowPreference(title = dialog.dictTitle, summary = dialog.dictName, onClick = dialog.onPickDict)
                    Spacer(Modifier.height(16.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TextButton(text = dialog.cancelText, onClick = dialog.onDismiss, modifier = Modifier.weight(1f))
                        TextButton(
                            text = dialog.okText,
                            enabled = dialog.canConfirm,
                            onClick = dialog.onConfirm,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                        )
                    }
                }
            }
        }

        is MiuixDialogState.AndroidViewDialog -> {
            WindowDialog(show = true, title = dialog.title, onDismissRequest = dialog.onDismiss) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    AndroidView(factory = dialog.viewFactory, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(16.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TextButton(text = dialog.cancelText, onClick = dialog.onDismiss, modifier = Modifier.weight(1f))
                        TextButton(
                            text = dialog.okText,
                            onClick = dialog.onConfirm,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                        )
                    }
                }
            }
        }
    }
}
