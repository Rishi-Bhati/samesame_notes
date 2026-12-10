package org.samesame.notes.feature.composer.canvas

import androidx.compose.ui.geometry.Offset
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.model.PageMode
import org.samesame.notes.core.model.document.PageLayout
import org.samesame.notes.core.model.document.PageSpec

class BoxPlacementTest {
    private val mode = PageLayout(PageMode.Pages)

    @Test fun anUprightPageKeepsTheBoxAtItsPlace() {
        val l = DocumentLayout(listOf(PageSpec("a"), PageSpec("b")), mode)
        val p = BoxPlacement.of(l, 1, 40f, 60f, 200f, 100f)
        assertThat(p.scale).isEqualTo(1f)
        assertThat(p.rotationDeg).isEqualTo(0)
        assertThat(p.topLeft).isEqualTo(l.pageOrigin(1) + Offset(40f, 60f))
        assertThat(p.toLocal(p.toDoc(75f, 30f))).isEqualTo(Offset(75f, 30f))
    }

    @Test fun aTurnedPageMatchesPageToDocAndRoundTripsForAllQuarterTurns() {
        val left = 100f
        val top = 200f
        val width = 300f
        val height = 80f
        val samples = listOf(Offset(0f, 0f), Offset(width, 0f), Offset(width / 2f, height / 2f), Offset(width, height))
        for (deg in listOf(0, 90, 180, 270)) {
            val l = DocumentLayout(listOf(PageSpec("a", rotation = deg)), mode)
            val p = BoxPlacement.of(l, 0, left, top, width, height)
            assertThat(p.rotationDeg).isEqualTo(deg)
            assertThat(p.scale).isWithin(1e-4f).of(l.turnOrNull(0)?.scale ?: 1f)
            for (local in samples) {
                val doc = p.toDoc(local.x, local.y)
                val expected = l.pageToDoc(0, Offset(left + local.x, top + local.y))
                assertThat(doc.x).isWithin(1e-2f).of(expected.x)
                assertThat(doc.y).isWithin(1e-2f).of(expected.y)
                val back = p.toLocal(doc)
                assertThat(back.x).isWithin(1e-2f).of(local.x)
                assertThat(back.y).isWithin(1e-2f).of(local.y)
            }
        }
    }

    @Test fun aHalfTurnMapsTheBoxCornersToTheOppositeSide() {
        val l = DocumentLayout(listOf(PageSpec("a", rotation = 180)), mode)
        val size = l.contentSize(0)
        val p = BoxPlacement.of(l, 0, 0f, 0f, 100f, 50f)
        assertThat(p.scale).isWithin(1e-4f).of(1f)
        assertThat(p.rotationDeg).isEqualTo(180)
        // Box-local (0, 0) lands at the bottom-right of the page; (100, 50) lands at (width - 100, height - 50).
        assertThat(p.toDoc(0f, 0f).x).isWithin(1e-2f).of(size.width)
        assertThat(p.toDoc(0f, 0f).y).isWithin(1e-2f).of(size.height)
        assertThat(p.toDoc(100f, 50f).x).isWithin(1e-2f).of(size.width - 100f)
        assertThat(p.toDoc(100f, 50f).y).isWithin(1e-2f).of(size.height - 50f)
    }
}
