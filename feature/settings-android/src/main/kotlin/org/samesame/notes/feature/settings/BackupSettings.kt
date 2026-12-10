package org.samesame.notes.feature.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.work.WorkManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.samesame.notes.core.data.backup.BACKUP_ONCE_WORK
import org.samesame.notes.core.data.backup.BACKUP_OTHER_KEY
import org.samesame.notes.core.data.backup.BACKUP_PASSWORD_NEEDED
import org.samesame.notes.core.data.backup.BackupAccess
import org.samesame.notes.core.data.backup.BackupEncryption
import org.samesame.notes.core.data.backup.BackupInfo
import org.samesame.notes.core.data.backup.BackupKeyMismatchException
import org.samesame.notes.core.data.backup.BackupSecret
import org.samesame.notes.core.data.backup.BackupSecretRequiredException
import org.samesame.notes.core.data.backup.BackupRepository
import org.samesame.notes.core.data.backup.BackupScheduler
import org.samesame.notes.core.data.backup.KEY_PROGRESS_DONE
import org.samesame.notes.core.data.backup.KEY_PROGRESS_NAME
import org.samesame.notes.core.data.backup.KEY_PROGRESS_TOTAL
import org.samesame.notes.core.data.backup.RestoreProgress
import org.samesame.notes.core.data.backup.RestoreResult
import org.samesame.notes.core.backupcrypto.BackupDataException
import org.samesame.notes.core.backupcrypto.BackupPasswordPolicy
import org.samesame.notes.core.backupcrypto.InvalidRecoveryCodeException
import org.samesame.notes.core.backupcrypto.KeyFileException
import org.samesame.notes.core.data.repository.AppSettingsRepository
import org.samesame.notes.core.data.repository.LockRepository
import org.samesame.notes.core.security.LockedOutException
import org.samesame.notes.core.security.WrongPasswordException
import org.samesame.notes.core.designsystem.component.AppDropdownMenu
import org.samesame.notes.core.designsystem.component.AppMenuItem
import org.samesame.notes.core.model.AppSettings
import org.samesame.notes.core.model.BackupSchedule
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject

internal data class BackupRunUi(
    val running: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val name: String = "",
)

internal data class RestoreRunUi(
    val running: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val name: String = "",
    val result: RestoreResult? = null,
    val error: String? = null,
)

