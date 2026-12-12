package org.samesame.notes

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.samesame.notes.core.data.di.ApplicationScope
import org.samesame.notes.core.update.UpdateConfig
import org.samesame.notes.core.update.UpdateFlavour
import org.samesame.notes.core.update.UpdateInstaller
import org.samesame.notes.core.update.UpdateManager
import org.samesame.notes.core.update.UpdateSource
import org.samesame.notes.core.update.UpdateStateStore
import org.samesame.notes.core.update.android.FileUpdateStateStore
import org.samesame.notes.core.update.android.PackageInstallerUpdateInstaller
import org.samesame.notes.core.update.github.GitHubUpdateSource

/**
 * The one place the updater is wired: GitHub Releases as the source, PackageInstaller as the installer, a file-backed
 * state store, and the app-lifetime scope so a download finishes when the screen goes away. A store build swaps a line
 * here, or ships `-Psamesame.updateChecks=false`.
 */
@Module
@InstallIn(SingletonComponent::class)
object UpdateModule {

    @Provides
    @Singleton
    fun updateConfig(@ApplicationContext context: Context): UpdateConfig {
        val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            packageInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            packageInfo.versionCode.toLong()
        }
        val debuggable = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        return UpdateConfig(
            enabled = BuildConfig.UPDATE_CHECKS_ENABLED,
            packageName = context.packageName,
            versionCode = versionCode,
            versionName = packageInfo.versionName.orEmpty(),
            flavour = UpdateFlavour.forInstall(debuggable, context.packageName),
        )
    }

    @Provides
    @Singleton
    fun updateSource(config: UpdateConfig): UpdateSource = GitHubUpdateSource(config)

    @Provides
    @Singleton
    fun updateInstaller(@ApplicationContext context: Context): UpdateInstaller =
        PackageInstallerUpdateInstaller(context)

    @Provides
    @Singleton
    fun updateStateStore(@ApplicationContext context: Context): UpdateStateStore = FileUpdateStateStore(context)

    @Provides
    @Singleton
    fun updateManager(
        config: UpdateConfig,
        source: UpdateSource,
        installer: UpdateInstaller,
        store: UpdateStateStore,
        @ApplicationScope scope: CoroutineScope,
        @ApplicationContext context: Context,
    ): UpdateManager = UpdateManager(
        config = config,
        source = source,
        installer = installer,
        store = store,
        scope = scope,
        downloadsDir = File(context.cacheDir, "updates"),
        ioDispatcher = Dispatchers.IO,
    )
}
