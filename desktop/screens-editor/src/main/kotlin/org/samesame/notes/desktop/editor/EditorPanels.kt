@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package org.samesame.notes.desktop.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import org.samesame.notes.core.commands.CommandIds
import org.samesame.notes.core.designsystem.component.ChromeIconButton
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.menu.AppContextMenu
import org.samesame.notes.core.designsystem.menu.MenuEntry
import org.samesame.notes.core.designsystem.menu.MenuItem
import org.samesame.notes.core.designsystem.menu.MenuDivider
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.ink.brush.PenCatalog
import org.samesame.notes.core.model.PenType
import org.samesame.notes.desktop.strings.Res
import org.samesame.notes.desktop.strings.stringResource
import org.samesame.notes.feature.composer.panels.ColorPalettes
import org.samesame.notes.feature.composer.panels.ComposerColors
import org.samesame.notes.feature.composer.panels.EraserMode
import org.samesame.notes.feature.composer.panels.Hsv
import org.samesame.notes.feature.composer.panels.SelectionShape
import org.samesame.notes.feature.composer.panels.TextSizeCatalog
import org.samesame.notes.feature.composer.panels.hsvColor
import org.samesame.notes.feature.composer.toolbar.ColorTarget
import org.samesame.notes.feature.composer.toolbar.Menu
import org.samesame.notes.feature.composer.toolbar.Panel
import org.samesame.notes.feature.composer.toolbar.ToolbarIntent
import org.samesame.notes.core.model.Limits
import org.samesame.notes.desktop.editor.api.BodyTextCommand

/** Renders anchored popover panels above the toolbar, Insert/Overflow top-bar menus, and canvas right-click menu. */
@Composable
fun EditorOverlayMenusAndPanels(
    c: DesktopEditorController,
    containerSize: IntSize,
    insertAnchorX: Int,
    overflowAnchorX: Int,
    modifier: Modifier = Modifier,
) {
    val tb = c.toolbarState
    val colors = SameSameTheme.colors

    // Top-bar menus (Insert / Overflow)
    if (tb.menu == Menu.Insert || tb.menu == Menu.Overflow) {
        Box(
            Modifier
                .fillMaxSize()
                .clickable(remember { MutableInteractionSource() }, indication = null) {
                    c.dispatch(ToolbarIntent.CloseMenu)
                },
        ) {
            var cardSize by remember { mutableStateOf(IntSize.Zero) }
            val anchorX = if (tb.menu == Menu.Insert) insertAnchorX else overflowAnchorX
            val x = (anchorX - cardSize.width + 32).coerceIn(12, (containerSize.width - cardSize.width - 12).coerceAtLeast(12))
            Box(
                Modifier
                    .offset { IntOffset(x, 48) }
                    .onSizeChanged { cardSize = it }
                    .clickable(remember { MutableInteractionSource() }, indication = null) {},
            ) {
                if (tb.menu == Menu.Insert) InsertMenuPopover(c) else OverflowMenuPopover(c)
            }
        }
    }

    // Floating panels anchored above the bottom toolbar
    val panel = tb.panel
    if (panel != null && tb.menu == null) {
        if (panel is Panel.ColorPicker) {
            DesktopColorPickerDialog(
                c = c,
                target = panel.target,
                onDismiss = { c.dispatch(ToolbarIntent.CloseColorPicker) },
            )
        } else {
            Box(
                Modifier
                    .fillMaxSize()
                    .clickable(remember { MutableInteractionSource() }, indication = null) {
                        c.dispatch(ToolbarIntent.ClosePanel)
                    },
            ) {
                var panelSize by remember { mutableStateOf(IntSize.Zero) }
                val anchor = computePopoverAnchor(
                    anchorCenterX = if (c.activeToolAnchorX > 0) c.activeToolAnchorX else containerSize.width / 2,
                    anchorTopY = (containerSize.height - 72).coerceAtLeast(100),
                    popoverSize = panelSize,
                    containerSize = containerSize,
                )
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = colors.elevated,
                    shadowElevation = 10.dp,
                    border = BorderStroke(1.dp, colors.divider),
                    modifier = Modifier
                        .offset { anchor }
                        .onSizeChanged { panelSize = it }
                        .clickable(remember { MutableInteractionSource() }, indication = null) {},
                ) {
                    when (panel) {
                        Panel.PenSettings -> PenSettingsPopover(c)
                        Panel.HighlighterSettings -> HighlighterPopover(c)
                        Panel.Eraser -> EraserPopover(c)
                        Panel.SelectionMode -> SelectionPopover(c)
                        Panel.ChangeStyle -> ChangeStylePopover(c)
                        Panel.TextOptions -> TextOptionsPopover(c)
                        Panel.FontColor -> TextColorPopover(c, isHighlight = false)
                        Panel.Highlight -> TextColorPopover(c, isHighlight = true)
                        Panel.FontSize -> FontSizePopover(c)
                        is Panel.ColorPicker -> Unit
                    }
                }
            }
        }
    }

    // Canvas right-click context menu
    val ctx = c.contextMenu
    if (ctx != null) {
        val entries: List<MenuEntry> = buildList {
            ctx.items.forEach { item ->
                if (item.separatorBefore && isNotEmpty()) add(MenuDivider)
                add(
                    MenuItem(
                        label = item.label,
                        enabled = item.enabled,
                        checked = item.checked,
                        onClick = { c.performCanvasMenuAction(item.action) },
                    ),
                )
            }
        }
        AppContextMenu(
            expanded = true,
            onDismissRequest = c::dismissContextMenu,
            entries = entries,
            position = ctx.positionPx,
        )
    }
}

