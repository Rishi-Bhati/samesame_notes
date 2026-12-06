package org.samesame.notes.desktop.settings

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.skia.FontMgr
import org.samesame.notes.core.commands.CommandContext
import org.samesame.notes.core.commands.CommandGroup
import org.samesame.notes.core.commands.CommandRegistry
import org.samesame.notes.core.commands.HostOs
import org.samesame.notes.core.data.repository.AppSettingsRepository
import org.samesame.notes.core.data.repository.CustomFontStore
import org.samesame.notes.core.data.repository.FontImportResult
import org.samesame.notes.core.data.repository.LockRepository
import org.samesame.notes.core.data.repository.NoteRepository
import org.samesame.notes.core.data.transfer.ImportSource
import org.samesame.notes.core.data.transfer.NoteImportService
import org.samesame.notes.core.data.transfer.NoteTransferService
import org.samesame.notes.core.designsystem.component.AppPillButton
import org.samesame.notes.core.designsystem.interaction.focusRing
import org.samesame.notes.core.designsystem.interaction.hoverHighlight
import org.samesame.notes.core.designsystem.theme.LocalChromeTokens
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.model.AppSettings
import org.samesame.notes.core.model.CustomFontFile
import org.samesame.notes.core.model.FilePasteMode
import org.samesame.notes.core.model.MarkdownEditMode
import org.samesame.notes.core.model.ThemeMode
import org.samesame.notes.desktop.strings.LocalStrings
import org.samesame.notes.desktop.strings.Res
import org.samesame.notes.desktop.strings.StringTable
import org.samesame.notes.feature.lock.LockStateHolder
import org.samesame.notes.feature.settings.SettingsStateHolder
import org.samesame.notes.platform.api.ChromeDensityChoice
import org.samesame.notes.platform.api.UiZoom
import org.samesame.notes.platform.api.DesktopFiles
import org.samesame.notes.platform.api.DesktopSettings
import org.samesame.notes.platform.api.DesktopSettingsStore
import org.samesame.notes.platform.api.GlobalHotkeys
import org.samesame.notes.platform.api.HotkeyAvailability
import org.samesame.notes.platform.api.HotkeyOs
import org.samesame.notes.platform.api.OpenNotesIn
import org.samesame.notes.platform.api.QuickNoteHotkey
import java.io.File

/** Section list in exact `desktop-ux.md` 2.6 order. */
enum class SettingsTab(val label: String) {
    General("General"),
    Advanced("Advanced"),
    Privacy("Privacy"),
    Sync("Sync"),
    Desktop("Desktop"),
    KeyboardShortcuts("Keyboard shortcuts"),
    About("About SameSame notes"),
}

enum class SettingsSubPage { Font, Style, Unlock, Export, Backup, Toolbar, Licences }

class SettingsEnvironment(
    val appSettings: AppSettingsRepository,
    val desktopSettings: DesktopSettingsStore,
    val lockRepository: LockRepository,
    val notes: NoteRepository,
    val importService: NoteImportService,
    val transferService: NoteTransferService,
    val backupService: DesktopBackupService,
    val globalHotkeys: GlobalHotkeys,
    val commands: CommandRegistry,
    val files: DesktopFiles,
    val fontsDir: File,
    val strings: StringTable,
    val os: HostOs,
    val appVersion: String = "0.5.0",
    val onOpenUrl: (String) -> Unit = {},
    val onTextInputFocus: (Boolean) -> Unit = {},
    val uiScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
)

@Stable
class DesktopSettingsController(val env: SettingsEnvironment, initialSection: SettingsTab = SettingsTab.General) {
    val holder = SettingsStateHolder(env.appSettings)
    val lock = LockStateHolder(env.lockRepository)
    var section by mutableStateOf(initialSection)
    var subPage by mutableStateOf<SettingsSubPage?>(null)
    var desktop by mutableStateOf(env.desktopSettings.current)
        private set
    var shortcutsQuery by mutableStateOf("")
    var importResultText by mutableStateOf<String?>(null)
    var fontBusy by mutableStateOf(false)
    var fontError by mutableStateOf<String?>(null)
    var copiedWayland by mutableStateOf(false)

    val hotkeyAvailability: HotkeyAvailability by lazy { env.globalHotkeys.availability() }

