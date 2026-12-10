package org.samesame.notes.feature.settings.selfhost

import android.os.Build
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.samesame.notes.cloud.deployer.api.CloudDeployer
import org.samesame.notes.cloud.deployer.api.DeployRandom
import javax.inject.Inject

/**
 * Android Hilt ViewModel for Settings > Sync and the "Use my own free cloud" wizard.
 * Uses a process-lived background scope so deploys continue even if the user navigates away.
 */
@HiltViewModel
class SelfHostWizardViewModel @Inject constructor(
    deployer: CloudDeployer,
    tokenStore: CloudTokenStore,
    configStore: CloudDeployConfigStore,
    bundleProvider: WorkerBundleProvider,
    ownerPairer: CloudOwnerPairer,
    random: DeployRandom,
) : SelfHostWizardStateHolder(
    deployer = deployer,
    tokenStore = tokenStore,
    configStore = configStore,
    bundleProvider = bundleProvider,
    ownerPairer = ownerPairer,
    random = random,
    deviceName = Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android device",
    backgroundScope = ProcessDeployScope,
) {
    private companion object {
        val ProcessDeployScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
}
