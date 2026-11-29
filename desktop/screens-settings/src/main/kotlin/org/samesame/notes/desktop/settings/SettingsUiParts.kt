package org.samesame.notes.desktop.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.samesame.notes.core.designsystem.component.AppDropdownMenu
import org.samesame.notes.core.designsystem.component.AppMenuItem
import org.samesame.notes.core.designsystem.component.AppSwitch
import org.samesame.notes.core.designsystem.component.ChromeIconButton
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.interaction.focusRing
import org.samesame.notes.core.designsystem.interaction.hoverHighlight
import org.samesame.notes.core.designsystem.theme.LocalChromeTokens
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.model.AppSettings
import org.samesame.notes.core.model.BundledFonts
import org.samesame.notes.core.model.FontChoice
import org.samesame.notes.core.model.FontKind
import org.samesame.notes.core.model.FontScaling
import org.samesame.notes.core.model.FontSection
import org.samesame.notes.core.model.FontSettings
import org.samesame.notes.core.model.NewNoteStyle
import org.samesame.notes.core.model.PageMode
import org.samesame.notes.core.model.PageRatio
import org.samesame.notes.core.model.PageTemplate
import org.samesame.notes.core.model.PdfPageSize
import org.samesame.notes.desktop.strings.LocalStrings
import org.samesame.notes.desktop.strings.Res
import org.samesame.notes.desktop.strings.StringTable

@Composable
internal fun SettingsPageHeader(title: String, onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    val s = LocalStrings.current
    Row(
        Modifier.fillMaxWidth().padding(bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            ChromeIconButton(AppIcons.Back, s.string(Res.string.feature_settings_back), onBack, shortcut = "Esc")
            Spacer(Modifier.width(8.dp))
        }
        Text(
            title,
            color = colors.textPrimary,
            style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.toolbarTitle, fontWeight = FontWeight.Bold)),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        actions()
    }
}

@Composable
internal fun SettingsSectionLabel(text: String) {
    val tokens = LocalChromeTokens.current
    Text(
        text,
        color = SameSameTheme.colors.textTertiary,
        style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.caption, fontWeight = FontWeight.Medium)),
        modifier = Modifier.padding(start = 12.dp, top = 14.dp, bottom = 6.dp),
    )
}

@Composable
internal fun SettingsGroupCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(SameSameTheme.colors.card)) {
        content()
    }
}

@Composable
internal fun SettingsRowDivider() {
    Box(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(1.dp).background(SameSameTheme.colors.divider))
}

@Composable
internal fun SettingsRow(
    title: String,
    summary: String? = null,
    checked: Boolean? = null,
    onChecked: ((Boolean) -> Unit)? = null,
    enabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    val source = remember { MutableInteractionSource() }
    val clickModifier = when {
        onClick != null -> Modifier.clickable(interactionSource = source, indication = null, enabled = enabled, onClick = onClick)
        checked != null && onChecked != null -> Modifier.clickable(interactionSource = source, indication = null, enabled = enabled) { onChecked(!checked) }
        else -> Modifier
    }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 46.dp)
            .focusRing(source, cornerRadius = 8.dp)
            .then(if (onClick != null || (checked != null && onChecked != null)) Modifier.hoverHighlight(source, RoundedCornerShape(8.dp)) else Modifier)
            .then(clickModifier)
            .padding(horizontal = 16.dp, vertical = if (summary != null) 10.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = if (checked != null || trailing != null) 12.dp else 0.dp)) {
            Text(
                title,
                color = if (enabled) colors.textPrimary else colors.textTertiary,
                style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.listTitle)),
            )
            if (summary != null) {
                Text(
                    summary,
                    color = colors.textTertiary,
                    style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.caption)),
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        if (trailing != null) trailing()
        if (checked != null) AppSwitch(checked, onCheckedChange = null)
    }
}

