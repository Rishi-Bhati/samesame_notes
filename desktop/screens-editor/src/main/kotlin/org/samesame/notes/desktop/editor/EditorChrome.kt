@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package org.samesame.notes.desktop.editor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.samesame.notes.core.commands.CommandId
import org.samesame.notes.core.commands.CommandIds
import org.samesame.notes.core.designsystem.component.ChromeIconButton
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.tooltip.AppTooltipArea
import org.samesame.notes.core.designsystem.tooltip.TooltipPlacement
import org.samesame.notes.core.designsystem.icon.TracedIcons
import org.samesame.notes.core.designsystem.motion.SameSameMotion
import org.samesame.notes.core.designsystem.theme.LocalChromeTokens
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.desktop.strings.Res
import org.samesame.notes.desktop.strings.stringResource
import org.samesame.notes.feature.composer.panels.ComposerColors
import org.samesame.notes.feature.composer.panels.DarkToolbarColors
import org.samesame.notes.feature.composer.panels.LightToolbarColors
import org.samesame.notes.feature.composer.panels.SelectionShape
import org.samesame.notes.feature.composer.panels.TextSizeCatalog
import org.samesame.notes.feature.composer.toolbar.EditorMode
import org.samesame.notes.feature.composer.toolbar.Menu
import org.samesame.notes.feature.composer.toolbar.Panel
import org.samesame.notes.feature.composer.toolbar.PenModeTool
import org.samesame.notes.feature.composer.toolbar.ToolbarIntent
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt
import org.samesame.notes.core.designsystem.theme.LocalChromeDensity
import org.samesame.notes.core.designsystem.theme.ChromeDensity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.layout.fillMaxHeight
import org.samesame.notes.feature.composer.panels.ToolbarColors

/**
 * Desktop composer top bar (`desktop-ux.md` 2.4): Android action order on the right (Search, Edit / Reading
 * mode, Insert, Overflow ⋮), optional Back in Narrow, editable note title, and click-to-expand NoteMeta panel
 * (folder, last modified, created, favourite).
 */
