package org.samesame.notes.core.update

import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class UpdateManagerTest {

    @get:Rule val temp = TemporaryFolder()

    private val packageName = "org.samesame.notes"
    private val apkBytes = ("Android package placeholder " + "x".repeat(400)).toByteArray()
    private val apkSha = sha256(apkBytes)
    private val apkName = "SameSame-notes-release.apk"

    @Test fun findsNewerReleaseWithManifestVersionCode() = runTest {
        val manager = newManager()
        manager.checkNow()
        advanceUntilIdle()

        val state = manager.state.value as UpdateStatus.Available
        assertThat(state.update.versionCode).isEqualTo(12L)
        assertThat(state.update.versionName).isEqualTo("0.5.0-alpha")
        assertThat(state.update.sha256).isEqualTo(apkSha)
        assertThat(manager.promptVisible.value).isTrue()
    }

    @Test fun reportsUpToDateWhenTagIsNewerButVersionCodeIsNot() = runTest {
        val manager = newManager(manifest = manifestJson(versionCode = 10))
        manager.checkNow()
        advanceUntilIdle()
        assertThat(manager.state.value).isEqualTo(UpdateStatus.UpToDate)
        assertThat(manager.promptVisible.value).isFalse()
    }

    @Test fun stableInstallIgnoresPrerelease() = runTest {
        val manager = newManager(
            release = releaseJson(tag = "v0.5.0-alpha", prerelease = true),
            config = config(versionCode = 10, versionName = "0.4.1"),
        )
        manager.checkNow()
        advanceUntilIdle()
        assertThat(manager.state.value).isEqualTo(UpdateStatus.UpToDate)
    }

    @Test fun automaticCheckHonoursTwelveHourInterval() = runTest {
        var now = 1_000_000L
        val manager = newManager(now = { now })
        manager.checkAutomatically()
        advanceUntilIdle()
        assertThat(source.fetchCalls).isEqualTo(1)
        manager.dismissPrompt()

        manager.checkAutomatically()
        advanceUntilIdle()
        assertThat(source.fetchCalls).isEqualTo(1)

        now += 13L * 60 * 60 * 1000
        manager.checkAutomatically()
        advanceUntilIdle()
        assertThat(source.fetchCalls).isEqualTo(2)
    }

    @Test fun manualCheckAlwaysGoesOut() = runTest {
        val manager = newManager()
        manager.checkAutomatically()
        advanceUntilIdle()
        manager.checkNow()
        advanceUntilIdle()
        assertThat(source.fetchCalls).isEqualTo(2)
    }

    @Test fun notModifiedReusesCachedReleaseList() = runTest {
        val manager = newManager()
        manager.checkNow()
        advanceUntilIdle()
        assertThat(source.lastRequest?.etag).isNull()

        source.response = ReleasesResponse.NotModified
        manager.checkNow()
        advanceUntilIdle()

        assertThat(source.lastRequest?.etag).isEqualTo("W/\"release-list\"")
        assertThat(manager.state.value).isInstanceOf(UpdateStatus.Available::class.java)
    }

    @Test fun rateLimitStopsAutomaticChecksUntilTheWindowPasses() = runTest {
        var now = 5_000_000L
        val manager = newManager(response = ReleasesResponse.RateLimited(retryAfterSeconds = 3600), now = { now })
        manager.checkAutomatically()
        advanceUntilIdle()
        assertThat(manager.state.value).isEqualTo(UpdateStatus.RateLimited)
        assertThat(store.value.notBeforeMs).isGreaterThan(now)

        manager.checkAutomatically()
        advanceUntilIdle()
        assertThat(source.fetchCalls).isEqualTo(1)

        now += 3601_000L
        manager.checkAutomatically()
        advanceUntilIdle()
        assertThat(source.fetchCalls).isEqualTo(2)
    }

    @Test fun skippedVersionIsSilentAutomaticallyButShownOnManualCheck() = runTest {
        var now = 1_000_000L
        val manager = newManager(now = { now })
        manager.checkNow()
        advanceUntilIdle()
        manager.skipCurrentVersion()
        assertThat(store.value.skippedVersion).isEqualTo("0.5.0-alpha")
        assertThat(manager.state.value).isEqualTo(UpdateStatus.Idle)

        now += 13L * 60 * 60 * 1000
        manager.checkAutomatically()
        advanceUntilIdle()
        assertThat(manager.state.value).isEqualTo(UpdateStatus.Idle)
        assertThat(manager.promptVisible.value).isFalse()

        manager.checkNow()
        advanceUntilIdle()
        assertThat(manager.state.value).isInstanceOf(UpdateStatus.Available::class.java)
        assertThat(manager.promptVisible.value).isTrue()
    }

    @Test fun checksumMismatchRefusesInstall() = runTest {
        val wrong = "f".repeat(64)
        val manager = newManager(manifest = manifestJson(sha = wrong))
        manager.checkNow()
        advanceUntilIdle()
        manager.install()
        advanceUntilIdle()

        assertThat(manager.state.value).isEqualTo(UpdateStatus.Failed(UpdateFailure.Checksum, "0.5.0-alpha"))
        assertThat(installer.startCalls).isEqualTo(0)
    }

    @Test fun signerMismatchRefusesInstall() = runTest {
        val manager = newManager()
        manager.checkNow()
        advanceUntilIdle()
        installer.downloaded =
            ApkIdentity(packageName, 12, setOf("a certificate from another key"))
        manager.install()
        advanceUntilIdle()

        assertThat(manager.state.value).isEqualTo(UpdateStatus.Failed(UpdateFailure.Signature, "0.5.0-alpha"))
        assertThat(installer.startCalls).isEqualTo(0)
    }

    @Test fun wrongPackageRefusesInstall() = runTest {
        val manager = newManager()
        manager.checkNow()
        advanceUntilIdle()
        installer.downloaded = ApkIdentity("com.example.other", 12, setOf("signer"))
        manager.install()
        advanceUntilIdle()

        assertThat(manager.state.value).isEqualTo(UpdateStatus.Failed(UpdateFailure.WrongPackage, "0.5.0-alpha"))
        assertThat(installer.startCalls).isEqualTo(0)
    }

    @Test fun missingChecksumRefusesInstall() = runTest {
        val manager = newManager(
            release = releaseJson(apkDigest = null, manifest = false),
            manifest = null,
        )
        manager.checkNow()
        advanceUntilIdle()
        assertThat(manager.state.value).isEqualTo(UpdateStatus.Failed(UpdateFailure.Checksum, "0.5.0-alpha"))
        assertThat(installer.startCalls).isEqualTo(0)
    }

    @Test fun withoutInstallPermissionItAsksFirst() = runTest {
        val manager = newManager()
        installer.permission = false
        manager.checkNow()
        advanceUntilIdle()
        manager.install()
        advanceUntilIdle()

        assertThat(manager.state.value).isEqualTo(UpdateStatus.PermissionRequired("0.5.0-alpha"))
        assertThat(manager.promptVisible.value).isTrue()
        assertThat(source.requestedOffsets).isEmpty()
    }

    @Test fun interruptedDownloadResumesFromThePartialFile() = runTest {
        val manager = newManager()
        manager.checkNow()
        advanceUntilIdle()
        source.failAfter = 7
        manager.install()
        advanceUntilIdle()

        assertThat(manager.state.value).isEqualTo(UpdateStatus.Failed(UpdateFailure.Network, "0.5.0-alpha"))
        val part = downloads!!.listFiles()!!.first { it.name.endsWith(".part") }
        assertThat(part.length()).isEqualTo(7L)

        source.failAfter = null
        manager.install()
        advanceUntilIdle()

        assertThat(source.requestedOffsets).containsExactly(0L, 7L).inOrder()
        assertThat(manager.state.value).isEqualTo(UpdateStatus.Installing("0.5.0-alpha"))
        assertThat(installer.startCalls).isEqualTo(1)
        assertThat(installer.lastApk!!.readBytes()).isEqualTo(apkBytes)
    }

    @Test fun successResultEndsInInstalled() = runTest {
        val manager = newManager()
        manager.checkNow()
        advanceUntilIdle()
        manager.install()
        advanceUntilIdle()
        installer.emit(InstallResult.Success)
        advanceUntilIdle()

        assertThat(manager.state.value).isEqualTo(UpdateStatus.Installed("0.5.0-alpha"))
        assertThat(store.value.pendingSessionId).isNull()
        assertThat(installer.installedSessionId).isEqualTo(77)
    }

    @Test fun cancelledInstallRestoresTheOffer() = runTest {
        val manager = newManager()
        manager.checkNow()
        advanceUntilIdle()
        manager.install()
        advanceUntilIdle()
        installer.emit(InstallResult.Cancelled)
        advanceUntilIdle()

        assertThat(manager.state.value).isInstanceOf(UpdateStatus.Available::class.java)
        assertThat(manager.promptVisible.value).isFalse()
    }

    @Test fun userActionIsLaunchedThroughTheInstaller() = runTest {
        val manager = newManager()
        manager.checkNow()
        advanceUntilIdle()
        manager.install()
        advanceUntilIdle()
        installer.emit(InstallResult.UserActionRequired)
        advanceUntilIdle()
        assertThat(installer.pendingActionLaunches).isEqualTo(1)
        assertThat(manager.state.value).isEqualTo(UpdateStatus.Installing("0.5.0-alpha"))
    }

    @Test fun failedUserActionBecomesAnInstallFailure() = runTest {
        val manager = newManager()
        manager.checkNow()
        advanceUntilIdle()
        manager.install()
        advanceUntilIdle()
        installer.launchResult = false
        installer.emit(InstallResult.UserActionRequired)
        advanceUntilIdle()
        assertThat(manager.state.value).isEqualTo(UpdateStatus.Failed(UpdateFailure.Install, "0.5.0-alpha"))
    }

    @Test fun disabledConfigTouchesNothing() = runTest {
        val manager = newManager(config = config(enabled = false))
        manager.checkAutomatically()
        manager.checkNow()
        manager.install()
        advanceUntilIdle()
        assertThat(manager.state.value).isEqualTo(UpdateStatus.Disabled)
        assertThat(source.fetchCalls).isEqualTo(0)
    }

    // ---- harness ---------------------------------------------------------------------------------

    private var downloads: File? = null
    private lateinit var source: FakeSource
    private lateinit var installer: FakeInstaller
    private lateinit var store: MemoryStore
    private lateinit var manager: UpdateManager

    @Test fun refreshPermissionReturnsToAvailableOnceGranted() = runTest {
        val manager = newManager()
        installer.permission = false
        manager.checkNow()
        advanceUntilIdle()
        manager.install()
        advanceUntilIdle()
        assertThat(manager.state.value).isInstanceOf(UpdateStatus.PermissionRequired::class.java)

        manager.refreshPermission()
        assertThat(manager.state.value).isInstanceOf(UpdateStatus.PermissionRequired::class.java)

        installer.permission = true
        manager.refreshPermission()
        assertThat(manager.state.value).isInstanceOf(UpdateStatus.Available::class.java)
    }

    private fun TestScope.newManager(
        response: ReleasesResponse? = null,
        release: String = releaseJson(),
        manifest: String? = manifestJson(),
        config: UpdateConfig = config(),
        now: () -> Long = { 1_000_000L },
    ): UpdateManager {
        val downloadsDir = temp.newFolder()
        downloads = downloadsDir
        source = FakeSource(
            release,
            manifest,
            apkBytes,
            response ?: ReleasesResponse.Body(release, etag = "W/\"release-list\"", lastModified = null),
        )
        installer = FakeInstaller(packageName)
        store = MemoryStore()
        manager = UpdateManager(
            config = config,
            source = source,
            installer = installer,
            store = store,
            scope = backgroundScope,
            downloadsDir = downloadsDir,
            now = now,
            ioDispatcher = StandardTestDispatcher(testScheduler),
        )
        return manager
    }

    private fun config(enabled: Boolean = true, versionCode: Long = 10, versionName: String = "0.4.1-alpha") =
        UpdateConfig(
            enabled = enabled,
            packageName = packageName,
            versionCode = versionCode,
            versionName = versionName,
            flavour = UpdateFlavour.Release,
            allowPrereleases = ReleaseVersion.parse(versionName)?.isPrerelease ?: false,
            releasesUrl = UpdateConfig.DEFAULT_RELEASES_URL,
        )

    private fun releaseJson(
        tag: String = "v0.5.0-alpha",
        prerelease: Boolean = true,
        manifest: Boolean = true,
        apkDigest: String? = apkSha,
    ): String {
        val assets = buildList {
            if (manifest) {
                add(
                    """{"id":1,"name":"update.json","size":100,""" +
                        """"browser_download_url":"https://github.com/Rishi-Bhati/samesame_notes/releases/download/$tag/update.json"}""",
                )
            }
            add(
                """{"id":2,"name":"$apkName","size":${apkBytes.size},""" +
                    """"digest":${apkDigest?.let { "\"sha256:$it\"" } ?: "null"},""" +
                    """"browser_download_url":"https://github.com/Rishi-Bhati/samesame_notes/releases/download/$tag/$apkName"}""",
            )
        }
        return """[{"tag_name":"$tag","draft":false,"prerelease":$prerelease,"body":"Faster sync and PDF fixes",""" +
            """"assets":[${assets.joinToString(",")}]}]"""
    }

    private fun manifestJson(
        versionCode: Long = 12,
        versionName: String = "0.5.0-alpha",
        sha: String = apkSha,
    ) = """{"versionCode":$versionCode,"versionName":"$versionName",""" +
        """"apks":{"release":{"name":"$apkName","sha256":"$sha"},""" +
        """"debug":{"name":"SameSame-notes-debug.apk","sha256":"$sha"}}}"""

    private class MemoryStore(var value: UpdateState = UpdateState()) : UpdateStateStore {
        override fun load(): UpdateState = value
        override fun save(state: UpdateState) { value = state }
    }

    private class FakeInstaller(private val packageName: String) : UpdateInstaller {
        private val flow = MutableSharedFlow<InstallResult>(extraBufferCapacity = 8)
        override val results: SharedFlow<InstallResult> = flow.asSharedFlow()

        var permission = true
        var installed: ApkIdentity? = ApkIdentity(packageName, 10, setOf("signer"))
        var downloaded: ApkIdentity? = ApkIdentity(packageName, 12, setOf("signer"))
        var startResult: InstallStart = InstallStart.Started(77)
        var startCalls = 0
        var lastApk: File? = null
        var pendingActionLaunches = 0
        var launchResult = true
        var installedSessionId: Int? = null

        override fun canInstallPackages() = permission
        override fun installedApk() = installed
        override fun readApk(apkFile: File): ApkIdentity? { lastApk = apkFile; return downloaded }
        override fun startInstall(apkFile: File): InstallStart {
            startCalls++
            return startResult.also { if (it is InstallStart.Started) installedSessionId = it.sessionId }
        }
        override fun launchPendingUserAction(): Boolean { pendingActionLaunches++; return launchResult }
        override fun isSessionActive(sessionId: Int) = false
        override fun abandonSession(sessionId: Int) {}
        suspend fun emit(result: InstallResult) = flow.emit(result)
    }

    private class FakeSource(
        private val releaseJson: String,
        private val manifestJson: String?,
        private val apkBytes: ByteArray,
        var response: ReleasesResponse,
    ) : UpdateSource {
        var fetchCalls = 0
        var lastRequest: ReleasesRequest? = null
        val requestedOffsets = mutableListOf<Long>()
        var failAfter: Int? = null

        override suspend fun fetchReleases(request: ReleasesRequest): ReleasesResponse {
            fetchCalls++
            lastRequest = request
            return response
        }

        override suspend fun openAsset(asset: ReleaseAsset, fromByte: Long): AssetDownload {
            if (asset.name == "update.json") {
                val text = manifestJson?.toByteArray() ?: ByteArray(0)
                return AssetDownload(ByteArrayInputStream(text), text.size.toLong(), resumed = false)
            }
            requestedOffsets += fromByte
            val slice = apkBytes.copyOfRange(fromByte.toInt(), apkBytes.size)
            val stream: InputStream = failAfter?.let { FailingInputStream(slice, it) } ?: ByteArrayInputStream(slice)
            return AssetDownload(stream, apkBytes.size.toLong(), resumed = fromByte > 0L)
        }
    }

    private class FailingInputStream(private val data: ByteArray, private val failAfter: Int) : InputStream() {
        private var position = 0
        override fun read(): Int {
            val one = ByteArray(1)
            val read = read(one, 0, 1)
            return if (read < 0) -1 else one[0].toInt() and 0xff
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (position >= failAfter) throw IOException("connection reset")
            if (len == 0) return 0
            val count = minOf(len, failAfter - position, data.size - position)
            if (count <= 0) return -1
            System.arraycopy(data, position, b, off, count)
            position += count
            return count
        }
    }

    private companion object {
        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).toHex()
    }
}
