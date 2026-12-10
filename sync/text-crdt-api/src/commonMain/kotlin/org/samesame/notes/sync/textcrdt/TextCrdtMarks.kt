package org.samesame.notes.sync.textcrdt

/**
 * Canonical CRDT mark keys and expand rules matching `spikes/crdt/FINDINGS.md`.
 *
 * Character styles (`bold`, `italic`, `underline`, `strike`, `color`, `highlight`, `size`) use
 * `expand = after` so typing at the end of a styled run continues the style.
 * Links, inline object anchors, and paragraph marks (`link`, `obj`, `p.*`) use `expand = none`
 * so typing next to them never extends them.
 */
object TextCrdtMarks {
    /** Container name inside the Loro document. */
    const val CONTAINER_NAME = "t"

    // Character marks (expand = after)
    const val BOLD = "bold"
    const val ITALIC = "italic"
    const val UNDERLINE = "underline"
    const val STRIKE = "strike"
    const val COLOR = "color"
    const val HIGHLIGHT = "highlight"
    const val SIZE = "size"

    // Character marks (expand = none)
    const val LINK = "link"
    const val OBJ = "obj"

    // Paragraph marks on the '\n' ending each paragraph (expand = none)
    const val P_ALIGN = "p.align"
    const val P_INDENT = "p.indent"
    const val P_LIST = "p.list"
    const val P_CHECKBOX = "p.checkbox"
    const val P_CHECKED = "p.checked"

    /** Marks configured with Loro `expand = after`. */
    val EXPAND_AFTER_KEYS: List<String> = listOf(
        BOLD,
        ITALIC,
        UNDERLINE,
        STRIKE,
        COLOR,
        HIGHLIGHT,
        SIZE,
    )

    /** Marks configured with Loro `expand = none`. */
    val EXPAND_NONE_KEYS: List<String> = listOf(
        LINK,
        OBJ,
        P_ALIGN,
        P_INDENT,
        P_LIST,
        P_CHECKBOX,
        P_CHECKED,
    )
}