@Composable
fun DesktopComposerTopBar(
    c: DesktopEditorController,
    narrow: Boolean,
    onInsertAnchor: (Int, Int) -> Unit,
    onOverflowAnchor: (Int, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    val tb = c.toolbarState
    val reading = tb.mode == EditorMode.Reading
    val meta = c.noteMeta
    var metaExpanded by remember { mutableStateOf(false) }
    // Tablet (Android ComposerTopBar): 21 sp bold title, hint at 40 % of the title colour, no info button (the title
    // opens the note's info), a hairline under the bar.
    val tablet = LocalChromeDensity.current != ChromeDensity.Compact
    val titleSize = if (tablet) 21.sp else 15.sp
    val titleWeight = if (tablet) FontWeight.Bold else FontWeight.SemiBold
    val hintColor = if (tablet) colors.textPrimary.copy(alpha = 0.4f) else colors.textSecondary

    Column(modifier.fillMaxWidth().background(colors.background)) {
        val hairline = if (colors.isDark) Color(0x4DDDDDDD) else Color(0x14000000)
        Row(
            Modifier.fillMaxWidth().height(EditorTopBarHeight)
                .then(
                    // Android: a 1 dp divider along the bar's bottom edge.
                    if (tablet) Modifier.drawBehind {
                        val h = 1.dp.toPx()
                        drawRect(hairline, topLeft = Offset(0f, size.height - h), size = Size(size.width, h))
                    } else Modifier,
                )
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (narrow) {
                ChromeIconButton(
                    icon = AppIcons.Back,
                    contentDescription = stringResource(Res.string.feature_composer_back),
                    onClick = { c.env.actions.onLeave() },
                )
            }
            // Tablet: the title starts 56 dp from the bar's start (right after the back slot).
            Box(Modifier.weight(1f).padding(horizontal = if (tablet) 0.dp else 8.dp)) {
                val title = c.chromeState.title
                if (reading) {
                    Text(
                        text = title.ifBlank { stringResource(Res.string.feature_composer_title_hint) },
                        color = if (title.isBlank()) hintColor else colors.textPrimary,
                        fontSize = titleSize,
                        fontWeight = titleWeight,
                        maxLines = 1,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { metaExpanded = !metaExpanded }
                            .padding(start = if (tablet) 0.dp else 6.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                    )
                } else {
                    BasicTextField(
                        value = title,
                        onValueChange = { c.setTitle(it) },
                        singleLine = true,
                        textStyle = TextStyle(color = colors.textPrimary, fontSize = titleSize, fontWeight = titleWeight),
                        cursorBrush = SolidColor(colors.accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { c.commitTitle() }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { fs ->
                                c.env.actions.onTextInputFocus(fs.isFocused)
                                if (!fs.isFocused) c.commitTitle()
                            }
                            .padding(start = if (tablet) 0.dp else 6.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                        decorationBox = { inner ->
                            if (title.isEmpty()) {
                                Text(stringResource(Res.string.feature_composer_title_hint), color = hintColor, fontSize = titleSize, fontWeight = titleWeight)
                            }
                            inner()
                        },
                    )
                }
            }
            // Info / metadata expand toggle (desktop layout only; the tablet opens it from the title)
            if (!tablet || metaExpanded) {
                ChromeIconButton(
                    icon = if (metaExpanded) AppIcons.ExpandLess else AppIcons.Info,
                    contentDescription = stringResource(Res.string.feature_composer_collapse_info),
                    onClick = { metaExpanded = !metaExpanded },
                )
            }
            // Top bar right actions in Android order (tablet: the Android tablet set at its measured slots)
            val actionButton: @Composable (TopBarButton, Modifier) -> Unit = { btn, m ->
                when (btn) {
                    TopBarButton.Back -> Unit
                    TopBarButton.Search -> ChromeIconButton(
                        icon = AppIcons.Search,
                        modifier = m,
                        contentDescription = stringResource(Res.string.feature_composer_search),
                        shortcut = c.env.registry.shortcutText(CommandIds.Find),
                        onClick = { if (c.findOpen) c.closeFind() else c.openFind() },
                        selected = c.findOpen,
                    )
                    TopBarButton.ReadingMode -> ChromeIconButton(
                        icon = AppIcons.Book,
                        modifier = m,
                        contentDescription = stringResource(Res.string.feature_composer_reading_mode),
                        shortcut = c.env.registry.shortcutText(CommandIds.ReadingMode),
                        selected = tb.mode == EditorMode.Reading && !tb.viewMode,
                        onClick = {
                            c.dispatch(if (tb.mode == EditorMode.Reading) ToolbarIntent.ExitReading else ToolbarIntent.EnterReading)
                        },
                    )
                    TopBarButton.Edit -> ChromeIconButton(
                        icon = if (tablet) AppIcons.EditSquare else AppIcons.Pencil,
                        modifier = m,
                        contentDescription = stringResource(Res.string.feature_composer_edit),
                        onClick = { c.dispatch(ToolbarIntent.ExitReading) },
                    )
                    TopBarButton.Insert -> {
                        var anchor = Offset.Zero
                        ChromeIconButton(
                            icon = AppIcons.Clip,
                            contentDescription = stringResource(Res.string.feature_composer_insert),
                            selected = tb.menu == Menu.Insert,
                            modifier = m.onGloballyPositioned { anchor = it.positionInWindow() },
                            onClick = {
                                onInsertAnchor(anchor.x.roundToInt(), anchor.y.roundToInt())
                                c.dispatch(if (tb.menu == Menu.Insert) ToolbarIntent.CloseMenu else ToolbarIntent.OpenMenu(Menu.Insert))
                            },
                        )
                    }
                    TopBarButton.Overflow -> {
                        var anchor = Offset.Zero
                        ChromeIconButton(
                            icon = AppIcons.More,
                            contentDescription = stringResource(Res.string.feature_composer_more_options),
                            selected = tb.menu == Menu.Overflow,
                            modifier = m.onGloballyPositioned { anchor = it.positionInWindow() },
                            onClick = {
                                onOverflowAnchor(anchor.x.roundToInt(), anchor.y.roundToInt())
                                c.dispatch(if (tb.menu == Menu.Overflow) ToolbarIntent.CloseMenu else ToolbarIntent.OpenMenu(Menu.Overflow))
                            },
                        )
                    }
                }
            }
            val buttons = topBarButtons(narrow, tb, tablet)
            if (!tablet) {
                for (btn in buttons) actionButton(btn, Modifier)
            } else {
                val target = LocalChromeTokens.current.barIconTarget
                val slots = buttons.filter { it != TopBarButton.Back }
                val widest = slots.maxOfOrNull { tabletTopBarSlot(it, tb) } ?: 0.dp
                Box(Modifier.width(widest + target / 2 - 8.dp).fillMaxHeight()) {
                    for (btn in slots) {
                        actionButton(btn, Modifier.align(Alignment.CenterEnd).padding(end = tabletTopBarSlot(btn, tb) - 8.dp - target / 2))
                    }
                }
            }
        }

        AnimatedVisibility(metaExpanded) {
            Surface(
                color = colors.card,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
                    Text(
                        text = meta.folderName ?: stringResource(Res.string.feature_composer_folders),
                        color = colors.textPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    if (meta.modifiedAt > 0L) {
                        Text(
                            text = stringResource(Res.string.feature_composer_last_modified, fmt.format(Date(meta.modifiedAt))),
                            color = colors.textSecondary,
                            fontSize = 12.sp,
                        )
                    }
                    if (meta.createdAt > 0L) {
                        Text(
                            text = stringResource(Res.string.feature_composer_created, fmt.format(Date(meta.createdAt))),
                            color = colors.textSecondary,
                            fontSize = 12.sp,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    ChromeIconButton(
                        icon = if (meta.favorite) AppIcons.StarFilled else AppIcons.Star,
                        contentDescription = stringResource(Res.string.feature_composer_favourite),
                        selected = meta.favorite,
                        onClick = { c.toggleFavorite() },
                    )
                }
            }
        }
    }
}

/** Find-in-note strip (`P+F`), Enter / `P+G` next, Shift+Enter / `P+Shift+G` previous, Esc closes. */
@Composable
fun DesktopFindBar(
    c: DesktopEditorController,
    onEscape: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!c.findOpen) return
    val colors = SameSameTheme.colors
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    Row(
        modifier
            .fillMaxWidth()
            .background(colors.card)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(AppIcons.Search, null, Modifier.size(16.dp), tint = colors.textSecondary)
        BasicTextField(
            value = c.findQuery,
            onValueChange = c::updateFindQuery,
            singleLine = true,
            textStyle = TextStyle(color = colors.textPrimary, fontSize = 13.sp),
            cursorBrush = SolidColor(colors.accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { c.findNext() }),
            modifier = Modifier
                .weight(1f)
                .focusRequester(focusRequester)
                .onFocusChanged { c.env.actions.onTextInputFocus(it.isFocused) }
                .onPreviewKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when {
                        e.key == Key.Escape -> { onEscape(); true }
                        e.key == Key.Enter && e.isShiftPressed -> { c.findPrevious(); true }
                        e.key == Key.Enter -> { c.findNext(); true }
                        else -> false
                    }
                }
                .background(colors.background, RoundedCornerShape(6.dp))
                .border(1.dp, colors.divider, RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 5.dp),
            decorationBox = { inner ->
                if (c.findQuery.isEmpty()) Text(stringResource(Res.string.feature_composer_search_hint), color = colors.textSecondary, fontSize = 13.sp)
                inner()
            },
        )
        val countLabel = when {
            c.findQuery.isEmpty() -> ""
            c.findResultCount == 0 -> stringResource(Res.string.feature_composer_search_none)
            else -> stringResource(Res.string.feature_composer_search_count, c.findCurrentIndex + 1, c.findResultCount)
        }
        if (countLabel.isNotEmpty()) {
            Text(countLabel, color = colors.textSecondary, fontSize = 12.sp)
        }
        ChromeIconButton(
            icon = AppIcons.ChevronUp,
            contentDescription = stringResource(Res.string.feature_composer_search_previous),
            shortcut = c.env.registry.shortcutText(CommandIds.FindPrevious),
            enabled = c.searchNavigator.canBackward,
            onClick = c::findPrevious,
        )
        ChromeIconButton(
            icon = AppIcons.ChevronDown,
            contentDescription = stringResource(Res.string.feature_composer_search_next),
            shortcut = c.env.registry.shortcutText(CommandIds.FindNext),
            enabled = c.searchNavigator.canForward,
            onClick = c::findNext,
        )
        ChromeIconButton(
            icon = AppIcons.Close,
            contentDescription = stringResource(Res.string.feature_composer_close),
            shortcut = "Esc",
            onClick = c::closeFind,
        )
    }
}

/**
 * Bottom mode toolbar (`TextToolbar` / `PenModeToolbar`) with 150 ms cross-fade (`SameSameMotion.ToolbarSwapMs`),
 * Android order, hover tooltips with shortcuts, and right-click-opens-panel support.
 */
@Composable
fun DesktopModeToolbar(
    c: DesktopEditorController,
    modifier: Modifier = Modifier,
) {
    val tb = c.toolbarState
    if (tb.mode == EditorMode.Reading || tb.fullScreen) return

    val tc = if (SameSameTheme.colors.isDark) DarkToolbarColors else LightToolbarColors
    val chrome = c.chromeState
    val tools = c.toolsState
    val tablet = LocalChromeDensity.current != ChromeDensity.Compact

    CompositionLocalProvider(LocalDockedToolbar provides tablet) {
    Box(
        modifier
            .fillMaxWidth()
            .onGloballyPositioned { c.toolbarTopY = it.positionInWindow().y.roundToInt() }
            .then(if (tablet) Modifier else Modifier.padding(bottom = 10.dp)),
        contentAlignment = if (tablet) Alignment.CenterStart else Alignment.Center,
    ) {
        ToolbarContainer(tablet, tc) {
            Crossfade(
                targetState = tb.mode,
                animationSpec = tween(SameSameMotion.ToolbarSwapMs),
            ) { mode ->
                when (mode) {
                    EditorMode.Text -> Row(
                        if (tablet) Modifier.height(DockedToolbarHeight) else Modifier.height(46.dp).padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = if (tablet) Arrangement.Start else Arrangement.spacedBy(4.dp),
                    ) {
                        for (btn in textToolbarButtons()) {
                            when (btn) {
                                TextToolbarButton.Handwriting -> ToolbarBtn(
                                    c, AppIcons.Handwriting, stringResource(Res.string.feature_composer_handwriting),
                                    btn.commandId, active = false, enabled = true, modeToggle = true,
                                    onClick = { c.tapToolbarButton(btn) },
                                )
                                TextToolbarButton.Todo -> ToolbarBtn(
                                    c, AppIcons.Checklist, stringResource(Res.string.feature_composer_todo),
                                    btn.commandId, active = false, enabled = true,
                                    onClick = { c.tapToolbarButton(btn) },
                                )
                                TextToolbarButton.TextOptions -> ToolbarBtn(
                                    c, AppIcons.TextStyle, stringResource(Res.string.feature_composer_text_options),
                                    btn.commandId, active = tb.panel == Panel.TextOptions, enabled = true,
                                    onClick = { c.tapToolbarButton(btn) },
                                    onRightClick = { c.dispatch(ToolbarIntent.TogglePanel(Panel.TextOptions)) },
                                )
                                TextToolbarButton.FontColor -> ToolbarBtn(
                                    c, AppIcons.TextColor, stringResource(Res.string.feature_composer_font_colour),
                                    btn.commandId, active = tb.panel == Panel.FontColor, enabled = true,
                                    onClick = { c.tapToolbarButton(btn) },
                                    onRightClick = { c.dispatch(ToolbarIntent.TogglePanel(Panel.FontColor)) },
                                )
                                TextToolbarButton.Highlight -> ToolbarBtn(
                                    c, AppIcons.TextHighlight, stringResource(Res.string.feature_composer_highlight_colour),
                                    btn.commandId, active = tb.panel == Panel.Highlight, enabled = true,
                                    onClick = { c.tapToolbarButton(btn) },
                                    onRightClick = { c.dispatch(ToolbarIntent.TogglePanel(Panel.Highlight)) },
                                )
                                TextToolbarButton.FontSize -> FontSizeToolbarPill(c, active = tb.panel == Panel.FontSize)
                                TextToolbarButton.Undo -> ToolbarBtn(
                                    c, AppIcons.Undo, stringResource(Res.string.feature_composer_undo),
                                    btn.commandId, active = false, enabled = chrome.undo.canUndo,
                                    onClick = { c.undo() },
                                )
                                TextToolbarButton.Redo -> ToolbarBtn(
                                    c, AppIcons.Redo, stringResource(Res.string.feature_composer_redo),
                                    btn.commandId, active = false, enabled = chrome.undo.canRedo,
                                    onClick = { c.redo() },
                                )
                            }
                        }
                    }

                    EditorMode.Pen -> Row(
                        if (tablet) Modifier.height(DockedToolbarHeight) else Modifier.height(46.dp).padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = if (tablet) Arrangement.Start else Arrangement.spacedBy(4.dp),
                    ) {
                        for (btn in penToolbarButtons()) {
                            when (btn) {
                                PenToolbarButton.Keyboard -> ToolbarBtn(
                                    c, AppIcons.Keyboard, stringResource(Res.string.feature_composer_mode_text),
                                    btn.commandId, active = false, enabled = true, modeToggle = true,
                                    onClick = { c.dispatch(ToolbarIntent.ToggleHandwriting) },
                                )
                                PenToolbarButton.Pen -> PenToolBtn(
                                    c, stringResource(Res.string.feature_composer_tool_pen), btn.commandId,
                                    active = tb.tool == PenModeTool.Pen,
                                    outline = TracedIcons.PenBody, fill = TracedIcons.PenFill,
                                    fillColor = Color(tools.prefs.penColor.toInt()),
                                    onClick = { c.tapPenTool(PenModeTool.Pen) },
                                    onRightClick = { c.tapPenTool(PenModeTool.Pen, forceOpenPanel = true) },
                                )
                                PenToolbarButton.Highlighter -> PenToolBtn(
                                    c, stringResource(Res.string.feature_composer_tool_highlighter), btn.commandId,
                                    active = tb.tool == PenModeTool.Highlighter,
                                    outline = TracedIcons.HighlighterBody, fill = TracedIcons.HighlighterFill,
                                    fillColor = Color(tools.prefs.highlighterColor.toInt()).copy(alpha = tools.prefs.highlighterOpacity / 100f),
                                    onClick = { c.tapPenTool(PenModeTool.Highlighter) },
                                    onRightClick = { c.tapPenTool(PenModeTool.Highlighter, forceOpenPanel = true) },
                                )
                                PenToolbarButton.Eraser -> PenToolBtn(
                                    c, stringResource(Res.string.feature_composer_tool_eraser), btn.commandId,
                                    active = tb.tool == PenModeTool.Eraser,
                                    outline = TracedIcons.EraserBody, fill = TracedIcons.EraserFill,
                                    fillColor = Color(0xFFD9D9D9),
                                    onClick = { c.tapPenTool(PenModeTool.Eraser) },
                                    onRightClick = { c.tapPenTool(PenModeTool.Eraser, forceOpenPanel = true) },
                                )
                                PenToolbarButton.Selection -> ToolbarBtn(
                                    c,
                                    icon = if (tools.selectionShape == SelectionShape.Lasso) AppIcons.Lasso else AppIcons.ViewModule,
                                    label = stringResource(Res.string.feature_composer_tool_selection),
                                    commandId = btn.commandId,
                                    active = tb.tool == PenModeTool.Selection,
                                    enabled = true,
                                    onClick = { c.tapPenTool(PenModeTool.Selection) },
                                    onRightClick = { c.tapPenTool(PenModeTool.Selection, forceOpenPanel = true) },
                                )
                                PenToolbarButton.Undo -> ToolbarBtn(
                                    c, AppIcons.Undo, stringResource(Res.string.feature_composer_undo),
                                    btn.commandId, active = false, enabled = chrome.undo.canUndo,
                                    onClick = { c.undo() },
                                )
                                PenToolbarButton.Redo -> ToolbarBtn(
                                    c, AppIcons.Redo, stringResource(Res.string.feature_composer_redo),
                                    btn.commandId, active = false, enabled = chrome.undo.canRedo,
                                    onClick = { c.redo() },
                                )
                                PenToolbarButton.ChangeStyle -> ToolbarBtn(
                                    c, AppIcons.ChangeStyle, stringResource(Res.string.feature_composer_change_style),
                                    null, active = tb.panel == Panel.ChangeStyle, enabled = !c.selectionState.isEmpty,
                                    onClick = { c.dispatch(ToolbarIntent.OpenChangeStyle) },
                                    onRightClick = { c.dispatch(ToolbarIntent.OpenChangeStyle) },
                                )
                                PenToolbarButton.EasyWritingPad -> ToolbarBtn(
                                    c, AppIcons.EasyWritingPad, stringResource(Res.string.feature_composer_easy_pad),
                                    null, active = false, enabled = false,
                                    tooltipOverride = "${stringResource(Res.string.feature_composer_easy_pad)} — ${stringResource(Res.string.desktop_editor_not_available)}",
                                    onClick = {},
                                )
                            }
                        }
                    }
                    EditorMode.Reading -> Unit
                }
            }
        }
    }
    }
}

/** Height of the docked toolbar strip (Android `ToolbarHeight`: 42 dp with its 1 px borders). */
internal val DockedToolbarHeight = 42.dp

/** True in the tablet density: the mode toolbar is the Android docked strip, its buttons sit in 48.76 dp cells. */
internal val LocalDockedToolbar = staticCompositionLocalOf { false }

/** The floating pill (desktop Compact) or the docked full-width strip with top and bottom hairlines (tablet). */
@Composable
private fun ToolbarContainer(tablet: Boolean, tc: ToolbarColors, content: @Composable () -> Unit) {
    if (tablet) {
        Box(
            Modifier.fillMaxWidth().height(DockedToolbarHeight).background(tc.background).drawBehind {
                drawRect(tc.border, Offset.Zero, Size(size.width, 1f))
                drawRect(tc.border, Offset(0f, size.height - 1f), Size(size.width, 1f))
            },
            contentAlignment = Alignment.CenterStart,
        ) { content() }
    } else {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = tc.background,
            shadowElevation = 6.dp,
            modifier = Modifier.border(1.dp, tc.border, RoundedCornerShape(24.dp)),
        ) { content() }
    }
}

/** Android TextToolbar cells: the round toggle 7.2 dp from the edge, the first cell at 54.3 dp, 48.76 dp apart. */
@Composable
private fun DockedCell(modeToggle: Boolean, content: @Composable () -> Unit) {
    if (modeToggle) {
        Box(Modifier.padding(start = 7.2.dp, end = 9.1.dp).size(38.dp), contentAlignment = Alignment.Center) { content() }
    } else {
        Box(Modifier.width(48.76.dp).fillMaxHeight(), contentAlignment = Alignment.Center) { content() }
    }
}

@Composable
private fun FontSizeToolbarPill(c: DesktopEditorController, active: Boolean) {
    val label = stringResource(Res.string.feature_composer_font_size)
    val docked = LocalDockedToolbar.current
    // Docked (tablet): one 48.76 dp toolbar cell like Android's, "17" and the caret with no extra padding.
    if (docked) DockedCell(modeToggle = false) { FontSizePillBody(c, active, label, docked = true) }
    else FontSizePillBody(c, active, label, docked = false)
}

@Composable
private fun FontSizePillBody(c: DesktopEditorController, active: Boolean, label: String, docked: Boolean) {
    val tc = if (SameSameTheme.colors.isDark) DarkToolbarColors else LightToolbarColors
    var centerX = 0
    WithTooltip(label) {
        Row(
            Modifier
                .height(34.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(if (active) tc.selected else Color.Transparent)
                .onGloballyPositioned { centerX = (it.positionInWindow().x + it.size.width / 2f).roundToInt() }
                .pointerInput(c) {
                    awaitPointerEventScope {
                        while (true) {
                            val e = awaitPointerEvent()
                            if (e.type == PointerEventType.Scroll) {
                                // Wheel over size control steps cleanly
                                e.changes.forEach { it.consume() }
                            } else if (e.type == PointerEventType.Press && (e.button == PointerButton.Secondary || e.buttons.isSecondaryPressed)) {
                                c.activeToolAnchorX = centerX
                                c.dispatch(ToolbarIntent.TogglePanel(Panel.FontSize))
                                e.changes.forEach { it.consume() }
                            }
                        }
                    }
                }
                .clickable {
                    c.activeToolAnchorX = centerX
                    c.dispatch(ToolbarIntent.TogglePanel(Panel.FontSize))
                }
                .padding(horizontal = if (docked) 4.dp else 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (docked) 0.dp else 4.dp),
        ) {
            if (docked) {
                // Android TextToolbar: "17" at 17 sp and a 19 dp caret.
                Text("${TextSizeCatalog.BODY_SIZE}", color = tc.icon, fontSize = 17.sp)
                Icon(AppIcons.DropdownCaret, null, Modifier.size(19.dp).offset(x = (-1).dp), tint = tc.icon)
            } else {
                Text("${TextSizeCatalog.BODY_SIZE}", color = tc.icon, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Icon(AppIcons.DropdownCaret, null, Modifier.size(10.dp), tint = tc.icon)
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun ToolbarBtn(
    c: DesktopEditorController,
    icon: ImageVector,
    label: String,
    commandId: CommandId?,
    active: Boolean,
    enabled: Boolean,
    tooltipOverride: String? = null,
    modeToggle: Boolean = false,
    onClick: () -> Unit,
    onRightClick: (() -> Unit)? = null,
) {
    val tc = if (SameSameTheme.colors.isDark) DarkToolbarColors else LightToolbarColors
    var centerX = 0
    val shortcut = commandId?.let { c.env.registry.shortcutText(it) }
    val tip = tooltipOverride ?: if (shortcut != null) "$label  $shortcut" else label
    val docked = LocalDockedToolbar.current

    MaybeDocked(docked, modeToggle) {
    WithTooltip(tip) {
        Box(
            Modifier
                .size(if (docked) (if (modeToggle) 38.dp else 32.dp) else 36.dp)
                .clip(CircleShape)
                .background(if (active) tc.selected else if (docked && modeToggle) tc.toggleFill else Color.Transparent)
                .then(if (docked && modeToggle) Modifier.border(0.38.dp, tc.toggleStroke, CircleShape) else Modifier)
                .onGloballyPositioned { centerX = (it.positionInWindow().x + it.size.width / 2f).roundToInt() }
                .pointerInput(onRightClick, enabled) {
                    detectTapGestures(onTap = {
                        if (enabled) {
                            c.activeToolAnchorX = centerX
                            onClick()
                        }
                    })
                }
                .pointerInput(onRightClick) {
                    if (onRightClick != null) {
                        awaitPointerEventScope {
                            while (true) {
                                val e = awaitPointerEvent()
                                if (e.type == PointerEventType.Press && (e.button == PointerButton.Secondary || e.buttons.isSecondaryPressed)) {
                                    c.activeToolAnchorX = centerX
                                    onRightClick()
                                    e.changes.forEach { it.consume() }
                                }
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, label, Modifier.size(if (docked) 24.dp else 20.dp), tint = if (enabled) tc.icon else tc.iconDisabled)
        }
    }
    }
}

@Composable
private fun MaybeDocked(docked: Boolean, modeToggle: Boolean, content: @Composable () -> Unit) {
    if (docked) DockedCell(modeToggle, content) else content()
}

@Composable
private fun PenToolBtn(
    c: DesktopEditorController,
    label: String,
    commandId: CommandId?,
    active: Boolean,
    outline: ImageVector,
    fill: ImageVector,
    fillColor: Color,
    onClick: () -> Unit,
    onRightClick: () -> Unit,
) {
    val tc = if (SameSameTheme.colors.isDark) DarkToolbarColors else LightToolbarColors
    var centerX = 0
    val shortcut = commandId?.let { c.env.registry.shortcutText(it) }
    val tip = if (shortcut != null) "$label  $shortcut" else label
    val docked = LocalDockedToolbar.current

    MaybeDocked(docked, modeToggle = false) {
    WithTooltip(tip) {
        Box(
            Modifier
                .size(if (docked) 32.dp else 36.dp)
                .clip(CircleShape)
                .background(if (active) tc.selected else Color.Transparent)
                .onGloballyPositioned { centerX = (it.positionInWindow().x + it.size.width / 2f).roundToInt() }
                .pointerInput(Unit) {
                    detectTapGestures(onTap = {
                        c.activeToolAnchorX = centerX
                        onClick()
                    })
                }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val e = awaitPointerEvent()
                            if (e.type == PointerEventType.Press && (e.button == PointerButton.Secondary || e.buttons.isSecondaryPressed)) {
                                c.activeToolAnchorX = centerX
                                onRightClick()
                                e.changes.forEach { it.consume() }
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            val glyph = if (docked) 24.dp else 22.dp
            Box(Modifier.size(glyph), contentAlignment = Alignment.Center) {
                Icon(fill, null, Modifier.size(glyph), tint = fillColor)
                Icon(outline, label, Modifier.size(glyph), tint = tc.icon)
            }
        }
    }
    }
}

/** Tooltip over a toolbar control (desktop-ux.md 5.6): shown above, since the mode toolbar sits at the bottom. */
@Composable
internal fun WithTooltip(
    label: String,
    shortcut: String? = null,
    placement: TooltipPlacement = TooltipPlacement.Above,
    content: @Composable () -> Unit,
) {
    AppTooltipArea(label, shortcut = shortcut, placement = placement, content = content)
}
