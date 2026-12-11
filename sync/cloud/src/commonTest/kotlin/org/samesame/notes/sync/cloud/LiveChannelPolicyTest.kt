package org.samesame.notes.sync.cloud

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** SYNC-LIVE: reconnect back-off of the vault socket and the heartbeat frame the server auto-answers. */
class LiveChannelPolicyTest {

    @Test
    fun backoffDoublesFromHalfASecondUpToThirtySeconds() {
        val waits = (0..8).map { reconnectDelayMs(it, 500L, 30_000L, random = 0.0) }
        assertEquals(listOf(500L, 1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L, 30_000L), waits)
    }

    @Test
    fun jitterAddsAtMostTwentyPercent() {
        assertEquals(600L, reconnectDelayMs(0, 500L, 30_000L, random = 1.0))
        assertEquals(36_000L, reconnectDelayMs(20, 500L, 30_000L, random = 1.0))
        for (r in listOf(0.0, 0.25, 0.5, 0.99)) {
            val d = reconnectDelayMs(3, 500L, 30_000L, r)
            assertTrue(d in 4_000L..4_800L, "wait $d for random $r")
        }
    }

    @Test
    fun hugeAttemptCountsDoNotOverflow() {
        assertEquals(30_000L, reconnectDelayMs(Int.MAX_VALUE, 500L, 30_000L, random = 0.0))
    }

    @Test
    fun heartbeatFrameIsTheExactTextTheServerAutoAnswers() {
        // Must match HEARTBEAT_REQUEST in cloud/worker/src/do/VaultDO.ts byte for byte, or every heartbeat wakes the DO.
        assertEquals("{\"type\":\"hb\"}", HEARTBEAT_FRAME)
    }
}
