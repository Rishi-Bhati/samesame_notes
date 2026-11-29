package org.samesame.notes.desktop.gallery

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.samesame.notes.core.designsystem.component.AppCard
import org.samesame.notes.core.designsystem.component.AppFab
import org.samesame.notes.core.designsystem.component.AppMenuItem
import org.samesame.notes.core.designsystem.component.AppPillButton
import org.samesame.notes.core.designsystem.component.AppSwitch
import org.samesame.notes.core.designsystem.component.BottomActionBar
import org.samesame.notes.core.designsystem.component.BottomBarItem
import org.samesame.notes.core.designsystem.component.EmptyState
import org.samesame.notes.core.designsystem.component.SelectionCircle
import org.samesame.notes.core.designsystem.component.SimpleTopBar
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.icon.OneUiIcons
import org.samesame.notes.core.designsystem.icon.TracedIcons
import org.samesame.notes.core.designsystem.motion.SameSameMotion
import org.samesame.notes.core.designsystem.theme.ChromeTokens
import org.samesame.notes.core.designsystem.theme.FolderColors
import org.samesame.notes.core.designsystem.theme.PenSwatches
import org.samesame.notes.core.designsystem.theme.SameSameColors
import org.samesame.notes.core.designsystem.theme.SameSameText
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.model.BundledFonts
import org.samesame.notes.core.model.FontChoice
import org.samesame.notes.core.model.FontKind
import org.samesame.notes.core.model.FontSettings
import androidx.compose.animation.core.Easing
import androidx.compose.runtime.CompositionLocalProvider
import org.samesame.notes.core.designsystem.interaction.InputModalityState
import org.samesame.notes.core.designsystem.interaction.LocalInputModality
import org.samesame.notes.core.designsystem.interaction.trackInputModality
import org.samesame.notes.core.designsystem.motion.ProvideDesktopMotion
import org.samesame.notes.core.designsystem.theme.ChromeDensity
import org.samesame.notes.core.designsystem.theme.DesktopDefaultChromeDensity
import org.samesame.notes.core.designsystem.theme.ProvideChromeDensity
import org.samesame.notes.core.designsystem.tooltip.LocalTooltipWarmth
import org.samesame.notes.core.designsystem.tooltip.TooltipWarmth

/** The gallery's pages; the PNG export writes one file per page and theme. */
enum class GalleryPage(val title: String) {
    Colors("Colour tokens"),
    Type("Typography and fonts"),
    Tokens("Density, shapes, motion"),
    Components("Components"),
    Icons("Icons"),
    // U1 desktop foundation
    Density("Chrome density: Touch, Compact, Comfortable"),
    Interaction("Hover, pressed, selected, focus"),
    Menus("Context menus"),
    Popovers("Tooltips, icon buttons, dialogs"),
    Panes("Adaptive panes"),
    Loading("Skeletons, drop targets, status pills"),
    Commands("Commands and keymap"),
    Playground("Playground (live)"),
}

/**
 * Window mode: every page in one scrolling column (the live playground first), with Light/Dark, density and
 * reduce-motion switches.
 */
@Composable
fun GalleryWindowContent() {
    var dark by remember { mutableStateOf(false) }
    var density by remember { mutableStateOf(DesktopDefaultChromeDensity) }
    var reduceMotion by remember { mutableStateOf(false) }
    GalleryChrome(dark, density, reduceMotion) {
        val colors = SameSameTheme.colors
        Column(Modifier.fillMaxSize().background(colors.background)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Design system gallery", style = SameSameText.ToolbarTitle, color = colors.textPrimary, modifier = Modifier.weight(1f))
                ChromeDensity.entries.forEach { d ->
                    GalleryButton(if (d == density) "• ${d.name}" else d.name, { density = d })
                    Spacer(Modifier.width(8.dp))
                }
                Spacer(Modifier.width(16.dp))
                Text("Reduce motion", style = SameSameText.ListBody, color = colors.textSecondary)
                Spacer(Modifier.width(12.dp))
                AppSwitch(reduceMotion, { reduceMotion = it })
                Spacer(Modifier.width(24.dp))
                Text("Dark", style = SameSameText.ListBody, color = colors.textSecondary)
                Spacer(Modifier.width(12.dp))
                AppSwitch(dark, { dark = it })
            }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                GalleryPageContent(GalleryPage.Playground)
                GalleryPage.entries.filter { it != GalleryPage.Playground }.forEach { GalleryPageContent(it) }
            }
        }
    }
}

