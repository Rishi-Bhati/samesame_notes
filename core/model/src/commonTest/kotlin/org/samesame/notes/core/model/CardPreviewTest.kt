package org.samesame.notes.core.model

import kotlin.test.Test
import kotlin.test.assertEquals

class CardPreviewTest {
    @Test fun leadingBlankLinesAndObjectsAreDropped() {
        assertEquals("Paste Test\nsecond line", "\n\n \n￼\nPaste Test\n\n  second line  ".cardPreview())
    }

    @Test fun zeroWidthOnlyLinesVanish() {
        assertEquals("hello", "​\n﻿ \nhello".cardPreview())
    }

    @Test fun plainTextIsUnchanged() {
        assertEquals("one\ntwo", "one\ntwo".cardPreview())
        assertEquals("", "".cardPreview())
    }
}
