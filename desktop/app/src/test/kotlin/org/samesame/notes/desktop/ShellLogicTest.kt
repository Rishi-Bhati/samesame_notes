package org.samesame.notes.desktop

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.commands.HostOs
import org.samesame.notes.desktop.focus.FocusCycle
import org.samesame.notes.desktop.focus.FocusRegion
import org.samesame.notes.desktop.focus.FocusRegions
import org.samesame.notes.desktop.shell.LaunchRequest
import org.samesame.notes.desktop.titlebar.TitleBarMode
import org.samesame.notes.desktop.window.WindowPlacement
import org.samesame.notes.desktop.window.WindowSizeSpec
import org.samesame.notes.desktop.window.WindowStatePaneStore
import org.samesame.notes.core.commands.CommandContext
import org.samesame.notes.core.designsystem.pane.PaneLayoutSnapshot
import org.samesame.notes.platform.api.WindowRecord
import org.samesame.notes.platform.api.WindowRect
import org.samesame.notes.platform.api.WindowStateStore
import java.io.File

class ShellLogicTest {
    private val primary = WindowRect(0, 0, 1920, 1080)
    private val second = WindowRect(1920, 0, 2560, 1440)

    @Test fun firstLaunchIsDefaultSizeCentred() {
        assertThat(WindowPlacement.restore(null, null, listOf(primary), WindowSizeSpec.Main)).isEqualTo(WindowRect(320, 140, 1280, 800))
        // Headless / no monitors: still a usable rectangle.
        assertThat(WindowPlacement.restore(null, null, emptyList(), WindowSizeSpec.Main).width).isEqualTo(1280)
    }

    @Test fun savedBoundsComeBackOnTheirMonitor() {
        val saved = WindowRect(2100, 100, 1400, 900)
        assertThat(WindowPlacement.restore(saved, second, listOf(primary, second), WindowSizeSpec.Main)).isEqualTo(saved)
    }

    @Test fun missingMonitorCentresOnPrimaryClamped() {
        val saved = WindowRect(2100, 100, 2400, 1300)
        val r = WindowPlacement.restore(saved, second, listOf(primary), WindowSizeSpec.Main)
        assertThat(r).isEqualTo(WindowRect(0, 0, 1920, 1080))
    }

    @Test fun offScreenTitleBarIsPulledBackAndMinSizeKept() {
        val r = WindowPlacement.restore(WindowRect(1800, -500, 300, 200), primary, listOf(primary), WindowSizeSpec.Main)
        // Only a corner was visible: centred, at least the minimum size.
        assertThat(r.width).isEqualTo(640)
        assertThat(r.height).isEqualTo(480)
        assertThat(primary.contains(r.x, r.y)).isTrue()
        val nudged = WindowPlacement.restore(WindowRect(1500, 900, 1280, 800), primary, listOf(primary), WindowSizeSpec.Main)
        assertThat(nudged).isEqualTo(WindowRect(640, 280, 1280, 800))
    }

    @Test fun screenOfPicksTheMonitorWithMostOfTheWindow() {
        assertThat(WindowPlacement.screenOf(WindowRect(1800, 0, 800, 600), listOf(primary, second))).isEqualTo(second)
        assertThat(WindowPlacement.screenOf(WindowRect(-5000, 0, 100, 100), listOf(primary))).isNull()
    }

    @Test fun launchArguments() {
        val win = HostOs.current() == HostOs.Windows
        val cwd = File(if (win) "C:\\u\\docs" else "/home/u/docs")
        val absPdf = if (win) "C:\\tmp\\b.pdf" else "/tmp/b.pdf"
        val fileUriArg = if (win) "file:///C:/x/c.md" else "file:///x/c.md"
        val expectedFromUri = File(if (win) "C:\\x\\c.md" else "/x/c.md").normalize().path
        val r = LaunchRequest.parse(listOf("--new-note", "a.ssnote", absPdf, "--unknown", fileUriArg, "--", "--weird"), cwd)
        assertThat(r.newNote).isTrue()
        assertThat(r.quickNote).isFalse()
        assertThat(r.files).containsExactly(
            File(cwd, "a.ssnote").normalize().path,
            File(absPdf).normalize().path,
            expectedFromUri,
            File(cwd, "--weird").normalize().path,
        ).inOrder()
        val otherCwd = File(if (win) "C:\\elsewhere" else "/elsewhere")
        assertThat(LaunchRequest.parse(r.toArgs(), otherCwd).files).isEqualTo(r.files)
        assertThat(LaunchRequest.parse(emptyList()).isEmpty).isTrue()
        assertThat(LaunchRequest.parse(listOf("--quick-note")).quickNote).isTrue()
    }

