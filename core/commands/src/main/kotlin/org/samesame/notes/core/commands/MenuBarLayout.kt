package org.samesame.notes.core.commands

import org.samesame.notes.core.commands.CommandIds as Id

/** One row of a menu-bar menu (desktop-ux.md 4.3). The UI turns these into menus with the registry's state. */
sealed interface MenuNode

/** Runs [id]; [label] overrides the command's label in this menu only (e.g. Quit shows as "Exit" on Windows/Linux). */
data class MenuCommand(val id: CommandId, val label: String? = null) : MenuNode

/** A submenu. */
data class MenuGroup(val label: String, val children: List<MenuNode>) : MenuNode

/** A separator line. */
data object MenuSeparator : MenuNode

/**
 * Rows the window layer fills at open time: [WindowList] = the open windows (✓ current), [OpenRecent] = recent
 * files, [FontSizes] = the Android font size list, [InsertItems] = the editor's Insert menu in Android order,
 * [FavouritePens] = the saved favourite pens.
 */
enum class MenuSlot : MenuNode { WindowList, OpenRecent, FontSizes, InsertItems, FavouritePens }

/** A top-level menu. [mnemonic] is the Alt+letter on Windows/Linux (underlined while Alt is held). */
data class TopMenu(val title: String, val mnemonic: Char, val items: List<MenuNode>) {
    init {
        require(title.contains(mnemonic, ignoreCase = true)) { "mnemonic $mnemonic not in $title" }
    }
}

/**
 * The menu bar of desktop-ux.md 4.3: one structure for all OSes, File / Edit / Format / Note / View / Window / Help.
 * On macOS the app menu (About, Check for updates, Settings, Services, Hide, Quit) is the system's, so Settings, Exit
 * and About are left out of File and Help there; macOS adds Zoom and Bring all to front to Window.
 */
object MenuBarLayout {
    private fun cmd(id: CommandId, label: String? = null) = MenuCommand(id, label)
    private val sep = MenuSeparator