/** Theme + the desktop composition locals every gallery page runs under (also used by the PNG export). */
@Composable
fun GalleryChrome(dark: Boolean, density: ChromeDensity = DesktopDefaultChromeDensity, reduceMotion: Boolean = false, content: @Composable () -> Unit) {
    val modality = remember { InputModalityState() }
    val warmth = remember { TooltipWarmth() }
    SameSameTheme(darkTheme = dark) {
        ProvideChromeDensity(density) {
            ProvideDesktopMotion(reduceMotion) {
                CompositionLocalProvider(LocalInputModality provides modality, LocalTooltipWarmth provides warmth) {
                    Box(Modifier.trackInputModality(modality)) { content() }
                }
            }
        }
    }
}

/** One page, themed by the caller ([SameSameTheme]). */
@Composable
fun GalleryPageContent(page: GalleryPage) {
    val colors = SameSameTheme.colors
    Column(Modifier.fillMaxWidth().background(colors.background).padding(24.dp)) {
        Text(
            "${page.title} — ${if (colors.isDark) "dark" else "light"}",
            style = SameSameText.LargeTitle.copy(fontSize = 28.sp),
            color = colors.textPrimary,
        )
        Spacer(Modifier.height(16.dp))
        when (page) {
            GalleryPage.Colors -> ColorsPage(colors)
            GalleryPage.Type -> TypePage()
            GalleryPage.Tokens -> TokensPage()
            GalleryPage.Components -> ComponentsPage()
            GalleryPage.Icons -> IconsPage()
            GalleryPage.Density -> DensityPage()
            GalleryPage.Interaction -> InteractionPage()
            GalleryPage.Menus -> MenusPage()
            GalleryPage.Popovers -> PopoversPage()
            GalleryPage.Panes -> PanesPage()
            GalleryPage.Loading -> LoadingPage()
            GalleryPage.Commands -> CommandsPage()
            GalleryPage.Playground -> PlaygroundPage()
        }
    }
}

@Composable
internal fun Section(title: String, content: @Composable () -> Unit) {
    Text(title, style = SameSameText.ListTitle, color = SameSameTheme.colors.accent, modifier = Modifier.padding(top = 12.dp, bottom = 8.dp))
    content()
}

// ---- Colours ----

private fun SameSameColors.tokens(): List<Pair<String, Color>> = listOf(
    "background" to background, "card" to card, "elevated" to elevated, "dialog" to dialog, "pill" to pill,
    "textPrimary" to textPrimary, "textSecondary" to textSecondary, "textTertiary" to textTertiary,
    "icon" to icon, "iconMuted" to iconMuted, "accent" to accent, "divider" to divider,
    "checkOutline" to checkOutline, "positive" to positive, "highlight" to highlight, "scrim" to scrim,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColorsPage(colors: SameSameColors) {
    Section("SameSameColors") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            colors.tokens().forEach { (name, color) -> Swatch(name, color) }
        }
    }
    Section("PenSwatches") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PenSwatches.forEachIndexed { i, c -> Swatch("pen $i", c, small = true) }
        }
    }
    Section("FolderColors") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FolderColors.forEachIndexed { i, c -> Swatch("folder $i", c, small = true) }
        }
    }
}

@Composable
private fun Swatch(name: String, color: Color, small: Boolean = false) {
    val colors = SameSameTheme.colors
    Column(Modifier.width(if (small) 80.dp else 140.dp)) {
        Box(
            Modifier.fillMaxWidth().height(if (small) 36.dp else 56.dp)
                .background(color, MaterialTheme.shapes.extraSmall)
                .border(1.dp, colors.divider, MaterialTheme.shapes.extraSmall),
        )
        Text(name, style = SameSameText.Caption, color = colors.textPrimary)
        Text(color.hex(), style = SameSameText.Caption, color = colors.textSecondary)
    }
}

private fun Color.hex(): String {
    val argb = (alpha * 255).toInt() shl 24 or ((red * 255).toInt() shl 16) or ((green * 255).toInt() shl 8) or (blue * 255).toInt()
    return "#" + argb.toUInt().toString(16).padStart(8, '0').uppercase()
}

// ---- Type ----

