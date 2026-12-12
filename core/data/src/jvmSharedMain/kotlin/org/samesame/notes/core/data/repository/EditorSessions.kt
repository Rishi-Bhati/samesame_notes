package org.samesame.notes.core.data.repository

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.samesame.notes.core.data.sync.OpenNoteLiveBridge
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Which notes an editor has open in this process: [NoteRepository.openContent] opens, a flush with `close = true`
 * closes. Open editors also register an [OpenNoteLiveBridge] so live sync can reload or merge remote changes in place;
 * editors without a bridge defer remote changes until close.
 */
@Singleton
class EditorSessions @Inject constructor() {
    private val open = ConcurrentHashMap<String, Int>()
    private val bridges = ConcurrentHashMap<String, OpenNoteLiveBridge>()
    private val _closed = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val closed: SharedFlow<String> = _closed.asSharedFlow()

    fun opened(id: String) {
        open.merge(id, 1, Int::plus)
    }

    fun closed(id: String) {
        val left = open.computeIfPresent(id) { _, n -> if (n <= 1) null else n - 1 }
        if (left == null) {
            bridges.remove(id)
            _closed.tryEmit(id)
        }
    }

    fun isOpen(id: String): Boolean = open.containsKey(id)

    fun attachBridge(id: String, bridge: OpenNoteLiveBridge) {
        bridges[id] = bridge
    }

    fun detachBridge(id: String, bridge: OpenNoteLiveBridge) {
        bridges.remove(id, bridge)
    }

    fun liveBridge(id: String): OpenNoteLiveBridge? = bridges[id]
}
