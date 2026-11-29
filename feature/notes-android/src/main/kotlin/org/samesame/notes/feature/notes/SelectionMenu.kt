package org.samesame.notes.feature.notes

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.unit.dp
import org.samesame.notes.core.designsystem.theme.SameSameText
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.designsystem.theme.capped

/** The extra delete-dialog line when [lockedCount] locked notes would be deleted too; nothing when there are none. */
@Composable
internal fun LockedDeleteNotice(lockedCount: Int) {
    if (lockedCount <= 0) return
    Text(
        pluralStringResource(R.plurals.feature_notes_delete_includes_locked, lockedCount, lockedCount),
        style = SameSameText.DialogMessage.capped(), color = SameSameTheme.colors.textPrimary,
        modifier = Modifier.padding(top = 12.dp),
    )
}
