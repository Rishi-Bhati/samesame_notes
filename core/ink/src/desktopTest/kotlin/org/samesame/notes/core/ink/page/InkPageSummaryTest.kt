package org.samesame.notes.core.ink.page

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class InkPageSummaryTest {
    @Test
    fun v1FixtureSummary() {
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
