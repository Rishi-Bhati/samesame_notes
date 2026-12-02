package org.samesame.notes.desktop.textinput.api

import org.samesame.notes.core.model.richtext.RichText

/**
 * What a Copy / Cut of note text puts on the clipboard: [plain] is the text other apps get (list markers written out,
 * see `ClipboardText.withListMarkers`), [rich] the styled slice our own editors paste back (runs, links, paragraph
 * styles). A clip read from another app has only [plain].
 */
data class TextClip(val plain: String, val rich: RichText? = null)

/**
 * The system clipboard as the desktop text editor sees it. Implementations: `AwtTextClipboard` (desktop:text-input,
 * our own rich flavour plus plain text) and [InMemoryTextClipboard] (tests, headless smokes). Every implementation
 * passes [TextClipboardContract].
 */
interface TextClipboard {
    /** Replaces the clipboard with [clip]. */
    fun put(clip: TextClip)

    /**
     * The clip to paste: with [TextClip.rich] when the clipboard holds our rich format (or still holds exactly the
     * plain text of our last copy), plain text otherwise; null when there is no text.
     */
    fun get(): TextClip?

    /** True when [get] would return text (cheap; used to enable Paste in menus). */
    fun hasText(): Boolean
}

/** A process-local clipboard: the test fake and the headless fallback. */
class InMemoryTextClipboard : TextClipboard {
    private var clip: TextClip? = null

    override fun put(clip: TextClip) {
        this.clip = clip
    }

    override fun get(): TextClip? = clip

    override fun hasText(): Boolean = clip != null

    /** Another app replaced the clipboard with plain [text] (tests). */
    fun putForeign(text: String) {
        clip = TextClip(text)
    }
}
