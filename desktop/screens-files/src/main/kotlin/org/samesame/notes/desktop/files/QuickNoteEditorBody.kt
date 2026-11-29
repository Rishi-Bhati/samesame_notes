package org.samesame.notes.desktop.files

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.samesame.notes.core.commands.HostOs
import org.samesame.notes.core.data.repository.NoteRepository
import org.samesame.notes.core.designsystem.component.ChromeIconButton
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.theme.LocalChromeTokens
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.document.NoteSnapshot
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.core.model.NoteKind
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.desktop.strings.LocalStrings
import org.samesame.notes.desktop.strings.Res
import org.samesame.notes.feature.textdoc.UndoRedoState

/**
 * State holder for the floating Quick Note capture window (`desktop-ux.md` 5.4, 8.10).
 * Supports title + body fields, Text / Markdown mode toggle, `UndoRedoState`, debounced auto-save,
 * Esc save-and-close (discarding if blank so empty quick notes don't clutter Notes), and Open in app.
 */
@Stable
class QuickNoteController(
    private val notes: NoteRepository,
) {
    var noteId by mutableStateOf<NoteId?>(null)
        private set
    var title by mutableStateOf("")
        private set
    var body by mutableStateOf("")
        private set
    var markdownMode by mutableStateOf(false)
        private set
    var alwaysOnTop by mutableStateOf(false)
    val undoRedo = UndoRedoState()
    private var revision by mutableStateOf(0)

    val isBlank: Boolean get() = title.isBlank() && body.isBlank()

    fun updateTitle(next: String) {
        if (next == title) return
        title = next
        revision++
    }

    fun updateBody(next: String) {
        if (next == body) return
        undoRedo.edit(next)
        body = next
        revision++
    }

    fun undo() {
        val prev = undoRedo.undo() ?: return
        body = prev
        revision++
    }

    fun redo() {
        val next = undoRedo.redo() ?: return
        body = next
        revision++
    }

    fun toggleMarkdownMode() {
        markdownMode = !markdownMode
        revision++
    }

    fun reset() {
        noteId = null
        title = ""
        body = ""
        undoRedo.reset("")
        revision = 0
    }

    suspend fun saveNow(): NoteId? {
        if (isBlank) {
            noteId?.let { id ->
                notes.deleteIfEmpty(id)
                noteId = null
            }
            return null
        }
        val existingId = noteId
        val targetId = if (existingId == null) {
            val kind = if (markdownMode) NoteKind.Markdown else NoteKind.Text
            notes.createNote(folderId = null, kind = kind).also { noteId = it }
        } else {
            existingId
        }
        if (markdownMode) {
            notes.updateTitle(targetId, title.trim())
            notes.writeMarkdown(targetId, body)
        } else {
            val doc = notes.openContent(targetId)
            val updatedDoc = doc.copy(title = title.trim(), body = RichText.of(body))
            notes.saveContent(targetId, NoteSnapshot(updatedDoc))
            notes.flushToContainer(targetId, close = false)
        }
        return targetId
    }

    suspend fun commitAndFinish(): NoteId? {
        val id = saveNow()
        if (id != null) {
            runCatching { notes.flushToContainer(id, close = true) }
        }
        return id
    }

    internal val editRevision: Int get() = revision
}

@Composable
fun QuickNoteEditorBody(
    controller: QuickNoteController,
    os: HostOs = HostOs.current(),
    onOpenInApp: (NoteId) -> Unit = {},
    onRequestClose: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val s = LocalStrings.current
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }

    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    LaunchedEffect(controller.editRevision) {
        if (controller.editRevision == 0) return@LaunchedEffect
        delay(450)
        controller.saveNow()
    }

    Column(
        modifier.fillMaxSize().background(colors.background).padding(16.dp).onPreviewKeyEvent { ev ->
            if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            val prim = if (os.isMac) ev.isMetaPressed else ev.isCtrlPressed
            when {
                ev.key == Key.Escape -> {
                    scope.launch {
                        controller.commitAndFinish()
                        onRequestClose()
                    }
                    true
                }
                prim && ev.isShiftPressed && ev.key == Key.Z -> { controller.redo(); true }
                prim && ev.key == Key.Z -> { controller.undo(); true }
                else -> false
            }
        },
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) {
                if (controller.title.isEmpty()) {
                    Text(
                        s.string(Res.string.desktop_quicknote_title_hint),
                        color = colors.textTertiary,
                        style = LocalTextStyle.current.merge(TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold)),
                    )
                }
                BasicTextField(
                    value = controller.title,
                    onValueChange = controller::updateTitle,
                    singleLine = true,
                    textStyle = LocalTextStyle.current.merge(TextStyle(color = colors.textPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold)),
                    cursorBrush = SolidColor(colors.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Box(
                Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (controller.markdownMode) colors.accent else colors.pill)
                    .clickable(onClick = controller::toggleMarkdownMode)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(
                    if (controller.markdownMode) "MD" else "Text",
                    color = if (controller.markdownMode) colors.background else colors.textPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            ChromeIconButton(
                icon = AppIcons.OpenInApp,
                contentDescription = s.string(Res.string.desktop_notes_open),
                onClick = {
                    scope.launch {
                        val saved = controller.commitAndFinish()
                        if (saved != null) onOpenInApp(saved)
                        onRequestClose()
                    }
                },
            )
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.divider))
        Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
            if (controller.body.isEmpty()) {
                Text(
                    s.string(Res.string.desktop_quicknote_body_hint),
                    color = colors.textTertiary,
                    style = LocalTextStyle.current.merge(TextStyle(fontSize = 14.sp)),
                )
            }
            BasicTextField(
                value = controller.body,
                onValueChange = controller::updateBody,
                textStyle = LocalTextStyle.current.merge(TextStyle(color = colors.textPrimary, fontSize = 14.sp, lineHeight = 22.sp)),
                cursorBrush = SolidColor(colors.accent),
                modifier = Modifier.fillMaxSize().focusRequester(focus),
            )
        }
        Text(
            s.string(Res.string.desktop_quicknote_saved_hint),
            color = colors.textTertiary,
            style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.caption)),
        )
    }
}
