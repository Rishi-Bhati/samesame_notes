package org.samesame.notes.feature.composer.text

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import org.samesame.notes.core.richtext.LinkDetector
import org.samesame.notes.core.richtext.TextLink

class LinkOpenPolicyTest {
    private fun stored(uri: String) = TextLink(0, 1, LinkDetector.kindOfUri(uri), uri, explicit = true)

    @Test fun storedWebLinksOpen() {
        assertThat(canOpenLink(stored("https://example.com"))).isTrue()
        assertThat(canOpenLink(stored("HTTP://example.com"))).isTrue()
        assertThat(canOpenLink(stored("mailto:a@b.c"))).isTrue()
        assertThat(canOpenLink(stored("tel:+123"))).isTrue()
    }

    @Test fun storedLinksWithOtherSchemesDoNotOpen() {
        for (uri in listOf("intent://x#Intent;scheme=a;end", "javascript:alert(1)", "file:///sdcard/a", "content://x/y",
            "market://details?id=a", "someapp://do", "geo:0,0?q=x", " jav\tascript:x", "relative/path")) {
            assertWithMessage(uri).that(canOpenLink(stored(uri))).isFalse()
        }
    }

    @Test fun detectedLinksKeepTheirHandlers() {
        val found = LinkDetector.find("call +1 555 123 4567 or www.example.com or a@b.co")
        assertThat(found).isNotEmpty()
        for (l in found) assertWithMessage(l.toString()).that(canOpenLink(l)).isTrue()
        assertThat(canOpenLink(TextLink(0, 1, TextLink.Kind.Address, "geo:0,0?q=Main+St"))).isTrue()
        assertThat(canOpenLink(TextLink(0, 1, TextLink.Kind.Date, "2026-11-25"))).isTrue()
    }
}
