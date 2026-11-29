package org.samesame.notes.feature.textdoc

import org.samesame.notes.core.model.textdoc.LineEnding
import org.samesame.notes.core.model.textdoc.TextEncoding

/** How a Markdown document is shown: styled while editing, plain source, or the read-only rendered preview. */
enum class MarkdownViewMode { Live, Source, Preview }

/** The line under the toolbar of a read-only document. */
enum class ReadOnlyNotice {
    /** Editable: no line. */
    None,

    /** Complete but not writable (the sender granted read access only): "Read-only". */
    ReadOnly,

    /** Cut at the editor's 5 MB cap: "Showing first 5 MB · Read-only". */
    Truncated,

    /** A locked Markdown note: "Locked note · Read-only". */
    LockedNote,
}

/** Everything the text document screen draws. */
data class TextDocUiState(
    val text: String = "",
    val encoding: TextEncoding = TextEncoding.Utf8,
    val lineEnding: LineEnding = LineEnding.Lf,
    val hasBom: Boolean = false,
    val isModified: Boolean = false,
    val isReadOnly: Boolean = false,
    /** Only the first 5 MB were read (the file is longer); always read-only. */
    val isTruncated: Boolean = false,
    val isMonospace: Boolean = false,
    val isWrap: Boolean = true,
    val isHtmlPreview: Boolean = false,
    /**
     * Counts text changes that did not come from typing in the editor (opening, undo, redo, replace, a task ticked in
     * the preview). The editor adopts [text] only when this changes: otherwise [text] can be a few keystrokes behind
     * what the editor already shows, and copying it back would wipe the newer input.
     */
    val externalEdits: Int = 0,
    /** Counts find navigation (find, next, previous, replace): the editor selects the active match when it changes. */
    val findMoves: Int = 0,
    /** The Markdown view; only meaningful when [isMarkdown]. */
    val markdownMode: MarkdownViewMode = MarkdownViewMode.Source,
    /** The editing view (Live or Source) used next to the preview and when leaving it. */
    val markdownEditMode: MarkdownViewMode = MarkdownViewMode.Live,
    val isMarkdown: Boolean = false,
    /** An HTML file: the only kind that offers the Rendered view. */
    val isHtml: Boolean = false,
    val isLockedNote: Boolean = false,
    val findQuery: String = "",
    val replaceQuery: String = "",
    val activeMatchIndex: Int = -1,
    val matchCount: Int = 0,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val isLoading: Boolean = true,
    val isSaving: Boolean = false,
    val loadFailed: Boolean = false,
    /** The file's name, when the caller knows it. */
    val title: String? = null,
) {
    /** The "Rendered" menu item shows for HTML files only; Markdown has its own Live/Source/Preview views. */
    val canShowRendered: Boolean get() = isHtml

    val isMarkdownPreview: Boolean get() = isMarkdown && markdownMode == MarkdownViewMode.Preview

    /** True when the editor styles Markdown in place (a Markdown document in the Live view). */
    val isLiveMarkdown: Boolean get() = isMarkdown && markdownMode == MarkdownViewMode.Live

    /** What the read-only line says: "Showing first 5 MB" only when the file really was cut. */
    val readOnlyNotice: ReadOnlyNotice
        get() = when {
            !isReadOnly -> ReadOnlyNotice.None
            isLockedNote -> ReadOnlyNotice.LockedNote
            isTruncated -> ReadOnlyNotice.Truncated
            else -> ReadOnlyNotice.ReadOnly
        }
}
