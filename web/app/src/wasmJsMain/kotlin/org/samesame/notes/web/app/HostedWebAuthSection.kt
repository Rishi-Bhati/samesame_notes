@file:OptIn(ExperimentalWasmJsInterop::class)

package org.samesame.notes.web.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.HostedAccountState
import org.samesame.notes.sync.api.HostedAccountStateMachine
import org.samesame.notes.sync.api.HostedSignInResult
import org.samesame.notes.sync.cloud.HostedAccountClientImpl
import org.samesame.notes.sync.cloud.SameSameCloudTransport
import org.samesame.notes.sync.core.crypto.RecoveryCode
import org.samesame.notes.sync.core.hosted.GoogleAuthCallbackResult
import org.samesame.notes.sync.core.hosted.WebPkceHelpers
import org.samesame.notes.sync.core.InMemoryKeyStore
import org.samesame.notes.sync.core.setup.VaultKeyCheck
import org.samesame.notes.sync.core.storage.BrowserIndexedDbKeyStore
import org.samesame.notes.web.library.export.ExportedFile
import org.samesame.notes.web.library.ui.PairingServerDefault
import kotlin.js.ExperimentalWasmJsInterop

internal fun jsReadLocationHash(): String = js("globalThis.location ? (globalThis.location.hash || '') : ''")

private fun jsClearLocationHash(): Unit = js(
    """(() => {
      if (globalThis.history && globalThis.history.replaceState && globalThis.location) {
        globalThis.history.replaceState(null, '', globalThis.location.pathname + globalThis.location.search);
      } else if (globalThis.location) {
        globalThis.location.hash = '';
      }
    })()""",
)

private fun jsNavigateTo(url: String): Unit = js(
    """(() => {
      if (globalThis.location) globalThis.location.assign(url);
    })()""",
)

private fun jsCurrentRedirectBase(): String = js(
    "globalThis.location ? (globalThis.location.origin + globalThis.location.pathname) : ''",
)

private fun jsSaveHostedPendingServer(url: String): Unit = js(
    """(() => { try { if (globalThis.localStorage) globalThis.localStorage.setItem('samesame.hostedServer', url); } catch (_) {} })()""",
)

private fun jsLoadHostedPendingServer(): String = js(
    "(() => { try { return (globalThis.localStorage && globalThis.localStorage.getItem('samesame.hostedServer')) || ''; } catch (_) { return ''; } })()",
)

// Login-CSRF guard: a `#code=` is only exchanged when this tab started the sign-in itself, so a link carrying someone
// else's exchange code can't sign this browser into their account.
private fun jsMarkHostedSignInPending(): Unit = js(
    """(() => { try { if (globalThis.sessionStorage) globalThis.sessionStorage.setItem('samesame.hostedSignInPending', '1'); } catch (_) {} })()""",
)

private fun jsTakeHostedSignInPending(): Boolean = js(
    """(() => { try {
      const s = globalThis.sessionStorage;
      if (!s) return false;
      const v = s.getItem('samesame.hostedSignInPending');
      s.removeItem('samesame.hostedSignInPending');
      return v === '1';
    } catch (_) { return false; } })()""",
)

/**
 * Hosted SameSame Cloud account section on the web PairingScreen:
 * initiates the server's PKCE Google OAuth browser flow (`/api/auth/google/start` -> `/api/auth/google/callback`
 * -> `#code=...` -> `POST /api/auth/google/exchange`), enforces E2EE vault-key rules (requiring a paired device
 * or 24 recovery words), and provides storage usage, data export, sign out, and account deletion.
 */
