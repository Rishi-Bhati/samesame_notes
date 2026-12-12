package org.samesame.notes.sync.core.setup

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.KeyStore
import org.samesame.notes.sync.api.SyncTransport
import org.samesame.notes.sync.api.SyncTransportException
import org.samesame.notes.sync.core.InMemoryKeyStore

/**
 * Removes this device from the server when the user signs out or turns sync off, so the server stops listing it and
 * stops counting it against the quota. Never throws and never waits long: when the server can't be reached the
 * removal is queued in [keyStore] ([KeyStore.savePendingDeviceRemoval]) and [retryPending] runs it the next time the
 * app is online. The queued session can only remove its own device.
 *
 * @param createTransport makes a transport that reads and refreshes its tokens from the given [KeyStore].
 */
class DeviceRemoval(
    private val keyStore: KeyStore,
    private val createTransport: (session: AuthSession, keyStore: KeyStore) -> SyncTransport,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) {
    /**
     * Asks the server to remove [session]'s device. Returns true when it is gone (or the server no longer knows it),
     * false when the server couldn't be reached: then the removal is queued for [retryPending].
     */
    suspend fun removeOrQueue(session: AuthSession): Boolean {
        if (attempt(session)) return true
        runCatching { keyStore.savePendingDeviceRemoval(session) }
        return false
    }

    /** Runs a queued removal. Returns true when nothing is left in the queue afterwards. */
    suspend fun retryPending(): Boolean {
        val pending = runCatching { keyStore.loadPendingDeviceRemoval() }.getOrNull() ?: return true
        if (!attempt(pending)) return false
        runCatching { keyStore.clearPendingDeviceRemoval() }
        return true
    }

    /** True when the removal is settled: it worked, or retrying can't help (the server doesn't know the device). */
    private suspend fun attempt(session: AuthSession): Boolean {
        // The transport keeps its refreshed tokens in a private copy, so a queued session is never touched.
        val scratch = InMemoryKeyStore().also { it.saveSession(session) }
        val transport = try {
            createTransport(session, scratch)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return false
        }
        return try {
            val done = withTimeoutOrNull(timeoutMs) {
                transport.revokeDevice(session.deviceId)
                true
            }
            done == true
        } catch (e: CancellationException) {
            throw e
        } catch (e: SyncTransportException) {
            isSettled(e)
        } catch (e: Exception) {
            false
        } finally {
            runCatching { transport.disconnect() }
        }
    }

    private fun isSettled(e: SyncTransportException): Boolean {
        if (e.errorCode == "ALREADY_REVOKED") return true
        if (e.isTransient) return false
        // 401/403/404/410: the device or its vault is gone or the token is dead for good; nothing more to remove.
        return e.httpStatus in SETTLED_STATUSES
    }

    private companion object {
        const val DEFAULT_TIMEOUT_MS = 6_000L
        val SETTLED_STATUSES = setOf(401, 403, 404, 410)
    }
}
