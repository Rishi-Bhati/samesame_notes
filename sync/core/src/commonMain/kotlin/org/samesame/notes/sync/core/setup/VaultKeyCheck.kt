package org.samesame.notes.sync.core.setup

import org.samesame.notes.sync.api.SyncTransport
import org.samesame.notes.sync.core.crypto.SyncCrypto
import org.samesame.notes.sync.core.rotation.VaultKeyChain

/** Checks that a vault key (from recovery words or a QR) really opens a vault before anything is kept. */
object VaultKeyCheck {
    /**
     * True when [vaultKey] decrypts the vault's first catalog record (or the vault is still empty). The record may be
     * sealed with a later rotated key, which the rotation chain reaches from [vaultKey] (SEC-3 K4b).
     *
     * @throws Exception when the server can't be asked (offline, auth); callers decide whether that is fatal.
     */
    suspend fun opensVault(transport: SyncTransport, vaultKey: ByteArray): Boolean {
        val rec = transport.pullCatalog(cursor = 0, limit = 1).records.firstOrNull() ?: return true
        val chain = runCatching { transport.listVaultKeyRotations(sinceEpoch = 0L) }.getOrDefault(emptyList())
        val candidates = listOf(vaultKey) + VaultKeyChain.resolve(chain, listOf(vaultKey)).keysByEpoch.values
        return candidates.any { key ->
            runCatching {
                SyncCrypto.decryptJsonStringWithFallback(
                    SyncCrypto.deriveCatalogKey(key),
                    rec.payload,
                    primaryAad = SyncCrypto.aadCatalogV2(rec.recordId),
                    legacyAad = rec.recordId,
                )
            }.isSuccess
        }
    }
}
