package org.samesame.notes.sync.api

/**
 * High-level sync engine status exposed to UI and background schedulers as a `StateFlow<SyncStatus>`.
 */
sealed interface SyncStatus {
    /** Sync is disabled or not yet configured. */
    data object Off : SyncStatus

    /** Pairing or initial key bootstrap is in progress. */
    data object Pairing : SyncStatus

    /** Actively pushing outbox updates or pulling remote changes. */
    data class Syncing(val pendingUpdates: Int = 0) : SyncStatus

    /** All queued local changes are pushed and remote cursors are caught up. */
    data class UpToDate(val lastSyncedAtMs: Long) : SyncStatus

    /** Transport is unreachable; local edits remain queued in the outbox. */
    data class Offline(val pendingUpdates: Int = 0) : SyncStatus

    /** Non-transient error (e.g. revoked device, incompatible client version, key mismatch). */
    data class Error(
        val message: String,
        val code: String? = null,
        val recoverable: Boolean = true,
    ) : SyncStatus
}
