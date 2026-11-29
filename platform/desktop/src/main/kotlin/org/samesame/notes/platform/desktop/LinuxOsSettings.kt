package org.samesame.notes.platform.desktop

import org.samesame.notes.platform.api.ReduceMotionSource
import org.samesame.notes.platform.api.ThemeSource
import org.samesame.notes.platform.api.WindowButtonLayout
import org.samesame.notes.platform.api.WindowButtonLayoutSource
import java.util.concurrent.CopyOnWriteArraySet

/** Shared value + listeners for the portal-backed sources. */
private class Observed<T>(initial: T) {
    @Volatile var value: T = initial
    private val listeners = CopyOnWriteArraySet<(T) -> Unit>()

    fun set(v: T) {
        if (v == value) return
        value = v
        listeners.forEach { it(v) }
    }

    fun add(l: (T) -> Unit): AutoCloseable {
        listeners += l
        return AutoCloseable { listeners -= l }
    }
}

/**
 * Linux [ThemeSource] (desktop-ux.md 6.1): the portal's `org.freedesktop.appearance color-scheme` (1 = prefer dark,
 * 2 = prefer light), live through SettingChanged; with no preference or no portal, a GTK theme whose name contains
 * "dark" (`gsettings get org.gnome.desktop.interface gtk-theme`).
 */
class PortalThemeSource(
    private val portal: PortalSettings,
    private val runner: CommandRunner = SystemCommandRunner,
) : ThemeSource {
    private val state = Observed(compute(GVariantText.uint(portal.read(PortalSettings.APPEARANCE, COLOR_SCHEME))))

    override val systemDark: Boolean get() = state.value

    private fun compute(scheme: Int?): Boolean = when (scheme) {
        1 -> true
        2 -> false
        else -> GVariantText.string(runner.run(listOf("gsettings", "get", "org.gnome.desktop.interface", "gtk-theme")))
            ?.contains("dark", ignoreCase = true) ?: false
    }

    override fun observe(listener: (Boolean) -> Unit): AutoCloseable {
        val handle = state.add(listener)
        val watch = portal.observe { ns, key, value ->
            if (ns == PortalSettings.APPEARANCE && key == COLOR_SCHEME) state.set(compute(GVariantText.uint(value)))
        }
        return AutoCloseable {
            handle.close()
            watch.close()
        }
    }

    companion object {
        const val COLOR_SCHEME = "color-scheme"
    }
}

/**
 * Linux [ReduceMotionSource] (desktop-ux.md 5.8): the portal's `org.freedesktop.appearance reduced-motion` (1 =
 * reduce) or GNOME's `org.gnome.desktop.interface enable-animations` = false, live. The `samesame.reduceMotion`
 * system property overrides both.
 */
class PortalReduceMotionSource(private val portal: PortalSettings) : ReduceMotionSource {
    private val forced = System.getProperty(FixedReduceMotionSource.PROPERTY)?.toBooleanStrictOrNull()
    @Volatile private var reduced = GVariantText.uint(portal.read(PortalSettings.APPEARANCE, REDUCED_MOTION)) == 1
    @Volatile private var animationsOff = GVariantText.bool(portal.read(GNOME_INTERFACE, ENABLE_ANIMATIONS)) == false
    private val state = Observed(value())

    private fun value() = forced ?: (reduced || animationsOff)

    override val reduceMotion: Boolean get() = state.value

    override fun observe(listener: (Boolean) -> Unit): AutoCloseable {
        val handle = state.add(listener)
        if (forced != null) return handle
        val watch = portal.observe { ns, key, value ->
            when {
                ns == PortalSettings.APPEARANCE && key == REDUCED_MOTION -> reduced = GVariantText.uint(value) == 1
                ns == GNOME_INTERFACE && key == ENABLE_ANIMATIONS -> animationsOff = GVariantText.bool(value) == false
                else -> return@observe
            }
            state.set(value())
        }
        return AutoCloseable {
            handle.close()
            watch.close()
        }
    }

    companion object {
        const val REDUCED_MOTION = "reduced-motion"
        const val GNOME_INTERFACE = "org.gnome.desktop.interface"
        const val ENABLE_ANIMATIONS = "enable-animations"
    }
}

/**
 * Linux [WindowButtonLayoutSource] (desktop-ux.md 6.3): the portal's `org.gnome.desktop.wm.preferences button-layout`
 * (KDE's portal answers it too), else KDE's full set when running under KDE, else GNOME's close-only default.
 */
class LinuxWindowButtonLayoutSource(
    private val portal: PortalSettings,
    private val env: (String) -> String? = System::getenv,
) : WindowButtonLayoutSource {
    override fun read(): WindowButtonLayout {
        GVariantText.string(portal.read("org.gnome.desktop.wm.preferences", "button-layout"))
            ?.let(WindowButtonLayout::parse)
            ?.let { return it }
        val desktop = env("XDG_CURRENT_DESKTOP").orEmpty()
        return if (desktop.contains("KDE", ignoreCase = true)) WindowButtonLayout.Full else WindowButtonLayout.GnomeDefault
    }
}
