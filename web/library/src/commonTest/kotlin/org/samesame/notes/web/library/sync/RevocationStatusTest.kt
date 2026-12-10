package org.samesame.notes.web.library.sync

import org.samesame.notes.sync.api.SyncStatus
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RevocationStatusTest {

    @Test
    fun onlyARemovalCountsAsRevocation() {
        assertTrue(isRevocationStatus(SyncStatus.Error("removed", "DEVICE_REVOKED", recoverable = false)))
        assertFalse(isRevocationStatus(SyncStatus.Error("rollback", "ROLLBACK_DETECTED", recoverable = false)))
        assertFalse(isRevocationStatus(SyncStatus.Error("later", "SERVER_ERROR", recoverable = true)))
        assertFalse(isRevocationStatus(SyncStatus.Off))
    }
}
