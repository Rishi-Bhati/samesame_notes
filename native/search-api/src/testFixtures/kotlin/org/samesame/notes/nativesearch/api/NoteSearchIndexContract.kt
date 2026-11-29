package org.samesame.notes.nativesearch.api

import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test

/** Shared contract suite that every [NoteSearchIndex] implementation must satisfy. */
abstract class NoteSearchIndexContract {
    private var activeIndex: NoteSearchIndex? = null

    protected abstract fun createIndex(): NoteSearchIndex

    protected val index: NoteSearchIndex
        get() = activeIndex ?: createIndex().also { activeIndex = it }

    @Before
    fun setUpIndex() {
        activeIndex = createIndex()
    }

    @After
    fun tearDownIndex() {
        activeIndex?.close()
        activeIndex = null
    }

    @Test
    fun insertUpdateDeleteAndClear() {
        index.upsert(
            SearchDoc(
                noteId = "n1",
                title = "Grocery List",
                body = "Buy milk and bread",
                modifiedAtMillis = 1000L,
            ),
        )
        assertThat(index.search("milk", 10).map { it.noteId }).containsExactly("n1")

        // Update existing note: old term disappears, new term matches.
        index.upsert(
            SearchDoc(
                noteId = "n1",
                title = "Grocery List",
                body = "Buy coffee and tea",
                modifiedAtMillis = 2000L,
            ),
        )
        assertThat(index.search("milk", 10)).isEmpty()
        assertThat(index.search("coffee", 10).map { it.noteId }).containsExactly("n1")

        // Delete removes the note.
        index.delete("n1")
        assertThat(index.search("coffee", 10)).isEmpty()

        // Clear wipes all remaining notes.
        index.upsert(SearchDoc(noteId = "n2", title = "Alpha", body = "Beta"))
        index.upsert(SearchDoc(noteId = "n3", title = "Gamma", body = "Delta"))
        assertThat(index.search("alpha", 10)).hasSize(1)
        index.clear()
        assertThat(index.search("alpha", 10)).isEmpty()
        assertThat(index.search("delta", 10)).isEmpty()
    }

    @Test
    fun prefixSearchMatchesSingleAndMultiTermAcrossFields() {
        index.upsert(
            SearchDoc(
                noteId = "n1",
                title = "Quarterly Planning",
                body = "Agenda for engineering meeting",
                checklist = "Prepare slides",
                pdfText = "Budget appendix",
            ),
        )
        index.upsert(
            SearchDoc(
                noteId = "n2",
                title = "Weekly Sync",
                body = "Notes from standup",
            ),
        )

        assertThat(index.search("quar", 10).map { it.noteId }).containsExactly("n1")
        assertThat(index.search("plan", 10).map { it.noteId }).containsExactly("n1")
        assertThat(index.search("agen", 10).map { it.noteId }).containsExactly("n1")
        assertThat(index.search("quar agen", 10).map { it.noteId }).containsExactly("n1")
        assertThat(index.search("prep budg", 10).map { it.noteId }).containsExactly("n1")
        // Non-prefix mid-word substring (edit distance > 1) must not match.
        assertThat(index.search("annin", 10)).isEmpty()
    }

    @Test
    fun fuzzySearchAllowsEditDistanceOneForTermsAtLeastFourChars() {
        index.upsert(
            SearchDoc(
                noteId = "n1",
                body = "Review architecture document tomorrow",
            ),
        )
        index.upsert(
            SearchDoc(
                noteId = "n2",
                body = "cat sat on mat",
            ),
        )

        // Substitution, deletion, insertion of 1 edit on terms >= 4 chars.
        assertThat(index.search("architacture", 10).map { it.noteId }).containsExactly("n1")
        assertThat(index.search("archtecture", 10).map { it.noteId }).containsExactly("n1")
        assertThat(index.search("documment", 10).map { it.noteId }).containsExactly("n1")
        assertThat(index.search("doxument", 10).map { it.noteId }).containsExactly("n1")

        // Edit distance 2 must not match.
        assertThat(index.search("archxxecture", 10)).isEmpty()

        // Short terms (< 4 chars) must NOT fuzzy match.
        assertThat(index.search("bat", 10)).isEmpty()
        // Short terms still match exact and prefix.
        assertThat(index.search("cat", 10).map { it.noteId }).containsExactly("n2")
        assertThat(index.search("ca", 10).map { it.noteId }).containsExactly("n2")
    }

