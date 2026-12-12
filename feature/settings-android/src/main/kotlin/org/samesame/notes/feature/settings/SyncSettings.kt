package org.samesame.notes.feature.settings

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.designsystem.theme.cappedSp
import org.samesame.notes.feature.camera.QrScanner
import org.samesame.notes.feature.camera.qrCodeBitmap
import org.samesame.notes.feature.settings.selfhost.ConnectPrompt
import org.samesame.notes.feature.settings.selfhost.DeployedCloudInfo
import org.samesame.notes.feature.settings.selfhost.OwnCloudConnection
import org.samesame.notes.feature.settings.selfhost.PairingState
import org.samesame.notes.feature.settings.selfhost.SelfHostWizardUiState
import org.samesame.notes.feature.settings.selfhost.SelfHostWizardViewModel
import org.samesame.notes.feature.settings.selfhost.deriveOwnCloudConnection
import org.samesame.notes.sync.api.DeviceInfo
import org.samesame.notes.sync.api.PairingInviteInfo
import org.samesame.notes.sync.api.SyncController
import org.samesame.notes.sync.api.SyncPlatform
import org.samesame.notes.sync.api.SyncSetup
import org.samesame.notes.sync.api.SyncSetupError
import org.samesame.notes.sync.api.SyncSetupException
import org.samesame.notes.sync.api.SyncStatus
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject

internal data class SyncUiState(
    val initialized: Boolean = false,
    val busy: Boolean = false,
    val devices: List<DeviceInfo> = emptyList(),
    val loadingDevices: Boolean = false,
    val recoveryWords: List<String>? = null,
    val activeInvite: PairingInviteInfo? = null,
    val error: SyncSetupError? = null,
    val errorDetail: String? = null,
    val pairedBrowserName: String? = null,
)

@HiltViewModel
internal class SyncViewModel @Inject constructor(
    private val controller: SyncController,
) : ViewModel() {
    val setup: StateFlow<SyncSetup> = controller.setup
    val status: StateFlow<SyncStatus> = controller.status

    private val _ui = MutableStateFlow(SyncUiState())
    val ui: StateFlow<SyncUiState> = _ui.asStateFlow()

    init {
        viewModelScope.launch {
            controller.start()
            _ui.update { it.copy(initialized = true) }
            if (controller.setup.value.enabled) refreshDevices()
        }
    }

    fun refreshDevices() {
        viewModelScope.launch {
            loadDevices()
        }
    }

    private suspend fun loadDevices() {
        _ui.update { it.copy(loadingDevices = true) }
        try {
            val list = controller.listDevices()
            _ui.update { it.copy(devices = list, loadingDevices = false) }
        } catch (_: Exception) {
            _ui.update { it.copy(loadingDevices = false) }
        }
    }

    fun createVault(serverUrl: String, setupCode: String, deviceName: String) {
        runAction {
            val words = controller.createVault(serverUrl, setupCode, deviceName.ifBlank { defaultDeviceName() })
            _ui.update { it.copy(recoveryWords = words) }
            refreshDevices()
        }
    }

    fun openPendingRecoveryWords() {
        runAction {
            val words = controller.pendingRecoveryWords()
            _ui.update { it.copy(recoveryWords = words) }
        }
    }

    fun confirmRecoveryKit() {
        runAction {
            controller.confirmRecoveryKit()
            _ui.update { it.copy(recoveryWords = null) }
        }
    }

    fun dismissRecoveryWords() {
        _ui.update { it.copy(recoveryWords = null) }
    }

    fun joinWithInvite(payload: String, deviceName: String) {
        runAction {
            controller.joinWithInvite(payload, deviceName.ifBlank { defaultDeviceName() })
            refreshDevices()
        }
    }

    fun joinWithCode(serverUrl: String, accountId: String, code: String, recoveryWords: String, deviceName: String) {
        runAction {
            controller.joinWithCode(
                serverUrl = serverUrl,
                accountId = accountId,
                code = code,
                recoveryWords = recoveryWords,
                deviceName = deviceName.ifBlank { defaultDeviceName() },
            )
            refreshDevices()
        }
    }

    fun createInvite() {
        runAction {
            val invite = controller.createInvite()
            _ui.update { it.copy(activeInvite = invite) }
        }
    }

    fun dismissInvite() {
        _ui.update { it.copy(activeInvite = null) }
    }

    fun approveBrowserPairing(qrUri: String) {
        runAction {
            val approval = controller.approveBrowserPairing(qrUri)
            _ui.update { it.copy(pairedBrowserName = approval.deviceName) }
            refreshDevices()
        }
    }

    fun removeDevice(deviceId: String) {
        runAction {
            controller.removeDevice(deviceId)
            _ui.update { state -> state.copy(devices = state.devices.filterNot { it.deviceId == deviceId }) }
            loadDevices()
        }
    }

    fun syncNow() {
        viewModelScope.launch { controller.syncNow() }
    }

    fun turnOff() {
        runAction {
            controller.turnOff()
            _ui.update { it.copy(devices = emptyList(), recoveryWords = null, activeInvite = null) }
        }
    }

    fun deleteCloudAccount(recoveryWords: String) {
        runAction {
            controller.deleteCloudAccount(recoveryWords)
            _ui.update { it.copy(devices = emptyList(), recoveryWords = null, activeInvite = null) }
        }
    }

    fun clearError() {
        _ui.update { it.copy(error = null, errorDetail = null) }
    }

    fun clearPairedBrowserNotice() {
        _ui.update { it.copy(pairedBrowserName = null) }
    }

    private fun runAction(block: suspend () -> Unit) {
        if (_ui.value.busy) return
        viewModelScope.launch {
            _ui.update { it.copy(busy = true, error = null, errorDetail = null) }
            try {
                block()
            } catch (e: SyncSetupException) {
                _ui.update { it.copy(error = e.error, errorDetail = e.message) }
            } catch (e: Exception) {
                _ui.update { it.copy(error = SyncSetupError.Other, errorDetail = e.message) }
            } finally {
                _ui.update { it.copy(busy = false) }
            }
        }
    }
}

private enum class ScanMode { JoinVault, PairBrowser }

private enum class SyncInfoTopic(
    @param:StringRes val titleRes: Int,
    @param:StringRes val bodyRes: Int,
) {
    ServerAddress(R.string.feature_settings_sync_server_url, R.string.feature_settings_sync_info_server_url_body),
    VaultId(R.string.feature_settings_sync_vault_id, R.string.feature_settings_sync_info_vault_id_body),
    CreateVault(R.string.feature_settings_sync_create_vault, R.string.feature_settings_sync_info_create_vault_body),
    JoinManual(R.string.feature_settings_sync_join_manual, R.string.feature_settings_sync_info_join_manual_body),
    PairBrowser(R.string.feature_settings_sync_pair_browser, R.string.feature_settings_sync_info_pair_browser_body),
    AddDevice(R.string.feature_settings_sync_add_device, R.string.feature_settings_sync_info_add_device_body),
    RecoveryKit(R.string.feature_settings_sync_recovery_section, R.string.feature_settings_sync_info_recovery_kit_body),
    YourCloud(R.string.feature_settings_sync_your_cloud_section, R.string.feature_settings_sync_info_your_cloud_body),
    ConnectDevice(R.string.feature_settings_sync_connect_device, R.string.feature_settings_sync_info_connect_device_body),
    UpdateCloud(R.string.feature_settings_sync_update_cloud, R.string.feature_settings_sync_info_update_cloud_body),
    RemoveKey(R.string.feature_settings_sync_remove_key, R.string.feature_settings_sync_info_remove_key_body),
    MoveCloud(R.string.feature_settings_sync_move_another_cloud, R.string.feature_settings_sync_info_move_cloud_body),
    TurnOff(R.string.feature_settings_sync_turn_off, R.string.feature_settings_sync_info_turn_off_body),
    DeleteAccount(R.string.feature_settings_sync_delete_account, R.string.feature_settings_sync_info_delete_account_body),
}

