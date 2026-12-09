package org.samesame.notes.sync.records

import kotlinx.serialization.Serializable

/**
 * Hybrid Logical Clock timestamp (wall-clock milliseconds + monotonic logical counter + stable node id).
 * Total order: [wallMs], then [logical], then [nodeId].
 */
@Serializable
data class Hlc(
    val wallMs: Long,
    val logical: Int = 0,
    val nodeId: String = "",
) : Comparable<Hlc> {
    override fun compareTo(other: Hlc): Int {
        val w = wallMs.compareTo(other.wallMs)
        if (w != 0) return w
        val l = logical.compareTo(other.logical)
        if (l != 0) return l
        return nodeId.compareTo(other.nodeId)
    }

    companion object {
        val ZERO = Hlc(0L, 0, "")
    }
}

/**
 * Local HLC generator. Pass a deterministic [nowMs] in tests; callers on real platforms pass their wall clock.
 */
class HlcClock(
    val nodeId: String,
    private val nowMs: () -> Long,
    initial: Hlc = Hlc.ZERO,
) {
    private var lastWallMs: Long = initial.wallMs
    private var lastLogical: Int = initial.logical

    fun current(): Hlc = Hlc(lastWallMs, lastLogical, nodeId)

    /** Advances the clock for a local write. */
    fun tick(): Hlc {
        val now = nowMs()
        if (now > lastWallMs) {
            lastWallMs = now
            lastLogical = 0
        } else {
            lastLogical += 1
        }
        return Hlc(lastWallMs, lastLogical, nodeId)
    }

    /** Advances the clock upon observing a remote timestamp [remote]. */
    fun receive(remote: Hlc): Hlc {
        val now = nowMs()
        val maxWall = maxOf(now, lastWallMs, remote.wallMs)
        lastLogical = when {
            maxWall == lastWallMs && maxWall == remote.wallMs -> maxOf(lastLogical, remote.logical) + 1
            maxWall == lastWallMs -> lastLogical + 1
            maxWall == remote.wallMs -> remote.logical + 1
            else -> 0
        }
        lastWallMs = maxWall
        return Hlc(lastWallMs, lastLogical, nodeId)
    }
}

/**
 * A single field stamped with an [Hlc] for last-writer-wins merging.
 * Equal-HLC ties are broken deterministically by [tieBreakKey] so [merge] is always commutative, associative and idempotent.
 */
@Serializable
data class LwwField<T>(
    val value: T,
    val hlc: Hlc,
) {
    fun merge(other: LwwField<T>, tieBreakKey: (T) -> String = { it.toString() }): LwwField<T> {
        val cmp = hlc.compareTo(other.hlc)
        if (cmp > 0) return this
        if (cmp < 0) return other
        if (value == other.value) return this
        return if (tieBreakKey(value) >= tieBreakKey(other.value)) this else other
    }
}
