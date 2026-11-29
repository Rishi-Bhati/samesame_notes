package org.samesame.notes.platform.desktop

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.samesame.notes.platform.api.ChromeDensityChoice
import org.samesame.notes.platform.api.DesktopSettings
import org.samesame.notes.platform.api.OpenNotesIn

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
}
