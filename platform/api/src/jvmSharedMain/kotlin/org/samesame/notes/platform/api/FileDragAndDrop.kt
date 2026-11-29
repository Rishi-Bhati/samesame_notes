package org.samesame.notes.platform.api

import java.io.File

/**
 * Files in drag and drop with the OS (desktop-ux.md 5.2). A payload is the UI toolkit's own transfer object (on the
 * desktop an AWT `Transferable`); callers pass it through without looking inside, so no toolkit type appears here.
 */
interface FileDragAndDrop {
    /** Whether [payload] offers files (asked while dragging, without reading them). */
    fun carriesFiles(payload: Any): Boolean

    /** The files [payload] carries, or null when it carries none (or they can't be read). */
    fun filesIn(payload: Any): List<FileRef>?

    /**
     * A payload offering files to another app (file manager, desktop). [produce] runs only when the drop target asks
     * for the files (on drop), once; it may block while it exports. An empty list means "nothing to drop".
     */
    fun lazyFiles(produce: () -> List<File>): Any = outgoing(null, produce)

    /**
     * A payload for a drag out of this app: [appData] (e.g. note ids) for drops inside the app, read back with
     * [appData], and optionally files made lazily by [produce] for other apps.
     */
    fun outgoing(appData: String?, produce: (() -> List<File>)?): Any

    /** The [outgoing] app data of [payload], or null when it does not come from this app. */
    fun appData(payload: Any): String?
}
