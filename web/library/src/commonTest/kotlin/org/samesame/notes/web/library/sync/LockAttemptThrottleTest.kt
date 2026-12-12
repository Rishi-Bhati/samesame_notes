package org.samesame.notes.web.library.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class LockAttemptThrottleTest {
    @Test
    fun fiveFreeTriesThenDoublingWaits() {
        var now = 0L
        val t = LockAttemptThrottle { now }
        repeat(5) { t.checkAllowed(); t.recordFailure() }
        t.checkAllowed() // the 6th try is still allowed
        t.recordFailure()
        assertEquals(30_000L, assertFailsWith<LockAttemptsExceededException> { t.checkAllowed() }.remainingMs)
        now += 30_000L
        t.checkAllowed()
        t.recordFailure()
        assertEquals(60_000L, assertFailsWith<LockAttemptsExceededException> { t.checkAllowed() }.remainingMs)
    }

    @Test
    fun successResetsAndWaitIsCapped() {
        var now = 0L
        val t = LockAttemptThrottle { now }
        repeat(40) { t.recordFailure() }
        assertEquals(LockAttemptThrottle.MAX_LOCKOUT_MS, assertFailsWith<LockAttemptsExceededException> { t.checkAllowed() }.remainingMs)
        t.recordSuccess()
        t.checkAllowed()
    }
}