@Composable
private fun SyncInfoButton(contentDescription: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(36.dp)) {
        Icon(
            imageVector = Icons.Outlined.Info,
            contentDescription = contentDescription,
            tint = SameSameTheme.colors.textTertiary,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun ExpandCollapseIcon(expanded: Boolean) {
    Icon(
        imageVector = if (expanded) AppIcons.ChevronUp else AppIcons.ChevronDown,
        contentDescription = stringResource(
            if (expanded) R.string.feature_settings_sync_collapse_cd else R.string.feature_settings_sync_expand_cd,
        ),
        tint = SameSameTheme.colors.textTertiary,
        modifier = Modifier.padding(end = 8.dp).size(20.dp),
    )
}

private fun copyToClipboard(context: Context, label: String, value: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    cm?.setPrimaryClip(ClipData.newPlainText(label, value))
    Toast.makeText(context, R.string.feature_settings_sync_copied, Toast.LENGTH_SHORT).show()
}

@Composable
private fun YourCloudRows(
    deployedCloud: DeployedCloudInfo,
    setup: SyncSetup,
    selfHostState: SelfHostWizardUiState,
    busy: Boolean,
    context: Context,
    onConnectDevice: () -> Unit,
    onUpdateCloud: () -> Unit,
    onRemoveKey: () -> Unit,
    onShowInfo: (SyncInfoTopic) -> Unit,
) {
    val connection = deriveOwnCloudConnection(deployedCloud, setup)
    val connectionLabel = when (connection) {
        is OwnCloudConnection.Connected -> stringResource(
            if (connection.asOwner) R.string.feature_settings_sync_paired_owner else R.string.feature_settings_sync_connected,
        )
        is OwnCloudConnection.NotConnected -> stringResource(R.string.feature_settings_sync_not_connected)
    }
    RowDivider()
    SettingsRow(
        title = deployedCloud.url.removePrefix("https://"),
        summary = buildString {
            append("Server ${deployedCloud.serverVersion}")
            append(" · ")
            append(connectionLabel)
            if (selfHostState.updateAvailable) append(" · Update available (${selfHostState.bundledVersion})")
        },
        onClick = {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(deployedCloud.url)))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, deployedCloud.url, Toast.LENGTH_LONG).show()
            }
        },
        trailing = {
            SyncInfoButton(
                contentDescription = stringResource(
                    R.string.feature_settings_sync_info_cd,
                    stringResource(R.string.feature_settings_sync_your_cloud_section),
                ),
                onClick = { onShowInfo(SyncInfoTopic.YourCloud) },
            )
        },
    )
    val webAppUrl = deployedCloud.webAppUrl
    if (webAppUrl.isNotEmpty()) {
        val webAppLabel = stringResource(R.string.feature_settings_sync_your_web_app)
        RowDivider()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "$webAppLabel: $webAppUrl",
                fontSize = cappedSp(14.5f),
                fontWeight = FontWeight.Medium,
                color = SameSameTheme.colors.textPrimary,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = { copyToClipboard(context, webAppLabel, webAppUrl) },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.feature_settings_sync_web_app_copy))
                }
                OutlinedButton(
                    onClick = {
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(webAppUrl)))
                        } catch (_: ActivityNotFoundException) {
                            Toast.makeText(context, webAppUrl, Toast.LENGTH_LONG).show()
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.feature_settings_sync_web_app_open))
                }
            }
        }
    }
    if (connection is OwnCloudConnection.NotConnected) {
        val pairing = selfHostState.pairingState == PairingState.Pairing
        val pairingError = selfHostState.pairingError
        val syncingWith = connection.syncingWith
        RowDivider()
        SettingsRow(
            title = stringResource(
                if (pairing) R.string.feature_settings_sync_connecting else R.string.feature_settings_sync_connect_device,
            ),
            summary = when {
                pairing -> null
                selfHostState.pairingState == PairingState.Failed && !pairingError.isNullOrBlank() ->
                    stringResource(R.string.feature_settings_sync_connect_failed, pairingError)
                syncingWith != null ->
                    stringResource(R.string.feature_settings_sync_connect_elsewhere_summary, syncingWith.removePrefix("https://"))
                connection.cloudHasOwner -> stringResource(R.string.feature_settings_sync_connect_owner_exists_summary)
                else -> stringResource(R.string.feature_settings_sync_connect_device_summary)
            },
            enabled = !busy && !pairing,
            onClick = onConnectDevice,
            trailing = {
                SyncInfoButton(
                    contentDescription = stringResource(
                        R.string.feature_settings_sync_info_cd,
                        stringResource(R.string.feature_settings_sync_connect_device),
                    ),
                    onClick = { onShowInfo(SyncInfoTopic.ConnectDevice) },
                )
            },
        )
    }
    RowDivider()
    SettingsRow(
        title = stringResource(R.string.feature_settings_sync_update_cloud),
        summary = when {
            selfHostState.checkingUpdate -> stringResource(R.string.feature_settings_sync_checking_update)
            selfHostState.updateAvailable && deployedCloud.serverVersion == selfHostState.bundledVersion ->
                stringResource(R.string.feature_settings_sync_update_code_summary, selfHostState.bundledVersion)
            selfHostState.updateAvailable -> stringResource(
                R.string.feature_settings_sync_update_available_summary,
                selfHostState.bundledVersion,
            )
            else -> stringResource(R.string.feature_settings_sync_up_to_date_summary, deployedCloud.serverVersion)
        },
        enabled = !busy,
        onClick = onUpdateCloud,
        trailing = {
            SyncInfoButton(
                contentDescription = stringResource(
                    R.string.feature_settings_sync_info_cd,
                    stringResource(R.string.feature_settings_sync_update_cloud),
                ),
                onClick = { onShowInfo(SyncInfoTopic.UpdateCloud) },
            )
        },
    )
    if (selfHostState.hasStoredToken) {
        RowDivider()
        SettingsRow(
            title = stringResource(R.string.feature_settings_sync_remove_key),
            summary = stringResource(R.string.feature_settings_sync_remove_key_summary),
            enabled = !busy,
            onClick = onRemoveKey,
            trailing = {
                SyncInfoButton(
                    contentDescription = stringResource(
                        R.string.feature_settings_sync_info_cd,
                        stringResource(R.string.feature_settings_sync_remove_key),
                    ),
                    onClick = { onShowInfo(SyncInfoTopic.RemoveKey) },
                )
            },
        )
    }
}

private fun defaultDeviceName(): String =
    listOfNotNull(Build.MANUFACTURER?.takeIf { it.isNotBlank() }, Build.MODEL?.takeIf { it.isNotBlank() })
        .joinToString(" ")
        .ifBlank { "Android" }

