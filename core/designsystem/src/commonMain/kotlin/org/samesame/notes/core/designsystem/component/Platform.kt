package org.samesame.notes.core.designsystem.component

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.IntSize

/** System Back while [enabled] (Android: the activity's back dispatcher; desktop: none, Esc is the app's job). */
@Composable
internal expect fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit)

/**
 * Called first inside a `Dialog`'s content: Android sets the dialog window's enter/exit animation and, with
 * [atBottom], bottom gravity; desktop leaves the platform dialog as it is (centred).
 */
@Composable
internal expect fun DialogWindowSetup(atBottom: Boolean)

/** The screen (Android: `Configuration.screenWidthDp/screenHeightDp`) or, on desktop, the window, in whole dp. */
@Composable
internal expect fun screenSizeDp(): IntSize

/** True on macOS, where the "primary" modifier is Cmd (Ctrl elsewhere). Android: false. */
internal expect val platformIsMac: Boolean

/** Left-right resize cursor for splitters (desktop: the AWT E-resize cursor; Android: the default pointer). */
internal expect val horizontalResizePointerIcon: androidx.compose.ui.input.pointer.PointerIcon

/** How [AppDialog] presents itself by default: Android's bottom/centre sheet window, desktop's centred card. */
internal expect val platformDialogStyle: DialogStyle
