package org.samesame.notes.core.designsystem.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import org.samesame.notes.core.model.FontSection
import org.samesame.notes.core.model.FontSettings

/** The platform's font object for code that paints outside Compose text: Android `Typeface`, desktop Skia `Typeface`. */
expect class PlatformTypeface

/**
 * The font settings as the UI uses them: scales per section, the Compose font family and the platform typeface (the
 * editor paints with a `Typeface`). [family] is null for System default, which keeps today's look.
 */
@Immutable
class FontAppearance(
    val settings: FontSettings = FontSettings(),
    val family: FontFamily? = null,
    val typeface: PlatformTypeface? = null,
    /** The custom font was chosen but its file is missing or broken, so System default is shown. */
    val customMissing: Boolean = false,
) {
    fun scaleFor(section: FontSection): Float = settings.scaleFor(section)
}

internal val LocalFontAppearance = staticCompositionLocalOf { FontAppearance() }

/** The device's own font scale, before the app's multipliers. */
internal val LocalSystemDensity = staticCompositionLocalOf<Density?> { null }

/** The app/section multiplier applied after the system's font conversion. */
val LocalExtraFontScale = compositionLocalOf { 1f }

/** The font the user chose, for code that paints with the platform (the editor); null = System default. */
val LocalAppTypeface = staticCompositionLocalOf<PlatformTypeface?> { null }

/** The settings behind the current theme (the editor reads the default size for new text from here). */
val LocalFontSettings = staticCompositionLocalOf { FontSettings() }

/** Text inside [content] uses [section]'s size: system scale x app-wide x the section's own. */
@Composable
fun FontSectionScope(section: FontSection, content: @Composable () -> Unit) {
    val appearance = LocalFontAppearance.current
    val system = LocalSystemDensity.current
    if (system == null) {
        content()
        return
    }
    val extra = appearance.scaleFor(section)
    val density = remember(system, extra) { AppFontDensity(system, extra) }
    CompositionLocalProvider(LocalDensity provides density, LocalExtraFontScale provides extra, content = content)
}

/** Wraps [content] so text follows the app-wide scale (no section of its own yet). */
@Composable
internal fun ProvideFontScale(appearance: FontAppearance, content: @Composable () -> Unit) {
    val current = LocalDensity.current
    val system = LocalSystemDensity.current ?: current
    val extra = appearance.settings.scaleForApp()
    val density = remember(system, extra) { AppFontDensity(system, extra) }
    CompositionLocalProvider(
        LocalFontAppearance provides appearance,
        LocalFontSettings provides appearance.settings,
        LocalAppTypeface provides appearance.typeface,
        LocalSystemDensity provides system,
        LocalDensity provides density,
        LocalExtraFontScale provides extra,
        content = content,
    )
}

private fun FontSettings.scaleForApp(): Float = org.samesame.notes.core.model.FontScaling.clamp(appPercent) / 100f

/**
 * Publishes a preloaded face for [settings] (bundled, custom or System default); app/section size changes reuse it
 * without touching storage. Android reads custom fonts from `filesDir/fonts`; desktop from `LocalUserFontsDir`.
 */
@Composable
expect fun rememberFontAppearance(settings: FontSettings): FontAppearance

/** The multiplier applied after system conversion at this point of the tree (for fixed-size helpers). */
@Composable
@ReadOnlyComposable
internal fun extraFontScale(): Float = LocalExtraFontScale.current
