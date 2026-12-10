package org.samesame.notes.core.data.di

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
import org.samesame.notes.core.backupcrypto.BackupKeyring
import org.samesame.notes.core.backupcrypto.bc.BcArgon2idKdf
import org.samesame.notes.core.data.Clock
import org.samesame.notes.core.data.backup.BackupEncryption
import org.samesame.notes.core.data.backup.BackupKeyFollowsLockPassword
import org.samesame.notes.core.data.backup.FileBackupKeyStore
import org.samesame.notes.core.data.lock.LockVaults
import org.samesame.notes.core.data.pdf.AndroidPdfPageSource
import org.samesame.notes.core.data.pdf.PdfPageSourceFactory
import org.samesame.notes.core.data.repository.AndroidDataStores
import org.samesame.notes.core.data.repository.AppSettingsRepository
import org.samesame.notes.core.data.repository.DefaultFilesRepository
import org.samesame.notes.core.data.repository.DefaultFolderRepository
import org.samesame.notes.core.data.repository.DefaultLockRepository
import org.samesame.notes.core.data.repository.DefaultNoteRepository
import org.samesame.notes.core.data.repository.EditorPreferencesRepository
import org.samesame.notes.core.data.repository.FilesRepository
import org.samesame.notes.core.data.repository.FolderRepository
import org.samesame.notes.core.data.repository.LibraryFilesRepository
import org.samesame.notes.core.data.repository.LockRepository
import org.samesame.notes.core.data.repository.NoteFileLinks
import org.samesame.notes.core.data.repository.NotePins
import org.samesame.notes.core.data.repository.NoteRepository
import org.samesame.notes.core.data.repository.PreviewDiskCache
import org.samesame.notes.core.data.repository.PreviewFailureStore
import org.samesame.notes.core.data.repository.SdocxFormatExporter
import org.samesame.notes.core.data.repository.SearchHistoryRepository
import org.samesame.notes.core.data.repository.UserPreferencesRepository
import org.samesame.notes.core.data.repository.WidgetPinStore
import org.samesame.notes.core.export.ExportFormat
import org.samesame.notes.core.export.NoteExportEngine
import org.samesame.notes.core.export.NoteExporter
import org.samesame.notes.core.export.NotePreviewRenderer
import org.samesame.notes.core.export.render.AndroidNotePreviewRenderer
import org.samesame.notes.core.files.BlobStore
import org.samesame.notes.core.files.provider.LibraryFileLookup
import org.samesame.notes.core.security.BiometricKeyStore
import org.samesame.notes.core.security.LockVault
import org.samesame.notes.platform.android.AndroidAppDirs
import org.samesame.notes.platform.android.AndroidBiometricKeyStore
import org.samesame.notes.platform.android.AndroidDeviceClock
import org.samesame.notes.platform.android.AndroidKeystoreVault
import org.samesame.notes.platform.api.AppDirs
import org.samesame.notes.platform.api.DeviceClock
import org.samesame.notes.platform.api.KeyVault
import java.io.File
import javax.inject.Singleton

/**
 * The data layer's Android bindings: the same types as when this module lived in core:data, plus the platform:api
 * and port interfaces the shared classes now take (AppDirs, KeyVault, DeviceClock, NoteExportEngine,
 * NotePreviewRenderer, PdfPageSourceFactory, NoteFileLinks, NotePins), each bound to the class used before.
 */
@Module
@InstallIn(SingletonComponent::class)
internal abstract class DataModule {
    @Binds abstract fun noteRepository(impl: DefaultNoteRepository): NoteRepository
    @Binds abstract fun folderRepository(impl: DefaultFolderRepository): FolderRepository
    @Binds abstract fun filesRepository(impl: DefaultFilesRepository): FilesRepository
    @Binds abstract fun libraryFilesRepository(impl: DefaultFilesRepository): LibraryFilesRepository
    /** The Files content provider resolves ids through the same (singleton) repository. */
    @Binds abstract fun libraryFileLookup(impl: DefaultFilesRepository): LibraryFileLookup
    /** Backlinks and bundled files of notes go through the same (singleton) Files repository. */
    @Binds abstract fun noteFileLinks(impl: DefaultFilesRepository): NoteFileLinks
    @Binds abstract fun notePins(impl: WidgetPinStore): NotePins
    @Binds abstract fun exportEngine(impl: NoteExporter): NoteExportEngine

