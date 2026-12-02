package org.samesame.notes.desktop.textinput.api

import org.junit.Test

class InMemoryTextClipboardTest {
    @Test fun passesTheContract() {
        TextClipboardContract.check({ InMemoryTextClipboard() }) { c, text -> (c as InMemoryTextClipboard).putForeign(text) }
    }
}
