package org.samesame.notes.core.sdocx

import org.samesame.notes.core.sdocx.record.PageRecord
import java.util.UUID

/**
 * Page ids come from the file and end up as file names (`<id>.page`, the editor's `ink/<id>.ink`) and as keys that
 * find an archive page again for export. A path-like, empty or over-long id would make the editor refuse the page
 * and a repeated id would make two pages share one ink file, so the reader replaces both with fresh ids. Ids that
 * are already safe and unique (every id a real file has) are never touched, so a normal file still round-trips.
 */
internal object SdocxPageIds {

    private const val MAX_LENGTH = 64

    fun isSafe(id: String): Boolean =
        id.isNotEmpty() && id.length <= MAX_LENGTH && id != "." && id != ".." &&
            id.none { it == '/' || it == '\\' || it == '\u0000' }

    /**
     * Whether an entry name that is carried through verbatim (media, extras) is a plain relative path: no `..`
     * segment, not absolute, no backslash or NUL, so it can never name a file outside an unpacked folder.
     */
    fun isSafeEntryName(name: String): Boolean =
        name.isNotEmpty() && !name.startsWith("/") && name.none { it == '\\' || it == '\u0000' } &&
            name.split('/').none { it == ".." }

    /** The pages with unsafe or repeated ids renamed (the first holder of a safe id keeps it), in the same order. */
    fun normalise(pages: List<PageRecord>): List<PageRecord> {
        val kept = HashSet<String>()
        val keep = BooleanArray(pages.size) { i -> pages[i].pageId.let { isSafe(it) && kept.add(it) } }
        if (keep.all { it }) return pages
        val taken = HashSet(kept)
        return pages.mapIndexed { i, page ->
            if (keep[i]) {
                page
            } else {
                var salt = 0
                var fresh: String
                do {
                    fresh = UUID.nameUUIDFromBytes("$i:${salt++}:${page.pageId}".toByteArray(Charsets.UTF_8)).toString()
                } while (!taken.add(fresh))
                page.withPageId(fresh)
            }
        }
    }
}