@HiltViewModel
internal class BackupViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val settingsRepo: AppSettingsRepository,
    private val backupRepo: BackupRepository,
    private val encryption: BackupEncryption,
    private val lockRepo: LockRepository,
) : ViewModel() {
    // Read off the main thread (the key store opens a Keystore-sealed file); false until then.
    private val _hasKey = MutableStateFlow(false)
    init {
        viewModelScope.launch(Dispatchers.IO) { _hasKey.value = encryption.hasKey() }
    }
    /** This device holds a backup key (a backup password was set here, or adopted by a restore). */
    val hasKey: StateFlow<Boolean> = _hasKey.asStateFlow()

    /** "Use my locked-notes password" is offered only when a locked-notes password exists. */
    val lockHasPassword: StateFlow<Boolean> = lockRepo.hasPassword
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val settings: StateFlow<AppSettings> = settingsRepo.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

    val folderDisplayName: StateFlow<String?> = settingsRepo.settings
        .map { it.backupFolderUri }
        .distinctUntilChanged()
        .map { uriString ->
            if (uriString.isNullOrBlank()) null
            else withContext(Dispatchers.IO) {
                backupRepo.folderFromSettingsUri(uriString)?.displayName
            }
        }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val backupRun: StateFlow<BackupRunUi> = WorkManager.getInstance(context)
        .getWorkInfosForUniqueWorkFlow(BACKUP_ONCE_WORK)
        .map { infos ->
            val info = infos.firstOrNull { !it.state.isFinished } ?: infos.maxByOrNull { it.id.toString() }
            if (info == null || info.state.isFinished) BackupRunUi()
            else BackupRunUi(
                running = true,
                done = info.progress.getInt(KEY_PROGRESS_DONE, 0),
                total = info.progress.getInt(KEY_PROGRESS_TOTAL, 0),
                name = info.progress.getString(KEY_PROGRESS_NAME).orEmpty(),
            )
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BackupRunUi())

    private val _restore = MutableStateFlow(RestoreRunUi())
    val restore: StateFlow<RestoreRunUi> = _restore.asStateFlow()

    fun setFolder(uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { context.contentResolver.takePersistableUriPermission(uri, flags) }
        viewModelScope.launch {
            val before = settingsRepo.settings.first()
            val previous = before.backupFolderUri
            // New setups start with encryption on (cloud-and-web.md 9a); a folder set up before it existed keeps plain backups until the user turns it on.
            settingsRepo.update {
                it.copy(
                    backupFolderUri = uri.toString(),
                    backupLastError = null,
                    backupEncrypt = it.backupEncrypt ?: (previous.isNullOrBlank()),
                )
            }
            BackupScheduler.reschedule(context, settingsRepo)
            // The old tree is no longer used: give its grant back instead of piling up persisted grants (the system caps them).
            if (!previous.isNullOrBlank() && previous != uri.toString()) {
                runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(previous), flags) }
            }
        }
    }

    fun clearFolderError() {
        viewModelScope.launch { settingsRepo.update { it.copy(backupLastError = null) } }
    }

    fun setSchedule(schedule: BackupSchedule) {
        viewModelScope.launch {
            settingsRepo.update { it.copy(backupSchedule = schedule) }
            BackupScheduler.reschedule(context, settingsRepo)
        }
    }

    fun setOnlyWhileCharging(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.update { it.copy(backupOnlyWhileCharging = enabled) }
            BackupScheduler.reschedule(context, settingsRepo)
        }
    }

    fun setKeepCount(count: Int) {
        viewModelScope.launch { settingsRepo.update { it.copy(backupKeepCount = count.coerceIn(1, 10)) } }
    }

    /** Turns encryption off, or on when a password exists (the page asks for one first otherwise). */
    fun setEncrypt(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.update { it.copy(backupEncrypt = enabled) } }
    }

    /**
     * Sets or changes the backup password (Argon2id takes a moment, so off the main thread), switches encryption on and
     * publishes the new `key.json` to the folder when it can be reached. [viaLockPassword] remembers that the locked-notes
     * password is the backup password, so changing that one rewraps the key.
     */
    suspend fun setBackupPassword(password: String, viaLockPassword: Boolean): Boolean {
        val chars = password.toCharArray()
        val ok = withContext(Dispatchers.Default) { runCatching { encryption.setPassword(chars) }.isSuccess }
        chars.fill('\u0000')
        if (!ok) return false
        _hasKey.value = true
        settingsRepo.update { it.copy(backupEncrypt = true, backupUsesLockPassword = viaLockPassword, backupLockPasswordLapsed = false) }
        withContext(Dispatchers.IO) {
            runCatching { backupRepo.folderFromSettingsUri(settingsRepo.settings.first().backupFolderUri)?.let { encryption.publishKeyFile(it) } }
        }
        return true
    }

    sealed interface LockPasswordResult {
        data object Ok : LockPasswordResult
        data object Wrong : LockPasswordResult
        data object LockedOut : LockPasswordResult
        data object TooWeak : LockPasswordResult
    }

    /** "Use my locked-notes password": verifies it, applies the backup rule (10+ characters, strength) and uses it as the backup password. */
    suspend fun useLockPassword(password: String): LockPasswordResult {
        val chars = password.toCharArray()
        try {
            try {
                lockRepo.verifyPassword(chars.copyOf()).close()
            } catch (_: WrongPasswordException) {
                return LockPasswordResult.Wrong
            } catch (_: LockedOutException) {
                return LockPasswordResult.LockedOut
            }
            if (!BackupPasswordPolicy.isAcceptable(chars)) return LockPasswordResult.TooWeak
            return if (setBackupPassword(password, viaLockPassword = true)) LockPasswordResult.Ok else LockPasswordResult.TooWeak
        } finally {
            chars.fill('\u0000')
        }
    }

    /** The recovery words right after the first password was set (no second check needed). */
    suspend fun recoveryWordsAfterSet(): List<String>? = withContext(Dispatchers.Default) { encryption.recoveryWords() }

    /** The recovery words after the backup password is confirmed, or null when it is wrong. */
    suspend fun recoveryWords(password: String): List<String>? {
        val chars = password.toCharArray()
        return withContext(Dispatchers.Default) {
            try { if (encryption.verifyPassword(chars)) encryption.recoveryWords() else null } finally { chars.fill('\u0000') }
        }
    }

    fun backupNow() {
        if (settings.value.backupFolderUri.isNullOrBlank()) return
        BackupScheduler.enqueueNow(context)
    }

    suspend fun listBackups(): List<BackupInfo> = withContext(Dispatchers.IO) {
        val folder = backupRepo.folderFromSettingsUri(settings.value.backupFolderUri) ?: return@withContext emptyList()
        runCatching { backupRepo.listBackups(folder) }.getOrDefault(emptyList())
    }

    /** Whether restoring [backupFolderName] needs a password / recovery code first (an encrypted backup this device has no key for). */
    suspend fun needsSecret(backupFolderName: String): Boolean = withContext(Dispatchers.IO) {
        runCatching { backupRepo.probeSettingsBackup(backupFolderName) == BackupAccess.NeedsSecret }.getOrDefault(false)
    }

    /** Reports a wrong password / recovery code in the secret dialog, not as a finished restore. */
    private val _secretError = MutableStateFlow<String?>(null)
    val secretError: StateFlow<String?> = _secretError.asStateFlow()
    private val _secretBusy = MutableStateFlow(false)
    val secretBusy: StateFlow<Boolean> = _secretBusy.asStateFlow()

    fun clearSecretError() { _secretError.value = null }

    /** Starts the restore. With a [secret] the dialog stays up (busy) until the key checks out; [onAccepted] then closes it. */
    fun restore(backupFolderName: String, secret: BackupSecret? = null, onAccepted: () -> Unit = {}) {
        val current = _restore.value
        if (current.running || _secretBusy.value) return
        viewModelScope.launch {
            _secretError.value = null
            _secretBusy.value = secret != null
            if (secret == null) _restore.value = RestoreRunUi(running = true)
            try {
                val result = withContext(Dispatchers.IO) {
                    backupRepo.restoreFromSettingsBackup(
                        backupFolderName,
                        onProgress = { p ->
                            if (_secretBusy.value) { _secretBusy.value = false; onAccepted() }
                            _restore.value = RestoreRunUi(running = true, done = p.done, total = p.total, name = p.name)
                        },
                        secret = secret,
                    )
                }
                _secretBusy.value = false
                onAccepted()
                _restore.value = RestoreRunUi(result = result)
            } catch (e: kotlinx.coroutines.CancellationException) {
                _secretBusy.value = false
                _restore.value = RestoreRunUi()
                throw e
            } catch (t: Throwable) {
                _secretBusy.value = false
                val key = keyProblem(t)
                if (key != null) {
                    // Nothing was restored: stay in the secret dialog (or open it) so the user can try again.
                    _restore.value = RestoreRunUi()
                    _secretError.value = key
                } else {
                    // Out of memory, a corrupt backup throwing an Error, ...: the dialog must still end with a message.
                    _restore.value = RestoreRunUi(error = t.message ?: t.javaClass.simpleName)
                }
            } finally {
                (secret as? BackupSecret.Password)?.value?.fill('\u0000')
            }
        }
    }

    private fun keyProblem(t: Throwable): String? = when (t) {
        is WrongPasswordException -> context.getString(R.string.feature_settings_backup_err_wrong_password)
        is KeyFileException -> context.getString(R.string.feature_settings_backup_err_no_key_file)
        is InvalidRecoveryCodeException -> context.getString(R.string.feature_settings_backup_err_bad_recovery)
        is BackupKeyMismatchException -> context.getString(R.string.feature_settings_backup_err_key_mismatch)
        is BackupSecretRequiredException -> context.getString(R.string.feature_settings_backup_restore_secret_title)
        is BackupDataException -> context.getString(R.string.feature_settings_backup_err_damaged)
        else -> null
    }

    fun dismissRestoreResult() {
        if (!_restore.value.running) _restore.value = RestoreRunUi()
    }
}

