package org.samesame.notes.desktop.files

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.samesame.notes.core.commands.CommandContext
import org.samesame.notes.core.commands.CommandIds
import org.samesame.notes.core.commands.CommandRegistry
import org.samesame.notes.core.commands.CommandState
import org.samesame.notes.core.commands.HostOs
import org.samesame.notes.core.commands.commandHandler
import org.samesame.notes.core.designsystem.component.AppPillButton
import org.samesame.notes.core.designsystem.component.ChromeIconButton
import org.samesame.notes.core.designsystem.component.DesktopAppDialog
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.theme.LocalChromeTokens
import org.samesame.notes.core.designsystem.theme.SameSameColors
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.model.MarkdownEditMode
import org.samesame.notes.core.model.textdoc.TextDocument
import org.samesame.notes.core.model.textdoc.TextDocumentCodec
import org.samesame.notes.core.richtext.markdown.LiveMarkdownDocument
import org.samesame.notes.core.richtext.markdown.LiveMarkdownStyle
import org.samesame.notes.core.richtext.markdown.LiveMarkdownView
import org.samesame.notes.core.richtext.markdown.MarkdownParser
import org.samesame.notes.core.richtext.markdown.styled
import org.samesame.notes.desktop.strings.LocalStrings
import org.samesame.notes.desktop.strings.Res
import org.samesame.notes.feature.textdoc.FindReplace
import org.samesame.notes.feature.textdoc.MarkdownDetection
import org.samesame.notes.feature.textdoc.MarkdownViewMode
import org.samesame.notes.feature.textdoc.ReadOnlyNotice
import org.samesame.notes.feature.textdoc.TextDocUiState
import org.samesame.notes.feature.textdoc.UndoRedoState
import org.samesame.notes.platform.api.DesktopFiles
import org.samesame.notes.platform.api.FileRef
import java.io.File

/**
 * State holder for one standalone `.txt` / `.md` Text document window (`desktop-ux.md` 5.5).
 * Manages codec load/save/save-as, `UndoRedoState`, `FindReplace`, Markdown `Live`/`Source`/`Preview` modes,
 * dirty title dot, and Save / Don't save / Cancel confirmation before window close.
 */
