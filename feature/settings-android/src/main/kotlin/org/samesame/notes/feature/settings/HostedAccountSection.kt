package org.samesame.notes.feature.settings

import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.designsystem.theme.cappedSp
import org.samesame.notes.sync.api.HostedAccountClient
import org.samesame.notes.sync.api.HostedAccountState
import org.samesame.notes.sync.api.HostedAccountStateMachine
import org.samesame.notes.sync.api.HostedSignInResult
import org.samesame.notes.sync.api.SyncController
import org.samesame.notes.sync.api.SyncPlatform
import org.samesame.notes.sync.api.SyncSetup
import org.samesame.notes.sync.api.SyncSetupException
import java.util.UUID
import javax.inject.Inject

@HiltViewModel
internal class HostedAccountViewModel @Inject constructor(
    private val controller: SyncController,
    private val hostedClient: HostedAccountClient,
) : ViewModel() {

    private val stateMachine = HostedAccountStateMachine()
    val state: StateFlow<HostedAccountState> = stateMachine.state

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _statusNote = MutableStateFlow<String?>(null)
    val statusNote: StateFlow<String?> = _statusNote.asStateFlow()

    private var cachedEmail: String? = null
    private var cachedDisplayName: String? = null

    fun refreshFromSyncSetup(setup: SyncSetup) {
        val current = state.value
        val hostedUrl = BuildConfig.HOSTED_SERVER_URL.trimEnd('/')
        val setupUrl = setup.serverUrl.trimEnd('/')
        if (setup.enabled && setupUrl == hostedUrl && !setup.accountId.isNullOrBlank()) {
            if (current !is HostedAccountState.SignedIn || current.accountId != setup.accountId) {
                stateMachine.onVaultUnlocked(
                    accountId = setup.accountId!!,
                    serverUrl = setup.serverUrl,
                    email = cachedEmail,
                    displayName = cachedDisplayName,
                )
            }
            loadAccountInfo()
        } else if (!setup.enabled && current is HostedAccountState.SignedIn) {
            stateMachine.onSignedOut()
        }
    }

    fun signInWithGoogle(
        activityContext: Context,
        onRecoveryKitReady: () -> Unit,
        onVaultReady: () -> Unit,
    ) {
        val webClientId = BuildConfig.GOOGLE_WEB_CLIENT_ID.trim()
        if (webClientId.isEmpty()) {
            stateMachine.onError(activityContext.getString(R.string.feature_settings_hosted_not_configured))
            return
        }
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            _statusNote.value = null
            stateMachine.beginSignIn()
            try {
                val nonce = UUID.randomUUID().toString()
                val googleIdOption = GetGoogleIdOption.Builder()
                    .setFilterByAuthorizedAccounts(false)
                    .setServerClientId(webClientId)
                    .setAutoSelectEnabled(false)
                    .setNonce(nonce)
                    .build()
                val request = GetCredentialRequest.Builder()
                    .addCredentialOption(googleIdOption)
                    .build()
                val credentialManager = CredentialManager.create(activityContext)
                val result = credentialManager.getCredential(activityContext, request)
                val googleCred = GoogleIdTokenCredential.createFrom(result.credential.data)
                val idToken = googleCred.idToken

                val signInResult = hostedClient.exchangeGoogleIdToken(
                    serverUrl = BuildConfig.HOSTED_SERVER_URL,
                    idToken = idToken,
                    nonce = nonce,
                    deviceName = hostedDeviceName(),
                    platform = SyncPlatform.ANDROID,
                )
                when (signInResult) {
                    is HostedSignInResult.Waitlisted,
                    is HostedSignInResult.PendingApproval,
                    is HostedSignInResult.AccessRefused,
                    -> {
                        stateMachine.onSignInResult(signInResult, vaultReady = false)
                    }

                    is HostedSignInResult.Success -> {
                        cachedEmail = signInResult.email
                        cachedDisplayName = signInResult.displayName
                        val setupNow = controller.setup.value
                        if (signInResult.isNewAccount) {
                            if (setupNow.enabled) controller.turnOff()
                            controller.createHostedVault(signInResult.session)
                            stateMachine.onSignInResult(signInResult, vaultReady = true)
                            onRecoveryKitReady()
                            onVaultReady()
                            loadAccountInfo()
                        } else if (setupNow.enabled && setupNow.accountId == signInResult.session.accountId) {
                            stateMachine.onSignInResult(signInResult, vaultReady = true)
                            onVaultReady()
                            loadAccountInfo()
                        } else {
                            stateMachine.onSignInResult(signInResult, vaultReady = false)
                        }
                    }
                }
            } catch (_: GetCredentialCancellationException) {
                stateMachine.onSignedOut()
            } catch (e: NoCredentialException) {
                stateMachine.onError(e.message ?: "No Google account available on this device.")
            } catch (e: GetCredentialException) {
                stateMachine.onError(e.message ?: "Google sign-in failed.")
            } catch (e: Exception) {
                stateMachine.onError(e.message ?: "Sign-in failed.")
            } finally {
                _busy.value = false
            }
        }
    }

    fun unlockWithRecoveryWords(words: String, onVaultReady: () -> Unit) {
        val current = state.value as? HostedAccountState.NeedsVaultKey ?: return
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            _statusNote.value = null
            try {
                if (controller.setup.value.enabled) controller.turnOff()
                controller.joinHostedWithRecoveryWords(current.session, words)
                stateMachine.onVaultUnlocked(
                    accountId = current.session.accountId,
                    serverUrl = current.session.serverUrl,
                    email = current.email,
                    displayName = current.displayName,
                )
                onVaultReady()
                loadAccountInfo()
            } catch (e: SyncSetupException) {
                _statusNote.value = e.message ?: "Could not unlock vault."
            } catch (e: Exception) {
                _statusNote.value = e.message ?: "Could not unlock vault."
            } finally {
                _busy.value = false
            }
        }
    }

    fun loadAccountInfo() {
        viewModelScope.launch {
            val session = controller.currentSession() ?: return@launch
            runCatching { hostedClient.getAccountInfo(session) }
                .onSuccess { info ->
                    cachedEmail = info.email ?: cachedEmail
                    cachedDisplayName = info.displayName ?: cachedDisplayName
                    stateMachine.onAccountInfoLoaded(info, session.serverUrl)
                }
        }
    }

    suspend fun fetchExportArchive(): ByteArray {
        val session = controller.currentSession()
            ?: throw IllegalStateException("No active cloud session")
        return hostedClient.exportAccountZip(session)
    }

    fun signOut(context: Context) {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            _statusNote.value = null
            try {
                runCatching {
                    CredentialManager.create(context).clearCredentialState(ClearCredentialStateRequest())
                }
                if (controller.setup.value.enabled) {
                    controller.turnOff()
                }
                cachedEmail = null
                cachedDisplayName = null
                stateMachine.onSignedOut()
            } catch (e: Exception) {
                stateMachine.onError(e.message ?: "Sign out failed.")
            } finally {
                _busy.value = false
            }
        }
    }

    fun deleteAccount(context: Context, recoveryWords: String) {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            _statusNote.value = null
            try {
                controller.deleteCloudAccount(recoveryWords)
                runCatching {
                    CredentialManager.create(context).clearCredentialState(ClearCredentialStateRequest())
                }
                cachedEmail = null
                cachedDisplayName = null
                stateMachine.onSignedOut()
            } catch (e: Exception) {
                _statusNote.value = e.message ?: "Account deletion failed."
            } finally {
                _busy.value = false
            }
        }
    }

    fun dismissError() {
        _statusNote.value = null
        stateMachine.clearError()
    }

    fun resetToSignedOut() {
        _statusNote.value = null
        stateMachine.onSignedOut()
    }
}

