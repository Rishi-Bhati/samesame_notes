package org.samesame.notes.core.designsystem.icon

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * The One UI library icons (`io.github.oneuiproject:icons`) on every platform. Android loads the library's vector
 * drawable through `R.drawable` (as before the KMP split); desktop uses the same XML converted to `ImageVector` at
 * build time. To use another library icon, add its drawable name to `core/designsystem/oui-icons.txt`.
 * Screens use the named members of [AppIcons]; this is the raw catalog (gallery, tests).
 */
object OneUiIcons {
    val all: List<OuiIcon> get() = OuiIcon.entries

    @Composable
    operator fun get(icon: OuiIcon): ImageVector = ouiIcon(icon)
}

/** Platform loader; the actuals are generated (OuiIconsCodegenTask). */
@Composable
internal expect fun ouiIcon(icon: OuiIcon): ImageVector