@Composable
private fun InsertMenuPopover(c: DesktopEditorController) {
    val colors = SameSameTheme.colors
    val items = insertMenuItems(
        strings = c.env.strings,
        drawingAvailable = c.env.inkCapture.isAvailable,
        hasFilesLibrary = c.env.filesRepo != null,
        voiceAvailable = c.env.mediaHost.voiceRecordingAvailable,
    )
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.elevated,
        shadowElevation = 10.dp,
        border = BorderStroke(1.dp, colors.divider),
        modifier = Modifier.width(292.dp),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                InsertTile(items[0], AppIcons.Image, stringResource(Res.string.feature_composer_menu_image), Modifier.weight(1f)) {
                    c.dispatch(ToolbarIntent.CloseMenu); c.runInsertAction(InsertAction.Image)
                }
                InsertTile(items[1], AppIcons.Camera, stringResource(Res.string.feature_composer_menu_camera), Modifier.weight(1f)) {
                    c.dispatch(ToolbarIntent.CloseMenu); c.runInsertAction(InsertAction.Camera)
                }
            }
            Row(Modifier.fillMaxWidth()) {
                InsertTile(items[2], AppIcons.PdfAdd, stringResource(Res.string.feature_composer_menu_pdf), Modifier.weight(1f)) {
                    c.dispatch(ToolbarIntent.CloseMenu); c.runInsertAction(InsertAction.Pdf)
                }
                Spacer(Modifier.weight(1f).padding(start = 8.dp))
            }
            HorizontalDivider(color = colors.divider)
            items.drop(3).forEach { item ->
                val (icon, label) = when (item.action) {
                    InsertAction.VoiceRecording -> AppIcons.Mic to stringResource(Res.string.feature_composer_menu_voice)
                    InsertAction.Drawing -> AppIcons.Palette to stringResource(Res.string.feature_composer_menu_drawing)
                    InsertAction.TextBox -> AppIcons.TextBox to stringResource(Res.string.feature_composer_menu_textbox)
                    InsertAction.FromFiles -> AppIcons.Folder to stringResource(Res.string.feature_composer_files_from_files)
                    else -> AppIcons.Add to ""
                }
                val row: @Composable () -> Unit = {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(enabled = item.enabled) {
                                c.dispatch(ToolbarIntent.CloseMenu)
                                c.runInsertAction(item.action)
                            }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        val tint = if (item.enabled) colors.textPrimary else colors.textSecondary.copy(alpha = 0.55f)
                        Icon(icon, null, Modifier.size(18.dp), tint = tint)
                        Text(label, color = tint, fontSize = 14.sp)
                    }
                }
                if (item.tooltip != null) WithTooltip(item.tooltip) { row() } else row()
            }
        }
    }
}

