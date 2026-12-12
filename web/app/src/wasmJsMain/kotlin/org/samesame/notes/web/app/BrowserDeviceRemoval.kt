package org.samesame.notes.web.app

import org.samesame.notes.sync.api.KeyStore
import org.samesame.notes.sync.cloud.SameSameCloudTransport
import org.samesame.notes.sync.core.setup.DeviceRemoval

private fun deviceRemoval(keyStore: KeyStore) = DeviceRemoval(
    keyStore = keyStore,
    createTransport = { session, scratch ->
        SameSameCloudTransport(
            serverUrl = session.serverUrl,
            keyStore = scratch,
            defaultAccountId = session.accountId,
        )
    },
)

/**
 * Sign out / Unpair: asks the server to remove this browser before the session is forgotten. Call it BEFORE clearing
 * the session. Never throws and gives up after a few seconds; when offline the removal is queued in the key store and
 * [retryPendingBrowserRemoval] runs it on the next visit.
 */
internal suspend fun removeBrowserFromServer(keyStore: KeyStore) {
    val session = runCatching { keyStore.loadSession() }.getOrNull() ?: return
    deviceRemoval(keyStore).removeOrQueue(session)
}

/** Runs a removal that was queued while offline. Safe to call on every start. */
internal suspend fun retryPendingBrowserRemoval(keyStore: KeyStore) {
    runCatching { deviceRemoval(keyStore).retryPending() }
}
