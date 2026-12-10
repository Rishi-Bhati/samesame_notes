package org.samesame.notes

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.samesame.notes.core.data.repository.AppSettingsRepository
import org.samesame.notes.core.data.repository.ThemeModeCache
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.model.AppSettings
import org.samesame.notes.core.model.Limits
import org.samesame.notes.feature.files.FilesImporter
import org.samesame.notes.feature.files.FilesIntents
import org.samesame.notes.feature.files.ReceiveEvent
import org.samesame.notes.feature.files.ReceiveKind
import org.samesame.notes.feature.files.ReceiveRouting
import org.samesame.notes.feature.files.ReceivedItem
import org.samesame.notes.feature.files.ShareReceiveSheet
import org.samesame.notes.feature.files.SharedText
import org.samesame.notes.feature.files.ShareReceiveViewModel
import javax.inject.Inject

/**
 * The "Save to SameSame" receiver: SEND, SEND_MULTIPLE and VIEW for every file type. It copies the files into Files (or,
 * for note files and PDFs, makes a note) while its sheet is visible, because the sender's URI grants end with this activity.
 *
 * It is the only activity that takes in files from other apps, and only after the sheet has shown them to the user.
 * Provider queries run off the main thread, after the item cap; a new intent (singleTask) replaces the sheet of the old
 * one; a copy restored after the process died has nothing to show and closes.
 */
@AndroidEntryPoint
class ShareReceiveActivity : FragmentActivity() {

    @Inject lateinit var appSettings: AppSettingsRepository

