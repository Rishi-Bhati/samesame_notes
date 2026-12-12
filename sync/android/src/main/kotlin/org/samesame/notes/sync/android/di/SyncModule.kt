package org.samesame.notes.sync.android.di

import android.content.Context
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.samesame.notes.core.data.repository.LockRepository
import org.samesame.notes.core.data.sync.DefaultNoteSyncGateway
import org.samesame.notes.core.data.sync.NoteSyncGateway
import org.samesame.notes.platform.android.AndroidKeystoreVault
import org.samesame.notes.sync.android.GatewayLocalNoteStore
import org.samesame.notes.sync.android.KeyVaultSealer
import org.samesame.notes.sync.android.R
import org.samesame.notes.sync.android.SyncCoordinator
import org.samesame.notes.sync.android.WorkManagerSyncScheduler
import org.samesame.notes.sync.api.HostedAccountClient
import org.samesame.notes.sync.api.KeyStore
import org.samesame.notes.sync.api.SyncController
import org.samesame.notes.sync.api.SyncPlatform
import org.samesame.notes.sync.api.SyncTransportFactory
import org.samesame.notes.sync.cloud.HostedAccountClientImpl
import org.samesame.notes.sync.cloud.SameSameCloudTransportFactory
import org.samesame.notes.sync.core.DefaultSyncEngine
import org.samesame.notes.sync.core.crypto.CryptoPrimitives
import org.samesame.notes.sync.core.crypto.Encoding
import org.samesame.notes.sync.core.outbox.FileSyncStateStore
import org.samesame.notes.sync.core.outbox.SyncStateStore
import org.samesame.notes.sync.core.setup.DefaultSyncController
import org.samesame.notes.sync.core.setup.FileSyncSettingsStore
import org.samesame.notes.sync.core.setup.SealedFileKeyStore
import org.samesame.notes.sync.core.setup.SyncSettingsStore
import org.samesame.notes.sync.records.HlcClock
import org.samesame.notes.sync.textcrdt.TextCrdtFactory
import org.samesame.notes.sync.textcrdt.loro.createTextCrdtFactoryOrFallback
import java.io.File
import javax.inject.Qualifier
import javax.inject.Singleton

/** Defaults of this build's sync. */
object SyncDefaults {
    /** SameSame Cloud development server (until hosted sign-in, C5). */
    const val SERVER_URL = "https://samesame-dev.rishibhati.in"

    /** Sync protocol client version sent to the server (not the app version; the server checks its minimum). */
    const val CLIENT_VERSION = "0.5.0-alpha"
}

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class SyncScope

/** Qualifies save sync's [KeyStore] binding so it stays distinct from self-host wizard's KeyStore binding (C4). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
internal annotation class SaveSyncKeyStore

/**
 * The one place that picks the sync implementations on Android (desktop-app.md 3a rule 3). Swapping the transport or a
 * store is a change here. Files: `noBackupFilesDir/sync/` (keys sealed with an Android Keystore key, state, settings,
 * per-note records); downloaded blobs in `cacheDir/sync-blobs`.
 */
@Module
@InstallIn(SingletonComponent::class)
internal abstract class SyncModule {
    @Binds abstract fun noteSyncGateway(impl: DefaultNoteSyncGateway): NoteSyncGateway

    @Binds abstract fun syncController(impl: DefaultSyncController): SyncController

    companion object {
        private fun syncDir(context: Context) = File(context.noBackupFilesDir, "sync")

        @Provides @Singleton @SyncScope
        fun scope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        @Provides @Singleton @SaveSyncKeyStore
        fun saveSyncKeyStore(@ApplicationContext context: Context): KeyStore =
            SealedFileKeyStore(File(syncDir(context), "keys.bin"), KeyVaultSealer(AndroidKeystoreVault(AndroidKeystoreVault.SYNC_ALIAS)))

        @Provides @Singleton
        fun settingsStore(@ApplicationContext context: Context): SyncSettingsStore =
            FileSyncSettingsStore(File(syncDir(context), "settings.json"))

        @Provides @Singleton
        fun stateStore(@ApplicationContext context: Context): SyncStateStore =
            FileSyncStateStore(File(syncDir(context), "state.json"))

        @Provides @Singleton
        fun transportFactory(): SyncTransportFactory = SameSameCloudTransportFactory(SyncDefaults.CLIENT_VERSION)

        @Provides @Singleton
        fun hostedAccountClient(@SaveSyncKeyStore keyStore: KeyStore): HostedAccountClient =
            HostedAccountClientImpl(SyncDefaults.CLIENT_VERSION, sessionStore = keyStore)

        @Provides @Singleton
        fun textCrdtFactory(): TextCrdtFactory = createTextCrdtFactoryOrFallback()

        /** One clock per install: its node id is a random id kept in the sync settings. */
        @Provides @Singleton
        fun hlcClock(settings: SyncSettingsStore): HlcClock {
            val nodeId = runBlocking {
                val current = settings.load()
                current.nodeId.ifBlank {
                    val fresh = Encoding.toHex(CryptoPrimitives.randomBytes(8))
                    settings.save(current.copy(nodeId = fresh))
                    fresh
                }
            }
            return HlcClock(nodeId, System::currentTimeMillis)
        }

        @Provides @Singleton
        fun localStore(
            @ApplicationContext context: Context,
            gateway: NoteSyncGateway,
            clock: HlcClock,
            lock: LockRepository,
            textCrdtFactory: TextCrdtFactory,
        ): GatewayLocalNoteStore = GatewayLocalNoteStore(
            gateway = gateway,
            clock = clock,
            dir = syncDir(context),
            blobDir = File(context.cacheDir, "sync-blobs"),
            conflictTitle = { title ->
                if (title.isBlank()) context.getString(R.string.sync_android_conflict_copy_untitled)
                else context.getString(R.string.sync_android_conflict_copy_title, title)
            },
            lock = lock,
            textCrdtFactory = textCrdtFactory,
        )

        @Provides @Singleton
        fun controller(
            @SaveSyncKeyStore keyStore: KeyStore,
            settings: SyncSettingsStore,
            state: SyncStateStore,
            transports: SyncTransportFactory,
            localStore: GatewayLocalNoteStore,
            clock: HlcClock,
            textCrdtFactory: TextCrdtFactory,
            @SyncScope scope: CoroutineScope,
        ): DefaultSyncController = DefaultSyncController(
            keyStore = keyStore,
            settingsStore = settings,
            stateStore = state,
            transportFactory = transports,
            engineFactory = { transport ->
                DefaultSyncEngine(
                    transport = transport,
                    keyStore = keyStore,
                    localStore = localStore,
                    stateStore = state,
                    clock = clock,
                    nowMs = System::currentTimeMillis,
                    scope = scope,
                    textCrdtFactory = textCrdtFactory,
                )
            },
            platform = SyncPlatform.ANDROID,
            scope = scope,
            defaultServerUrl = SyncDefaults.SERVER_URL,
            onVaultReset = localStore::resetForNewVault,
        )

        @Provides @Singleton
        fun coordinator(
            @ApplicationContext context: Context,
            controller: DefaultSyncController,
            gateway: NoteSyncGateway,
            localStore: GatewayLocalNoteStore,
            @SyncScope scope: CoroutineScope,
            lock: LockRepository,
        ): SyncCoordinator = SyncCoordinator(
            engines = controller.engine,
            startController = controller::start,
            gateway = gateway,
            store = localStore,
            scheduler = WorkManagerSyncScheduler(context),
            scope = scope,
            lock = lock,
        )
    }
}
