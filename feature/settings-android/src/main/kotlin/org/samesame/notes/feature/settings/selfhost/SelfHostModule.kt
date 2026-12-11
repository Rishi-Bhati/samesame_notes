package org.samesame.notes.feature.settings.selfhost

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import org.samesame.notes.cloud.deployer.api.CloudDeployer
import org.samesame.notes.cloud.deployer.api.DeployRandom
import org.samesame.notes.cloud.deployer.api.Sleeper
import org.samesame.notes.cloud.deployer.cloudflare.CloudflareDeployer
import org.samesame.notes.cloud.deployer.cloudflare.DohHealthProbe
import org.samesame.notes.cloud.deployer.cloudflare.JvmDeployRandom
import org.samesame.notes.cloud.deployer.cloudflare.UrlConnectionHttpTransport
import org.samesame.notes.platform.api.AppDirs
import org.samesame.notes.platform.api.KeyVault
import org.samesame.notes.sync.api.SyncController
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
internal object SelfHostModule {

    @Provides
    @Singleton
    fun deployRandom(): DeployRandom = JvmDeployRandom()

    @Provides
    @Singleton
    fun cloudDeployer(random: DeployRandom): CloudDeployer = CloudflareDeployer(
        transport = UrlConnectionHttpTransport(),
        random = random,
        sleeper = Sleeper { millis -> Thread.sleep(millis) },
        healthAttempts = DohHealthProbe.DEFAULT_MAX_ATTEMPTS,
        healthIntervalMillis = DohHealthProbe.DEFAULT_INTERVAL_MILLIS,
    )

    @Provides
    @Singleton
    fun cloudTokenStore(appDirs: AppDirs, keyVault: KeyVault): CloudTokenStore =
        AndroidCloudTokenStore(appDirs, keyVault)

    @Provides
    @Singleton
    fun cloudDeployConfigStore(appDirs: AppDirs): CloudDeployConfigStore =
        AndroidCloudDeployConfigStore(appDirs)

    @Provides
    @Singleton
    fun legacyOwnerSessionStore(appDirs: AppDirs, keyVault: KeyVault): LegacyOwnerSessionStore =
        AndroidLegacyOwnerSessionStore(appDirs, keyVault)

    @Provides
    @Singleton
    fun cloudOwnerPairer(syncController: SyncController, legacySessions: LegacyOwnerSessionStore): CloudOwnerPairer =
        AndroidCloudOwnerPairer(syncController, legacySessions)

    @Provides
    @Singleton
    fun workerBundleProvider(@ApplicationContext context: Context): WorkerBundleProvider =
        AndroidWorkerBundleProvider(context)
}