    /** The sheet's ViewModel; one per incoming intent (a new one for each [onNewIntent]), null while the files are being resolved. */
    private var viewModel by mutableStateOf<ShareReceiveViewModel?>(null)
    private var generation = 0
    private var routeJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Re-delivered from Recents: it was handled when it first arrived.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) { finish(); return }
        if (savedInstanceState != null) {
            // Restored after the process died: the ViewModel is new and empty, the sender's URI grants are gone.
            if (savedInstanceState.getString(KEY_PROCESS) != PROCESS_ID) { finish(); return }
            generation = savedInstanceState.getInt(KEY_GENERATION)
        }
        val launchTheme = ThemeModeCache.read(this)
        setContent {
            val settings by appSettings.settings.collectAsStateWithLifecycle(initialValue = AppSettings(themeMode = launchTheme))
            val dark = isDarkTheme(settings.themeMode)
            SameSameTheme(darkTheme = dark, font = settings.font) {
                viewModel?.let { vm -> ReceiveHost(vm) }
            }
        }
        if (savedInstanceState != null && generation > 0) viewModel = viewModelFor(generation) else route(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        route(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_PROCESS, PROCESS_ID)
        outState.putInt(KEY_GENERATION, generation)
    }

    private fun viewModelFor(generation: Int): ShareReceiveViewModel =
        ViewModelProvider(this)["receive-$generation", ShareReceiveViewModel::class.java]

    /** Reads [intent], resolves its files off the main thread and starts the sheet (or the text editor, or a new text note). */
    private fun route(intent: Intent) {
        routeJob?.cancel()
        val request = try {
            Request(
                uris = streamUris(intent).asSequence().filter { IncomingFileResolver.isForeignContent(it, packageName) }
                    .distinct().take(FilesImporter.MAX_ITEMS).toList(),
                text = sharedText(intent),
                mimeType = intent.type,
                flags = intent.flags,
                action = intent.action,
                sourceApp = IncomingIntents.sourceApp(referrer?.scheme, referrer?.host),
            )
        } catch (e: RuntimeException) {
            // A forged intent with a malformed extra (BadParcelableException): nothing to take in.
            finish()
            return
        }
        routeJob = lifecycleScope.launch {
            val items = withContext(Dispatchers.IO) { resolveItems(request) }
            val first = items.firstOrNull()
            if (request.action == Intent.ACTION_VIEW && first != null && first.kind == ReceiveKind.Text) {
                val hasWrite = (request.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0
                startActivity(TextDocActivity.intent(this@ShareReceiveActivity, first.uri, first.name, writable = hasWrite))
                finish()
                return@launch
            }
            // A PDF opened from another app is viewed where it is; "Annotate as note" is what makes a copy (PDF-44).
            if (request.action == Intent.ACTION_VIEW && first != null && first.kind == ReceiveKind.Pdf && items.size == 1) {
                val hasWrite = (request.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0
                startActivity(PdfDocActivity.intent(this@ShareReceiveActivity, first.uri, first.name, writable = hasWrite))
                finish()
                return@launch
            }
            val shared = if (items.isEmpty()) request.text else null
            if (shared == null && items.isEmpty()) {
                Toast.makeText(this@ShareReceiveActivity, org.samesame.notes.feature.files.R.string.feature_files_receive_nothing, Toast.LENGTH_SHORT).show()
                finish()
                return@launch
            }
            val vm = viewModelFor(++generation)
            if (shared != null) vm.startText(shared) else vm.start(items, request.sourceApp)
            viewModel = vm
        }
    }

    private class Request(
        val uris: List<Uri>,
        val text: SharedText?,
        val mimeType: String?,
        val flags: Int,
        val action: String?,
        val sourceApp: String?,
    )

    @Composable
    private fun ReceiveHost(vm: ShareReceiveViewModel) {
        val state by vm.uiState.collectAsStateWithLifecycle()
        LaunchedEffect(vm) {
            vm.events.collect { event ->
                when (event) {
                    is ReceiveEvent.OpenNote -> { startActivity(ComposerActivity.intent(this@ShareReceiveActivity, event.noteId)); finish() }
                    ReceiveEvent.TextTooLarge -> Toast.makeText(
                        this@ShareReceiveActivity, org.samesame.notes.feature.files.R.string.feature_files_receive_text_too_large, Toast.LENGTH_LONG,
                    ).show()
                    ReceiveEvent.NoteFailed -> Toast.makeText(
                        this@ShareReceiveActivity, org.samesame.notes.feature.files.R.string.feature_files_receive_note_failed, Toast.LENGTH_LONG,
                    ).show()
                    ReceiveEvent.SavedElsewhere -> {
                        Toast.makeText(
                            this@ShareReceiveActivity, org.samesame.notes.feature.files.R.string.feature_files_receive_saved_elsewhere, Toast.LENGTH_SHORT,
                        ).show()
                        finish()
                    }
                    is ReceiveEvent.SaveElsewhereFailed -> Toast.makeText(
                        this@ShareReceiveActivity,
                        if (event.tooLarge) org.samesame.notes.feature.files.R.string.feature_files_receive_save_too_large
                        else org.samesame.notes.feature.files.R.string.feature_files_receive_save_failed,
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
        if (state.items.isNotEmpty()) {
            ShareReceiveSheet(
                viewModel = vm,
                state = state,
                onFinish = { finish() },
                onOpen = { file ->
                    val uri = vm.contentUri(file)
                    if (!FilesIntents.launchView(this@ShareReceiveActivity, file, uri)) {
                        Toast.makeText(this@ShareReceiveActivity, org.samesame.notes.feature.files.R.string.feature_files_no_app, Toast.LENGTH_LONG).show()
                    } else finish()
                },
            )
        }
    }

    /**
     * EXTRA_TEXT of a SEND / SEND_MULTIPLE without a file (a selection, a web page link). EXTRA_HTML_TEXT is ignored. Each
     * text is cut to the text import cap before it is copied or normalised, and at most [FilesImporter.MAX_ITEMS] are read.
     */
    private fun sharedText(intent: Intent): SharedText? {
        val texts: List<CharSequence?> = when (intent.action) {
            Intent.ACTION_SEND -> listOf(intent.getCharSequenceExtra(Intent.EXTRA_TEXT))
            Intent.ACTION_SEND_MULTIPLE -> intent.getCharSequenceArrayListExtra(Intent.EXTRA_TEXT).orEmpty().take(FilesImporter.MAX_ITEMS)
            else -> return null
        }
        return SharedText.of(intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT)?.cap(MAX_SUBJECT_CHARS), texts.map { it?.cap(Limits.MAX_TEXT_IMPORT_BYTES.toInt()) })
    }

    private fun CharSequence.cap(max: Int): CharSequence = if (length > max) subSequence(0, max) else this

    /** Off the main thread: the provider's type and name of each URI the sender really handed over. */
    private fun resolveItems(request: Request): List<ReceivedItem> {
        val resolver = IncomingFileResolver(contentResolver)
        val persisted = IncomingFileResolver.persistedGrants(contentResolver)
        return request.uris
            .filter { IncomingFileResolver.isAcceptable(it, packageName, request.flags, persisted) }
            .map { uri ->
                val file = resolver.resolve(uri, request.mimeType)
                val name = file.displayName?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment.orEmpty().substringAfterLast('/')
                ReceivedItem(uri, name.ifBlank { "file" }, file.mimeType, ReceiveRouting.kindOf(name, file.mimeType))
            }
    }

    @Suppress("DEPRECATION")
    private fun streamUris(intent: Intent): List<Uri> = when (intent.action) {
        Intent.ACTION_VIEW -> listOfNotNull(intent.data)
        Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) ?: intent.clipUri())
        Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty().filterNotNull()
        else -> emptyList()
    }

    private fun Intent.clipUri(): Uri? = clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri

    private companion object {
        const val KEY_PROCESS = "receive_process"
        const val KEY_GENERATION = "receive_generation"
        const val MAX_SUBJECT_CHARS = 1_000

        /** Changes with every process: a saved state from another process means the activity was restored after process death. */
        val PROCESS_ID: String = java.util.UUID.randomUUID().toString()
    }
}
