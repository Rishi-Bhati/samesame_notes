package org.samesame.notes.core.designsystem.component

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntSize

@Composable
internal actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) = Unit

@Composable
internal actual fun DialogWindowSetup(atBottom: Boolean) = Unit

@Composable
internal actual fun screenSizeDp(): IntSize {
    val size = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current.density
    return IntSize((size.width / density).toInt(), (size.height / density).toInt())
}

internal actual val platformIsMac: Boolean = System.getProperty("os.name").orEmpty().lowercase().startsWith("mac")

internal actual val horizontalResizePointerIcon: androidx.compose.ui.input.pointer.PointerIcon =
    androidx.compose.ui.input.pointer.PointerIcon(java.awt.Cursor(java.awt.Cursor.E_RESIZE_CURSOR))

internal actual val platformDialogStyle: DialogStyle = DialogStyle.Centred
