package org.samesame.notes.desktop.editor

import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.feature.composer.toolbar.EditorMode
import org.samesame.notes.feature.composer.toolbar.ToolbarState

/** UTAB: the tablet editor top bar carries the Android tablet actions, in order, at the measured slots. */
class TabletTopBarTest {
    private val view = ToolbarState(mode = EditorMode.Reading, viewMode = true)
    private val reading = ToolbarState(mode = EditorMode.Reading, viewMode = false)
    private val editing = ToolbarState(mode = EditorMode.Text)

    @Test fun tabletActionsMatchAndroid() {
        assertThat(topBarButtons(narrow = true, tb = view, tablet = true))
            .containsExactly(TopBarButton.Back, TopBarButton.Edit, TopBarButton.Search, TopBarButton.Overflow).inOrder()
        assertThat(topBarButtons(narrow = true, tb = reading, tablet = true))
            .containsExactly(TopBarButton.Back, TopBarButton.ReadingMode, TopBarButton.Overflow).inOrder()
        assertThat(topBarButtons(narrow = true, tb = editing, tablet = true))
            .containsExactly(TopBarButton.Back, TopBarButton.ReadingMode, TopBarButton.Insert, TopBarButton.Overflow).inOrder()
    }

    @Test fun desktopLayoutKeepsSearchEverywhere() {
        assertThat(topBarButtons(narrow = false, tb = editing)).contains(TopBarButton.Search)
        assertThat(topBarButtons(narrow = false, tb = reading)).contains(TopBarButton.Search)
    }

    @Test fun slotsRunEndToStart() {
        assertThat(tabletTopBarSlot(TopBarButton.Edit, view)).isGreaterThan(tabletTopBarSlot(TopBarButton.Search, view))
        assertThat(tabletTopBarSlot(TopBarButton.Insert, editing)).isGreaterThan(tabletTopBarSlot(TopBarButton.Overflow, editing))
        assertThat(tabletTopBarSlot(TopBarButton.Overflow, editing)).isEqualTo(32.8.dp)
    }
}
