package org.samesame.notes.desktop.gallery

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files

class GalleryPngTest {
    @Test fun writesEveryPageInLightAndDark() {
        val dir = Files.createTempDirectory("gallery-png").toFile()
        val out = ByteArrayOutputStream()
        val code = GalleryPng.run(listOf(dir.path), PrintStream(out), PrintStream(ByteArrayOutputStream()))
        assertThat(code).isEqualTo(0)
        val files = dir.listFiles()!!.map { it.name }.sorted()
        assertThat(files).hasSize(GalleryPage.entries.size * 2 * GalleryPng.SCALES.size)
        GalleryPage.entries.forEach { page ->
            listOf("light", "dark", "light@150", "dark@150").forEach { theme ->
                val png = dir.resolve("${page.name.lowercase()}-$theme.png")
                val header = png.readBytes().copyOfRange(0, 8)
                assertThat(header).isEqualTo(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
                assertThat(png.length()).isGreaterThan(5_000L)
            }
        }
        dir.deleteRecursively()
    }

    @Test fun missingDirArgumentIsAUsageError() {
        assertThat(GalleryPng.run(emptyList(), PrintStream(ByteArrayOutputStream()), PrintStream(ByteArrayOutputStream()))).isEqualTo(2)
    }

    @Test fun tracedIconsAreAllListed() {
        assertThat(tracedIcons().size).isAtLeast(50)
    }
}
