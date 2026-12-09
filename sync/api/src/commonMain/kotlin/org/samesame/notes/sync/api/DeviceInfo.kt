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
