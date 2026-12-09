package org.samesame.notes.core.data.backup

import kotlinx.coroutines.flow.first
import org.samesame.notes.core.backupcrypto.BackupPasswordPolicy
import org.samesame.notes.core.data.repository.AppSettingsRepository
import org.samesame.notes.core.data.repository.LockRepository

/**
 * "Use my locked-notes password" (cloud-and-web.md 9a): while that choice is on, a new locked-notes password also
 * rewraps the backup key (only the small `key.json` changes). A new password that fails the backup rule (10+
 * characters and a strength check, the lock rule allows 6) cannot protect a backup: the old wrap stays, the choice is
 * switched off and [org.samesame.notes.core.model.AppSettings.backupLockPasswordLapsed] tells the Backup page.
 * Wired around the lock repository in the composition root.
 */
class BackupKeyFollowsLockPassword(
    private val delegate: LockRepository,
    private val encryption: BackupEncryption,
    private val settings: AppSettingsRepository,
    private val onKeyFileChanged: suspend () -> Unit = {},
) : LockRepository by delegate {
    override suspend fun changePassword(old: CharArray, new: CharArray) {
        delegate.changePassword(old, new)
        val s = settings.settings.first()
        if (!s.backupUsesLockPassword) return
        if (BackupPasswordPolicy.isAcceptable(new)) {
            runCatching { encryption.setPassword(new) }.onSuccess { onKeyFileChanged() }
        } else {
            settings.update { it.copy(backupUsesLockPassword = false, backupLockPasswordLapsed = true) }
        }
    }
}
