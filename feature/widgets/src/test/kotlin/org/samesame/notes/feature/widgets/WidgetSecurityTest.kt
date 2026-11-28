package org.samesame.notes.feature.widgets

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class WidgetSecurityTest {
    private fun manifestElements(tag: String): List<Element> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val nodes = doc.getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    @Test fun `no widget receiver is exported so a forged APPWIDGET_DELETED cannot reach it`() {
        val receivers = manifestElements("receiver")
        assertThat(receivers.map { it.getAttribute("android:name") }).containsAtLeast(
            ".NoteCreatorWidgetReceiver", ".SingleNoteWidgetReceiver", ".NoteListWidgetReceiver",
            ".NoteGridWidgetReceiver", ".QuickCaptureWidgetReceiver",
        )
        receivers.forEach { assertThat(it.getAttribute("android:exported")).isEqualTo("false") }
    }

    @Test fun `a configure screen only accepts a widget of its own receivers`() {
        val own = setOf(SingleNoteWidgetReceiver::class.java.name)
        assertThat(isOwnProvider("org.samesame.notes", SingleNoteWidgetReceiver::class.java.name, "org.samesame.notes", own)).isTrue()
        // Another of this app's widgets, another app's widget, an unknown widget id (no provider).
        assertThat(isOwnProvider("org.samesame.notes", NoteListWidgetReceiver::class.java.name, "org.samesame.notes", own)).isFalse()
        assertThat(isOwnProvider("com.other", SingleNoteWidgetReceiver::class.java.name, "org.samesame.notes", own)).isFalse()
        assertThat(isOwnProvider(null, null, "org.samesame.notes", own)).isFalse()
    }
}
