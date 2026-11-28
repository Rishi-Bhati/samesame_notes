package org.samesame.notes.core.designsystem.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Data
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.Typeface
import org.samesame.notes.core.model.BundledFonts
import org.samesame.notes.core.model.CustomFontFile
import org.samesame.notes.core.model.FontChoice
import org.samesame.notes.core.model.FontKind
import org.samesame.notes.core.model.FontSettings
import java.io.File

actual typealias PlatformTypeface = Typeface

/**
 * Where the user's own font files live on desktop (the same `fonts/` folder Android keeps in `filesDir`); the
 * desktop composition root provides `<data dir>/fonts`. Null: custom fonts show System default (customMissing).
 */
val LocalUserFontsDir = staticCompositionLocalOf<File?> { null }

/** The bundled faces: the same files as Android's `res/font`, copied into the desktop jar at build time. */
internal object DesktopBundledFonts {
    private const val DIR = "/org/samesame/notes/core/designsystem/font/"

    fun bytes(fileName: String): ByteArray? =
        DesktopBundledFonts::class.java.getResourceAsStream("$DIR$fileName.ttf")?.use { it.readBytes() }

    /** Regular and bold file names for a bundled id (Android: R.font.<id>_regular / _bold). */
    fun files(id: String?): Pair<String, String>? = when (id) {
        BundledFonts.ATKINSON -> "atkinson_hyperlegible_regular" to "atkinson_hyperlegible_bold"
        BundledFonts.PLEX_SERIF -> "ibm_plex_serif_regular" to "ibm_plex_serif_bold"
        else -> null
    }
}

private data class ResolvedFont(val family: FontFamily? = null, val typeface: Typeface? = null, val customMissing: Boolean = false)

private data class FontRevision(val choice: FontChoice, val path: String?, val modified: Long, val size: Long)

/** Same rules as Android's resolver: IO only, cached per choice and file revision. */
private object DesktopFontResolver {
    private val mutex = Mutex()
    private val cache = mutableMapOf<FontRevision, ResolvedFont>()

    suspend fun resolve(fontsDir: File?, settings: FontSettings): ResolvedFont = withContext(Dispatchers.IO) {
        mutex.withLock {
            val choice = settings.choice
            val file = if (choice.kind == FontKind.Custom && fontsDir != null) {
                File(fontsDir, CustomFontFile.storageName(settings.customFontFileName))
            } else null
            val key = FontRevision(choice, file?.absolutePath, file?.lastModified() ?: 0L, file?.length() ?: 0L)
            cache.getOrPut(key) { load(choice, file, key) }
        }
    }

    private fun load(choice: FontChoice, file: File?, key: FontRevision): ResolvedFont = when (choice.kind) {
        FontKind.System -> ResolvedFont()
        FontKind.Bundled -> {
            val names = DesktopBundledFonts.files(choice.bundledId)
            val regular = names?.first?.let(DesktopBundledFonts::bytes)
            val bold = names?.second?.let(DesktopBundledFonts::bytes)
            if (names == null || regular == null) ResolvedFont() else {
                val fonts = buildList {
                    add(Font(names.first, regular, FontWeight.Normal))
                    if (bold != null) add(Font(names.second, bold, FontWeight.Bold))
                }
                ResolvedFont(FontFamily(fonts), typeface(regular))
            }
        }
        FontKind.Custom -> {
            val bytes = runCatching { file?.takeIf { it.isFile }?.readBytes() }.getOrNull()
            val face = bytes?.let(::typeface)
            if (bytes == null || face == null) ResolvedFont(customMissing = true)
            else ResolvedFont(FontFamily(Font("custom:${key.path}:${key.modified}:${key.size}", bytes)), face)
        }
    }

    private fun typeface(bytes: ByteArray): Typeface? = runCatching { FontMgr.default.makeFromData(Data.makeFromBytes(bytes)) }.getOrNull()
}

@Composable
actual fun rememberFontAppearance(settings: FontSettings): FontAppearance {
    val fontsDir = LocalUserFontsDir.current
    val resolved by produceState(ResolvedFont(), fontsDir, settings.choice, settings.customFontFileName) {
        value = DesktopFontResolver.resolve(fontsDir, settings)
    }
    return remember(settings, resolved) { FontAppearance(settings, resolved.family, resolved.typeface, resolved.customMissing) }
}