@Composable
private fun InsertTile(
    model: InsertMenuItemModel,
    icon: ImageVector,
    label: String,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val colors = SameSameTheme.colors
    val tint = if (model.enabled) colors.textPrimary else colors.textSecondary.copy(alpha = 0.55f)
    val content: @Composable () -> Unit = {
        Row(
            modifier
                .clip(RoundedCornerShape(10.dp))
                .border(1.dp, colors.divider, RoundedCornerShape(10.dp))
                .clickable(enabled = model.enabled, onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(icon, null, Modifier.size(18.dp), tint = tint)
            Text(label, color = tint, fontSize = 13.sp, maxLines = 1)
        }
    }
    if (model.tooltip != null) WithTooltip(model.tooltip) { content() } else content()
}

@Composable
private fun OverflowMenuPopover(c: DesktopEditorController) {
    val colors = SameSameTheme.colors
    val tb = c.toolbarState
    val pages = c.documentState?.pages.orEmpty()
    val actions = overflowMenuActions(
        tb = tb,
        canDeletePage = pages.size > 1,
        showLockUnlock = c.noteRow != null,
    )
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.elevated,
        shadowElevation = 10.dp,
        border = BorderStroke(1.dp, colors.divider),
        modifier = Modifier.width(248.dp),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val iconRow = mutableListOf<OverflowAction>()
            actions.forEach { action ->
                if (action == OverflowAction.Favourite || action == OverflowAction.LockUnlock ||
                    action == OverflowAction.Share || action == OverflowAction.Delete
                ) {
                    iconRow += action
                } else {
                    val label = when (action) {
                        OverflowAction.PageSorter -> stringResource(Res.string.feature_composer_ov_page_sorter)
                        OverflowAction.PageTemplate -> stringResource(Res.string.feature_composer_ov_page_template)
                        OverflowAction.PageSettings -> stringResource(Res.string.feature_composer_ov_page_settings)
                        OverflowAction.PageView -> stringResource(Res.string.feature_composer_ov_page_view)
                        OverflowAction.FullScreen -> stringResource(Res.string.feature_composer_ov_full_screen)
                        OverflowAction.Tags -> stringResource(Res.string.feature_composer_ov_tags)
                        OverflowAction.VersionHistory -> stringResource(Res.string.feature_composer_ov_version_history)
                        OverflowAction.SaveAsFile -> stringResource(Res.string.feature_composer_ov_save_as_file)
                        OverflowAction.DeletePage -> stringResource(Res.string.feature_composer_ov_delete_page)
                        else -> ""
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                c.dispatch(ToolbarIntent.CloseMenu)
                                c.runOverflowAction(action)
                            }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(label, color = colors.textPrimary, fontSize = 14.sp)
                    }
                    if (action == OverflowAction.PageSettings || action == OverflowAction.PageView) {
                        HorizontalDivider(color = colors.divider, modifier = Modifier.padding(vertical = 4.dp))
                    }
                }
            }
            if (iconRow.isNotEmpty()) {
                HorizontalDivider(color = colors.divider, modifier = Modifier.padding(vertical = 4.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    iconRow.forEach { a ->
                        val (icon, label, selected) = when (a) {
                            OverflowAction.Favourite -> Triple(
                                if (c.noteMeta.favorite) AppIcons.StarFilled else AppIcons.Star,
                                stringResource(Res.string.feature_composer_ov_favourite),
                                c.noteMeta.favorite,
                            )
                            OverflowAction.LockUnlock -> Triple(
                                if (c.noteRow?.isLocked == true) AppIcons.Unlock else AppIcons.Lock,
                                stringResource(if (c.noteRow?.isLocked == true) Res.string.feature_composer_unlock else Res.string.feature_composer_ov_lock),
                                false,
                            )
                            OverflowAction.Share -> Triple(AppIcons.Share, stringResource(Res.string.feature_composer_ov_share), false)
                            OverflowAction.Delete -> Triple(AppIcons.Trash, stringResource(Res.string.feature_composer_ov_delete), false)
                            else -> Triple(AppIcons.More, "", false)
                        }
                        ChromeIconButton(icon, label, selected = selected, onClick = {
                            c.dispatch(ToolbarIntent.CloseMenu)
                            c.runOverflowAction(a)
                        })
                    }
                }
            }
        }
    }
}