@Composable
internal fun SyncPage(
    onBack: () -> Unit,
    onOpenSelfHostWizard: () -> Unit = {},
    initialPairingUri: String? = null,
    openAddDevice: Boolean = false,
    onConsumedOpenAddDevice: () -> Unit = {},
    // Slot at the top for the SameSame Cloud account section; null shows the hosted Google sign-in (ACCOUNT1).
    accountSection: (@Composable () -> Unit)? = null,
    viewModel: SyncViewModel = hiltViewModel(),
    selfHostViewModel: SelfHostWizardViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val setup by viewModel.setup.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val selfHostState by selfHostViewModel.state.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        selfHostViewModel.refreshSyncSummary()
        selfHostViewModel.checkForCloudUpdate()
    }

    var serverUrlDraft by rememberSaveable(setup.serverUrl) { mutableStateOf(setup.serverUrl) }
    LaunchedEffect(selfHostState.deployedCloud?.url, setup.enabled, setup.serverUrl) {
        // With sync off, the user's own cloud is the server to set up or join, not the built-in default; a draft the
        // user typed (different from the controller's address) is kept.
        val deployedUrl = selfHostState.deployedCloud?.url
        if (!setup.enabled && !deployedUrl.isNullOrBlank() && (serverUrlDraft.isBlank() || serverUrlDraft == setup.serverUrl)) {
            serverUrlDraft = deployedUrl
        }
    }
    var showServerDialog by rememberSaveable { mutableStateOf(false) }
    var showCreateDialog by rememberSaveable { mutableStateOf(false) }
    var showJoinManualDialog by rememberSaveable { mutableStateOf(false) }
    var showTurnOffDialog by rememberSaveable { mutableStateOf(false) }
    var showDeleteAccountDialog by rememberSaveable { mutableStateOf(false) }
    var showPairBrowserChoiceDialog by rememberSaveable { mutableStateOf(false) }
    var showPastePairingLinkDialog by rememberSaveable { mutableStateOf(false) }
    var pendingConfirmPairingUri by rememberSaveable { mutableStateOf<String?>(null) }
    var lastConsumedPairingUri by rememberSaveable { mutableStateOf<String?>(null) }
    var deviceToRemove by remember { mutableStateOf<DeviceInfo?>(null) }
    var scanMode by rememberSaveable { mutableStateOf<ScanMode?>(null) }
    var pendingScanMode by rememberSaveable { mutableStateOf<ScanMode?>(null) }
    var otherWaysExpanded by rememberSaveable { mutableStateOf(false) }
    var advancedExpanded by rememberSaveable { mutableStateOf(false) }
    var activeInfoTopic by rememberSaveable { mutableStateOf<SyncInfoTopic?>(null) }

    LaunchedEffect(initialPairingUri) {
        if (!initialPairingUri.isNullOrBlank() && initialPairingUri != lastConsumedPairingUri) {
            lastConsumedPairingUri = initialPairingUri
            pendingConfirmPairingUri = initialPairingUri
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val mode = pendingScanMode
        pendingScanMode = null
        if (granted && mode != null) {
            scanMode = mode
        } else if (!granted) {
            Toast.makeText(context, R.string.feature_settings_sync_camera_denied, Toast.LENGTH_SHORT).show()
        }
    }

    fun launchScanner(mode: ScanMode) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            scanMode = mode
        } else {
            pendingScanMode = mode
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    LaunchedEffect(setup.enabled, setup.accountId, setup.serverUrl) {
        if (setup.enabled) viewModel.refreshDevices()
    }

    LaunchedEffect(openAddDevice, setup.enabled) {
        if (openAddDevice && setup.enabled) {
            onConsumedOpenAddDevice()
            selfHostViewModel.dismissMovedNotice()
            viewModel.createInvite()
        }
    }

    LaunchedEffect(ui.pairedBrowserName) {
        val name = ui.pairedBrowserName ?: return@LaunchedEffect
        Toast.makeText(context, resources.getString(R.string.feature_settings_sync_browser_paired, name), Toast.LENGTH_LONG).show()
        viewModel.clearPairedBrowserNotice()
    }

    if (scanMode != null) {
        val mode = scanMode!!
        BackHandler { scanMode = null }
        QrScannerPage(
            title = stringResource(
                if (mode == ScanMode.PairBrowser) R.string.feature_settings_sync_pair_browser
                else R.string.feature_settings_sync_scan_qr,
            ),
            hint = stringResource(
                if (mode == ScanMode.PairBrowser) R.string.feature_settings_sync_pair_browser_hint
                else R.string.feature_settings_sync_scan_qr_hint,
            ),
            onBack = { scanMode = null },
            onScanned = { text ->
                scanMode = null
                when (mode) {
                    ScanMode.JoinVault -> viewModel.joinWithInvite(text, defaultDeviceName())
                    ScanMode.PairBrowser -> pendingConfirmPairingUri = text
                }
            },
            onUnavailable = {
                scanMode = null
                if (mode == ScanMode.PairBrowser) {
                    showPastePairingLinkDialog = true
                } else {
                    Toast.makeText(context, R.string.feature_settings_sync_camera_unavailable, Toast.LENGTH_SHORT).show()
                }
            },
            secondaryActionLabel = if (mode == ScanMode.PairBrowser) {
                stringResource(R.string.feature_settings_sync_pair_browser_paste)
            } else {
                null
            },
            onSecondaryAction = if (mode == ScanMode.PairBrowser) {
                {
                    scanMode = null
                    showPastePairingLinkDialog = true
                }
            } else {
                null
            },
        )
        return
    }

    SettingsScaffold(stringResource(R.string.feature_settings_sync), onBack) {
        Column(Modifier.fillMaxSize()) {
            if (ui.busy) {
                // Creating or joining talks to the server for a few seconds: show it, so a tap never looks ignored.
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(
                        stringResource(R.string.feature_settings_sync_working),
                        fontSize = cappedSp(14f),
                        color = SameSameTheme.colors.textSecondary,
                    )
                }
            }
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding(),
            ) {
                // SYNC-UI account slot: by default it holds the hosted "Sign in with Google" section (ACCOUNT1).
                if (accountSection != null) {
                    accountSection()
                } else {
                    HostedAccountSection(
                        onPairFromOtherDevice = { launchScanner(ScanMode.JoinVault) },
                        onRecoveryKitReady = { viewModel.openPendingRecoveryWords() },
                        onAccountChanged = { viewModel.refreshDevices() },
                    )
                }

                val deployedCloud = selfHostState.deployedCloud
                if (!setup.enabled) {
                    SectionHeader(stringResource(R.string.feature_settings_sync))
                    GroupCard {
                        SettingsRow(
                            title = stringResource(R.string.feature_settings_sync_setup_title),
                            summary = stringResource(R.string.feature_settings_sync_setup_summary),
                            enabled = !ui.busy,
                            onClick = {
                                selfHostViewModel.startNewWizard()
                                onOpenSelfHostWizard()
                            },
                        )
                        RowDivider()
                        SettingsRow(
                            title = stringResource(R.string.feature_settings_sync_join_device),
                            summary = stringResource(R.string.feature_settings_sync_join_device_summary),
                            enabled = !ui.busy,
                            onClick = { launchScanner(ScanMode.JoinVault) },
                        )
                    }

                    Spacer(Modifier.height(12.dp))
                    GroupCard {
                        SettingsRow(
                            title = stringResource(R.string.feature_settings_sync_other_ways),
                            summary = stringResource(R.string.feature_settings_sync_other_ways_summary),
                            onClick = { otherWaysExpanded = !otherWaysExpanded },
                            trailing = { ExpandCollapseIcon(expanded = otherWaysExpanded) },
                        )
                        AnimatedVisibility(visible = otherWaysExpanded) {
                            Column {
                                RowDivider()
                                SettingsRow(
                                    title = stringResource(R.string.feature_settings_sync_join_manual),
                                    summary = stringResource(R.string.feature_settings_sync_join_manual_summary),
                                    enabled = !ui.busy,
                                    onClick = { showJoinManualDialog = true },
                                    trailing = {
                                        SyncInfoButton(
                                            contentDescription = stringResource(
                                                R.string.feature_settings_sync_info_cd,
                                                stringResource(R.string.feature_settings_sync_join_manual),
                                            ),
                                            onClick = { activeInfoTopic = SyncInfoTopic.JoinManual },
                                        )
                                    },
                                )
                                RowDivider()
                                SettingsRow(
                                    title = stringResource(R.string.feature_settings_sync_create_vault),
                                    summary = stringResource(R.string.feature_settings_sync_create_vault_summary),
                                    enabled = !ui.busy,
                                    onClick = { showCreateDialog = true },
                                    trailing = {
                                        SyncInfoButton(
                                            contentDescription = stringResource(
                                                R.string.feature_settings_sync_info_cd,
                                                stringResource(R.string.feature_settings_sync_create_vault),
                                            ),
                                            onClick = { activeInfoTopic = SyncInfoTopic.CreateVault },
                                        )
                                    },
                                )
                                RowDivider()
                                SettingsRow(
                                    title = stringResource(R.string.feature_settings_sync_server_url),
                                    summary = serverUrlDraft.ifBlank { stringResource(R.string.feature_settings_sync_server_unset) },
                                    enabled = !ui.busy,
                                    onClick = { showServerDialog = true },
                                    trailing = {
                                        SyncInfoButton(
                                            contentDescription = stringResource(
                                                R.string.feature_settings_sync_info_cd,
                                                stringResource(R.string.feature_settings_sync_server_url),
                                            ),
                                            onClick = { activeInfoTopic = SyncInfoTopic.ServerAddress },
                                        )
                                    },
                                )
                                if (deployedCloud != null) {
                                    YourCloudRows(
                                        deployedCloud = deployedCloud,
                                        setup = setup,
                                        selfHostState = selfHostState,
                                        busy = ui.busy,
                                        context = context,
                                        onConnectDevice = selfHostViewModel::connectThisDevice,
                                        onUpdateCloud = {
                                            selfHostViewModel.startUpdateMyCloud()
                                            onOpenSelfHostWizard()
                                        },
                                        onRemoveKey = {
                                            selfHostViewModel.removeStoredToken()
                                            Toast.makeText(
                                                context,
                                                resources.getString(R.string.feature_settings_sync_key_removed_toast),
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        },
                                        onShowInfo = { activeInfoTopic = it },
                                    )
                                }
                            }
                        }
                    }
                } else {
                    SectionHeader(stringResource(R.string.feature_settings_sync_status_section))
                    GroupCard {
                        SettingsRow(
                            title = formatSyncStatus(status),
                            summary = stringResource(R.string.feature_settings_sync_encrypted_on),
                        )
                        RowDivider()
                        SettingsRow(
                            title = stringResource(R.string.feature_settings_sync_now),
                            summary = if (status is SyncStatus.Syncing) stringResource(R.string.feature_settings_sync_in_progress) else null,
                            enabled = !ui.busy && status !is SyncStatus.Syncing,
                            onClick = viewModel::syncNow,
                        )
                    }

                    if (selfHostState.movedFromPreviousCloud) {
                        SectionHeader(stringResource(R.string.feature_settings_sync_moved_devices_title))
                        GroupCard {
                            SettingsRow(
                                title = stringResource(R.string.feature_settings_sync_moved_add_device),
                                summary = stringResource(R.string.feature_settings_sync_moved_devices_summary),
                                enabled = !ui.busy,
                                onClick = {
                                    selfHostViewModel.dismissMovedNotice()
                                    viewModel.createInvite()
                                },
                            )
                            RowDivider()
                            SettingsRow(
                                title = stringResource(R.string.feature_settings_sync_dismiss),
                                onClick = selfHostViewModel::dismissMovedNotice,
                            )
                        }
                    }

                    SectionHeader(stringResource(R.string.feature_settings_sync_devices_section))
                    GroupCard {
                        SettingsRow(
                            title = stringResource(R.string.feature_settings_sync_pair_browser),
                            summary = stringResource(R.string.feature_settings_sync_pair_browser_summary),
                            enabled = !ui.busy,
                            onClick = { showPairBrowserChoiceDialog = true },
                            trailing = {
                                SyncInfoButton(
                                    contentDescription = stringResource(
                                        R.string.feature_settings_sync_info_cd,
                                        stringResource(R.string.feature_settings_sync_pair_browser),
                                    ),
                                    onClick = { activeInfoTopic = SyncInfoTopic.PairBrowser },
                                )
                            },
                        )
                        RowDivider()
                        SettingsRow(
                            title = stringResource(R.string.feature_settings_sync_add_device),
                            summary = stringResource(R.string.feature_settings_sync_add_device_summary),
                            enabled = !ui.busy,
                            onClick = viewModel::createInvite,
                            trailing = {
                                SyncInfoButton(
                                    contentDescription = stringResource(
                                        R.string.feature_settings_sync_info_cd,
                                        stringResource(R.string.feature_settings_sync_add_device),
                                    ),
                                    onClick = { activeInfoTopic = SyncInfoTopic.AddDevice },
                                )
                            },
                        )
                        if (ui.loadingDevices && ui.devices.isEmpty()) {
                            RowDivider()
                            SettingsRow(title = stringResource(R.string.feature_settings_sync_devices_loading))
                        } else {
                            for (device in ui.devices) {
                                RowDivider()
                                val isSelf = device.deviceId == setup.deviceId
                                val title = if (isSelf) {
                                    stringResource(R.string.feature_settings_sync_device_this, device.deviceName)
                                } else {
                                    device.deviceName
                                }
                                SettingsRow(
                                    title = title,
                                    summary = stringResource(
                                        R.string.feature_settings_sync_device_meta,
                                        platformLabel(device.platform),
                                        formatTimestamp(device.lastSeenAtMs),
                                    ),
                                    enabled = !ui.busy,
                                    onClick = { deviceToRemove = device },
                                )
                            }
                        }
                    }

                    SectionHeader(stringResource(R.string.feature_settings_sync_recovery_section))
                    GroupCard {
                        if (!setup.recoveryKitConfirmed) {
                            SettingsRow(
                                title = stringResource(R.string.feature_settings_sync_save_recovery_kit),
                                summary = stringResource(R.string.feature_settings_sync_save_recovery_kit_summary),
                                enabled = !ui.busy,
                                onClick = viewModel::openPendingRecoveryWords,
                                trailing = {
                                    SyncInfoButton(
                                        contentDescription = stringResource(
                                            R.string.feature_settings_sync_info_cd,
                                            stringResource(R.string.feature_settings_sync_recovery_section),
                                        ),
                                        onClick = { activeInfoTopic = SyncInfoTopic.RecoveryKit },
                                    )
                                },
                            )
                        } else {
                            SettingsRow(
                                title = stringResource(R.string.feature_settings_sync_recovery_saved),
                                summary = stringResource(R.string.feature_settings_sync_recovery_saved_summary),
                                trailing = {
                                    SyncInfoButton(
                                        contentDescription = stringResource(
                                            R.string.feature_settings_sync_info_cd,
                                            stringResource(R.string.feature_settings_sync_recovery_section),
                                        ),
                                        onClick = { activeInfoTopic = SyncInfoTopic.RecoveryKit },
                                    )
                                },
                            )
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                    GroupCard {
                        SettingsRow(
                            title = stringResource(R.string.feature_settings_sync_advanced),
                            summary = stringResource(R.string.feature_settings_sync_advanced_summary),
                            onClick = { advancedExpanded = !advancedExpanded },
                            trailing = { ExpandCollapseIcon(expanded = advancedExpanded) },
                        )
                        AnimatedVisibility(visible = advancedExpanded) {
                            Column {
                                RowDivider()
                                SettingsRow(
                                    title = stringResource(R.string.feature_settings_sync_server_url),
                                    summary = setup.serverUrl,
                                    onClick = { copyToClipboard(context, "Server address", setup.serverUrl) },
                                    trailing = {
                                        SyncInfoButton(
                                            contentDescription = stringResource(
                                                R.string.feature_settings_sync_info_cd,
                                                stringResource(R.string.feature_settings_sync_server_url),
                                            ),
                                            onClick = { activeInfoTopic = SyncInfoTopic.ServerAddress },
                                        )
                                    },
                                )
                                val accountId = setup.accountId
                                if (!accountId.isNullOrBlank()) {
                                    RowDivider()
                                    SettingsRow(
                                        title = stringResource(R.string.feature_settings_sync_vault_id),
                                        summary = accountId,
                                        onClick = { copyToClipboard(context, "Vault ID", accountId) },
                                        trailing = {
                                            SyncInfoButton(
                                                contentDescription = stringResource(
                                                    R.string.feature_settings_sync_info_cd,
                                                    stringResource(R.string.feature_settings_sync_vault_id),
                                                ),
                                                onClick = { activeInfoTopic = SyncInfoTopic.VaultId },
                                            )
                                        },
                                    )
                                }
                                if (deployedCloud != null) {
                                    YourCloudRows(
                                        deployedCloud = deployedCloud,
                                        setup = setup,
                                        selfHostState = selfHostState,
                                        busy = ui.busy,
                                        context = context,
                                        onConnectDevice = selfHostViewModel::connectThisDevice,
                                        onUpdateCloud = {
                                            selfHostViewModel.startUpdateMyCloud()
                                            onOpenSelfHostWizard()
                                        },
                                        onRemoveKey = {
                                            selfHostViewModel.removeStoredToken()
                                            Toast.makeText(
                                                context,
                                                resources.getString(R.string.feature_settings_sync_key_removed_toast),
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        },
                                        onShowInfo = { activeInfoTopic = it },
                                    )
                                }
                                RowDivider()
                                SettingsRow(
                                    title = stringResource(R.string.feature_settings_sync_move_another_cloud),
                                    summary = stringResource(R.string.feature_settings_sync_move_another_cloud_summary),
                                    enabled = !ui.busy,
                                    onClick = {
                                        selfHostViewModel.startNewWizard()
                                        onOpenSelfHostWizard()
                                    },
                                    trailing = {
                                        SyncInfoButton(
                                            contentDescription = stringResource(
                                                R.string.feature_settings_sync_info_cd,
                                                stringResource(R.string.feature_settings_sync_move_another_cloud),
                                            ),
                                            onClick = { activeInfoTopic = SyncInfoTopic.MoveCloud },
                                        )
                                    },
                                )
                                RowDivider()
                                SettingsRow(
                                    title = stringResource(R.string.feature_settings_sync_turn_off),
                                    summary = stringResource(R.string.feature_settings_sync_turn_off_summary),
                                    enabled = !ui.busy,
                                    onClick = { showTurnOffDialog = true },
                                    trailing = {
                                        SyncInfoButton(
                                            contentDescription = stringResource(
                                                R.string.feature_settings_sync_info_cd,
                                                stringResource(R.string.feature_settings_sync_turn_off),
                                            ),
                                            onClick = { activeInfoTopic = SyncInfoTopic.TurnOff },
                                        )
                                    },
                                )
                                RowDivider()
                                SettingsRow(
                                    title = stringResource(R.string.feature_settings_sync_delete_account),
                                    summary = stringResource(R.string.feature_settings_sync_delete_account_summary),
                                    enabled = !ui.busy,
                                    onClick = { showDeleteAccountDialog = true },
                                    trailing = {
                                        SyncInfoButton(
                                            contentDescription = stringResource(
                                                R.string.feature_settings_sync_info_cd,
                                                stringResource(R.string.feature_settings_sync_delete_account),
                                            ),
                                            onClick = { activeInfoTopic = SyncInfoTopic.DeleteAccount },
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    val infoTopic = activeInfoTopic
    if (infoTopic != null) {
        AlertDialog(
            onDismissRequest = { activeInfoTopic = null },
            title = { Text(stringResource(infoTopic.titleRes)) },
            text = { Text(stringResource(infoTopic.bodyRes)) },
            confirmButton = {
                TextButton(onClick = { activeInfoTopic = null }) {
                    Text(stringResource(R.string.feature_settings_sync_ok))
                }
            },
        )
    }

    when (selfHostState.connectPrompt) {
        ConnectPrompt.SetupCode -> SetupCodeDialog(
            onDismiss = selfHostViewModel::dismissConnectPrompt,
            onConfirm = selfHostViewModel::connectWithSetupCode,
            onAlreadyHasVault = { selfHostViewModel.showConnectPrompt(ConnectPrompt.JoinExisting) },
        )
        ConnectPrompt.JoinExisting -> JoinExistingVaultDialog(
            onDismiss = selfHostViewModel::dismissConnectPrompt,
            onScanQr = {
                selfHostViewModel.dismissConnectPrompt()
                launchScanner(ScanMode.JoinVault)
            },
            onPairingCode = {
                selfHostViewModel.dismissConnectPrompt()
                selfHostState.deployedCloud?.url?.let { serverUrlDraft = it }
                showJoinManualDialog = true
            },
        )
        null -> Unit
    }

    if (showServerDialog) {
        var editingUrl by rememberSaveable { mutableStateOf(serverUrlDraft) }
        AlertDialog(
            onDismissRequest = { showServerDialog = false },
            title = { Text(stringResource(R.string.feature_settings_sync_server_url)) },
            text = {
                OutlinedTextField(
                    value = editingUrl,
                    onValueChange = { editingUrl = it },
                    label = { Text(stringResource(R.string.feature_settings_sync_server_url_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(onClick = { serverUrlDraft = editingUrl.trim(); showServerDialog = false }) {
                    Text(stringResource(R.string.feature_settings_sync_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showServerDialog = false }) {
                    Text(stringResource(R.string.feature_settings_cancel))
                }
            },
        )
    }

    if (showCreateDialog) {
        CreateVaultDialog(
            initialServerUrl = serverUrlDraft,
            initialDeviceName = defaultDeviceName(),
            onDismiss = { showCreateDialog = false },
            onConfirm = { url, code, name ->
                showCreateDialog = false
                serverUrlDraft = url
                viewModel.createVault(url, code, name)
            },
        )
    }

    if (showJoinManualDialog) {
        JoinManualDialog(
            initialServerUrl = serverUrlDraft,
            initialDeviceName = defaultDeviceName(),
            onDismiss = { showJoinManualDialog = false },
            onConfirm = { url, accountId, code, words, name ->
                showJoinManualDialog = false
                serverUrlDraft = url
                viewModel.joinWithCode(url, accountId, code, words, name)
            },
        )
    }

    val words = ui.recoveryWords
    if (words != null) {
        RecoveryKitDialog(
            words = words,
            onCopy = {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("SameSame recovery words", words.joinToString(" ")))
                Toast.makeText(context, R.string.feature_settings_sync_recovery_copied, Toast.LENGTH_SHORT).show()
            },
            onConfirmSaved = viewModel::confirmRecoveryKit,
            onDismiss = viewModel::dismissRecoveryWords,
        )
    }

    val invite = ui.activeInvite
    if (invite != null) {
        InviteQrDialog(
            invite = invite,
            onDismiss = viewModel::dismissInvite,
        )
    }

    val removing = deviceToRemove
    if (removing != null) {
        AlertDialog(
            onDismissRequest = { deviceToRemove = null },
            title = { Text(stringResource(R.string.feature_settings_sync_remove_device_title, removing.deviceName)) },
            text = { Text(stringResource(R.string.feature_settings_sync_remove_device_message)) },
            confirmButton = {
                TextButton(onClick = {
                    val id = removing.deviceId
                    deviceToRemove = null
                    viewModel.removeDevice(id)
                }) {
                    Text(stringResource(R.string.feature_settings_sync_remove_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { deviceToRemove = null }) {
                    Text(stringResource(R.string.feature_settings_cancel))
                }
            },
        )
    }

    if (showTurnOffDialog) {
        AlertDialog(
            onDismissRequest = { showTurnOffDialog = false },
            title = { Text(stringResource(R.string.feature_settings_sync_turn_off_title)) },
            text = { Text(stringResource(R.string.feature_settings_sync_turn_off_message)) },
            confirmButton = {
                TextButton(onClick = {
                    showTurnOffDialog = false
                    viewModel.turnOff()
                }) {
                    Text(stringResource(R.string.feature_settings_sync_turn_off_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showTurnOffDialog = false }) {
                    Text(stringResource(R.string.feature_settings_cancel))
                }
            },
        )
    }

    if (showPairBrowserChoiceDialog) {
        AlertDialog(
            onDismissRequest = { showPairBrowserChoiceDialog = false },
            title = { Text(stringResource(R.string.feature_settings_sync_pair_browser)) },
            text = { Text(stringResource(R.string.feature_settings_sync_pair_browser_summary)) },
            confirmButton = {
                TextButton(onClick = {
                    showPairBrowserChoiceDialog = false
                    launchScanner(ScanMode.PairBrowser)
                }) {
                    Text(stringResource(R.string.feature_settings_sync_pair_browser_scan))
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showPairBrowserChoiceDialog = false
                    showPastePairingLinkDialog = true
                }) {
                    Text(stringResource(R.string.feature_settings_sync_pair_browser_paste))
                }
            },
        )
    }

    if (showPastePairingLinkDialog) {
        PastePairingLinkDialog(
            setup = setup,
            busy = ui.busy,
            onDismiss = { showPastePairingLinkDialog = false },
            onApprove = { uri ->
                showPastePairingLinkDialog = false
                viewModel.approveBrowserPairing(uri)
            },
        )
    }

    val confirmUri = pendingConfirmPairingUri
    if (confirmUri != null && ui.initialized) {
        ApproveBrowserPairingDialog(
            uri = confirmUri,
            setup = setup,
            busy = ui.busy,
            onApprove = {
                pendingConfirmPairingUri = null
                viewModel.approveBrowserPairing(confirmUri)
            },
            onDismiss = { pendingConfirmPairingUri = null },
        )
    }

    if (showDeleteAccountDialog) {
        var recoveryWordsInput by rememberSaveable { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showDeleteAccountDialog = false },
            title = { Text(stringResource(R.string.feature_settings_sync_delete_account_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.feature_settings_sync_delete_account_message))
                    OutlinedTextField(
                        value = recoveryWordsInput,
                        onValueChange = { recoveryWordsInput = it },
                        label = { Text(stringResource(R.string.feature_settings_sync_recovery_words_label)) },
                        minLines = 3,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = recoveryWordsInput.trim().isNotEmpty() && !ui.busy,
                    onClick = {
                        showDeleteAccountDialog = false
                        viewModel.deleteCloudAccount(recoveryWordsInput)
                    },
                ) {
                    Text(stringResource(R.string.feature_settings_sync_delete_account_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteAccountDialog = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }

    val error = ui.error
    if (error != null) {
        AlertDialog(
            onDismissRequest = viewModel::clearError,
            title = { Text(stringResource(R.string.feature_settings_sync_error_title)) },
            text = { Text(errorMessage(error, ui.errorDetail)) },
            confirmButton = {
                TextButton(onClick = viewModel::clearError) {
                    Text(stringResource(R.string.feature_settings_sync_ok))
                }
            },
        )
    }
}

@Composable
private fun QrScannerPage(
    title: String,
    hint: String,
    onBack: () -> Unit,
    onScanned: (String) -> Unit,
    onUnavailable: () -> Unit,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
) {
    SettingsScaffold(title, onBack) {
        Box(Modifier.fillMaxSize().navigationBarsPadding()) {
            QrScanner(onScanned = onScanned, onUnavailable = onUnavailable, modifier = Modifier.fillMaxSize())
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = hint,
                    color = Color.White,
                    fontSize = cappedSp(14f),
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.Black.copy(alpha = 0.65f))
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                )
                if (secondaryActionLabel != null && onSecondaryAction != null) {
                    TextButton(
                        onClick = onSecondaryAction,
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color.Black.copy(alpha = 0.72f)),
                    ) {
                        Text(text = secondaryActionLabel, color = Color.White)
                    }
                }
            }
        }
    }
}

@Composable
private fun PastePairingLinkDialog(
    setup: SyncSetup,
    busy: Boolean,
    onDismiss: () -> Unit,
    onApprove: (String) -> Unit,
) {
    var link by rememberSaveable { mutableStateOf("") }
    var validationError by rememberSaveable { mutableStateOf<String?>(null) }
    val notEnabledMsg = stringResource(R.string.feature_settings_sync_pair_browser_not_enabled)
    val invalidLinkMsg = stringResource(R.string.feature_settings_sync_pair_browser_invalid_link)
    val wrongServerMsg = stringResource(R.string.feature_settings_sync_pair_browser_wrong_server)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.feature_settings_sync_pair_browser_paste)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(R.string.feature_settings_sync_pair_browser_paste_hint),
                    fontSize = cappedSp(13.5f),
                    color = SameSameTheme.colors.textSecondary,
                )
                OutlinedTextField(
                    value = link,
                    onValueChange = {
                        link = it
                        validationError = null
                    },
                    label = { Text(stringResource(R.string.feature_settings_sync_pair_browser_link_label)) },
                    placeholder = { Text(stringResource(R.string.feature_settings_sync_pair_browser_link_placeholder)) },
                    singleLine = false,
                    maxLines = 4,
                    isError = validationError != null,
                    modifier = Modifier.fillMaxWidth(),
                )
                val err = validationError
                if (err != null) {
                    Text(
                        text = err,
                        fontSize = cappedSp(12.5f),
                        color = Color(0xFFB3261E),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && link.isNotBlank(),
                onClick = {
                    val trimmed = link.trim()
                    when (validateBrowserPairingLink(trimmed, setup)) {
                        is PairingLinkValidation.Valid -> onApprove(trimmed)
                        PairingLinkValidation.SyncNotEnabled -> validationError = notEnabledMsg
                        is PairingLinkValidation.InvalidLink -> validationError = invalidLinkMsg
                        is PairingLinkValidation.WrongServerOrVault -> validationError = wrongServerMsg
                    }
                },
            ) {
                Text(stringResource(R.string.feature_settings_sync_pair_browser_approve))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.feature_settings_cancel))
            }
        },
    )
}

@Composable
private fun ApproveBrowserPairingDialog(
    uri: String,
    setup: SyncSetup,
    busy: Boolean,
    onApprove: () -> Unit,
    onDismiss: () -> Unit,
) {
    val validation = remember(uri, setup) { validateBrowserPairingLink(uri, setup) }
    when (validation) {
        is PairingLinkValidation.Valid -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(stringResource(R.string.feature_settings_sync_pair_browser_confirm_title)) },
                text = {
                    Text(
                        stringResource(
                            R.string.feature_settings_sync_pair_browser_confirm_message,
                            validation.link.serverUrl,
                            validation.link.accountId ?: setup.accountId.orEmpty(),
                        ),
                    )
                },
                confirmButton = {
                    TextButton(enabled = !busy, onClick = onApprove) {
                        Text(stringResource(R.string.feature_settings_sync_pair_browser_approve))
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.feature_settings_cancel))
                    }
                },
            )
        }
        PairingLinkValidation.SyncNotEnabled,
        is PairingLinkValidation.InvalidLink,
        is PairingLinkValidation.WrongServerOrVault,
        -> {
            val message = when (validation) {
                PairingLinkValidation.SyncNotEnabled ->
                    stringResource(R.string.feature_settings_sync_pair_browser_not_enabled)
                is PairingLinkValidation.InvalidLink ->
                    stringResource(R.string.feature_settings_sync_pair_browser_invalid_link)
                is PairingLinkValidation.WrongServerOrVault ->
                    stringResource(R.string.feature_settings_sync_pair_browser_wrong_server)
            }
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(stringResource(R.string.feature_settings_sync_pair_browser_confirm_title)) },
                text = { Text(message) },
                confirmButton = {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.feature_settings_sync_ok))
                    }
                },
            )
        }
    }
}

@Composable
private fun CreateVaultDialog(
    initialServerUrl: String,
    initialDeviceName: String,
    onDismiss: () -> Unit,
    onConfirm: (serverUrl: String, setupCode: String, deviceName: String) -> Unit,
) {
    var serverUrl by rememberSaveable { mutableStateOf(initialServerUrl) }
    var setupCode by rememberSaveable { mutableStateOf("") }
    var deviceName by rememberSaveable { mutableStateOf(initialDeviceName) }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val canCreate = serverUrl.isNotBlank() && setupCode.isNotBlank()
    // One tap on Create must work while the keyboard is up: the action itself closes the keyboard (so the dialog doesn't
    // jump under the finger first), the code field has no autocorrect (no pending composition to commit), and the
    // keyboard's Done key submits as well.
    val submit = {
        if (canCreate) {
            keyboard?.hide()
            focusManager.clearFocus(force = true)
            onConfirm(serverUrl.trim(), setupCode.trim(), deviceName.trim())
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.feature_settings_sync_create_vault)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = serverUrl,
                    onValueChange = { serverUrl = it },
                    label = { Text(stringResource(R.string.feature_settings_sync_server_url)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = setupCode,
                    onValueChange = { setupCode = it },
                    label = { Text(stringResource(R.string.feature_settings_sync_setup_code)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Characters,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = deviceName,
                    onValueChange = { deviceName = it },
                    label = { Text(stringResource(R.string.feature_settings_sync_device_name)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(enabled = canCreate, onClick = submit) {
                Text(stringResource(R.string.feature_settings_sync_create_action))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.feature_settings_cancel)) }
        },
    )
}

@Composable
private fun JoinManualDialog(
    initialServerUrl: String,
    initialDeviceName: String,
    onDismiss: () -> Unit,
    onConfirm: (serverUrl: String, accountId: String, code: String, recoveryWords: String, deviceName: String) -> Unit,
) {
    var serverUrl by rememberSaveable { mutableStateOf(initialServerUrl) }
    var accountId by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    var words by rememberSaveable { mutableStateOf("") }
    var deviceName by rememberSaveable { mutableStateOf(initialDeviceName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.feature_settings_sync_join_manual)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = serverUrl,
                    onValueChange = { serverUrl = it },
                    label = { Text(stringResource(R.string.feature_settings_sync_server_url)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = accountId,
                    onValueChange = { accountId = it },
                    label = { Text(stringResource(R.string.feature_settings_sync_vault_id)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it },
                    label = { Text(stringResource(R.string.feature_settings_sync_pairing_code)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = words,
                    onValueChange = { words = it },
                    label = { Text(stringResource(R.string.feature_settings_sync_recovery_words_label)) },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = deviceName,
                    onValueChange = { deviceName = it },
                    label = { Text(stringResource(R.string.feature_settings_sync_device_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = serverUrl.isNotBlank() && accountId.isNotBlank() && code.isNotBlank() && words.isNotBlank(),
                onClick = { onConfirm(serverUrl.trim(), accountId.trim(), code.trim(), words.trim(), deviceName.trim()) },
            ) {
                Text(stringResource(R.string.feature_settings_sync_join_action))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.feature_settings_cancel)) }
        },
    )
}

private enum class RecoveryDialogStep { ShowWords, VerifyWords, SkipWarning }

@Composable
private fun RecoveryKitDialog(
    words: List<String>,
    onCopy: () -> Unit,
    onConfirmSaved: () -> Unit,
    onDismiss: () -> Unit,
) {
    var step by rememberSaveable(words) { mutableStateOf(RecoveryDialogStep.ShowWords) }
    val checkPositionsArray = rememberSaveable(words) { RecoveryKitCheck.pickPositions(words.size).toIntArray() }
    val checkPositions = remember(checkPositionsArray) { checkPositionsArray.toList() }
    var answer0 by rememberSaveable(words) { mutableStateOf("") }
    var answer1 by rememberSaveable(words) { mutableStateOf("") }
    var answer2 by rememberSaveable(words) { mutableStateOf("") }
    var wrongWordError by rememberSaveable(words) { mutableStateOf(false) }

    when (step) {
        RecoveryDialogStep.ShowWords -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(stringResource(R.string.feature_settings_sync_recovery_title)) },
                text = {
                    Column(
                        Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            stringResource(R.string.feature_settings_sync_recovery_explain),
                            fontSize = cappedSp(13.5f),
                            color = SameSameTheme.colors.textSecondary,
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            words.chunked(2).forEachIndexed { rowIdx, pair ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    pair.forEachIndexed { colIdx, word ->
                                        val num = rowIdx * 2 + colIdx + 1
                                        Text(
                                            text = "$num. $word",
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = cappedSp(13f),
                                            color = SameSameTheme.colors.textPrimary,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            wrongWordError = false
                            step = RecoveryDialogStep.VerifyWords
                        },
                    ) {
                        Text(stringResource(R.string.feature_settings_sync_recovery_confirm))
                    }
                },
                dismissButton = {
                    TextButton(onClick = onCopy) {
                        Text(stringResource(R.string.feature_settings_sync_recovery_copy))
                    }
                },
            )
        }
        RecoveryDialogStep.VerifyWords -> {
            val answers = listOf(answer0, answer1, answer2)
            val allFilled = answers.all { it.isNotBlank() }
            val keyboard = LocalSoftwareKeyboardController.current
            val focusManager = LocalFocusManager.current
            val submitCheck = {
                if (allFilled) {
                    if (RecoveryKitCheck.verifyWords(words, checkPositions, answers)) {
                        keyboard?.hide()
                        focusManager.clearFocus(force = true)
                        onConfirmSaved()
                    } else {
                        wrongWordError = true
                    }
                }
            }
            AlertDialog(
                onDismissRequest = {
                    wrongWordError = false
                    step = RecoveryDialogStep.ShowWords
                },
                title = { Text(stringResource(R.string.feature_settings_sync_recovery_check_title)) },
                text = {
                    Column(
                        Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            stringResource(R.string.feature_settings_sync_recovery_check_explain),
                            fontSize = cappedSp(13.5f),
                            color = SameSameTheme.colors.textSecondary,
                        )
                        checkPositions.forEachIndexed { idx, pos ->
                            val value = when (idx) {
                                0 -> answer0
                                1 -> answer1
                                else -> answer2
                            }
                            OutlinedTextField(
                                value = value,
                                onValueChange = { text ->
                                    when (idx) {
                                        0 -> answer0 = text
                                        1 -> answer1 = text
                                        else -> answer2 = text
                                    }
                                    wrongWordError = false
                                },
                                label = { Text(stringResource(R.string.feature_settings_sync_recovery_word_num, pos)) },
                                singleLine = true,
                                isError = wrongWordError,
                                keyboardOptions = KeyboardOptions(
                                    capitalization = KeyboardCapitalization.None,
                                    autoCorrectEnabled = false,
                                    imeAction = if (idx < checkPositions.lastIndex) ImeAction.Next else ImeAction.Done,
                                ),
                                keyboardActions = if (idx == checkPositions.lastIndex) {
                                    KeyboardActions(onDone = { submitCheck() })
                                } else {
                                    KeyboardActions.Default
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (wrongWordError) {
                            Text(
                                text = stringResource(R.string.feature_settings_sync_recovery_check_wrong),
                                fontSize = cappedSp(12.5f),
                                color = Color(0xFFB3261E),
                            )
                        }
                        TextButton(onClick = { step = RecoveryDialogStep.SkipWarning }) {
                            Text(stringResource(R.string.feature_settings_sync_recovery_skip))
                        }
                    }
                },
                confirmButton = {
                    TextButton(enabled = allFilled, onClick = submitCheck) {
                        Text(stringResource(R.string.feature_settings_sync_recovery_check_confirm))
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            wrongWordError = false
                            step = RecoveryDialogStep.ShowWords
                        },
                    ) {
                        Text(stringResource(R.string.feature_settings_sync_recovery_show_again))
                    }
                },
            )
        }
        RecoveryDialogStep.SkipWarning -> {
            AlertDialog(
                onDismissRequest = { step = RecoveryDialogStep.VerifyWords },
                title = { Text(stringResource(R.string.feature_settings_sync_recovery_skip_title)) },
                text = { Text(stringResource(R.string.feature_settings_sync_recovery_skip_message)) },
                confirmButton = {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.feature_settings_sync_recovery_skip_confirm))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { step = RecoveryDialogStep.VerifyWords }) {
                        Text(stringResource(R.string.feature_settings_sync_recovery_go_back))
                    }
                },
            )
        }
    }
}

@Composable
private fun InviteQrDialog(
    invite: PairingInviteInfo,
    onDismiss: () -> Unit,
) {
    val sizePx = with(LocalDensity.current) { 220.dp.roundToPx() }
    val qr = remember(invite.payload, sizePx) { qrCodeBitmap(invite.payload, sizePx) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.feature_settings_sync_add_device)) },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Image(
                    bitmap = qr,
                    contentDescription = stringResource(R.string.feature_settings_sync_invite_qr_cd),
                    modifier = Modifier.size(220.dp).clip(RoundedCornerShape(12.dp)).background(Color.White),
                )
                Text(
                    text = invite.code,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = cappedSp(20f),
                    color = SameSameTheme.colors.textPrimary,
                )
                Text(
                    text = stringResource(R.string.feature_settings_sync_invite_details, invite.accountId, invite.serverUrl),
                    fontSize = cappedSp(12.5f),
                    color = SameSameTheme.colors.textSecondary,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.feature_settings_sync_ok))
            }
        },
    )
}

@Composable
private fun formatSyncStatus(status: SyncStatus): String = when (status) {
    SyncStatus.Off -> stringResource(R.string.feature_settings_sync_status_off)
    SyncStatus.Pairing -> stringResource(R.string.feature_settings_sync_status_pairing)
    is SyncStatus.Syncing -> if (status.pendingUpdates > 0) {
        stringResource(R.string.feature_settings_sync_status_syncing_pending, status.pendingUpdates)
    } else {
        stringResource(R.string.feature_settings_sync_status_syncing)
    }
    is SyncStatus.UpToDate -> if (status.lastSyncedAtMs > 0L) {
        stringResource(R.string.feature_settings_sync_status_up_to_date_at, formatTimestamp(status.lastSyncedAtMs))
    } else {
        stringResource(R.string.feature_settings_sync_status_up_to_date)
    }
    is SyncStatus.Offline -> if (status.pendingUpdates > 0) {
        stringResource(R.string.feature_settings_sync_status_offline_pending, status.pendingUpdates)
    } else {
        stringResource(R.string.feature_settings_sync_status_offline)
    }
    is SyncStatus.Error -> stringResource(R.string.feature_settings_sync_status_error, status.message)
}

@Composable
private fun platformLabel(platform: SyncPlatform): String = when (platform) {
    SyncPlatform.ANDROID -> stringResource(R.string.feature_settings_sync_platform_android)
    SyncPlatform.WEB -> stringResource(R.string.feature_settings_sync_platform_web)
    SyncPlatform.DESKTOP -> stringResource(R.string.feature_settings_sync_platform_desktop)
    SyncPlatform.JVM_TEST, SyncPlatform.TS_TEST -> platform.name
}

@Composable
private fun errorMessage(error: SyncSetupError, detail: String?): String = when (error) {
    SyncSetupError.Network -> stringResource(R.string.feature_settings_sync_err_network)
    SyncSetupError.SetupCode -> stringResource(R.string.feature_settings_sync_err_setup_code)
    SyncSetupError.SetupCodeUsed -> stringResource(R.string.feature_settings_sync_err_setup_code_used)
    SyncSetupError.PairingCode -> stringResource(R.string.feature_settings_sync_err_pairing_code)
    SyncSetupError.RecoveryWords -> stringResource(R.string.feature_settings_sync_err_recovery_words)
    SyncSetupError.WrongVault -> stringResource(R.string.feature_settings_sync_err_wrong_vault)
    SyncSetupError.InvalidInvite -> stringResource(R.string.feature_settings_sync_err_invalid_invite)
    SyncSetupError.Other -> detail?.takeIf { it.isNotBlank() } ?: stringResource(R.string.feature_settings_sync_err_other)
}

private fun formatTimestamp(ms: Long): String {
    if (ms <= 0L) return "—"
    return DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ms))
}

