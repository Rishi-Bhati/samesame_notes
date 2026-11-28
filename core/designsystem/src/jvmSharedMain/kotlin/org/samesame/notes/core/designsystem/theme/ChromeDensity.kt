package org.samesame.notes.core.designsystem.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Chrome density (desktop-ux.md 6.2): sizes of app chrome only (bars, lists, menus, dialogs). Note content, page
 * geometry, ink and text inside notes never change with density.
 * - [Touch]: today's Android values; Android always uses it (the default of [LocalChromeDensity]).
 * - [Compact]: the desktop default.
 * - [Comfortable]: desktop option for touch screens, equal to Touch.
 *
 * Values only for now; the desktop UI jobs (U1+) read [ChromeTokens] through [LocalChromeTokens]. Android screens
 * keep their own literal sizes, which equal [ChromeTokens.Touch].
 */
enum class ChromeDensity {
    Touch, Compact, Comfortable;

    val tokens: ChromeTokens
        get() = when (this) {
            Touch, Comfortable -> ChromeTokens.Touch
            Compact -> ChromeTokens.Compact
        }
}

/** The chrome sizes for one density. Font sizes are `sp` (they follow the font scale like the Android values). */
@Immutable
data class ChromeTokens(
    val toolbarTitle: TextUnit,
    val largeTitle: TextUnit,
    val listTitle: TextUnit,
    val listBody: TextUnit,
    val cardTitle: TextUnit,
    val cardDate: TextUnit,
    val cardBody: TextUnit,
    val drawerRowText: TextUnit,
    val drawerRowHeight: Dp,
    val menuItemText: TextUnit,
    val menuItemHeight: Dp,
    /** Menu width bounds; null = Android's own (content width). */
    val menuMinWidth: Dp?,
    val menuMaxWidth: Dp?,
    val buttonText: TextUnit,
    val dialogMessage: TextUnit,
    val caption: TextUnit,
    /** Icon glyph size in bars and its touch/click target. */
    val barIcon: Dp,
    val barIconTarget: Dp,
    /** Multiplier for the mode toolbar height and panel widths (Android values x this). */
    val toolbarScale: Float,
    val panelScale: Float,
    /** Mode toolbar icon size; null = Android's own. */
    val modeToolbarIcon: Dp?,
    /** List side margin; null = Android's own value for that screen. */
    val listSideMargin: Dp?,
) {
    companion object {
        /** Android today (SameSameText and the component literals). */
        val Touch = ChromeTokens(
            toolbarTitle = 20.sp, largeTitle = 34.sp, listTitle = 16.sp, listBody = 14.sp,
            cardTitle = 15.sp, cardDate = 13.sp, cardBody = 13.sp,
            drawerRowText = 18.sp, drawerRowHeight = 52.dp,
            menuItemText = 17.sp, menuItemHeight = 48.dp, menuMinWidth = null, menuMaxWidth = null,
            buttonText = 16.sp, dialogMessage = 16.sp, caption = 12.sp,
            barIcon = 24.dp, barIconTarget = 48.dp,
            toolbarScale = 1f, panelScale = 1f, modeToolbarIcon = null, listSideMargin = null,
        )

        /** Desktop default (desktop-ux.md 6.2 table). */
        val Compact = ChromeTokens(
            toolbarTitle = 17.sp, largeTitle = 30.sp, listTitle = 14.sp, listBody = 13.sp,
            cardTitle = 13.sp, cardDate = 12.sp, cardBody = 12.sp,
            drawerRowText = 14.sp, drawerRowHeight = 34.dp,
            menuItemText = 14.sp, menuItemHeight = 32.dp, menuMinWidth = 200.dp, menuMaxWidth = 320.dp,
            buttonText = 14.sp, dialogMessage = 14.sp, caption = 11.sp,
            barIcon = 20.dp, barIconTarget = 32.dp,
            toolbarScale = 0.85f, panelScale = 0.85f, modeToolbarIcon = 22.dp, listSideMargin = 16.dp,
        )
    }
}

/** The density in effect; Android never changes it (Touch). */
val LocalChromeDensity = staticCompositionLocalOf { ChromeDensity.Touch }

/** The tokens for [LocalChromeDensity]; provide both together (`ChromeDensity.tokens`). */
val LocalChromeTokens = staticCompositionLocalOf { ChromeTokens.Touch }