private val textStyles: List<Pair<String, TextStyle>> = with(SameSameText) {
    listOf(
        "LargeTitle" to LargeTitle, "LargeSubtitle" to LargeSubtitle, "ToolbarTitle" to ToolbarTitle,
        "CardTitle" to CardTitle, "CardDate" to CardDate, "CardBody" to CardBody, "ListTitle" to ListTitle,
        "ListBody" to ListBody, "DrawerTitle" to DrawerTitle, "SectionSubtitle" to SectionSubtitle,
        "EmptyTitle" to EmptyTitle, "SearchTitle" to SearchTitle, "Menu" to Menu, "Button" to Button,
        "DialogMessage" to DialogMessage, "Caption" to Caption,
    )
}

@Composable
private fun TypePage() {
    val colors = SameSameTheme.colors
    Section("SameSameText (System default)") {
        textStyles.forEach { (name, style) ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
                Text(name, style = SameSameText.Caption, color = colors.textSecondary, modifier = Modifier.width(140.dp))
                Text("Same same. But open source. ${style.fontSize}", style = style, color = colors.textPrimary)
            }
        }
    }
    Section("Material typography") {
        val t = MaterialTheme.typography
        listOf("headlineSmall" to t.headlineSmall, "titleMedium" to t.titleMedium, "bodyLarge" to t.bodyLarge, "labelSmall" to t.labelSmall)
            .forEach { (name, style) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(name, style = SameSameText.Caption, color = colors.textSecondary, modifier = Modifier.width(140.dp))
                    Text("The quick brown fox jumps over the lazy dog", style = style, color = colors.textPrimary)
                }
            }
    }
    Section("Bundled fonts (Settings > Font style), regular and bold") {
        BundledFonts.ids.forEach { id ->
            SameSameTheme(darkTheme = colors.isDark, font = FontSettings(choice = FontChoice(FontKind.Bundled, id))) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
                    Text(id, style = SameSameText.Caption.copy(fontFamily = FontFamily.Default), color = colors.textSecondary, modifier = Modifier.width(140.dp))
                    // Shared styles carry no family; merge onto LocalTextStyle, which holds the chosen font.
                    Text("Handwriting & notes 0123 Il1", style = LocalTextStyle.current.merge(SameSameText.ListBody.copy(fontSize = 20.sp)), color = colors.textPrimary)
                    Spacer(Modifier.width(16.dp))
                    Text("Handwriting & notes 0123 Il1", style = LocalTextStyle.current.merge(SameSameText.ListTitle.copy(fontSize = 20.sp)), color = colors.textPrimary)
                }
            }
        }
    }
}

// ---- Tokens ----

