package org.samesame.notes.core.security

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.GeneralSecurityException

/** Too many wrong passwords: no attempt is allowed for [remainingMs] more milliseconds. */
class LockedOutException(val remainingMs: Long) : GeneralSecurityException("Too many attempts; retry in $remainingMs ms")

/**
 * Throttles password guesses, persisted in [storage] so killing the app does not reset it.
 *
 * The first [FREE_ATTEMPTS] wrong passwords cost nothing; then each wrong password locks the vault for
 * [FIRST_LOCKOUT_MS], doubling with every further failure up to [MAX_LOCKOUT_MS]. A correct password resets
 * the count.
 *
 * Time is measured with two clocks so neither can be used to skip a lockout:
 * - [elapsed] is a monotonic clock that keeps counting in sleep (Android: `SystemClock.elapsedRealtime`). It is the
 *   authority: moving the wall clock forward does not shorten the lockout.
 * - [clock] is the wall clock, kept as a cross-check (the lockout is the larger of the two remainders, the wall
 *   one capped at one full lockout, so a backwards wall change restarts it instead of extending it indefinitely).
 * - [bootId] (Android: `Settings.Global.BOOT_COUNT`, or -1 when unknown) detects a reboot, which resets [elapsed].
 *   A changed boot id, or an [elapsed] that went backwards, restarts the whole current lockout (fail closed).
 *
 * If a failure cannot be written to [storage] it is still counted in memory, and further attempts are refused (with
 * at least [FIRST_LOCKOUT_MS]) until a retry of the write succeeds, so filling the disk does not buy free guesses
 * across a process restart.
 */
class AttemptLimiter(
    private val storage: LockConfigStorage,
    private val elapsed: () -> Long = { System.nanoTime() / 1_000_000L },
    private val bootId: () -> Long = { -1L },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var failures = 0
    private var lastFailureAt = 0L
    private var lastFailureElapsed = NO_ANCHOR
    private var lastBootId = -1L
    private var loaded = false

    /** The last failure could not be persisted; retried before the next attempt. */
    private var unsaved = false

    /** @throws LockedOutException while a lockout is running. */
    @Synchronized
    fun checkAllowed() {
        load()
        val remaining = remainingMs()
        if (remaining > 0) throw LockedOutException(remaining)
    }

    @Synchronized
    fun recordFailure() {
        load()
        failures = (failures + 1).coerceAtMost(MAX_COUNTED_FAILURES)
        lastFailureAt = clock()
        lastFailureElapsed = elapsed()
        lastBootId = bootId()
        unsaved = !save()
    }

    @Synchronized
    fun recordSuccess() {
        load()
        if (failures == 0 && !unsaved) return
        failures = 0
        lastFailureAt = 0L
        lastFailureElapsed = NO_ANCHOR
        // A failed write here is harmless: the stale (stricter) count stays on disk.
        unsaved = false
        save()
    }

    /** Milliseconds until the next attempt is allowed (0 = now). */
    @Synchronized
    fun remainingMs(): Long {
        load()
        if (unsaved && save()) unsaved = false
        val lockout = lockoutFor(failures)
        val unsavedFloor = if (unsaved) FIRST_LOCKOUT_MS else 0L
        if (lockout == 0L) return unsavedFloor
        val now = clock()
        val elapsedNow = elapsed()
        val bootNow = bootId()
        val rebooted = lastBootId != -1L && bootNow != -1L && lastBootId != bootNow
        when {
            lastFailureElapsed == NO_ANCHOR -> {
                // A file from before the monotonic anchor existed: anchor it so that what is left by the wall clock
                // (never more than a full lockout) is counted from here on.
                val wallRemaining = (lastFailureAt + lockout - now).coerceIn(0L, lockout)
                lastFailureElapsed = elapsedNow - (lockout - wallRemaining)
                lastBootId = bootNow
                save()
            }
            rebooted || elapsedNow < lastFailureElapsed -> {
                // Rebooted (the monotonic clock restarted) or it went backwards: count the whole lockout from now.
                lastFailureAt = now
                lastFailureElapsed = elapsedNow
                lastBootId = bootNow
                save()
            }
            lastBootId == -1L && bootNow != -1L -> {
                lastBootId = bootNow
                save()
            }
        }
        val byElapsed = lastFailureElapsed + lockout - elapsedNow
        val byWall = (lastFailureAt + lockout - now).coerceAtMost(lockout)
        return maxOf(byElapsed, byWall, unsavedFloor).coerceAtLeast(0L)
    }

    private fun load() {
        if (loaded) return
        loaded = true
        val bytes = runCatching { storage.read() }.getOrNull() ?: return
        runCatching {
            DataInputStream(ByteArrayInputStream(bytes)).use { i ->
                val magic = i.readInt()
                if (magic != MAGIC && magic != MAGIC_V2) return
                failures = i.readInt().coerceIn(0, MAX_COUNTED_FAILURES)
                lastFailureAt = i.readLong()
                if (magic == MAGIC_V2) {
                    lastFailureElapsed = i.readLong()
                    lastBootId = i.readLong()
                }
            }
        }
    }

    /** @return false when the state could not be written. */
    private fun save(): Boolean {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { o ->
            o.writeInt(MAGIC_V2)
            o.writeInt(failures)
            o.writeLong(lastFailureAt)
            o.writeLong(lastFailureElapsed)
            o.writeLong(lastBootId)
        }
        return runCatching { storage.write(out.toByteArray()) }.isSuccess
    }

    companion object {
        const val FREE_ATTEMPTS = 5
        const val FIRST_LOCKOUT_MS = 30_000L
        const val MAX_LOCKOUT_MS = 60 * 60_000L
        private const val MAX_COUNTED_FAILURES = 1_000
        private const val MAGIC = 0x5353_4154 // "SSAT": v1, wall clock only
        private const val MAGIC_V2 = 0x5353_4132 // "SSA2": adds the elapsed-realtime anchor and boot id
        private const val NO_ANCHOR = Long.MIN_VALUE

        /** Lockout after [failures] consecutive wrong passwords. */
        fun lockoutFor(failures: Int): Long {
            if (failures < FREE_ATTEMPTS) return 0L
            val doublings = (failures - FREE_ATTEMPTS).coerceAtMost(20)
            return (FIRST_LOCKOUT_MS shl doublings).coerceAtMost(MAX_LOCKOUT_MS)
        }
    }
}
