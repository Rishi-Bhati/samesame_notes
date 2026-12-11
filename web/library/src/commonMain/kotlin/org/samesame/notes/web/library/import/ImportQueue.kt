package org.samesame.notes.web.library.import

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Runs file imports one batch at a time (WEB-8, QA-7 MAJOR-1). The web viewer has a single password-prompt slot,
 * so two imports running together could overwrite each other's prompt and leave one waiting forever; queued
 * batches start only after the previous one (including its password dialog) has finished.
 *
 * [pending] counts batches queued or running, so the "Importing…" label stays on until the last one ends.
 */
class ImportQueue {
    private val mutex = Mutex()
    private val _pending = MutableStateFlow(0)
    val pending: StateFlow<Int> = _pending.asStateFlow()

    suspend fun <T> run(block: suspend () -> T): T {
        _pending.update { it + 1 }
        try {
            return mutex.withLock { block() }
        } finally {
            _pending.update { it - 1 }
        }
    }
}
