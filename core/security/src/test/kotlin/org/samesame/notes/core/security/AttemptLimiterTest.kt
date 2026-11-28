package org.samesame.notes.core.security

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException

/** Lockout cannot be skipped by moving the wall clock forward, rebooting, or failing the write. */
class AttemptLimiterTest {
    private class MemoryStorage : LockConfigStorage {
        var bytes: ByteArray? = null
        var failWrites = false
        override fun read() = bytes
        override fun write(bytes: ByteArray) {
            if (failWrites) throw IOException("disk full")
            this.bytes = bytes
        }
    }

    private class Clocks(var wall: Long = 1_700_000_000_000L, var mono: Long = 100_000L, var boot: Long = 7L)

    private fun limiter(storage: MemoryStorage, c: Clocks) =
        AttemptLimiter(storage, elapsed = { c.mono }, bootId = { c.boot }, clock = { c.wall })

    private fun lockOut(l: AttemptLimiter) = repeat(AttemptLimiter.FREE_ATTEMPTS) { l.recordFailure() }

    @Test fun wallClockForwardDoesNotEndLockout() {
        val s = MemoryStorage()
        val c = Clocks()
        lockOut(limiter(s, c))
        c.wall += 24 * 3_600_000L // the attacker sets the clock a day ahead
        val e = assertThrows(LockedOutException::class.java) { limiter(s, c).checkAllowed() }
        assertThat(e.remainingMs).isEqualTo(AttemptLimiter.FIRST_LOCKOUT_MS)
    }

    @Test fun lockoutEndsWhenRealTimePasses() {
        val s = MemoryStorage()
        val c = Clocks()
        lockOut(limiter(s, c))
        c.mono += AttemptLimiter.FIRST_LOCKOUT_MS
        c.wall += AttemptLimiter.FIRST_LOCKOUT_MS
        assertThat(limiter(s, c).remainingMs()).isEqualTo(0L)
    }

    @Test fun rebootRestartsTheFullLockout() {
        val s = MemoryStorage()
        val c = Clocks()
        lockOut(limiter(s, c))
        c.mono += AttemptLimiter.FIRST_LOCKOUT_MS - 1_000L
        c.wall += AttemptLimiter.FIRST_LOCKOUT_MS - 1_000L
        // Reboot: new boot id, monotonic clock restarted (even if it happens to be larger than before).
        c.boot = 8L
        c.mono = 500_000L
        c.wall += 24 * 3_600_000L
        assertThat(limiter(s, c).remainingMs()).isEqualTo(AttemptLimiter.FIRST_LOCKOUT_MS)
        // And it then runs down normally in the new boot.
        c.mono += 10_000L
        c.wall += 10_000L
        assertThat(limiter(s, c).remainingMs()).isEqualTo(AttemptLimiter.FIRST_LOCKOUT_MS - 10_000L)
    }

    @Test fun monotonicClockGoingBackwardsWithoutBootIdRestartsLockout() {
        val s = MemoryStorage()
        val c = Clocks(boot = -1L)
        lockOut(limiter(s, c))
        c.mono = 1_000L
        c.wall += 24 * 3_600_000L
        assertThat(limiter(s, c).remainingMs()).isEqualTo(AttemptLimiter.FIRST_LOCKOUT_MS)
    }

    @Test fun wallClockBackwardsDoesNotShortenIt() {
        val s = MemoryStorage()
        val c = Clocks()
        lockOut(limiter(s, c))
        c.mono += 10_000L
        c.wall -= 3_600_000L
        assertThat(limiter(s, c).remainingMs()).isEqualTo(AttemptLimiter.FIRST_LOCKOUT_MS)
    }

    @Test fun legacyFileStillLoadsAndIsAnchored() {
        val s = MemoryStorage()
        val c = Clocks()
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use {
            it.writeInt(0x5353_4154)
            it.writeInt(AttemptLimiter.FREE_ATTEMPTS)
            it.writeLong(c.wall - 10_000L)
        }
        s.bytes = out.toByteArray()
        val l = limiter(s, c)
        assertThat(l.remainingMs()).isEqualTo(AttemptLimiter.FIRST_LOCKOUT_MS - 10_000L)
        // From now on the wall clock cannot be used to skip it.
        c.wall += 24 * 3_600_000L
        assertThat(limiter(s, c).remainingMs()).isEqualTo(AttemptLimiter.FIRST_LOCKOUT_MS - 10_000L)
    }

    @Test fun unwritableStateFailsClosedUntilItCanBeSaved() {
        val s = MemoryStorage()
        val c = Clocks()
        val l = limiter(s, c)
        s.failWrites = true
        l.recordFailure() // below the free attempts, but it could not be persisted
        assertThrows(LockedOutException::class.java) { l.checkAllowed() }
        s.failWrites = false
        l.checkAllowed() // the retry saved it and the count (1) is still below the free attempts
        assertThat(limiter(s, c).remainingMs()).isEqualTo(0L)
    }

    @Test fun inMemoryFailuresStillCountWhenWritesFail() {
        val s = MemoryStorage()
        val c = Clocks()
        s.failWrites = true
        val l = limiter(s, c)
        lockOut(l)
        assertThat(l.remainingMs()).isAtLeast(AttemptLimiter.FIRST_LOCKOUT_MS)
    }
}