@Composable
private fun TokensPage() {
    val colors = SameSameTheme.colors
    Section("ChromeDensity: Touch (Android, Comfortable) vs Compact (desktop default)") {
        val rows = listOf<Triple<String, (ChromeTokens) -> Any?, Unit>>(
            Triple("toolbarTitle", { it.toolbarTitle }, Unit), Triple("largeTitle", { it.largeTitle }, Unit),
            Triple("listTitle / listBody", { "${it.listTitle} / ${it.listBody}" }, Unit),
            Triple("card title / date / body", { "${it.cardTitle} / ${it.cardDate} / ${it.cardBody}" }, Unit),
            Triple("drawer row", { "${it.drawerRowText}, ${it.drawerRowHeight}" }, Unit),
            Triple("menu item", { "${it.menuItemText}, ${it.menuItemHeight}, ${it.menuMinWidth ?: "-"}..${it.menuMaxWidth ?: "-"}" }, Unit),
            Triple("button / dialog message", { "${it.buttonText} / ${it.dialogMessage}" }, Unit),
            Triple("caption", { it.caption }, Unit),
            Triple("bar icon / target", { "${it.barIcon} / ${it.barIconTarget}" }, Unit),
            Triple("toolbar / panel scale", { "${it.toolbarScale} / ${it.panelScale}" }, Unit),
            Triple("mode toolbar icon", { it.modeToolbarIcon ?: "Android" }, Unit),
            Triple("list side margin", { it.listSideMargin ?: "Android" }, Unit),
        )
        rows.forEach { (name, value, _) ->
            Row(Modifier.padding(vertical = 1.dp)) {
                Text(name, style = SameSameText.ListBody, color = colors.textSecondary, modifier = Modifier.width(240.dp))
                Text(value(ChromeTokens.Touch).toString(), style = SameSameText.ListBody, color = colors.textPrimary, modifier = Modifier.width(260.dp))
                Text(value(ChromeTokens.Compact).toString(), style = SameSameText.ListBody, color = colors.textPrimary)
            }
        }
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            listOf("Touch" to ChromeTokens.Touch, "Compact" to ChromeTokens.Compact).forEach { (label, t) ->
                AppCard {
                    Column(Modifier.width(260.dp)) {
                        Text(label, style = SameSameText.Caption, color = colors.textSecondary, modifier = Modifier.padding(8.dp))
                        listOf("All notes", "Favourites", "Recycle bin").forEach {
                            Box(Modifier.fillMaxWidth().height(t.drawerRowHeight).padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
                                Text(it, fontSize = t.drawerRowText, color = colors.textPrimary)
                            }
                        }
                    }
                }
            }
        }
    }
    Section("Shapes (MaterialTheme.shapes)") {
        val s = MaterialTheme.shapes
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            listOf("extraSmall 8" to s.extraSmall, "small 12" to s.small, "medium 16" to s.medium, "large 24" to s.large, "extraLarge 28" to s.extraLarge)
                .forEach { (name, shape) ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(96.dp, 64.dp).background(colors.card, shape).border(1.dp, colors.divider, shape))
                        Text(name, style = SameSameText.Caption, color = colors.textSecondary)
                    }
                }
        }
    }
    Section("Motion (SameSameMotion, Android)") {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            listOf(
                "SineInOut33" to SameSameMotion.SineInOut33, "SineInOut70" to SameSameMotion.SineInOut70,
                "SineInOut80" to SameSameMotion.SineInOut80, "SineInOut90" to SameSameMotion.SineInOut90,
                "SineOut80" to SameSameMotion.SineOut80, "MenuGrow" to SameSameMotion.MenuGrow,
                "Decelerate" to SameSameMotion.Decelerate, "QuinticOut" to SameSameMotion.QuinticOut,
            ).forEach { (name, easing) -> EasingCurve(name, easing) }
        }
        Text(
            "BottomBar ${SameSameMotion.BottomBarMs} ms · FAB ${SameSameMotion.FabMs} ms · Toolbar swap ${SameSameMotion.ToolbarSwapMs} ms · " +
                "List reflow ${SameSameMotion.ListReflowMs} ms · Title swap ${SameSameMotion.TitleSwapMs} ms · Dialog ${SameSameMotion.DialogSlideMs} ms",
            style = SameSameText.Caption, color = colors.textSecondary, modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@Composable
private fun EasingCurve(name: String, easing: Easing) {
    val colors = SameSameTheme.colors
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(Modifier.size(96.dp).background(colors.card, MaterialTheme.shapes.extraSmall).padding(8.dp)) {
            val path = Path()
            for (i in 0..40) {
                val t = i / 40f
                val p = Offset(t * size.width, size.height - easing.transform(t) * size.height)
                if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
            }
            drawPath(path, colors.accent, style = Stroke(width = 2.dp.toPx()))
        }
        Text(name, style = SameSameText.Caption, color = colors.textSecondary)
    }
}

