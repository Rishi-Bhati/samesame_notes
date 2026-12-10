package org.samesame.notes.web.library.sync

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.samesame.notes.web.storage.BlobStore

/**
 * Wipes everything the browser kept for a sync vault: the synced-note projection (catalog, `notes/<id>.json`,
 * decrypted `blobs/<blobId>`, `state.json`), the passkey enrolment and the wrapped keys in IndexedDB.
 *
 * Runs in [NonCancellable] on purpose. WEB-2's wipe was launched from the very coroutine that reported
 * the revocation and cancelled it, so every `suspend` delete threw `CancellationException` and the
 * files stayed on disk (E2E-2, 2026-12-11). Imported local notes (`notes/`, `catalog.json`) stay.
 *
 * @param clearPasskey removes the passkey/PRF enrolment record; run before [clearKeys] so it does not
 *   recreate the IndexedDB database right after the key store deleted it.
 * @param clearKeys wipes the browser key store (vault key, session, wrapped note keys, IndexedDB stores).
 * @return true when nothing is left under `sync/`.
 */
suspend fun wipeBrowserSyncData(
    store: BlobStore,
    syncStore: WebSyncLocalStore,
    stateStore: BlobSyncStateStore,
    clearPasskey: suspend () -> Unit = {},
    clearKeys: suspend () -> Unit = {},
): Boolean = withContext(NonCancellable) {
    // 1. Drop the in-memory projection first: the viewer sees the synced notes disappear and closes the
    //    open note immediately, even if a later file delete fails.
    swallow { syncStore.clearAll() }
    swallow { stateStore.clear() }
    // 2. Keys last: nothing may be able to decrypt the vault afterwards.
    swallow { clearPasskey() }
    swallow { clearKeys() }
    // 3. Final sweep, whatever happened above.
    swallow { store.deleteAllUnder(SYNC_KEY_PREFIX) }
    store.list(SYNC_KEY_PREFIX).isEmpty()
}

/**
 * A failed step must not skip the next one (a failing IndexedDB delete, for example, still has to be
 * followed by the file sweep). Cancellation cannot reach this block: the caller runs in [NonCancellable].
 */
private suspend fun swallow(block: suspend () -> Unit) {
    try {
        block()
    } catch (e: Throwable) {
        // Best effort; the final sweep + verify below reports what survived.
    }
}
