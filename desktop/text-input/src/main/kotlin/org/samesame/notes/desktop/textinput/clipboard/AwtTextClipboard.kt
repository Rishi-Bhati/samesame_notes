package org.samesame.notes.desktop.textinput.clipboard

import kotlinx.serialization.json.Json
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.core.model.richtext.RichTextOps
import org.samesame.notes.desktop.textinput.api.TextClip
import org.samesame.notes.desktop.textinput.api.TextClipboard
import java.awt.datatransfer.Clipboard
import java.awt.datatransfer.ClipboardOwner
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException

/**
 * Rich text clip format: the [RichText] model as JSON (the note file's own serialisation), under a private MIME type.
 * Read back with [RichTextOps.sanitise], because another process may have put anything under that type.
 */
object RichClipCodec {
    const val MIME = "application/x-samesame-richtext"

    /** Bigger clips are refused on read (a hostile or broken clip must not exhaust memory). */
    const val MAX_CHARS = 4_000_000

    private val json = Json { ignoreUnknownKeys = true }

    fun encode(rt: RichText): String = json.encodeToString(RichText.serializer(), rt)

    fun decode(s: String): RichText? {
        if (s.length > MAX_CHARS) return null
        return runCatching { RichTextOps.sanitise(json.decodeFromString(RichText.serializer(), s)) }.getOrNull()
    }
}

/**
 * The OS clipboard through AWT: a copy offers our rich flavour ([RichClipCodec]) and plain text; a paste prefers the rich
 * flavour. Like Android's in-app `RichClipboard`, the last rich copy is also remembered in-process and used when the
 * clipboard still holds exactly its plain text (some clipboard managers on Linux re-own the clip as plain text).
 *
 * [clipboard] is a parameter so tests can pass a private `Clipboard("test")` (the system one throws when headless).
 */
class AwtTextClipboard(private val clipboard: () -> Clipboard?) : TextClipboard {

    private var lastRich: RichText? = null
    private var lastPlain: String? = null

    override fun put(clip: TextClip) {
        val cb = clipboard() ?: return
        lastRich = clip.rich
        lastPlain = clip.plain
        runCatching { cb.setContents(RichTransferable(clip), RichTransferable.OWNER) }
    }

    override fun get(): TextClip? {
        val cb = clipboard() ?: return null
        val contents = runCatching { cb.getContents(null) }.getOrNull() ?: return null
        val rich = if (contents.isDataFlavorSupported(RICH_FLAVOR)) {
            (runCatching { contents.getTransferData(RICH_FLAVOR) }.getOrNull() as? String)?.let(RichClipCodec::decode)
        } else null
        val plain = if (contents.isDataFlavorSupported(DataFlavor.stringFlavor)) {
            runCatching { contents.getTransferData(DataFlavor.stringFlavor) as? String }.getOrNull()
        } else null
        if (rich != null) return TextClip(plain ?: rich.plainText(), rich)
        if (plain == null) return null
        val remembered = lastRich?.takeIf { lastPlain == plain || it.plainText() == plain }
        return TextClip(plain, remembered)
    }

    override fun hasText(): Boolean {
        val cb = clipboard() ?: return false
        return runCatching {
            cb.isDataFlavorAvailable(DataFlavor.stringFlavor) || cb.isDataFlavorAvailable(RICH_FLAVOR)
        }.getOrDefault(false)
    }

    private class RichTransferable(private val clip: TextClip) : Transferable {
        private val encoded: String? = clip.rich?.let(RichClipCodec::encode)

        override fun getTransferDataFlavors(): Array<DataFlavor> =
            if (encoded != null) arrayOf(RICH_FLAVOR, DataFlavor.stringFlavor) else arrayOf(DataFlavor.stringFlavor)

        override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = transferDataFlavors.any { it.equals(flavor) }

        override fun getTransferData(flavor: DataFlavor): Any = when {
            flavor.equals(RICH_FLAVOR) && encoded != null -> encoded
            flavor.equals(DataFlavor.stringFlavor) -> clip.plain
            else -> throw UnsupportedFlavorException(flavor)
        }

        companion object {
            val OWNER = ClipboardOwner { _, _ -> }
        }
    }

    companion object {
        /** Our flavour; a String representation class, so it also works across JVMs where the OS carries the MIME type. */
        val RICH_FLAVOR: DataFlavor = DataFlavor("${RichClipCodec.MIME};class=java.lang.String", "SameSame rich text")

        /** The system clipboard, or null when headless / not available. */
        fun system(): AwtTextClipboard = AwtTextClipboard {
            runCatching { java.awt.Toolkit.getDefaultToolkit().systemClipboard }.getOrNull()
        }
    }
}
