package org.samesame.notes.core.update

import java.io.File
import java.io.InputStream
import kotlinx.coroutines.flow.Flow

/** Conditional request state, so a check that changes nothing costs one 304 instead of a rate-limit slot's worth of JSON. */
data class ReleasesRequest(val etag: String?, val lastModified: String?)

sealed interface ReleasesResponse {
    data class Body(val json: String, val etag: String?, val lastModified: String?) : ReleasesResponse
    data object NotModified : ReleasesResponse
    data class RateLimited(val retryAfterSeconds: Long?) : ReleasesResponse
    data object Failed : ReleasesResponse
}

/**
 * Where updates come from. The GitHub implementation is the only one shipped; a store build can bind another one, or
 * turn the whole feature off with `UpdateConfig.enabled`.
 */
interface UpdateSource {
    suspend fun fetchReleases(request: ReleasesRequest): ReleasesResponse

    /**
     * Opens one asset. [fromByte] asks the server to resume; [AssetDownload.resumed] is true only when it did. The
     * caller closes [AssetDownload.stream].
     */
    suspend fun openAsset(asset: ReleaseAsset, fromByte: Long): AssetDownload
}

data class AssetDownload(val stream: InputStream, val totalBytes: Long?, val resumed: Boolean)

/** Small persisted facts: the 12-hour clock, the ETag/cached body, the skipped version, the waiting install session. */
data class UpdateState(
    val lastCheckMs: Long = 0,
    val etag: String? = null,
    val lastModified: String? = null,
    val cachedReleasesJson: String? = null,
    val skippedVersion: String? = null,
    val notBeforeMs: Long = 0,
    val pendingSessionId: Int? = null,
)

interface UpdateStateStore {
    fun load(): UpdateState
    fun save(state: UpdateState)
}

/** A package as the package manager sees it. [signerSha256] is the set of signing certificate digests, lowercase hex. */
data class ApkIdentity(val packageName: String, val versionCode: Long, val signerSha256: Set<String>)

sealed interface InstallStart {
    data class Started(val sessionId: Int) : InstallStart
    data object PermissionRequired : InstallStart
    data class Failed(val reason: UpdateFailure) : InstallStart
}

sealed interface InstallResult {
    data object Success : InstallResult
    data object Cancelled : InstallResult
    data object UserActionRequired : InstallResult
    data class Failure(val reason: UpdateFailure) : InstallResult
}

/**
 * Installs a verified APK. The Android implementation uses a `PackageInstaller` session; certificate checks compare the
 * APK's signers with the installed app's signers through `PackageManager`, never by trusting the download.
 */
interface UpdateInstaller {
    val results: Flow<InstallResult>

    /** False until the user allows this app to install unknown apps (or the install is silent/privileged). */
    fun canInstallPackages(): Boolean

    fun installedApk(): ApkIdentity?

    /** Null when the file is not a readable APK. */
    fun readApk(apkFile: File): ApkIdentity?

    fun startInstall(apkFile: File): InstallStart

    /** Launches the confirmation the package installer asked for. False when it could not be started. */
    fun launchPendingUserAction(): Boolean

    fun isSessionActive(sessionId: Int): Boolean

    fun abandonSession(sessionId: Int)
}
