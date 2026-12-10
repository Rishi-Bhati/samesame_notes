package org.samesame.notes.web.library.sync

import org.samesame.notes.sync.api.SyncStatus

/**
 * True when the engine reports that this browser was removed, which wipes the local copy. A rollback alarm
 * (`ROLLBACK_DETECTED`) also stops sync for good, but it distrusts the server, not this browser: nothing is wiped.
 */
fun isRevocationStatus(status: SyncStatus): Boolean =
    status is SyncStatus.Error && !status.recoverable && status.code != "ROLLBACK_DETECTED"