@Composable
private fun PenSettingsPopover(c: DesktopEditorController) {
    val s = c.sessionOrNull ?: return
    val colors = SameSameTheme.colors
    val prefs = c.toolsState.prefs
    Column(Modifier.width(316.dp).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(Res.string.feature_composer_pen_preset), color = colors.textPrimary, fontWeight = FontWeightMedium, fontSize = 13.sp)
            ChromeIconButton(AppIcons.Star, stringResource(Res.string.feature_composer_pen_favourite), onClick = { c.addCurrentAsFavoritePen(false) })
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            PenCatalog.pens.forEach { spec ->
                val label = when (spec.type) {
                    PenType.Fountain -> stringResource(Res.string.feature_composer_pen_fountain)
                    PenType.Calligraphy -> stringResource(Res.string.feature_composer_pen_calligraphy)
                    PenType.Pen -> stringResource(Res.string.feature_composer_pen_pen)
                    PenType.Pencil -> stringResource(Res.string.feature_composer_pen_pencil)
                    else -> stringResource(Res.string.feature_composer_pen_brush)
                }
                val selected = prefs.penType == spec.type
                Box(
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) colors.accent.copy(alpha = 0.16f) else Color.Transparent)
                        .border(1.dp, if (selected) colors.accent else colors.divider, RoundedCornerShape(8.dp))
                        .clickable { s.toolController.updatePrefs { it.copy(penType = spec.type) } }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                ) {
                    Text(label.take(5), color = if (selected) colors.accent else colors.textPrimary, fontSize = 11.sp)
                }
            }
        }
        SizeWheelSlider(
            label = "${stringResource(Res.string.feature_composer_pen_size)}: ${prefs.penLevel}",
            value = prefs.penLevel.toFloat(),
            range = 1f..100f,
            onValueChange = { lv -> s.toolController.updatePrefs { it.copy(penLevel = lv.toInt().coerceIn(1, 100)) } },
        )
        SwatchGridBlock(
            selectedArgb = prefs.penColor,
            recentColors = prefs.recentColors,
            paletteSets = prefs.paletteSets,
            dark = colors.isDark,
            onPick = { argb ->
                s.toolController.updatePrefs { it.copy(penColor = argb) }
                s.toolController.addRecentColor(argb)
            },
            onCustom = { c.dispatch(ToolbarIntent.OpenColorPicker(ColorTarget.Pen)) },
        )
        if (prefs.favoritePens.isNotEmpty()) {
            FavoritePenStrip(c)
        }
    }
}

