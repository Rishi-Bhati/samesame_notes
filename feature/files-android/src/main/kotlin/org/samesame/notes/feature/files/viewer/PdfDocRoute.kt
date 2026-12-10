package org.samesame.notes.feature.files.viewer

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.samesame.notes.core.designsystem.component.AppDropdownMenu
import org.samesame.notes.core.designsystem.component.AppMenuItem
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.feature.files.R
import org.samesame.notes.feature.share.pdf.PdfPasswordPromptHost
import org.samesame.notes.feature.share.pdf.rememberPdfPasswordPrompt

/**
 * A PDF handed over by another app, viewed where it is (nothing is copied into the library). The menu has "Annotate as
 * note" (opens the editor on a note made from it) and, once there is a note, Save (over the original, only when the
 * sender allowed writing, [writable]) and Save as. A protected PDF asks for its password first.
 */
@Composable
fun PdfDocRoute(
    uri: Uri,
    displayName: String,
    writable: Boolean,
    onClose: () -> Unit,
    onOpenNote: (NoteId) -> Unit,
    viewModel: PdfDocViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val passwordPrompt = rememberPdfPasswordPrompt(context)
    DisposableEffect(viewModel, passwordPrompt) {
        viewModel.pdfPasswords = passwordPrompt
        onDispose {
            passwordPrompt.cancelPending()
            if (viewModel.pdfPasswords === passwordPrompt) viewModel.pdfPasswords = null
        }
    }
    PdfPasswordPromptHost(passwordPrompt)
    LaunchedEffect(uri, writable) { viewModel.keepAccess(uri, writable) }

    // The original is re-read after a save, so the viewer shows what was written.
    var version by remember { mutableIntStateOf(0) }
    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { target ->
        if (target != null) viewModel.saveTo(target)
    }
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is PdfDocViewModel.Event.OpenNote -> onOpenNote(event.noteId)
                PdfDocViewModel.Event.Saved -> {
                    version++
                    Toast.makeText(context, R.string.feature_files_viewer_saved, Toast.LENGTH_SHORT).show()
                }
                PdfDocViewModel.Event.SaveFailed -> Toast.makeText(context, R.string.feature_files_viewer_save_failed, Toast.LENGTH_LONG).show()
                PdfDocViewModel.Event.NoteFailed -> Toast.makeText(context, R.string.feature_files_receive_note_failed, Toast.LENGTH_LONG).show()
            }
        }
    }
    BackHandler(onBack = onClose)
    val targets = remember(writable) { PdfDocSave.targets(writable) }

    Box(Modifier.fillMaxSize()) {
        PdfViewer(
            key = uri to version,
            uri = uri,
            passwordPrompt = passwordPrompt,
            bar = { slots, chrome ->
                ViewerTopBar(displayName, slots.subtitle, chrome, onBack = onClose) {
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { menu = true }, modifier = Modifier.padding(end = 4.8.dp).size(width = 32.dp, height = 40.dp)) {
                            Icon(AppIcons.More, stringResource(R.string.feature_files_more_options), tint = chrome.content)
                        }
                        AppDropdownMenu(expanded = menu, onDismissRequest = { menu = false }, offset = DpOffset((-1.7).dp, (-46.1).dp)) {
                            slots.menu { menu = false }
                            if (state.noteId != null) {
                                for (target in targets) when (target) {
                                    PdfDocSave.Target.InPlace ->
                                        AppMenuItem(stringResource(R.string.feature_files_viewer_save_back), { menu = false; viewModel.saveInPlace(uri) })
                                    PdfDocSave.Target.SaveAs ->
                                        AppMenuItem(stringResource(R.string.feature_files_viewer_save_as), { menu = false; saveAs.launch(PdfDocSave.saveAsName(displayName)) })
                                }
                            }
                        }
                    }
                }
            },
            onPageCount = {},
            onOpenWith = null,
            onAnnotate = { viewModel.annotate(uri, displayName) },
        )
        if (state.busy) BusyOverlay()
    }
}