@Composable
internal fun HostedAccountSection(
    onPairFromOtherDevice: () -> Unit,
    onRecoveryKitReady: () -> Unit,
    onAccountChanged: () -> Unit,
    viewModel: HostedAccountViewModel = hiltViewModel(),
    syncViewModel: SyncViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val setup by syncViewModel.setup.collectAsStateWithLifecycle()
    val accountState by viewModel.state.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val statusNote by viewModel.statusNote.collectAsStateWithLifecycle()

    var showUnlockWordsDialog by rememberSaveable { mutableStateOf(false) }
    var showDeleteDialog by rememberSaveable { mutableStateOf(false) }
    var pendingExportBytes by remember { mutableStateOf<ByteArray?>(null) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        val bytes = pendingExportBytes
        pendingExportBytes = null
        if (uri != null && bytes != null) {
            runCatching {
                context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            }.onSuccess {
                Toast.makeText(
                    context,
                    resources.getString(R.string.feature_settings_hosted_export_done),
                    Toast.LENGTH_SHORT,
                ).show()
            }.onFailure { err ->
                Toast.makeText(context, err.message ?: "Export failed", Toast.LENGTH_LONG).show()
            }
        }
    }

    LaunchedEffect(setup.enabled, setup.accountId, setup.serverUrl) {
        viewModel.refreshFromSyncSetup(setup)
    }

    SectionHeader(stringResource(R.string.feature_settings_hosted_section))
    GroupCard {
        when (val st = accountState) {
            is HostedAccountState.SignedOut -> {
                SettingsRow(
                    title = stringResource(R.string.feature_settings_hosted_sign_in),
                    summary = stringResource(
                        R.string.feature_settings_hosted_sign_in_summary,
                        BuildConfig.HOSTED_SERVER_URL,
                    ),
                    enabled = !busy,
                    onClick = {
                        viewModel.signInWithGoogle(
                            activityContext = context,
                            onRecoveryKitReady = onRecoveryKitReady,
                            onVaultReady = onAccountChanged,
                        )
                    },
                )
            }

            is HostedAccountState.SigningIn -> {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(
                        stringResource(R.string.feature_settings_hosted_signing_in),
                        fontSize = cappedSp(14f),
                        color = SameSameTheme.colors.textSecondary,
                    )
                }
            }

            is HostedAccountState.Waitlisted -> {
                SettingsRow(
                    title = stringResource(R.string.feature_settings_hosted_waitlist_title),
                    summary = stringResource(
                        R.string.feature_settings_hosted_waitlist_summary,
                        st.position,
                        st.activeAccounts,
                        st.maxAccounts,
                        st.message,
                    ),
                    onClick = viewModel::resetToSignedOut,
                )
            }

            is HostedAccountState.PendingApproval -> {
                SettingsRow(
                    title = stringResource(R.string.feature_settings_hosted_pending_title),
                    summary = stringResource(
                        R.string.feature_settings_hosted_pending_summary,
                        st.email.ifBlank { stringResource(R.string.feature_settings_hosted_pending_this_account) },
                    ),
                )
                RowDivider()
                SettingsRow(
                    title = stringResource(R.string.feature_settings_hosted_pending_retry),
                    summary = stringResource(R.string.feature_settings_hosted_pending_retry_summary),
                    enabled = !busy,
                    onClick = {
                        viewModel.signInWithGoogle(
                            activityContext = context,
                            onRecoveryKitReady = onRecoveryKitReady,
                            onVaultReady = onAccountChanged,
                        )
                    },
                )
                RowDivider()
                SettingsRow(
                    title = stringResource(R.string.feature_settings_hosted_pending_cancel),
                    enabled = !busy,
                    onClick = viewModel::resetToSignedOut,
                )
            }

            is HostedAccountState.AccessRefused -> {
                SettingsRow(
                    title = stringResource(R.string.feature_settings_hosted_refused_title),
                    summary = st.message,
                    onClick = viewModel::resetToSignedOut,
                )
            }

            is HostedAccountState.NeedsVaultKey -> {
                SettingsRow(
                    title = stringResource(R.string.feature_settings_hosted_needs_key_title),
                    summary = stringResource(R.string.feature_settings_hosted_needs_key_summary, st.email),
                )
                RowDivider()
                SettingsRow(
                    title = stringResource(R.string.feature_settings_hosted_unlock_words),
                    enabled = !busy,
                    onClick = { showUnlockWordsDialog = true },
                )
                RowDivider()
                SettingsRow(
                    title = stringResource(R.string.feature_settings_hosted_pair_other),
                    enabled = !busy,
                    onClick = onPairFromOtherDevice,
                )
                RowDivider()
                SettingsRow(
                    title = stringResource(R.string.feature_settings_hosted_sign_out),
                    enabled = !busy,
                    onClick = { viewModel.signOut(context) },
                )
            }

            is HostedAccountState.SignedIn -> {
                val emailLabel = st.email?.takeIf { it.isNotBlank() } ?: st.accountId
                val usageSummary = st.usage?.let { usage ->
                    stringResource(
                        R.string.feature_settings_hosted_storage_used,
                        formatHostedBytes(usage.usedBytes),
                        formatHostedBytes(usage.maxAccountBytes),
                    )
                } ?: stringResource(R.string.feature_settings_hosted_storage_loading)
                SettingsRow(
                    title = stringResource(R.string.feature_settings_hosted_signed_in_as, emailLabel),
                    summary = usageSummary,
                )
                RowDivider()
                SettingsRow(
                    title = stringResource(R.string.feature_settings_hosted_export),
                    summary = stringResource(R.string.feature_settings_hosted_export_summary),
                    enabled = !busy,
                    onClick = {
                        scope.launch {
                            runCatching { viewModel.fetchExportArchive() }
                                .onSuccess { bytes ->
                                    pendingExportBytes = bytes
                                    exportLauncher.launch("samesame-vault-export.zip")
                                }
                                .onFailure { err ->
                                    Toast.makeText(context, err.message ?: "Export failed", Toast.LENGTH_LONG).show()
                                }
                        }
                    },
                )
                RowDivider()
                SettingsRow(
                    title = stringResource(R.string.feature_settings_hosted_sign_out),
                    summary = stringResource(R.string.feature_settings_hosted_sign_out_summary),
                    enabled = !busy,
                    onClick = {
                        viewModel.signOut(context)
                        onAccountChanged()
                    },
                )
                RowDivider()
                SettingsRow(
                    title = stringResource(R.string.feature_settings_hosted_delete),
                    summary = stringResource(R.string.feature_settings_hosted_delete_summary),
                    enabled = !busy,
                    onClick = { showDeleteDialog = true },
                )
            }

            is HostedAccountState.Error -> {
                SettingsRow(
                    title = stringResource(R.string.feature_settings_hosted_sign_in),
                    summary = st.message,
                    enabled = !busy,
                    onClick = { viewModel.dismissError() },
                )
            }
        }

        if (!statusNote.isNullOrBlank()) {
            RowDivider()
            Text(
                statusNote!!,
                fontSize = cappedSp(13f),
                color = SameSameTheme.colors.accent,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
            )
        }
    }

    if (showUnlockWordsDialog) {
        UnlockWithWordsDialog(
            busy = busy,
            onDismiss = { showUnlockWordsDialog = false },
            onConfirm = { words ->
                viewModel.unlockWithRecoveryWords(words) {
                    showUnlockWordsDialog = false
                    onAccountChanged()
                }
            },
        )
    }

    if (showDeleteDialog) {
        HostedDeleteAccountDialog(
            busy = busy,
            onDismiss = { showDeleteDialog = false },
            onConfirm = { words ->
                showDeleteDialog = false
                viewModel.deleteAccount(context, words)
                onAccountChanged()
            },
        )
    }
}