@Composable
internal fun <T> SettingsDropdownRow(
    title: String,
    currentLabel: String,
    choices: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        SettingsRow(title, summary = currentLabel, onClick = { expanded = true })
        AppDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }, offset = DpOffset(16.dp, 0.dp)) {
            choices.forEach { (value, label) ->
                AppMenuItem(label, onClick = { expanded = false; onSelect(value) }, checked = value == selected)
            }
        }
    }
}

// ---- Style of new notes sub-page ----

private enum class StyleTab { Style, Template, Colour }

@Composable
internal fun StyleSubPage(settings: AppSettings, update: ((AppSettings) -> AppSettings) -> Unit, onBack: () -> Unit) {
    val s = LocalStrings.current
    var tab by remember { mutableStateOf(StyleTab.Style) }
    Column(Modifier.fillMaxSize()) {
        SettingsPageHeader(s.string(Res.string.feature_settings_new_note_style), onBack)
        SettingsGroupCard {
            SettingsRow(
                s.string(Res.string.feature_settings_dark_colour),
                checked = settings.adjustColourInDarkMode,
                onChecked = { v -> update { it.copy(adjustColourInDarkMode = v) } },
            )
        }
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                StyleTab.Style to s.string(Res.string.feature_settings_tab_style),
                StyleTab.Template to s.string(Res.string.feature_settings_tab_template),
                StyleTab.Colour to s.string(Res.string.feature_settings_tab_colour),
            ).forEach { (t, label) ->
                val on = t == tab
                val colors = SameSameTheme.colors
                Box(
                    Modifier.weight(1f).height(34.dp).clip(CircleShape)
                        .background(if (on) colors.pill else Color.Transparent)
                        .clickable { tab = t },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        color = if (on) colors.textPrimary else colors.textSecondary,
                        fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            when (tab) {
                StyleTab.Style -> StyleTabBody(s, settings.newNote) { f -> update { it.copy(newNote = f(it.newNote)) } }
                StyleTab.Template -> TemplateTabBody(s, settings.newNote) { f -> update { it.copy(newNote = f(it.newNote)) } }
                StyleTab.Colour -> ColourTabBody(settings.newNote) { f -> update { it.copy(newNote = f(it.newNote)) } }
            }
        }
    }
}

