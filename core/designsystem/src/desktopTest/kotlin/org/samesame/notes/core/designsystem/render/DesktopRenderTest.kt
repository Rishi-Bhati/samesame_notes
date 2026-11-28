package org.samesame.notes.core.designsystem.render

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import com.google.common.truth.Truth.assertThat
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.junit.Test
import org.samesame.notes.core.designsystem.component.AppMenuItem
import org.samesame.notes.core.designsystem.component.AppPillButton
import org.samesame.notes.core.designsystem.component.AppSwitch
import org.samesame.notes.core.designsystem.component.EmptyState
import org.samesame.notes.core.designsystem.component.SelectionCircle
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.icon.OneUiIcons
import org.samesame.notes.core.designsystem.icon.OuiIcon
import org.samesame.notes.core.designsystem.icon.OuiVectors
import org.samesame.notes.core.designsystem.theme.DesktopBundledFonts
import org.samesame.notes.core.designsystem.theme.SameSameDarkColors
import org.samesame.notes.core.designsystem.theme.SameSameLightColors
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.core.designsystem.theme.ChromeDensity
import org.samesame.notes.core.designsystem.theme.ChromeTokens
import org.samesame.notes.core.model.BundledFonts
import java.io.File
import java.nio.file.Files

/** Renders shared components headlessly (Skia, no window) to check the desktop side of the design system works. */
class DesktopRenderTest {
    private fun render(width: Int = 400, height: Int = 300, content: @Composable () -> Unit): Image =
        ImageComposeScene(width, height, Density(1f)) { content() }.use { scene ->
            scene.render(0)
            scene.render(16_000_000)
        }

    private fun Image.pixel(x: Int, y: Int): Int {
        val bitmap = Bitmap.makeFromImage(this)
        return bitmap.getColor(x, y)
    }

    @Test fun componentsRenderToPngInLightAndDark() {
        val dir = Files.createTempDirectory("designsystem-render").toFile()
        listOf(false, true).forEach { dark ->
            val image = render {
                SameSameTheme(darkTheme = dark) {
                    Column {
                        Text("Same same", color = SameSameTheme.colors.textPrimary)
                        AppSwitch(checked = true, onCheckedChange = {})
                        SelectionCircle(checked = true)
                        AppPillButton("Manage folders", onClick = {})
                        AppMenuItem("Sort by title", onClick = {}, checked = true)
                        EmptyState("No notes")
                    }
                }
            }
            val png = image.encodeToData(EncodedImageFormat.PNG)!!.bytes
            File(dir, "components-${if (dark) "dark" else "light"}.png").writeBytes(png)
            assertThat(png.size).isGreaterThan(1000)
        }
        dir.deleteRecursively()
    }

    @Test fun themeBackgroundAndIconsPaint() {
        listOf(SameSameLightColors, SameSameDarkColors).forEach { colors ->
            val image = render(64, 64) {
                SameSameTheme(darkTheme = colors.isDark) {
                    Box(Modifier.size(64.dp).background(SameSameTheme.colors.background)) {
                        Icon(AppIcons.Menu, null, tint = SameSameTheme.colors.icon, modifier = Modifier.size(64.dp))
                    }
                }
            }
            // Corner = background; the drawer glyph's middle bar crosses the centre row.
            assertThat(image.pixel(0, 0)).isEqualTo(colors.background.toArgb())
            val row = (8 until 56).map { image.pixel(it, 32) }
            assertThat(row.any { it != colors.background.toArgb() }).isTrue()
        }
    }

    @Test fun everyOneUiIconConvertsWithItsDrawableSize() {
        assertThat(OneUiIcons.all).isNotEmpty()
        OuiIcon.entries.forEach { icon ->
            val vector: ImageVector = OuiVectors[icon]
            assertThat(vector.name).isEqualTo(icon.resourceName)
            assertThat(vector.defaultWidth.value).isGreaterThan(0f)
            assertThat(vector.viewportWidth).isGreaterThan(0f)
            assertThat(vector.root.size).isGreaterThan(0)
        }
    }

    @Test fun bundledFontsShipInTheDesktopJar() {
        BundledFonts.ids.forEach { id ->
            val (regular, bold) = DesktopBundledFonts.files(id)!!
            assertThat(DesktopBundledFonts.bytes(regular)!!.size).isGreaterThan(10_000)
            assertThat(DesktopBundledFonts.bytes(bold)!!.size).isGreaterThan(10_000)
        }
    }

    @Test fun densityTokens() {
        assertThat(ChromeDensity.Touch.tokens).isEqualTo(ChromeTokens.Touch)
        assertThat(ChromeDensity.Comfortable.tokens).isEqualTo(ChromeTokens.Touch)
        assertThat(ChromeDensity.Compact.tokens.menuItemHeight.value).isEqualTo(32f)
        assertThat(ChromeTokens.Touch.toolbarTitle.value).isEqualTo(20f)
    }
}
