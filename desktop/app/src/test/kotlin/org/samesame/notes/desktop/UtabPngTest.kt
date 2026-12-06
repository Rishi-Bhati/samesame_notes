package org.samesame.notes.desktop

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The UTAB comparison renders (`--utab-png`). With `UTAB_PNG_DIR` set every page is written there (for the side-by-side
 * pairs); otherwise only the notes list is rendered into a temp dir, to keep the tablet flow composing in CI.
 */
class UtabPngTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun rendersTheTabletScreens() {
        val target = System.getenv("UTAB_PNG_DIR")?.takeIf { it.isNotBlank() }?.let(::File)
        val pages = if (target != null) UtabPng.Page.entries else listOf(UtabPng.Page.NotesList)
        val files = UtabPng.render(target ?: tmp.root, pages)
        assertThat(files).hasSize(pages.size * 4)
        files.forEach { assertThat(it.length()).isGreaterThan(1000L) }
    }
}
