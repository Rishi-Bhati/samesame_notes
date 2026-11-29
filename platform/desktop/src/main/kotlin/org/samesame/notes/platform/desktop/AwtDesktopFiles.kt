package org.samesame.notes.platform.desktop

import org.samesame.notes.platform.api.DesktopFiles
import java.awt.Desktop
import java.awt.GraphicsEnvironment
import java.awt.Toolkit
import java.awt.datatransfer.ClipboardOwner
import java.awt.datatransfer.Transferable
import java.io.File
import org.samesame.notes.platform.api.FileRef
import javax.swing.JFileChooser
import javax.swing.filechooser.FileNameExtensionFilter

/**
 * [DesktopFiles] with AWT/Swing: the clipboard gets a Java file list (AWT offers it to native apps as `text/uri-list`);
 * Show in folder uses
 * `Desktop.browseFileDirectory` where supported, else opens the parent directory (`xdg-open` on Linux). The directory
 * pick is a Swing chooser for now (the portal file chooser on Wayland comes with the Files job, U5).
 */
class AwtDesktopFiles(private val runner: CommandRunner = SystemCommandRunner) : DesktopFiles {
    override fun copyToClipboard(files: List<File>): Boolean {
        if (files.isEmpty() || GraphicsEnvironment.isHeadless()) return false
        return runCatching {
            val payload = AwtFileDragAndDrop().lazyFiles { files } as Transferable
            Toolkit.getDefaultToolkit().systemClipboard.setContents(payload, ClipboardOwner { _, _ -> })
        }.isSuccess
    }

    override fun showInFolder(file: File): Boolean {
        val dir = if (file.isDirectory) file else file.absoluteFile.parentFile ?: return false
        if (Desktop.isDesktopSupported()) {
            val d = Desktop.getDesktop()
            if (d.isSupported(Desktop.Action.BROWSE_FILE_DIR) && runCatching { d.browseFileDirectory(file) }.isSuccess) return true
            if (d.isSupported(Desktop.Action.OPEN) && runCatching { d.open(dir) }.isSuccess) return true
        }
        // xdg-open returns once the file manager is asked; its own exit code says whether that worked.
        return runner.run(listOf("xdg-open", dir.absolutePath), timeoutMs = 5_000) != null
    }

    override fun chooseFiles(title: String, extensions: List<String>, multiple: Boolean): List<FileRef> {
        if (GraphicsEnvironment.isHeadless()) return emptyList()
        val chooser = JFileChooser(File(System.getProperty("user.home"))).apply {
            dialogTitle = title
            fileSelectionMode = JFileChooser.FILES_ONLY
            isMultiSelectionEnabled = multiple
            if (extensions.isNotEmpty()) fileFilter = FileNameExtensionFilter(extensions.joinToString(", ") { "*.$it" }, *extensions.toTypedArray())
        }
        if (chooser.showOpenDialog(null) != JFileChooser.APPROVE_OPTION) return emptyList()
        val files = if (multiple) chooser.selectedFiles.toList() else listOfNotNull(chooser.selectedFile)
        return files.filter { it.isFile }.map { PathFileRef(it.toPath()) }
    }

    override fun chooseSaveFile(title: String, suggestedName: String, extension: String?): FileRef? {
        if (GraphicsEnvironment.isHeadless()) return null
        val chooser = JFileChooser(File(System.getProperty("user.home"))).apply {
            dialogTitle = title
            selectedFile = File(currentDirectory, suggestedName)
            if (!extension.isNullOrBlank()) fileFilter = FileNameExtensionFilter("*.$extension", extension)
        }
        if (chooser.showSaveDialog(null) != JFileChooser.APPROVE_OPTION) return null
        var target = chooser.selectedFile ?: return null
        if (!extension.isNullOrBlank() && target.extension.isEmpty()) target = File(target.parentFile, "${target.name}.$extension")
        return PathFileRef(target.toPath())
    }

    override fun chooseDirectory(title: String, start: File?): File? {
        if (GraphicsEnvironment.isHeadless()) return null
        val chooser = JFileChooser(start ?: File(System.getProperty("user.home"))).apply {
            dialogTitle = title
            fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
            isAcceptAllFileFilterUsed = false
        }
        return if (chooser.showSaveDialog(null) == JFileChooser.APPROVE_OPTION) chooser.selectedFile else null
    }

    override fun openWithSystem(file: File): Boolean {
        if (!file.exists()) return false
        if (Desktop.isDesktopSupported()) {
            val d = Desktop.getDesktop()
            if (d.isSupported(Desktop.Action.OPEN) && runCatching { d.open(file) }.isSuccess) return true
        }
        return runner.run(listOf("xdg-open", file.absolutePath), timeoutMs = 5_000) != null
    }

    override fun copyText(text: String): Boolean {
        if (GraphicsEnvironment.isHeadless()) return false
        return runCatching {
            Toolkit.getDefaultToolkit().systemClipboard.setContents(java.awt.datatransfer.StringSelection(text), ClipboardOwner { _, _ -> })
        }.isSuccess
    }
}