    private val fontStore = CustomFontStore(
        directory = env.fontsDir,
        read = { env.appSettings.settings.first().font },
        update = { t -> env.appSettings.update { it.copy(font = t(it.font)) } },
        validate = { file -> runCatching { FontMgr.default.makeFromFile(file.absolutePath) != null }.getOrDefault(false) },
    )

    private var observer: AutoCloseable? = null

    fun start() {
        if (observer == null) observer = env.desktopSettings.observe { desktop = it }
    }

    fun stop() {
        observer?.close()
        observer = null
    }

    fun selectSection(tab: SettingsTab) {
        section = tab
        subPage = null
    }

    fun goBack(): Boolean {
        if (subPage != null) {
            subPage = null
            return true
        }
        return false
    }

    fun updateDesktop(transform: (DesktopSettings) -> DesktopSettings) {
        env.desktopSettings.update(transform)
    }

    fun importNotes() {
        val picked = env.files.chooseFiles(env.strings.string(Res.string.feature_settings_import_notes), listOf("ssnote", "sdocx", "pdf"))
        if (picked.isEmpty()) return
        env.uiScope.launch {
            importResultText = env.strings.string(Res.string.feature_settings_importing)
            val summary = env.importService.importAll(picked.map(ImportSource::of))
            importResultText = env.strings.plural(Res.plurals.feature_settings_result_imported, summary.imported.size, summary.imported.size)
        }
    }

    fun addCustomFont() {
        val picked = env.files.chooseFiles(env.strings.string(Res.string.feature_settings_font_add), listOf("ttf", "otf"), multiple = false).firstOrNull() ?: return
        fontBusy = true
        fontError = null
        env.uiScope.launch {
            val res = withContext(Dispatchers.IO) {
                val name = picked.displayName?.substringBeforeLast('.')?.takeIf { it.isNotBlank() }
                    ?: env.strings.string(Res.string.feature_settings_font_custom_default_name)
                runCatching { picked.openInput().use { fontStore.import(it, name) } }.getOrElse { FontImportResult.Unreadable }
            }
            fontBusy = false
            fontError = when (res) {
                FontImportResult.Imported -> null
                is FontImportResult.Rejected -> when (res.reason) {
                    CustomFontFile.Verdict.TooLarge -> env.strings.string(Res.string.feature_settings_font_error_too_large)
                    CustomFontFile.Verdict.Empty -> env.strings.string(Res.string.feature_settings_font_error_empty)
                    else -> env.strings.string(Res.string.feature_settings_font_error_not_a_font)
                }
                FontImportResult.Unreadable -> env.strings.string(Res.string.feature_settings_font_error_read)
            }
        }
    }

    fun removeCustomFont() {
        fontBusy = true
        env.uiScope.launch {
            withContext(Dispatchers.IO) { fontStore.remove() }
            fontBusy = false
        }
    }

    fun copyWaylandCommand() {
        if (env.files.copyText("samesame-notes --quick-note")) copiedWayland = true
    }
}

