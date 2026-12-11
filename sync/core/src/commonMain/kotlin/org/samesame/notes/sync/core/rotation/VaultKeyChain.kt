package org.samesame.notes.sync.core.rotation

import org.samesame.notes.sync.api.VaultKeyRotationRecord
import org.samesame.notes.sync.core.crypto.Encoding
import org.samesame.notes.sync.core.crypto.SyncCrypto

/**
 * The vault-key rotation chain (SEC-3 K4a/K4b), shared by Android, JVM and the web app.
 *
 * Each removal of a device makes exactly one rotation record for the new vault epoch (the server compare-and-sets on
 * the chain head). A record holds:
 * - `sealed`: the new key encrypted with the previous key (so every remaining device can move forward),
 * - `backSealed`: the previous key encrypted with the new key (so a device that only knows a newer key, e.g. paired
 *   after the rotation, can still read older data),
 * - `keyId`: a one-way HKDF tag of the new key, to recognise which link a held key belongs to.
 *
 * The vault's first key (epoch 0) is what the 24 recovery words encode. Because the chain is append-only and every
 * link can be followed forward, the old words keep unlocking the latest key; the S13 verifier stays derived from them.
 */
object VaultKeyChain {
    private const val INFO_KEY_ID: String = "vault-key-id"
    private const val INFO_SEAL: String = "vault-key-rotation"

    /** Hex tag of [key]; reveals nothing about the key (HKDF output, 16 bytes). */
    suspend fun keyId(key: ByteArray): String = Encoding.toHex(SyncCrypto.deriveSubkey(key, INFO_KEY_ID, 16))

    private fun aad(direction: String, epoch: Long, prevEpoch: Long, keyId: String): String =
        "${SyncCrypto.AAD_VERSION_V2}|vault-key|$direction|$epoch|$prevEpoch|$keyId"

    /** Builds the rotation from [prevKey] (the key of [prevEpoch]) to [newKey] for vault epoch [epoch]. */
    suspend fun seal(prevKey: ByteArray, newKey: ByteArray, epoch: Long, prevEpoch: Long): VaultKeyRotationRecord {
        require(epoch > prevEpoch) { "Rotation epoch must move forward" }
        val id = keyId(newKey)
        return VaultKeyRotationRecord(
            epoch = epoch,
            prevEpoch = prevEpoch,
            keyId = id,
            sealed = SyncCrypto.encryptJsonString(
                SyncCrypto.deriveSubkey(prevKey, INFO_SEAL),
                Encoding.toBase64Url(newKey),
                aad = aad("fwd", epoch, prevEpoch, id),
            ),
            backSealed = SyncCrypto.encryptJsonString(
                SyncCrypto.deriveSubkey(newKey, INFO_SEAL),
                Encoding.toBase64Url(prevKey),
                aad = aad("back", epoch, prevEpoch, id),
            ),
        )
    }

    private suspend fun openForward(record: VaultKeyRotationRecord, prevKey: ByteArray): ByteArray? = runCatching {
        val raw = SyncCrypto.decryptJsonString(
            SyncCrypto.deriveSubkey(prevKey, INFO_SEAL),
            record.sealed,
            aad = aad("fwd", record.epoch, record.prevEpoch, record.keyId),
        )
        Encoding.fromBase64Url(raw).takeIf { it.size == SyncCrypto.KEY_BYTES && keyId(it) == record.keyId }
    }.getOrNull()

    private suspend fun openBack(record: VaultKeyRotationRecord, newKey: ByteArray): ByteArray? = runCatching {
        val raw = SyncCrypto.decryptJsonString(
            SyncCrypto.deriveSubkey(newKey, INFO_SEAL),
            record.backSealed,
            aad = aad("back", record.epoch, record.prevEpoch, record.keyId),
        )
        Encoding.fromBase64Url(raw).takeIf { it.size == SyncCrypto.KEY_BYTES }
    }.getOrNull()

    /**
     * What a device can reach from the keys it holds.
     * @property keysByEpoch every reachable chain key; epoch 0 is the vault's first key (the recovery words).
     * @property headEpoch epoch of the newest record the server listed (0 when there is none).
     */
    data class Resolution(
        val keysByEpoch: Map<Long, ByteArray>,
        val headEpoch: Long,
    ) {
        /** Newest reachable key and its epoch, or null when nothing in the chain could be opened. */
        val newest: Pair<Long, ByteArray>? get() = keysByEpoch.maxByOrNull { it.key }?.toPair()
        val headKey: ByteArray? get() = keysByEpoch[headEpoch]
        val rootKey: ByteArray? get() = keysByEpoch[0L]
    }

    /**
     * Follows [records] (any order; the server lists them oldest first) forward and backward from [heldKeys].
     * A record whose key cannot be verified (wrong `keyId`, unknown sealing key, forged by the server) is ignored.
     */
    suspend fun resolve(records: List<VaultKeyRotationRecord>, heldKeys: List<ByteArray>): Resolution {
        val chain = records.sortedBy { it.epoch }.associateBy { it.epoch }
        val keys = HashMap<Long, ByteArray>()
        val heldIds = heldKeys.associateBy { keyId(it) }
        for (r in chain.values) {
            heldIds[r.keyId]?.let { keys[r.epoch] = it }
        }
        var progress = true
        while (progress) {
            progress = false
            for (r in chain.values) {
                if (keys[r.epoch] == null) {
                    // The previous key: known exactly, or (for the root / a link we can't place) try every held key.
                    val candidates = keys[r.prevEpoch]?.let { listOf(it) } ?: heldKeys
                    for (prev in candidates) {
                        val opened = openForward(r, prev) ?: continue
                        keys[r.epoch] = opened
                        if (keys[r.prevEpoch] == null &&
                            (r.prevEpoch == 0L || chain[r.prevEpoch]?.keyId == keyId(prev))
                        ) {
                            keys[r.prevEpoch] = prev
                        }
                        progress = true
                        break
                    }
                }
                val newKey = keys[r.epoch]
                if (newKey != null && keys[r.prevEpoch] == null) {
                    val prev = openBack(r, newKey)
                    val expected = chain[r.prevEpoch]?.keyId
                    if (prev != null && (r.prevEpoch == 0L || expected == keyId(prev))) {
                        keys[r.prevEpoch] = prev
                        progress = true
                    }
                }
            }
        }
        if (chain.isEmpty() && heldKeys.isNotEmpty()) {
            keys[0L] = heldKeys.first()
        }
        return Resolution(keysByEpoch = keys, headEpoch = chain.keys.maxOrNull() ?: 0L)
    }
}
