package org.samesame.notes.sync.core.outbox

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.samesame.notes.sync.api.EncryptedPayload
import org.samesame.notes.sync.records.NoteRecords
import kotlin.math.min

/**
 * Queued encrypted update persisted in the local outbox until acknowledged by the server.
 * Every item carries a stable [idempotencyKey] (and [updateId] for note updates) so retries never duplicate writes.
 */
@Serializable
sealed interface OutboxItem {
    val idempotencyKey: String
    val attempts: Int
    val nextRetryAtMs: Long
    val createdAtMs: Long

    fun withRetry(attempts: Int, nextRetryAtMs: Long): OutboxItem

    @Serializable
    @SerialName("catalog_push")
    data class CatalogPush(
        override val idempotencyKey: String,
        val recordId: String,
        val payload: EncryptedPayload,
        val hlc: String,
        val deleted: Boolean = false,
        val expectedSeq: Long? = null,
        override val attempts: Int = 0,
        override val nextRetryAtMs: Long = 0L,
        override val createdAtMs: Long = 0L,
    ) : OutboxItem {
        override fun withRetry(attempts: Int, nextRetryAtMs: Long): OutboxItem =
            copy(attempts = attempts, nextRetryAtMs = nextRetryAtMs)
    }

    @Serializable
    @SerialName("note_update_push")
    data class NoteUpdatePush(
        override val idempotencyKey: String,
        val noteId: String,
        val updateId: String,
        val payload: EncryptedPayload,
        val expectedBaseSeq: Long? = null,
        override val attempts: Int = 0,
        override val nextRetryAtMs: Long = 0L,
        override val createdAtMs: Long = 0L,
    ) : OutboxItem {
        override fun withRetry(attempts: Int, nextRetryAtMs: Long): OutboxItem =
            copy(attempts = attempts, nextRetryAtMs = nextRetryAtMs)
    }
}

/**
 * Exponential retry backoff with optional deterministic jitter supplier for tests.
 */
class RetryBackoff(
    val initialDelayMs: Long = 1_000L,
    val maxDelayMs: Long = 60_000L,
    val multiplier: Double = 2.0,
    private val jitterFraction: Double = 0.0,
    private val randomUnit: () -> Double = { 0.0 },
) {
    fun delayForAttempt(attempt: Int): Long {
        if (attempt <= 0) return initialDelayMs
        var delay = initialDelayMs.toDouble()
        repeat(min(attempt - 1, 20)) {
            delay = min(delay * multiplier, maxDelayMs.toDouble())
        }
        val capped = min(delay, maxDelayMs.toDouble())
        val jitter = if (jitterFraction > 0.0) capped * jitterFraction * randomUnit().coerceIn(0.0, 1.0) else 0.0
        return min((capped + jitter).toLong(), maxDelayMs)
    }
}

/**
 * Persisted sync state: server cursors, outbox queue, and last-synced note snapshots
 * (used both as the diff base for save sync and as the common ancestor for three-way text merge).
 */
@Serializable
data class SyncStateSnapshot(
    val vaultCursor: Long = 0L,
    val noteCursors: Map<String, Long> = emptyMap(),
    /** Highest server sequence number seen per note, used to reject rollback/replay snapshots (K3). */
    val highestSeenSeq: Map<String, Long> = emptyMap(),
    /** Last vault epoch for which key rotation was applied (K4). */
    val lastRotatedEpoch: Long = 0L,
    val lastSyncedNotes: Map<String, NoteRecords> = emptyMap(),
    val outbox: List<OutboxItem> = emptyList(),
    val lastSyncedAtMs: Long = 0L,
    /**
     * Position in the server's note change feed (SYNC-LIVE). Null until the first full pull with the feed; after it,
     * catch-up pulls only the notes the feed lists.
     */
    val noteHeadsCursor: Long? = null,
) {
    companion object {
        val JsonCodec: Json = Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
            classDiscriminator = "kind"
        }
    }
}

/** Persistence seam for [SyncStateSnapshot]. */
interface SyncStateStore {
    suspend fun load(): SyncStateSnapshot
    suspend fun save(state: SyncStateSnapshot)
    suspend fun clear()
}

class InMemorySyncStateStore(initial: SyncStateSnapshot = SyncStateSnapshot()) : SyncStateStore {
    private var state: SyncStateSnapshot = initial

    override suspend fun load(): SyncStateSnapshot = state

    override suspend fun save(state: SyncStateSnapshot) {
        this.state = state
    }

    override suspend fun clear() {
        state = SyncStateSnapshot()
    }
}
