package org.samesame.notes.feature.composer.text

import org.samesame.notes.core.model.richtext.LinkSchemes
import org.samesame.notes.core.richtext.TextLink

/**
 * Whether a tap (or the "Open" row of the selection menu) may hand [link] to another app. Stored link targets come
 * from imported and shared notes, and an unknown scheme is read as a [TextLink.Kind.Url], so a web link must be
 * http, https or mailto ([LinkSchemes.isOpenable]); detected phones, e-mails and addresses keep their own schemes.
 */
internal fun canOpenLink(link: TextLink): Boolean {
    val scheme = LinkSchemes.schemeOf(link.target)
    return when (link.kind) {
        TextLink.Kind.Url -> LinkSchemes.isOpenable(link.target)
        TextLink.Kind.Email -> scheme == "mailto"
        TextLink.Kind.Phone -> scheme == "tel"
        TextLink.Kind.Address -> scheme == "geo"
        TextLink.Kind.Date, TextLink.Kind.Time, TextLink.Kind.FileLink -> true
    }
}
