package org.samesame.notes.feature.notes

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.sync.api.SyncController
import org.samesame.notes.sync.api.SyncStatus
import javax.inject.Inject

/** Exposes [SyncController.status] to the notes list toolbar without adding sync dependencies to [NotesViewModel]. */
@HiltViewModel
class SyncStatusViewModel @Inject constructor(
    controller: SyncController,
) : ViewModel() {
    val status: StateFlow<SyncStatus> = controller.status
}

/**
 * Small status icon shown in the notes list toolbar ONLY while syncing or on a sync error; hidden when idle/off so
 * the toolbar matches Samsung Notes parity. Tapping opens Settings > Sync.
 */
@Composable
internal fun SyncStatusAction(
    status: SyncStatus,
    onClick: () -> Unit,
) {
    when (status) {
        is SyncStatus.Syncing, SyncStatus.Pairing -> {
            val transition = rememberInfiniteTransition(label = "sync_spin")
            val angle by transition.animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(tween(1200, easing = LinearEasing), RepeatMode.Restart),
                label = "sync_angle",
            )
            IconButton(onClick = onClick, modifier = Modifier.size(40.dp)) {
                Icon(
                    imageVector = AppIcons.Sync,
                    contentDescription = stringResource(R.string.feature_notes_syncing),
                    tint = SameSameTheme.colors.textSecondary,
                    modifier = Modifier.size(20.dp).rotate(angle),
                )
            }
        }
        is SyncStatus.Error -> {
            IconButton(onClick = onClick, modifier = Modifier.size(40.dp)) {
                Icon(
                    imageVector = AppIcons.SyncError,
                    contentDescription = stringResource(R.string.feature_notes_sync_error),
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        SyncStatus.Off, is SyncStatus.UpToDate, is SyncStatus.Offline -> Unit
    }
}
