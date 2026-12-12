package org.samesame.notes.feature.composer.session

/** What Paste in the body text menu inserts. */
enum class PasteChoice {
    /** The system clipboard's text (the editor's own paste). */
    Text,

    /** The picture on the system clipboard, placed as a picture on the page. */
    Picture,

    /** The objects (ink, pictures, text boxes) copied inside the app ([EditorClipboard]). */
    Objects,

    /** Nothing to paste. */
    None,
}

/**
 * Picks what Paste inserts when the system clipboard and the app's object clipboard may both hold something: whichever
 * was copied last. Clip times are wall clock ms; [systemClipAtMillis] <= 0 means unknown, and then a text clip wins (it
 * is what the user sees offered by other apps) while a picture still loses to objects copied in this session.
 *
 * @param systemHasText the system clip reads as text (a URI that is a picture does not count).
 * @param systemHasPicture the system clip is a picture (an `image/` item with a content URI) the editor can place.
 * @param objectsCopiedAtMillis [EditorClipboard.copiedAtMillis] (0 = no objects).
 */
fun choosePaste(
    systemHasText: Boolean,
    systemHasPicture: Boolean,
    systemClipAtMillis: Long,
    objectsCopiedAtMillis: Long,
): PasteChoice {
    val hasObjects = objectsCopiedAtMillis > 0L
    val hasSystem = systemHasText || systemHasPicture
    if (!hasObjects) return when {
        systemHasPicture -> PasteChoice.Picture
        systemHasText -> PasteChoice.Text
        else -> PasteChoice.None
    }
    if (!hasSystem) return PasteChoice.Objects
    val systemNewer = when {
        systemClipAtMillis > 0L -> systemClipAtMillis > objectsCopiedAtMillis
        else -> systemHasText && !systemHasPicture
    }
    return when {
        !systemNewer -> PasteChoice.Objects
        systemHasPicture -> PasteChoice.Picture
        else -> PasteChoice.Text
    }
}
