package org.samesame.notes.desktop.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import org.samesame.notes.core.designsystem.theme.ChromeDensity
import org.samesame.notes.core.designsystem.theme.LocalChromeDensity
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isAltPressed
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.desktop.strings.LocalStrings
import org.samesame.notes.feature.composer.search.SearchHit
import org.samesame.notes.desktop.editor.api.InkSample
import org.samesame.notes.desktop.editor.api.InkSource
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.ink.page.InkElement
import org.samesame.notes.core.ink.page.ObjectElement
import org.samesame.notes.core.ink.page.PageContent
import org.samesame.notes.core.ink.page.floating
import org.samesame.notes.core.model.Limits
import org.samesame.notes.core.model.document.FloatingObject
import org.samesame.notes.core.model.document.ImageObject
import org.samesame.notes.core.model.document.PaintingObject
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.core.model.document.TextBoxBorder
import org.samesame.notes.core.model.document.TextBoxObject
import org.samesame.notes.core.model.document.TemplateRef
import org.samesame.notes.core.model.document.VoiceObject
import org.samesame.notes.core.render.skia.SkiaStrokeRenderer
import org.samesame.notes.core.render.skia.drawInk
import org.samesame.notes.desktop.strings.Res
import org.samesame.notes.desktop.strings.stringResource
import org.samesame.notes.feature.composer.ToolOverlayLayer
import org.samesame.notes.feature.composer.canvas.DocumentLayout
import org.samesame.notes.feature.composer.canvas.EditorScrollBar
import org.samesame.notes.feature.composer.canvas.LayerRetention
import org.samesame.notes.feature.composer.canvas.PageIndicator
import org.samesame.notes.feature.composer.canvas.PageLayerCache
import org.samesame.notes.feature.composer.canvas.TemplatePainter
import org.samesame.notes.feature.composer.canvas.Viewport
import org.samesame.notes.feature.composer.canvas.drawObjectChrome
import org.samesame.notes.feature.composer.canvas.replay
import org.samesame.notes.feature.composer.input.DocPoint
import org.samesame.notes.feature.composer.input.GestureKind
import org.samesame.notes.feature.composer.input.InputFrame
import org.samesame.notes.feature.composer.input.InputMode
import org.samesame.notes.feature.composer.input.InputRouter
import org.samesame.notes.feature.composer.input.InputSettings
import org.samesame.notes.feature.composer.input.InputTool
import org.samesame.notes.feature.composer.input.PointerKind
import org.samesame.notes.feature.composer.input.PointerState
import org.samesame.notes.feature.composer.input.ToolEvent
import org.samesame.notes.feature.composer.panels.ComposerColors
import org.samesame.notes.feature.composer.session.EditorSession
import org.samesame.notes.feature.composer.toolbar.EditorMode
import org.samesame.notes.feature.composer.toolbar.PenModeTool
import org.samesame.notes.feature.composer.toolbar.ToolbarIntent
import java.awt.Cursor
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** Test tag of the editor canvas (the scrolling pages). */
const val CANVAS_TEST_TAG = "editor-canvas"

