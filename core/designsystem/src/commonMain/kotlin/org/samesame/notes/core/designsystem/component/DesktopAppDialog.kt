package org.samesame.notes.core.designsystem.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import org.samesame.notes.core.designsystem.interaction.focusRing
import org.samesame.notes.core.designsystem.interaction.hoverHighlight
import org.samesame.notes.core.designsystem.motion.LocalDesktopMotion
import org.samesame.notes.core.designsystem.motion.MotionPopup
import org.samesame.notes.core.designsystem.theme.LocalChromeTokens
import org.samesame.notes.core.designsystem.theme.SameSameTheme

/** Which dialog button Enter presses. */
enum class DialogDefault { Confirm, Dismiss }

private object FullWindow : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize) = IntOffset.Zero
}

/**
 * The centred desktop variant of [AppDialog] (desktop-ux.md 5.8, 7): a card centred in the window over a scrim,
 * 150 ms fade + scale 0.97 (none with reduce motion), focus trapped inside, Esc = [onDismissRequest], Enter = the
 * default button: confirm, or dismiss when [destructive] (Android orders destructive dialogs with Cancel as the safe
 * default). Same buttons and order as Android: dismiss | confirm.
 */
@Composable
fun DesktopAppDialog(
    onDismissRequest: () -> Unit,
    dismissLabel: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    confirmEnabled: Boolean = true,
    onDismissClick: () -> Unit = onDismissRequest,
    destructive: Boolean = false,
    content: @Composable () -> Unit = {},
) {
    val colors = SameSameTheme.colors
    val motion = LocalDesktopMotion.current
    val dismiss = rememberUpdatedState(onDismissRequest)
    val confirm = rememberUpdatedState(onConfirm)
    val dismissClick = rememberUpdatedState(onDismissClick)
    val default = if (destructive) DialogDefault.Dismiss else DialogDefault.Confirm
    Popup(popupPositionProvider = FullWindow, onDismissRequest = onDismissRequest, properties = PopupProperties(focusable = true)) {
        val scrimAlpha = remember { Animatable(if (motion.dialogMs == 0) 1f else 0f) }
        LaunchedEffect(Unit) { scrimAlpha.animateTo(1f, tween(motion.dialogMs)) }
        Box(
            Modifier
                .fillMaxSize()
                .onPreviewKeyEvent { e ->
                    if (e.type == KeyEventType.KeyDown && e.key == Key.Escape) {
                        dismiss.value()
                        true
                    } else {
                        false
                    }
                }
                .onKeyEvent { e ->
                    if (e.type == KeyEventType.KeyDown && (e.key == Key.Enter || e.key == Key.NumPadEnter)) {
                        when (default) {
                            DialogDefault.Confirm -> if (confirmEnabled) confirm.value()
                            DialogDefault.Dismiss -> dismissClick.value()
                        }
                        true
                    } else {
                        false
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .alpha(scrimAlpha.value)
                    .background(colors.scrim)
                    .clickable(remember { MutableInteractionSource() }, indication = null, onClick = { dismiss.value() }),
            )
            MotionPopup(visible = true, motion = motion.dialog) {
                DesktopDialogCard(
                    dismissLabel, confirmLabel, { confirm.value() }, modifier, title, confirmEnabled,
                    { dismissClick.value() }, default, requestInitialFocus = true, content = content,
                )
            }
        }
    }
}

/**
 * The card of [DesktopAppDialog] without the popup and scrim (the gallery renders it inline). The [default] button
 * takes the initial focus when [requestInitialFocus].
 */
@Composable
fun DesktopDialogCard(
    dismissLabel: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    confirmEnabled: Boolean = true,
    onDismissClick: () -> Unit = {},
    default: DialogDefault = DialogDefault.Confirm,
    requestInitialFocus: Boolean = false,
    content: @Composable () -> Unit = {},
) {
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    val shape = RoundedCornerShape(if (tokens.dialogMaxWidth < 500.dp) 20.dp else 28.dp)
    val defaultFocus = remember { FocusRequester() }
    if (requestInitialFocus) LaunchedEffect(Unit) { runCatching { defaultFocus.requestFocus() } }
    Column(
        modifier
            .padding(24.dp)
            .widthIn(min = tokens.dialogMinWidth, max = tokens.dialogMaxWidth)
            .shadow(16.dp, shape)
            .background(colors.dialog, shape)
            .padding(start = 24.dp, end = 24.dp, top = 22.dp, bottom = 10.dp),
    ) {
        if (title != null) {
            Text(
                title,
                style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.dialogMessage, fontWeight = FontWeight.Bold)),
                color = colors.textPrimary,
                modifier = Modifier.padding(bottom = 16.dp),
            )
        }
        ProvideTextStyle(LocalTextStyle.current.merge(TextStyle(fontSize = tokens.dialogMessage, color = colors.textPrimary))) {
            content()
        }
        DialogButtonRow(Modifier.fillMaxWidth().padding(top = 12.dp)) {
            DesktopDialogButton(dismissLabel, onDismissClick, enabled = true, focus = defaultFocus.takeIf { default == DialogDefault.Dismiss })
            Box(Modifier.width(1.dp).height(16.dp).background(colors.divider))
            DesktopDialogButton(confirmLabel, onConfirm, enabled = confirmEnabled, focus = defaultFocus.takeIf { default == DialogDefault.Confirm })
        }
    }
}

@Composable
private fun DesktopDialogButton(label: String, onClick: () -> Unit, enabled: Boolean, focus: FocusRequester?) {
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current
    val source = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(8.dp)
    Box(
        Modifier
            .padding(horizontal = 4.dp, vertical = 6.dp)
            .then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
            .focusRing(source, cornerRadius = 8.dp)
            .hoverHighlight(source, shape, enabled = enabled)
            .clickable(source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.buttonText, fontWeight = FontWeight.Bold)),
            color = if (enabled) colors.textPrimary else colors.textSecondary,
            textAlign = TextAlign.Center,
        )
    }
}

