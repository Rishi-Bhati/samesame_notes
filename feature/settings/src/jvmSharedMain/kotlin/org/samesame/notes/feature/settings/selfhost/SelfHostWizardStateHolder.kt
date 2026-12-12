package org.samesame.notes.feature.settings.selfhost

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.samesame.notes.cloud.deployer.api.AccountRef
import org.samesame.notes.cloud.deployer.api.AccountsResult
import org.samesame.notes.cloud.deployer.api.AddressChoice
import org.samesame.notes.cloud.deployer.api.CloudDeployer
import org.samesame.notes.cloud.deployer.api.DeployError
import org.samesame.notes.cloud.deployer.api.DeployProgress
import org.samesame.notes.cloud.deployer.api.DeployRandom
import org.samesame.notes.cloud.deployer.api.DeployRequest
import org.samesame.notes.cloud.deployer.api.DeployResult
import org.samesame.notes.cloud.deployer.api.DeployStep
import org.samesame.notes.cloud.deployer.api.InspectResult
import org.samesame.notes.cloud.deployer.api.ZoneRef
import org.samesame.notes.cloud.deployer.api.ZonesResult
import org.samesame.notes.cloud.deployer.cloudflare.TokenLink

/**
 * Screens of the "Use my own free cloud" wizard (matches `cloud/deployer/FINDINGS.md` screens 2–9 & 12).
 */
enum class WizardStage {
    Intro,
    SignUp,
    TokenGuide,
    PasteToken,
    ChooseAccount,
    ChooseAddress,
    Deploying,
    Done,
    Error,
}

enum class AddressMode {
    FreeWorkersDev,
    CustomDomain,
}

enum class PairingState {
    Idle,
    Pairing,
    Paired,
    Failed,
}

/** What Settings > Sync asks next when "Connect this device" can't pair on its own. */
enum class ConnectPrompt {
    /** The cloud has no owner yet as far as this device knows: type the setup code shown after the deploy. */
    SetupCode,

    /** The cloud already has an owner vault: join it (pairing code from a connected device + recovery words). */
    JoinExisting,
}

data class SelfHostWizardUiState(
    // Settings > Sync summary state
    val deployedCloud: DeployedCloudInfo? = null,
    val hasStoredToken: Boolean = false,
    val bundledVersion: String = "0.2.0",
    /** Fingerprint of the bundled server code (`bundle.json` `build`); an older cloud differs even at the same version. */
    val bundledBuild: String? = null,
    val updateAvailable: Boolean = false,
    val checkingUpdate: Boolean = false,
    val isUpdating: Boolean = false,
    val needsTokenForUpdate: Boolean = false,

    // Wizard navigation & step state
    val stage: WizardStage = WizardStage.Intro,
    val tokenInput: String = "",
    val clipboardTokenOffer: String? = null,
    val validatingToken: Boolean = false,
    val tokenError: String? = null,
    val wantCustomDomainToken: Boolean = false,

    // Account selection (only shown when token sees > 1 account)
    val accounts: List<AccountRef> = emptyList(),
    val selectedAccountId: String? = null,

    // Address choice
    val addressMode: AddressMode = AddressMode.FreeWorkersDev,
    val existingAccountSubdomain: String? = null,
    val loadingAccountSubdomain: Boolean = false,
    val proposedSubdomain: String = "",
    val customSubdomainPrefix: String = "notes",
    val zones: List<ZoneRef> = emptyList(),
    val loadingZones: Boolean = false,
    val selectedZone: ZoneRef? = null,
    val zonesError: String? = null,

    // Deploy / update progress
    val currentStep: DeployStep? = null,
    val completedSteps: Set<DeployStep> = emptySet(),
    val progressDetail: String = "",

    // Result & owner pairing
    val deployedUrl: String? = null,
    val setupCode: String? = null,
    val serverVersion: String? = null,
    val deployNotes: List<String> = emptyList(),
    val pairingState: PairingState = PairingState.Idle,
    val pairingError: String? = null,
    val movedFromPreviousCloud: Boolean = false,
    val connectPrompt: ConnectPrompt? = null,

    // Error state
    val error: DeployError? = null,
) {
    val tokenTemplateUrl: String
        get() = TokenLink.create(
            permissions = if (wantCustomDomainToken) TokenLink.CUSTOM_DOMAIN else TokenLink.FREE_ADDRESS,
        )

    /** "0.2.0 (a476465e6ba4)" for the "Update available" line. */
    val bundledVersionLabel: String
        get() = bundledBuild?.let { "$bundledVersion ($it)" } ?: bundledVersion

    val hasExistingWorkersDevSubdomain: Boolean
        get() = !existingAccountSubdomain.isNullOrBlank()

    val freeAddressPreview: String
        get() = SelfHostWizardStateHolder.formatWorkersDevPreview(
            existingAccountSubdomain = existingAccountSubdomain,
            proposedSubdomain = proposedSubdomain,
        )

    val customHostnamePreview: String?
        get() {
            val zone = selectedZone?.name ?: return null
            val prefix = customSubdomainPrefix.trim().lowercase()
            return if (prefix.isEmpty()) zone else "$prefix.$zone"
        }
}