    @Test fun titleBarModePerOs() {
        assertThat(TitleBarMode.choose(HostOs.Linux, useSystemTitleBar = false, jbrDecorations = false)).isEqualTo(TitleBarMode.Drawn)
        assertThat(TitleBarMode.choose(HostOs.Linux, useSystemTitleBar = true, jbrDecorations = true)).isEqualTo(TitleBarMode.System)
        assertThat(TitleBarMode.choose(HostOs.Windows, false, jbrDecorations = true)).isEqualTo(TitleBarMode.JbrCustom)
        assertThat(TitleBarMode.choose(HostOs.Windows, false, jbrDecorations = false)).isEqualTo(TitleBarMode.System)
        assertThat(TitleBarMode.choose(HostOs.MacOs, true, false)).isEqualTo(TitleBarMode.MacTransparent)
        assertThat(TitleBarMode.System.menusInTitleBar).isFalse()
    }

    @Test fun f6OrderFollowsTheSpecAndWraps() {
        val present = listOf(FocusRegion.NoteBody, FocusRegion.Sidebar, FocusRegion.MenuBar, FocusRegion.ListItems, FocusRegion.ListHeader)
        val order = generateSequence(FocusCycle.next(null, present, true)) { FocusCycle.next(it, present, true) }.take(6).toList()
        assertThat(order).containsExactly(
            FocusRegion.MenuBar, FocusRegion.Sidebar, FocusRegion.ListHeader, FocusRegion.ListItems, FocusRegion.NoteBody, FocusRegion.MenuBar,
        ).inOrder()
        assertThat(FocusCycle.next(FocusRegion.MenuBar, present, forward = false)).isEqualTo(FocusRegion.NoteBody)
        assertThat(FocusCycle.next(null, present, forward = false)).isEqualTo(FocusRegion.NoteBody)
        assertThat(FocusCycle.next(null, emptyList(), true)).isNull()
    }

    @Test fun regionsSkipHostsThatRefuseFocusAndGiveTheContext() {
        val regions = FocusRegions()
        regions.register(FocusRegion.Sidebar) { true }
        regions.register(FocusRegion.ListHeader) { false }
        val note = regions.register(FocusRegion.NoteBody) { true }
        assertThat(regions.cycle(true)).isEqualTo(FocusRegion.Sidebar)
        assertThat(regions.context()).isEqualTo(CommandContext.List)
        assertThat(regions.cycle(true)).isEqualTo(FocusRegion.NoteBody)
        assertThat(regions.context()).isEqualTo(CommandContext.Editor)
        note.close()
        assertThat(regions.focused).isNull()
        assertThat(regions.context(CommandContext.Global)).isEqualTo(CommandContext.Global)
        assertThat(regions.present).containsExactly(FocusRegion.Sidebar, FocusRegion.ListHeader).inOrder()
    }

    @Test fun paneStoreKeepsTheRestOfTheWindowRecord() {
        val records = HashMap<String, WindowRecord>()
        val store = object : WindowStateStore {
            override fun load(key: String) = records[key]
            override fun save(key: String, record: WindowRecord) { records[key] = record }
            override fun remove(key: String) { records.remove(key) }
            override fun keys() = records.keys
            override fun flush() = Unit
        }
        records["main"] = WindowRecord(bounds = WindowRect(1, 2, 900, 700), maximized = true)
        val panes = WindowStatePaneStore(store)
        assertThat(panes.load("main")).isNull()
        panes.save("main", PaneLayoutSnapshot(300f, 420f, sidebarCollapsed = true, listHidden = false))
        assertThat(records["main"]!!.bounds).isEqualTo(WindowRect(1, 2, 900, 700))
        assertThat(records["main"]!!.maximized).isTrue()
        assertThat(panes.load("main")).isEqualTo(PaneLayoutSnapshot(300f, 420f, true, false))
    }
}
