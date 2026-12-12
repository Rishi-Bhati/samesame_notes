package org.samesame.notes.core.update.android

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.samesame.notes.core.update.InstallResult
import org.samesame.notes.core.update.UpdateFailure

/**
 * The package installer answers on a broadcast. The receiver is declared in this library's manifest, so the answer
 * survives even when the manager's coroutines are already gone; [UpdateInstallBus] hands it to the running manager and
 * keeps the "confirm this install" intent until the UI can start it.
 */
object UpdateInstallBus {
    private val _results = MutableSharedFlow<InstallResult>(extraBufferCapacity = 8)
    val results: SharedFlow<InstallResult> = _results.asSharedFlow()

    @Volatile
    private var pendingUserAction: Intent? = null

    fun takePendingUserAction(): Intent? {
        val intent = pendingUserAction
        pendingUserAction = null
        return intent
    }

    fun deliver(intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val action = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (action == null) {
                    _results.tryEmit(InstallResult.Failure(UpdateFailure.Install))
                } else {
                    pendingUserAction = action
                    _results.tryEmit(InstallResult.UserActionRequired)
                }
            }
            PackageInstaller.STATUS_SUCCESS -> _results.tryEmit(InstallResult.Success)
            PackageInstaller.STATUS_FAILURE_ABORTED -> _results.tryEmit(InstallResult.Cancelled)
            PackageInstaller.STATUS_FAILURE_INVALID -> _results.tryEmit(InstallResult.Failure(UpdateFailure.WrongPackage))
            PackageInstaller.STATUS_FAILURE_STORAGE,
            PackageInstaller.STATUS_FAILURE_INSUFFICIENT_STORAGE,
            -> _results.tryEmit(InstallResult.Failure(UpdateFailure.Storage))
            PackageInstaller.STATUS_FAILURE_CONFLICT,
            PackageInstaller.STATUS_FAILURE_BLOCKED,
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE,
            -> _results.tryEmit(InstallResult.Failure(UpdateFailure.Install))
            else -> _results.tryEmit(InstallResult.Failure(UpdateFailure.Install))
        }
        // The status message is for logs, never for the screen (it is not localised and can name internal paths).
        intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
            ?.takeIf { it.isNotBlank() }
            ?.let { android.util.Log.w("SameSameUpdate", "install session: $it") }
    }
}

/** Explicit broadcast target for `PackageInstaller.commit`; the package installer fills in the result extras. */
class UpdateInstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        UpdateInstallBus.deliver(intent)
    }

    companion object {
        const val ACTION_INSTALL_RESULT = "org.samesame.notes.action.INSTALL_RESULT"
        const val EXTRA_SESSION_ID = "session_id"
    }
}

internal object PendingIntentFactory {
    fun installResult(context: Context, sessionId: Int): PendingIntent {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        return PendingIntent.getBroadcast(
            context,
            sessionId,
            Intent(context, UpdateInstallResultReceiver::class.java)
                .setAction(UpdateInstallResultReceiver.ACTION_INSTALL_RESULT)
                .putExtra(UpdateInstallResultReceiver.EXTRA_SESSION_ID, sessionId),
            flags,
        )
    }
}
