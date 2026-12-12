package org.samesame.notes.sync.api

/** Storage usage and quota returned by `GET /api/account`. */
data class HostedAccountUsage(
    val usedBytes: Long,
    val maxAccountBytes: Long,
    val maxBlobBytes: Long,
    val blobBytes: Long,
    val catalogBytes: Long,
    val noteBytes: Long,
    val blobStore: String,
)

/** Hosted account metadata returned by `GET /api/account`. */
data class HostedAccountInfo(
    val accountId: String,
    val mode: String,
    val email: String?,
    val displayName: String?,
    val createdAtMs: Long,
    val vaultEpoch: Long,
    val deviceCount: Int,
    val usage: HostedAccountUsage,
)

/** Result of exchanging a Google ID token or OAuth exchange code with a hosted SameSame Cloud server. */
sealed interface HostedSignInResult {
    data class Success(
        val session: AuthSession,
        val email: String,
        val displayName: String?,
        val isNewAccount: Boolean,
    ) : HostedSignInResult

    data class Waitlisted(
        val position: Int,
        val activeAccounts: Int,
        val maxAccounts: Int,
        val message: String,
    ) : HostedSignInResult

    /** The cloud's owner has not approved this account yet (server `403 ACCOUNT_PENDING`); no vault exists yet. */
    data class PendingApproval(val email: String) : HostedSignInResult

    /** The owner blocked this account, or the cloud only lets listed emails in (`ACCOUNT_BLOCKED` / `ACCESS_DENIED`). */
    data class AccessRefused(val email: String?, val message: String) : HostedSignInResult
}

/** Result of `POST /api/waitlist`. */
data class WaitlistJoinResult(
    val waitlisted: Boolean,
    val alreadyWaitlisted: Boolean,
    val position: Int,
)

/**
 * Client for hosted SameSame Cloud account endpoints (`MODE=hosted`: Google token/code exchange,
 * waitlist, account info/usage, and encrypted vault export).
 */
interface HostedAccountClient {
    suspend fun exchangeGoogleIdToken(
        serverUrl: String,
        idToken: String,
        nonce: String?,
        deviceName: String,
        platform: SyncPlatform,
    ): HostedSignInResult

    suspend fun exchangeOAuthCode(
        serverUrl: String,
        code: String,
    ): HostedSignInResult

    suspend fun joinWaitlist(
        serverUrl: String,
        email: String,
    ): WaitlistJoinResult

    suspend fun getAccountInfo(
        session: AuthSession,
        onSessionRefreshed: (suspend (AuthSession) -> Unit)? = null,
    ): HostedAccountInfo

    suspend fun exportAccountZip(
        session: AuthSession,
        onSessionRefreshed: (suspend (AuthSession) -> Unit)? = null,
    ): ByteArray
}
