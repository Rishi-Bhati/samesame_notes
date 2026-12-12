package org.samesame.notes.feature.settings.selfhost

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.samesame.notes.cloud.deployer.api.DeployError
import org.samesame.notes.cloud.deployer.api.DeployStep
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.designsystem.theme.cappedSp
import org.samesame.notes.feature.settings.GroupCard
import org.samesame.notes.feature.settings.R
import org.samesame.notes.feature.settings.RowDivider
import org.samesame.notes.feature.settings.SectionHeader
import org.samesame.notes.feature.settings.SettingsRow
import org.samesame.notes.feature.settings.SettingsScaffold
import org.samesame.notes.sync.api.SyncSetup

/**
 * Settings > Sync screen (FINDINGS.md screens 1 & 10).
 * Top row: "Use my own free cloud". When already deployed: cloud address, server version,
 * "Update my cloud", "Open my cloud", and "Remove my key".
 */
@Composable
internal fun SyncSettingsPage(
    onBack: () -> Unit,
    onOpenWizard: () -> Unit,
    /** The live sync state: "Paired as owner" comes from it, never from the stored deploy record alone. */
    syncSetup: SyncSetup,
    viewModel: SelfHostWizardViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current

    LaunchedEffect(Unit) {
        viewModel.refreshSyncSummary()
        viewModel.checkForCloudUpdate()
    }

    SettingsScaffold(stringResource(R.string.feature_settings_sync_title), onBack) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding(),
        ) {
            SectionHeader(stringResource(R.string.feature_settings_sync_selfhost_section))
            GroupCard {
                SettingsRow(
                    title = stringResource(R.string.feature_settings_sync_use_own_cloud),
                    summary = stringResource(R.string.feature_settings_sync_use_own_cloud_summary),
                    onClick = {
                        viewModel.startNewWizard()
                        onOpenWizard()
                    },
                )
            }

            val cloud = state.deployedCloud
            if (cloud != null) {
                Spacer(Modifier.height(12.dp))
                SectionHeader(stringResource(R.string.feature_settings_sync_your_cloud_section))
                GroupCard {
                    SettingsRow(
                        title = cloud.url.removePrefix("https://"),
                        summary = cloudRowSummary(cloud, syncSetup, state.updateAvailable, state.bundledVersionLabel),
                        onClick = { openUrl(context, cloud.url) },
                    )
                    RowDivider()
                    SettingsRow(
                        title = stringResource(R.string.feature_settings_sync_update_cloud),
                        summary = when {
                            state.checkingUpdate -> stringResource(R.string.feature_settings_sync_checking_update)
                            state.updateAvailable -> stringResource(
                                R.string.feature_settings_sync_update_available_summary,
                                state.bundledVersionLabel,
                            )
                            else -> stringResource(R.string.feature_settings_sync_up_to_date_summary, cloud.serverVersion)
                        },
                        onClick = {
                            viewModel.startUpdateMyCloud()
                            onOpenWizard()
                        },
                    )
                    RowDivider()
                    SettingsRow(
                        title = stringResource(R.string.feature_settings_sync_open_cloud),
                        onClick = { openUrl(context, cloud.url) },
                    )
                    if (state.hasStoredToken) {
                        RowDivider()
                        SettingsRow(
                            title = stringResource(R.string.feature_settings_sync_remove_key),
                            summary = stringResource(R.string.feature_settings_sync_remove_key_summary),
                            onClick = {
                                viewModel.removeStoredToken()
                                Toast.makeText(
                                    context,
                                    resources.getString(R.string.feature_settings_sync_key_removed_toast),
                                    Toast.LENGTH_SHORT,
                                ).show()
                            },
                        )
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/**
 * Full "Use my own free cloud" wizard flow (FINDINGS.md screens 2–9 & 12).
 */
@Composable
internal fun SelfHostWizardPage(
    onFinish: () -> Unit,
    onAddDevice: () -> Unit = onFinish,
    viewModel: SelfHostWizardViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val title = when (state.stage) {
        WizardStage.Intro -> stringResource(R.string.feature_settings_wizard_intro_title)
        WizardStage.SignUp -> stringResource(R.string.feature_settings_wizard_signup_title)
        WizardStage.TokenGuide -> stringResource(R.string.feature_settings_wizard_token_title)
        WizardStage.PasteToken -> stringResource(R.string.feature_settings_wizard_paste_title)
        WizardStage.ChooseAccount -> stringResource(R.string.feature_settings_wizard_account_title)
        WizardStage.ChooseAddress -> stringResource(R.string.feature_settings_wizard_address_title)
        WizardStage.Deploying -> stringResource(R.string.feature_settings_wizard_deploying_title)
        WizardStage.Done -> stringResource(R.string.feature_settings_wizard_done_title)
        WizardStage.Error -> stringResource(R.string.feature_settings_wizard_error_title)
    }

    SettingsScaffold(
        title = title,
        onBack = {
            if (!viewModel.goBack()) onFinish()
        },
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            when (state.stage) {
                WizardStage.Intro -> IntroStep(
                    onCreateAccount = {
                        viewModel.goToSignUp()
                        openUrl(context, SelfHostWizardStateHolder.CLOUDFLARE_SIGNUP_URL)
                    },
                    onAlreadyHaveAccount = { viewModel.goToTokenGuide() },
                )
                WizardStage.SignUp -> SignUpStep(
                    onOpenSignUp = { openUrl(context, SelfHostWizardStateHolder.CLOUDFLARE_SIGNUP_URL) },
                    onCreatedAccount = { viewModel.goToTokenGuide() },
                )
                WizardStage.TokenGuide -> TokenGuideStep(
                    wantCustomDomain = state.wantCustomDomainToken,
                    onToggleCustomDomain = { viewModel.setWantCustomDomainToken(it) },
                    onOpenTokenPage = { openUrl(context, state.tokenTemplateUrl) },
                    onCopiedToken = { viewModel.goToPasteToken() },
                )
                WizardStage.PasteToken -> PasteTokenStep(
                    state = state,
                    onClipboardSeen = { viewModel.onClipboardText(it) },
                    onAcceptClipboard = { viewModel.acceptClipboardToken() },
                    onDismissClipboard = { viewModel.dismissClipboardOffer() },
                    onTokenChange = { viewModel.onTokenInputChanged(it) },
                    onPasteButton = {
                        val clip = readClipboardText(context)
                        if (clip.isNullOrBlank()) {
                            Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                        } else {
                            viewModel.onTokenInputChanged(clip)
                        }
                    },
                    onSubmit = { viewModel.submitToken() },
                    onReopenTokenPage = { openUrl(context, state.tokenTemplateUrl) },
                )
                WizardStage.ChooseAccount -> ChooseAccountStep(
                    state = state,
                    onPickAccount = { viewModel.selectAccount(it) },
                )
                WizardStage.ChooseAddress -> ChooseAddressStep(
                    state = state,
                    onSelectMode = { viewModel.selectAddressMode(it) },
                    onSubdomainChanged = { viewModel.onSubdomainChanged(it) },
                    onCustomPrefixChanged = { viewModel.onCustomPrefixChanged(it) },
                    onSelectZone = { viewModel.selectZone(it) },
                    onDeploy = { viewModel.startDeploy() },
                )
                WizardStage.Deploying -> DeployingStep(state = state)
                WizardStage.Done -> DoneStep(
                    state = state,
                    onOpenWebApp = { webUrl -> openUrl(context, webUrl) },
                    onCopyWebAppUrl = { webUrl ->
                        copyToClipboard(context, "SameSame web app", webUrl)
                        Toast.makeText(context, R.string.feature_settings_sync_web_app_copied_toast, Toast.LENGTH_SHORT).show()
                    },
                    onCopySetupCode = { code ->
                        copyToClipboard(context, "SameSame setup code", code)
                        Toast.makeText(context, "Setup code copied", Toast.LENGTH_SHORT).show()
                    },
                    onRetryPairing = { viewModel.retryOwnerPairing() },
                    onAddDevice = onAddDevice,
                    onDone = onFinish,
                )
                WizardStage.Error -> ErrorStep(
                    error = state.error,
                    onAction = { viewModel.recoverFromError() },
                    onOpenDashboard = { openUrl(context, SelfHostWizardStateHolder.CLOUDFLARE_DASHBOARD_URL) },
                    onOpenTokenPage = { openUrl(context, state.tokenTemplateUrl) },
                    onOpenUrl = { url -> openUrl(context, url) },
                )
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun IntroStep(
    onCreateAccount: () -> Unit,
    onAlreadyHaveAccount: () -> Unit,
) {
    val colors = SameSameTheme.colors
    var showWhatIsCloudflare by rememberSaveable { mutableStateOf(false) }

    Text(
        "SameSame can run its server in your own Cloudflare account. Cloudflare's free plan is enough for a family's notes. You will need a Cloudflare account (free). There is no card and nothing to install.",
        fontSize = cappedSp(15f),
        color = colors.textPrimary,
    )
    GroupCard {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("1. Create a free Cloudflare account (we open the page).", fontSize = cappedSp(15f), color = colors.textPrimary)
            Text("2. Let SameSame create a key for your account (2 buttons).", fontSize = cappedSp(15f), color = colors.textPrimary)
            Text("3. We set up your cloud and show you its address.", fontSize = cappedSp(15f), color = colors.textPrimary)
        }
    }
    TextButton(onClick = { showWhatIsCloudflare = !showWhatIsCloudflare }) {
        Text(if (showWhatIsCloudflare) "Hide: What is Cloudflare?" else "What is Cloudflare?")
    }
    if (showWhatIsCloudflare) {
        GroupCard {
            Text(
                "Cloudflare is a large internet infrastructure company that hosts small personal servers for free. Your notes stay encrypted on your device before they ever leave it, so neither Cloudflare nor anyone else can read them.",
                fontSize = cappedSp(14f),
                color = colors.textSecondary,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
    Button(onClick = onCreateAccount, modifier = Modifier.fillMaxWidth()) {
        Text("Create a Cloudflare account")
    }
    OutlinedButton(onClick = onAlreadyHaveAccount, modifier = Modifier.fillMaxWidth()) {
        Text("I already have an account")
    }
}

@Composable
private fun SignUpStep(
    onOpenSignUp: () -> Unit,
    onCreatedAccount: () -> Unit,
) {
    val colors = SameSameTheme.colors
    Text(
        "Create your free Cloudflare account in the browser, then open the verification email Cloudflare sends you and tap the link inside.",
        fontSize = cappedSp(15f),
        color = colors.textPrimary,
    )
    GroupCard {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("1. Enter your email and a password.", fontSize = cappedSp(14f), color = colors.textPrimary)
            Text("2. Tap Create Account (no card needed).", fontSize = cappedSp(14f), color = colors.textPrimary)
            Text("3. Verify your email address from your inbox.", fontSize = cappedSp(14f), color = colors.textPrimary)
        }
    }
    OutlinedButton(onClick = onOpenSignUp, modifier = Modifier.fillMaxWidth()) {
        Text("Open Cloudflare sign-up again")
    }
    Button(onClick = onCreatedAccount, modifier = Modifier.fillMaxWidth()) {
        Text("I've created my account")
    }
}

@Composable
private fun TokenGuideStep(
    wantCustomDomain: Boolean,
    onToggleCustomDomain: (Boolean) -> Unit,
    onOpenTokenPage: () -> Unit,
    onCopiedToken: () -> Unit,
) {
    val colors = SameSameTheme.colors
    Text(
        "We'll open Cloudflare's Create Token page with the exact permissions already filled in. The key stays in your phone's secure keystore until you remove it.",
        fontSize = cappedSp(15f),
        color = colors.textPrimary,
    )
    GroupCard {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("On Cloudflare's page:", fontSize = cappedSp(14f), fontWeight = FontWeight.Bold, color = colors.textPrimary)
            Text("1. Check the permissions are filled in (Workers Scripts: Edit, Account Settings: Read).", fontSize = cappedSp(14f), color = colors.textPrimary)
            Text("2. Scroll down and tap Continue to summary.", fontSize = cappedSp(14f), color = colors.textPrimary)
            Text("3. Tap Create Token.", fontSize = cappedSp(14f), color = colors.textPrimary)
            Text("4. Tap Copy (starts with cfut_).", fontSize = cappedSp(14f), color = colors.textPrimary)
        }
    }
    GroupCard {
        SettingsRow(
            title = "Include my own domain permission",
            summary = "Adds Zone: Read so you can attach a domain already on Cloudflare.",
            checked = wantCustomDomain,
            onChecked = onToggleCustomDomain,
        )
    }
    Button(onClick = onOpenTokenPage, modifier = Modifier.fillMaxWidth()) {
        Text("Open Cloudflare permission page")
    }
    OutlinedButton(onClick = onCopiedToken, modifier = Modifier.fillMaxWidth()) {
        Text("I've copied the key")
    }
}

@Composable
private fun PasteTokenStep(
    state: SelfHostWizardUiState,
    onClipboardSeen: (String?) -> Unit,
    onAcceptClipboard: () -> Unit,
    onDismissClipboard: () -> Unit,
    onTokenChange: (String) -> Unit,
    onPasteButton: () -> Unit,
    onSubmit: () -> Unit,
    onReopenTokenPage: () -> Unit,
) {
    val colors = SameSameTheme.colors
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // Check clipboard on entry and whenever the user returns from Cloudflare's browser tab.
    LaunchedEffect(Unit) {
        onClipboardSeen(readClipboardText(context))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                onClipboardSeen(readClipboardText(context))
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (state.clipboardTokenOffer != null) {
        GroupCard {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "We can see the key you copied. Use it?",
                    fontSize = cappedSp(15f),
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onAcceptClipboard, enabled = !state.validatingToken) {
                        Text("Use copied key")
                    }
                    TextButton(onClick = onDismissClipboard) {
                        Text("Not now")
                    }
                }
            }
        }
    }

    Text(
        "Paste the key from Cloudflare below. It is saved straight into Android Keystore and never logged.",
        fontSize = cappedSp(14f),
        color = colors.textSecondary,
    )
    OutlinedTextField(
        value = state.tokenInput,
        onValueChange = onTokenChange,
        label = { Text("Cloudflare API key") },
        placeholder = { Text("cfut_...") },
        singleLine = true,
        enabled = !state.validatingToken,
        modifier = Modifier.fillMaxWidth(),
    )
    state.tokenError?.let { tokenError ->
        Text(tokenError, fontSize = cappedSp(13.5f), color = MaterialTheme.colorScheme.error)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(
            onClick = onPasteButton,
            enabled = !state.validatingToken,
            modifier = Modifier.weight(1f),
        ) {
            Text("Paste from clipboard")
        }
        Button(
            onClick = onSubmit,
            enabled = !state.validatingToken && state.tokenInput.isNotBlank(),
            modifier = Modifier.weight(1f),
        ) {
            if (state.validatingToken) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
                Text("Continue")
            }
        }
    }
    TextButton(onClick = onReopenTokenPage) {
        Text("Where do I find this?")
    }
}

@Composable
private fun ChooseAccountStep(
    state: SelfHostWizardUiState,
    onPickAccount: (String) -> Unit,
) {
    val colors = SameSameTheme.colors
    Text(
        "Your key can see more than one Cloudflare account. Choose the one for SameSame Cloud.",
        fontSize = cappedSp(15f),
        color = colors.textPrimary,
    )
    GroupCard {
        state.accounts.forEachIndexed { idx, account ->
            if (idx > 0) RowDivider()
            SettingsRow(
                title = account.name.ifBlank { account.id },
                summary = account.id,
                onClick = { onPickAccount(account.id) },
            )
        }
    }
}

@Composable
private fun ChooseAddressStep(
    state: SelfHostWizardUiState,
    onSelectMode: (AddressMode) -> Unit,
    onSubdomainChanged: (String) -> Unit,
    onCustomPrefixChanged: (String) -> Unit,
    onSelectZone: (org.samesame.notes.cloud.deployer.api.ZoneRef) -> Unit,
    onDeploy: () -> Unit,
) {
    val colors = SameSameTheme.colors
    Text(
        "Pick the web address for your SameSame Cloud.",
        fontSize = cappedSp(15f),
        color = colors.textPrimary,
    )

    GroupCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelectMode(AddressMode.FreeWorkersDev) },
            ) {
                RadioButton(
                    selected = state.addressMode == AddressMode.FreeWorkersDev,
                    onClick = { onSelectMode(AddressMode.FreeWorkersDev) },
                )
                Column {
                    Text("Free address (recommended)", fontSize = cappedSp(15.5f), fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
                    Text(
                        state.freeAddressPreview,
                        fontSize = cappedSp(13f),
                        color = colors.textSecondary,
                    )
                }
            }
            if (state.addressMode == AddressMode.FreeWorkersDev) {
                Text(
                    "Cloudflare gives each account one workers.dev name used for all its apps. Your cloud address is always https://samesame-cloud.<that name>.workers.dev.",
                    fontSize = cappedSp(13f),
                    color = colors.textSecondary,
                )
                if (state.loadingAccountSubdomain) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text("Checking your Cloudflare account…", fontSize = cappedSp(13.5f), color = colors.textSecondary)
                    }
                } else if (state.hasExistingWorkersDevSubdomain) {
                    Text(
                        "This Cloudflare account already has the workers.dev name \"${state.existingAccountSubdomain}\".",
                        fontSize = cappedSp(13.5f),
                        color = colors.textPrimary,
                    )
                    Text(
                        "Final address: ${state.freeAddressPreview}",
                        fontSize = cappedSp(13.5f),
                        fontWeight = FontWeight.Medium,
                        color = colors.textPrimary,
                    )
                } else {
                    OutlinedTextField(
                        value = state.proposedSubdomain,
                        onValueChange = onSubdomainChanged,
                        label = { Text("Account workers.dev name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "Final address: ${state.freeAddressPreview}",
                        fontSize = cappedSp(13.5f),
                        fontWeight = FontWeight.Medium,
                        color = colors.textPrimary,
                    )
                }
            }
        }
    }

    GroupCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelectMode(AddressMode.CustomDomain) },
            ) {
                RadioButton(
                    selected = state.addressMode == AddressMode.CustomDomain,
                    onClick = { onSelectMode(AddressMode.CustomDomain) },
                )
                Column {
                    Text("My own address", fontSize = cappedSp(15.5f), fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
                    Text("A domain already on this Cloudflare account", fontSize = cappedSp(13f), color = colors.textSecondary)
                }
            }
            if (state.addressMode == AddressMode.CustomDomain) {
                if (state.loadingZones) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text("Loading domains…", fontSize = cappedSp(13.5f), color = colors.textSecondary)
                    }
                } else if (state.zones.isNotEmpty()) {
                    state.zones.forEach { zone ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectZone(zone) },
                        ) {
                            RadioButton(
                                selected = state.selectedZone?.id == zone.id,
                                onClick = { onSelectZone(zone) },
                            )
                            Text(zone.name, fontSize = cappedSp(14.5f), color = colors.textPrimary)
                        }
                    }
                    OutlinedTextField(
                        value = state.customSubdomainPrefix,
                        onValueChange = onCustomPrefixChanged,
                        label = { Text("Subdomain (e.g. notes)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    state.customHostnamePreview?.let { preview ->
                        Text("Address: https://$preview", fontSize = cappedSp(13.5f), color = colors.textSecondary)
                    }
                }
                state.zonesError?.let { zonesError ->
                    Text(zonesError, fontSize = cappedSp(13.5f), color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }

    Button(onClick = onDeploy, modifier = Modifier.fillMaxWidth()) {
        Text("Set up my cloud")
    }
}

@Composable
private fun DeployingStep(state: SelfHostWizardUiState) {
    val colors = SameSameTheme.colors
    Text(
        "You can leave this screen; we will finish in the background.",
        fontSize = cappedSp(14f),
        color = colors.textSecondary,
    )
    GroupCard {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            DeployStep.entries.forEach { step ->
                val done = step in state.completedSteps
                val active = state.currentStep == step
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
                        when {
                            done -> Text("✓", fontSize = cappedSp(15f), fontWeight = FontWeight.Bold, color = colors.accent)
                            active -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            else -> Text("•", fontSize = cappedSp(15f), color = colors.textTertiary)
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(
                            step.label,
                            fontSize = cappedSp(15f),
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (done || active) colors.textPrimary else colors.textTertiary,
                        )
                        if (active && state.progressDetail.isNotBlank()) {
                            Text(state.progressDetail, fontSize = cappedSp(12.5f), color = colors.textSecondary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DoneStep(
    state: SelfHostWizardUiState,
    onOpenWebApp: (String) -> Unit,
    onCopyWebAppUrl: (String) -> Unit,
    onCopySetupCode: (String) -> Unit,
    onRetryPairing: () -> Unit,
    onAddDevice: () -> Unit,
    onDone: () -> Unit,
) {
    val colors = SameSameTheme.colors
    val url = state.deployedUrl ?: state.deployedCloud?.url.orEmpty()
    val webAppUrl = formatWebAppUrl(url)

    GroupCard {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Your cloud is at", fontSize = cappedSp(13.5f), color = colors.textSecondary)
            Text(url.removePrefix("https://"), fontSize = cappedSp(17f), fontWeight = FontWeight.Bold, color = colors.textPrimary)
            state.serverVersion?.let { v ->
                Text("Server $v", fontSize = cappedSp(13f), color = colors.textTertiary)
            }
        }
    }

    if (webAppUrl.isNotEmpty()) {
        GroupCard {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Your web app: $webAppUrl",
                    fontSize = cappedSp(15f),
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                )
                Text(
                    "Open this address in any browser to view and edit your notes.",
                    fontSize = cappedSp(13f),
                    color = colors.textSecondary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = { onCopyWebAppUrl(webAppUrl) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.feature_settings_sync_web_app_copy))
                    }
                    OutlinedButton(
                        onClick = { onOpenWebApp(webAppUrl) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.feature_settings_sync_web_app_open))
                    }
                }
            }
        }
    }

    val code = state.setupCode
    if (code != null) {
        GroupCard {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Setup code", fontSize = cappedSp(13.5f), color = colors.textSecondary)
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.background)
                        .padding(12.dp),
                ) {
                    Text(
                        code,
                        fontFamily = FontFamily.Monospace,
                        fontSize = cappedSp(15f),
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary,
                    )
                }
                Text(
                    "This code turns this device into the owner. Write it down: Cloudflare never shows it again.",
                    fontSize = cappedSp(13f),
                    color = colors.textSecondary,
                )
                OutlinedButton(onClick = { onCopySetupCode(code) }) {
                    Text("Copy setup code")
                }
            }
        }
    }

    when (state.pairingState) {
        PairingState.Pairing -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Text("Pairing this device as the owner…", fontSize = cappedSp(14f), color = colors.textPrimary)
        }
        PairingState.Paired -> if (state.movedFromPreviousCloud) {
            GroupCard {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.feature_settings_sync_moved_devices_title),
                        fontSize = cappedSp(15f),
                        fontWeight = FontWeight.SemiBold,
                        color = colors.accent,
                    )
                    Text(
                        stringResource(R.string.feature_settings_sync_moved_devices_summary),
                        fontSize = cappedSp(13.5f),
                        color = colors.textSecondary,
                    )
                    Button(onClick = onAddDevice, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.feature_settings_sync_moved_add_device))
                    }
                }
            }
        } else {
            Text(
                "This device is paired as the owner of your cloud.",
                fontSize = cappedSp(14.5f),
                fontWeight = FontWeight.Medium,
                color = colors.accent,
            )
        }
        PairingState.Failed -> GroupCard {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Cloud is live, but pairing this device failed: ${state.pairingError.orEmpty()}",
                    fontSize = cappedSp(14f),
                    color = MaterialTheme.colorScheme.error,
                )
                OutlinedButton(onClick = onRetryPairing) {
                    Text("Try pairing again")
                }
            }
        }
        PairingState.Idle -> Unit
    }

    Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) {
        Text("Done")
    }
}

