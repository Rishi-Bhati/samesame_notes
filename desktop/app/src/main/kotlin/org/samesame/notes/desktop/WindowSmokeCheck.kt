package org.samesame.notes.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import org.samesame.notes.core.designsystem.menu.MenuItem
import org.samesame.notes.core.designsystem.pane.PaneLayoutState
import org.samesame.notes.core.designsystem.pane.WindowLayoutClass
import org.samesame.notes.desktop.focus.FocusRegion
import org.samesame.notes.desktop.screens.MainWindowBody
import org.samesame.notes.desktop.screens.placeholderSlots
import org.samesame.notes.desktop.shell.DesktopShell
import org.samesame.notes.desktop.shell.ShellWindow
import org.samesame.notes.desktop.shell.WindowKind
import org.samesame.notes.desktop.window.WindowChrome
import org.samesame.notes.desktop.window.WindowPlacement
import org.samesame.notes.desktop.window.WindowSizeSpec
import org.samesame.notes.platform.api.PaneRecord
import org.samesame.notes.platform.api.WindowRecord
import org.samesame.notes.platform.api.WindowRect
import org.samesame.notes.platform.desktop.PropertiesWindowStateStore
import java.io.File
import java.io.PrintStream

/**
 * `--smoke-window`: the main-window shell without a display. Renders the main window body headlessly at Wide,
 * Medium and Narrow widths and checks the layout class, builds the menu bar from the command registry, cycles F6
 * through the regions, and round-trips window state through the store and the restore rules (incl. a missing
 * monitor). Prints one OK line per check; exit 0 = all passed.
 */
object WindowSmokeCheck {
    const val FLAG = "--smoke-window"

    fun run(out: PrintStream, err: PrintStream): Int = try {
        val failures = ShellPng.withPreviewShell { shell -> checks(shell, out) }
        if (failures == 0) {
            out.println("window: OK")
            0
        } else {
            err.println("window: FAIL ($failures)")
            1
        }
    } catch (e: Exception) {
        err.println("window check failed: $e")
        e.printStackTrace(err)
        1
    }

    private fun checks(shell: DesktopShell, out: PrintStream): Int {
        var failures = 0
        fun check(name: String, ok: Boolean, detail: String) {
            if (ok) out.println("$name: OK ($detail)") else {
                out.println("$name: FAIL ($detail)")
                failures++
            }
        }

        val classes = listOf(1440, 1024, 800).map { layoutClassAt(shell, it) }
        check("layouts", classes == listOf(WindowLayoutClass.Wide, WindowLayoutClass.Medium, WindowLayoutClass.Narrow), "1440/1024/800 dp -> ${classes.joinToString("/")}")

        val main = ShellWindow(WindowKind.Main, APP_TITLE)
        shell.windows += main
        shell.activate(main)
        val menus = shell.menusFor(main)
        val file = menus.firstOrNull()?.entries.orEmpty().filterIsInstance<MenuItem>()
        val settingsOn = file.firstOrNull { it.label == "Settings" }?.enabled == true
        val newNoteOff = file.firstOrNull { it.label == "New note" }?.enabled == false
        check(
            "menus",
            menus.map { it.title } == listOf("File", "Edit", "Format", "Note", "View", "Window", "Help") && (shell.os.isMac || settingsOn) && newNoteOff,
            "${menus.size} menus, ${menus.sumOf { it.entries.size }} rows; shell commands bound, screen commands disabled until bound",
        )

        val order = f6Order(shell)
        val expected = listOf(FocusRegion.Sidebar, FocusRegion.ListHeader, FocusRegion.ListItems, FocusRegion.NoteBody, FocusRegion.Sidebar)
        check("f6", order == expected, order.joinToString(" -> "))

        val dir = File(shell.graph.appDirs.configDir)
        val file1 = File(dir, "smoke-window-state.properties")
        val record = WindowRecord(WindowRect(2600, 120, 1300, 820), WindowRect(2560, 0, 1920, 1080), panes = PaneRecord(300f, 420f, false, true))
        PropertiesWindowStateStore(file1).apply { save("main", record); flush() }
        val loaded = PropertiesWindowStateStore(file1).load("main")
        val primary = WindowRect(0, 0, 1920, 1080)
        val sameMonitors = WindowPlacement.restore(loaded?.bounds, loaded?.screen, listOf(primary, WindowRect(2560, 0, 1920, 1080)), WindowSizeSpec.Main)
        val monitorGone = WindowPlacement.restore(loaded?.bounds, loaded?.screen, listOf(primary), WindowSizeSpec.Main)
        check(
            "window state",
            loaded == record && sameMonitors == record.bounds && monitorGone == WindowRect(310, 130, 1300, 820),
            "saved+restored on its monitor; monitor gone -> centred on primary at ${monitorGone.width}x${monitorGone.height}",
        )
        return failures
    }

    /** Renders the main body [widthDp] wide (twice, as animations start a frame late) and returns its layout class. */
    fun layoutClassAt(shell: DesktopShell, widthDp: Int): WindowLayoutClass? {
        var seen: WindowLayoutClass? = null
        val regions = ShellWindow(WindowKind.Main, APP_TITLE).regions
        ImageComposeScene(widthDp, 700, Density(1f)) {
            WindowChrome(dark = false, density = shell.chromeDensity, reduceMotion = true) {
                Box(Modifier.size(widthDp.dp, 700.dp)) {
                    MainWindowBody(remember { PaneLayoutState() }, regions, remember { placeholderSlots(shell.registry, 0.3f) }, onLayoutClass = { seen = it })
                }
            }
        }.use { scene ->
            scene.render(0)
            scene.render(16_000_000)
        }
        return seen
    }

    /** F6 five times from nothing focused in a Wide main window; the regions focused, in order. */
    fun f6Order(shell: DesktopShell): List<FocusRegion?> {
        val w = ShellWindow(WindowKind.Main, APP_TITLE)
        val visited = ArrayList<FocusRegion?>()
        ImageComposeScene(1440, 900, Density(1f)) {
            WindowChrome(dark = false, density = shell.chromeDensity, reduceMotion = true) {
                Box(Modifier.size(1440.dp, 900.dp)) {
                    MainWindowBody(remember { PaneLayoutState() }, w.regions, remember { placeholderSlots(shell.registry, 0.3f) })
                }
            }
        }.use { scene ->
            var t = 0L
            scene.render(t)
            scene.render(16_000_000L.also { t += it })
            repeat(5) {
                w.regions.cycle(forward = true)
                t += 16_000_000L
                scene.render(t)
                visited += w.regions.focused
            }
        }
        return visited
    }
}