@Composable
fun DesktopSettingsScreen(
    controller: DesktopSettingsController,
    onSectionChanged: (SettingsTab) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    DisposableEffect(controller) {
        controller.start()
        onDispose { controller.stop() }
    }
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    val settings by controller.holder.settings.collectAsState()
    val hasPassword by controller.lock.hasPassword.collectAsState(initial = false)

    Row(
        modifier.fillMaxSize().background(colors.background).onPreviewKeyEvent { ev ->
            if (ev.type == KeyEventType.KeyDown && ev.key == Key.Escape) controller.goBack() else false
        },
    ) {
        Column(
            Modifier.width(220.dp).fillMaxHeight().background(colors.card).padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            SettingsTab.entries.forEach { tab ->
                val source = remember { MutableInteractionSource() }
                val selected = controller.section == tab
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(tokens.drawerRowHeight)
                        .focusRing(source, cornerRadius = 8.dp)
                        .hoverHighlight(source, RoundedCornerShape(8.dp), selected = selected)
                        .selectable(selected, interactionSource = source, indication = null, role = Role.Tab) {
                            controller.selectSection(tab)
                            onSectionChanged(tab)
                        }
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        tab.label,
                        color = colors.textPrimary,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.drawerRowText)),
                    )
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 24.dp, vertical = 16.dp)) {
            when (controller.subPage) {
                SettingsSubPage.Font -> {
                    val missing = remember(settings.font.customFontFileName) {
                        !File(controller.env.fontsDir, CustomFontFile.storageName(settings.font.customFontFileName)).isFile
                    }
                    FontSubPage(
                        settings = settings,
                        update = controller.holder::update,
                        customMissing = missing,
                        fontBusy = controller.fontBusy,
                        fontError = controller.fontError,
                        onAddFont = controller::addCustomFont,
                        onRemoveFont = controller::removeCustomFont,
                        onBack = { controller.subPage = null },
                    )
                }
                SettingsSubPage.Style -> StyleSubPage(settings, controller.holder::update) { controller.subPage = null }
                SettingsSubPage.Toolbar -> ToolbarSubPage(settings, controller.holder::update) { controller.subPage = null }
                SettingsSubPage.Unlock -> UnlockMethodsSubPage(controller.lock) { controller.subPage = null }
                SettingsSubPage.Export -> ExportNotesSubPage(controller.env) { controller.subPage = null }
                SettingsSubPage.Backup -> BackupSubPage(controller.env, settings, controller.holder::update) { controller.subPage = null }
                SettingsSubPage.Licences -> LicencesSubPage { controller.subPage = null }
                null -> when (controller.section) {
                    SettingsTab.General -> GeneralTab(controller, settings, hasPassword)
                    SettingsTab.Advanced -> AdvancedTab(controller, settings)
                    SettingsTab.Privacy -> PrivacySectionPage()
                    SettingsTab.Sync -> SyncTab()
                    SettingsTab.Desktop -> DesktopTab(controller)
                    SettingsTab.KeyboardShortcuts -> KeyboardShortcutsTab(controller)
                    SettingsTab.About -> AboutSectionPage(controller.env.appVersion, controller.env.onOpenUrl) {
                        controller.subPage = SettingsSubPage.Licences
                    }
                }
            }
        }
    }
}

@Composable
private fun GeneralTab(c: DesktopSettingsController, settings: AppSettings, hasPassword: Boolean) {
    val s = LocalStrings.current
    val update = c.holder::update
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SettingsPageHeader(s.string(Res.string.feature_settings_general))
        SettingsGroupCard {
            val themeLabel = when (settings.themeMode) {
                ThemeMode.System -> s.string(Res.string.feature_settings_theme_system)
                ThemeMode.Light -> s.string(Res.string.feature_settings_theme_light)
                ThemeMode.Dark -> s.string(Res.string.feature_settings_theme_dark)
            }
            SettingsDropdownRow(
                title = s.string(Res.string.feature_settings_theme),
                currentLabel = themeLabel,
                choices = listOf(
                    ThemeMode.System to s.string(Res.string.feature_settings_theme_system),
                    ThemeMode.Light to s.string(Res.string.feature_settings_theme_light),
                    ThemeMode.Dark to s.string(Res.string.feature_settings_theme_dark),
                ),
                selected = settings.themeMode,
                onSelect = { m -> update { it.copy(themeMode = m) } },
            )
            SettingsRowDivider()
            SettingsRow(s.string(Res.string.feature_settings_font_row), onClick = { c.subPage = SettingsSubPage.Font })
            SettingsRowDivider()
            SettingsRow(s.string(Res.string.feature_settings_new_note_style), onClick = { c.subPage = SettingsSubPage.Style })
            if (hasPassword) {
                SettingsRowDivider()
                SettingsRow(s.string(Res.string.feature_settings_unlock_methods), onClick = { c.subPage = SettingsSubPage.Unlock })
            }
            SettingsRowDivider()
            SettingsRow(s.string(Res.string.feature_settings_import_notes), summary = c.importResultText, onClick = c::importNotes)
            SettingsRowDivider()
            SettingsRow(s.string(Res.string.feature_settings_export_notes), onClick = { c.subPage = SettingsSubPage.Export })
            SettingsRowDivider()
            SettingsRow(s.string(Res.string.feature_settings_backup), onClick = { c.subPage = SettingsSubPage.Backup })
            SettingsRowDivider()
            SettingsRow(s.string(Res.string.feature_settings_auto_save), checked = settings.autoSaveNotes, onChecked = { v -> update { it.copy(autoSaveNotes = v) } })
        }
    }
}

