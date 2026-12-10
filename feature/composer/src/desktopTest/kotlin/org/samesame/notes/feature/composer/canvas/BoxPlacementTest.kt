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
        assertThat(p.topLeft).isEqualTo(l.pageOrigin(1) + Offset(40f, 60f))
    }

    @Test fun aTurnedPageKeepsTheCentreOfTheBox() {
        val l = DocumentLayout(listOf(PageSpec("a", rotation = 90)), mode)
        val turn = l.turnOrNull(0)!!
        val p = BoxPlacement.of(l, 0, 100f, 200f, 300f, 80f)
        assertThat(p.scale).isEqualTo(turn.scale)
        val centre = l.pageToDoc(0, Offset(250f, 240f))
        assertThat(p.topLeft.x + 300f * p.scale / 2f).isWithin(1e-2f).of(centre.x)
        assertThat(p.topLeft.y + 80f * p.scale / 2f).isWithin(1e-2f).of(centre.y)
        // the box's own corner maps like any box-local point
        assertThat(p.toDoc(0f, 0f)).isEqualTo(p.topLeft)
    }

    @Test fun aHalfTurnPutsTheBoxOnTheOppositeSide() {
        val l = DocumentLayout(listOf(PageSpec("a", rotation = 180)), mode)
        val size = l.contentSize(0)
        val p = BoxPlacement.of(l, 0, 0f, 0f, 100f, 50f)
        assertThat(p.scale).isWithin(1e-4f).of(1f)
        assertThat(p.topLeft.x).isWithin(1e-2f).of(size.width - 100f)
        assertThat(p.topLeft.y).isWithin(1e-2f).of(size.height - 50f)
    }
}
