package org.samesame.notes.platform.desktop

import org.samesame.notes.platform.api.ThemeSource
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * A [ThemeSource] that asks an OS tool every [periodMs] while observed: Windows `reg query … AppsUseLightTheme`
 * ([windows]), macOS `defaults read -g AppleInterfaceStyle` ([macOs]). An interim implementation (compile-tested;
 * Linux is what runs): the native notification hooks (WM_SETTINGCHANGE, NSApp effectiveAppearance KVO) replace it
 * in the OS-integration job without touching callers.
 */
class PollingThemeSource(
    private val read: () -> Boolean,
    private val periodMs: Long = 2_000,
) : ThemeSource {
    @Volatile private var last = runCatching(read).getOrDefault(false)
    private val listeners = CopyOnWriteArraySet<(Boolean) -> Unit>()
    private var task: ScheduledFuture<*>? = null

    override val systemDark: Boolean get() = last

    @Synchronized
    override fun observe(listener: (Boolean) -> Unit): AutoCloseable {
        listeners += listener
        if (task == null) {
            task = scheduler.scheduleWithFixedDelay({
                val now = runCatching(read).getOrDefault(last)
                if (now != last) {
                    last = now
                    listeners.forEach { it(now) }
                }
            }, periodMs, periodMs, TimeUnit.MILLISECONDS)
        }
        return AutoCloseable {
            synchronized(this) {
                listeners -= listener
                if (listeners.isEmpty()) {
                    task?.cancel(false)
                    task = null
                }
            }
        }
    }

    companion object {
        private val scheduler = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "theme-poll").apply { isDaemon = true } }

        fun windows(runner: CommandRunner = SystemCommandRunner) = PollingThemeSource({
            runner.run(listOf("reg", "query", "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize", "/v", "AppsUseLightTheme"))
                ?.let(::windowsIsDark) ?: false
        })

        fun macOs(runner: CommandRunner = SystemCommandRunner) = PollingThemeSource({
            // Exits non-zero (null) in light mode.
            runner.run(listOf("defaults", "read", "-g", "AppleInterfaceStyle"))?.trim().equals("Dark", ignoreCase = true)
        })

        /** `AppsUseLightTheme    REG_DWORD    0x0` -> dark. */
        internal fun windowsIsDark(output: String): Boolean? =
            Regex("""AppsUseLightTheme\s+REG_DWORD\s+0x([0-9a-fA-F]+)""").find(output)?.groupValues?.get(1)?.toIntOrNull(16)?.let { it == 0 }
    }
}

/** A [ThemeSource] that never changes (tests, headless runs, unknown OSes). */
class FixedThemeSource(override val systemDark: Boolean = false) : ThemeSource {
    override fun observe(listener: (Boolean) -> Unit): AutoCloseable = AutoCloseable { }
}
