package org.samesame.notes.core.data.repository

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Which notes an editor has open in this process: [NoteRepository.openContent] opens, a flush with `close = true`
 * closes. Sync holds remote changes of an open note until it closes, so the editor never saves over them.
 */
@Singleton
class EditorSessions @Inject constructor() {
    private val open = ConcurrentHashMap<String, Int>()
    private val _closed = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val closed: SharedFlow<String> = _closed.asSharedFlow()

    fun opened(id: String) {
        open.merge(id, 1, Int::plus)
    }

    fun closed(id: String) {
        val left = open.computeIfPresent(id) { _, n -> if (n <= 1) null else n - 1 }
        if (left == null) _closed.tryEmit(id)
    }

    fun isOpen(id: String): Boolean = open.containsKey(id)
}