@Composable
private fun AdvancedTab(c: DesktopSettingsController, settings: AppSettings) {
    val s = LocalStrings.current
    val update = c.holder::update
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SettingsPageHeader(s.string(Res.string.feature_settings_advanced))
        SettingsGroupCard {
            SettingsRow(s.string(Res.string.feature_settings_show_links), checked = settings.showLinks, onChecked = { v -> update { it.copy(showLinks = v) } })
            SettingsRowDivider()
            SettingsRow(s.string(Res.string.feature_settings_calculate_as_you_type), checked = settings.calculateAsYouType, onChecked = { v -> update { it.copy(calculateAsYouType = v) } })
            SettingsRowDivider()
            SettingsRow(s.string(Res.string.feature_settings_replace_arrows), checked = settings.replaceArrows, onChecked = { v -> update { it.copy(replaceArrows = v) } })
            SettingsRowDivider()
            SettingsRow(s.string(Res.string.feature_settings_move_checked_to_bottom), checked = settings.moveCheckedToBottom, onChecked = { v -> update { it.copy(moveCheckedToBottom = v) } })
            SettingsRowDivider()
            SettingsRow(s.string(Res.string.feature_settings_insert_files_with_slashes), checked = settings.insertFilesWithSlashes, onChecked = { v -> update { it.copy(insertFilesWithSlashes = v) } })
            SettingsRowDivider()
            val pasteLabel = when (settings.filePasteMode) {
                FilePasteMode.Ask -> s.string(Res.string.feature_settings_file_paste_ask)
                FilePasteMode.AlwaysLink -> s.string(Res.string.feature_settings_file_paste_link)
                FilePasteMode.AlwaysShowInNote -> s.string(Res.string.feature_settings_file_paste_show)
            }
            SettingsDropdownRow(
                title = s.string(Res.string.feature_settings_file_paste),
                currentLabel = pasteLabel,
                choices = listOf(
                    FilePasteMode.Ask to s.string(Res.string.feature_settings_file_paste_ask),
                    FilePasteMode.AlwaysLink to s.string(Res.string.feature_settings_file_paste_link),
                    FilePasteMode.AlwaysShowInNote to s.string(Res.string.feature_settings_file_paste_show),
                ),
                selected = settings.filePasteMode,
                onSelect = { m -> update { it.copy(filePasteMode = m) } },
            )
            SettingsRowDivider()
            val mdLabel = when (settings.markdownEditMode) {
                MarkdownEditMode.Live -> s.string(Res.string.feature_settings_markdown_live)
                MarkdownEditMode.Source -> s.string(Res.string.feature_settings_markdown_source)
            }
            SettingsDropdownRow(
                title = s.string(Res.string.feature_settings_markdown_editing),
                currentLabel = mdLabel,
                choices = listOf(
                    MarkdownEditMode.Live to s.string(Res.string.feature_settings_markdown_live),
                    MarkdownEditMode.Source to s.string(Res.string.feature_settings_markdown_source),
                ),
                selected = settings.markdownEditMode,
                onSelect = { m -> update { it.copy(markdownEditMode = m) } },
            )
            SettingsRowDivider()
            SettingsRow(
                s.string(Res.string.feature_settings_web_previews),
                summary = s.string(Res.string.feature_settings_web_previews_summary),
                checked = settings.showWebPreviews,
                onChecked = { v -> update { it.copy(showWebPreviews = v) } },
            )
            SettingsRowDivider()
            SettingsRow(s.string(Res.string.feature_settings_hide_scroll_bar), checked = settings.hideScrollBar, onChecked = { v -> update { it.copy(hideScrollBar = v) } })
            // "Block Back button while editing" is Android-only (hidden on desktop per desktop-ux.md 2.6).
            SettingsRowDivider()
            SettingsRow(s.string(Res.string.feature_settings_toolbar_addons), onClick = { c.subPage = SettingsSubPage.Toolbar })
        }
    }
}

@Composable
private fun SyncTab() {
    val s = LocalStrings.current
    Column(Modifier.fillMaxSize()) {
        SettingsPageHeader(s.string(Res.string.desktop_settings_sync_title))
        SettingsGroupCard {
            SettingsRow(s.string(Res.string.desktop_settings_sync_title), summary = s.string(Res.string.desktop_settings_sync_unavailable))
        }
    }
}