@Composable
private fun UnlockWithWordsDialog(
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var words by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.feature_settings_hosted_unlock_words)) },
        text = {
            Column {
                Text(
                    stringResource(R.string.feature_settings_backup_restore_recovery_hint),
                    fontSize = cappedSp(13f),
                    color = SameSameTheme.colors.textSecondary,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = words,
                    onValueChange = { words = it },
                    label = { Text(stringResource(R.string.feature_settings_sync_recovery_words_label)) },
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                    ),
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && words.isNotBlank(),
                onClick = { onConfirm(words.trim()) },
            ) {
                Text(stringResource(R.string.feature_settings_backup_continue))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
        },
    )
}

@Composable
private fun HostedDeleteAccountDialog(
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var words by rememberSaveable { mutableStateOf("") }
    var confirmChecked by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(R.string.feature_settings_hosted_delete),
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column {
                Text(
                    stringResource(R.string.feature_settings_sync_delete_account_message),
                    fontSize = cappedSp(13f),
                    color = SameSameTheme.colors.textSecondary,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = words,
                    onValueChange = { words = it },
                    label = { Text(stringResource(R.string.feature_settings_sync_recovery_words_label)) },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    androidx.compose.material3.Checkbox(
                        checked = confirmChecked,
                        onCheckedChange = { confirmChecked = it },
                    )
                    Text(
                        stringResource(R.string.feature_settings_hosted_delete_summary),
                        fontSize = cappedSp(13f),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && confirmChecked && words.isNotBlank(),
                onClick = { onConfirm(words.trim()) },
            ) {
                Text(stringResource(R.string.feature_settings_hosted_delete))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
        },
    )
}

private fun hostedDeviceName(): String =
    listOfNotNull(Build.MANUFACTURER?.takeIf { it.isNotBlank() }, Build.MODEL?.takeIf { it.isNotBlank() })
        .joinToString(" ")
        .ifBlank { "Android" }

private fun formatHostedBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        bytes >= gb -> String.format("%.2f GB", bytes / gb)
        bytes >= mb -> String.format("%.1f MB", bytes / mb)
        bytes >= kb -> String.format("%.0f KB", bytes / kb)
        else -> "$bytes B"
    }
}
