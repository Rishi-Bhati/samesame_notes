package org.samesame.notes.core.designsystem.about

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The About screens show [LicenceCatalog] verbatim, so this guards the list itself: no empty entries, no duplicates,
 * and every component that has been asked for by name in a licence review is actually present.
 */
class LicenceCatalogTest {
    @Test
    fun everyEntryHasANameAndALicence() {
        assertThat(LicenceCatalog.entries).isNotEmpty()
        LicenceCatalog.entries.forEach { entry ->
            assertThat(entry.name.trim()).isNotEmpty()
            assertThat(entry.licence.trim()).isNotEmpty()
        }
    }

    @Test
    fun namesAreUnique() {
        val names = LicenceCatalog.entries.map { it.name.lowercase() }
        assertThat(names).containsNoDuplicates()
    }

    /** The audit list (launch-readiness 0.5.0, M10): each of these must appear in the shipped licence list. */
    @Test
    fun everyPreviouslyMissingComponentIsListed() {
        val required = listOf(
            "PDFBox",
            "CameraX",
            "Bouncy Castle",
            "ZXing",
            "Credential Manager",
            "oneui-icons",
            "Loro",
            "Atkinson Hyperlegible",
            "IBM Plex Serif",
            "BIP-39",
            "pdf.js",
            "Skiko",
            "Compose Multiplatform",
            "commonmark",
            "Ktor",
            "Coil",
            "Hilt",
            "AndroidX Ink",
            "Media3",
        )
        val listed = LicenceCatalog.entries.joinToString("\n") { it.name }.lowercase()
        required.forEach { component ->
            assertThat(listed).contains(component.lowercase())
        }
    }

    @Test
    fun iconArtworkCaveatStaysVisible() {
        val icons = LicenceCatalog.entries.single { it.name.contains("oneui-icons") }
        assertThat(icons.licence).isEqualTo("MIT")
        assertThat(icons.detail).contains("Samsung")
    }
}
