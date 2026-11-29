package org.samesame.notes.desktop

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.samesame.notes.core.commands.CommandIds
import org.samesame.notes.core.designsystem.pane.PaneLayoutState
import org.samesame.notes.core.designsystem.pane.WindowLayoutClass
import org.samesame.notes.core.model.ThemeMode
import org.samesame.notes.desktop.focus.FocusRegion
import org.samesame.notes.desktop.shell.SettingsSection
import org.samesame.notes.desktop.shell.ShellWindow
import org.samesame.notes.desktop.shell.WindowKind
import java.io.ByteArrayOutputStream
import java.io.PrintStream

class ShellHeadlessTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun smokeWindowPasses() {
        val out = ByteArrayOutputStream()
        val code = PrintStream(out).use { WindowSmokeCheck.run(it, it) }
        val text = out.toString()
        assertThat(text).contains("layouts: OK")
        assertThat(text).contains("menus: OK")
        assertThat(text).contains("f6: OK (Sidebar -> ListHeader -> ListItems -> NoteBody -> Sidebar)")
        assertThat(text).contains("window state: OK")
        assertThat(code).isEqualTo(0)
    }

    @Test fun layoutHysteresisAndNarrowRegions() = ShellPng.withPreviewShell { shell ->
        assertThat(WindowSmokeCheck.layoutClassAt(shell, 1200)).isEqualTo(WindowLayoutClass.Wide)
        assertThat(WindowSmokeCheck.layoutClassAt(shell, 900)).isEqualTo(WindowLayoutClass.Medium)
        assertThat(WindowSmokeCheck.layoutClassAt(shell, 899)).isEqualTo(WindowLayoutClass.Narrow)
    }

    @Test fun shellCommandsActOnTheActiveWindow() = ShellPng.withPreviewShell { shell ->
        val r = shell.registry
        val main = ShellWindow(WindowKind.Main, APP_TITLE).apply {
            panes = PaneLayoutState()
            layoutClass = WindowLayoutClass.Wide
        }
        shell.windows += main
        assertThat(r.state(CommandIds.ToggleSidebar).enabled).isFalse()
        shell.activate(main)
        assertThat(r.state(CommandIds.ToggleSidebar).checked).isTrue()
        assertThat(r.invoke(CommandIds.ToggleSidebar)).isTrue()
        assertThat(main.panes!!.sidebarCollapsed).isTrue()
        r.invoke(CommandIds.ExpandNote)
        assertThat(main.panes!!.listHidden).isTrue()
        assertThat(r.state(CommandIds.ShowNotesList).checked).isFalse()
        // Medium: the sidebar command opens the overlay instead.
        main.layoutClass = WindowLayoutClass.Medium
        r.invoke(CommandIds.ToggleSidebar)
        assertThat(main.panes!!.sidebarOverlayOpen).isTrue()
        // Narrow: pane commands are off.
        main.layoutClass = WindowLayoutClass.Narrow
        assertThat(r.state(CommandIds.ExpandNote).enabled).isFalse()

        r.invoke(CommandIds.ThemeDark)
        assertThat(shell.appSettings.themeMode).isEqualTo(ThemeMode.Dark)
        assertThat(r.state(CommandIds.ThemeDark).checked).isTrue()
        assertThat(shell.dark).isTrue()

        r.invoke(CommandIds.KeyboardShortcuts)
        val settings = shell.windowOf(WindowKind.Settings)!!
        assertThat(settings.settingsSection).isEqualTo(SettingsSection.KeyboardShortcuts)
        r.invoke(CommandIds.Settings)
        assertThat(shell.windows.count { it.kind == WindowKind.Settings }).isEqualTo(1)
        assertThat(settings.frontRequests).isEqualTo(1)

        // One place per note: a second open focuses the first window.
        val a = shell.openNoteWindow("n1")
        assertThat(shell.openNoteWindow("n1")).isSameInstanceAs(a)
        assertThat(shell.menusFor(main).first { it.title == "Window" }.entries.size).isAtLeast(3)

        var exited = false
        shell.exitApplication = { exited = true }
        r.invoke(CommandIds.Quit)
        assertThat(exited).isTrue()
    }

    @Test fun lastWindowClosingQuitsAndNoteWindowsForgetTheirState() = ShellPng.withPreviewShell { shell ->
        var exited = false
        shell.exitApplication = { exited = true }
        val main = shell.openMain()
        val note = shell.openNoteWindow("n2")
        shell.graph.windowStates.save(note.key, org.samesame.notes.platform.api.WindowRecord(maximized = true))
        shell.close(note)
        assertThat(shell.graph.windowStates.load(note.key)).isNull()
        assertThat(exited).isFalse()
        shell.close(main)
        assertThat(exited).isTrue()
    }

    @Test fun shellPngsRender() {
        val files = ShellPng.render(tmp.root, listOf(ShellPage.MainWide, ShellPage.MenuFile))
        assertThat(files).hasSize(8)
        files.forEach { assertThat(it.length()).isGreaterThan(5_000L) }
        assertThat(files.map { it.name }).contains("shell-main-wide-dark@150.png")
    }

    @Test fun regionOrderOfTheMainWindow() = ShellPng.withPreviewShell { shell ->
        assertThat(WindowSmokeCheck.f6Order(shell).first()).isEqualTo(FocusRegion.Sidebar)
    }
}
