package org.samesame.notes.core.richtext

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.richtext.markdown.LiveMarkdownDocument

/** Inputs that made link detection and the live Markdown scan superlinear; generous time bounds, no exact timing. */
class LinkDetectorHostileInputTest {
    private fun elapsedMs(block: () -> Unit): Long {
        val t0 = System.nanoTime()
        block()
        return (System.nanoTime() - t0) / 1_000_000
    }

    @Test(timeout = 20_000)
    fun aLongRunWithoutAnAtSignIsLinear() {
        val text = "a".repeat(200_000)
        assertThat(elapsedMs { LinkDetector.find(text) }).isLessThan(5_000)
    }

    @Test(timeout = 20_000)
    fun manyTimesAndDatesAreFoundWithoutRescanning() {
        val text = "at 10:30 on 12/03/2026 ".repeat(10_000)
        var n = 0
        assertThat(elapsedMs { n = LinkDetector.find(text).size }).isLessThan(5_000)
        assertThat(n).isEqualTo(20_000)
    }

    @Test(timeout = 20_000)
    fun aLineFullOfStreetWordsIsBounded() {
        val line = "1 St ".repeat(800) // 4000 chars: under the line cap
        assertThat(elapsedMs { LinkDetector.find(line) }).isLessThan(5_000)
        val long = "12 Main St, ".repeat(40_000) // one 480k-char line: over the cap, not searched for addresses
        assertThat(elapsedMs { LinkDetector.find(long) }).isLessThan(10_000)
    }

    @Test fun ordinaryLinksStillMatch() {
        val text = "mail me@example.com, see https://example.com\n221B Baker Street, London NW1 6XE\nFlat 4, 21 Park Avenue, Mumbai 400001"
        val kinds = LinkDetector.find(text).map { it.kind to text.substring(it.start, it.end) }
        assertThat(kinds).containsAtLeast(
            TextLink.Kind.Email to "me@example.com",
            TextLink.Kind.Url to "https://example.com",
            TextLink.Kind.Address to "221B Baker Street, London NW1 6XE",
        )
        assertThat(kinds.filter { it.first == TextLink.Kind.Address }.map { it.second }).contains("Flat 4, 21 Park Avenue, Mumbai 400001")
        val longLocal = "x".repeat(65) + "@example.com"
        assertThat(LinkDetector.find(longLocal).none { it.kind == TextLink.Kind.Email && it.start == 0 }).isTrue()
    }

    @Test(timeout = 20_000)
    fun liveMarkdownLineOfBracketsIsBounded() {
        val text = ("[".repeat(3_900) + "\n").repeat(20) + "[a](x (" .repeat(500) + "\n" + "[".repeat(100_000)
        assertThat(elapsedMs { LiveMarkdownDocument.analyze(text) }).isLessThan(10_000)
        assertThat(LiveMarkdownDocument.analyze("[a](https://x.y)").tokenCount).isGreaterThan(0)
    }
}