    fun forOs(os: HostOs): List<TopMenu> {
        val mac = os.isMac
        return listOf(
            TopMenu(
                "File", 'F',
                buildList {
                    add(cmd(Id.NewNote)); add(cmd(Id.NewMarkdownNote)); add(cmd(Id.NewFolder)); add(sep)
                    add(cmd(Id.OpenFile)); add(cmd(Id.OpenInNewWindow)); add(MenuGroup("Open recent", listOf(MenuSlot.OpenRecent))); add(sep)
                    add(cmd(Id.ImportPdf)); add(cmd(Id.ImportNotes)); add(cmd(Id.ExportNotes)); add(cmd(Id.SaveAsFile)); add(sep)
                    add(cmd(Id.LockUnlock)); add(cmd(Id.MoveTo)); add(cmd(Id.MoveToRecycleBin)); add(sep)
                    add(cmd(Id.Close)); add(cmd(Id.CloseWindow))
                    if (!mac) {
                        add(sep); add(cmd(Id.Settings, "Settings")); add(cmd(Id.Quit, "Exit"))
                    }
                },
            ),
            TopMenu(
                "Edit", 'E',
                listOf(
                    cmd(Id.Undo), cmd(Id.Redo), sep,
                    cmd(Id.Cut), cmd(Id.Copy), cmd(Id.Paste), cmd(Id.PastePlain), cmd(Id.Delete), cmd(Id.SelectAll), sep,
                    MenuGroup(
                        "Find",
                        listOf(cmd(Id.Find, "Find in note"), cmd(Id.SearchNotes), cmd(Id.FindNext), cmd(Id.FindPrevious), cmd(Id.Replace)),
                    ),
                    sep,
                    cmd(Id.Rename), cmd(Id.DuplicateNote),
                ),
            ),
            TopMenu(
                "Format", 'o',
                listOf(
                    cmd(Id.Bold), cmd(Id.Italic), cmd(Id.Underline), cmd(Id.Strikethrough), sep,
                    MenuGroup("Font size", listOf(cmd(Id.FontBigger, "Bigger"), cmd(Id.FontSmaller, "Smaller"), sep, MenuSlot.FontSizes)),
                    cmd(Id.FontColour), cmd(Id.HighlightColour), sep,
                    cmd(Id.Checklist), cmd(Id.Bullets), cmd(Id.Numbering),
                    MenuGroup("Align", listOf(cmd(Id.AlignLeft), cmd(Id.AlignCentre), cmd(Id.AlignRight))),
                    cmd(Id.Indent), cmd(Id.Outdent), sep,
                    MenuGroup("Markdown", listOf(cmd(Id.MarkdownLive), cmd(Id.MarkdownSource), cmd(Id.MarkdownPreview))), sep,
                    cmd(Id.TextOptions),
                ),
            ),
            TopMenu(
                "Note", 'N',
                listOf(
                    cmd(Id.ToggleTextPenMode), cmd(Id.ReadingMode), sep,
                    MenuGroup(
                        "Tools",
                        listOf(
                            cmd(Id.ToolPen), cmd(Id.ToolHighlighter), cmd(Id.ToolEraser), cmd(Id.ToolSelection), sep,
                            cmd(Id.PenSettings), cmd(Id.EraserSettings), cmd(Id.EraseAllHandwriting), sep,
                            MenuGroup("Favourite pens", listOf(MenuSlot.FavouritePens)),
                        ),
                    ),
                    MenuGroup("Insert", listOf(MenuSlot.InsertItems)),
                    MenuGroup(
                        "Pages",
                        listOf(
                            cmd(Id.PageSorter), cmd(Id.PageTemplate), cmd(Id.PageSettings), cmd(Id.PageView),
                            cmd(Id.AddPage), cmd(Id.DeletePage), cmd(Id.PreviousPage), cmd(Id.NextPage),
                        ),
                    ),
                    sep,
                    cmd(Id.Tags), cmd(Id.VersionHistory), cmd(Id.Favourite), cmd(Id.Share), cmd(Id.DeleteNote),
                ),
            ),
            TopMenu(
                "View", 'V',
                listOf(
                    cmd(Id.ToggleSidebar), cmd(Id.PinSidebar), cmd(Id.SplitView), cmd(Id.ShowNotesList), cmd(Id.SplitNotePane), sep,
                    MenuGroup("View as", listOf(cmd(Id.ViewGridSmall), cmd(Id.ViewGridMedium), cmd(Id.ViewGridLarge), cmd(Id.ViewList), cmd(Id.ViewSimpleList))),
                    MenuGroup(
                        "Sort by",
                        listOf(cmd(Id.SortTitle), cmd(Id.SortDateCreated), cmd(Id.SortDateModified), sep, cmd(Id.SortAscending), cmd(Id.SortDescending)),
                    ),
                    cmd(Id.PinFavourites), cmd(Id.ShowFolders), sep,
                    cmd(Id.UiZoomIn), cmd(Id.UiZoomOut), cmd(Id.UiZoomReset), sep,
                    MenuGroup("Note zoom", listOf(cmd(Id.ZoomIn), cmd(Id.ZoomOut), cmd(Id.FitWidth))), sep,
                    cmd(Id.FullScreen), sep,
                    MenuGroup("Theme", listOf(cmd(Id.ThemeSystem), cmd(Id.ThemeLight), cmd(Id.ThemeDark))),
                    cmd(Id.CommandPalette),
                ),
            ),
            TopMenu(
                "Window", 'W',
                buildList {
                    add(cmd(Id.Minimise)); add(cmd(Id.Maximise, if (mac) "Zoom" else null)); add(sep)
                    add(cmd(Id.PreviousNote)); add(cmd(Id.NextNote))
                    if (mac) add(cmd(Id.BringAllToFront))
                    add(sep); add(MenuSlot.WindowList)
                },
            ),
            TopMenu(
                "Help", 'H',
                buildList {
                    add(cmd(Id.KeyboardShortcuts)); add(cmd(Id.ReleaseNotes)); add(cmd(Id.ReportProblem)); add(sep)
                    add(cmd(Id.KnownGaps))
                    if (!mac) {
                        add(sep); add(cmd(Id.About)); add(cmd(Id.CheckForUpdates))
                    }
                },
            ),
        )
    }

    /** Every command a layout references, in menu order (the palette and the shortcuts page check against it). */
    fun commands(menus: List<TopMenu>): List<CommandId> {
        fun walk(nodes: List<MenuNode>): List<CommandId> = nodes.flatMap {
            when (it) {
                is MenuCommand -> listOf(it.id)
                is MenuGroup -> walk(it.children)
                else -> emptyList()
            }
        }
        return menus.flatMap { walk(it.items) }
    }
}
