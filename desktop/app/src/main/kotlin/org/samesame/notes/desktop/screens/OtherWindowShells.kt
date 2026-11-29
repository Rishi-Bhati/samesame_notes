package org.samesame.notes.desktop.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.samesame.notes.core.designsystem.component.ChromeIconButton
import org.samesame.notes.core.designsystem.component.SkeletonBlock
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.interaction.focusRing
import org.samesame.notes.core.designsystem.interaction.hoverHighlight
import org.samesame.notes.core.designsystem.theme.LocalChromeTokens
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.desktop.focus.FocusRegion
import org.samesame.notes.desktop.focus.FocusRegionHost
import org.samesame.notes.desktop.focus.FocusRegions
import org.samesame.notes.desktop.shell.SettingsSection
import org.samesame.notes.platform.api.InkSupport

/**
 * Note window body (desktop-ux.md 1.5): the note pane alone. U4 puts `DesktopComposerHost` here; U2 shows the
 * top bar, page and toolbar outlines as the three F6 regions.
 */
@Composable
fun NoteWindowBody(
    title: String,
    regions: FocusRegions,
    phase: Float? = null,
    inkAvailable: Boolean = true,
    editor: (@Composable () -> Unit)? = null,
) {
    val colors = SameSameTheme.colors
    if (editor != null) {
        FocusRegionHost(regions, FocusRegion.NoteBody, Modifier.fillMaxSize()) { editor() }
        return
    }
    Column(Modifier.fillMaxSize().background(colors.background)) {
        FocusRegionHost(regions, FocusRegion.NoteTopBar, Modifier.fillMaxWidth()) {
            PlaceholderBox("Note top bar", Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 16.dp)) {
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = LocalTextStyle.current.merge(TextStyle(fontWeight = FontWeight.Bold)), color = colors.textPrimary, modifier = Modifier.weight(1f))
                    repeat(4) { SkeletonBlock(Modifier.padding(start = 12.dp).width(20.dp).height(20.dp), RoundedCornerShape(10.dp), phase = phase) }
                }
            }
        }
        FocusRegionHost(regions, FocusRegion.NoteBody, Modifier.fillMaxWidth().weight(1f)) {
            FillPlaceholder("Note page") {
                Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.TopCenter) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(0.9f).background(colors.card, RoundedCornerShape(4.dp)).padding(24.dp)) {
                        Column {
                            if (!inkAvailable) {
                                Text(InkSupport.UNAVAILABLE_MESSAGE, color = colors.textSecondary)
                                Spacer(Modifier.height(12.dp))
                            }
                            SkeletonRows(6, 18.dp, phase = phase)
                        }
                    }
                }
            }
        }
        FocusRegionHost(regions, FocusRegion.Toolbar, Modifier.fillMaxWidth()) {
            PlaceholderBox("Mode toolbar", Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    SkeletonBlock(Modifier.width(360.dp).height(44.dp), RoundedCornerShape(22.dp), color = colors.elevated, phase = phase)
                }
            }
        }
    }
}

/**
 * Quick note window body (desktop-ux.md 1.5, 5.4): its own compact top row (title, Open in app, Pin, Close) over an
 * empty editor host. U5 puts the quick-note editor here.
 */
@Composable
fun QuickNoteBody(
    regions: FocusRegions,
    pinned: Boolean,
    onPin: () -> Unit,
    onOpenInApp: () -> Unit,
    onClose: () -> Unit,
    phase: Float? = null,
    inkAvailable: Boolean = true,
    /** Makes the top row move the window (undecorated quick-note window). */
    rowModifier: Modifier = Modifier,
    body: (@Composable () -> Unit)? = null,
) {
    val colors = SameSameTheme.colors
    Column(Modifier.fillMaxSize().background(colors.background)) {
        FocusRegionHost(regions, FocusRegion.NoteTopBar, Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().height(40.dp).then(rowModifier).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Quick note", color = colors.textPrimary, modifier = Modifier.weight(1f).padding(start = 8.dp))
                ChromeIconButton(AppIcons.OpenInApp, "Open in app", onOpenInApp)
                ChromeIconButton(if (pinned) AppIcons.Pin else AppIcons.PinOutline, if (pinned) "Unpin" else "Keep on top", onPin, selected = pinned)
                ChromeIconButton(AppIcons.Close, "Close", onClose, shortcut = "Esc")
            }
        }
        FocusRegionHost(regions, FocusRegion.NoteBody, Modifier.fillMaxWidth().weight(1f)) {
            if (body != null) {
                body()
            } else {
                FillPlaceholder("Quick note text") {
                    Column(Modifier.fillMaxSize().padding(16.dp)) {
                        Text("Title", color = colors.textTertiary)
                        Spacer(Modifier.height(10.dp))
                        Text("Type or write…", color = colors.textTertiary)
                        if (!inkAvailable) {
                            Spacer(Modifier.height(12.dp))
                            Text(InkSupport.UNAVAILABLE_MESSAGE, color = colors.textSecondary)
                        }
                    }
                }
            }
        }
        if (body == null) FocusRegionHost(regions, FocusRegion.Toolbar, Modifier.fillMaxWidth()) {
            PlaceholderBox("Quick note toolbar", Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 12.dp)) {
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    SkeletonBlock(Modifier.width(150.dp).height(28.dp), RoundedCornerShape(14.dp), phase = phase)
                    Spacer(Modifier.weight(1f))
                    Text("Esc saves and closes", color = colors.textTertiary)
                }
            }
        }
    }
}

/**
 * Settings window body (desktop-ux.md 2.6): section list on the left, the section's rows on the right. U5 fills the
 * rows; U2 shows each section's title over skeleton rows.
 */
@Composable
fun SettingsBody(regions: FocusRegions, section: SettingsSection, onSection: (SettingsSection) -> Unit, phase: Float? = null) {
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    Row(Modifier.fillMaxSize().background(colors.background)) {
        FocusRegionHost(regions, FocusRegion.SettingsSections, Modifier.width(220.dp).fillMaxHeight().background(colors.card)) {
            Column(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsSection.entries.forEach { s ->
                    val source = remember { MutableInteractionSource() }
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(tokens.drawerRowHeight)
                            .focusRing(source, cornerRadius = 8.dp)
                            .hoverHighlight(source, RoundedCornerShape(8.dp), selected = s == section)
                            .selectable(s == section, interactionSource = source, indication = null, role = Role.Tab) { onSection(s) }
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(s.title, color = colors.textPrimary, style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.drawerRowText)))
                    }
                }
            }
        }
        FocusRegionHost(regions, FocusRegion.SettingsRows, Modifier.weight(1f).fillMaxHeight()) {
            FillPlaceholder("${section.title} settings") {
                Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 16.dp)) {
                    Text(section.title, color = colors.textPrimary, style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.toolbarTitle, fontWeight = FontWeight.Bold)))
                    Spacer(Modifier.height(16.dp))
                    SkeletonRows(7, 44.dp, phase = phase, gap = 4.dp)
                }
            }
        }
    }
}
