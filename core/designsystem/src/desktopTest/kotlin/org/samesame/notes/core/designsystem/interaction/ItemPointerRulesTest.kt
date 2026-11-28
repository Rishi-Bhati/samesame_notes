package org.samesame.notes.core.designsystem.interaction

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerType
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.designsystem.interaction.ItemPointerAction.Click
import org.samesame.notes.core.designsystem.interaction.ItemPointerAction.ContextMenu
import org.samesame.notes.core.designsystem.interaction.ItemPointerAction.RangeSelect
import org.samesame.notes.core.designsystem.interaction.ItemPointerAction.ToggleSelect

class ItemPointerRulesTest {
    private fun pc(secondary: Boolean = false, ctrl: Boolean = false, meta: Boolean = false, shift: Boolean = false) =
        ItemPointerRules.classify(secondary, ctrl, meta, shift, isMac = false)

    private fun mac(secondary: Boolean = false, ctrl: Boolean = false, meta: Boolean = false, shift: Boolean = false) =
        ItemPointerRules.classify(secondary, ctrl, meta, shift, isMac = true)

    @Test fun windowsAndLinux() {
        assertThat(pc()).isEqualTo(Click)
        assertThat(pc(ctrl = true)).isEqualTo(ToggleSelect)
        assertThat(pc(meta = true)).isEqualTo(Click)
        assertThat(pc(shift = true)).isEqualTo(RangeSelect)
        assertThat(pc(secondary = true)).isEqualTo(ContextMenu)
        assertThat(pc(secondary = true, ctrl = true)).isEqualTo(ContextMenu)
    }

    @Test fun macOs() {
        assertThat(mac(meta = true)).isEqualTo(ToggleSelect)
        assertThat(mac(ctrl = true)).isEqualTo(ContextMenu) // Ctrl+click = right-click on macOS
        assertThat(mac(shift = true)).isEqualTo(RangeSelect)
        assertThat(mac(secondary = true)).isEqualTo(ContextMenu)
    }

    @Test fun doubleClickNeedsTimeAndPlace() {
        val p = Offset(10f, 10f)
        assertThat(ItemPointerRules.isDoubleClick(null, null, 100, p, 300, 8f)).isFalse()
        assertThat(ItemPointerRules.isDoubleClick(0, p, 250, p, 300, 8f)).isTrue()
        assertThat(ItemPointerRules.isDoubleClick(0, p, 301, p, 300, 8f)).isFalse()
        assertThat(ItemPointerRules.isDoubleClick(0, p, 100, Offset(30f, 10f), 300, 8f)).isFalse()
    }

    @Test fun longPressOnlyForTouchAndPen() {
        assertThat(ItemPointerRules.longPressApplies(PointerType.Touch)).isTrue()
        assertThat(ItemPointerRules.longPressApplies(PointerType.Stylus)).isTrue()
        assertThat(ItemPointerRules.longPressApplies(PointerType.Mouse)).isFalse()
    }
}
