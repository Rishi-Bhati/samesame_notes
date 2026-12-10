package org.samesame.notes.core.designsystem.component

import androidx.compose.runtime.staticCompositionLocalOf

/** How [AppDialog] presents itself. */
enum class DialogStyle {
    /** Android: a platform dialog window, centred or at the bottom, with the Android window animation. */
    Sheet,

    /** Desktop: a centred card over a scrim inside the window ([DesktopAppDialog]). */
    Centred,
}

/** The dialog style in effect; defaults to the platform's ([DialogStyle.Sheet] on Android). */
val LocalDialogStyle = staticCompositionLocalOf { platformDialogStyle }
