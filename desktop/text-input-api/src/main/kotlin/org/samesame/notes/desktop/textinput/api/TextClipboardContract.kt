package org.samesame.notes.desktop.textinput.api

import org.samesame.notes.core.model.richtext.CharStyle
import org.samesame.notes.core.model.richtext.ListKind
import org.samesame.notes.core.model.richtext.ParagraphStyle
import org.samesame.notes.core.model.richtext.RichText
import org.samesame.notes.core.model.richtext.TextRun

/**
 * The behaviour every [TextClipboard] must have (desktop-app.md 3a rule 4). Plain code, so each implementation's
 * test runs it: `TextClipboardContract.check { MyClipboard() }`. Throws [AssertionError] naming the failed rule.
 */
object TextClipboardContract {

    /** A rich clip with runs, a link and two paragraph styles. */
    val SAMPLE: TextClip = TextClip(
        plain = "• Bold link\nplain",
        rich = RichText(
            text = "Bold link\nplain",
            runs = listOf(
                TextRun(5, CharStyle(bold = true)),
                TextRun(4, CharStyle(link = "https://example.com")),
                TextRun(6, CharStyle()),
            ),
            paragraphs = listOf(ParagraphStyle(list = ListKind.Bullet), ParagraphStyle()),
        ),
    )

    /**
     * [create] returns a fresh clipboard; [putForeign] (optional) puts plain text the way another app would, to check
     * that a foreign clip is never mistaken for ours.
     */
    fun check(create: () -> TextClipboard, putForeign: ((TextClipboard, String) -> Unit)? = null) {
        val c = create()
        c.put(SAMPLE)
        expect(c.hasText(), "hasText after put")
        val back = c.get()
        expect(back != null, "get after put")
        expect(back!!.plain == SAMPLE.plain, "plain text round trip: '${back.plain}'")
        expect(back.rich == SAMPLE.rich, "rich text round trip: ${back.rich}")

        val plainOnly = TextClip("just text")
        c.put(plainOnly)
        val p = c.get()
        expect(p?.plain == "just text", "plain-only clip round trip")
        expect(p?.rich == null, "plain-only clip has no rich part")

        if (putForeign != null) {
            c.put(SAMPLE)
            putForeign(c, "foreign text")
            val f = c.get()
            expect(f?.plain == "foreign text", "foreign clip read as plain text")
            expect(f?.rich == null, "foreign clip has no rich part")
        }
    }

    private fun expect(ok: Boolean, rule: String) {
        if (!ok) throw AssertionError("TextClipboard contract: $rule")
    }
}
