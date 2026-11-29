package org.samesame.notes.desktop.focus

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged

/**
 * Makes this the [region]'s container for F6 cycling (desktop-ux.md 7): registers it with [regions] while composed,
 * reports when focus is inside it, and on F6 moves focus in, back to the element focused there last (focus
 * restorer) or else the first focusable child. Screens that plug into a region (U3 list, U4 editor) keep this
 * wrapper and put their own focusable content inside.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun Modifier.focusRegion(regions: FocusRegions, region: FocusRegion): Modifier {
    val requester = remember { FocusRequester() }
    DisposableEffect(regions, region) {
        val handle = regions.register(region) {
            runCatching { requester.requestFocus() }.isSuccess
        }
        onDispose { handle.close() }
    }
    return this
        .onFocusChanged { regions.onFocusChanged(region, it.hasFocus) }
        .focusRequester(requester)
        .focusRestorer()
        .focusGroup()
}

/** A [Box] that is the host of [region]. */
@Composable
fun FocusRegionHost(regions: FocusRegions, region: FocusRegion, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(modifier.focusRegion(regions, region), content = content)
}