@Composable
private fun DesktopTab(c: DesktopSettingsController) {
    val s = LocalStrings.current
    val d = c.desktop
    val hotkeyOs = when (c.env.os) {
        HostOs.MacOs -> HotkeyOs.MacOs
        HostOs.Windows -> HotkeyOs.Windows
        HostOs.Linux -> HotkeyOs.Linux
    }
    val chordText = QuickNoteHotkey.defaultChord(hotkeyOs).format(hotkeyOs)
    val avail = c.hotkeyAvailability

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SettingsPageHeader(s.string(Res.string.desktop_settings_section_desktop))
        SettingsGroupCard {
            SettingsDropdownRow(
                title = s.string(Res.string.desktop_settings_density),
                currentLabel = if (d.chromeDensity == ChromeDensityChoice.Compact) s.string(Res.string.desktop_settings_density_compact) else s.string(Res.string.desktop_settings_density_comfortable),
                choices = listOf(
                    ChromeDensityChoice.Compact to s.string(Res.string.desktop_settings_density_compact),
                    ChromeDensityChoice.Comfortable to s.string(Res.string.desktop_settings_density_comfortable),
                ),
                selected = d.chromeDensity,
                onSelect = { v -> c.updateDesktop { it.copy(chromeDensity = v) } },
            )
            SettingsRowDivider()
            // UTAB: UI zoom over the OS display scale (Ctrl+= / Ctrl+- / Ctrl+0); 100 % = the tablet's size.
            SettingsDropdownRow(
                title = s.string(Res.string.desktop_settings_zoom),
                currentLabel = s.string(Res.string.desktop_settings_zoom_percent, d.uiZoomPercent),
                choices = UiZoom.STEPS.map { it to s.string(Res.string.desktop_settings_zoom_percent, it) },
                selected = d.uiZoomPercent,
                onSelect = { v -> c.updateDesktop { it.copy(uiZoomPercent = UiZoom.clamp(v)) } },
            )
            SettingsRowDivider()
            SettingsRow(s.string(Res.string.desktop_settings_pin_sidebar), checked = d.sidebarPinned, onChecked = { v -> c.updateDesktop { it.copy(sidebarPinned = v) } })
            SettingsRowDivider()
            SettingsRow(s.string(Res.string.desktop_settings_split_view), checked = d.splitView, onChecked = { v -> c.updateDesktop { it.copy(splitView = v) } })
            SettingsRowDivider()
            SettingsDropdownRow(
                title = s.string(Res.string.desktop_settings_open_notes_in),
                currentLabel = if (d.openNotesIn == OpenNotesIn.NotePane) s.string(Res.string.desktop_settings_open_notes_pane) else s.string(Res.string.desktop_settings_open_notes_window),
                choices = listOf(
                    OpenNotesIn.NotePane to s.string(Res.string.desktop_settings_open_notes_pane),
                    OpenNotesIn.NewWindow to s.string(Res.string.desktop_settings_open_notes_window),
                ),
                selected = d.openNotesIn,
                onSelect = { v -> c.updateDesktop { it.copy(openNotesIn = v) } },
            )
            SettingsRowDivider()
            SettingsRow(s.string(Res.string.desktop_settings_reopen_notes), checked = d.reopenNotes, onChecked = { v -> c.updateDesktop { it.copy(reopenNotes = v) } })
            SettingsRowDivider()
            SettingsRow(s.string(Res.string.desktop_settings_mouse_draws), checked = d.mouseDrawsInPenMode, onChecked = { v -> c.updateDesktop { it.copy(mouseDrawsInPenMode = v) } })
            SettingsRowDivider()
            when (avail) {
                HotkeyAvailability.Available -> SettingsRow(
                    s.string(Res.string.desktop_settings_quick_note_hotkey),
                    summary = chordText,
                    checked = d.quickNoteHotkey,
                    onChecked = { v -> c.updateDesktop { it.copy(quickNoteHotkey = v) } },
                )
                is HotkeyAvailability.Unsupported -> SettingsRow(
                    s.string(Res.string.desktop_settings_quick_note_hotkey),
                    summary = "${s.string(Res.string.desktop_settings_quick_note_hotkey_wayland)} (${avail.reason})",
                    trailing = {
                        AppPillButton(
                            if (c.copiedWayland) s.string(Res.string.desktop_settings_copied) else s.string(Res.string.desktop_settings_copy),
                            c::copyWaylandCommand,
                            Modifier.width(80.dp),
                        )
                    },
                )
            }
            if (c.env.os == HostOs.Linux) {
                SettingsRowDivider()
                SettingsDropdownRow(
                    title = s.string(Res.string.desktop_settings_title_bar),
                    currentLabel = if (d.useSystemTitleBar) s.string(Res.string.desktop_settings_title_bar_system) else s.string(Res.string.desktop_settings_title_bar_custom),
                    choices = listOf(
                        false to s.string(Res.string.desktop_settings_title_bar_custom),
                        true to s.string(Res.string.desktop_settings_title_bar_system),
                    ),
                    selected = d.useSystemTitleBar,
                    onSelect = { v -> c.updateDesktop { it.copy(useSystemTitleBar = v) } },
                )
            }
            SettingsRowDivider()
            SettingsDropdownRow(
                title = s.string(Res.string.desktop_settings_web_search),
                currentLabel = d.webSearchEngine.replaceFirstChar { it.uppercase() },
                choices = listOf("duckduckgo" to "DuckDuckGo", "google" to "Google", "startpage" to "Startpage", "bing" to "Bing"),
                selected = d.webSearchEngine,
                onSelect = { v -> c.updateDesktop { it.copy(webSearchEngine = v) } },
            )
        }
    }
}