    @Test
    fun rankingBoostsTitleOverBodyAndSearchesAllFields() {
        index.upsert(
            SearchDoc(
                noteId = "body-only",
                title = "General Notes",
                body = "Deploying kubernetes on desktop and kubernetes cluster guide",
            ),
        )
        index.upsert(
            SearchDoc(
                noteId = "title-match",
                title = "Kubernetes",
                body = "Cluster notes",
            ),
        )
        index.upsert(
            SearchDoc(
                noteId = "checklist-match",
                title = "Travel",
                checklist = "Renew passport before flight",
            ),
        )
        index.upsert(
            SearchDoc(
                noteId = "pdf-match",
                title = "Attachment",
                pdfText = "Signed itinerary confirmation page",
            ),
        )

        val hits = index.search("kubernetes", 10)
        assertThat(hits.map { it.noteId }).containsExactly("title-match", "body-only").inOrder()
        assertThat(hits[0].score).isGreaterThan(hits[1].score)

        assertThat(index.search("passport", 10).map { it.noteId }).containsExactly("checklist-match")
        assertThat(index.search("itinerary", 10).map { it.noteId }).containsExactly("pdf-match")
    }

    @Test
    fun highlightsReturnAccurateFieldRanges() {
        val doc = SearchDoc(
            noteId = "h1",
            title = "Project Alpha",
            body = "Alpha release and second alpha milestone",
            checklist = "Verify alpha build",
            pdfText = "Appendix Alpha summary",
        )
        index.upsert(doc)

        val exactMatch = index.search("alpha", 10).single()
        assertThat(exactMatch.noteId).isEqualTo("h1")
        assertThat(exactMatch.highlights[SearchField.Title]?.map { it.slice(doc.title) })
            .containsExactly("Alpha")
        assertThat(exactMatch.highlights[SearchField.Body]?.map { it.slice(doc.body) })
            .containsExactly("Alpha", "alpha").inOrder()
        assertThat(exactMatch.highlights[SearchField.Checklist]?.map { it.slice(doc.checklist) })
            .containsExactly("alpha")
        assertThat(exactMatch.highlights[SearchField.PdfText]?.map { it.slice(doc.pdfText) })
            .containsExactly("Alpha")

        val prefixMatch = index.search("alph", 10).single()
        assertThat(prefixMatch.highlights[SearchField.Title]?.map { it.slice(doc.title) })
            .containsExactly("Alpha")

        val fuzzyMatch = index.search("alpba", 10).single()
        assertThat(fuzzyMatch.highlights[SearchField.Title]?.map { it.slice(doc.title) })
            .containsExactly("Alpha")
    }

    @Test
    fun zeroResultsEmptyQueriesAndLimit() {
        index.upsert(SearchDoc(noteId = "1", title = "Common topic", body = "detail"))
        index.upsert(SearchDoc(noteId = "2", title = "Common topic two", body = "detail"))
        index.upsert(SearchDoc(noteId = "3", title = "Common topic three", body = "detail"))

        assertThat(index.search("", 10)).isEmpty()
        assertThat(index.search("   \t\n ", 10)).isEmpty()
        assertThat(index.search("---!!!", 10)).isEmpty()
        assertThat(index.search("nonexistentxyz", 10)).isEmpty()
        assertThat(index.search("common", 0)).isEmpty()
        assertThat(index.search("common", 2)).hasSize(2)
    }

