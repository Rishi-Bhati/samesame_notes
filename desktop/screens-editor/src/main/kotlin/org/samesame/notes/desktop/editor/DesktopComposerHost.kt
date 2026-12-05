package org.samesame.notes.desktop.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.awtEventOrNull
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import org.samesame.notes.core.designsystem.component.SkeletonBlock
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.desktop.strings.Res
import org.samesame.notes.desktop.strings.stringResource
import org.samesame.notes.feature.composer.toolbar.ToolbarIntent

/**
 * The editor's F6 regions (desktop-ux.md 7). The window maps them to its own focus regions through
 * `regionModifier` (desktop:app's `focusRegion`), so this module does not depend on the app's focus code.
 */
enum class EditorRegion { TopBar, Body, Toolbar }

/**
 * Top-level desktop editor host replacing `NotePanePlaceholder` in the main-window note pane, Narrow view,
 * and `WindowKind.Note` standalone windows (`desktop-ux.md` 2.4, 2.5, 4.1).
 */
@OptIn(FlowPreview::class)
@Composable
fun DesktopComposerHost(
    c: DesktopEditorController,
    narrow: Boolean = false,
    regionModifier: @Composable (EditorRegion) -> Modifier = { Modifier },
    isFocused: () -> Boolean = { true },
    onActiveControllerChanged: ((DesktopEditorController?) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = SameSameTheme.colors
    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var insertAnchorX by remember { mutableIntStateOf(0) }
    var overflowAnchorX by remember { mutableIntStateOf(0) }
    val bodyFocus = remember { FocusRequester() }

    // Bind editor/text/pen commands into CommandRegistry for this controller's lifetime
    DisposableEffect(c) {
        onActiveControllerChanged?.invoke(c)
        val cmdHandle = EditorCommands.bind(c, isFocused = isFocused)
        c.env.actions.onTextInputFocus(false)
        onDispose {
            onActiveControllerChanged?.invoke(null)
            cmdHandle.close()
        }
    }

    // An opened note takes the keyboard (the list or wherever the click came from loses it): typing goes to the note.
    val ready = c.loadState is EditorLoadState.Ready
    LaunchedEffect(c, ready) {
        if (ready) runCatching { bodyFocus.requestFocus() }
    }

    // Debounce persisted scroll + zoom ViewState when viewport stops moving
    LaunchedEffect(c) {
        snapshotFlow { c.viewport.scroll to c.viewport.zoom }
            .debounce(400L)
            .collect { c.persistViewStateIfChanged() }
    }

    Box(
        modifier
            .fillMaxSize()
            .background(colors.background)
            .onSizeChanged { containerSize = it }
            .onPreviewKeyEvent { e ->
                if (e.key == Key.Spacebar && !e.isCtrlPressed && !e.isMetaPressed && !e.isAltPressed) {
                    if (e.type == KeyEventType.KeyDown) c.spaceHeld = true
                    else if (e.type == KeyEventType.KeyUp) c.spaceHeld = false
                }
                if (e.type == KeyEventType.KeyDown && e.key == Key.Escape) {
                    return@onPreviewKeyEvent c.handleEscape()
                }
                false
            },
    ) {
        when (val st = c.loadState) {
            EditorLoadState.Loading -> {
                Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SkeletonBlock(Modifier.fillMaxWidth(0.45f).padding(bottom = 8.dp).let { it }, RoundedCornerShape(6.dp))
                    SkeletonBlock(Modifier.fillMaxSize(), RoundedCornerShape(10.dp))
                }
            }
            EditorLoadState.LockedOut -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(Res.string.desktop_editor_locked_banner), color = colors.textPrimary, fontSize = 14.sp)
                        TextButton(onClick = c::openSession) { Text(stringResource(Res.string.feature_composer_unlock)) }
                    }
                }
            }
            EditorLoadState.Error -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(Res.string.feature_composer_open_failed), color = colors.textPrimary, fontSize = 14.sp)
                        Button(onClick = c::openSession) { Text(stringResource(Res.string.feature_composer_done)) }
                    }
                }
            }
            is EditorLoadState.Ready -> {
                Column(Modifier.fillMaxSize()) {
                    if (!c.toolbarState.fullScreen) {
                        Box(Modifier.fillMaxWidth().then(regionModifier(EditorRegion.TopBar))) {
                            DesktopComposerTopBar(
                                c = c,
                                narrow = narrow,
                                onInsertAnchor = { x, _ -> insertAnchorX = x },
                                onOverflowAnchor = { x, _ -> overflowAnchorX = x },
                            )
                        }
                    }
                    DesktopFindBar(c = c, onEscape = { c.closeFind() })
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .then(regionModifier(EditorRegion.Body))
                            .focusRequester(bodyFocus)
                            // The editor itself takes the keyboard when the body text does not have it (view mode, Pen
                            // mode, a click beside the text): a character typed here goes into the body (typeIntoBody).
                            .onKeyEvent { e -> typedCharacter(e)?.let { c.typeIntoBody(it) } ?: false }
                            .focusable(),
                    ) {
                        Box(Modifier.fillMaxSize()) {
                            DesktopEditorCanvas(
                                c = c,
                                session = st.session,
                                onRequestFocus = { bodyFocus.requestFocus() },
                            )
                            if (c.toolbarState.fullScreen) {
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = colors.elevated,
                                    shadowElevation = 4.dp,
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(12.dp)
                                        .clickable { c.dispatch(ToolbarIntent.SetFullScreen(false)) },
                                ) {
                                    Text(
                                        stringResource(Res.string.feature_composer_exit_full_screen),
                                        color = colors.textPrimary,
                                        fontSize = 12.sp,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    )
                                }
                            }
                        }
                    }
                    Box(Modifier.fillMaxWidth().then(regionModifier(EditorRegion.Toolbar))) {
                        DesktopModeToolbar(c = c)
                    }
                }
                EditorOverlayMenusAndPanels(
                    c = c,
                    containerSize = containerSize,
                    insertAnchorX = insertAnchorX,
                    overflowAnchorX = overflowAnchorX,
                )
                EditorDialogsLayer(c)
            }
        }

        // Transient bottom-center status notice (e.g. D4 read-only / D3b pending / Straighten feedback)
        val status = c.statusMessage
        if (status != null) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = colors.elevated,
                shadowElevation = 6.dp,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 56.dp)
                    .clickable { c.clearStatus() },
            ) {
                Row(
                    Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(status, color = colors.textPrimary, fontSize = 12.sp)
                }
            }
        }
    }
}

/**
 * The printable character of a key-typed event that no text field took (AWT delivers characters as KEY_TYPED after the
 * key press), or null: command chords (Ctrl / Cmd, not AltGr) and control characters are not text.
 */
internal fun typedCharacter(e: KeyEvent): String? {
    val awt = e.awtEventOrNull ?: return null
    if (awt.id != java.awt.event.KeyEvent.KEY_TYPED) return null
    val ch = awt.keyChar
    if (ch == java.awt.event.KeyEvent.CHAR_UNDEFINED || Character.isISOControl(ch)) return null
    if ((awt.isControlDown || awt.isMetaDown) && !awt.isAltGraphDown) return null
    return ch.toString()
}
