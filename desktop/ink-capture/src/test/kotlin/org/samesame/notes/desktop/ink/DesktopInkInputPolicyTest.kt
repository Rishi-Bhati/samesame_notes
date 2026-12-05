package org.samesame.notes.desktop.ink

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.data.repository.EditorPreferences

class DesktopInkInputPolicyTest {
    @Test
    fun mouseAndPenAlwaysDraw() {
        assertThat(DesktopInkInputPolicy.allowsDrawing(InkPointerSource.Mouse, EditorPreferences())).isTrue()
        assertThat(DesktopInkInputPolicy.allowsDrawing(InkPointerSource.Stylus, EditorPreferences())).isTrue()
    }

    @Test
    fun touchFollowsTheSharedFingerDrawingSetting() {
        assertThat(DesktopInkInputPolicy.allowsDrawing(InkPointerSource.Touch, EditorPreferences(fingerDrawing = true)))
            .isTrue()
        assertThat(DesktopInkInputPolicy.allowsDrawing(InkPointerSource.Touch, EditorPreferences(fingerDrawing = false)))
            .isFalse()
    }
}
