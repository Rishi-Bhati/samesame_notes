package org.samesame.notes.platform.desktop

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.platform.api.WindowButton
import org.samesame.notes.platform.api.WindowButtonLayout

class OsSettingsSourcesTest {
    /** Answers `gdbus call … ReadOne <ns> <key>` from [values] and lets the test push monitor lines. */
    private class FakeRunner(val values: MutableMap<String, String> = mutableMapOf(), val gtkTheme: String? = null) : CommandRunner {
        var onLine: ((String) -> Unit)? = null
        var streams = 0

        override fun run(command: List<String>, timeoutMs: Long): String? = when (command.first()) {
            "gdbus" -> values["${command[command.size - 2]} ${command.last()}"]?.let { "(<$it>,)\n" }
            "gsettings" -> gtkTheme?.let { "'$it'\n" }
            else -> null
        }

        override fun stream(command: List<String>, onLine: (String) -> Unit): AutoCloseable {
            streams++
            this.onLine = onLine
            return AutoCloseable { this.onLine = null }
        }

        fun signal(ns: String, key: String, value: String) {
            values["$ns $key"] = value
            onLine?.invoke("/org/freedesktop/portal/desktop: org.freedesktop.portal.Settings.SettingChanged ('$ns', '$key', <$value>)")
        }
    }

    @Test
    fun gvariantParsing() {
        assertThat(GVariantText.parseReadOne("(<uint32 1>,)\n")).isEqualTo("uint32 1")
        assertThat(GVariantText.parseReadOne("(<<uint32 2>>,)")).isEqualTo("uint32 2")
        assertThat(GVariantText.parseReadOne("garbage")).isNull()
        assertThat(GVariantText.uint("uint32 1")).isEqualTo(1)
        assertThat(GVariantText.bool("false")).isFalse()
        assertThat(GVariantText.string("'appmenu:close'")).isEqualTo("appmenu:close")
        val signal = GVariantText.parseSettingChanged(
            "/org/freedesktop/portal/desktop: org.freedesktop.portal.Settings.SettingChanged ('org.freedesktop.appearance', 'color-scheme', <uint32 1>)",
        )
        assertThat(signal).isEqualTo(Triple("org.freedesktop.appearance", "color-scheme", "uint32 1"))
        assertThat(GVariantText.parseSettingChanged("Monitoring signals on object …")).isNull()
    }

    @Test
    fun themeFollowsThePortalLive() {
        val runner = FakeRunner(mutableMapOf("org.freedesktop.appearance color-scheme" to "uint32 2"))
        val source = PortalThemeSource(PortalSettings(runner), runner)
        assertThat(source.systemDark).isFalse()
        val seen = ArrayList<Boolean>()
        val handle = source.observe { seen += it }
        runner.signal("org.freedesktop.appearance", "color-scheme", "uint32 1")
        runner.signal("org.freedesktop.appearance", "accent-color", "(0.1, 0.2, 0.3)")
        runner.signal("org.freedesktop.appearance", "color-scheme", "uint32 1")
        assertThat(seen).containsExactly(true)
        assertThat(source.systemDark).isTrue()
        handle.close()
        assertThat(runner.onLine).isNull()
    }

    @Test
    fun themeFallsBackToTheGtkThemeName() {
        val runner = FakeRunner(mutableMapOf("org.freedesktop.appearance color-scheme" to "uint32 0"), gtkTheme = "Adwaita-dark")
        assertThat(PortalThemeSource(PortalSettings(runner), runner).systemDark).isTrue()
        val none = FakeRunner()
        assertThat(PortalThemeSource(PortalSettings(none), none).systemDark).isFalse()
    }

    @Test
    fun reduceMotionFromEitherKey() {
        val runner = FakeRunner(mutableMapOf("org.gnome.desktop.interface enable-animations" to "true"))
        val source = PortalReduceMotionSource(PortalSettings(runner))
        assertThat(source.reduceMotion).isFalse()
        val seen = ArrayList<Boolean>()
        source.observe { seen += it }
        runner.signal("org.gnome.desktop.interface", "enable-animations", "false")
        runner.signal("org.freedesktop.appearance", "reduced-motion", "uint32 1")
        runner.signal("org.gnome.desktop.interface", "enable-animations", "true")
        runner.signal("org.freedesktop.appearance", "reduced-motion", "uint32 0")
        assertThat(seen).containsExactly(true, false).inOrder()
    }

    @Test
    fun oneMonitorProcessForAllListeners() {
        val runner = FakeRunner()
        val portal = PortalSettings(runner)
        val a = PortalThemeSource(portal, runner).observe { }
        val b = PortalReduceMotionSource(portal).observe { }
        assertThat(runner.streams).isEqualTo(1)
        a.close()
        assertThat(runner.onLine).isNotNull()
        b.close()
        assertThat(runner.onLine).isNull()
    }

    @Test
    fun buttonLayouts() {
        assertThat(WindowButtonLayout.parse("appmenu:close")).isEqualTo(WindowButtonLayout.GnomeDefault)
        assertThat(WindowButtonLayout.parse("icon:minimize,maximize,close")).isEqualTo(WindowButtonLayout.Full)
        assertThat(WindowButtonLayout.parse("close,minimize:")!!.left).containsExactly(WindowButton.Close, WindowButton.Minimize).inOrder()
        assertThat(WindowButtonLayout.parse("nonsense")).isNull()
        val portal = FakeRunner(mutableMapOf("org.gnome.desktop.wm.preferences button-layout" to "'close:'"))
        assertThat(LinuxWindowButtonLayoutSource(PortalSettings(portal)) { null }.read().left).containsExactly(WindowButton.Close)
        val kde = LinuxWindowButtonLayoutSource(PortalSettings(FakeRunner())) { if (it == "XDG_CURRENT_DESKTOP") "KDE" else null }
        assertThat(kde.read()).isEqualTo(WindowButtonLayout.Full)
        assertThat(LinuxWindowButtonLayoutSource(PortalSettings(FakeRunner())) { null }.read()).isEqualTo(WindowButtonLayout.GnomeDefault)
    }

    @Test
    fun windowsRegistryOutput() {
        assertThat(PollingThemeSource.windowsIsDark("    AppsUseLightTheme    REG_DWORD    0x0\r\n")).isTrue()
        assertThat(PollingThemeSource.windowsIsDark("    AppsUseLightTheme    REG_DWORD    0x1")).isFalse()
        assertThat(PollingThemeSource.windowsIsDark("ERROR")).isNull()
    }

    @Test
    fun windowsThemeAndReduceMotionFallBackWhenToolsMissingOrThrowing() {
        val missingRunner = object : CommandRunner {
            override fun run(command: List<String>, timeoutMs: Long): String? = null
            override fun stream(command: List<String>, onLine: (String) -> Unit): AutoCloseable? = null
        }
        assertThat(PollingThemeSource.windows(missingRunner).systemDark).isFalse()
        assertThat(PollingThemeSource({ error("reg unavailable") }).systemDark).isFalse()
        assertThat(FixedReduceMotionSource(reduceMotion = false).reduceMotion).isFalse()
        assertThat(PortalThemeSource(PortalSettings(missingRunner), missingRunner).systemDark).isFalse()
        assertThat(PortalReduceMotionSource(PortalSettings(missingRunner)).reduceMotion).isFalse()
    }
}
