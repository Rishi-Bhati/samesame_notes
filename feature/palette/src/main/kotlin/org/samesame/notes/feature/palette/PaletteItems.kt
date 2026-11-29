package org.samesame.notes.feature.palette

/** The palette's sections, in display order (desktop-ux.md 4.2). */
enum class PaletteSection { Notes, Commands, Folders, Tags, Settings, Page }

/**
 * One row of the palette. [key] is stable per item and section (recency is stored under it). [detail] is the muted
 * text after the title (folder path, setting section). [keywords] also match (e.g. a command's group, a setting's
 * section). Locked notes set [locked]: the row shows the lock; the caller never puts their content in the title.
 */
data class PaletteItem(
    val key: String,
    val section: PaletteSection,
    val title: String,
    val detail: String? = null,
    val shortcut: String? = null,
    val icon: String? = null,
    val keywords: List<String> = emptyList(),
    val locked: Boolean = false,
    val enabled: Boolean = true,
    /** Notes: last modified time, to order recent notes when nothing was opened from the palette yet. */
    val modifiedAt: Long = 0L,
)

/** A ranked row: the item, its match score and the matched positions in its title (for highlights). */
data class PaletteRow(val item: PaletteItem, val score: Int, val highlights: List<Int> = emptyList())

/** One section of results. */
data class PaletteGroup(val section: PaletteSection, val rows: List<PaletteRow>)

/** What the palette shows for a query. [noResults] = show "No results" plus "Search all notes for “query”". */
data class PaletteResult(val query: PaletteQuery, val groups: List<PaletteGroup>) {
    val rows: List<PaletteRow> get() = groups.flatMap { it.rows }
    val noResults: Boolean get() = groups.all { it.rows.isEmpty() }

    /** Start index of each group in [rows]. */
    val groupStarts: List<Int>
        get() {
            var at = 0
            return groups.map { g -> at.also { at += g.rows.size } }
        }
}

/** Where the palette's items come from, read when it opens and on each keystroke (all in memory). */
interface PaletteSource {
    fun notes(): List<PaletteItem>
    fun commands(): List<PaletteItem>
    fun folders(): List<PaletteItem> = emptyList()
    fun tags(): List<PaletteItem> = emptyList()
    fun settings(): List<PaletteItem> = emptyList()
    /** The open note's page count for `:N`, or null when no note with pages is focused. */
    fun pageCount(): Int? = null
}

/** Last use of palette items, newest wins on equal scores and orders the empty-query sections. */
interface PaletteRecency {
    fun lastUsed(key: String): Long?
    fun record(key: String, at: Long)
}

/** In-memory recency (per app run; a persisted one can replace it in the composition root). */
class InMemoryPaletteRecency(private val limit: Int = 200) : PaletteRecency {
    private val used = LinkedHashMap<String, Long>()

    override fun lastUsed(key: String): Long? = used[key]

    override fun record(key: String, at: Long) {
        used.remove(key)
        used[key] = at
        while (used.size > limit) used.remove(used.keys.first())
    }
}