@Composable
private fun HighlighterPopover(c: DesktopEditorController) {
    val s = c.sessionOrNull ?: return
    val colors = SameSameTheme.colors
    val prefs = c.toolsState.prefs
    Column(Modifier.width(316.dp).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(Res.string.feature_composer_tool_highlighter), color = colors.textPrimary, fontWeight = FontWeightMedium, fontSize = 13.sp)
            ChromeIconButton(AppIcons.Star, stringResource(Res.string.feature_composer_pen_favourite), onClick = { c.addCurrentAsFavoritePen(true) })
        }
        val tipLabels = listOf(
            stringResource(Res.string.feature_composer_highlighter_tip_1),
            stringResource(Res.string.feature_composer_highlighter_tip_2),
            stringResource(Res.string.feature_composer_highlighter_tip_3),
            stringResource(Res.string.feature_composer_highlighter_tip_4),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            tipLabels.forEachIndexed { i, title ->
                val selected = prefs.highlighterTip == i
                Box(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) colors.accent.copy(alpha = 0.16f) else Color.Transparent)
                        .border(1.dp, if (selected) colors.accent else colors.divider, RoundedCornerShape(8.dp))
                        .clickable { s.toolController.updatePrefs { it.copy(highlighterTip = i) } }
                        .padding(vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("${i + 1}", color = if (selected) colors.accent else colors.textPrimary, fontSize = 12.sp)
                }
            }
        }
        SizeWheelSlider(
            label = "${stringResource(Res.string.feature_composer_pen_size)}: ${prefs.highlighterLevel}",
            value = prefs.highlighterLevel.toFloat(),
            range = 1f..100f,
            onValueChange = { lv -> s.toolController.updatePrefs { it.copy(highlighterLevel = lv.toInt().coerceIn(1, 100)) } },
        )
        SizeWheelSlider(
            label = "${prefs.highlighterOpacity}%",
            value = prefs.highlighterOpacity.toFloat(),
            range = 10f..100f,
            onValueChange = { op -> s.toolController.updatePrefs { it.copy(highlighterOpacity = op.toInt().coerceIn(10, 100)) } },
        )
        SwatchGridBlock(
            selectedArgb = prefs.highlighterColor,
            recentColors = prefs.recentColors,
            paletteSets = prefs.paletteSets,
            dark = colors.isDark,
            onPick = { argb ->
                s.toolController.updatePrefs { it.copy(highlighterColor = argb) }
                s.toolController.addRecentColor(argb)
            },
            onCustom = { c.dispatch(ToolbarIntent.OpenColorPicker(ColorTarget.Highlighter)) },
        )
    }
}

@Composable
private fun EraserPopover(c: DesktopEditorController) {
    val s = c.sessionOrNull ?: return
    val colors = SameSameTheme.colors
    val tools = c.toolsState
    Column(Modifier.width(280.dp).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(Res.string.feature_composer_eraser_title), color = colors.textPrimary, fontWeight = FontWeightMedium, fontSize = 14.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RadioChip(
                label = stringResource(Res.string.feature_composer_eraser_stroke),
                selected = tools.eraserMode == EraserMode.Stroke,
                modifier = Modifier.weight(1f),
            ) { s.toolController.setEraserMode(EraserMode.Stroke) }
            RadioChip(
                label = stringResource(Res.string.feature_composer_eraser_area),
                selected = tools.eraserMode == EraserMode.Area,
                modifier = Modifier.weight(1f),
            ) { s.toolController.setEraserMode(EraserMode.Area) }
        }
        SizeWheelSlider(
            label = "${stringResource(Res.string.feature_composer_pen_size)}: ${tools.prefs.eraserSize}",
            value = tools.prefs.eraserSize.toFloat(),
            range = 1f..10f,
            onValueChange = { sz -> s.toolController.updatePrefs { it.copy(eraserSize = sz.toInt().coerceIn(1, 10)) } },
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(Res.string.feature_composer_eraser_highlighter_only), color = colors.textPrimary, fontSize = 13.sp)
            Switch(
                checked = tools.prefs.eraserHighlighterOnly,
                onCheckedChange = { v -> s.toolController.updatePrefs { it.copy(eraserHighlighterOnly = v) } },
            )
        }
        Button(
            onClick = { c.openDialog(DialogKind.EraseAll) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(Res.string.feature_composer_eraser_all))
        }
    }
}

