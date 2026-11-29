package org.samesame.notes.core.ink.page

import com.google.common.truth.Truth.assertThat
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.samesame.notes.core.ink.AndroidxInkSupport

class InkPageSummaryTest {
    @Test
    fun v1FixtureSummary() {
        assumeTrue("libink unavailable on this platform", AndroidxInkSupport().isAvailable)
        val bytes = javaClass.getResourceAsStream("/v1_page.ink")!!.use { it.readBytes() }
        val summary = InkPageSummary.of(bytes)
        assertThat(summary.formatVersion).isEqualTo(1)
        assertThat(summary.strokeCount).isEqualTo(3)
        assertThat(summary.objectCount).isEqualTo(0)
        assertThat(summary.penKeys).containsExactly(
            "samesame/Fountain/pressure", "samesame/Calligraphy/fixed", "samesame/Highlighter/pressure",
        ).inOrder()
    }
}
