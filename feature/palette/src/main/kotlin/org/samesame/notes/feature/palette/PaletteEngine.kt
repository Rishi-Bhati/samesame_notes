package org.samesame.notes.feature.palette

/**
 * Builds the palette's sections for a query (desktop-ux.md 4.2):
 * - empty query: Recent notes (palette recency, then last modified), then Suggested commands (recent first);
 * - otherwise every matching item of the sections the prefix allows, ranked by match score then recency;
 * - `:N` gives one "Go to page N" row when a note with at least N pages is open.
 * Disabled items (commands not enabled in the current context) never show.
 */
class PaletteEngine(
    private val recency: PaletteRecency = InMemoryPaletteRecency(),
    private val maxPerSection: Int = 50,
    private val emptyRecentNotes: Int = 5,
    private val emptySuggestedCommands: Int = 8,
    val enabledModes: Set<PaletteMode> = PaletteMode.entries.toSet(),
) {
    fun search(raw: String, source: PaletteSource): PaletteResult {
        val query = PaletteQuery.parse(raw, enabledModes)
        val groups = when {
            query.mode == PaletteMode.Page -> listOfNotNull(pageGroup(query, source))
            query.isEmpty && query.mode == PaletteMode.All -> emptyQueryGroups(source)
            else -> sectionsFor(query.mode).mapNotNull { section ->
                val items = itemsOf(section, source).filter { it.enabled }
                val rows = if (query.isEmpty) items.map { PaletteRow(it, 0) } else items.mapNotNull { rank(query.text, it) }
                rows.sortedWith(order).take(maxPerSection).takeIf { it.isNotEmpty() }?.let { PaletteGroup(section, it) }
            }
        }
        return PaletteResult(query, groups)
    }

    /** Remembers that [item] was run from the palette, for ranking. */
    fun recordUse(item: PaletteItem, at: Long) = recency.record(item.key, at)

    private val order = compareByDescending<PaletteRow> { it.score }
        .thenByDescending { recency.lastUsed(it.item.key) ?: Long.MIN_VALUE }
        .thenByDescending { it.item.modifiedAt }
        .thenBy { it.item.title.lowercase() }

    private fun rank(text: String, item: PaletteItem): PaletteRow? {
        val title = FuzzyMatcher.match(text, item.title)
        val best = title ?: run {
            val alt = (listOfNotNull(item.detail) + item.keywords).mapNotNull { FuzzyMatcher.match(text, it) }.maxByOrNull { it.score }
            // A match only in the detail or keywords ranks below title matches.
            alt?.let { FuzzyMatch(it.score / 2, emptyList()) }
        } ?: return null
        return PaletteRow(item, best.score, title?.positions.orEmpty())
    }

    private fun emptyQueryGroups(source: PaletteSource): List<PaletteGroup> {
        val notes = source.notes()
            .sortedWith(compareByDescending<PaletteItem> { recency.lastUsed(it.key) ?: Long.MIN_VALUE }.thenByDescending { it.modifiedAt })
            .take(emptyRecentNotes)
            .map { PaletteRow(it, 0) }
        val commands = source.commands().filter { it.enabled }
            .sortedWith(compareByDescending<PaletteItem> { recency.lastUsed(it.key) ?: Long.MIN_VALUE })
            .take(emptySuggestedCommands)
            .map { PaletteRow(it, 0) }
        return listOf(PaletteGroup(PaletteSection.Notes, notes), PaletteGroup(PaletteSection.Commands, commands)).filter { it.rows.isNotEmpty() }
    }

    private fun pageGroup(query: PaletteQuery, source: PaletteSource): PaletteGroup? {
        val count = source.pageCount() ?: return null
        val n = query.pageNumber ?: return null
        if (n > count) return null
        return PaletteGroup(PaletteSection.Page, listOf(PaletteRow(PaletteItem(pageKey(n), PaletteSection.Page, "Go to page $n", detail = "of $count"), 0)))
    }

    private fun sectionsFor(mode: PaletteMode): List<PaletteSection> = when (mode) {
        PaletteMode.All -> listOf(PaletteSection.Notes, PaletteSection.Commands, PaletteSection.Folders, PaletteSection.Settings)
        PaletteMode.Commands -> listOf(PaletteSection.Commands)
        PaletteMode.Folders -> listOf(PaletteSection.Folders)
        PaletteMode.Tags -> listOf(PaletteSection.Tags)
        PaletteMode.Page -> listOf(PaletteSection.Page)
    }

    private fun itemsOf(section: PaletteSection, source: PaletteSource): List<PaletteItem> = when (section) {
        PaletteSection.Notes -> source.notes()
        PaletteSection.Commands -> source.commands()
        PaletteSection.Folders -> source.folders()
        PaletteSection.Tags -> source.tags()
        PaletteSection.Settings -> source.settings()
        PaletteSection.Page -> emptyList()
    }

    companion object {
        const val PAGE_PREFIX = "page:"
        fun pageKey(n: Int) = "$PAGE_PREFIX$n"
    }
}
