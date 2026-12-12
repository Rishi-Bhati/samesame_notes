package org.samesame.notes.sync.api

import kotlinx.coroutines.flow.StateFlow

/**
 * What the Settings > Sync screen shows about this device's sync setup (not the live sync progress, see [SyncStatus]).
 */
data class SyncSetup(
    /** True when this device holds a session and the vault key, so it syncs. */
    val enabled: Boolean = false,
    /** The cloud this device uses (or will use when set up). */
    val serverUrl: String = "",
    /** The vault (account) on that cloud; null before set up. */
    val accountId: String? = null,
    /** This device's id on the vault; null before set up. */
    val deviceId: String? = null,
    /** False right after a new vault was made, until the user confirmed that the recovery words are saved. */
    val recoveryKitConfirmed: Boolean = true,
)

/** A one-time invitation for another device, shown as a QR code plus a code to type. */
data class PairingInviteInfo(
    /** The QR payload: server, vault, code and the vault key. Whoever has it can join the vault until it expires. */
    val payload: String,
    val serverUrl: String,
    val accountId: String,
    val code: String,
    val expiresAtMs: Long,
)

/** Why setting up or joining failed, in terms the screen can explain. */
enum class SyncSetupError {
    /** The server can't be reached (offline, wrong address). */
    Network,
    /** Setup code wrong. */
    SetupCode,
    /** The cloud's one-time setup code was already used: the cloud has an owner, pair from another device instead. */
    SetupCodeUsed,
    /** Pairing code wrong, used or expired. */
    PairingCode,
    /** The recovery words are not a valid recovery code (typo, missing word). */
    RecoveryWords,
    /** The words are valid but don't open this vault. */
    WrongVault,
    /** Not a SameSame pairing QR. */
    InvalidInvite,
    /** The cloud's owner must approve this new vault first (server `ACCOUNT_PENDING`); try again once approved. */
    AwaitingApproval,
    /** The cloud's owner blocked this vault or account (`ACCOUNT_BLOCKED` / `ACCESS_DENIED`). */
    AccessRefused,
    /** Anything else (server error, bad response). */
    Other,
}

class SyncSetupException(val error: SyncSetupError, message: String, cause: Throwable? = null) :
    Exception(message, cause)

/**
 * UI-facing control of save sync on one device: set up a new vault, join one, recovery kit, devices, sync now, off.
 * Screens depend on this interface only; the implementation and its transport are picked by the composition root.
 * Failures of the set-up calls throw [SyncSetupException].
 */
interface SyncController {
    val setup: StateFlow<SyncSetup>
    val status: StateFlow<SyncStatus>

    /** Starts syncing if this device is set up (app start). Safe to call more than once. */
    suspend fun start()

    /** Makes a new vault on [serverUrl] with the server's one-time [setupCode]; returns the 24 recovery words. */
    suspend fun createVault(serverUrl: String, setupCode: String, deviceName: String): List<String>

    /**
     * Moves this device's vault to another cloud (the user's own, made by the self-host wizard) with that cloud's
     * one-time [setupCode]. The vault key stays the same (the server never sees it), so the recovery words stay valid.
     * Every local note is pushed to the new cloud; this device stops using the old cloud. Nothing on the old cloud is
     * deleted. Other devices must be added again. If the new cloud refuses, this device keeps using the old one.
     */
    suspend fun moveToCloud(serverUrl: String, setupCode: String, deviceName: String)

    /** The recovery words, only until [confirmRecoveryKit] (afterwards null: they are shown once). */
    suspend fun pendingRecoveryWords(): List<String>?

    suspend fun confirmRecoveryKit()

    /** Joins the vault of a scanned pairing QR. */
    suspend fun joinWithInvite(payload: String, deviceName: String)

    /** Joins with a typed pairing code; the vault key comes from the 24 [recoveryWords]. */
    suspend fun joinWithCode(serverUrl: String, accountId: String, code: String, recoveryWords: String, deviceName: String)

    /** A new invitation for another device (valid a few minutes). */
    suspend fun createInvite(): PairingInviteInfo

    /** Approves a browser pairing QR (`samesame://pair?...`) by encrypting and relaying the vault key. */
    suspend fun approveBrowserPairing(qrUri: String): BrowserPairingApproval

    suspend fun listDevices(): List<DeviceInfo>

    suspend fun removeDevice(deviceId: String)

    /** Pull then push now. Never throws: problems end up in [status]. */
    suspend fun syncNow()

    /** Stops syncing and forgets the session and keys on this device. Local notes stay. */
    suspend fun turnOff()

    /** Permanently deletes the cloud account after verifying the 24 recovery words (S13). Local notes stay. */
    suspend fun deleteCloudAccount(recoveryWords: String) {
        throw UnsupportedOperationException("Cloud account deletion is not supported")
    }

    /**
     * Turns sync on with a session and vault key this device already holds for [session]'s server but keeps outside
     * the sync store (an older app version paired the self-host owner into its own store). Checks the session with the
     * server first; refuses while sync is on. The recovery kit is marked unconfirmed so the words get shown once.
     */
    suspend fun adoptSession(session: AuthSession, vaultKey: ByteArray) {
        throw UnsupportedOperationException("Adopting a saved session is not supported")
    }

    /**
     * Joins or activates a vault using an already-authenticated [session] (e.g. from hosted Google sign-in) and
     * [vaultKey]. When [verifyOpensVault] is true, checks that [vaultKey] decrypts the vault's first record before
     * persisting anything.
     */
    suspend fun joinWithSession(
        session: AuthSession,
        vaultKey: ByteArray,
        verifyOpensVault: Boolean = true,
        recoveryKitConfirmed: Boolean = true,
    ) {
        throw UnsupportedOperationException("Joining with a session is not supported")
    }

    /** Returns the currently stored [AuthSession], or null when not paired/signed in. */
    suspend fun currentSession(): AuthSession? = null

    /**
     * Activates a newly created hosted account's vault on this device: generates a fresh vault key,
     * registers the S13 recovery verifier, starts sync, and returns the 24 recovery words.
     */
    suspend fun createHostedVault(session: AuthSession): List<String> {
        throw UnsupportedOperationException("Hosted vault creation is not supported")
    }

    /**
     * Unlocks an existing hosted account's vault on a new device using [session] and the 24 [recoveryWords].
     */
    suspend fun joinHostedWithRecoveryWords(session: AuthSession, recoveryWords: String) {
        throw UnsupportedOperationException("Joining a hosted vault is not supported")
    }
}

/** Makes a [SyncTransport] for a server address and vault; one implementation per backend (SameSame Cloud, ...). */
fun interface SyncTransportFactory {
    fun create(serverUrl: String, accountId: String, keyStore: KeyStore): SyncTransport
}
