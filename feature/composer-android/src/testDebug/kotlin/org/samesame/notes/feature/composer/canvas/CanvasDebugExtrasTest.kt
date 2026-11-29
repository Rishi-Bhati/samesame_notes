package org.samesame.notes.feature.composer.canvas

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.model.PageTemplate

class CanvasDebugExtrasTest {
    @Test fun anUnknownTemplateIsBlank() {
        assertThat(debugTemplate("NotATemplate")).isEqualTo(PageTemplate.Blank)
        assertThat(debugTemplate(null)).isEqualTo(PageTemplate.Blank)
        val some = PageTemplate.entries.last()
        assertThat(debugTemplate(some.name)).isEqualTo(some)
    }

    @Test fun pageCountIsKeptSane() {
        assertThat(debugPageCount(-3)).isEqualTo(1)
        assertThat(debugPageCount(2)).isEqualTo(2)
        assertThat(debugPageCount(Int.MAX_VALUE)).isEqualTo(50)
    }
}
