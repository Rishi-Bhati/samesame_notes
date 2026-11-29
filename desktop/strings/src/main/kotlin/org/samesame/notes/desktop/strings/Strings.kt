package org.samesame.notes.desktop.strings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import java.util.Locale

/** A string resource id (the Android `R.string` name). */
@JvmInline
value class StringId(val name: String)

/** A plurals resource id (the Android `R.plurals` name). */
@JvmInline
value class PluralId(val name: String)

/**
 * The UI strings of one locale. [ResourceStringTable] reads the tables generated from the Android `strings.xml`;
 * tests and previews may provide their own.
 */
interface StringTable {
    fun string(id: StringId): String

    /** The plural form for [count] (CLDR category from the table's [PluralRule]), unformatted. */
    fun plural(id: PluralId, count: Int): String

    /** Android `getString(id, args)`: Java format specifiers (`%1$s`, `%d`). */
    fun string(id: StringId, vararg args: Any): String = format(string(id), args)

    /** Android `getQuantityString(id, count, args)`. */
    fun plural(id: PluralId, count: Int, vararg args: Any): String = format(plural(id, count), args)

    val locale: Locale

    private fun format(pattern: String, args: Array<out Any>): String =
        if (args.isEmpty()) pattern else String.format(locale, pattern, *args)
}

/** Picks the CLDR plural category ("zero", "one", "two", "few", "many", "other") for a count. */
fun interface PluralRule {
    fun category(count: Int): String

    companion object {
        /** English and the many languages with the same rule: "one" for 1, else "other". */
        val OneOther = PluralRule { if (it == 1) "one" else "other" }

        /** The rule for [locale]; languages without a dedicated rule use [OneOther] (a missing form falls back to "other"). */
        fun forLocale(locale: Locale): PluralRule = when (locale.language) {
            "fr", "pt" -> PluralRule { if (it == 0 || it == 1) "one" else "other" }
            "ja", "ko", "zh", "vi", "th", "id" -> PluralRule { "other" }
            else -> OneOther
        }
    }
}

/**
 * Strings from the generated `samesame-strings/<locale>.txt` resources: the best matching locale ("pt-BR", then
 * "pt"), each missing entry from the default table (`values`). Unknown ids return the id name, never throw.
 */
class ResourceStringTable(
    override val locale: Locale = Locale.getDefault(),
    private val pluralRule: PluralRule = PluralRule.forLocale(locale),
    private val loader: (String) -> String? = ::readResource,
) : StringTable {
    private val strings = HashMap<String, String>()
    private val plurals = HashMap<String, MutableMap<String, String>>()

    init {
        val candidates = listOfNotNull(
            "default",
            locale.language.takeIf { it.isNotEmpty() },
            if (locale.country.isNotEmpty()) "${locale.language}-${locale.country}" else null,
        ).distinct()
        candidates.forEach { tag -> loader(tag)?.let(::load) }
    }

    private fun load(text: String) {
        text.lineSequence().filter { it.isNotEmpty() }.forEach { line ->
            val parts = line.split('\t')
            when (parts[0]) {
                "s" -> if (parts.size >= 3) strings[parts[1]] = unescape(parts[2])
                "p" -> if (parts.size >= 4) plurals.getOrPut(parts[1]) { HashMap() }[parts[2]] = unescape(parts[3])
            }
        }
    }

    override fun string(id: StringId): String = strings[id.name] ?: id.name

    override fun plural(id: PluralId, count: Int): String {
        val forms = plurals[id.name] ?: return id.name
        return forms[pluralRule.category(count)] ?: forms["other"] ?: forms.values.firstOrNull() ?: id.name
    }

    companion object {
        internal fun unescape(v: String): String {
            if ('\\' !in v) return v
            val sb = StringBuilder(v.length)
            var i = 0
            while (i < v.length) {
                val c = v[i]
                if (c == '\\' && i + 1 < v.length) {
                    when (val n = v[i + 1]) {
                        'n' -> sb.append('\n')
                        't' -> sb.append('\t')
                        else -> sb.append(n)
                    }
                    i += 2
                } else {
                    sb.append(c)
                    i++
                }
            }
            return sb.toString()
        }

        private fun readResource(tag: String): String? =
            ResourceStringTable::class.java.getResourceAsStream("/samesame-strings/$tag.txt")?.use { it.readBytes().toString(Charsets.UTF_8) }

        /** The table for the JVM's default locale, loaded once. */
        val Default: StringTable by lazy { ResourceStringTable() }
    }
}

/** The strings in effect; the desktop root provides [ResourceStringTable.Default] (the default value). */
val LocalStrings = staticCompositionLocalOf<StringTable> { ResourceStringTable.Default }

/** Compose accessor, named like Android's so ported screens read the same. */
@Composable
@ReadOnlyComposable
fun stringResource(id: StringId, vararg args: Any): String = LocalStrings.current.string(id, *args)

@Composable
@ReadOnlyComposable
fun pluralStringResource(id: PluralId, count: Int, vararg args: Any): String = LocalStrings.current.plural(id, count, *args)