/**
 * Scrollable, zoomable desktop composer canvas: cached [PageLayerCache] (`GraphicsLayer`) + `drawInk(SkiaStrokeRenderer)`,
 * procedural [TemplatePainter], floating objects (`ImageObject`, `PaintingObject`, `TextBoxObject`, `VoiceObject` placeholder),
 * read-only body text layer, [ToolOverlayLayer], [EditorScrollBar], [PageIndicator], and `Add page` pill.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun DesktopEditorCanvas(
    c: DesktopEditorController,
    session: EditorSession,
    onRequestFocus: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = SameSameTheme.colors
    val strings = LocalStrings.current
    val density = LocalDensity.current
    val gfx = LocalGraphicsContext.current
    val cache = remember(gfx, session) { PageLayerCache(gfx) }
    DisposableEffect(cache) { onDispose { cache.release() } }

    val skiaRenderer = remember(c.env.strokeRenderer) { c.env.strokeRenderer as? SkiaStrokeRenderer }
    val textMeasurer = rememberTextMeasurer()
    val docUi = c.documentState ?: return
    val layout = c.layout
    val viewport = c.viewport
    val tb = c.toolbarState
    val tools = c.toolsState
    val sel by session.selectionState.collectAsState()
    val paper = notePaperAppearance(docUi.style, colors.isDark, colors)
    val bodyTextColor = if (paper.darkInk) Color(0xFFECECEE) else Color(0xFF1F1F23)
    // D4: the editable body replaces the read-only drawing when the environment has one (swappable, desktop-app.md 3a).
    val bodySurface = c.env.bodyTextSurface?.takeIf { c.bodyEditable }

    // Entering Text mode (a new note, the handwriting toggle, leaving view mode) puts the keyboard in the body, so
    // typing works at once as on the tablet; Pen mode drops a request the body never ran.
    LaunchedEffect(tb.mode, bodySurface != null) {
        when {
            bodySurface == null -> Unit
            tb.mode == EditorMode.Text -> if (c.bodyFocusRequest == null && !c.bodyTextFocused) c.requestBodyFocus()
            tb.mode == EditorMode.Pen -> c.cancelBodyFocusRequest()
            else -> Unit
        }
    }

    // Preload media thumbnails referenced by visible pages.
    val pages = docUi.pages
    val contentRev = c.contentRevision
    LaunchedEffect(pages, contentRev) {
        pages.forEach { spec ->
            session.content(spec.id)?.elements?.forEach { e ->
                if (e is ObjectElement) {
                    val media = e.floating()?.obj?.let { o ->
                        when (o) {
                            is ImageObject -> o.media
                            is PaintingObject -> o.media
                            else -> null
                        }
                    }
                    if (!media.isNullOrEmpty()) c.requestMediaImage(media)
                }
            }
        }
    }

    val inputRouter = remember(session, layout, viewport) {
        InputRouter(
            settings = {
                val curTb = c.toolbarState
                val mode = when (curTb.mode) {
                    EditorMode.Text -> InputMode.Text
                    EditorMode.Pen -> InputMode.Pen
                    EditorMode.Reading -> InputMode.Reading
                }
                val tool = when (curTb.tool) {
                    PenModeTool.Pen -> InputTool.Pen
                    PenModeTool.Highlighter -> InputTool.Highlighter
                    PenModeTool.Eraser -> InputTool.Eraser
                    PenModeTool.Selection -> InputTool.Selection
                }
                InputSettings(
                    mode = mode,
                    tool = tool,
                    fingerDrawing = c.env.mouseDrawsInPenMode(),
                    zoomLock = c.zoomLocked,
                )
            },
            pageHit = { viewPos ->
                layout.pageAt(viewport.viewToDoc(viewPos)) != null
            },
            startsObjectGesture = { viewPos ->
                val curSel = c.selectionState
                if (curSel.isEmpty) false
                else {
                    val docPt = viewport.viewToDoc(viewPos)
                    val pid = curSel.pageId
                    val idx = pages.indexOfFirst { it.id == pid }
                    val origin = if (idx >= 0) layout.pageRects[idx].topLeft else Offset.Zero
                    val b = curSel.bounds
                    b != null && Rect(b.left + origin.x, b.top + origin.y, b.right + origin.x, b.bottom + origin.y)
                        .inflate(24f / viewport.scale.coerceAtLeast(0.1f))
                        .contains(docPt)
                }
            },
        )
    }

    val canvasCursor = when {
        c.spaceHeld -> PointerIcon(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR))
        c.eyedropperActive -> PointerIcon(Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR))
        tb.mode == EditorMode.Pen && tb.tool == PenModeTool.Selection -> PointerIcon(Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR))
        tb.mode == EditorMode.Text -> PointerIcon(Cursor.getPredefinedCursor(Cursor.TEXT_CURSOR))
        else -> PointerIcon.Default
    }

    Box(
        modifier
            .fillMaxSize()
            .testTag(CANVAS_TEST_TAG)
            .background(if (colors.isDark) Color(0xFF141416) else Color(0xFFEBEBEE))
            .clipToBounds()
            .pointerHoverIcon(canvasCursor)
            .onSizeChanged { newSize ->
                viewport.updateSize(newSize)
                c.updateCurrentPageIndex()
            }
            .desktopCanvasPointerInput(c, session, layout, viewport, inputRouter, onRequestFocus),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val vis = viewport.visibleDoc
            val firstIdx = pages.indices.firstOrNull { layout.pageRects[it].overlaps(vis) } ?: 0
            val lastIdx = pages.indices.lastOrNull { layout.pageRects[it].overlaps(vis) } ?: -1
            if (lastIdx >= firstIdx) {
                val keepRange = LayerRetention.window(firstIdx..lastIdx, pages.size, margin = 1)
                val keepIds = HashSet<String>(keepRange.count())
                for (i in keepRange) keepIds += pages[i].id
                cache.retainOnly { it in keepIds }
            }

            // Force recomposition on stroke/page revisions and image arrivals.
            @Suppress("UNUSED_VARIABLE") val rev = contentRev
            val mediaCount = c.mediaImages.size
            @Suppress("UNUSED_VARIABLE") val mc = mediaCount

            for (idx in pages.indices) {
                val pageRect = layout.pageRects[idx]
                if (!pageRect.overlaps(vis)) continue
                val spec = pages[idx]
                val content = session.content(spec.id)
                val viewTopLeft = viewport.docToView(pageRect.topLeft)
                val wPx = ceil(pageRect.width * viewport.scale).toInt().coerceAtLeast(1)
                val hPx = ceil(pageRect.height * viewport.scale).toInt().coerceAtLeast(1)

                // Drop subtle page shadow in Pages mode
                if (!layout.isInfinite) {
                    drawRect(
                        color = Color.Black.copy(alpha = if (colors.isDark) 0.35f else 0.10f),
                        topLeft = Offset(viewTopLeft.x + 2f, viewTopLeft.y + 4f),
                        size = Size(wPx.toFloat(), hPx.toFloat()),
                    )
                }

                translate(viewTopLeft.x, viewTopLeft.y) {
                    clipRect(0f, 0f, wPx.toFloat(), hPx.toFloat()) {
                        // 1. Background + Template layer (cached at integer pu size)
                        val puW = ceil(pageRect.width).toInt().coerceAtLeast(1)
                        val puH = ceil(pageRect.height).toInt().coerceAtLeast(1)
                        val bgSlot = cache.slot(spec.id, 0)
                        val bgKey = cache.key.set(
                            a = spec.template,
                            b = spec.pdf,
                            l1 = paper.background.value.toLong(),
                            l2 = if (paper.darkInk) 1L else 0L,
                            width = puW,
                            height = puH,
                        )
                        val bgLayer = cache.layer(bgSlot, bgKey, density) {
                            drawRect(paper.background, Offset.Zero, Size(pageRect.width, pageRect.height))
                            val tpl = spec.template
                            if (tpl is TemplateRef.Builtin) {
                                TemplatePainter.draw(this, tpl.template, Size(pageRect.width, pageRect.height), paper.lineColor, phaseY = pageRect.top)
                            }
                            if (spec.pdf != null) {
                                drawRect(Color.Gray.copy(alpha = 0.08f), Offset(24f, 24f), Size(pageRect.width - 48f, pageRect.height - 48f))
                            }
                        }
                        withTransform({ scale(viewport.scale, viewport.scale, pivot = Offset.Zero) }) {
                            replay(bgLayer)

                            // PDF badge if present
                            if (spec.pdf != null && !c.env.pdfPageSource.isAvailable) {
                                val badge = strings.string(Res.string.desktop_editor_pdf_page) + " #${spec.pdf!!.pageIndex + 1}"
                                drawText(
                                    textMeasurer = textMeasurer,
                                    text = badge,
                                    topLeft = Offset(42f, 42f),
                                    style = TextStyle(color = paper.lineColor.copy(alpha = 0.85f), fontSize = 22.sp),
                                )
                            }

                            // 2. Body text for this page: read-only fallback (the editable surface draws over the canvas)
                            if (bodySurface == null) {
                                drawReadOnlyPageBody(
                                    specIndex = idx,
                                    pageRect = pageRect,
                                    // A Markdown note keeps its text in the note's Markdown (its body is empty): show that.
                                    bodyText = session.holder.current.let { d -> if (c.markdownNote) d.markdown?.content ?: d.body.text else d.body.text },
                                    searchMatches = c.searchNavigator.matches,
                                    activeHit = (c.searchNavigator.currentHit() as? SearchHit.Body)?.range,
                                    textColor = bodyTextColor,
                                    textMeasurer = textMeasurer,
                                )
                            }

                            // 3. Floating objects on page
                            if (content != null) {
                                for (element in content.elements) {
                                    if (element !is ObjectElement) continue
                                    val fo = cache.floating(spec.id, element) ?: continue
                                    val isSelected = sel.pageId == spec.id && element.id in sel.ids
                                    drawFloatingObject(
                                        fo = fo,
                                        mediaImage = (fo.obj as? ImageObject)?.media?.let { c.mediaImages[it] }
                                            ?: (fo.obj as? PaintingObject)?.media?.let { c.mediaImages[it] },
                                        textMeasurer = textMeasurer,
                                        textColor = if (paper.darkInk) Color(0xFFECECEE) else Color(0xFF1F1F23),
                                        surfaceColor = paper.background,
                                        placeholderVoiceLabel = strings.string(Res.string.desktop_editor_object_placeholder, strings.string(Res.string.desktop_editor_voice_object)),
                                        liveTransform = if (isSelected) sel.liveTransform else null,
                                    )
                                }
                            }

                            // 4. Ink strokes cached via SkiaStrokeRenderer (`drawInk`) in GraphicsLayer
                            if (content != null && skiaRenderer != null) {
                                val strokes = content.elements.mapNotNull { e -> (e as? InkElement)?.stroke }
                                val inkSlot = cache.slot(spec.id, 3)
                                val inkKey = cache.key.set(
                                    a = content,
                                    l1 = if (paper.darkInk) 1L else 0L,
                                    width = puW,
                                    height = puH,
                                )
                                val inkLayer = cache.layer(inkSlot, inkKey, density) {
                                    drawInk(skiaRenderer, strokes, darkInk = paper.darkInk)
                                }
                                replay(inkLayer)
                            }
                            // 5. Wet ink of the open stroke (InkCapture seam, D3b), drawn uncached over the page
                            val capture = c.env.inkCapture
                            if (skiaRenderer != null && capture.wetPageId == spec.id) {
                                capture.wetStroke?.let { drawInk(skiaRenderer, listOf(it), darkInk = paper.darkInk) }
                            }
                        }
                    }
                }
            }

            // Hover tool cursor preview (desktop-ux.md 3.6) in Pen mode
            val hover = c.hoverPointView
            if (hover != null && tb.mode == EditorMode.Pen && !c.spaceHeld) {
                drawPenHoverCursor(hover, tb.tool, tools, viewport.scale)
            }
        }

        // Editable body (D4) over the first page's text area. Pen mode and view mode draw it only (the canvas keeps the pointer).
        if (bodySurface != null && pages.isNotEmpty()) {
            val content0 = layout.contentRect(0)
            val tl = viewport.docToView(Offset(content0.left, content0.top))
            bodySurface.Content(
                session = session,
                params = BodySurfaceParams(
                    scale = viewport.scale,
                    columnWidthPu = content0.right - content0.left,
                    minHeightPu = content0.bottom - content0.top,
                    darkInk = paper.darkInk,
                    textColor = bodyTextColor,
                    interactive = tb.mode == EditorMode.Text || (tb.mode == EditorMode.Reading && !tb.viewMode),
                    readOnly = tb.mode == EditorMode.Reading,
                    searchMatches = c.searchNavigator.matches,
                    searchCurrent = (c.searchNavigator.currentHit() as? SearchHit.Body)?.range,
                    onFocusChanged = c::onBodyFocusChanged,
                    focusRequest = c.bodyFocusRequest,
                    onFocusRequestDone = c::onBodyFocusRequestDone,
                ),
                modifier = Modifier
                    .offset { IntOffset(tl.x.roundToInt(), tl.y.roundToInt()) }
                    .wrapContentSize(Alignment.TopStart, unbounded = true),
            )
        }

        // Shared ToolOverlayLayer (lasso path, rect selection, eraser circle, selection bounding box)
        val handlers = c.toolHandlers
        if (handlers != null) {
            ToolOverlayLayer(
                handlers = handlers,
                selectionState = session.selectionState.collectAsState(),
                pageIds = pages.map { it.id },
                layout = layout,
                viewport = viewport,
                dark = colors.isDark,
            )
        }

        // Selected single object transform chrome (8 hollow resize handles + rotate knob)
        val curSel = sel
        if (!curSel.isEmpty && curSel.frame != null) {
            Canvas(Modifier.fillMaxSize()) {
                val pid = curSel.pageId ?: return@Canvas
                val idx = pages.indexOfFirst { it.id == pid }.takeIf { it >= 0 } ?: return@Canvas
                val origin = layout.pageRects[idx].topLeft
                val f = curSel.frame!!
                val viewCenter = viewport.docToView(Offset(origin.x + f.cx, origin.y + f.cy))
                val viewFrame = f.copy(
                    cx = viewCenter.x,
                    cy = viewCenter.y,
                    w = f.w * viewport.scale,
                    h = f.h * viewport.scale,
                )
                drawObjectChrome(viewFrame, rotatable = curSel.rotatable, dark = colors.isDark, showHandles = true)
            }
        }

        // Floating SelectionPill when selection is non-empty (Cut / Copy / Paste / Delete / More)
        if (!curSel.isEmpty && curSel.bounds != null) {
            val pid = curSel.pageId
            val idx = pages.indexOfFirst { it.id == pid }
            if (idx >= 0) {
                val origin = layout.pageRects[idx].topLeft
                val b = curSel.bounds!!
                val pillDoc = Offset((b.left + b.right) / 2f + origin.x, b.top + origin.y)
                val pillView = viewport.docToView(pillDoc)
                val pillX = (pillView.x.roundToInt() - 150).coerceIn(12, (viewport.size.width - 320).coerceAtLeast(12))
                val pillY = (pillView.y.roundToInt() - 52).coerceIn(12, (viewport.size.height - 56).coerceAtLeast(12))
                SelectionFloatingPill(
                    canPaste = c.chromeState.canPaste,
                    onCut = { session.cutSelection() },
                    onCopy = { session.copySelection() },
                    onPaste = {
                        pid?.let { session.paste(it, true, Offset(b.center.x + 24f, b.center.y + 24f)) }
                    },
                    onDelete = { session.deleteSelection() },
                    onMore = {
                        c.openContextMenuAt(Offset(pillX.toFloat(), (pillY + 44).toFloat()), pillDoc)
                    },
                    modifier = Modifier.padding(start = with(density) { pillX.toDp() }, top = with(density) { pillY.toDp() }),
                )
            }
        }

        // Add page button at bottom-end (Pages mode) + Page indicator ("1/3") + FastScrollBar
        if (!layout.isInfinite && !tb.viewMode && tb.mode != EditorMode.Reading) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = colors.elevated,
                shadowElevation = 4.dp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 14.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .clickable { c.addPage(c.currentPageIndex) },
            ) {
                Row(
                    Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(AppIcons.Add, null, Modifier.size(16.dp), tint = colors.textPrimary)
                    Text(stringResource(Res.string.feature_composer_add_page), color = colors.textPrimary, fontSize = 13.sp)
                }
            }
        }

        if (pages.isNotEmpty() && !layout.isInfinite) {
            PageIndicator(
                current = c.currentPageIndex + 1,
                total = pages.size,
                dark = colors.isDark,
                // Tablet (Android NoteCanvas): text centre ~12 dp above the toolbar, right edge 21 dp in.
                modifier = Modifier.align(Alignment.BottomEnd).then(
                    if (LocalChromeDensity.current != ChromeDensity.Compact) Modifier.padding(end = 21.dp, bottom = 4.dp)
                    else Modifier.padding(end = 18.dp, bottom = 14.dp),
                ),
            )
        }

        EditorScrollBar(
            scrollFraction = c::scrollFraction,
            horizontal = layout.horizontal,
            onScrub = c::scrubToFraction,
            pageLabel = if (layout.isInfinite || pages.isEmpty()) null else {
                { "${c.currentPageIndex + 1}/${pages.size}" }
            },
            modifier = if (layout.horizontal) Modifier.align(Alignment.BottomCenter) else Modifier.align(Alignment.CenterEnd),
        )
    }
}

private fun DrawScope.drawReadOnlyPageBody(
    specIndex: Int,
    pageRect: Rect,
    bodyText: String,
    searchMatches: List<IntRange>,
    activeHit: IntRange?,
    textColor: Color,
    textMeasurer: TextMeasurer,
) {
    if (bodyText.isEmpty() || specIndex > 0) return
    val marginX = 56f
    val marginY = 56f
    val maxW = (pageRect.width - marginX * 2).toInt().coerceAtLeast(100)
    val maxH = (pageRect.height - marginY * 2).toInt().coerceAtLeast(100)
    val result = textMeasurer.measure(
        text = bodyText,
        style = TextStyle(color = textColor, fontSize = 30.sp, lineHeight = 42.sp),
        constraints = Constraints(maxWidth = maxW, maxHeight = maxH),
    )
    // Highlight search hits behind text
    for (m in searchMatches) {
        val s = m.first.coerceIn(0, bodyText.length)
        val e = m.last.plus(1).coerceIn(s, bodyText.length)
        if (s < e) {
            val isActive = m == activeHit
            val highlightColor = if (isActive) Color(0x99FF9800) else Color(0x55FFEB3B)
            for (i in s until e) {
                runCatching {
                    val box = result.getBoundingBox(i)
                    drawRect(highlightColor, Offset(marginX + box.left, marginY + box.top), box.size)
                }
            }
        }
    }
    drawText(result, topLeft = Offset(marginX, marginY))
}

private fun DrawScope.drawFloatingObject(
    fo: FloatingObject,
    mediaImage: androidx.compose.ui.graphics.ImageBitmap?,
    textMeasurer: TextMeasurer,
    textColor: Color,
    surfaceColor: Color,
    placeholderVoiceLabel: String,
    liveTransform: androidx.ink.geometry.AffineTransform?,
) {
    val rect = Rect(fo.rect.left, fo.rect.top, fo.rect.right, fo.rect.bottom)
    val cx = rect.center.x
    val cy = rect.center.y
    val drawBlock: DrawScope.() -> Unit = {
        when (val o = fo.obj) {
            is ImageObject, is PaintingObject -> {
                if (mediaImage != null) {
                    drawImage(
                        image = mediaImage,
                        dstOffset = IntOffset(rect.left.roundToInt(), rect.top.roundToInt()),
                        dstSize = IntSize(rect.width.roundToInt().coerceAtLeast(1), rect.height.roundToInt().coerceAtLeast(1)),
                    )
                } else {
                    drawRect(Color.Gray.copy(alpha = 0.16f), rect.topLeft, rect.size)
                    drawRect(Color.Gray.copy(alpha = 0.45f), rect.topLeft, rect.size, style = Stroke(2f))
                }
            }
            is TextBoxObject -> {
                if (o.border == TextBoxBorder.Solid) {
                    drawRect(surfaceColor.copy(alpha = 0.9f), rect.topLeft, rect.size)
                    drawRect(textColor.copy(alpha = 0.35f), rect.topLeft, rect.size, style = Stroke(2f))
                }
                val txt = o.text.text
                if (txt.isNotEmpty()) {
                    val res = textMeasurer.measure(
                        text = txt,
                        style = TextStyle(color = textColor, fontSize = 26.sp),
                        constraints = Constraints(
                            maxWidth = (rect.width - 24f).toInt().coerceAtLeast(24),
                            maxHeight = (rect.height - 16f).toInt().coerceAtLeast(24),
                        ),
                    )
                    drawText(res, topLeft = Offset(rect.left + 12f, rect.top + 8f))
                }
            }
            is VoiceObject -> {
                drawRect(Color(0x22F46A4E), rect.topLeft, rect.size)
                drawRect(Color(0xFFF46A4E), rect.topLeft, rect.size, style = Stroke(2f))
                val secs = (o.durationMs / 1000L).coerceAtLeast(0L)
                val dur = "%d:%02d".format(secs / 60L, secs % 60L)
                drawText(
                    textMeasurer = textMeasurer,
                    text = "$placeholderVoiceLabel ($dur)",
                    topLeft = Offset(rect.left + 20f, rect.top + 32f),
                    style = TextStyle(color = textColor, fontSize = 24.sp),
                )
            }
        }
    }
    if (fo.rotationDeg != 0f || liveTransform != null) {
        withTransform({
            if (liveTransform != null) {
                val m = Matrix(
                    floatArrayOf(
                        liveTransform.m00, liveTransform.m01, 0f, 0f,
                        liveTransform.m10, liveTransform.m11, 0f, 0f,
                        0f, 0f, 1f, 0f,
                        liveTransform.m20, liveTransform.m21, 0f, 1f,
                    ),
                )
                transform(m)
            }
            if (fo.rotationDeg != 0f) rotate(fo.rotationDeg, pivot = Offset(cx, cy))
        }) {
            drawBlock()
        }
    } else {
        drawBlock()
    }
}

private fun DrawScope.drawPenHoverCursor(
    center: Offset,
    tool: PenModeTool,
    tools: org.samesame.notes.feature.composer.session.ToolsState,
    scale: Float,
) {
    when (tool) {
        PenModeTool.Pen -> {
            val r = (tools.prefs.penLevel / 6f * scale).coerceIn(3f, 24f)
            drawCircle(Color(tools.prefs.penColor.toInt()), r, center, style = Stroke(1.5f))
        }
        PenModeTool.Highlighter -> {
            val w = (tools.prefs.highlighterLevel / 3f * scale).coerceIn(6f, 36f)
            val color = Color(tools.prefs.highlighterColor.toInt()).copy(alpha = 0.5f)
            drawRect(color, Offset(center.x - w * 0.25f, center.y - w * 0.5f), Size(w * 0.5f, w))
        }
        PenModeTool.Eraser -> {
            val r = (tools.eraserRadiusPu * scale).coerceIn(6f, 64f)
            drawCircle(Color.Gray.copy(alpha = 0.8f), r, center, style = Stroke(1.5f))
        }
        PenModeTool.Selection -> Unit
    }
}

@Composable
private fun SelectionFloatingPill(
    canPaste: Boolean,
    onCut: () -> Unit,
    onCopy: () -> Unit,
    onPaste: () -> Unit,
    onDelete: () -> Unit,
    onMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = SameSameTheme.colors
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = colors.elevated,
        shadowElevation = 6.dp,
    ) {
        Row(
            Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            PillButton(stringResource(Res.string.feature_composer_sel_cut), onCut)
            PillButton(stringResource(Res.string.feature_composer_sel_copy), onCopy)
            if (canPaste) PillButton(stringResource(Res.string.feature_composer_sel_paste), onPaste)
            PillButton(stringResource(Res.string.feature_composer_sel_delete), onDelete)
            PillButton(stringResource(Res.string.feature_composer_sel_more), onMore)
        }
    }
}

@Composable
private fun PillButton(label: String, onClick: () -> Unit) {
    val colors = SameSameTheme.colors
    Text(
        text = label,
        color = colors.textPrimary,
        fontSize = 12.sp,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

@OptIn(ExperimentalComposeUiApi::class)
private fun Modifier.desktopCanvasPointerInput(
    c: DesktopEditorController,
    session: EditorSession,
    layout: DocumentLayout,
    viewport: Viewport,
    router: InputRouter,
    onRequestFocus: () -> Unit,
): Modifier {
    val idCounter = object { var next = 1L }
    return this
        .pointerInput(c, session) {
            awaitPointerEventScope {
                var panDragging = false
                var panLastPos = Offset.Zero
                var toolActive = false
                var pointerId = 1L
                var inkOpen = false
                var inkPageOrigin = Offset.Zero
                while (true) {
                    val event = awaitPointerEvent()
                    val first = event.changes.firstOrNull() ?: continue
                    val pos = first.position
                    c.hoverPointView = pos

                    // Scroll wheel / Ctrl+wheel zoom / Shift+wheel h-scroll
                    if (event.type == PointerEventType.Scroll) {
                        val delta = first.scrollDelta
                        val kmod = event.keyboardModifiers
                        if (kmod.isCtrlPressed || kmod.isMetaPressed) {
                            val f = wheelZoomFactor(delta.y, fine = kmod.isShiftPressed)
                            c.zoomBy(f, pos)
                        } else {
                            c.scrollByPx(wheelScrollDeltaPx(delta.x, delta.y, shiftHeld = kmod.isShiftPressed))
                        }
                        event.changes.forEach { it.consume() }
                        continue
                    }

                    // Right click -> canvas context menu (never erases!)
                    if (event.type == PointerEventType.Press && (event.button == PointerButton.Secondary || event.buttons.isSecondaryPressed)) {
                        // On the body text the surface placed the caret first and keeps the keyboard focus.
                        if (!first.isConsumed) onRequestFocus()
                        c.openContextMenuAt(pos, viewport.viewToDoc(pos))
                        event.changes.forEach { it.consume() }
                        continue
                    }

                    // A press the body text surface (D4) took: only close menus and panels; the surface owns focus.
                    if (event.type == PointerEventType.Press && first.isConsumed) {
                        if (c.contextMenu != null) c.dismissContextMenu()
                        if (c.toolbarState.menu != null) c.dispatch(ToolbarIntent.CloseMenu)
                        if (c.toolbarState.panel != null) c.dispatch(ToolbarIntent.ClosePanel)
                        continue
                    }

                    // Press
                    if (event.type == PointerEventType.Press && first.pressed) {
                        onRequestFocus()
                        if (c.contextMenu != null) {
                            c.dismissContextMenu()
                        }
                        if (c.toolbarState.menu != null) {
                            c.dispatch(ToolbarIntent.CloseMenu)
                        }
                        if (c.toolbarState.panel != null) {
                            c.dispatch(ToolbarIntent.ClosePanel)
                        }
                        val isMiddle = event.button == PointerButton.Tertiary || event.buttons.isTertiaryPressed
                        if (isMiddle || c.spaceHeld) {
                            panDragging = true
                            panLastPos = pos
                            first.consume()
                            continue
                        }
                        if (c.eyedropperActive) {
                            c.eyedropperActive = false
                            first.consume()
                            continue
                        }
                        // View mode: a click starts editing with the caret where it landed (the tablet's tap on a note).
                        // Text mode: a click on a page outside the text puts the caret in the text nearest to it.
                        val primary = event.buttons.isPrimaryPressed || event.button == PointerButton.Primary
                        if (c.toolbarState.mode == EditorMode.Reading && c.toolbarState.viewMode) {
                            if (!primary || !c.editBodyAt(viewport.viewToDoc(pos))) c.dispatch(ToolbarIntent.ExitReading)
                            first.consume()
                            continue
                        }
                        if (primary && c.toolbarState.mode == EditorMode.Text && c.editBodyAt(viewport.viewToDoc(pos))) {
                            first.consume()
                            continue
                        }
                        if (c.toolbarState.mode == EditorMode.Pen) {
                            pointerId = idCounter.next++
                            val frame = InputFrame(
                                listOf(
                                    PointerState(
                                        id = pointerId,
                                        kind = PointerKind.Finger,
                                        pressed = true,
                                        position = pos,
                                    ),
                                ),
                            )
                            val d = router.route(frame)
                            toolActive = true
                            when (d.kind) {
                                GestureKind.Tool -> {
                                    val ev = d.tool
                                    val h = c.toolHandlers?.forTool(
                                        when (c.toolbarState.tool) {
                                            PenModeTool.Eraser -> InputTool.Eraser
                                            PenModeTool.Selection -> InputTool.Selection
                                            else -> InputTool.Pen
                                        },
                                    )
                                    if (ev is ToolEvent.Down) {
                                        h?.onDown(DocPoint(viewport.viewToDoc(ev.position), mousePressure(first.pressure)), ev.type)
                                    }
                                    first.consume()
                                }
                                GestureKind.Ink -> {
                                    val hitIdx = layout.pageAt(viewport.viewToDoc(pos))
                                    val spec = hitIdx?.let { c.documentState?.pages?.getOrNull(it) }
                                    if (c.env.inkCapture.isAvailable && spec != null) {
                                        val pt = viewport.viewToDoc(pos) - layout.pageRects[hitIdx].topLeft
                                        inkPageOrigin = layout.pageRects[hitIdx].topLeft
                                        inkOpen = c.env.inkCapture.beginStroke(
                                            session, spec.id,
                                            InkSample(pt.x, pt.y, first.uptimeMillis, first.pressure.takeIf { it > 0f && it < 1f }, source = InkSource.Mouse),
                                        )
                                    } else {
                                        c.showStatus(c.env.strings.string(Res.string.desktop_editor_ink_not_ready))
                                    }
                                    first.consume()
                                }
                                GestureKind.Pan -> {
                                    panDragging = true
                                    panLastPos = pos
                                    first.consume()
                                }
                                else -> Unit
                            }
                        }
                    } else if (event.type == PointerEventType.Move) {
                        if (panDragging) {
                            val d = pos - panLastPos
                            panLastPos = pos
                            c.scrollByPx(d)
                            first.consume()
                        } else if (toolActive) {
                            val frame = InputFrame(listOf(PointerState(pointerId, PointerKind.Finger, pressed = first.pressed, position = pos)))
                            val d = router.route(frame)
                            if (d.kind == GestureKind.Tool) {
                                val h = c.toolHandlers?.forTool(
                                    when (c.toolbarState.tool) {
                                        PenModeTool.Eraser -> InputTool.Eraser
                                        PenModeTool.Selection -> InputTool.Selection
                                        else -> InputTool.Pen
                                    },
                                )
                                (d.tool as? ToolEvent.Move)?.let { mv ->
                                    h?.onMove(listOf(DocPoint(viewport.viewToDoc(mv.position), mousePressure(first.pressure))))
                                }
                                first.consume()
                            } else if (d.kind == GestureKind.Pan && d.pan != Offset.Zero) {
                                c.scrollByPx(d.pan)
                                first.consume()
                            } else if (d.kind == GestureKind.Ink && inkOpen) {
                                val samples = (first.historical.map { it.position to it.uptimeMillis } + (pos to first.uptimeMillis)).map { (p, t) ->
                                    val pt = viewport.viewToDoc(p) - inkPageOrigin
                                    InkSample(pt.x, pt.y, t, first.pressure.takeIf { it > 0f && it < 1f }, source = InkSource.Mouse)
                                }
                                c.env.inkCapture.moveStroke(samples)
                                first.consume()
                            } else if (inkOpen && d.cancelInk) {
                                c.env.inkCapture.cancelStroke()
                                inkOpen = false
                            }
                        }
                    } else if (event.type == PointerEventType.Release) {
                        if (panDragging) {
                            panDragging = false
                        }
                        if (toolActive) {
                            val frame = InputFrame(emptyList())
                            router.route(frame)
                            val h = c.toolHandlers?.forTool(
                                when (c.toolbarState.tool) {
                                    PenModeTool.Eraser -> InputTool.Eraser
                                    PenModeTool.Selection -> InputTool.Selection
                                    else -> InputTool.Pen
                                },
                            )
                            h?.onUp()
                            if (inkOpen) c.env.inkCapture.finishStroke()
                            inkOpen = false
                            toolActive = false
                        }
                    } else if (event.type == PointerEventType.Exit) {
                        c.hoverPointView = null
                    }
                }
            }
        }
}

/** A mouse reports pressure 1 while pressed; tools get the same default Android uses for finger/mouse input. */
private fun mousePressure(p: Float): Float = if (p <= 0f || p >= 1f) 1f else p