    companion object {
        @Provides @Singleton fun appDirs(@ApplicationContext context: Context): AppDirs = AndroidAppDirs(context)

        @Provides @Singleton fun keyVault(): KeyVault = AndroidKeystoreVault()

        /** The backup key of this device: device-sealed, wrapped by the backup password with Argon2id (the one place the KDF is chosen). */
        @Provides @Singleton fun backupEncryption(dirs: AppDirs, keyVault: KeyVault): BackupEncryption =
            BackupEncryption(FileBackupKeyStore(dirs, keyVault), BackupKeyring(BcArgon2idKdf()))

        /** Lock repository that also rewraps the backup key when "Use my locked-notes password" is on. */
        @Provides @Singleton fun lockRepository(
            impl: DefaultLockRepository,
            encryption: BackupEncryption,
            settings: AppSettingsRepository,
        ): LockRepository = BackupKeyFollowsLockPassword(impl, encryption, settings)

        @Provides @Singleton fun deviceClock(@ApplicationContext context: Context): DeviceClock = AndroidDeviceClock(context)

        @Provides @Singleton fun biometricKeyStore(@ApplicationContext context: Context): BiometricKeyStore =
            AndroidBiometricKeyStore(context)

        @Provides @Singleton fun userPreferences(@ApplicationContext context: Context): UserPreferencesRepository =
            AndroidDataStores.userPreferences(context)

        @Provides @Singleton fun searchHistory(@ApplicationContext context: Context, clock: Clock): SearchHistoryRepository =
            AndroidDataStores.searchHistory(context, clock)

        @Provides @Singleton fun appSettings(@ApplicationContext context: Context): AppSettingsRepository =
            AndroidDataStores.appSettings(context)

        @Provides @Singleton fun editorPreferences(@ApplicationContext context: Context): EditorPreferencesRepository =
            AndroidDataStores.editorPreferences(context)

        @Provides @Singleton fun noteExporter(@ApplicationContext context: Context): NoteExporter =
            NoteExporter(context).apply { register(ExportFormat.SDOCX, SdocxFormatExporter) }

        @Provides fun previewRenderer(): NotePreviewRenderer = AndroidNotePreviewRenderer

        @Provides fun pdfPages(): PdfPageSourceFactory = AndroidPdfPageSource.Factory

        /** PDF page text for note search (0.5.0 phase 4.3); the context sets up PdfBox's font resources. */
        @Provides @Singleton fun pdfPageText(@ApplicationContext context: Context): org.samesame.notes.core.data.pdf.PdfPageTextReader =
            org.samesame.notes.core.data.pdf.PdfBoxPageTextReader(context)

        /** `noBackupFilesDir/lock/{lock,attempts}.bin`, Keystore-sealed, elapsedRealtime + BOOT_COUNT back-off. */
        @Provides @Singleton fun lockVault(dirs: AppDirs, keyVault: KeyVault, clock: DeviceClock): LockVault =
            LockVaults.create(dirs, keyVault, clock)

        @Provides @Singleton fun previewFailures(@ApplicationContext context: Context): PreviewFailureStore =
            PreviewFailureStore(File(context.noBackupFilesDir, "preview-failures"))

        @Provides @Singleton fun previewDiskCache(@ApplicationContext context: Context): PreviewDiskCache =
            PreviewDiskCache(context.cacheDir)

        @Provides fun clock(): Clock = Clock.System

        /** `files/library/`: excluded from cloud backup (25 MB quota), included in device transfer (data_extraction_rules). */
        @Provides @Singleton fun blobStore(@ApplicationContext context: Context): BlobStore =
            BlobStore(File(context.filesDir, "library"))

        @Provides
        @Singleton
        @ApplicationScope
        fun applicationScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
}
