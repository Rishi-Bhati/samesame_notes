package org.samesame.notes.desktop.ink

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.data.repository.EditorPreferences
import org.samesame.notes.desktop.editor.api.InkSource

class DesktopInkInputPolicyTest {
    @Test
    fun mouseAndPenAlwaysDraw() {
        assertThat(DesktopInkInputPolicy.allowsDrawing(InkSource.Mouse, EditorPreferences())).isTrue()
        assertThat(DesktopInkInputPolicy.allowsDrawing(InkSource.Pen, EditorPreferences())).isTrue()
    }

    @Test
    fun touchFollowsTheSharedFingerDrawingSetting() {
        assertThat(DesktopInkInputPolicy.allowsDrawing(InkSource.Touch, EditorPreferences(fingerDrawing = true)))
            .isTrue()
        assertThat(DesktopInkInputPolicy.allowsDrawing(InkSource.Touch, EditorPreferences(fingerDrawing = false)))
            .isFalse()
    }
}
