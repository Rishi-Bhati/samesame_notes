package org.samesame.notes.core.designsystem.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import org.jetbrains.skia.Typeface
import org.samesame.notes.core.model.FontSettings

actual typealias PlatformTypeface = Typeface

@Composable
actual fun rememberFontAppearance(settings: FontSettings): FontAppearance =
    remember(settings) { FontAppearance(settings = settings) }