@Composable
private fun StyleTabBody(s: StringTable, style: NewNoteStyle, change: ((NewNoteStyle) -> NewNoteStyle) -> Unit) {
    val infinite = style.pageMode == PageMode.Infinite
    val long = style.ratio == PageRatio.Long
    SettingsSectionLabel(s.string(Res.string.feature_settings_page_style))
    SettingsGroupCard {
        Row(Modifier.fillMaxWidth().padding(20.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            StyleRadio(s.string(Res.string.feature_settings_individual_pages), !infinite, { change { it.copy(pageMode = PageMode.Pages) } }, Modifier.weight(1f)) {
                PageSketch(separated = true)
            }
            StyleRadio(s.string(Res.string.feature_settings_infinite_page), infinite, { change { it.copy(pageMode = PageMode.Infinite) } }, Modifier.weight(1f)) {
                PageSketch(separated = false)
            }
        }
    }
    SettingsSectionLabel(s.string(Res.string.feature_settings_page_settings))
    SettingsGroupCard {
        Row(Modifier.fillMaxWidth().padding(20.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            StyleRadio(s.string(Res.string.feature_settings_layout_normal), !long, { change { it.copy(ratio = PageRatio.A4Portrait) } }, Modifier.weight(1f), 40.dp) {
                LayoutSketch(tall = false, active = !long)
            }
            StyleRadio(s.string(Res.string.feature_settings_layout_long), long, { change { it.copy(ratio = PageRatio.Long) } }, Modifier.weight(1f), 40.dp) {
                LayoutSketch(tall = true, active = long)
            }
        }
    }
}

@Composable
private fun StyleRadio(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    artHeight: Dp = 110.dp,
    art: @Composable () -> Unit,
) {
    val colors = SameSameTheme.colors
    Column(modifier.clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.height(artHeight), contentAlignment = Alignment.Center) { art() }
        Text(label, color = colors.textSecondary, modifier = Modifier.padding(top = 12.dp))
        Box(
            Modifier.padding(top = 8.dp).size(18.dp).border(1.5.dp, if (selected) colors.accent else colors.checkOutline, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) Box(Modifier.size(10.dp).background(colors.accent, CircleShape))
        }
    }
}

@Composable
private fun PageSketch(separated: Boolean) {
    val line = SameSameTheme.colors.textPrimary.copy(alpha = 0.9f)
    val outline = SameSameTheme.colors.textSecondary
    Canvas(Modifier.size(width = 64.dp, height = 108.dp)) {
        drawRoundRect(outline, cornerRadius = CornerRadius(6.dp.toPx()), style = Stroke(1.5.dp.toPx()))
        fun bar(y: Float, w: Float) = drawRoundRect(line, Offset(8.dp.toPx(), y.dp.toPx()), Size(w.dp.toPx(), 2.dp.toPx()), CornerRadius(1.dp.toPx()))
        bar(12f, 46f); bar(19f, 46f); bar(26f, 32f)
        if (separated) {
            drawRect(outline.copy(alpha = 0.7f), Offset(2.dp.toPx(), 48.dp.toPx()), Size(size.width - 4.dp.toPx(), 3.dp.toPx()))
            bar(60f, 46f); bar(67f, 32f)
        } else {
            bar(44f, 46f); bar(54f, 32f)
        }
    }
}

@Composable
private fun LayoutSketch(tall: Boolean, active: Boolean) {
    val c = if (active) SameSameTheme.colors.accent else SameSameTheme.colors.textSecondary
    Box(Modifier.size(width = 18.dp, height = if (tall) 36.dp else 28.dp).background(c.copy(alpha = 0.25f), RoundedCornerShape(2.dp)).border(1.5.dp, c, RoundedCornerShape(2.dp)))
}

private val TemplateList = listOf(
    PageTemplate.Blank, PageTemplate.LinesMedium, PageTemplate.LinesWide,
    PageTemplate.LinesNarrow, PageTemplate.GridNarrow, PageTemplate.GridMedium,
    PageTemplate.GridWide, PageTemplate.DotsMedium, PageTemplate.DotsNarrow,
)

@Composable
private fun TemplateTabBody(s: StringTable, style: NewNoteStyle, change: ((NewNoteStyle) -> NewNoteStyle) -> Unit) {
    var showImages by remember { mutableStateOf(true) }
    SettingsGroupCard {
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val colors = SameSameTheme.colors
            Text(
                s.string(Res.string.feature_settings_template_images),
                color = if (showImages) colors.accent else colors.textSecondary,
                fontWeight = if (showImages) FontWeight.Bold else FontWeight.Normal,
                modifier = Modifier.clickable { showImages = true },
            )
            Text(
                s.string(Res.string.feature_settings_template_pdfs),
                color = if (!showImages) colors.accent else colors.textSecondary,
                fontWeight = if (!showImages) FontWeight.Bold else FontWeight.Normal,
                modifier = Modifier.clickable { showImages = false },
            )
        }
        SettingsRowDivider()
        if (showImages) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                TemplateList.chunked(3).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        row.forEach { t ->
                            val selected = style.template == t
                            val dark = SameSameTheme.colors.isDark
                            val bg = if (dark) Color.Black else Color.White
                            Canvas(
                                Modifier.weight(1f).aspectRatio(0.75f).clickable { change { it.copy(template = t) } }
                                    .then(if (selected) Modifier.border(2.dp, SameSameTheme.colors.accent) else Modifier.border(1.dp, SameSameTheme.colors.divider))
                                    .background(bg),
                            ) {
                                val c = if (dark) Color.White.copy(alpha = 0.5f) else Color.Black.copy(alpha = 0.45f)
                                val u = 1.dp.toPx()
                                when (t) {
                                    PageTemplate.Blank -> Unit
                                    PageTemplate.LinesNarrow, PageTemplate.LinesMedium, PageTemplate.LinesWide -> {
                                        val step = when (t) { PageTemplate.LinesNarrow -> 8 * u; PageTemplate.LinesWide -> 16 * u; else -> 12 * u }
                                        var y = step; while (y < size.height) { drawLine(c, Offset(0f, y), Offset(size.width, y), 1f); y += step }
                                    }
                                    PageTemplate.GridNarrow, PageTemplate.GridMedium, PageTemplate.GridWide -> {
                                        val step = when (t) { PageTemplate.GridNarrow -> 6 * u; PageTemplate.GridWide -> 16 * u; else -> 10 * u }
                                        var y = step; while (y < size.height) { drawLine(c, Offset(0f, y), Offset(size.width, y), 1f); y += step }
                                        var x = step; while (x < size.width) { drawLine(c, Offset(x, 0f), Offset(x, size.height), 1f); x += step }
                                    }
                                    PageTemplate.DotsNarrow, PageTemplate.DotsMedium, PageTemplate.DotsWide -> {
                                        val step = if (t == PageTemplate.DotsNarrow) 7 * u else 10 * u
                                        var y = step; while (y < size.height) { var x = step; while (x < size.width) { drawCircle(c, 1.5f, Offset(x, y)); x += step }; y += step }
                                    }
                                    PageTemplate.Cornell -> {
                                        drawLine(c, Offset(size.width * 0.28f, 0f), Offset(size.width * 0.28f, size.height * 0.82f), 1.5f)
                                        drawLine(c, Offset(0f, size.height * 0.82f), Offset(size.width, size.height * 0.82f), 1.5f)
                                        var y = 14 * u; while (y < size.height * 0.8f) { drawLine(c, Offset(size.width * 0.32f, y), Offset(size.width, y), 1f); y += 12 * u }
                                    }
                                    PageTemplate.Music -> {
                                        var staff = 12 * u
                                        while (staff + 20 * u < size.height) {
                                            repeat(5) { i -> drawLine(c, Offset(0f, staff + i * 4 * u), Offset(size.width, staff + i * 4 * u), 1f) }
                                            staff += 30 * u
                                        }
                                    }
                                    PageTemplate.TodoList -> {
                                        var y = 12 * u
                                        while (y < size.height - 6 * u) {
                                            drawRect(c, Offset(8 * u, y - 4 * u), Size(6 * u, 6 * u), style = Stroke(1f))
                                            drawLine(c, Offset(20 * u, y), Offset(size.width - 8 * u, y), 1f)
                                            y += 14 * u
                                        }
                                    }
                                    PageTemplate.Weekly -> {
                                        drawLine(c, Offset(size.width / 2f, 0f), Offset(size.width / 2f, size.height), 1f)
                                        repeat(4) { i ->
                                            val y = size.height * ((i + 1) / 4f)
                                            drawLine(c, Offset(0f, y), Offset(size.width, y), 1f)
                                        }
                                    }
                                    PageTemplate.Monthly -> {
                                        repeat(5) { r -> val y = size.height * ((r + 1) / 5f); drawLine(c, Offset(0f, y), Offset(size.width, y), 1f) }
                                        repeat(7) { col -> val x = size.width * ((col + 1) / 7f); drawLine(c, Offset(x, 0f), Offset(x, size.height), 1f) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else {
            SettingsRow(
                s.string(Res.string.feature_settings_template_pdf_original),
                s.string(Res.string.feature_settings_template_pdf_original_summary),
                trailing = { RadioDot(style.pdfPageSize == PdfPageSize.Original) },
                onClick = { change { it.copy(pdfPageSize = PdfPageSize.Original) } },
            )
            SettingsRowDivider()
            SettingsRow(
                s.string(Res.string.feature_settings_template_pdf_fit),
                s.string(Res.string.feature_settings_template_pdf_fit_summary),
                trailing = { RadioDot(style.pdfPageSize == PdfPageSize.FitToNote) },
                onClick = { change { it.copy(pdfPageSize = PdfPageSize.FitToNote) } },
            )
        }
    }
}

@Composable
private fun RadioDot(selected: Boolean) {
    val colors = SameSameTheme.colors
    Box(Modifier.size(18.dp).border(1.5.dp, if (selected) colors.accent else colors.checkOutline, CircleShape), contentAlignment = Alignment.Center) {
        if (selected) Box(Modifier.size(10.dp).background(colors.accent, CircleShape))
    }
}

private val SwatchRows: List<List<Long>> = listOf(
    listOf(0x00000000, 0xFFE6E6E6, 0xFFF4E4D7, 0xFFF5DDDD, 0xFFCBDADD, 0xFF010101),
    listOf(0xFFFFC69E, 0xFFFFEC94, 0xFFC8F0E7, 0xFFC9E0F9, 0xFFE5DCF9, 0xFFFFCACD),
    listOf(0xFFEFC9BC, 0xFFA7C9CC, 0xFFB0B2C8, 0xFF77B68E, 0xFF6491AF, 0xFFCE9192),
)

@Composable
private fun ColourTabBody(style: NewNoteStyle, change: ((NewNoteStyle) -> NewNoteStyle) -> Unit) {
    val current = style.backgroundColor ?: 0L
    val dark = SameSameTheme.colors.isDark
    SettingsGroupCard {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            SwatchRows.forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { argb ->
                        Box(
                            Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(8.dp))
                                .background(if (argb == 0L) (if (dark) Color(0xFF2A2A2A) else Color(0xFFE0E0E0)) else Color(argb))
                                .clickable { change { it.copy(backgroundColor = argb.takeIf { c -> c != 0L }) } },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (argb == current) {
                                Icon(AppIcons.Check, null, tint = if (argb == 0L || argb == 0xFF010101L) Color.White else Color.Black, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---- Font size and style sub-page ----

@Composable
internal fun FontSubPage(
    settings: AppSettings,
    update: ((AppSettings) -> AppSettings) -> Unit,
    customMissing: Boolean,
    fontBusy: Boolean,
    fontError: String?,
    onAddFont: () -> Unit,
    onRemoveFont: () -> Unit,
    onBack: () -> Unit,
) {
    val s = LocalStrings.current
    val font = settings.font
    val change: (FontSettings.() -> FontSettings) -> Unit = { f -> update { it.copy(font = it.font.f()) } }
    var livePercent by remember(font.appPercent) { mutableIntStateOf(font.appPercent) }
    var sectionsOpen by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        SettingsPageHeader(s.string(Res.string.feature_settings_font_title), onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            SettingsGroupCard {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val colors = SameSameTheme.colors
                    val nScale = livePercent / 100f * font.section(FontSection.Notes) / 100f
                    val eScale = livePercent / 100f * font.section(FontSection.Editor) / 100f
                    Text(s.string(Res.string.feature_settings_font_preview_title), fontSize = (15f * nScale).sp, fontWeight = FontWeight.Bold, color = colors.textPrimary)
                    Text(s.string(Res.string.feature_settings_font_preview_body), fontSize = (13f * nScale).sp, color = colors.textSecondary)
                    Text(s.string(Res.string.feature_settings_font_preview_date), fontSize = (12f * nScale).sp, color = colors.textTertiary)
                    Spacer(Modifier.height(6.dp))
                    Text(s.string(Res.string.feature_settings_font_preview_editor), fontSize = (16f * eScale).sp, color = colors.textPrimary)
                }
            }
            SettingsSectionLabel(s.string(Res.string.feature_settings_font_size))
            SettingsGroupCard {
                PercentSlider(s.string(Res.string.feature_settings_font_size), font.appPercent, { livePercent = it }) { p ->
                    change { copy(appPercent = p) }
                }
                SettingsRowDivider()
                SettingsRow(s.string(Res.string.feature_settings_font_by_section), onClick = { sectionsOpen = !sectionsOpen })
                if (sectionsOpen) {
                    FontSection.entries.forEach { sec ->
                        SettingsRowDivider()
                        val label = when (sec) {
                            FontSection.Notes -> s.string(Res.string.feature_settings_font_section_notes)
                            FontSection.Editor -> s.string(Res.string.feature_settings_font_section_editor)
                            FontSection.Chrome -> s.string(Res.string.feature_settings_font_section_chrome)
                            FontSection.Files -> s.string(Res.string.feature_settings_font_section_files)
                            FontSection.Drawer -> s.string(Res.string.feature_settings_font_section_drawer)
                        }
                        PercentSlider(label, font.section(sec), {}) { p ->
                            change { copy(sectionPercent = sectionPercent + (sec to p)) }
                        }
                    }
                }
                SettingsRowDivider()
                SettingsRow(
                    s.string(Res.string.feature_settings_font_reset),
                    enabled = font.sizesChanged,
                    onClick = if (font.sizesChanged) ({ change { copy(appPercent = FontScaling.DEFAULT, sectionPercent = emptyMap()) } }) else null,
                )
            }
            SettingsSectionLabel(s.string(Res.string.feature_settings_font_family))
            SettingsGroupCard {
                FontChoiceRow(s.string(Res.string.feature_settings_font_system), null, font.choice.kind == FontKind.System) {
                    change { copy(choice = FontChoice()) }
                }
                SettingsRowDivider()
                FontChoiceRow(s.string(Res.string.feature_settings_font_atkinson), null, font.choice.bundledId == BundledFonts.ATKINSON) {
                    change { copy(choice = FontChoice(FontKind.Bundled, BundledFonts.ATKINSON)) }
                }
                SettingsRowDivider()
                FontChoiceRow(s.string(Res.string.feature_settings_font_plex_serif), null, font.choice.bundledId == BundledFonts.PLEX_SERIF) {
                    change { copy(choice = FontChoice(FontKind.Bundled, BundledFonts.PLEX_SERIF)) }
                }
                if (font.customFontName != null || font.choice.kind == FontKind.Custom) {
                    SettingsRowDivider()
                    FontChoiceRow(
                        font.customFontName ?: s.string(Res.string.feature_settings_font_custom_default_name),
                        if (customMissing) s.string(Res.string.feature_settings_font_not_found) else null,
                        font.choice.kind == FontKind.Custom,
                    ) { if (!customMissing) change { copy(choice = FontChoice(FontKind.Custom)) } }
                    SettingsRowDivider()
                    SettingsRow(s.string(Res.string.feature_settings_font_remove), enabled = !fontBusy, onClick = onRemoveFont)
                }
                SettingsRowDivider()
                SettingsRow(
                    s.string(Res.string.feature_settings_font_add),
                    summary = fontError ?: s.string(Res.string.feature_settings_font_add_summary),
                    enabled = !fontBusy,
                    onClick = onAddFont,
                )
            }
        }
    }
}

@Composable
private fun PercentSlider(title: String, percent: Int, onLive: (Int) -> Unit, onCommit: (Int) -> Unit) {
    var value by remember(percent) { mutableIntStateOf(percent) }
    val steps = (FontScaling.MAX - FontScaling.MIN) / FontScaling.STEP - 1
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = SameSameTheme.colors.textPrimary, modifier = Modifier.weight(1f))
            Text("$value%", color = SameSameTheme.colors.textTertiary)
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { value = FontScaling.clamp(it.toInt()); onLive(value) },
            onValueChangeFinished = { onCommit(value) },
            valueRange = FontScaling.MIN.toFloat()..FontScaling.MAX.toFloat(),
            steps = steps,
        )
    }
}

@Composable
private fun FontChoiceRow(title: String, summary: String?, selected: Boolean, onClick: () -> Unit) {
    val colors = SameSameTheme.colors
    SettingsRow(
        title = title,
        summary = summary,
        trailing = if (selected) ({ Icon(AppIcons.Check, null, tint = colors.accent, modifier = Modifier.size(18.dp)) }) else null,
        onClick = onClick,
    )
}
