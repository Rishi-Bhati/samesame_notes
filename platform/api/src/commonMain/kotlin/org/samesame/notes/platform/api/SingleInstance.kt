package org.samesame.notes.platform.api

/**
 * One running app per user session (desktop-ux.md 4.3 tray/jump list, 5.4): a second launch hands its arguments
 * (`--new-note`, `--quick-note`, file paths) to the running instance and exits.
 */
interface SingleInstance {
    /**
     * Becomes the primary instance, or hands [args] to the one already running. Returns true when this process is
     * the primary one (it keeps running and receives later hand-offs through [onHandOff]); false when the arguments
     * were delivered and this process should exit.
     */
    fun acquire(args: List<String>): Boolean

    /** Called (on a background thread) with the arguments of each later launch, until the handle is closed. */
    fun onHandOff(listener: (List<String>) -> Unit): AutoCloseable

    /** Stops listening and releases the instance lock. */
    fun release()
}