@Composable
internal fun HostedWebAuthSection(
    serverUrl: String,
    keyStore: BrowserIndexedDbKeyStore,
    onPaired: (AuthSession) -> Unit,
    onUnpaired: () -> Unit,
    onDownloadFile: (ExportedFile) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val client = remember { HostedAccountClientImpl(clientVersion = "0.5.0", sessionStore = keyStore) }
    val stateMachine = remember { HostedAccountStateMachine() }
    val accountState by stateMachine.state.collectAsState()

    var busy by remember { mutableStateOf(false) }
    var recoveryWordsInput by remember { mutableStateOf("") }
    var deleteWordsInput by remember { mutableStateOf("") }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var actionNotice by remember { mutableStateOf<String?>(null) }

    // On mount: handle `#code=...` or `#error=...` from `/api/auth/google/callback`, or restore existing session.
    LaunchedEffect(Unit) {
        val hash = jsReadLocationHash()
        val parsed = WebPkceHelpers.parseGoogleAuthCallbackFragment(hash)
        if (parsed !is GoogleAuthCallbackResult.None) {
            jsClearLocationHash()
            if (!jsTakeHostedSignInPending()) {
                stateMachine.onError("This sign-in link was not started from this tab. Sign in with Google again.")
                return@LaunchedEffect
            }
            when (parsed) {
                is GoogleAuthCallbackResult.Waitlisted -> {
                    stateMachine.onWaitlisted(position = parsed.position, message = parsed.message)
                    return@LaunchedEffect
                }
                is GoogleAuthCallbackResult.PendingApproval -> {
                    stateMachine.onPendingApproval(parsed.email)
                    return@LaunchedEffect
                }
                is GoogleAuthCallbackResult.AccessRefused -> {
                    stateMachine.onAccessRefused(parsed.email, parsed.message)
                    return@LaunchedEffect
                }
                is GoogleAuthCallbackResult.Error -> {
                    stateMachine.onError(parsed.description)
                    return@LaunchedEffect
                }
                is GoogleAuthCallbackResult.Code -> {
                    val targetServer = PairingServerDefault.normalize(jsLoadHostedPendingServer())
                        ?: PairingServerDefault.normalize(serverUrl)
                        ?: "https://notes.rishibhati.in"
                    stateMachine.beginSignIn()
                    busy = true
                    runCatching { client.exchangeOAuthCode(targetServer, parsed.code) }
                        .onSuccess { res ->
                            when (res) {
                                is HostedSignInResult.Waitlisted,
                                is HostedSignInResult.PendingApproval,
                                is HostedSignInResult.AccessRefused,
                                -> {
                                    stateMachine.onSignInResult(res, vaultReady = false)
                                }
                                is HostedSignInResult.Success -> {
                                    // Ready only when this browser already holds the key of THIS account's vault;
                                    // otherwise the new session stays in memory until the vault key is entered, so
                                    // a key of another vault is never paired with it.
                                    val existingKey = keyStore.loadVaultKey()
                                    val existingSession = keyStore.loadSession()
                                    val ready = existingKey != null &&
                                        existingSession?.accountId == res.session.accountId &&
                                        PairingServerDefault.normalize(existingSession.serverUrl) ==
                                        PairingServerDefault.normalize(res.session.serverUrl)
                                    existingKey?.fill(0)
                                    if (ready) keyStore.saveSession(res.session)
                                    stateMachine.onSignInResult(res, vaultReady = ready)
                                    if (ready) {
                                        onPaired(res.session)
                                        runCatching { client.getAccountInfo(res.session) }
                                            .onSuccess { info -> stateMachine.onAccountInfoLoaded(info, res.session.serverUrl) }
                                    }
                                }
                            }
                        }
                        .onFailure { err ->
                            stateMachine.onError(err.message ?: "Google sign-in exchange failed.")
                        }
                    busy = false
                    return@LaunchedEffect
                }
                GoogleAuthCallbackResult.None -> Unit
            }
        }

        val session = keyStore.loadSession()
        val key = keyStore.loadVaultKey()
        if (session != null) {
            runCatching { client.getAccountInfo(session) }
                .onSuccess { info ->
                    if (info.mode == "hosted" || !info.email.isNullOrBlank()) {
                        if (key != null) {
                            stateMachine.onVaultUnlocked(
                                accountId = session.accountId,
                                serverUrl = session.serverUrl,
                                email = info.email,
                                displayName = info.displayName,
                                usage = info.usage,
                            )
                        } else {
                            stateMachine.onSignInResult(
                                HostedSignInResult.Success(
                                    session = session,
                                    email = info.email ?: session.accountId,
                                    displayName = info.displayName,
                                    isNewAccount = false,
                                ),
                                vaultReady = false,
                            )
                        }
                    }
                }
        }
    }

    val startGoogleSignIn: () -> Unit = {
        val chosen = PairingServerDefault.normalize(serverUrl) ?: "https://notes.rishibhati.in"
        jsSaveHostedPendingServer(chosen)
        jsMarkHostedSignInPending()
        val startUrl = WebPkceHelpers.buildGoogleAuthStartUrl(
            serverUrl = chosen,
            redirectUri = jsCurrentRedirectBase().ifBlank { chosen },
            deviceName = "Web Browser",
            platform = "web",
        )
        jsNavigateTo(startUrl)
    }

    Column(
        Modifier
            .fillMaxWidth()
            .background(Color(0xFFF6F7FB), RoundedCornerShape(12.dp))
            .border(1.dp, Color(0xFFDDE2EE), RoundedCornerShape(12.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            "SameSame Cloud account",
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color(0xFF1B1B1B),
        )

        when (val st = accountState) {
            is HostedAccountState.SignedOut -> {
                Text(
                    "Sign in with Google to connect this browser to your SameSame Cloud account. " +
                        "Your notes stay end-to-end encrypted — after signing in, you'll still unlock the vault " +
                        "using a paired device (QR code) or your 24 recovery words.",
                    fontSize = 12.sp,
                    color = Color(0xFF5A5A5A),
                )
                Button(
                    enabled = !busy,
                    onClick = startGoogleSignIn,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1B1B1B)),
                    shape = RoundedCornerShape(20.dp),
                ) {
                    Text("Sign in with Google", fontSize = 13.sp)
                }
            }

            is HostedAccountState.SigningIn -> {
                Text("Completing Google sign-in…", fontSize = 12.sp, color = Color(0xFF5A5A5A))
            }

            is HostedAccountState.Waitlisted -> {
                Text(
                    "Sign-ups are currently full (position #${st.position}). ${st.message}",
                    fontSize = 12.sp,
                    color = Color(0xFF8A4B08),
                )
                OutlinedButton(onClick = { stateMachine.onSignedOut() }) {
                    Text("Back", fontSize = 12.sp)
                }
            }

            is HostedAccountState.PendingApproval -> {
                Text(
                    pendingApprovalMessage(st.email),
                    fontSize = 12.sp,
                    color = Color(0xFF1B1B1B),
                )
                Text(
                    "You can keep using this browser's notes meanwhile; they stay here until sync is on.",
                    fontSize = 12.sp,
                    color = Color(0xFF5A5A5A),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !busy,
                        onClick = startGoogleSignIn,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1B1B1B)),
                        shape = RoundedCornerShape(20.dp),
                    ) {
                        Text("Retry", fontSize = 12.sp)
                    }
                    OutlinedButton(onClick = { stateMachine.onSignedOut() }) {
                        Text("Cancel", fontSize = 12.sp)
                    }
                }
            }

            is HostedAccountState.AccessRefused -> {
                Text(
                    st.message,
                    fontSize = 12.sp,
                    color = Color(0xFFB3261E),
                )
                OutlinedButton(onClick = { stateMachine.onSignedOut() }) {
                    Text("Back", fontSize = 12.sp)
                }
            }

            is HostedAccountState.NeedsVaultKey -> {
                Text(
                    "Signed in as ${st.email}. Your notes are end-to-end encrypted, so this browser still needs " +
                        "the vault key from a paired device (scan the QR code below) or your 24 recovery words.",
                    fontSize = 12.sp,
                    color = Color(0xFF1B1B1B),
                )
                OutlinedTextField(
                    value = recoveryWordsInput,
                    onValueChange = { recoveryWordsInput = it },
                    label = { Text("24 recovery words") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !busy && recoveryWordsInput.isNotBlank(),
                        onClick = {
                            scope.launch {
                                busy = true
                                actionNotice = null
                                runCatching {
                                    val key = try {
                                        RecoveryCode.decode(recoveryWordsInput.trim())
                                    } catch (e: IllegalArgumentException) {
                                        throw IllegalArgumentException("These aren't valid recovery words: check each word.", e)
                                    }
                                    // The words must open this account's vault before anything is kept. The check
                                    // runs on a throwaway key store, so a refresh it causes is carried over below.
                                    val probeKeys = InMemoryKeyStore().apply { saveSession(st.session) }
                                    val probe = SameSameCloudTransport(
                                        serverUrl = st.session.serverUrl,
                                        keyStore = probeKeys,
                                        defaultAccountId = st.session.accountId,
                                    )
                                    val opens = try {
                                        VaultKeyCheck.opensVault(probe, key)
                                    } finally {
                                        probe.close()
                                    }
                                    if (!opens) {
                                        key.fill(0)
                                        throw IllegalStateException("These recovery words don't open this account's vault.")
                                    }
                                    val session = probeKeys.loadSession() ?: st.session
                                    keyStore.saveSession(session)
                                    keyStore.saveVaultKey(key)
                                    key.fill(0)
                                    recoveryWordsInput = ""
                                    stateMachine.onVaultUnlocked(
                                        accountId = session.accountId,
                                        serverUrl = session.serverUrl,
                                        email = st.email,
                                        displayName = st.displayName,
                                    )
                                    onPaired(session)
                                    runCatching { client.getAccountInfo(session) }
                                        .onSuccess { info -> stateMachine.onAccountInfoLoaded(info, session.serverUrl) }
                                }.onFailure { err ->
                                    actionNotice = err.message ?: "Invalid recovery words."
                                }
                                busy = false
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1B1B1B)),
                        shape = RoundedCornerShape(20.dp),
                    ) {
                        Text("Unlock with recovery words", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        enabled = !busy,
                        onClick = {
                            scope.launch {
                                recoveryWordsInput = ""
                                // The new session was never stored unless it came from storage; drop only that one.
                                if (keyStore.loadSession()?.deviceId == st.session.deviceId) {
                                    keyStore.clearSession()
                                    onUnpaired()
                                }
                                stateMachine.onSignedOut()
                            }
                        },
                    ) {
                        Text("Sign out", fontSize = 12.sp)
                    }
                }
            }

            is HostedAccountState.SignedIn -> {
                val emailText = st.email?.takeIf { it.isNotBlank() } ?: st.accountId
                Text("Signed in as $emailText", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Color(0xFF1B1B1B))
                st.usage?.let { u ->
                    Text(
                        "Storage used: ${formatWebBytes(u.usedBytes)} of ${formatWebBytes(u.maxAccountBytes)}",
                        fontSize = 12.sp,
                        color = Color(0xFF5A5A5A),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        enabled = !busy,
                        onClick = {
                            scope.launch {
                                busy = true
                                actionNotice = null
                                val session = keyStore.loadSession()
                                if (session != null) {
                                    runCatching { client.exportAccountZip(session) }
                                        .onSuccess { bytes ->
                                            onDownloadFile(ExportedFile("samesame-vault-export.zip", "application/zip", bytes))
                                            actionNotice = "Exported encrypted vault archive."
                                        }
                                        .onFailure { err -> actionNotice = err.message ?: "Export failed." }
                                }
                                busy = false
                            }
                        },
                    ) {
                        Text("Export my data", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        enabled = !busy,
                        onClick = {
                            scope.launch {
                                keyStore.clearSession()
                                keyStore.clearVaultKey()
                                stateMachine.onSignedOut()
                                onUnpaired()
                            }
                        },
                    ) {
                        Text("Sign out", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        enabled = !busy,
                        onClick = { showDeleteConfirm = !showDeleteConfirm },
                    ) {
                        Text("Delete account", fontSize = 12.sp, color = Color(0xFFB3261E))
                    }
                }
                if (showDeleteConfirm) {
                    OutlinedTextField(
                        value = deleteWordsInput,
                        onValueChange = { deleteWordsInput = it },
                        label = { Text("Enter 24 recovery words to confirm deletion") },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        enabled = !busy && deleteWordsInput.isNotBlank(),
                        onClick = {
                            scope.launch {
                                busy = true
                                actionNotice = null
                                val session = keyStore.loadSession()
                                if (session != null) {
                                    runCatching {
                                        val proof = RecoveryCode.decode(deleteWordsInput.trim())
                                        deleteWordsInput = ""
                                        val proofHex = org.samesame.notes.sync.core.crypto.SyncCrypto.deriveRecoveryVerifier(proof)
                                        val transport = SameSameCloudTransport(
                                            serverUrl = session.serverUrl,
                                            keyStore = keyStore,
                                            defaultAccountId = session.accountId,
                                        )
                                        proof.fill(0)
                                        try {
                                            transport.deleteAccount(proofHex)
                                        } finally {
                                            transport.close()
                                        }
                                        keyStore.clearSession()
                                        keyStore.clearVaultKey()
                                        stateMachine.onSignedOut()
                                        onUnpaired()
                                    }.onFailure { err ->
                                        actionNotice = err.message ?: "Account deletion failed."
                                    }
                                }
                                busy = false
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB3261E)),
                        shape = RoundedCornerShape(20.dp),
                    ) {
                        Text("Confirm delete account", fontSize = 12.sp)
                    }
                }
            }

            is HostedAccountState.Error -> {
                Text(st.message, fontSize = 12.sp, color = Color(0xFFB3261E))
                OutlinedButton(onClick = { stateMachine.clearError() }) {
                    Text("Dismiss", fontSize = 12.sp)
                }
            }
        }

        actionNotice?.let { note ->
            Text(note, fontSize = 12.sp, color = Color(0xFF44474F))
        }
    }
}

private fun formatWebBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        bytes >= gb -> "${((bytes / gb) * 100).toLong() / 100.0} GB"
        bytes >= mb -> "${((bytes / mb) * 10).toLong() / 10.0} MB"
        bytes >= kb -> "${(bytes / kb).toLong()} KB"
        else -> "$bytes B"
    }
}

/** ACCESS-GATE: what a signed-in person waiting for the owner's approval reads. */
internal fun pendingApprovalMessage(email: String): String {
    val who = email.ifBlank { "this account" }
    return "Waiting for the owner to approve $who. You'll be able to sync once approved."
}
