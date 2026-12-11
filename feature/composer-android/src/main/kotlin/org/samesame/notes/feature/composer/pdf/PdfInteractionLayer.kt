package org.samesame.notes.feature.composer.pdf

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.withTimeoutOrNull
import org.samesame.notes.core.data.pdf.PdfCoordinates
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.document.PdfMarkupKind
import org.samesame.notes.core.model.document.QuadPu
import org.samesame.notes.core.model.pdf.PdfLinkDestination
import org.samesame.notes.feature.composer.canvas.DocumentLayout
import org.samesame.notes.feature.composer.canvas.Viewport

private const val HIGHLIGHT_COLOR = 0x66FFEB3BL
private const val LINE_COLOR = 0xFFE53935L

/**
 * Touch handling and selection UI for PDF pages: long press on a word selects it (handles, magnifier, Copy and the
 * markup buttons come from [PdfSelectionOverlay]), a tap on a link follows it, a tap elsewhere drops the selection.
 * Presses are only observed, never consumed (until a long press lands on a word), so panning and zooming stay with
 * the canvas.
 */
@Composable
fun rememberPdfInteraction(
    host: PdfEngineHost,
    pages: List<PageSpec>,
    layout: DocumentLayout,
    viewport: Viewport,
    enabled: Boolean,
    onExternalLink: (String) -> Unit,
    /** Adds a markup to the page at the given note index. */
    onMarkup: (pageIndex: Int, kind: PdfMarkupKind, color: Long, quads: List<QuadPu>, text: String) -> Unit,
    /** Removes markups of the page at the given note index (one undo step for the whole set). */
    onRemoveMarkups: (pageIndex: Int, markupIds: Set<String>) -> Unit,
): PdfInteraction {
    val selection = host.selection
    val pagesNow by rememberUpdatedState(pages)
    val layoutNow by rememberUpdatedState(layout)
    val enabledNow by rememberUpdatedState(enabled)
    // The markup a tap picked: (page index, markup id); it shows its own menu until a tap elsewhere.
    var pickedMarkup by remember { mutableStateOf<Pair<Int, String>?>(null) }
    // The selection bar and markup menu: a press on them belongs to their buttons, not to the page below (PDF-46).
    val chrome = remember { PdfChromeBounds() }

    LaunchedEffect(enabled) { if (!enabled) { selection.clear(); pickedMarkup = null } }
    // Start extracting the text of the pages in view, so a long press finds its words ready.
    LaunchedEffect(host) {
        snapshotFlow { layoutNow.visiblePages(viewport.visibleDoc) }.collect { range ->
            for (i in range) pagesNow.getOrNull(i)?.pdf?.let { host.rawText(it) }
        }
    }

    fun pageAt(view: Offset): Int {
        val doc = viewport.viewToDoc(view)
        return layoutNow.pageRects.indexOfFirst { it.contains(doc) }
    }

    fun fitOf(i: Int): Pair<Float, PdfCoordinates.PageTransform>? {
        val spec = pagesNow.getOrNull(i) ?: return null
        if (i !in 0 until layoutNow.pageCount) return null
        // Fit to the unrotated content (a virtually rotated page keeps its PDF coordinates, 0.5.0 phase 4.3).
        return host.pageFit(spec, layoutNow.contentSize(i).height)
    }

    fun toPt(view: Offset, i: Int): Offset? {
        val (width, transform) = fitOf(i) ?: return null
        val page = layoutNow.docToPage(i, viewport.viewToDoc(view))
        val (x, y) = PdfCoordinates.viewToPt(page.x, page.y, 0f, 0f, 1f, 0f, 0f, width, transform)
        return Offset(x, y)
    }

    fun followInternal(media: String, targetPdfPage: Int, yPt: Float?, from: Int) {
        val target = pagesNow.indexOfFirst { it.pdf?.media == media && it.pdf?.pageIndex == targetPdfPage }
        if (target < 0) return
        val o = layoutNow.pageOrigin(target)
        val fit = fitOf(target)?.second ?: return
        val yPu = if (yPt != null) yPt * fit.scale + fit.dy else 0f
        val margin = 24f
        val topY = if (layoutNow.rotationOf(target) == 0) o.y + yPu else o.y // a rotated page: its top
        val dest = if (layoutNow.horizontal) Offset(o.x, viewport.scroll.y) else Offset(viewport.scroll.x, topY - margin)
        viewport.scrollTo(dest)
        selection.clear()
    }

    val pressModifier = chrome.host.pdfPresses(
            onTap = { p ->
                if (!enabledNow || chrome.contains(p)) return@pdfPresses
                val i = pageAt(p)
                val pdf = pagesNow.getOrNull(i)?.pdf
                val text = if (pdf != null) host.pageText(pdf, i) else null
                val pt = if (i >= 0) toPt(p, i) else null
                val link = if (text != null && pt != null) selection.hitTestLink(text, pt.x, pt.y) else null
                if (link != null && pdf != null) {
                    when (val d = link.destination) {
                        is PdfLinkDestination.External -> onExternalLink(d.uri)
                        is PdfLinkDestination.Internal -> followInternal(pdf.media, d.targetPageIndex, d.targetYPt, i)
                    }
                } else {
                    val spec = pagesNow.getOrNull(i)
                    val page = if (spec != null && spec.textMarkup.isNotEmpty() && i >= 0) {
                        layoutNow.docToPage(i, viewport.viewToDoc(p))
                    } else null
                    val hit = if (spec != null && page != null) PdfMarkupHits.at(spec.textMarkup, page.x, page.y).firstOrNull() else null
                    if (hit != null) {
                        selection.clear()
                        pickedMarkup = i to hit.id
                    } else {
                        pickedMarkup = null
                        if (selection.hasSelection) selection.clear()
                    }
                }
            },
            onLongPress = { p ->
                if (!enabledNow || chrome.contains(p)) return@pdfPresses false
                val i = pageAt(p)
                val pdf = pagesNow.getOrNull(i)?.pdf ?: return@pdfPresses false
                val text = host.pageText(pdf, i) ?: return@pdfPresses false
                val pt = toPt(p, i) ?: return@pdfPresses false
                val word = selection.hitTestWord(text, pt.x, pt.y) ?: return@pdfPresses false
                pickedMarkup = null
                selection.selectWord(i, word)
                true
            },
        
    )

    /** The page index and quads (unrotated page units) of the current text selection, null when nothing is selected. */
    fun selectionQuads(): Pair<Int, List<QuadPu>>? {
        val i = selection.selectedPage ?: return null
        val text = pagesNow.getOrNull(i)?.pdf?.let { host.pageText(it, i) } ?: return null
        val (w, transform) = fitOf(i) ?: return null
        return i to PdfMarkupQuads.fromSelection(selection.selectionRectsPt(text), w, transform)
    }

    return PdfInteraction(pressModifier) {
        if (enabled) {
            val picked = pickedMarkup
            val pickedMarkupSpec = picked?.let { (i, id) -> pagesNow.getOrNull(i)?.textMarkup?.firstOrNull { it.id == id } }
            if (picked != null && pickedMarkupSpec != null) {
                PdfMarkupMenu(
                    markup = pickedMarkupSpec,
                    pageIndex = picked.first,
                    layout = layout,
                    viewport = viewport,
                    menuModifier = chrome.part("markupMenu"),
                    onDelete = {
                        onRemoveMarkups(picked.first, setOf(picked.second))
                        pickedMarkup = null
                    },
                )
            }
            val covered = selectionQuads()?.let { (i, quads) ->
                i to PdfMarkupHits.overlapping(pagesNow.getOrNull(i)?.textMarkup.orEmpty(), quads)
            }
            PdfSelectionOverlay(
                selectionState = selection,
                pageTextProvider = { i -> pagesNow.getOrNull(i)?.pdf?.let { host.pageText(it, i) } },
                pageFitProvider = { i -> fitOf(i) },
                layout = layout,
                viewport = viewport,
                barModifier = chrome.part("selectionBar"),
                onRemoveMarkup = covered?.takeIf { it.second.isNotEmpty() }?.let { (i, hits) ->
                    {
                        // Select it -> Delete: every markup the selection covers goes in one undo step.
                        onRemoveMarkups(i, hits.mapTo(HashSet()) { it.id })
                        selection.clear()
                    }
                },
                onMarkup = { kind ->
                    val i = selection.selectedPage
                    val text = i?.let { idx -> pagesNow.getOrNull(idx)?.pdf?.let { host.pageText(it, idx) } }
                    val quads = selectionQuads()?.second
                    if (i != null && text != null && quads != null) {
                        val color = if (kind == PdfMarkupKind.Highlight) HIGHLIGHT_COLOR else LINE_COLOR
                        onMarkup(i, kind, color, quads, selection.selectedText(text).orEmpty())
                    }
                    selection.clear()
                },
            )
        }
    }
}