@Composable
private fun SelectionPopover(c: DesktopEditorController) {
    val s = c.sessionOrNull ?: return
    val colors = SameSameTheme.colors
    val tools = c.toolsState
    Column(Modifier.width(280.dp).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(Res.string.feature_composer_selection_title), color = colors.textPrimary, fontWeight = FontWeightMedium, fontSize = 14.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RadioChip(
                label = stringResource(Res.string.feature_composer_selection_lasso),
                selected = tools.selectionShape == SelectionShape.Lasso,
                modifier = Modifier.weight(1f),
            ) { s.toolController.setSelectionShape(SelectionShape.Lasso) }
            RadioChip(
                label = stringResource(Res.string.feature_composer_selection_rectangle),
                selected = tools.selectionShape == SelectionShape.Rectangle,
                modifier = Modifier.weight(1f),
            ) { s.toolController.setSelectionShape(SelectionShape.Rectangle) }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(Res.string.feature_composer_selection_partial), color = colors.textPrimary, fontSize = 13.sp, modifier = Modifier.weight(1f))
            Switch(
                checked = tools.prefs.selectionIncludePartial,
                onCheckedChange = { v -> s.toolController.updatePrefs { it.copy(selectionIncludePartial = v) } },
            )
        }
    }
}

@Composable
private fun ChangeStylePopover(c: DesktopEditorController) {
    val s = c.sessionOrNull ?: return
    val colors = SameSameTheme.colors
    var sizeLevel by remember { mutableIntStateOf(30) }
    Column(Modifier.width(300.dp).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(Res.string.feature_composer_change_style), color = colors.textPrimary, fontWeight = FontWeightMedium, fontSize = 14.sp)
        SizeWheelSlider(
            label = "${stringResource(Res.string.feature_composer_pen_size)}: $sizeLevel",
            value = sizeLevel.toFloat(),
            range = 1f..100f,
            onValueChange = { lv ->
                sizeLevel = lv.toInt().coerceIn(1, 100)
                s.restyleSelection(sizePu = PenCatalog.pens.first().widthPu(sizeLevel))
            },
        )
        SwatchGridBlock(
            selectedArgb = null,
            recentColors = c.toolsState.prefs.recentColors,
            paletteSets = c.toolsState.prefs.paletteSets,
            dark = colors.isDark,
            onPick = { argb ->
                s.restyleSelection(colorArgb = argb.toInt())
                s.toolController.addRecentColor(argb)
            },
            onCustom = { c.dispatch(ToolbarIntent.OpenColorPicker(ColorTarget.ChangeStyle)) },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TextOptionsPopover(c: DesktopEditorController) {
    val colors = SameSameTheme.colors
    Column(Modifier.width(292.dp).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(Res.string.feature_composer_text_options), color = colors.textPrimary, fontWeight = FontWeightMedium, fontSize = 14.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                AppIcons.Bold to CommandIds.Bold,
                AppIcons.Italic to CommandIds.Italic,
                AppIcons.Underline to CommandIds.Underline,
                AppIcons.Strikethrough to CommandIds.Strikethrough,
                AppIcons.AlignLeft to CommandIds.AlignLeft,
                AppIcons.AlignCenter to CommandIds.AlignCentre,
                AppIcons.AlignRight to CommandIds.AlignRight,
                AppIcons.Bullets to CommandIds.Bullets,
                AppIcons.Numbering to CommandIds.Numbering,
                AppIcons.Indent to CommandIds.Indent,
                AppIcons.Outdent to CommandIds.Outdent,
            ).forEach { (icon, id) ->
                ChromeIconButton(
                    icon = icon,
                    contentDescription = c.env.registry.command(id)?.label ?: id.value,
                    onClick = { c.env.registry.invoke(id) },
                    shortcut = c.env.registry.shortcutText(id),
                )
            }
        }
        if (!c.bodyEditable) {
            Text(stringResource(Res.string.desktop_editor_text_readonly), color = colors.textSecondary, fontSize = 11.sp)
        }
    }
}