/**
 * Shared state holder for Settings > Sync and the "Use my own free cloud" wizard.
 *
 * Pure Kotlin (no Android classes) so all wizard transitions, error handling, clipboard detection,
 * owner pairing, and "Update my cloud" logic are covered by fast JVM unit tests.
 * Long-running deploys run on [backgroundScope] so leaving the screen never cancels the deploy.
 */
open class SelfHostWizardStateHolder(
    private val deployer: CloudDeployer,
    private val tokenStore: CloudTokenStore,
    private val configStore: CloudDeployConfigStore,
    private val bundleProvider: WorkerBundleProvider,
    private val ownerPairer: CloudOwnerPairer,
    private val random: DeployRandom,
    private val deviceName: String = "This device",
    private val backgroundScope: CoroutineScope? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val _state = MutableStateFlow(initialState())
    val state: StateFlow<SelfHostWizardUiState> = _state.asStateFlow()

    private var activeDeployJob: Job? = null

    private fun runScope(): CoroutineScope = backgroundScope ?: viewModelScope

    private fun initialState(): SelfHostWizardUiState {
        val deployed = configStore.load()
        val hasToken = tokenStore.hasToken()
        val bundle = runCatching { bundleProvider.loadBundle() }.getOrNull()
        val bundled = bundle?.version ?: "0.2.0"
        return SelfHostWizardUiState(
            deployedCloud = deployed,
            hasStoredToken = hasToken,
            bundledVersion = bundled,
            bundledBuild = bundle?.build,
            updateAvailable = isUpdateAvailable(deployed, bundled, bundle?.build),
            proposedSubdomain = "samesame-${random.newShortId()}",
        )
    }

    fun refreshSyncSummary() {
        val deployed = configStore.load()
        val hasToken = tokenStore.hasToken()
        val bundle = runCatching { bundleProvider.loadBundle() }.getOrNull()
        val bundled = bundle?.version ?: _state.value.bundledVersion
        _state.update {
            it.copy(
                deployedCloud = deployed,
                hasStoredToken = hasToken,
                bundledVersion = bundled,
                bundledBuild = bundle?.build ?: it.bundledBuild,
                updateAvailable = isUpdateAvailable(deployed, bundled, bundle?.build ?: it.bundledBuild),
            )
        }
    }

    /** Calls `CloudDeployer.inspect` in the background to check whether an update is available on Cloudflare. */
    fun checkForCloudUpdate() {
        val deployed = configStore.load() ?: return
        val token = tokenStore.loadToken() ?: return
        if (_state.value.checkingUpdate) return
        _state.update { it.copy(checkingUpdate = true) }
        viewModelScope.launch {
            val result = withContext(ioDispatcher) {
                val bundle = bundleProvider.loadBundle()
                val address = if (deployed.isCustomDomain && deployed.customZoneName != null) {
                    val host = deployed.url.removePrefix("https://").removePrefix("http://").substringBefore('/')
                    AddressChoice.CustomDomain(host, deployed.customZoneName)
                } else {
                    AddressChoice.WorkersDev(deployed.accountSubdomain)
                }
                deployer.inspect(
                    DeployRequest(
                        token = token,
                        bundle = bundle,
                        address = address,
                        workerName = deployed.workerName,
                        accountId = deployed.accountId,
                    ),
                )
            }
            when (result) {
                is InspectResult.Found if !result.deployed -> {
                    // The Worker is gone from Cloudflare: there is nothing to update (deploy it again instead).
                    _state.update { it.copy(checkingUpdate = false, updateAvailable = false) }
                }
                is InspectResult.Found -> {
                    val reachable = result.serverVersion != null
                    val updated = deployed.copy(
                        serverVersion = result.serverVersion ?: deployed.serverVersion,
                        // Only a health answer can say "no build"; an unreachable cloud keeps what we knew.
                        serverBuild = if (reachable) result.serverBuild else deployed.serverBuild,
                        accountSubdomain = result.accountSubdomain ?: deployed.accountSubdomain,
                    )
                    configStore.save(updated)
                    _state.update {
                        it.copy(
                            deployedCloud = updated,
                            checkingUpdate = false,
                            updateAvailable = isUpdateAvailable(updated, it.bundledVersion, it.bundledBuild),
                        )
                    }
                }
                is InspectResult.Failure -> {
                    _state.update { it.copy(checkingUpdate = false) }
                }
            }
        }
    }

    // ---------------------------------------------------------------- wizard navigation

    fun startNewWizard() {
        // If a deploy is already running in the background, resume showing its progress!
        if (activeDeployJob?.isActive == true) {
            _state.update { it.copy(stage = WizardStage.Deploying) }
            return
        }
        _state.update {
            it.copy(
                stage = WizardStage.Intro,
                tokenInput = "",
                clipboardTokenOffer = null,
                validatingToken = false,
                tokenError = null,
                accounts = emptyList(),
                selectedAccountId = null,
                addressMode = AddressMode.FreeWorkersDev,
                existingAccountSubdomain = null,
                loadingAccountSubdomain = false,
                proposedSubdomain = "samesame-${random.newShortId()}",
                zones = emptyList(),
                selectedZone = null,
                zonesError = null,
                currentStep = null,
                completedSteps = emptySet(),
                progressDetail = "",
                error = null,
                isUpdating = false,
                needsTokenForUpdate = false,
                pairingState = PairingState.Idle,
                pairingError = null,
                movedFromPreviousCloud = false,
                connectPrompt = null,
            )
        }
    }

    fun goToSignUp() = _state.update { it.copy(stage = WizardStage.SignUp) }

    fun goToTokenGuide(customDomain: Boolean = _state.value.wantCustomDomainToken) =
        _state.update { it.copy(stage = WizardStage.TokenGuide, wantCustomDomainToken = customDomain, tokenError = null) }

    fun setWantCustomDomainToken(customDomain: Boolean) =
        _state.update { it.copy(wantCustomDomainToken = customDomain) }

    fun goToPasteToken() = _state.update { it.copy(stage = WizardStage.PasteToken, tokenError = null, error = null) }

    fun goBack(): Boolean {
        val current = _state.value.stage
        val previous = when (current) {
            WizardStage.Intro -> return false
            WizardStage.SignUp -> WizardStage.Intro
            WizardStage.TokenGuide -> WizardStage.Intro
            WizardStage.PasteToken -> WizardStage.TokenGuide
            WizardStage.ChooseAccount -> WizardStage.PasteToken
            WizardStage.ChooseAddress -> if (_state.value.accounts.size > 1) WizardStage.ChooseAccount else WizardStage.PasteToken
            WizardStage.Deploying -> return false // let user leave screen while deploy continues in background
            WizardStage.Done -> return false
            WizardStage.Error -> if (_state.value.isUpdating) return false else WizardStage.ChooseAddress
        }
        _state.update { it.copy(stage = previous, error = null, tokenError = null) }
        return true
    }

    // ---------------------------------------------------------------- clipboard & token validation

    /** Inspects clipboard text and offers to use it if it looks like a Cloudflare API token. */
    fun onClipboardText(clipText: String?) {
        val candidate = clipText?.trim().orEmpty()
        if (looksLikeCloudflareToken(candidate) && candidate != _state.value.tokenInput) {
            _state.update { it.copy(clipboardTokenOffer = candidate) }
        }
    }

    fun acceptClipboardToken() {
        val offered = _state.value.clipboardTokenOffer ?: return
        _state.update { it.copy(tokenInput = offered, clipboardTokenOffer = null, tokenError = null) }
        submitToken(offered)
    }

    fun dismissClipboardOffer() = _state.update { it.copy(clipboardTokenOffer = null) }

    fun onTokenInputChanged(value: String) = _state.update { it.copy(tokenInput = value, tokenError = null) }

    /**
     * Validates the pasted token via `GET /accounts`.
     * Immediately writes valid tokens to [CloudTokenStore] (Android Keystore) and never logs them.
     */
    fun submitToken(rawToken: String = _state.value.tokenInput) {
        val token = rawToken.trim()
        if (token.isEmpty()) {
            _state.update { it.copy(tokenError = "Paste the key you copied from Cloudflare.") }
            return
        }
        if (_state.value.validatingToken) return
        _state.update { it.copy(tokenInput = token, validatingToken = true, tokenError = null, error = null) }

        viewModelScope.launch {
            val result = withContext(ioDispatcher) { deployer.listAccounts(token) }
            when (result) {
                is AccountsResult.Found -> {
                    tokenStore.saveToken(token)
                    _state.update { it.copy(validatingToken = false, hasStoredToken = true, tokenInput = "") }
                    if (_state.value.needsTokenForUpdate) {
                        _state.update { it.copy(needsTokenForUpdate = false) }
                        startUpdateWithToken(token)
                        return@launch
                    }
                    val accounts = result.accounts
                    if (accounts.size == 1) {
                        val accountId = accounts.single().id
                        _state.update {
                            it.copy(
                                accounts = accounts,
                                selectedAccountId = accountId,
                                stage = WizardStage.ChooseAddress,
                            )
                        }
                        loadAccountSubdomain(accountId)
                        if (_state.value.wantCustomDomainToken) {
                            selectAddressMode(AddressMode.CustomDomain)
                        }
                    } else {
                        _state.update {
                            it.copy(
                                accounts = accounts,
                                selectedAccountId = accounts.firstOrNull()?.id,
                                stage = WizardStage.ChooseAccount,
                            )
                        }
                    }
                }
                is AccountsResult.Failure -> {
                    val err = result.error
                    when (err) {
                        is DeployError.InvalidToken -> _state.update {
                            it.copy(
                                validatingToken = false,
                                tokenError = "That key does not work. Copy it again from Cloudflare.",
                            )
                        }
                        is DeployError.AccountBlocked,
                        is DeployError.MissingPermission,
                        is DeployError.NoAccount,
                        is DeployError.Network,
                        -> _state.update {
                            it.copy(
                                validatingToken = false,
                                error = err,
                                stage = WizardStage.Error,
                            )
                        }
                        else -> _state.update {
                            it.copy(
                                validatingToken = false,
                                tokenError = err.userMessage,
                            )
                        }
                    }
                }
            }
        }
    }

    fun selectAccount(accountId: String) {
        _state.update {
            it.copy(
                selectedAccountId = accountId,
                stage = WizardStage.ChooseAddress,
                existingAccountSubdomain = null,
                loadingAccountSubdomain = false,
                zones = emptyList(),
                selectedZone = null,
            )
        }
        loadAccountSubdomain(accountId)
        if (_state.value.wantCustomDomainToken) {
            selectAddressMode(AddressMode.CustomDomain)
        }
    }

    private fun loadAccountSubdomain(accountId: String) {
        val token = tokenStore.loadToken() ?: return
        _state.update { it.copy(loadingAccountSubdomain = true, existingAccountSubdomain = null) }
        viewModelScope.launch {
            val foundSubdomain = withContext(ioDispatcher) {
                val bundle = runCatching { bundleProvider.loadBundle() }.getOrNull() ?: return@withContext null
                val res = deployer.inspect(
                    DeployRequest(
                        token = token,
                        bundle = bundle,
                        address = AddressChoice.WorkersDev(null),
                        workerName = DeployRequest.DEFAULT_WORKER_NAME,
                        accountId = accountId,
                    ),
                )
                (res as? InspectResult.Found)?.accountSubdomain?.takeIf { it.isNotBlank() }
            }
            _state.update { current ->
                if (current.selectedAccountId != accountId) {
                    current
                } else {
                    current.copy(
                        loadingAccountSubdomain = false,
                        existingAccountSubdomain = foundSubdomain,
                    )
                }
            }
        }
    }

    // ---------------------------------------------------------------- address choice

    fun selectAddressMode(mode: AddressMode) {
        _state.update { it.copy(addressMode = mode, zonesError = null) }
        if (mode == AddressMode.CustomDomain && _state.value.zones.isEmpty()) {
            loadZones()
        }
    }

    fun onSubdomainChanged(value: String) =
        _state.update { it.copy(proposedSubdomain = value.lowercase().filter { c -> c in 'a'..'z' || c in '0'..'9' || c == '-' }) }

    fun onCustomPrefixChanged(value: String) =
        _state.update { it.copy(customSubdomainPrefix = value.lowercase().filter { c -> c in 'a'..'z' || c in '0'..'9' || c == '-' }) }

    fun selectZone(zone: ZoneRef) = _state.update { it.copy(selectedZone = zone, zonesError = null) }

    fun loadZones() {
        val token = tokenStore.loadToken() ?: return
        val accountId = _state.value.selectedAccountId ?: return
        if (_state.value.loadingZones) return
        _state.update { it.copy(loadingZones = true, zonesError = null) }
        viewModelScope.launch {
            val res = withContext(ioDispatcher) { deployer.listZones(token, accountId) }
            when (res) {
                is ZonesResult.Found -> _state.update {
                    it.copy(
                        loadingZones = false,
                        zones = res.zones,
                        selectedZone = res.zones.firstOrNull(),
                        zonesError = if (res.zones.isEmpty()) {
                            "No domains are on this Cloudflare account yet. Add your domain in Cloudflare first, or use the free address."
                        } else null,
                    )
                }
                is ZonesResult.Failure -> _state.update {
                    it.copy(
                        loadingZones = false,
                        zonesError = res.error.userMessage,
                    )
                }
            }
        }
    }

    // ---------------------------------------------------------------- deploy & update

    fun startDeploy() {
        val token = tokenStore.loadToken()
        if (token.isNullOrBlank()) {
            _state.update { it.copy(stage = WizardStage.PasteToken) }
            return
        }
        val st = _state.value
        val address = when (st.addressMode) {
            AddressMode.FreeWorkersDev -> AddressChoice.WorkersDev(
                st.existingAccountSubdomain?.trim()?.ifEmpty { null }
                    ?: st.proposedSubdomain.trim().ifEmpty { null },
            )
            AddressMode.CustomDomain -> {
                val zone = st.selectedZone
                if (zone == null) {
                    _state.update { it.copy(zonesError = "Pick a domain on your Cloudflare account, or use the free address.") }
                    return
                }
                val host = st.customHostnamePreview ?: zone.name
                AddressChoice.CustomDomain(hostname = host, zoneName = zone.name)
            }
        }
        launchDeployOrUpdate(
            token = token,
            address = address,
            accountId = st.selectedAccountId,
            workerName = DeployRequest.DEFAULT_WORKER_NAME,
            isUpdate = false,
        )
    }

    /** "Update my cloud": uploads the newer bundled Worker over the existing deployment, preserving secrets and data. */
    fun startUpdateMyCloud() {
        val deployed = configStore.load() ?: return
        val token = tokenStore.loadToken()
        if (token.isNullOrBlank()) {
            _state.update {
                it.copy(
                    isUpdating = true,
                    needsTokenForUpdate = true,
                    wantCustomDomainToken = deployed.isCustomDomain,
                    stage = WizardStage.PasteToken,
                    tokenError = null,
                    error = null,
                )
            }
            return
        }
        startUpdateWithToken(token)
    }

    private fun startUpdateWithToken(token: String) {
        val deployed = configStore.load() ?: return
        val address = if (deployed.isCustomDomain && deployed.customZoneName != null) {
            val host = deployed.url.removePrefix("https://").removePrefix("http://").substringBefore('/')
            AddressChoice.CustomDomain(host, deployed.customZoneName)
        } else {
            AddressChoice.WorkersDev(deployed.accountSubdomain)
        }
        launchDeployOrUpdate(
            token = token,
            address = address,
            accountId = deployed.accountId,
            workerName = deployed.workerName,
            isUpdate = true,
        )
    }

    private fun launchDeployOrUpdate(
        token: String,
        address: AddressChoice,
        accountId: String?,
        workerName: String,
        isUpdate: Boolean,
    ) {
        if (activeDeployJob?.isActive == true) return
        _state.update {
            it.copy(
                stage = WizardStage.Deploying,
                isUpdating = isUpdate,
                currentStep = DeployStep.CheckToken,
                completedSteps = emptySet(),
                progressDetail = "",
                error = null,
                pairingState = PairingState.Idle,
                pairingError = null,
                movedFromPreviousCloud = false,
            )
        }

        activeDeployJob = runScope().launch {
            val result = withContext(ioDispatcher) {
                val bundle = bundleProvider.loadBundle()
                val req = DeployRequest(
                    token = token,
                    bundle = bundle,
                    address = address,
                    workerName = workerName,
                    accountId = accountId,
                )
                val progress = DeployProgress { step, detail ->
                    _state.update { prev ->
                        val prevStep = prev.currentStep
                        val done = if (prevStep != null && prevStep != step) prev.completedSteps + prevStep else prev.completedSteps
                        prev.copy(currentStep = step, completedSteps = done, progressDetail = detail)
                    }
                }
                if (isUpdate) deployer.update(req, progress) else deployer.deploy(req, progress)
            }

            when (result) {
                is DeployResult.Success -> {
                    // Owner facts belong to one cloud: never carry them over to a cloud at another address.
                    val existing = configStore.load()?.takeIf { sameServer(it.url, result.url) }
                    val subdomain = (address as? AddressChoice.WorkersDev)?.accountSubdomain
                        ?: existing?.accountSubdomain
                    val savedInfo = DeployedCloudInfo(
                        url = result.url,
                        accountId = result.accountId,
                        workerName = result.workerName,
                        serverVersion = result.serverVersion,
                        isCustomDomain = address is AddressChoice.CustomDomain,
                        customZoneName = (address as? AddressChoice.CustomDomain)?.zoneName,
                        accountSubdomain = subdomain,
                        pairedAsOwner = existing?.pairedAsOwner ?: false,
                        pairedDeviceId = existing?.pairedDeviceId,
                        serverBuild = result.serverBuild,
                        ownerClaimed = existing?.ownerClaimed ?: false,
                    )
                    configStore.save(savedInfo)
                    _state.update {
                        it.copy(
                            deployedCloud = savedInfo,
                            updateAvailable = isUpdateAvailable(savedInfo, it.bundledVersion, it.bundledBuild),
                            completedSteps = DeployStep.entries.toSet(),
                            currentStep = null,
                            deployedUrl = result.url,
                            setupCode = result.setupCode,
                            serverVersion = result.serverVersion,
                            deployNotes = result.notes,
                            stage = WizardStage.Done,
                            isUpdating = false,
                        )
                    }
                    // End first deploy by pairing this device as the owner through sync:cloud.
                    if (!isUpdate && result.setupCode != null) {
                        pairAsOwner(result.url, result.setupCode!!)
                    }
                }
                is DeployResult.Failure -> {
                    val err = result.error
                    if (err is DeployError.NeedsAccountChoice) {
                        _state.update {
                            it.copy(
                                accounts = err.accounts,
                                selectedAccountId = err.accounts.firstOrNull()?.id,
                                stage = WizardStage.ChooseAccount,
                                isUpdating = false,
                            )
                        }
                    } else {
                        _state.update {
                            it.copy(
                                error = err,
                                stage = WizardStage.Error,
                                isUpdating = false,
                            )
                        }
                    }
                }
            }
        }
    }

    fun retryOwnerPairing() {
        val url = _state.value.deployedUrl ?: _state.value.deployedCloud?.url ?: return
        val code = _state.value.setupCode ?: return
        runScope().launch { pairAsOwner(url, code) }
    }

    /**
     * "Connect this device" in Settings > Sync, for a deployed cloud this device doesn't sync with. Tries, in order: an
     * owner session an older app version saved outside the sync store, the setup code still known from this run of the
     * wizard, and otherwise asks ([ConnectPrompt]): for the setup code if the cloud has no owner yet, or how to join
     * the existing vault if it has one.
     */
    fun connectThisDevice() {
        val cloud = _state.value.deployedCloud ?: configStore.load() ?: return
        if (_state.value.pairingState == PairingState.Pairing) return
        _state.update { it.copy(pairingState = PairingState.Pairing, pairingError = null, connectPrompt = null) }
        runScope().launch {
            val restored = withContext(ioDispatcher) {
                runCatching { ownerPairer.restoreSavedSession(cloud.url) }
                    .getOrElse { PairingOutcome.Failure(it.message ?: "Could not restore the saved session.") }
            }
            if (restored != null) {
                applyPairingOutcome(restored)
                if (restored is PairingOutcome.Failure && restored.cloudHasOwner) {
                    // The cloud refused the saved session: it has an owner vault, so the setup code is used up.
                    markOwnerClaimed()
                    _state.update { it.copy(connectPrompt = ConnectPrompt.JoinExisting) }
                }
                // Any other failure (offline, cloud not reachable) changes nothing: the inline error is shown and
                // "Connect this device" tries the saved session again.
                return@launch
            }
            val code = _state.value.setupCode?.takeIf { sameServer(_state.value.deployedUrl ?: cloud.url, cloud.url) }
            if (code != null) {
                pairAsOwner(cloud.url, code)
                return@launch
            }
            val latest = configStore.load() ?: cloud
            _state.update {
                it.copy(
                    pairingState = PairingState.Idle,
                    connectPrompt = if (latest.cloudHasOwner) ConnectPrompt.JoinExisting else ConnectPrompt.SetupCode,
                )
            }
        }
    }

    /** Owner pairing with a setup code the user typed in (from the deploy's Done screen). */
    fun connectWithSetupCode(setupCode: String) {
        val cloud = _state.value.deployedCloud ?: configStore.load() ?: return
        val code = setupCode.trim()
        if (code.isEmpty() || _state.value.pairingState == PairingState.Pairing) return
        _state.update { it.copy(connectPrompt = null) }
        runScope().launch { pairAsOwner(cloud.url, code) }
    }

    fun showConnectPrompt(prompt: ConnectPrompt) = _state.update { it.copy(connectPrompt = prompt) }

    fun dismissConnectPrompt() = _state.update { it.copy(connectPrompt = null) }

    private suspend fun pairAsOwner(serverUrl: String, setupCode: String) {
        _state.update { it.copy(pairingState = PairingState.Pairing, pairingError = null) }
        val outcome = withContext(ioDispatcher) { ownerPairer.pairAsOwner(serverUrl, setupCode, deviceName) }
        applyPairingOutcome(outcome)
        if (outcome is PairingOutcome.Failure && outcome.cloudHasOwner) {
            markOwnerClaimed()
            _state.update { it.copy(connectPrompt = ConnectPrompt.JoinExisting) }
        }
    }

    private fun applyPairingOutcome(outcome: PairingOutcome) {
        when (outcome) {
            is PairingOutcome.Success -> {
                val updated = configStore.load()?.copy(
                    pairedAsOwner = true,
                    pairedDeviceId = outcome.deviceId,
                    ownerClaimed = true,
                )
                if (updated != null) configStore.save(updated)
                _state.update {
                    it.copy(
                        deployedCloud = updated ?: it.deployedCloud,
                        pairingState = PairingState.Paired,
                        pairingError = null,
                        movedFromPreviousCloud = outcome.movedFromPreviousCloud,
                        connectPrompt = null,
                    )
                }
            }
            is PairingOutcome.Failure -> {
                _state.update {
                    it.copy(
                        pairingState = PairingState.Failed,
                        pairingError = outcome.message,
                    )
                }
            }
        }
    }

    private fun markOwnerClaimed() {
        val current = configStore.load() ?: return
        if (current.ownerClaimed) return
        val updated = current.copy(ownerClaimed = true)
        configStore.save(updated)
        _state.update { it.copy(deployedCloud = updated) }
    }

    fun recoverFromError() {
        when (_state.value.error) {
            is DeployError.InvalidToken,
            is DeployError.NoAccount,
            -> _state.update { it.copy(stage = WizardStage.PasteToken, error = null) }

            is DeployError.MissingPermission -> _state.update { it.copy(stage = WizardStage.TokenGuide, error = null) }

            is DeployError.NeedsAccountChoice -> _state.update { it.copy(stage = WizardStage.ChooseAccount, error = null) }

            is DeployError.AddressNameTaken,
            is DeployError.ZoneNotFound,
            is DeployError.HostnameInUse,
            -> _state.update { it.copy(stage = WizardStage.ChooseAddress, error = null) }

            is DeployError.NotDeployed -> {
                _state.update { it.copy(isUpdating = false, error = null, stage = WizardStage.ChooseAddress) }
            }

            is DeployError.HealthCheckFailed,
            is DeployError.Network,
            is DeployError.AccountBlocked,
            is DeployError.UploadRejected,
            is DeployError.Unexpected,
            is DeployError.MigrationMismatch,
            null,
            -> startDeploy()
        }
    }

    /** Clears the post-move "other devices need to be added again" notice once acknowledged. */
    fun dismissMovedNotice() {
        _state.update { it.copy(movedFromPreviousCloud = false) }
    }

    /** Removes the stored Cloudflare API token from the device keystore (FINDINGS token lifetime note). */
    fun removeStoredToken() {
        tokenStore.clearToken()
        _state.update { it.copy(hasStoredToken = false) }
    }

    companion object {
        /**
         * The one rule for "Update my cloud" (DEPLOY1 + SYNC-OWN-1): offered when the cloud's version or build (from
         * `/api/health`) differs from the bundled one, or the cloud reports no build. The stale 2026-12-10 bundle and
         * the fixed one are both "0.2.0", so the build matters. With no bundled build (bundle unreadable) only the
         * version is compared.
         */
        fun isUpdateAvailable(deployed: DeployedCloudInfo?, bundledVersion: String, bundledBuild: String?): Boolean {
            if (deployed == null) return false
            if (deployed.serverVersion != bundledVersion) return true
            if (bundledBuild == null) return false
            return deployed.serverBuild != bundledBuild
        }

        /**
         * Live preview of the free `workers.dev` URL shown in the address step.
         * Cloudflare gives each account one `workers.dev` name used for all its Workers, so when the account already
         * has one ([existingAccountSubdomain]), it always determines the address regardless of [proposedSubdomain].
         */
        fun formatWorkersDevPreview(
            existingAccountSubdomain: String?,
            proposedSubdomain: String,
            workerName: String = DeployRequest.DEFAULT_WORKER_NAME,
        ): String {
            val sub = existingAccountSubdomain?.trim()?.takeIf { it.isNotEmpty() }
                ?: proposedSubdomain.trim().ifEmpty { "your-name" }
            return "https://$workerName.$sub.workers.dev"
        }

        const val CLOUDFLARE_SIGNUP_URL = "https://dash.cloudflare.com/sign-up"
        const val CLOUDFLARE_DASHBOARD_URL = "https://dash.cloudflare.com/"

        /** Recognises Cloudflare API tokens (`cfut_...` or 32+ char opaque tokens with no spaces). */
        fun looksLikeCloudflareToken(text: String): Boolean {
            val s = text.trim()
            if (s.length < 32 || s.length > 256) return false
            if (s.any { it.isWhitespace() }) return false
            return s.startsWith("cfut_") || s.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-' }
        }
    }
}
