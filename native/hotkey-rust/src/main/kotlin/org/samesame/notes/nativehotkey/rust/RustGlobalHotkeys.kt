package org.samesame.notes.nativehotkey.rust

import org.samesame.notes.platform.api.GlobalHotkeys
import org.samesame.notes.platform.api.HotkeyAvailability
import org.samesame.notes.platform.api.HotkeyChord
import org.samesame.notes.platform.api.HotkeyModifier
import org.samesame.notes.platform.api.HotkeyOs
import org.samesame.notes.platform.api.Registration
import org.samesame.notes.platform.api.current
import java.util.concurrent.ConcurrentHashMap

/**
 * Rust-backed [GlobalHotkeys] (`native/ss_hotkey`, the `global-hotkey` crate): X11 on Linux, Windows and macOS.
 *
 * No native -> JVM callback: a daemon thread polls `ss_hotkey_poll()` and runs the registered callbacks, so the
 * native side never calls into the JVM. Unavailable sessions (Wayland without an X11 display, a missing or broken
 * library) report [HotkeyAvailability.Unsupported] instead of crashing; the composition root falls back to
 * `NoGlobalHotkeys`.
 */
class RustGlobalHotkeys(
    private val env: Map<String, String> = System.getenv(),
    private val load: () -> Unit = { NativeLibraryLoader.load("ss_hotkey") },
    private val osName: String = System.getProperty("os.name").orEmpty(),
) : GlobalHotkeys {
    private val loadFailure: String? by lazy {
        try {
            load()
            null
        } catch (t: Throwable) {
            t.message ?: t.toString()
        }
    }

    private val callbacks = ConcurrentHashMap<Int, () -> Unit>()

    @Volatile
    private var pollThread: Thread? = null

    override fun availability(): HotkeyAvailability {
        waylandReason(env)?.let { return HotkeyAvailability.Unsupported(it) }
        linuxWithoutX11(env, osName)?.let { return HotkeyAvailability.Unsupported(it) }
        loadFailure?.let { return HotkeyAvailability.Unsupported("native hotkey library unavailable: $it") }
        return try {
            if (nativeAvailability() == 0) {
                HotkeyAvailability.Available
            } else {
                HotkeyAvailability.Unsupported(nativeLastError().orEmpty().ifBlank { "global shortcuts are unavailable" })
            }
        } catch (t: Throwable) {
            HotkeyAvailability.Unsupported("native hotkey library failed: ${t.message ?: t}")
        }
    }

    override fun register(chord: HotkeyChord, onPressed: () -> Unit): Registration {
        when (val current = availability()) {
            is HotkeyAvailability.Unsupported -> throw UnsupportedOperationException(current.reason)
            HotkeyAvailability.Available -> Unit
        }
        val id = nativeRegister(chord.modifierBits(), chord.key)
        if (id < 0) {
            val reason = runCatching { nativeLastError() }.getOrNull().orEmpty()
                .ifBlank { "cannot register ${chord.format(HotkeyOs.current())}" }
            throw IllegalStateException(reason)
        }
        callbacks[id] = onPressed
        ensurePolling()
        return Registration { unregister(id) }
    }

    private fun unregister(id: Int) {
        if (callbacks.remove(id) != null) {
            runCatching { nativeUnregister(id) }
        }
    }

    private fun ensurePolling() {
        if (pollThread?.isAlive == true) return
        synchronized(this) {
            if (pollThread?.isAlive == true) return
            pollThread = Thread({
                while (!Thread.currentThread().isInterrupted) {
                    val id = runCatching { nativePoll() }.getOrDefault(-1)
                    if (id >= 0) {
                        callbacks[id]?.invoke()
                    } else {
                        try {
                            Thread.sleep(POLL_MILLIS)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                }
            }, "samesame-hotkey-poll").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun HotkeyChord.modifierBits(): Int = modifiers.fold(0) { bits, modifier ->
        bits or when (modifier) {
            HotkeyModifier.Control -> MOD_CONTROL
            HotkeyModifier.Alt -> MOD_ALT
            HotkeyModifier.Shift -> MOD_SHIFT
            HotkeyModifier.Meta -> MOD_META
        }
    }

    private external fun nativeAvailability(): Int

    private external fun nativeRegister(modifiers: Int, key: String): Int

    private external fun nativeUnregister(id: Int): Int

    private external fun nativePoll(): Int

    private external fun nativeLastError(): String?

    companion object {
        const val POLL_MILLIS = 25L

        // Must match native/ss_hotkey/src/chord.rs.
        const val MOD_CONTROL = 1 shl 0
        const val MOD_ALT = 1 shl 1
        const val MOD_SHIFT = 1 shl 2
        const val MOD_META = 1 shl 3

        /** Wayland without XWayland cannot use `global-hotkey`; the portal path is U5 work (desktop-ux.md 5.4). */
        fun waylandReason(env: Map<String, String>): String? {
            val wayland = env["XDG_SESSION_TYPE"].orEmpty().equals("wayland", ignoreCase = true)
            val hasX11 = !env["DISPLAY"].isNullOrBlank()
            return if (wayland && !hasX11) {
                "Wayland session without an X11 display: global shortcuts need the desktop portal, which is not wired yet"
            } else {
                null
            }
        }

        /**
         * On Linux the crate's manager reports success even when its X11 thread cannot connect, so a missing
         * `DISPLAY` is checked here; headless CI then reports Unsupported instead of a hotkey that cannot fire.
         */
        fun linuxWithoutX11(env: Map<String, String>, osName: String): String? {
            val linux = osName.lowercase().contains("linux")
            val hasX11 = !env["DISPLAY"].isNullOrBlank()
            return if (linux && !hasX11) {
                "Linux session without an X11 display: global shortcuts need X11 or the desktop portal"
            } else {
                null
            }
        }
    }
}
