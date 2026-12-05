package org.samesame.notes.desktop.ink

import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.samesame.notes.core.data.repository.EditorPreferences
import org.samesame.notes.core.data.repository.EditorPreferencesRepository
import org.samesame.notes.core.document.NoteSnapshot
import org.samesame.notes.core.ink.PenBrushes
import org.samesame.notes.core.ink.page.PageContent
import org.samesame.notes.core.model.PenSettings
import org.samesame.notes.core.model.PenType
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.PageSpec
import org.samesame.notes.feature.composer.session.EditorSession

/** A settable clock for input timing. */
class FakeClock(var millis: Long = 0L) {
    fun now(): Long = millis
    fun advance(deltaMillis: Long) { millis += deltaMillis }
}

class FakeEditorPreferences : EditorPreferencesRepository {
    private val state = MutableStateFlow(EditorPreferences())
    override val preferences: Flow<EditorPreferences> = state
    override suspend fun update(transform: (EditorPreferences) -> EditorPreferences) {
        state.value = transform(state.value)
    }
    override suspend fun addRecentColor(argb: Long) = update { it.copy(recentColors = listOf(argb) + it.recentColors) }
}

class FakePageStorage {
    val pages = HashMap<String, PageContent>()
    suspend fun load(pageId: String): PageContent = pages[pageId] ?: PageContent(pageId, emptyList(), 0)
    @Suppress("UNUSED_PARAMETER")
    suspend fun save(snapshot: NoteSnapshot) = Unit
    @Suppress("UNUSED_PARAMETER")
    suspend fun pack(close: Boolean) = Unit
}

/** An [EditorSession] over an in-memory page store, with every requested page loaded (edits need a resident page). */
@OptIn(ExperimentalCoroutinesApi::class)
suspend fun TestScope.editorSession(
    preferences: EditorPreferencesRepository = FakeEditorPreferences(),
    vararg pages: String = arrayOf("p1"),
): EditorSession {
    val session = EditorSession(
        noteId = "n1",
        initialDocument = NoteDocument(id = "n1", pages = pages.map { PageSpec(it) }),
        scope = backgroundScope,
        io = StandardTestDispatcher(testScheduler),
        pageLoader = FakePageStorage()::load,
        saveSink = { },
        packContainer = { },
        prefs = preferences,
        clock = { testScheduler.currentTime },
    )
    session.pages.want(pages.toList())
    for (page in pages) session.pages.await(page)
    return session
}

fun penStroke(x0: Float, y0: Float, x1: Float, y1: Float): Stroke {
    val pen = PenSettings(type = PenType.Pen, color = 0xFF000000, size = 8f, pressureSensitive = true)
    val inputs = MutableStrokeInputBatch()
        .add(InputToolType.STYLUS, x = x0, y = y0, elapsedTimeMillis = 0L, pressure = 0.5f)
        .add(InputToolType.STYLUS, x = x1, y = y1, elapsedTimeMillis = 16L, pressure = 0.5f)
    return Stroke(PenBrushes.brushFor(pen), inputs)
}
