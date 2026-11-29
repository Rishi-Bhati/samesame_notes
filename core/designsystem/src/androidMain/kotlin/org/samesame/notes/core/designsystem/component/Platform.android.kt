package org.samesame.notes.core.designsystem.component

import android.view.Gravity
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.DialogWindowProvider
import org.samesame.notes.core.designsystem.R

@Composable
internal actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) = BackHandler(enabled = enabled, onBack = onBack)

@Composable
internal actual fun DialogWindowSetup(atBottom: Boolean) {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window
    SideEffect {
        window?.setWindowAnimations(R.style.SameSameDialogWindowAnimation)
        if (atBottom) window?.setGravity(Gravity.BOTTOM)
    }
}

@Composable
internal actual fun screenSizeDp(): IntSize = LocalConfiguration.current.let { IntSize(it.screenWidthDp, it.screenHeightDp) }

internal actual val platformIsMac: Boolean = false

internal actual val horizontalResizePointerIcon: androidx.compose.ui.input.pointer.PointerIcon =
    androidx.compose.ui.input.pointer.PointerIcon.Default

internal actual val platformDialogStyle: DialogStyle = DialogStyle.Sheet
