package org.samesame.notes.platform.desktop

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.samesame.notes.platform.api.ChromeDensityChoice
import org.samesame.notes.platform.api.DesktopSettings
import org.samesame.notes.platform.api.OpenNotesIn
import org.samesame.notes.platform.api.UiZoom

class DesktopSettingsStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun defaultsThenPersistedUpdates() {
        val file = tmp.root.resolve("cfg/desktop-settings.properties")
        val store = PropertiesDesktopSettingsStore(file)
        assertThat(store.current).isEqualTo(DesktopSettings())
        val seen = ArrayList<DesktopSettings>()
        val handle = store.observe { seen += it }
        store.update { it.copy(useSystemTitleBar = true, chromeDensity = ChromeDensityChoice.Comfortable, openNotesIn = OpenNotesIn.NewWindow) }
        store.update { it } // no change, no event
        handle.close()
        store.update { it.copy(reopenNotes = false) }
        assertThat(seen).hasSize(1)
        val again = PropertiesDesktopSettingsStore(file).current
        assertThat(again.useSystemTitleBar).isTrue()
        assertThat(again.chromeDensity).isEqualTo(ChromeDensityChoice.Comfortable)
        assertThat(again.openNotesIn).isEqualTo(OpenNotesIn.NewWindow)
        assertThat(again.reopenNotes).isFalse()
    }

    @Test
    fun brokenValuesFallBackToDefaults() {
        val file = tmp.root.resolve("s.properties")
        file.writeText("chromeDensity=Huge\nreopenNotes=maybe\nwebSearchEngine=\n")
        assertThat(PropertiesDesktopSettingsStore(file).current).isEqualTo(DesktopSettings())
    }

    @Test
    fun tabletDefaultsZoomSidebarAndSplitViewPersist() {
        assertThat(DesktopSettings().chromeDensity).isEqualTo(ChromeDensityChoice.Comfortable)
        assertThat(DesktopSettings().uiZoomPercent).isEqualTo(100)
        val file = tmp.root.resolve("z.properties")
        PropertiesDesktopSettingsStore(file).update { it.copy(uiZoomPercent = 125, sidebarPinned = true, splitView = true) }
        val again = PropertiesDesktopSettingsStore(file).current
        assertThat(again.uiZoomPercent).isEqualTo(125)
        assertThat(again.sidebarPinned).isTrue()
        assertThat(again.splitView).isTrue()
        file.writeText("uiZoomPercent=900\n")
        assertThat(PropertiesDesktopSettingsStore(file).current.uiZoomPercent).isEqualTo(UiZoom.MAX)
    }

    @Test
    fun uiZoomSteps() {
        assertThat(UiZoom.zoomIn(100)).isEqualTo(110)
        assertThat(UiZoom.zoomOut(100)).isEqualTo(90)
        assertThat(UiZoom.zoomIn(UiZoom.MAX)).isEqualTo(UiZoom.MAX)
        assertThat(UiZoom.zoomOut(UiZoom.MIN)).isEqualTo(UiZoom.MIN)
        assertThat(UiZoom.zoomIn(105)).isEqualTo(110)
    }
}