@Composable
internal fun BackupPage(onBack: () -> Unit, viewModel: BackupViewModel = hiltViewModel()) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val backupRun by viewModel.backupRun.collectAsStateWithLifecycle()
    val restore by viewModel.restore.collectAsStateWithLifecycle()
    val folderDisplayName by viewModel.folderDisplayName.collectAsStateWithLifecycle()
    val hasKey by viewModel.hasKey.collectAsStateWithLifecycle()
    val lockHasPassword by viewModel.lockHasPassword.collectAsStateWithLifecycle()
    val secretError by viewModel.secretError.collectAsStateWithLifecycle()
    val secretBusy by viewModel.secretBusy.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()

    // Encrypt: explicit choice, else on for a new setup (no folder yet) and off for a folder set up before encryption existed.
    val encrypt = settings.backupEncrypt ?: settings.backupFolderUri.isNullOrBlank()
    val needsPassword = encrypt && !hasKey

    var passwordDialog by rememberSaveable { mutableStateOf(false) }
    var passwordBusy by remember { mutableStateOf(false) }
    var lockDialog by rememberSaveable { mutableStateOf(false) }
    var lockError by remember { mutableStateOf<String?>(null) }
    var lockBusy by remember { mutableStateOf(false) }
    var recoveryAsk by rememberSaveable { mutableStateOf(false) }
    var recoveryError by remember { mutableStateOf<String?>(null) }
    var recoveryBusy by remember { mutableStateOf(false) }
    var recoveryWords by remember { mutableStateOf<List<String>?>(null) }
    var secretFor by remember { mutableStateOf<BackupInfo?>(null) }

    var scheduleMenu by rememberSaveable { mutableStateOf(false) }
    var keepMenu by rememberSaveable { mutableStateOf(false) }
    var showBackups by rememberSaveable { mutableStateOf(false) }
    var backups by remember { mutableStateOf<List<BackupInfo>?>(null) }
    var confirmBackup by remember { mutableStateOf<BackupInfo?>(null) }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            viewModel.setFolder(uri)
            // A new encrypted setup needs its password before the first backup.
            if (encrypt && !hasKey) passwordDialog = true
        }
    }

    LaunchedEffect(showBackups, settings.backupFolderUri) {
        if (showBackups) {
            backups = null
            backups = viewModel.listBackups()
        }
    }

    SettingsScaffold(stringResource(R.string.feature_settings_backup), onBack) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            SectionHeader(stringResource(R.string.feature_settings_backup_folder))
            GroupCard {
                val folderLabel = folderDisplayName
                    ?: stringResource(R.string.feature_settings_backup_folder_none)
                SettingsRow(
                    stringResource(R.string.feature_settings_backup_folder),
                    summary = folderLabel,
                    onClick = { folderPicker.launch(null) },
                )
                RowDivider()
                val canRun = !settings.backupFolderUri.isNullOrBlank() && !backupRun.running
                SettingsRow(
                    stringResource(R.string.feature_settings_backup_now),
                    summary = if (backupRun.running) backupProgressText(backupRun.done, backupRun.total, backupRun.name) else null,
                    onClick = if (canRun) ({ if (needsPassword) passwordDialog = true else viewModel.backupNow() }) else null,
                )
            }

            SectionHeader(stringResource(R.string.feature_settings_backup_encryption))
            GroupCard {
                SettingsRow(
                    stringResource(R.string.feature_settings_backup_encrypt),
                    summary = stringResource(
                        when {
                            needsPassword -> R.string.feature_settings_backup_encrypt_needs_password
                            encrypt -> R.string.feature_settings_backup_encrypt_on_summary
                            else -> R.string.feature_settings_backup_encrypt_off_summary
                        },
                    ),
                    checked = encrypt,
                    onChecked = { on ->
                        if (on && !hasKey) passwordDialog = true else viewModel.setEncrypt(on)
                    },
                )
                if (encrypt || hasKey) {
                    RowDivider()
                    SettingsRow(
                        stringResource(R.string.feature_settings_backup_password),
                        summary = when {
                            settings.backupLockPasswordLapsed -> stringResource(R.string.feature_settings_backup_password_lapsed)
                            hasKey -> stringResource(R.string.feature_settings_backup_password_set)
                            else -> stringResource(R.string.feature_settings_backup_password_not_set)
                        },
                        onClick = { passwordDialog = true },
                    )
                    if (lockHasPassword) {
                        RowDivider()
                        SettingsRow(
                            stringResource(R.string.feature_settings_backup_use_lock_password),
                            summary = stringResource(
                                if (settings.backupUsesLockPassword) R.string.feature_settings_backup_use_lock_password_on
                                else R.string.feature_settings_backup_use_lock_password_off,
                            ),
                            onClick = { lockError = null; lockDialog = true },
                        )
                    }
                    if (hasKey) {
                        RowDivider()
                        SettingsRow(
                            stringResource(R.string.feature_settings_backup_recovery_code),
                            summary = stringResource(R.string.feature_settings_backup_recovery_code_summary),
                            onClick = { recoveryError = null; recoveryAsk = true },
                        )
                    }
                }
            }

            SectionHeader(stringResource(R.string.feature_settings_backup_automatic))
            GroupCard {
                Box {
                    SettingsRow(
                        stringResource(R.string.feature_settings_backup_automatic),
                        summary = scheduleLabel(settings.backupSchedule),
                        onClick = { scheduleMenu = true },
                    )
                    AppDropdownMenu(expanded = scheduleMenu, onDismissRequest = { scheduleMenu = false }, offset = DpOffset(0.dp, 0.dp)) {
                        BackupSchedule.entries.forEach { s ->
                            AppMenuItem(scheduleLabel(s), { scheduleMenu = false; viewModel.setSchedule(s) }, checked = settings.backupSchedule == s)
                        }
                    }
                }
                RowDivider()
                SettingsRow(
                    stringResource(R.string.feature_settings_backup_only_charging),
                    checked = settings.backupOnlyWhileCharging,
                    onChecked = { viewModel.setOnlyWhileCharging(it) },
                )
                RowDivider()
                Box {
                    SettingsRow(
                        stringResource(R.string.feature_settings_backup_keep_last),
                        summary = pluralStringResource(R.plurals.feature_settings_backup_keep_count, settings.backupKeepCount.coerceIn(1, 10), settings.backupKeepCount.coerceIn(1, 10)),
                        onClick = { keepMenu = true },
                    )
                    AppDropdownMenu(expanded = keepMenu, onDismissRequest = { keepMenu = false }, offset = DpOffset(0.dp, 0.dp)) {
                        listOf(3, 5, 10).forEach { n ->
                            AppMenuItem(
                                pluralStringResource(R.plurals.feature_settings_backup_keep_count, n, n),
                                { keepMenu = false; viewModel.setKeepCount(n) },
                                checked = settings.backupKeepCount.coerceIn(1, 10) == n,
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            GroupCard {
                SettingsRow(lastBackupSummary(settings, context))
                RowDivider()
                SettingsRow(
                    stringResource(R.string.feature_settings_backup_restore),
                    onClick = if (!settings.backupFolderUri.isNullOrBlank()) ({ showBackups = true }) else null,
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (passwordDialog) {
        SetBackupPasswordDialog(
            change = hasKey,
            busy = passwordBusy,
            onDismiss = { passwordDialog = false },
            onSave = { pw ->
                passwordBusy = true
                scope.launch {
                    val ok = viewModel.setBackupPassword(pw, viaLockPassword = false)
                    passwordBusy = false
                    if (ok) {
                        passwordDialog = false
                        // First password of a new setup: offer the recovery code right away (skippable).
                        if (!hasKey) recoveryWords = viewModel.recoveryWordsAfterSet()
                    }
                }
            },
        )
    }

    if (lockDialog) {
        SinglePasswordDialog(
            title = stringResource(R.string.feature_settings_backup_lock_password_title),
            message = stringResource(R.string.feature_settings_backup_lock_password_message),
            error = lockError,
            busy = lockBusy,
            confirmLabel = stringResource(R.string.feature_settings_backup_continue),
            onDismiss = { lockDialog = false },
            onConfirm = { pw ->
                lockBusy = true
                lockError = null
                scope.launch {
                    val result = viewModel.useLockPassword(pw)
                    lockBusy = false
                    when (result) {
                        BackupViewModel.LockPasswordResult.Ok -> lockDialog = false
                        BackupViewModel.LockPasswordResult.Wrong -> lockError = resources.getString(R.string.feature_settings_backup_lock_password_wrong)
                        BackupViewModel.LockPasswordResult.LockedOut -> lockError = resources.getString(R.string.feature_settings_backup_lock_password_locked_out)
                        BackupViewModel.LockPasswordResult.TooWeak -> lockError = resources.getString(R.string.feature_settings_backup_lock_password_weak)
                    }
                }
            },
        )
    }

    if (recoveryAsk) {
        SinglePasswordDialog(
            title = stringResource(R.string.feature_settings_backup_confirm_password_title),
            message = stringResource(R.string.feature_settings_backup_recovery_code_summary),
            error = recoveryError,
            busy = recoveryBusy,
            confirmLabel = stringResource(R.string.feature_settings_backup_continue),
            onDismiss = { recoveryAsk = false },
            onConfirm = { pw ->
                recoveryBusy = true
                recoveryError = null
                scope.launch {
                    val words = viewModel.recoveryWords(pw)
                    recoveryBusy = false
                    if (words == null) {
                        recoveryError = resources.getString(R.string.feature_settings_backup_confirm_password_wrong)
                    } else {
                        recoveryAsk = false
                        recoveryWords = words
                    }
                }
            },
        )
    }

    recoveryWords?.let { words -> RecoveryCodeDialog(words) { recoveryWords = null } }

    secretFor?.let { info ->
        RestoreSecretDialog(
            error = secretError,
            busy = secretBusy,
            onDismiss = { secretFor = null; viewModel.clearSecretError() },
            onConfirm = { secret -> viewModel.restore(info.folderName, secret) { secretFor = null } },
        )
    }

    if (showBackups) {
        val list = backups
        AlertDialog(
            onDismissRequest = { showBackups = false },
            title = { Text(stringResource(R.string.feature_settings_backup_restore_pick)) },
            text = {
                if (list == null) {
                    Text(stringResource(R.string.feature_settings_backup_restore_progress))
                } else if (list.isEmpty()) {
                    Text(stringResource(R.string.feature_settings_backup_restore_none))
                } else {
                    Column {
                        list.forEach { info ->
                            Text(
                                backupInfoLabel(info, context),
                                modifier = Modifier.fillMaxWidth().clickable {
                                    showBackups = false
                                    scope.launch {
                                        // An encrypted backup this device has no key for asks for the password first.
                                        if (info.encrypted && viewModel.needsSecret(info.folderName)) {
                                            viewModel.clearSecretError()
                                            secretFor = info
                                        } else {
                                            confirmBackup = info
                                        }
                                    }
                                }.padding(vertical = 10.dp),
                            )
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showBackups = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }

    val pending = confirmBackup
    if (pending != null) {
        AlertDialog(
            onDismissRequest = { confirmBackup = null },
            title = { Text(stringResource(R.string.feature_settings_backup_restore_confirm_title)) },
            text = { Text(stringResource(R.string.feature_settings_backup_restore_confirm_message) + "\n\n" + backupInfoLabel(pending, context)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmBackup = null
                    viewModel.restore(pending.folderName)
                }) { Text(stringResource(R.string.feature_settings_backup_restore_action)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmBackup = null }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }

    if (restore.running) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.feature_settings_backup_restore_progress)) },
            text = { Text(backupProgressText(restore.done, restore.total, restore.name)) },
            confirmButton = {},
        )
    }

    val result = restore.result
    if (result != null) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissRestoreResult() },
            title = { Text(stringResource(R.string.feature_settings_backup_restore)) },
            text = {
                val text = stringResource(R.string.feature_settings_backup_restore_result_detail, result.restoredNotes, result.skippedNotes)
                val problems = result.problems.take(5).joinToString("\n").takeIf { it.isNotBlank() }
                Text(if (problems == null) text else "$text\n\n$problems")
            },
            confirmButton = {
                TextButton(onClick = { viewModel.dismissRestoreResult() }) { Text(stringResource(R.string.feature_settings_ok)) }
            },
        )
    }

    val err = restore.error
    if (err != null) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissRestoreResult() },
            title = { Text(stringResource(R.string.feature_settings_backup_restore)) },
            text = { Text(err) },
            confirmButton = {
                TextButton(onClick = { viewModel.dismissRestoreResult() }) { Text(stringResource(R.string.feature_settings_ok)) }
            },
        )
    }
}

@Composable
private fun scheduleLabel(schedule: BackupSchedule): String = stringResource(
    when (schedule) {
        BackupSchedule.Off -> R.string.feature_settings_backup_schedule_off
        BackupSchedule.Daily -> R.string.feature_settings_backup_schedule_daily
        BackupSchedule.Weekly -> R.string.feature_settings_backup_schedule_weekly
    },
)

private fun backupProgressText(done: Int, total: Int, name: String): String = buildString {
    if (total > 0) append("$done/$total")
    if (name.isNotBlank()) {
        if (isNotEmpty()) append(" · ")
        append(name)
    }
}

private fun backupInfoLabel(info: BackupInfo, context: Context): String {
    val time = if (info.createdTime > 0) DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(info.createdTime)) else info.folderName
    val suffix = if (info.encrypted) context.getString(R.string.feature_settings_backup_restore_encrypted_label) else info.noteCount.toString()
    return "$time ($suffix)"
}

@Composable
private fun lastBackupSummary(settings: AppSettings, context: Context): String {
    val err = settings.backupLastError
    val lastTime = settings.backupLastTime
    return when {
        err == "FOLDER_UNAVAILABLE" -> stringResource(R.string.feature_settings_backup_folder_unavailable)
        err == BACKUP_PASSWORD_NEEDED -> stringResource(R.string.feature_settings_backup_password_needed)
        err == BACKUP_OTHER_KEY -> stringResource(R.string.feature_settings_backup_other_key)
        !err.isNullOrBlank() -> stringResource(R.string.feature_settings_backup_last_error, err)
        lastTime == null -> stringResource(R.string.feature_settings_backup_last_never)
        else -> {
            val time = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(lastTime))
            val count = settings.backupLastNoteCount ?: 0
            stringResource(R.string.feature_settings_backup_last_ok, time, count)
        }
    }
}
