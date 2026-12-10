package org.samesame.notes.sync.android

import org.samesame.notes.platform.api.KeyVault
import org.samesame.notes.sync.core.setup.SecretSealer

/** Seals the sync key file with a device key ([KeyVault]: an Android Keystore AES-GCM key that never leaves the device). */
class KeyVaultSealer(private val vault: KeyVault) : SecretSealer {
    override fun seal(plain: ByteArray): ByteArray = vault.seal(plain)
    override fun open(sealed: ByteArray): ByteArray = vault.open(sealed)
}
