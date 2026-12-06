package org.samesame.notes.desktop.window

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import org.samesame.notes.core.designsystem.interaction.InputModalityState
import org.samesame.notes.core.designsystem.interaction.LocalInputModality
import org.samesame.notes.core.designsystem.interaction.trackInputModality
import org.samesame.notes.core.designsystem.motion.ProvideDesktopMotion
import org.samesame.notes.core.designsystem.theme.ChromeDensity
import org.samesame.notes.core.designsystem.theme.LocalUserFontsDir
import org.samesame.notes.core.designsystem.theme.ProvideChromeDensity
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.designsystem.tooltip.LocalTooltipWarmth
import org.samesame.notes.core.designsystem.tooltip.TooltipWarmth
import org.samesame.notes.core.model.FontSettings
import java.io.File

/**
 * The per-window provider stack (U1 `GalleryChrome`, plus the user's font and custom fonts dir): theme, chrome
 * density, desktop motion with reduce-motion, input modality (focus rings after keyboard use only) and tooltip
 * warmth. Every window of the app renders inside one.
 */
@Composable
fun WindowChrome(
    dark: Boolean,
    density: ChromeDensity,
    reduceMotion: Boolean,
    font: FontSettings = FontSettings(),
    fontsDir: File? = null,
    modifier: Modifier = Modifier,
    /** UI zoom (1 = the tablet's dp sizes at the OS display scale): multiplies the window's density, text included. */
    zoom: Float = 1f,
    content: @Composable BoxScope.() -> Unit,
) {
    val modality = remember { InputModalityState() }
    val warmth = remember { TooltipWarmth() }
    val base = LocalDensity.current
    val zoomed = remember(base, zoom) { if (zoom == 1f) base else Density(base.density * zoom, base.fontScale) }
    CompositionLocalProvider(LocalDensity provides zoomed, LocalUserFontsDir provides fontsDir) {
        SameSameTheme(darkTheme = dark, font = font) {
            ProvideChromeDensity(density) {
                ProvideDesktopMotion(reduceMotion) {
                    CompositionLocalProvider(LocalInputModality provides modality, LocalTooltipWarmth provides warmth) {
                        Box(modifier.trackInputModality(modality), content = content)
                    }
                }
            }
        }
    }
}
