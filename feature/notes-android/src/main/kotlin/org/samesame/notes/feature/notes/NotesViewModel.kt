package org.samesame.notes.feature.notes

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.SavedStateHandle
import dagger.hilt.android.lifecycle.HiltViewModel
import org.samesame.notes.core.data.repository.AppSettingsRepository
import org.samesame.notes.core.data.repository.FolderRepository
import org.samesame.notes.core.data.repository.NoteRepository
import org.samesame.notes.core.data.repository.UserPreferencesRepository
import org.samesame.notes.core.model.NoteFilter
import javax.inject.Inject

/** Android binding of the shared [NotesStateHolder] (Hilt can't run in the KMP module). */
@HiltViewModel
class NotesViewModel @Inject constructor(
    notes: NoteRepository,
    folders: FolderRepository,
    preferences: UserPreferencesRepository,
    savedState: SavedStateHandle,
    appSettings: AppSettingsRepository,
) : NotesStateHolder(
    notes, folders, preferences, SavedStateHandleViewState(savedState), AndroidPreviewDecoder,
    runCatching { android.content.res.Resources.getSystem().displayMetrics.widthPixels }.getOrDefault(0), // 0 in JVM tests
    appSettings,
)

/**
 * Decodes a card preview straight into GPU memory (a hardware bitmap): the first frame that shows the card has no
 * texture upload to do on the render thread, and the cached previews don't sit on the Java heap. Falls back to a
 * normal bitmap where a hardware one can't be made.
 */
object AndroidPreviewDecoder : PreviewDecoder {
    override fun decode(png: ByteArray): ImageBitmap? {
        val hardware = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.HARDWARE }
        val bitmap = runCatching { BitmapFactory.decodeByteArray(png, 0, png.size, hardware) }.getOrNull()
            ?: BitmapFactory.decodeByteArray(png, 0, png.size)
        return bitmap?.asImageBitmap()
    }
}

/** The same keys and value types the ViewModel stored in its [SavedStateHandle] before the split. */
class SavedStateHandleViewState(private val handle: SavedStateHandle) : SavedViewState {
    override fun string(key: String): String? = handle.get<String>(key)
    override fun bool(key: String): Boolean? = handle.get<Boolean>(key)
    override fun strings(key: String): List<String> = handle.get<ArrayList<String>>(key).orEmpty()
    override fun putString(key: String, value: String) { handle[key] = value }
    override fun putBool(key: String, value: Boolean) { handle[key] = value }
    override fun putStrings(key: String, value: List<String>) { handle[key] = ArrayList(value) }
}

/**
 * Header title for a predefined filter; null for [NoteFilter.InFolder], whose title is the folder name.
 * [NoteFilter.WithTag] keeps the old fallback ("All notes").
 */
internal fun headerTitleRes(filter: NoteFilter): Int? = when (filter) {
    NoteFilter.All -> R.string.feature_notes_all
    NoteFilter.Uncategorized -> R.string.feature_notes_folders
    NoteFilter.Trash -> R.string.feature_notes_trash
    NoteFilter.Favorites -> R.string.feature_notes_favorites
    NoteFilter.Locked -> R.string.feature_notes_locked
    NoteFilter.Markdown -> R.string.feature_notes_filter_markdown
    is NoteFilter.InFolder -> null
    is NoteFilter.WithTag -> R.string.feature_notes_all
}

/** Empty-list title for [filter]; Favorites and Locked get their own text. */
internal fun emptyTitleRes(filter: NoteFilter): Int = when (filter) {
    NoteFilter.Favorites -> R.string.feature_notes_empty_favorites_title
    NoteFilter.Locked -> R.string.feature_notes_empty_locked_title
    else -> R.string.feature_notes_empty_title
}

/** Empty-list hint for [filter]; null in the Recycle bin (no hint). */
internal fun emptyHintRes(filter: NoteFilter): Int? = when (filter) {
    NoteFilter.Trash -> null
    NoteFilter.Favorites -> R.string.feature_notes_empty_favorites_hint
    NoteFilter.Locked -> R.string.feature_notes_empty_locked_hint
    else -> R.string.feature_notes_empty_hint
}