/** [pressModifier] goes on the canvas modifier (observes presses); [Overlay] draws selection handles and the action bar. */
class PdfInteraction internal constructor(val pressModifier: Modifier, private val overlay: @Composable () -> Unit) {
    @Composable
    fun Overlay() = overlay()
}

/** Observes taps and long presses without consuming the press, except a long press that [onLongPress] accepted. */
private fun Modifier.pdfPresses(onTap: (Offset) -> Unit, onLongPress: (Offset) -> Boolean): Modifier =
    pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (down.isConsumed) return@awaitEachGesture
            val slop = viewConfiguration.touchSlop
            // true = tap, false = cancelled (moved, second finger), null = long press timeout.
            val result = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (true) {
                    val ev = awaitPointerEvent(PointerEventPass.Initial)
                    if (ev.changes.size > 1) return@withTimeoutOrNull false
                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull false
                    if ((ch.position - down.position).getDistance() > slop) return@withTimeoutOrNull false
                    if (!ch.pressed) return@withTimeoutOrNull true
                }
                @Suppress("UNREACHABLE_CODE")
                false
            }
            when (result) {
                true -> onTap(down.position)
                null -> if (onLongPress(down.position)) {
                    // Swallow the rest of this press so the canvas does not also treat it as a pan or a long press.
                    while (true) {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        ev.changes.forEach { it.consume() }
                        if (ev.changes.none { it.pressed }) break
                    }
                }
                false -> Unit
            }
        }
    }