@Stable
class DesktopTextDocSession(
    initialFile: FileRef,
    private val files: DesktopFiles,
    defaultMarkdownEditMode: MarkdownEditMode = MarkdownEditMode.Live,
) {
    var currentFile by mutableStateOf(initialFile)
        private set
    val undoRedo = UndoRedoState()
    var state by mutableStateOf(TextDocUiState(title = initialFile.displayName ?: "Untitled.txt"))
        private set
    var fieldValue by mutableStateOf(TextFieldValue(""))
        private set
    var findOpen by mutableStateOf(false)
    var replaceOpen by mutableStateOf(false)
    var confirmClosePending by mutableStateOf<(() -> Unit)?>(null)
        private set
    var statusText by mutableStateOf<String?>(null)
    private var liveDoc: LiveMarkdownDocument? = null
    private val defaultMdMode = if (defaultMarkdownEditMode == MarkdownEditMode.Live) MarkdownViewMode.Live else MarkdownViewMode.Source

    val windowTitle: String
        get() {
            val base = state.title ?: currentFile.displayName ?: "Text document"
            return if (state.isModified) "• $base" else base
        }

    fun load() {
        val ref = currentFile
        val isMd = MarkdownDetection.isMarkdown(ref.displayName ?: ref.path, ref.mimeType)
        val loaded = runCatching { ref.openInput().use { TextDocumentCodec.read(it) } }.getOrNull()
        if (loaded == null) {
            state = state.copy(isLoading = false, loadFailed = true)
            return
        }
        val pathWritable = ref.path?.let { File(it).let { f -> !f.exists() || f.canWrite() } } ?: false
        val ro = loaded.isReadOnly || !pathWritable
        undoRedo.reset(loaded.text)
        liveDoc = if (isMd) LiveMarkdownDocument.analyze(loaded.text) else null
        fieldValue = TextFieldValue(loaded.text)
        state = state.copy(
            text = loaded.text,
            encoding = loaded.encoding,
            lineEnding = loaded.lineEnding,
            hasBom = loaded.hasBom,
            isModified = false,
            isReadOnly = ro,
            isTruncated = loaded.isTruncated,
            isMonospace = !isMd,
            isMarkdown = isMd,
            markdownEditMode = defaultMdMode,
            markdownMode = if (isMd) defaultMdMode else MarkdownViewMode.Source,
            canUndo = false,
            canRedo = false,
            isLoading = false,
            loadFailed = false,
            title = ref.displayName ?: ref.path?.substringAfterLast('/') ?: "Text document",
        )
    }

    fun onValueChange(next: TextFieldValue) {
        if (state.isReadOnly) return
        val textChanged = next.text != fieldValue.text
        fieldValue = next
        if (textChanged) {
            undoRedo.edit(next.text)
            liveDoc?.let { doc -> if (!doc.update(next.text)) liveDoc = LiveMarkdownDocument.analyze(next.text) }
            recomputeMatches(next.text, state.findQuery)
            state = state.copy(
                text = next.text,
                isModified = true,
                canUndo = undoRedo.canUndo,
                canRedo = undoRedo.canRedo,
            )
        }
    }

    fun undo() {
        if (state.isReadOnly) return
        val prev = undoRedo.undo() ?: return
        applyExternalText(prev, keepModified = true)
    }

    fun redo() {
        if (state.isReadOnly) return
        val next = undoRedo.redo() ?: return
        applyExternalText(next, keepModified = true)
    }

    fun toggleMarkdownTask(charOffset: Int, checked: Boolean) {
        if (state.isReadOnly) return
        val updated = MarkdownParser.withTaskChecked(state.text, charOffset, checked)
        undoRedo.edit(updated)
        applyExternalText(updated, keepModified = true)
    }

    fun setMarkdownMode(mode: MarkdownViewMode) {
        if (!state.isMarkdown) return
        val editMode = if (mode == MarkdownViewMode.Preview) state.markdownEditMode else mode
        if (mode != MarkdownViewMode.Preview && liveDoc == null) {
            liveDoc = LiveMarkdownDocument.analyze(state.text)
        }
        state = state.copy(markdownMode = mode, markdownEditMode = editMode)
    }

    fun cycleMarkdownView() {
        if (!state.isMarkdown) return
        val next = when (state.markdownMode) {
            MarkdownViewMode.Live -> MarkdownViewMode.Source
            MarkdownViewMode.Source -> MarkdownViewMode.Preview
            MarkdownViewMode.Preview -> MarkdownViewMode.Live
        }
        setMarkdownMode(next)
    }

    fun toggleMonospace() { state = state.copy(isMonospace = !state.isMonospace) }
    fun toggleWrap() { state = state.copy(isWrap = !state.isWrap) }

    fun setFindQuery(q: String) {
        state = state.copy(findQuery = q, activeMatchIndex = 0)
        recomputeMatches(state.text, q)
    }

    fun setReplaceQuery(r: String) { state = state.copy(replaceQuery = r) }

    fun findNext(forward: Boolean) {
        val matches = FindReplace.matches(state.text, state.findQuery)
        val idx = FindReplace.step(state.activeMatchIndex, matches.size, forward)
        state = state.copy(activeMatchIndex = idx, matchCount = matches.size, findMoves = state.findMoves + 1)
        if (idx >= 0) {
            val r = matches[idx]
            fieldValue = fieldValue.copy(selection = TextRange(r.first, r.last + 1))
        }
    }

    fun replaceOne() {
        if (state.isReadOnly) return
        val matches = FindReplace.matches(state.text, state.findQuery)
        val idx = state.activeMatchIndex.takeIf { it in matches.indices } ?: return
        val updated = FindReplace.replaceCurrent(state.text, matches[idx], state.replaceQuery)
        undoRedo.edit(updated)
        applyExternalText(updated, keepModified = true)
    }

    fun replaceAll() {
        if (state.isReadOnly || state.findQuery.isEmpty()) return
        val updated = FindReplace.replaceAll(state.text, state.findQuery, state.replaceQuery)
        if (updated == state.text) return
        undoRedo.edit(updated)
        applyExternalText(updated, keepModified = true)
    }

    fun save(): Boolean {
        val path = currentFile.path ?: return saveAs()
        val f = File(path)
        if (state.isTruncated || (f.exists() && !f.canWrite())) return saveAs()
        val doc = TextDocument(state.text, state.encoding, state.lineEnding, state.hasBom)
        runCatching { f.outputStream().use { TextDocumentCodec.write(doc, it) } }.getOrElse {
            statusText = it.message ?: "Save failed"
            return false
        }
        state = state.copy(isModified = false)
        statusText = null
        return true
    }

    fun saveAs(): Boolean {
        val suggested = state.title ?: "Untitled.txt"
        val ext = suggested.substringAfterLast('.', "").takeIf { it.isNotEmpty() }
        val picked = files.chooseSaveFile("Save as…", suggested, ext) ?: return false
        val path = picked.path ?: return false
        val f = File(path)
        val doc = TextDocument(state.text, state.encoding, state.lineEnding, state.hasBom)
        runCatching { f.outputStream().use { TextDocumentCodec.write(doc, it) } }.getOrElse {
            statusText = it.message ?: "Save failed"
            return false
        }
        val isMd = MarkdownDetection.isMarkdown(f.name, null)
        currentFile = f.toFileRef(mime = if (isMd) "text/markdown" else "text/plain")
        state = state.copy(isModified = false, isReadOnly = false, isMarkdown = isMd, title = f.name)
        statusText = null
        return true
    }

    fun requestClose(onCloseConfirmed: () -> Unit) {
        if (!state.isModified) {
            onCloseConfirmed()
        } else {
            confirmClosePending = onCloseConfirmed
        }
    }

    fun dismissClosePrompt() { confirmClosePending = null }

    fun liveVisualTransformation(colors: SameSameColors): VisualTransformation {
        val doc = liveDoc ?: return VisualTransformation.None
        if (!state.isLiveMarkdown) return VisualTransformation.None
        return VisualTransformation { text ->
            val lines = 0 until doc.lineCount
            val lineAtCaret = doc.lineAt(fieldValue.selection.start.coerceIn(0, doc.text.length))
            val styled: AnnotatedString = doc.styled(LiveMarkdownView(lines, lineAtCaret..lineAtCaret, fieldValue.selection), LiveMarkdownStyle(colors))
            TransformedText(styled, OffsetMapping.Identity)
        }
    }

    private fun applyExternalText(updated: String, keepModified: Boolean) {
        liveDoc = if (state.isMarkdown) LiveMarkdownDocument.analyze(updated) else null
        fieldValue = TextFieldValue(updated, TextRange(updated.length))
        recomputeMatches(updated, state.findQuery)
        state = state.copy(
            text = updated,
            isModified = keepModified,
            externalEdits = state.externalEdits + 1,
            canUndo = undoRedo.canUndo,
            canRedo = undoRedo.canRedo,
        )
    }

    private fun recomputeMatches(text: String, query: String) {
        val count = FindReplace.matches(text, query).size
        val active = if (count == 0) -1 else state.activeMatchIndex.coerceIn(0, count - 1)
        state = state.copy(matchCount = count, activeMatchIndex = active)
    }
}