@Composable
private fun TextColorPopover(c: DesktopEditorController, isHighlight: Boolean) {
    val colors = SameSameTheme.colors
    Column(Modifier.width(280.dp).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            stringResource(if (isHighlight) Res.string.feature_composer_highlight_colour else Res.string.feature_composer_font_colour),
            color = colors.textPrimary,
            fontWeight = FontWeightMedium,
            fontSize = 14.sp,
        )
        SwatchGridBlock(
            selectedArgb = null,
            recentColors = c.toolsState.prefs.recentColors,
            paletteSets = c.toolsState.prefs.paletteSets,
            dark = colors.isDark,
            onPick = { argb ->
                c.performText(if (isHighlight) BodyTextCommand.Highlight(argb) else BodyTextCommand.FontColour(argb))
                c.sessionOrNull?.toolController?.addRecentColor(argb)
            },
            onCustom = {
                c.dispatch(ToolbarIntent.OpenColorPicker(if (isHighlight) ColorTarget.Highlight else ColorTarget.FontColor))
            },
        )
    }
}

@Composable
private fun FontSizePopover(c: DesktopEditorController) {
    val colors = SameSameTheme.colors
    Column(Modifier.width(180.dp).heightIn(max = 320.dp).verticalScroll(rememberScrollState()).padding(8.dp)) {
        listOf(
            stringResource(Res.string.feature_composer_heading_1) to BodyTextCommand.FontSize(TextSizeCatalog.Heading.H1.size.toFloat(), bold = true),
            stringResource(Res.string.feature_composer_heading_2) to BodyTextCommand.FontSize(TextSizeCatalog.Heading.H2.size.toFloat(), bold = true),
            stringResource(Res.string.feature_composer_heading_3) to BodyTextCommand.FontSize(TextSizeCatalog.Heading.H3.size.toFloat(), bold = true),
            stringResource(Res.string.feature_composer_body) to BodyTextCommand.FontSize(Limits.DEFAULT_FONT_SIZE),
        ).forEach { (h, pick) ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable {
                    c.dispatch(ToolbarIntent.ClosePanel)
                    c.performText(pick)
                }.padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text(h, color = colors.textPrimary, fontSize = 13.sp)
            }
        }
        HorizontalDivider(color = colors.divider, modifier = Modifier.padding(vertical = 4.dp))
        TextSizeCatalog.SIZES.forEach { pt ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable {
                    c.dispatch(ToolbarIntent.ClosePanel)
                    c.performText(BodyTextCommand.FontSize(pt.toFloat()))
                }.padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Text("$pt", color = colors.textPrimary, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun SwatchGridBlock(
    selectedArgb: Long?,
    recentColors: List<Long>,
    paletteSets: List<Int>,
    dark: Boolean,
    onPick: (Long) -> Unit,
    onCustom: () -> Unit,
) {
    val colors = SameSameTheme.colors
    val setId = paletteSets.firstOrNull() ?: 1
    val swatches = ColorPalettes.colors(setId, dark)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (recentColors.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                recentColors.take(7).forEach { argb ->
                    SwatchDot(Color(argb.toInt()), selected = selectedArgb == argb) { onPick(argb) }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            swatches.take(7).forEach { swatch ->
                val argb = swatch.toArgb().toLong() and 0xFFFFFFFFL
                SwatchDot(swatch, selected = selectedArgb == argb) { onPick(argb) }
            }
            Box(
                Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(colors.card)
                    .border(1.dp, colors.divider, CircleShape)
                    .clickable(onClick = onCustom),
                contentAlignment = Alignment.Center,
            ) {
                Icon(AppIcons.Palette, null, Modifier.size(14.dp), tint = colors.textPrimary)
            }
        }
    }
}

@Composable
private fun SwatchDot(color: Color, selected: Boolean, onClick: () -> Unit) {
    val border = if (selected) SameSameTheme.colors.accent else SameSameTheme.colors.divider
    Box(
        Modifier
            .size(24.dp)
            .clip(CircleShape)
            .background(color)
            .border(if (selected) 2.5.dp else 1.dp, border, CircleShape)
            .clickable(onClick = onClick),
    )
}

@Composable
private fun FavoritePenStrip(c: DesktopEditorController) {
    val colors = SameSameTheme.colors
    val favs = c.toolsState.prefs.favoritePens
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        HorizontalDivider(color = colors.divider)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            favs.take(9).forEachIndexed { idx, fav ->
                Box(
                    Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(Color(fav.color.toInt()).copy(alpha = 0.25f))
                        .border(1.dp, Color(fav.color.toInt()), CircleShape)
                        .pointerInput(fav) {
                            awaitPointerEventScope {
                                while (true) {
                                    val e = awaitPointerEvent()
                                    if (e.type == PointerEventType.Press && (e.button == PointerButton.Secondary || e.buttons.isSecondaryPressed)) {
                                        c.removeFavoritePen(fav)
                                        e.changes.forEach { it.consume() }
                                    }
                                }
                            }
                        }
                        .clickable { c.applyFavoritePen(fav) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("${idx + 1}", color = colors.textPrimary, fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
private fun DesktopColorPickerDialog(
    c: DesktopEditorController,
    target: ColorTarget,
    onDismiss: () -> Unit,
) {
    val colors = SameSameTheme.colors
    val s = c.sessionOrNull
    var h by remember { mutableFloatStateOf(210f) }
    var sat by remember { mutableFloatStateOf(0.8f) }
    var v by remember { mutableFloatStateOf(0.95f) }
    val preview = hsvColor(h, sat, v)
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(16.dp), color = colors.elevated, modifier = Modifier.width(340.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(36.dp).clip(CircleShape).background(preview).border(1.dp, colors.divider, CircleShape))
                    Text(stringResource(Res.string.feature_composer_colour_settings), color = colors.textPrimary, fontSize = 15.sp, fontWeight = FontWeightMedium)
                }
                SizeWheelSlider("Hue ${h.toInt()}°", h, 0f..360f) { h = it }
                SizeWheelSlider("Sat ${(sat * 100).toInt()}%", sat * 100f, 0f..100f) { sat = it / 100f }
                SizeWheelSlider("Val ${(v * 100).toInt()}%", v * 100f, 0f..100f) { v = it / 100f }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text(stringResource(Res.string.feature_composer_cancel)) }
                    Button(onClick = {
                        val argb = preview.toArgb().toLong() and 0xFFFFFFFFL
                        if (s != null) {
                            when (target) {
                                ColorTarget.Pen -> s.toolController.updatePrefs { it.copy(penColor = argb) }
                                ColorTarget.Highlighter -> s.toolController.updatePrefs { it.copy(highlighterColor = argb) }
                                ColorTarget.ChangeStyle -> s.restyleSelection(colorArgb = argb.toInt())
                                ColorTarget.FontColor -> c.performText(BodyTextCommand.FontColour(argb))
                                ColorTarget.Highlight -> c.performText(BodyTextCommand.Highlight(argb))
                            }
                            s.toolController.addRecentColor(argb)
                        }
                        onDismiss()
                    }) {
                        Text(stringResource(Res.string.feature_composer_done))
                    }
                }
            }
        }
    }
}

@Composable
private fun SizeWheelSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
) {
    val colors = SameSameTheme.colors
    Column(
        Modifier.pointerInput(value, range) {
            awaitPointerEventScope {
                while (true) {
                    val e = awaitPointerEvent()
                    if (e.type == PointerEventType.Scroll) {
                        val dy = e.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                        val step = ((range.endInclusive - range.start) / 25f).coerceAtLeast(1f)
                        val next = (value - dy * step).coerceIn(range.start, range.endInclusive)
                        onValueChange(next)
                        e.changes.forEach { it.consume() }
                    }
                }
            }
        },
    ) {
        Text(label, color = colors.textSecondary, fontSize = 12.sp)
        Slider(value = value, onValueChange = onValueChange, valueRange = range)
    }
}

@Composable
private fun RadioChip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = SameSameTheme.colors
    Box(
        modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) colors.accent.copy(alpha = 0.16f) else Color.Transparent)
            .border(1.dp, if (selected) colors.accent else colors.divider, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (selected) colors.accent else colors.textPrimary, fontSize = 12.sp)
    }
}

private val FontWeightMedium = androidx.compose.ui.text.font.FontWeight.Medium