    @Test
    fun unicodeHindiAndAccentedLatin() {
        val hindiDoc = SearchDoc(
            noteId = "hi-1",
            title = "हिंदी व्याकरण",
            body = "मेरा नमस्ते नोट और कार्यक्रम",
        )
        val latinDoc = SearchDoc(
            noteId = "la-1",
            title = "Café Résumé",
            body = "Crème brûlée naïve façade",
        )
        index.upsert(hindiDoc)
        index.upsert(latinDoc)

        // Hindi exact & highlight offsets (UTF-16 chars vs UTF-8 bytes)
        val hindiTitleHit = index.search("हिंदी", 10).single()
        assertThat(hindiTitleHit.noteId).isEqualTo("hi-1")
        assertThat(hindiTitleHit.highlights[SearchField.Title]?.map { it.slice(hindiDoc.title) })
            .containsExactly("हिंदी")

        val hindiBodyHit = index.search("नमस्ते", 10).single()
        assertThat(hindiBodyHit.noteId).isEqualTo("hi-1")
        assertThat(hindiBodyHit.highlights[SearchField.Body]?.map { it.slice(hindiDoc.body) })
            .containsExactly("नमस्ते")

        // Hindi prefix & fuzzy (>= 4 codepoints)
        val hindiPrefixHit = index.search("कार्य", 10).single()
        assertThat(hindiPrefixHit.noteId).isEqualTo("hi-1")
        assertThat(hindiPrefixHit.highlights[SearchField.Body]?.map { it.slice(hindiDoc.body) })
            .containsExactly("कार्यक्रम")

        assertThat(index.search("नमस्ती", 10).map { it.noteId }).containsExactly("hi-1")

        // Accented Latin: folded & case-insensitive, highlights slice original accented text
        val cafeHit = index.search("cafe", 10).single()
        assertThat(cafeHit.noteId).isEqualTo("la-1")
        assertThat(cafeHit.highlights[SearchField.Title]?.map { it.slice(latinDoc.title) })
            .containsExactly("Café")

        assertThat(index.search("CAFÉ", 10).map { it.noteId }).containsExactly("la-1")
        assertThat(index.search("resume", 10).map { it.noteId }).containsExactly("la-1")

        val naiveHit = index.search("naiv", 10).single()
        assertThat(naiveHit.noteId).isEqualTo("la-1")
        assertThat(naiveHit.highlights[SearchField.Body]?.map { it.slice(latinDoc.body) })
            .containsExactly("naïve")

        val facadeHit = index.search("fac", 10).single()
        assertThat(facadeHit.noteId).isEqualTo("la-1")
        assertThat(facadeHit.highlights[SearchField.Body]?.map { it.slice(latinDoc.body) })
            .containsExactly("façade")
    }

    @Test
    fun tenThousandDocumentsScaleAndCorrectness() {
        val count = 10_000
        for (i in 0 until count) {
            val tag = if (i % 10 == 0) "commonword" else "filler$i"
            index.upsert(
                SearchDoc(
                    noteId = "note-$i",
                    title = if (i == 420) "Zebracorn Title Special" else "Note title $i $tag",
                    body = if (i == 7777) "Secretive xylophone body note" else "Synthetic body paragraph number $i with $tag",
                    checklist = if (i % 2 == 0) "Task alpha $i" else "",
                    pdfText = if (i % 5 == 0) "Document page $i" else "",
                    modifiedAtMillis = i.toLong(),
                ),
            )
        }

        val titleHits = index.search("zebracorn", 10)
        assertThat(titleHits.map { it.noteId }).containsExactly("note-420")

        val prefixHits = index.search("xylop", 10)
        assertThat(prefixHits.map { it.noteId }).containsExactly("note-7777")

        val fuzzyHits = index.search("zebracarn", 10)
        assertThat(fuzzyHits.map { it.noteId }).containsExactly("note-420")

        val commonHits = index.search("commonword", 25)
        assertThat(commonHits).hasSize(25)

        index.delete("note-420")
        assertThat(index.search("zebracorn", 10)).isEmpty()
    }
}
