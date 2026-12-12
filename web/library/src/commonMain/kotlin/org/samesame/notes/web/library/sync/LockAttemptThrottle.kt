package org.samesame.notes.web.library.sync

import kotlin.time.TimeSource

/** Too many wrong lock passwords in this tab: the next try is allowed after [remainingMs]. */
class LockAttemptsExceededException(val remainingMs: Long) :
    Exception("Too many wrong lock passwords. Try again in ${(remainingMs + 999) / 1000} s.")

/**
 * Slows down lock-password guessing in the browser with the phone's schedule (`AttemptLimiter`): five free tries, then
 * a 30 s wait that doubles with every further wrong password, up to an hour; a correct password resets it.
 *
 * It lives in memory (per tab). The real protection against offline guessing is the PBKDF2 cost of the wrap, since
 * whoever holds the sync vault key already has the wrapped config; this keeps the UI from being a free guessing oracle.
 */
class LockAttemptThrottle(private val nowMs: () -> Long = monotonicMs()) {
    private var failures = 0
    private var lockedUntil = 0L

    /** @throws LockAttemptsExceededException while a wait is running. */
    fun checkAllowed() {
        val remaining = lockedUntil - nowMs()
        if (remaining > 0) throw LockAttemptsExceededException(remaining)
    }

    fun recordFailure() {
        failures++
        if (failures > FREE_ATTEMPTS) {
            val doublings = (failures - FREE_ATTEMPTS - 1).coerceAtMost(MAX_DOUBLINGS)
            val wait = (FIRST_LOCKOUT_MS shl doublings).coerceAtMost(MAX_LOCKOUT_MS)
            lockedUntil = nowMs() + wait
        }
    }

    fun recordSuccess() {
        failures = 0
        lockedUntil = 0L
    }

    companion object {
        const val FREE_ATTEMPTS = 5
        const val FIRST_LOCKOUT_MS = 30_000L
        const val MAX_LOCKOUT_MS = 60 * 60_000L
        private const val MAX_DOUBLINGS = 20

        private fun monotonicMs(): () -> Long {
            val start = TimeSource.Monotonic.markNow()
            return { start.elapsedNow().inWholeMilliseconds }
        }
    }
}
