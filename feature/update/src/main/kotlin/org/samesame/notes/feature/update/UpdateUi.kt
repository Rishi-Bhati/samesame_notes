package org.samesame.notes.feature.update

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.samesame.notes.core.designsystem.component.AppPillButton
import org.samesame.notes.core.designsystem.theme.SameSameText
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.designsystem.theme.fixedSp
import org.samesame.notes.core.update.UpdateFailure
import org.samesame.notes.core.update.UpdateStatus

/**
 * Lives once in the app's root content: starts the at-most-every-12-hours check and shows the update dialog whenever the
 * manager wants attention. It never blocks the notes UI for more than the dialog itself.
 */
@Composable
fun UpdateBannerHost(viewModel: UpdateViewModel = hiltViewModel()) {
    val status by viewModel.status.collectAsStateWithLifecycle()
    val visible by viewModel.promptVisible.collectAsStateWithLifecycle()

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refreshPermission()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) { viewModel.checkOnStart() }

    if (visible) {
        UpdateDialog(
            status = status,
            onInstall = viewModel::install,
            onDismiss = viewModel::dismiss,
            onSkip = viewModel::skip,
        )
    }
}

/** The block Settings > About shows where the old "Download" button opened a browser. */
@Composable
fun UpdateAboutSection(modifier: Modifier = Modifier, viewModel: UpdateViewModel = hiltViewModel()) {
    val status by viewModel.status.collectAsStateWithLifecycle()
    if (status == UpdateStatus.Disabled) return
    val context = LocalContext.current
    val colors = SameSameTheme.colors
    val message = statusMessage(status)
    if (message != null) {
        Text(
            message,
            style = SameSameText.LargeSubtitle.fixed(),
            fontSize = fixedSp(14f),
            lineHeight = fixedSp(19f),
            color = colors.textSecondary,
            textAlign = TextAlign.Center,
            modifier = modifier
                .padding(start = 32.dp, end = 32.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
    AppPillButton(
        buttonLabel(status),
        {
            when (status) {
                is UpdateStatus.Available -> viewModel.install()
                is UpdateStatus.PermissionRequired -> if (viewModel.canInstallPackages()) viewModel.install() else openInstallSettings(context)
                is UpdateStatus.Checking, is UpdateStatus.Downloading, is UpdateStatus.Verifying,
                is UpdateStatus.Installing,
                -> Unit
                else -> viewModel.checkNow()
            }
        },
        Modifier.padding(top = 14.dp).width(222.dp).height(44.dp),
    )
}

@Composable
private fun statusMessage(status: UpdateStatus): String? = when (status) {
    UpdateStatus.Idle, UpdateStatus.Disabled -> null
    UpdateStatus.Checking -> stringResource(R.string.feature_update_checking)
    UpdateStatus.UpToDate -> stringResource(R.string.feature_update_latest)
    is UpdateStatus.Available -> stringResource(R.string.feature_update_available, status.update.versionName)
    is UpdateStatus.Downloading -> {
        val percent = status.percent()
        if (percent != null) {
            stringResource(R.string.feature_update_download_progress, status.versionName, percent)
        } else {
            stringResource(R.string.feature_update_downloading)
        }
    }
    is UpdateStatus.Verifying -> stringResource(R.string.feature_update_checking_download)
    is UpdateStatus.Installing -> stringResource(R.string.feature_update_installing)
    is UpdateStatus.Installed -> stringResource(R.string.feature_update_installed_short)
    is UpdateStatus.PermissionRequired -> stringResource(R.string.feature_update_permission_short)
    is UpdateStatus.Failed -> failureMessage(status.reason)
    UpdateStatus.RateLimited -> stringResource(R.string.feature_update_rate_limited)
}

@Composable
private fun buttonLabel(status: UpdateStatus): String = stringResource(
    when (status) {
        is UpdateStatus.Available -> R.string.feature_update_now
        is UpdateStatus.PermissionRequired -> R.string.feature_update_permission_open
        is UpdateStatus.Checking -> R.string.feature_update_checking
        is UpdateStatus.Downloading -> R.string.feature_update_downloading
        is UpdateStatus.Verifying, is UpdateStatus.Installing -> R.string.feature_update_installing
        else -> R.string.feature_update_check
    },
)

@Composable
private fun UpdateDialog(
    status: UpdateStatus,
    onInstall: () -> Unit,
    onDismiss: () -> Unit,
    onSkip: () -> Unit,
) {
    val colors = SameSameTheme.colors
    val context = LocalContext.current
    val title = when (status) {
        is UpdateStatus.Available -> stringResource(R.string.feature_update_available_title, status.update.versionName)
        is UpdateStatus.Downloading -> stringResource(R.string.feature_update_downloading_title)
        is UpdateStatus.Verifying -> stringResource(R.string.feature_update_checking_download)
        is UpdateStatus.Installing -> stringResource(R.string.feature_update_installing_title)
        is UpdateStatus.Installed -> stringResource(R.string.feature_update_installed_title)
        is UpdateStatus.PermissionRequired -> stringResource(R.string.feature_update_permission_title)
        is UpdateStatus.Failed -> stringResource(R.string.feature_update_failed_title)
        else -> return
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier
                .padding(horizontal = 10.dp, vertical = 16.dp)
                .fillMaxWidth()
                .background(colors.dialog, RoundedCornerShape(28.dp))
                .padding(start = 24.dp, end = 24.dp, top = 26.5.dp, bottom = 14.dp),
        ) {
            Text(title, style = SameSameText.Button, color = colors.textPrimary)
            when (status) {
                is UpdateStatus.Available -> AvailableBody(status, onSkip)
                is UpdateStatus.Downloading -> ProgressBody(status)
                is UpdateStatus.Verifying -> BusyBody(stringResource(R.string.feature_update_checking_download))
                is UpdateStatus.Installing -> BusyBody(stringResource(R.string.feature_update_installing_body))
                is UpdateStatus.Installed -> Body(stringResource(R.string.feature_update_installed_body, status.versionName))
                is UpdateStatus.PermissionRequired -> Body(stringResource(R.string.feature_update_permission_body))
                is UpdateStatus.Failed -> Body(failureMessage(status.reason))
                else -> Unit
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 16.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when (status) {
                    is UpdateStatus.Available -> {
                        DialogAction(stringResource(R.string.feature_update_later), onDismiss)
                        DialogAction(stringResource(R.string.feature_update_now), onInstall, primary = true)
                    }
                    is UpdateStatus.PermissionRequired -> {
                        DialogAction(stringResource(R.string.feature_update_cancel), onDismiss)
                        DialogAction(
                            stringResource(R.string.feature_update_permission_open),
                            { openInstallSettings(context) },
                            primary = true,
                        )
                    }
                    is UpdateStatus.Failed -> {
                        DialogAction(stringResource(R.string.feature_update_later), onDismiss)
                        DialogAction(stringResource(R.string.feature_update_try_again), onInstall, primary = true)
                    }
                    is UpdateStatus.Installed -> DialogAction(stringResource(R.string.feature_update_done), onDismiss, primary = true)
                    else -> DialogAction(stringResource(R.string.feature_update_hide), onDismiss)
                }
            }
        }
    }
}

@Composable
private fun AvailableBody(status: UpdateStatus.Available, onSkip: () -> Unit) {
    val notes = trimmedNotes(status.update.notes)
    if (notes != null) {
        Text(
            stringResource(R.string.feature_update_whats_new),
            style = SameSameText.ListTitle,
            color = SameSameTheme.colors.textPrimary,
            modifier = Modifier.padding(top = 20.dp, bottom = 6.dp),
        )
        Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
            Text(
                notes,
                style = SameSameText.ListBody,
                color = SameSameTheme.colors.textSecondary,
            )
        }
    }
    Text(
        stringResource(R.string.feature_update_skip),
        style = SameSameText.ListBody,
        color = SameSameTheme.colors.textSecondary,
        modifier = Modifier
            .padding(top = 16.dp)
            .clickable(onClick = onSkip)
            .padding(vertical = 4.dp),
    )
}

@Composable
private fun ProgressBody(status: UpdateStatus.Downloading) {
    val percent = status.percent()
    Column(Modifier.padding(top = 20.dp)) {
        Body(
            if (percent != null) {
                stringResource(R.string.feature_update_download_progress, status.versionName, percent)
            } else {
                stringResource(R.string.feature_update_downloading)
            },
        )
        ProgressTrack(percent?.let { it / 100f })
    }
}

@Composable
private fun BusyBody(message: String) {
    Body(message)
    ProgressTrack(null)
}

/** A 4 dp track; [fraction] is the accent part, and an unknown total shows the indeterminate sliver. */
@Composable
private fun ProgressTrack(fraction: Float?) {
    // `fillMaxWidth` wants a fraction above zero, so 0 % keeps a hairline instead of throwing.
    val filled = (fraction ?: 0.3f).coerceIn(0.02f, 1f)
    Box(
        Modifier
            .padding(top = 12.dp)
            .fillMaxWidth()
            .height(4.dp)
            .background(SameSameTheme.colors.divider, RoundedCornerShape(2.dp)),
    ) {
        Box(
            Modifier
                .fillMaxWidth(filled)
                .fillMaxHeight()
                .background(SameSameTheme.colors.accent, RoundedCornerShape(2.dp)),
        )
    }
}

@Composable
private fun Body(text: String) {
    Text(
        text,
        style = SameSameText.DialogMessage,
        color = SameSameTheme.colors.textSecondary,
        modifier = Modifier.padding(top = 14.dp),
    )
}

@Composable
private fun DialogAction(label: String, onClick: () -> Unit, primary: Boolean = false) {
    Box(
        modifier = Modifier
            .height(48.dp)
            .clickable(onClick = onClick)
            .padding(start = 18.dp),
        contentAlignment = Alignment.CenterEnd,
    ) {
        Text(
            label,
            style = SameSameText.Button.copy(fontSize = 18.sp),
            color = if (primary) SameSameTheme.colors.accent else SameSameTheme.colors.textPrimary,
        )
    }
}

/** Release bodies can be long; the dialog shows the start, and never more than a screen or two of text. */
internal fun trimmedNotes(notes: String): String? {
    val plain = notes
        .replace("\r\n", "\n")
        .lineSequence()
        .joinToString("\n") { it.removePrefix("### ").removePrefix("## ").removePrefix("# ").trimEnd() }
        .trim()
    if (plain.isEmpty()) return null
    if (plain.length <= 1200) return plain
    val cut = plain.take(1200)
    return cut.substringBeforeLast('\n', cut) + "…"
}

private fun UpdateStatus.Downloading.percent(): Int? {
    val total = totalBytes?.takeIf { it > 0 } ?: return null
    return ((downloadedBytes * 100) / total).toInt().coerceIn(0, 100)
}

@Composable
private fun failureMessage(reason: UpdateFailure): String = stringResource(
    when (reason) {
        UpdateFailure.Network -> R.string.feature_update_error_network
        UpdateFailure.Checksum -> R.string.feature_update_error_checksum
        UpdateFailure.Signature -> R.string.feature_update_error_signature
        UpdateFailure.WrongPackage -> R.string.feature_update_error_package
        UpdateFailure.Storage -> R.string.feature_update_error_storage
        UpdateFailure.Install -> R.string.feature_update_error_install
        UpdateFailure.Unknown -> R.string.feature_update_error_unknown
    },
)

/** The standard "install unknown apps" screen for this package, with a fallback to the app details page. */
private fun openInstallSettings(context: Context) {
    val packageUri = Uri.parse("package:${context.packageName}")
    val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, packageUri)
    val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
    if (context !is Activity) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        runCatching { context.startActivity(fallback) }
    }
}
