package org.samesame.notes.feature.notes

import org.junit.Assert.assertEquals
import org.junit.Test
import org.samesame.notes.core.model.ViewMode

class GridColumnsTest {
    @Test fun phonePortraitKeepsThreeAndTwoColumns() {
        assertEquals(3, notesGridColumns(ViewMode.GridSmall, 411, 411, landscape = false))
        assertEquals(3, notesGridColumns(ViewMode.GridMedium, 411, 411, landscape = false))
        assertEquals(2, notesGridColumns(ViewMode.GridLarge, 411, 411, landscape = false))
        assertEquals(1, notesGridColumns(ViewMode.List, 411, 411, landscape = false))
        assertEquals(1, notesGridColumns(ViewMode.SimpleList, 411, 411, landscape = false))
    }

    @Test fun phoneLandscapeAddsColumns() {
        assertEquals(7, notesGridColumns(ViewMode.GridMedium, 891, 411, landscape = true))
        assertEquals(5, notesGridColumns(ViewMode.GridLarge, 891, 411, landscape = true))
        assertEquals(2, notesGridColumns(ViewMode.List, 891, 411, landscape = true))
        assertEquals(1, notesGridColumns(ViewMode.SimpleList, 891, 411, landscape = true))
    }

    @Test fun tabletsUseTheirOwnSteps() {
        assertEquals(4, notesGridColumns(ViewMode.GridSmall, 800, 600, landscape = false))
        assertEquals(3, notesGridColumns(ViewMode.GridLarge, 800, 600, landscape = false))
        assertEquals(1, notesGridColumns(ViewMode.List, 800, 600, landscape = false))
        assertEquals(7, notesGridColumns(ViewMode.GridSmall, 1280, 800, landscape = true))
        assertEquals(6, notesGridColumns(ViewMode.GridLarge, 1280, 800, landscape = true))
    }

    @Test fun folderRowKeepsFourCardsOnAPhoneInPortrait() {
        // H3: the reference folder span is 4 for windows up to 450 dp wide, so 4 cards fit the 374.4 dp row.
        assertEquals(4, folderColumns(411, 411))
        assertEquals(4, folderColumns(450, 450))
        assertEquals(4, folderColumns(320, 320))
    }

    @Test fun folderRowAddsCardsOnWiderWindows() {
        assertEquals(7, folderColumns(891, 411)) // phone landscape (not a tablet-sized smallest width)
        assertEquals(5, folderColumns(800, 600)) // tablet in a mid-size window
        assertEquals(7, folderColumns(925, 800))
        assertEquals(8, folderColumns(926, 800))
        assertEquals(8, folderColumns(1280, 800))
    }

    @Test fun paneColumnsFollowThePaneWidthAndNeverShrinkWhileWidening() {
        assertEquals(3, notesPaneColumns(ViewMode.GridSmall, 300))
        assertEquals(2, notesPaneColumns(ViewMode.GridLarge, 380))
        assertEquals(4, notesPaneColumns(ViewMode.GridMedium, 500))
        assertEquals(3, notesPaneColumns(ViewMode.GridLarge, 640))
        assertEquals(1, notesPaneColumns(ViewMode.List, 640))
        assertEquals(1, notesPaneColumns(ViewMode.SimpleList, 900))
        assertEquals(7, notesPaneColumns(ViewMode.GridSmall, 900)) // Narrow: the list fills the window
        for (mode in ViewMode.entries) {
            val counts = (300..1200 step 10).map { notesPaneColumns(mode, it) }
            assertEquals("monotonic for $mode", counts, counts.sorted())
        }
        assertEquals(4, folderPaneColumns(380))
        assertEquals(5, folderPaneColumns(640))
    }
}