@Composable
private fun ErrorStep(
    error: DeployError?,
    onAction: () -> Unit,
    onOpenDashboard: () -> Unit,
    onOpenTokenPage: () -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    val colors = SameSameTheme.colors
    GroupCard {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                error?.userMessage ?: "Something went wrong while setting up your cloud.",
                fontSize = cappedSp(15f),
                color = colors.textPrimary,
            )
            when (error) {
                is DeployError.UploadRejected -> error.code?.let {
                    Text("Cloudflare code: $it", fontSize = cappedSp(13f), color = colors.textTertiary)
                }
                is DeployError.AccountBlocked -> error.code?.let {
                    Text("Cloudflare code: $it", fontSize = cappedSp(13f), color = colors.textTertiary)
                }
                else -> Unit
            }
        }
    }

    when (error) {
        is DeployError.AccountBlocked -> {
            OutlinedButton(onClick = onOpenDashboard, modifier = Modifier.fillMaxWidth()) {
                Text("Open Cloudflare dashboard")
            }
            Button(onClick = onAction, modifier = Modifier.fillMaxWidth()) {
                Text("Try again")
            }
        }
        is DeployError.MissingPermission -> {
            OutlinedButton(onClick = onOpenTokenPage, modifier = Modifier.fillMaxWidth()) {
                Text("Create a new key from SameSame link")
            }
            Button(onClick = onAction, modifier = Modifier.fillMaxWidth()) {
                Text("Back to key step")
            }
        }
        is DeployError.HealthCheckFailed -> {
            OutlinedButton(onClick = { onOpenUrl(error.url) }, modifier = Modifier.fillMaxWidth()) {
                Text("Open my cloud address")
            }
            Button(onClick = onAction, modifier = Modifier.fillMaxWidth()) {
                Text("Try again")
            }
        }
        is DeployError.AddressNameTaken,
        is DeployError.ZoneNotFound,
        is DeployError.HostnameInUse,
        -> Button(onClick = onAction, modifier = Modifier.fillMaxWidth()) {
            Text("Choose another address")
        }
        is DeployError.InvalidToken,
        is DeployError.NoAccount,
        -> Button(onClick = onAction, modifier = Modifier.fillMaxWidth()) {
            Text("Paste key again")
        }
        else -> Button(onClick = onAction, modifier = Modifier.fillMaxWidth()) {
            Text("Try again")
        }
    }
}

/**
 * The "your cloud" row summary. The connection part is derived from the live [setup] (as Settings > Sync does in
 * SyncSettings.kt): a stored "paired as owner" flag alone says nothing once sync is off or points elsewhere.
 */
internal fun cloudRowSummary(
    cloud: DeployedCloudInfo,
    setup: SyncSetup,
    updateAvailable: Boolean,
    bundledVersionLabel: String,
): String = buildString {
    append("Server ${cloud.serverVersion}")
    cloud.serverBuild?.let { append(" ($it)") }
    when (val connection = deriveOwnCloudConnection(cloud, setup)) {
        is OwnCloudConnection.Connected -> append(if (connection.asOwner) " • Paired as owner" else " • Connected")
        is OwnCloudConnection.NotConnected -> append(" • Not connected")
    }
    if (updateAvailable) append(" • Update available ($bundledVersionLabel)")
}

private fun openUrl(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, url, Toast.LENGTH_LONG).show()
    }
}

private fun readClipboardText(context: Context): String? {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
    val clip = cm.primaryClip ?: return null
    if (clip.itemCount <= 0) return null
    return clip.getItemAt(0).coerceToText(context)?.toString()
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}