// ---- Components ----

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ComponentsPage() {
    val colors = SameSameTheme.colors
    Section("SimpleTopBar") {
        Box(Modifier.width(560.dp).border(1.dp, colors.divider)) {
            SimpleTopBar(
                title = { Text("Notes", style = SameSameText.ToolbarTitle, color = colors.textPrimary) },
                navigationIcon = { Icon(AppIcons.Back, "Back", tint = colors.icon, modifier = Modifier.padding(12.dp)) },
                actions = {
                    Icon(AppIcons.Search, "Search", tint = colors.icon, modifier = Modifier.padding(12.dp))
                    Icon(AppIcons.More, "More", tint = colors.icon, modifier = Modifier.padding(12.dp))
                },
            )
        }
    }
    Section("Switch, selection circle, pill button, FAB") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            AppSwitch(checked = true, onCheckedChange = {})
            AppSwitch(checked = false, onCheckedChange = {})
            SelectionCircle(checked = true)
            SelectionCircle(checked = false)
            AppPillButton("Manage folders", onClick = {})
            Box { AppFab(TracedIcons.ComposeFab, "New note", onClick = {}) }
        }
    }
    Section("Menu items (AppDropdownMenu content)") {
        Box(Modifier.width(260.dp).background(colors.elevated, MaterialTheme.shapes.medium).padding(vertical = 8.dp)) {
            Column {
                AppMenuItem("Edit", onClick = {})
                AppMenuItem("Sort by date modified", onClick = {}, checked = true)
                AppMenuItem("Sort by title", onClick = {}, checked = false)
            }
        }
    }
    Section("Cards") {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            repeat(3) { i ->
                AppCard(Modifier.size(160.dp, 200.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        Text("Note ${i + 1}", style = SameSameText.CardTitle, color = colors.textPrimary)
                        Text("29 Nov 2026", style = SameSameText.CardDate, color = colors.textSecondary)
                        Text("A grid card preview body with a couple of lines of text.", style = SameSameText.CardBody, color = colors.textSecondary)
                    }
                }
            }
        }
    }
    Section("BottomActionBar") {
        Box(Modifier.width(560.dp).border(1.dp, colors.divider)) {
            BottomActionBar(
                listOf(
                    BottomBarItem(AppIcons.Share, "Share", {}),
                    BottomBarItem(AppIcons.FolderMove, "Move", {}),
                    BottomBarItem(AppIcons.Lock, "Lock", {}),
                    BottomBarItem(AppIcons.Trash, "Delete", {}, enabled = false),
                ),
            )
        }
    }
    Section("Dialog sheet (AppDialog body; the dialog itself opens a platform window)") {
        DialogPreview()
    }
    Section("EmptyState") {
        Box(Modifier.size(560.dp, 140.dp).border(1.dp, colors.divider)) {
            EmptyState("No notes", hint = "Tap + to create a note")
        }
    }
}

/** The same sheet AppDialog draws (28 dp corners, dialog colour, bold borderless buttons). */
@Composable
private fun DialogPreview() {
    val colors = SameSameTheme.colors
    Column(
        Modifier.width(400.dp).background(colors.dialog, MaterialTheme.shapes.extraLarge)
            .padding(start = 24.dp, end = 24.dp, top = 26.5.dp, bottom = 13.5.dp),
    ) {
        Text("Delete note?", style = SameSameText.Button, color = colors.textPrimary, modifier = Modifier.padding(bottom = 23.2.dp))
        Text("The note moves to the Recycle bin.", style = SameSameText.DialogMessage, color = colors.textPrimary)
        Row(Modifier.fillMaxWidth().padding(top = 9.dp).height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Cancel", style = SameSameText.Button.copy(fontSize = 18.sp), color = colors.textPrimary, modifier = Modifier.weight(1f).clickable {}, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Box(Modifier.width(1.dp).height(16.dp).background(Color(0xFF4C4C4C)))
            Text("Delete", style = SameSameText.Button.copy(fontSize = 18.sp), color = colors.textPrimary, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}

// ---- Icons ----

/** Our traced icons (TracedIcons is generated by gen.py, so it has no list of its own). */
internal fun tracedIcons(): List<Pair<String, ImageVector>> =
    TracedIcons::class.java.methods
        .filter { it.parameterCount == 0 && it.returnType == ImageVector::class.java && it.name.startsWith("get") }
        .map { it.name.removePrefix("get") to it.invoke(TracedIcons) as ImageVector }
        .sortedBy { it.first }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IconsPage() {
    val colors = SameSameTheme.colors
    Section("OneUiIcons: every ic_oui_* drawable the app ships (${OneUiIcons.all.size})") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            OneUiIcons.all.forEach { IconCell(it.resourceName.removePrefix("ic_oui_"), OneUiIcons[it], colors) }
        }
    }
    val traced = remember { tracedIcons() }
    Section("TracedIcons (${traced.size})") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            traced.forEach { (name, icon) -> IconCell(name, icon, colors) }
        }
    }
}

@Composable
private fun IconCell(name: String, icon: ImageVector, colors: SameSameColors) {
    Column(
        Modifier.width(118.dp).background(colors.card, MaterialTheme.shapes.extraSmall).padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, name, tint = colors.icon, modifier = Modifier.size(32.dp))
        Text(name, style = SameSameText.Caption.copy(fontSize = 10.sp), color = colors.textSecondary, maxLines = 1)
    }
}
