package org.samesame.notes.platform.desktop

import org.samesame.notes.platform.api.FileDragAndDrop
import org.samesame.notes.platform.api.FileRef
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.io.File
import java.net.URI

/**
 * [FileDragAndDrop] over AWT data transfer. Reads the Java file list flavour, or `text/uri-list` (what some Linux file
 * managers offer on X11 and Wayland instead); offers files as a Java file list, which AWT maps to `text/uri-list` for
 * native targets.
 */
class AwtFileDragAndDrop : FileDragAndDrop {
    override fun carriesFiles(payload: Any): Boolean {
        val t = payload as? Transferable ?: return false
        return t.isDataFlavorSupported(DataFlavor.javaFileListFlavor) || t.isDataFlavorSupported(UriList)
    }

    override fun filesIn(payload: Any): List<FileRef>? {
        val t = payload as? Transferable ?: return null
        val files = runCatching {
            when {
                t.isDataFlavorSupported(DataFlavor.javaFileListFlavor) ->
                    (t.getTransferData(DataFlavor.javaFileListFlavor) as? List<*>)?.filterIsInstance<File>()
                t.isDataFlavorSupported(UriList) -> parseUriList(t.getTransferData(UriList) as? String)
                else -> null
            }
        }.getOrNull() ?: return null
        return files.filter { it.isFile }.map { PathFileRef(it.toPath()) }.takeIf { it.isNotEmpty() }
    }

    override fun outgoing(appData: String?, produce: (() -> List<File>)?): Any = Outgoing(appData, produce)

    override fun appData(payload: Any): String? {
        val t = payload as? Transferable ?: return null
        if (!t.isDataFlavorSupported(AppFlavor)) return null
        return runCatching { t.getTransferData(AppFlavor) as? String }.getOrNull()
    }

    /** App data for drops inside the app, and a Java file list made on the first request (the drop), then kept. */
    private class Outgoing(private val appData: String?, private val produce: (() -> List<File>)?) : Transferable {
        private var files: List<File>? = null

        @Synchronized
        private fun files(): List<File> = files ?: runCatching { produce?.invoke() }.getOrNull().orEmpty().also { files = it }

        override fun getTransferDataFlavors(): Array<DataFlavor> = listOfNotNull(
            AppFlavor.takeIf { appData != null },
            DataFlavor.javaFileListFlavor.takeIf { produce != null },
            UriList.takeIf { produce != null },
        ).toTypedArray()

        override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = flavor in transferDataFlavors

        override fun getTransferData(flavor: DataFlavor): Any = when {
            flavor == AppFlavor && appData != null -> appData
            flavor == DataFlavor.javaFileListFlavor && produce != null -> files()
            flavor == UriList && produce != null -> files().joinToString("\r\n", postfix = "\r\n") { it.toURI().toString() }
            else -> throw UnsupportedFlavorException(flavor)
        }
    }

    companion object {
        val UriList: DataFlavor = DataFlavor("text/uri-list;class=java.lang.String")

        /** This app's own drags (note ids); other apps never see it. */
        val AppFlavor: DataFlavor = DataFlavor("application/x-samesame-notes;class=java.lang.String")

        /** RFC 2483 `text/uri-list`: one URI per line, `#` comments; only `file:` URIs are kept. */
        fun parseUriList(text: String?): List<File> = text.orEmpty().lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapNotNull { line -> runCatching { URI(line) }.getOrNull()?.takeIf { it.scheme == "file" }?.let { runCatching { File(it) }.getOrNull() } }
            .toList()
    }
}
