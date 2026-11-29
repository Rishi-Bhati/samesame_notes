package org.samesame.notes.desktop.strings

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Locale

class StringsTest {
    @Test fun generatedTablesMatchTheAndroidStrings() {
        val t = ResourceStringTable(Locale.ENGLISH)
        assertThat(t.string(Res.string.feature_notes_all)).isEqualTo("All notes")
        // aapt unescaping: \' -> '
        assertThat(t.string(Res.string.feature_notes_pdf_secured)).isEqualTo("Can't import secured PDFs")
        assertThat(t.string(Res.string.feature_notes_folders_and_notes, "2 folders", "3 notes")).isEqualTo("2 folders, 3 notes")
        assertThat(t.plural(Res.plurals.feature_notes_note_count, 1, 1)).isEqualTo("1 note")
        assertThat(t.plural(Res.plurals.feature_notes_note_count, 4, 4)).isEqualTo("4 notes")
        assertThat(t.string(Res.string.feature_lock_cancel)).isNotEmpty()
        assertThat(Res.locales).contains("")
    }

    @Test fun localeTableOverridesTheDefaultEntryByEntry() {
        val files = mapOf(
            "default" to "s\ta\tHello\ns\tb\tBye\np\tn\tone\t%d item\np\tn\tother\t%d items\n",
            "fr" to "s\ta\tBonjour\n",
        )
        val t = ResourceStringTable(Locale.FRENCH, loader = { files[it] })
        assertThat(t.string(StringId("a"))).isEqualTo("Bonjour")
        assertThat(t.string(StringId("b"))).isEqualTo("Bye")
        // French: 0 is "one".
        assertThat(t.plural(PluralId("n"), 0, 0)).isEqualTo("0 item")
        assertThat(t.string(StringId("missing"))).isEqualTo("missing")
    }

    @Test fun escapesRoundTrip() {
        assertThat(ResourceStringTable.unescape("a\\nb\\tc\\\\d")).isEqualTo("a\nb\tc\\d")
    }
}
