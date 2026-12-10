@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package org.samesame.notes.core.designsystem.component

import androidx.compose.runtime.Composable
import androidx.compose.ui.input.pointer.PointerIcon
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

private fun jsIsMac(): Boolean = js("typeof navigator !== 'undefined' && /Mac|iPhone|iPad/.test(navigator.platform || '')")

internal actual val platformIsMac: Boolean = jsIsMac()

internal actual val horizontalResizePointerIcon: PointerIcon = PointerIcon.Default

internal actual val platformDialogStyle: DialogStyle = DialogStyle.Centred
