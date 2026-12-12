package org.samesame.notes.core.update

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_MANIFEST_BYTES = 256 * 1024
private const val MAX_SHA_FILE_BYTES = 4 * 1024
private const val DOWNLOAD_BUFFER = 64 * 1024
private const val DEFAULT_RATE_LIMIT_WAIT_SECONDS = 30L * 60L

/**
 * The one place that checks for updates, downloads them with resume, verifies checksum and signer, and hands the APK to
 * [UpdateInstaller]. It owns no Android APIs: the composition root supplies the GitHub source, the PackageInstaller
 * backend and a file-backed state store.
 */
class UpdateManager(
    private val config: UpdateConfig,
    private val source: UpdateSource,
    private val installer: UpdateInstaller,
    private val store: UpdateStateStore,
    private val scope: CoroutineScope,
    private val downloadsDir: File,
    private val now: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _state = MutableStateFlow<UpdateStatus>(if (config.enabled) UpdateStatus.Idle else UpdateStatus.Disabled)
    val state: StateFlow<UpdateStatus> = _state.asStateFlow()

    private val _promptVisible = MutableStateFlow(false)
    val promptVisible: StateFlow<Boolean> = _promptVisible.asStateFlow()

    private var available: UpdateInfo? = null
    private var checkJob: Job? = null
    private var installJob: Job? = null

    init {
        scope.launch {
            installer.results.collect(::onInstallResult)
        }
        scope.launch {
            if (!config.enabled) return@launch
            val session = store.load().pendingSessionId ?: return@launch
            if (installer.isSessionActive(session)) {
                _state.value = UpdateStatus.Installing(null)
            } else {
                persist { it.copy(pendingSessionId = null) }
            }
        }
    }

    /** Called once when the app starts; goes out at most every [UpdateConfig.minCheckIntervalMs]. */
    fun checkAutomatically() = startCheck(manual = false)

    /** Settings > About "Check for updates": always asks GitHub. */
    fun checkNow() = startCheck(manual = true)

    fun install() {
        val update = available ?: return
        if (installJob?.isActive == true) return
        installJob = scope.launch { runInstall(update) }
    }

    fun dismissPrompt() {
        _promptVisible.value = false
        if (_state.value is UpdateStatus.Installed) _state.value = UpdateStatus.Idle
    }

    /** "Skip this version": stored, so automatic checks stay silent until a newer release exists. */
    fun skipCurrentVersion() {
        val update = available ?: return
        persist { it.copy(skippedVersion = update.versionName) }
        available = null
        _promptVisible.value = false
        _state.value = UpdateStatus.Idle
    }

    fun canInstallPackages(): Boolean = installer.canInstallPackages()

    /** Called when the app returns to the foreground after the user may have granted "install unknown apps". */
    fun refreshPermission() {
        val update = available ?: return
        if (_state.value is UpdateStatus.PermissionRequired && installer.canInstallPackages()) {
            _state.value = UpdateStatus.Available(update)
        }
    }

    fun openPendingUserAction(): Boolean = installer.launchPendingUserAction()

    private fun startCheck(manual: Boolean) {
        if (checkJob?.isActive == true || installJob?.isActive == true) return
        checkJob = scope.launch { runCheck(manual) }
    }

    private suspend fun runCheck(manual: Boolean) {
        if (!config.enabled) {
            _state.value = UpdateStatus.Disabled
            return
        }
        val saved = store.load()
        val nowMs = now()
        if (!manual) {
            // Rate limited by GitHub: stay quiet until the window passes.
            if (nowMs < saved.notBeforeMs) return
            if (saved.lastCheckMs in 1..nowMs && nowMs - saved.lastCheckMs < config.minCheckIntervalMs) return
        }
        if (manual) _state.value = UpdateStatus.Checking

        val json = when (val response = source.fetchReleases(ReleasesRequest(saved.etag, saved.lastModified))) {
            is ReleasesResponse.Body -> {
                persist {
                    it.copy(
                        lastCheckMs = nowMs,
                        etag = response.etag,
                        lastModified = response.lastModified,
                        cachedReleasesJson = response.json,
                    )
                }
                response.json
            }
            ReleasesResponse.NotModified -> {
                persist { it.copy(lastCheckMs = nowMs) }
                saved.cachedReleasesJson
            }
            is ReleasesResponse.RateLimited -> {
                val seconds = response.retryAfterSeconds ?: DEFAULT_RATE_LIMIT_WAIT_SECONDS
                persist { it.copy(lastCheckMs = nowMs, notBeforeMs = nowMs + seconds.coerceAtLeast(0) * 1000) }
                _state.value = UpdateStatus.RateLimited
                return
            }
            ReleasesResponse.Failed -> {
                _state.value = UpdateStatus.Failed(UpdateFailure.Network)
                return
            }
        }
        if (json == null) {
            _state.value = UpdateStatus.Failed(UpdateFailure.Network)
            return
        }

        val release = selectRelease(
            releases = parseReleases(json),
            installed = ReleaseVersion.parse(config.versionName),
            allowPrereleases = config.allowPrereleases,
        )
        if (release == null) {
            available = null
            _state.value = if (manual) UpdateStatus.UpToDate else UpdateStatus.Idle
            return
        }
        val update = when (val resolution = resolveUpdate(release)) {
            is Resolution.Ready -> resolution.update
            Resolution.FetchFailed, Resolution.NoAsset -> {
                _state.value = UpdateStatus.Failed(UpdateFailure.Network, release.version.toString())
                return
            }
            Resolution.NoChecksum -> {
                _state.value = UpdateStatus.Failed(UpdateFailure.Checksum, release.version.toString())
                return
            }
        }
        if (!isNewer(update)) {
            available = null
            _state.value = if (manual) UpdateStatus.UpToDate else UpdateStatus.Idle
            return
        }
        if (!manual && store.load().skippedVersion == update.versionName) {
            _state.value = UpdateStatus.Idle
            return
        }
        available = update
        _state.value = UpdateStatus.Available(update)
        _promptVisible.value = true
    }

    /** Fetches `update.json` when the release has one; otherwise the tag and the asset digest/`.sha256` asset decide. */
    private suspend fun resolveUpdate(release: ReleaseEntry): Resolution {
        val manifestAsset = release.assets.firstOrNull { it.name == UpdateConfig.MANIFEST_ASSET }
        val manifestText = manifestAsset?.let { fetchSmallAsset(it, MAX_MANIFEST_BYTES) }
        if (manifestAsset != null && manifestText == null) return Resolution.FetchFailed
        val manifest = manifestText?.let(::parseUpdateManifest)
            ?.takeIf { ReleaseVersion.parse(it.versionName) == release.version }
        val asset = selectApkAsset(release, manifest, config.flavour) ?: return Resolution.NoAsset
        val sha256 = expectedSha256(manifest, config.flavour, asset)
            ?: release.assets
                .firstOrNull { it.name.equals(asset.name + ".sha256", ignoreCase = true) }
                ?.let { fetchSmallAsset(it, MAX_SHA_FILE_BYTES) }
                ?.let(::parseSha256File)
            ?: return Resolution.NoChecksum
        return Resolution.Ready(
            UpdateInfo(
                versionCode = manifest?.versionCode ?: 0L,
                versionName = manifest?.versionName ?: release.version.toString(),
                notes = release.notes,
                pageUrl = release.pageUrl,
                asset = asset,
                sha256 = sha256,
            ),
        )
    }

    private suspend fun fetchSmallAsset(asset: ReleaseAsset, limit: Int): String? =
        withContext(ioDispatcher) {
            runCatching {
                val download = source.openAsset(asset, 0)
                download.stream.use { readCapped(it, limit) }
            }.getOrNull()
        }

    private fun isNewer(update: UpdateInfo): Boolean {
        if (update.versionCode > 0L) return update.versionCode > config.versionCode
        val latest = ReleaseVersion.parse(update.versionName) ?: return false
        val installed = ReleaseVersion.parse(config.versionName) ?: return false
        return latest > installed
    }

    private suspend fun runInstall(update: UpdateInfo) {
        if (!installer.canInstallPackages()) {
            _state.value = UpdateStatus.PermissionRequired(update.versionName)
            _promptVisible.value = true
            return
        }
        _promptVisible.value = true
        val apkFile = try {
            download(update)
        } catch (_: ChecksumFailure) {
            _state.value = UpdateStatus.Failed(UpdateFailure.Checksum, update.versionName)
            return
        } catch (_: SecurityException) {
            _state.value = UpdateStatus.Failed(UpdateFailure.Storage, update.versionName)
            return
        } catch (_: IOException) {
            _state.value = UpdateStatus.Failed(UpdateFailure.Network, update.versionName)
            return
        }

        _state.value = UpdateStatus.Verifying(update.versionName)
        val installed = installer.installedApk()
        val downloaded = installer.readApk(apkFile)
        if (downloaded == null || downloaded.packageName != config.packageName) {
            _state.value = UpdateStatus.Failed(UpdateFailure.WrongPackage, update.versionName)
            return
        }
        if (
            installed == null || installed.signerSha256.isEmpty() ||
            downloaded.signerSha256.isEmpty() || downloaded.signerSha256 != installed.signerSha256
        ) {
            _state.value = UpdateStatus.Failed(UpdateFailure.Signature, update.versionName)
            return
        }
        if (update.versionCode > 0L && downloaded.versionCode < update.versionCode) {
            _state.value = UpdateStatus.Failed(UpdateFailure.WrongPackage, update.versionName)
            return
        }

        when (val start = installer.startInstall(apkFile)) {
            is InstallStart.Started -> {
                persist { it.copy(pendingSessionId = start.sessionId) }
                _state.value = UpdateStatus.Installing(update.versionName)
            }
            InstallStart.PermissionRequired -> {
                _state.value = UpdateStatus.PermissionRequired(update.versionName)
            }
            is InstallStart.Failed -> {
                _state.value = UpdateStatus.Failed(start.reason, update.versionName)
            }
        }
    }

    /** Downloads with Range resume. A corrupt or mismatched partial file is thrown away and fetched once more from zero. */
    private suspend fun download(update: UpdateInfo): File = withContext(ioDispatcher) {
        downloadsDir.mkdirs()
        val complete = File(downloadsDir, "update-${update.asset.id}.apk")
        val part = File(downloadsDir, "update-${update.asset.id}.apk.part")
        if (complete.exists() && sha256Of(complete).equals(update.sha256, ignoreCase = true)) return@withContext complete
        complete.delete()

        repeat(2) { attempt ->
            if (attempt > 0) part.delete()
            val start = if (part.exists()) part.length() else 0L
            val download = source.openAsset(update.asset, start)
            val append = start > 0 && download.resumed
            if (!append) part.delete()
            val total = download.totalBytes ?: update.asset.sizeBytes.takeIf { it > 0L }
            var written = if (append) start else 0L
            download.stream.use { input ->
                FileOutputStream(part, append).use { out ->
                    val buffer = ByteArray(DOWNLOAD_BUFFER)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        written += read
                        _state.value = UpdateStatus.Downloading(update.versionName, written, total)
                    }
                }
            }
            if (sha256Of(part).equals(update.sha256, ignoreCase = true)) {
                complete.delete()
                if (!part.renameTo(complete)) {
                    part.copyTo(complete, overwrite = true)
                    part.delete()
                }
                return@withContext complete
            }
            part.delete()
        }
        throw ChecksumFailure()
    }

    private fun onInstallResult(result: InstallResult) {
        when (result) {
            InstallResult.Success -> {
                persist { it.copy(pendingSessionId = null) }
                val version = available?.versionName
                available = null
                _state.value = UpdateStatus.Installed(version.orEmpty())
                _promptVisible.value = true
            }
            InstallResult.Cancelled -> {
                persist { it.copy(pendingSessionId = null) }
                _state.value = available?.let { UpdateStatus.Available(it) } ?: UpdateStatus.Idle
                _promptVisible.value = false
            }
            InstallResult.UserActionRequired -> {
                if (!installer.launchPendingUserAction()) {
                    _state.value = UpdateStatus.Failed(UpdateFailure.Install, available?.versionName)
                    _promptVisible.value = true
                }
            }
            is InstallResult.Failure -> {
                persist { it.copy(pendingSessionId = null) }
                _state.value = UpdateStatus.Failed(result.reason, available?.versionName)
                _promptVisible.value = true
            }
        }
    }

    private fun persist(transform: (UpdateState) -> UpdateState) {
        runCatching { store.save(transform(store.load())) }
    }
}

private class ChecksumFailure : IOException("checksum mismatch")

private sealed interface Resolution {
    data class Ready(val update: UpdateInfo) : Resolution
    data object FetchFailed : Resolution
    data object NoAsset : Resolution
    data object NoChecksum : Resolution
}

/** Lowercase SHA-256 hex of [file], or null when it cannot be read. */
fun sha256Of(file: File): String? = runCatching {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(DOWNLOAD_BUFFER)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    digest.digest().toHex()
}.getOrNull()

fun ByteArray.toHex(): String {
    val chars = CharArray(size * 2)
    for (i in indices) {
        val value = this[i].toInt() and 0xff
        chars[i * 2] = HEX[value ushr 4]
        chars[i * 2 + 1] = HEX[value and 0x0f]
    }
    return String(chars)
}

private const val HEX = "0123456789abcdef"

private fun readCapped(input: InputStream, limit: Int): String {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (out.size() < limit) {
        val read = input.read(buffer, 0, minOf(buffer.size, limit - out.size()))
        if (read < 0) break
        out.write(buffer, 0, read)
    }
    return out.toString("UTF-8")
}