@Composable
private fun KeyboardShortcutsTab(c: DesktopSettingsController) {
    val s = LocalStrings.current
    val colors = SameSameTheme.colors
    val q = c.shortcutsQuery.trim().lowercase()
    val grouped = remember(q, c.env.os) {
        val list = c.env.commands.commands.map { cmd ->
            val chord = c.env.commands.shortcutText(cmd.id).orEmpty()
            Triple(cmd.group, cmd.label, chord)
        }.filter { (_, label, chord) ->
            q.isEmpty() || label.lowercase().contains(q) || chord.lowercase().contains(q)
        }
        list.groupBy { it.first }
    }
    Column(Modifier.fillMaxSize()) {
        SettingsPageHeader(s.string(Res.string.desktop_settings_shortcuts_title))
        Box(
            Modifier.fillMaxWidth().height(36.dp).background(colors.card, RoundedCornerShape(10.dp)).padding(horizontal = 12.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (c.shortcutsQuery.isEmpty()) Text(s.string(Res.string.desktop_settings_shortcuts_search), color = colors.textTertiary)
            BasicTextField(
                value = c.shortcutsQuery,
                onValueChange = { c.shortcutsQuery = it },
                singleLine = true,
                textStyle = TextStyle(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.accent),
                modifier = Modifier.fillMaxWidth().onFocusChanged { c.env.onTextInputFocus(it.isFocused) },
            )
        }
        Spacer(Modifier.height(10.dp))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            CommandGroup.entries.forEach { group ->
                val rows = grouped[group].orEmpty()
                if (rows.isNotEmpty()) {
                    SettingsSectionLabel(group.name)
                    SettingsGroupCard {
                        rows.forEachIndexed { idx, (_, label, chord) ->
                            if (idx > 0) SettingsRowDivider()
                            SettingsRow(
                                label,
                                trailing = { if (chord.isNotEmpty()) Text(chord, color = colors.textTertiary) },
                            )
                        }
                    }
                }
            }
            if (q.isEmpty()) {
                SettingsSectionLabel(s.string(Res.string.desktop_settings_shortcuts_gestures))
                SettingsGroupCard {
                    SettingsRow(s.string(Res.string.desktop_settings_gesture_pan), trailing = { Text("Space + drag / Middle drag", color = colors.textTertiary) })
                    SettingsRowDivider()
                    SettingsRow(s.string(Res.string.desktop_settings_gesture_zoom), trailing = { Text(if (c.env.os.isMac) "⌘ + wheel" else "Ctrl + wheel", color = colors.textTertiary) })
                    SettingsRowDivider()
                    SettingsRow(s.string(Res.string.desktop_settings_gesture_hscroll), trailing = { Text("Shift + wheel", color = colors.textTertiary) })
                }
            }
        }
    }
}