/** "Connect this device" when the setup code isn't known any more: the user types the one shown after the deploy. */
@Composable
private fun SetupCodeDialog(
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
    onAlreadyHasVault: () -> Unit,
) {
    var code by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.feature_settings_sync_setup_code_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.feature_settings_sync_setup_code_message))
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it },
                    label = { Text(stringResource(R.string.feature_settings_sync_setup_code_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (code.isNotBlank()) onConfirm(code) }),
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(onClick = onAlreadyHasVault) {
                    Text(stringResource(R.string.feature_settings_sync_setup_code_lost))
                }
            }
        },
        confirmButton = {
            TextButton(enabled = code.isNotBlank(), onClick = { onConfirm(code) }) {
                Text(stringResource(R.string.feature_settings_sync_connect_action))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.feature_settings_cancel))
            }
        },
    )
}

/** The user's cloud already has an owner vault this device isn't part of: explain how to join it. */
@Composable
private fun JoinExistingVaultDialog(
    onDismiss: () -> Unit,
    onScanQr: () -> Unit,
    onPairingCode: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.feature_settings_sync_join_existing_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.feature_settings_sync_join_existing_message))
                TextButton(onClick = onScanQr) {
                    Text(stringResource(R.string.feature_settings_sync_scan_qr))
                }
                TextButton(onClick = onPairingCode) {
                    Text(stringResource(R.string.feature_settings_sync_join_manual))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.feature_settings_sync_dismiss))
            }
        },
    )
}
