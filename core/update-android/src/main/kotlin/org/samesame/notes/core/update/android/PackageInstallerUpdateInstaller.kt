package org.samesame.notes.core.update.android

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import org.samesame.notes.core.update.ApkIdentity
import org.samesame.notes.core.update.InstallResult
import org.samesame.notes.core.update.InstallStart
import org.samesame.notes.core.update.UpdateFailure
import org.samesame.notes.core.update.UpdateInstaller
import org.samesame.notes.core.update.toHex

/**
 * Installs the verified APK through a `PackageInstaller` session.
 *
 * On API 31+ the session asks for `USER_ACTION_NOT_REQUIRED`, so a normal in-app update can go through without the extra
 * "Do you want to update this app?" sheet where the platform allows it. Every other platform still gets the standard
 * confirmation (delivered as [InstallResult.UserActionRequired]).
 */
class PackageInstallerUpdateInstaller(private val context: Context) : UpdateInstaller {

    private val packageManager: PackageManager get() = context.packageManager
    private val installer: PackageInstaller get() = packageManager.packageInstaller

    override val results: Flow<InstallResult> = UpdateInstallBus.results

    override fun canInstallPackages(): Boolean =
        packageManager.canRequestPackageInstalls()

    override fun installedApk(): ApkIdentity? = runCatching {
        identityOf(packageManager.getPackageInfo(context.packageName, signatureFlags))
    }.getOrNull()

    override fun readApk(apkFile: File): ApkIdentity? = runCatching {
        @Suppress("DEPRECATION")
        packageManager.getPackageArchiveInfo(apkFile.absolutePath, signatureFlags)
    }.getOrNull()?.let(::identityOf)

    override fun startInstall(apkFile: File): InstallStart {
        if (!canInstallPackages()) return InstallStart.PermissionRequired
        return try {
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(context.packageName)
                setSize(apkFile.length())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    // Allowed to be silent where the platform grants it; otherwise the system still asks.
                    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
            }
            val sessionId = installer.createSession(params)
            val session = installer.openSession(sessionId)
            try {
                session.openWrite("base.apk", 0, apkFile.length()).use { out ->
                    apkFile.inputStream().use { input -> input.copyTo(out) }
                    session.fsync(out)
                }
                val callback = PendingIntentFactory.installResult(context, sessionId)
                session.commit(callback.intentSender)
            } finally {
                session.close()
            }
            InstallStart.Started(sessionId)
        } catch (_: SecurityException) {
            InstallStart.PermissionRequired
        } catch (_: IOException) {
            InstallStart.Failed(UpdateFailure.Storage)
        } catch (_: RuntimeException) {
            InstallStart.Failed(UpdateFailure.Install)
        }
    }

    override fun launchPendingUserAction(): Boolean {
        val intent = UpdateInstallBus.takePendingUserAction() ?: return false
        return try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    override fun isSessionActive(sessionId: Int): Boolean =
        runCatching { installer.getSessionInfo(sessionId) != null }.getOrDefault(false)

    override fun abandonSession(sessionId: Int) {
        runCatching { installer.abandonSession(sessionId) }
    }

    private val signatureFlags: Int
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }

    private fun identityOf(info: android.content.pm.PackageInfo): ApkIdentity {
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
        return ApkIdentity(
            packageName = info.packageName,
            versionCode = versionCode,
            signerSha256 = signerDigests(info),
        )
    }

    @Suppress("DEPRECATION")
    private fun signerDigests(info: android.content.pm.PackageInfo): Set<String> {
        // A downloaded APK is the interesting case: on some platforms the archive info carries signingInfo and on
        // others the legacy signatures array, so take whichever is filled in.
        val signatures: Array<Signature>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners ?: info.signatures
        } else {
            info.signatures
        }
        if (signatures == null || signatures.isEmpty()) return emptySet()
        return signatures.mapTo(mutableSetOf()) { signature ->
            java.security.MessageDigest.getInstance("SHA-256")
                .digest(signature.toByteArray())
                .toHex()
        }
    }
}
