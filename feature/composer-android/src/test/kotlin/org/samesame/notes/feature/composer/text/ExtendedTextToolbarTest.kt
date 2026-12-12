package org.samesame.notes.feature.composer.text

import android.content.Context
import android.view.ActionMode
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.widget.PopupMenu
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.TextToolbarStatus
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * QA-8 "Paste needs tap + long-press": a menu whose rows change while it is up (Paste after a copy) must show the new
 * rows. The platform floating toolbar does not re-lay out rows on invalidate(), so the toolbar starts the menu again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExtendedTextToolbarTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    private class FakeMode(private val callback: ActionMode.Callback, val menu: Menu) : ActionMode() {
        var finished = false
        override fun setTitle(title: CharSequence?) = Unit
        override fun setTitle(resId: Int) = Unit
        override fun setSubtitle(subtitle: CharSequence?) = Unit
        override fun setSubtitle(resId: Int) = Unit
        override fun setCustomView(view: View?) = Unit
        override fun invalidate() { callback.onPrepareActionMode(this, menu) }
        override fun finish() { finished = true; callback.onDestroyActionMode(this) }
        override fun getMenu(): Menu = menu
        override fun getTitle(): CharSequence? = null
        override fun getSubtitle(): CharSequence? = null
        override fun getCustomView(): View? = null
        override fun getMenuInflater(): MenuInflater = MenuInflater(null)
    }

    private inner class HostView : View(context) {
        val started = ArrayList<FakeMode>()
        override fun startActionMode(callback: ActionMode.Callback, type: Int): ActionMode {
            val mode = FakeMode(callback, PopupMenu(context, this).menu)
            callback.onCreateActionMode(mode, mode.menu)
            started += mode
            return mode
        }
    }

    private fun titles(menu: Menu): List<String> = (0 until menu.size()).map { menu.getItem(it).title.toString() }

    @Test
    fun rowsThatChangeWhileShownRestartTheMenuWithTheNewRows() {
        val view = HostView()
        val toolbar = ExtendedTextToolbar(view)
        val rect = Rect(10f, 10f, 20f, 40f)
        toolbar.showMenu(rect, onCopyRequested = null, onPasteRequested = null, onCutRequested = null, onSelectAllRequested = {})
        assertThat(view.started).hasSize(1)
        assertThat(titles(view.started[0].menu)).containsExactly(context.getString(android.R.string.selectAll))

        // Same spot, the clipboard now has text: Paste must show.
        toolbar.showMenu(rect, onCopyRequested = null, onPasteRequested = {}, onCutRequested = null, onSelectAllRequested = {})
        assertThat(view.started).hasSize(2)
        assertThat(view.started[0].finished).isTrue()
        assertThat(titles(view.started[1].menu))
            .containsExactly(context.getString(android.R.string.paste), context.getString(android.R.string.selectAll)).inOrder()
        assertThat(toolbar.status).isEqualTo(TextToolbarStatus.Shown)

        // Unchanged rows only move the menu.
        toolbar.showMenu(rect.translate(5f, 5f), onCopyRequested = null, onPasteRequested = {}, onCutRequested = null, onSelectAllRequested = {})
        assertThat(view.started).hasSize(2)
        assertThat(view.started[1].finished).isFalse()

        toolbar.hide()
        assertThat(view.started[1].finished).isTrue()
        assertThat(toolbar.status).isEqualTo(TextToolbarStatus.Hidden)
    }

    @Test
    fun pasteRowRunsTheCurrentHandler() {
        val view = HostView()
        val toolbar = ExtendedTextToolbar(view)
        var pasted = 0
        toolbar.showMenu(Rect.Zero, onCopyRequested = null, onPasteRequested = null, onCutRequested = null, onSelectAllRequested = {})
        toolbar.showMenu(Rect.Zero, onCopyRequested = null, onPasteRequested = { pasted++ }, onCutRequested = null, onSelectAllRequested = {})
        val mode = view.started.last()
        val item: MenuItem = mode.menu.findItem(android.R.id.paste)
        // The callback is the toolbar's own; clicking the row through it runs Paste and closes the menu.
        val callbackField = ExtendedTextToolbar::class.java.getDeclaredField("callback").apply { isAccessible = true }
        (callbackField.get(toolbar) as ActionMode.Callback).onActionItemClicked(mode, item)
        assertThat(pasted).isEqualTo(1)
        assertThat(mode.finished).isTrue()
    }
}