/**
 * Full Text document window body (`desktop-ux.md` 5.5). Binds Save, Save As, Undo/Redo, Find/Replace, and
 * Markdown view commands while mounted.
 */
@Composable
fun TextDocWindowContent(
    session: DesktopTextDocSession,
    registry: CommandRegistry,
    os: HostOs = HostOs.current(),
    onOpenUrl: (String) -> Unit = {},
    onCloseWindow: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val s = LocalStrings.current
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    val st = session.state
    val focus = remember { FocusRequester() }

    DisposableEffect(session, registry) {
        val handles = listOf(
            registry.bind(CommandIds.Save, commandHandler({ CommandState(enabled = !st.isReadOnly) }) { session.save() }),
            registry.bind(CommandIds.SaveAsFile, commandHandler { session.saveAs() }),
            registry.bind(CommandIds.Undo, commandHandler({ CommandState(enabled = session.undoRedo.canUndo) }) { session.undo() }),
            registry.bind(CommandIds.Redo, commandHandler({ CommandState(enabled = session.undoRedo.canRedo) }) { session.redo() }),
            registry.bind(CommandIds.Find, commandHandler { session.findOpen = true }),
            registry.bind(CommandIds.FindNext, commandHandler { session.findNext(true) }),
            registry.bind(CommandIds.FindPrevious, commandHandler { session.findNext(false) }),
            registry.bind(CommandIds.Replace, commandHandler { session.findOpen = true; session.replaceOpen = true }),
            registry.bind(CommandIds.MarkdownCycleView, commandHandler({ CommandState(enabled = st.isMarkdown) }) { session.cycleMarkdownView() }),
            registry.bind(CommandIds.MarkdownLive, commandHandler({ CommandState(enabled = st.isMarkdown, checked = st.markdownMode == MarkdownViewMode.Live) }) { session.setMarkdownMode(MarkdownViewMode.Live) }),
            registry.bind(CommandIds.MarkdownSource, commandHandler({ CommandState(enabled = st.isMarkdown, checked = st.markdownMode == MarkdownViewMode.Source) }) { session.setMarkdownMode(MarkdownViewMode.Source) }),
            registry.bind(CommandIds.MarkdownPreview, commandHandler({ CommandState(enabled = st.isMarkdown, checked = st.markdownMode == MarkdownViewMode.Preview) }) { session.setMarkdownMode(MarkdownViewMode.Preview) }),
        )
        onDispose { handles.forEach(AutoCloseable::close) }
    }

    Column(
        modifier.fillMaxSize().background(colors.background).onPreviewKeyEvent { ev ->
            if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            val prim = if (os.isMac) ev.isMetaPressed else ev.isCtrlPressed
            when {
                prim && ev.isShiftPressed && ev.key == Key.S -> { session.saveAs(); true }
                prim && ev.key == Key.S -> { session.save(); true }
                prim && ev.key == Key.F && (!os.isMac || !ev.isAltPressed) -> { session.findOpen = true; true }
                (!os.isMac && ev.isCtrlPressed && ev.key == Key.H) || (os.isMac && ev.isMetaPressed && ev.isAltPressed && ev.key == Key.F) -> {
                    session.findOpen = true; session.replaceOpen = true; true
                }
                prim && ev.isShiftPressed && ev.key == Key.Z -> { session.redo(); true }
                !os.isMac && ev.isCtrlPressed && ev.key == Key.Y -> { session.redo(); true }
                prim && ev.key == Key.Z -> { session.undo(); true }
                ev.key == Key.Escape && (session.findOpen || session.replaceOpen) -> {
                    session.findOpen = false; session.replaceOpen = false; true
                }
                else -> false
            }
        },
    ) {
        // Toolbar
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                session.windowTitle,
                color = colors.textPrimary,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (st.isMarkdown) {
                listOf(
                    MarkdownViewMode.Live to s.string(Res.string.feature_textdoc_markdown_live),
                    MarkdownViewMode.Source to s.string(Res.string.feature_textdoc_markdown_source),
                    MarkdownViewMode.Preview to s.string(Res.string.feature_textdoc_action_preview),
                ).forEach { (mode, label) ->
                    val on = st.markdownMode == mode
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (on) colors.accent else colors.pill)
                            .clickable { session.setMarkdownMode(mode) }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text(label, color = if (on) colors.background else colors.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
            ChromeIconButton(AppIcons.Search, s.string(Res.string.feature_textdoc_action_find_replace), { session.findOpen = !session.findOpen })
            AppPillButton(s.string(Res.string.feature_textdoc_toggle_monospace), session::toggleMonospace, Modifier.width(88.dp))
            AppPillButton(s.string(Res.string.feature_textdoc_toggle_wrap), session::toggleWrap, Modifier.width(82.dp))
            if (!st.isReadOnly) {
                AppPillButton(s.string(Res.string.feature_textdoc_action_save), { session.save() }, Modifier.width(72.dp))
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.divider))

        if (st.readOnlyNotice != ReadOnlyNotice.None) {
            val notice = when (st.readOnlyNotice) {
                ReadOnlyNotice.Truncated -> s.string(Res.string.feature_textdoc_read_only_notice)
                ReadOnlyNotice.LockedNote -> s.string(Res.string.feature_textdoc_locked_read_only)
                ReadOnlyNotice.ReadOnly -> s.string(Res.string.feature_textdoc_read_only)
                ReadOnlyNotice.None -> ""
            }
            Text(notice, color = colors.accent, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        }

        if (session.findOpen) {
            Column(Modifier.fillMaxWidth().background(colors.card).padding(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.weight(1f).clip(RoundedCornerShape(6.dp)).background(colors.background).padding(horizontal = 8.dp, vertical = 6.dp)) {
                        if (st.findQuery.isEmpty()) Text(s.string(Res.string.feature_textdoc_find_hint), color = colors.textTertiary, fontSize = 13.sp)
                        BasicTextField(
                            value = st.findQuery,
                            onValueChange = session::setFindQuery,
                            singleLine = true,
                            textStyle = TextStyle(color = colors.textPrimary, fontSize = 13.sp),
                            cursorBrush = SolidColor(colors.accent),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Text(
                        if (st.matchCount == 0) s.string(Res.string.feature_textdoc_find_none)
                        else s.string(Res.string.feature_textdoc_find_position, st.activeMatchIndex + 1, st.matchCount),
                        color = colors.textTertiary,
                        fontSize = 12.sp,
                    )
                    ChromeIconButton(AppIcons.ChevronUp, s.string(Res.string.feature_textdoc_find_previous), { session.findNext(false) })
                    ChromeIconButton(AppIcons.ChevronDown, s.string(Res.string.feature_textdoc_find_next), { session.findNext(true) })
                    ChromeIconButton(AppIcons.Close, s.string(Res.string.feature_textdoc_close), { session.findOpen = false; session.replaceOpen = false })
                }
                if (session.replaceOpen && !st.isReadOnly) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.weight(1f).clip(RoundedCornerShape(6.dp)).background(colors.background).padding(horizontal = 8.dp, vertical = 6.dp)) {
                            if (st.replaceQuery.isEmpty()) Text(s.string(Res.string.feature_textdoc_replace_hint), color = colors.textTertiary, fontSize = 13.sp)
                            BasicTextField(
                                value = st.replaceQuery,
                                onValueChange = session::setReplaceQuery,
                                singleLine = true,
                                textStyle = TextStyle(color = colors.textPrimary, fontSize = 13.sp),
                                cursorBrush = SolidColor(colors.accent),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        AppPillButton(s.string(Res.string.feature_textdoc_action_replace), session::replaceOne, Modifier.width(78.dp))
                        AppPillButton(s.string(Res.string.feature_textdoc_action_replace_all), session::replaceAll, Modifier.width(96.dp))
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(colors.divider))
        }

        if (st.loadFailed) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(s.string(Res.string.feature_textdoc_open_failed), color = colors.textTertiary)
            }
        } else if (st.isMarkdownPreview) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp)) {
                org.samesame.notes.core.richtext.markdown.MarkdownPreview(
                    markdown = st.text,
                    onTaskCheckedChange = if (st.isReadOnly) null else session::toggleMarkdownTask,
                    onLinkClick = onOpenUrl,
                )
            }
        } else {
            val hScroll = rememberScrollState()
            val vScroll = rememberScrollState()
            val editStyle = LocalTextStyle.current.merge(
                TextStyle(
                    color = colors.textPrimary,
                    fontFamily = if (st.isMonospace || !st.isLiveMarkdown) FontFamily.Monospace else FontFamily.Default,
                    fontSize = 14.sp,
                    lineHeight = 22.sp,
                ),
            )
            val vt = remember(st.isLiveMarkdown, st.text, session.fieldValue.selection, colors) {
                session.liveVisualTransformation(colors)
            }
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(vScroll)
                    .then(if (!st.isWrap) Modifier.horizontalScroll(hScroll) else Modifier)
                    .padding(18.dp),
            ) {
                BasicTextField(
                    value = session.fieldValue,
                    onValueChange = session::onValueChange,
                    readOnly = st.isReadOnly,
                    visualTransformation = vt,
                    textStyle = editStyle,
                    cursorBrush = SolidColor(colors.accent),
                    modifier = Modifier.fillMaxSize().focusRequester(focus),
                )
            }
        }
    }

    val pendingClose = session.confirmClosePending
    if (pendingClose != null) {
        val docName = st.title ?: s.string(Res.string.feature_textdoc_untitled)
        DesktopAppDialog(
            onDismissRequest = session::dismissClosePrompt,
            dismissLabel = s.string(Res.string.desktop_textdoc_dont_save),
            confirmLabel = s.string(Res.string.feature_textdoc_action_save),
            onDismissClick = {
                session.dismissClosePrompt()
                pendingClose()
            },
            onConfirm = {
                if (session.save()) {
                    session.dismissClosePrompt()
                    pendingClose()
                }
            },
            title = s.string(Res.string.desktop_textdoc_unsaved_title, docName),
        ) {
            Text(s.string(Res.string.desktop_textdoc_unsaved_message), color = colors.textSecondary)
        }
    }
}
