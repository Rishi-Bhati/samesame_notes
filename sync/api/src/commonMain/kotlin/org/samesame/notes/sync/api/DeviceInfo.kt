package org.samesame.notes.sync.api

import kotlinx.serialization.Serializable

/** Client platform identifier reported during pairing and shown in the device list. */
@Serializable
enum class SyncPlatform {
    ANDROID,
    DESKTOP,
    WEB,
    JVM_TEST,
    TS_TEST,
}

/** A paired device registered on the user's vault. */
@Serializable
data class DeviceInfo(
    val deviceId: String,
    val deviceName: String,
    val platform: SyncPlatform,
    val createdAtMs: Long,
    val lastSeenAtMs: Long,
    val revokedAtMs: Long? = null,
) {
    val isRevoked: Boolean get() = revokedAtMs != null
}

/** Active authenticated session for a paired device. */
@Serializable
data class AuthSession(
    val serverUrl: String,
    val accountId: String,
    val deviceId: String,
    val deviceToken: String,
    val refreshToken: String,
    val expiresAtMs: Long,
    val vaultEpoch: Long,
)

/** One-time pairing code issued by an existing paired device. */
@Serializable
data class PairingCode(
    val code: String,
    val expiresAtMs: Long,
)

/** Lifecycle status of an ephemeral browser pairing session relayed through the server. */
@Serializable
enum class BrowserPairingStatus {
    PENDING,
    APPROVED,
    EXPIRED,
    CLAIMED,
}

/** Newly created browser pairing session; [pollToken] stays private to the browser and is never placed in the QR. */
@Serializable
data class BrowserPairingSession(
    val sessionId: String,
    val pollToken: String,
    val expiresAtMs: Long,
)

/** Result returned to the approving phone after submitting the encrypted vault key. */
@Serializable
data class BrowserPairingApproval(
    val sessionId: String,
    val deviceId: String,
    val deviceName: String,
    val platform: SyncPlatform,
    val approvedAtMs: Long,
)

/** Poll result returned to the browser; encrypted key and [session] are populated only once when [status] is APPROVED. */
@Serializable
data class BrowserPairingPollResult(
    val sessionId: String,
    val status: BrowserPairingStatus,
    val expiresAtMs: Long,
    val phonePublicKey: String? = null,
    val encryptedVaultKey: String? = null,
    val vaultKeyNonce: String? = null,
    val session: AuthSession? = null,
)
