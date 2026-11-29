package org.samesame.notes.nativesearch.kotlin

import org.samesame.notes.nativesearch.api.HighlightRange
import org.samesame.notes.nativesearch.api.NoteSearchIndex
import org.samesame.notes.nativesearch.api.SearchDoc
import org.samesame.notes.nativesearch.api.SearchField
import org.samesame.notes.nativesearch.api.SearchMatch
import java.util.TreeSet
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlin.math.ln

/**
 * Pure Kotlin in-memory inverted-index implementation of [NoteSearchIndex].
 * Serves as the fallback when the Rust/Tantivy library is unavailable or disabled.
 */
class KotlinNoteSearchIndex : NoteSearchIndex {
    override val name: String = "kotlin"

    private data class IndexedDoc(
        val doc: SearchDoc,
        val fieldTermFreqs: Array<Map<String, Int>>,
        val fieldLengths: IntArray,
    )

    private val lock = ReentrantReadWriteLock()
    private val docs = HashMap<String, IndexedDoc>()
    private val fieldInverted = Array(FIELDS.size) { HashMap<String, HashMap<String, Int>>() }
    private val fieldVocab = Array(FIELDS.size) { TreeSet<String>() }
    private val fieldByLen = Array(FIELDS.size) { HashMap<Int, HashSet<String>>() }
    private val totalFieldLen = LongArray(FIELDS.size)
    private var closed = false

    override fun upsert(doc: SearchDoc) = lock.write {
        check(!closed) { "index is closed" }
        deleteInternal(doc.noteId)

        val fieldTexts = arrayOf(doc.title, doc.body, doc.checklist, doc.pdfText)
        val termFreqs = Array<Map<String, Int>>(FIELDS.size) { emptyMap() }
        val lengths = IntArray(FIELDS.size)

        for (f in FIELDS.indices) {
            val tokens = SearchTokenizer.tokenize(fieldTexts[f])
            lengths[f] = tokens.size
            totalFieldLen[f] += tokens.size.toLong()
            if (tokens.isEmpty()) continue

            val tf = HashMap<String, Int>(tokens.size)
            for (t in tokens) {
                tf[t.normalized] = (tf[t.normalized] ?: 0) + 1
            }
            termFreqs[f] = tf

            val inverted = fieldInverted[f]
            val vocab = fieldVocab[f]
            val byLen = fieldByLen[f]
            for ((term, count) in tf) {
                var postings = inverted[term]
                if (postings == null) {
                    postings = HashMap(2)
                    inverted[term] = postings
                    vocab.add(term)
                    val cpLen = term.codePointCount(0, term.length)
                    byLen.getOrPut(cpLen) { HashSet() }.add(term)
                }
                postings[doc.noteId] = count
            }
        }

        docs[doc.noteId] = IndexedDoc(doc, termFreqs, lengths)
    }

    override fun delete(noteId: String) = lock.write {
        check(!closed) { "index is closed" }
        deleteInternal(noteId)
    }

    private fun deleteInternal(noteId: String) {
        val existing = docs.remove(noteId) ?: return
        for (f in FIELDS.indices) {
            totalFieldLen[f] -= existing.fieldLengths[f].toLong()
            val inverted = fieldInverted[f]
            val vocab = fieldVocab[f]
            val byLen = fieldByLen[f]
            for (term in existing.fieldTermFreqs[f].keys) {
                val postings = inverted[term] ?: continue
                postings.remove(noteId)
                if (postings.isEmpty()) {
                    inverted.remove(term)
                    vocab.remove(term)
                    val cpLen = term.codePointCount(0, term.length)
                    byLen[cpLen]?.let { bucket ->
                        bucket.remove(term)
                        if (bucket.isEmpty()) byLen.remove(cpLen)
                    }
                }
            }
        }
    }

    override fun search(query: String, limit: Int): List<SearchMatch> = lock.read {
        check(!closed) { "index is closed" }
        if (limit <= 0 || docs.isEmpty()) return emptyList()
        val queryTerms = SearchTokenizer.tokenize(query).map { it.normalized }.distinct()
        if (queryTerms.isEmpty()) return emptyList()

        val docCount = docs.size
        var runningIntersection: HashMap<String, Float>? = null

        for (q in queryTerms) {
            val perFieldScores = Array<HashMap<String, Float>>(FIELDS.size) { HashMap() }
            val qCpLen = q.codePointCount(0, q.length)

            for (f in FIELDS.indices) {
                val weight = FIELD_WEIGHTS[f]
                val scores = perFieldScores[f]
                val avgLen = if (docCount > 0) (totalFieldLen[f].toDouble() / docCount).coerceAtLeast(1.0) else 1.0

                // 1. Exact BM25 match
                val exactPostings = fieldInverted[f][q]
                if (exactPostings != null && exactPostings.isNotEmpty()) {
                    val df = exactPostings.size
                    val idf = ln(1.0 + (docCount - df + 0.5) / (df + 0.5)).toFloat().coerceAtLeast(0.1f)
                    for ((noteId, tf) in exactPostings) {
                        val docLen = (docs[noteId]?.fieldLengths?.get(f) ?: 1).toDouble()
                        val norm = tf + BM25_K1 * (1.0 - BM25_B + BM25_B * (docLen / avgLen))
                        val bm25 = idf * ((tf * (BM25_K1 + 1.0)) / norm).toFloat()
                        scores[noteId] = (scores[noteId] ?: 0f) + bm25 * EXACT_BOOST * weight
                    }
                }

                // 2. Prefix match
                val prefixEnd = q + "\uFFFF"
                for (term in fieldVocab[f].subSet(q, true, prefixEnd, false)) {
                    val postings = fieldInverted[f][term] ?: continue
                    val add = PREFIX_BOOST * weight
                    for (noteId in postings.keys) {
                        scores[noteId] = (scores[noteId] ?: 0f) + add
                    }
                }

                // 3. Fuzzy match (edit distance <= 1 for query terms >= 4 codepoints)
                if (qCpLen >= FUZZY_MIN_TERM_LEN) {
                    val byLen = fieldByLen[f]
                    val add = FUZZY_BOOST * weight
                    for (candLen in (qCpLen - 1)..(qCpLen + 1)) {
                        val bucket = byLen[candLen] ?: continue
                        for (term in bucket) {
                            if (SearchTokenizer.levenshteinAtMostOne(q, term)) {
                                val postings = fieldInverted[f][term] ?: continue
                                for (noteId in postings.keys) {
                                    scores[noteId] = (scores[noteId] ?: 0f) + add
                                }
                            }
                        }
                    }
                }
            }

            // Combine field scores for this query term using DisjunctionMax with 0.1 tie-breaker.
            val termScores = HashMap<String, Float>()
            val candidateIds = HashSet<String>()
            for (f in FIELDS.indices) candidateIds.addAll(perFieldScores[f].keys)

            for (noteId in candidateIds) {
                var maxScore = 0f
                var sumScore = 0f
                for (f in FIELDS.indices) {
                    val s = perFieldScores[f][noteId] ?: 0f
                    if (s > maxScore) maxScore = s
                    sumScore += s
                }
                termScores[noteId] = maxScore + TIE_BREAKER * (sumScore - maxScore)
            }

            if (termScores.isEmpty()) return emptyList()

            runningIntersection = if (runningIntersection == null) {
                termScores
            } else {
                val next = HashMap<String, Float>(minOf(runningIntersection.size, termScores.size))
                for ((noteId, prevScore) in runningIntersection) {
                    val s = termScores[noteId]
                    if (s != null) next[noteId] = prevScore + s
                }
                if (next.isEmpty()) return emptyList()
                next
            }
        }

        val finalScores = runningIntersection ?: return emptyList()
        val sorted = finalScores.entries.sortedWith(
            Comparator { a, b ->
                val scoreCmp = b.value.compareTo(a.value)
                if (scoreCmp != 0) return@Comparator scoreCmp
                val modA = docs[a.key]?.doc?.modifiedAtMillis ?: 0L
                val modB = docs[b.key]?.doc?.modifiedAtMillis ?: 0L
                val modCmp = modB.compareTo(modA)
                if (modCmp != 0) return@Comparator modCmp
                a.key.compareTo(b.key)
            },
        )

        val topCount = minOf(limit, sorted.size)
        val results = ArrayList<SearchMatch>(topCount)
        val queryWithLen = queryTerms.map { it to it.codePointCount(0, it.length) }
        for (i in 0 until topCount) {
            val (noteId, score) = sorted[i]
            val doc = docs[noteId]?.doc ?: continue
            val highlights = computeHighlights(doc, queryWithLen)
            results += SearchMatch(noteId = noteId, score = score, highlights = highlights)
        }
        return results
    }

    private fun computeHighlights(
        doc: SearchDoc,
        queryTerms: List<Pair<String, Int>>,
    ): Map<SearchField, List<HighlightRange>> {
        val out = LinkedHashMap<SearchField, List<HighlightRange>>()
        val fieldTexts = arrayOf(doc.title, doc.body, doc.checklist, doc.pdfText)
        for (f in FIELDS.indices) {
            val text = fieldTexts[f]
            if (text.isEmpty()) continue
            val tokens = SearchTokenizer.tokenize(text)
            if (tokens.isEmpty()) continue
            var ranges: ArrayList<HighlightRange>? = null
            for (tok in tokens) {
                if (matchesAnyQueryTerm(tok.normalized, queryTerms)) {
                    if (ranges == null) ranges = ArrayList()
                    ranges.add(HighlightRange(tok.start, tok.end))
                }
            }
            if (ranges != null) {
                out[FIELDS[f]] = ranges
            }
        }
        return out
    }

    private fun matchesAnyQueryTerm(
        token: String,
        queryTerms: List<Pair<String, Int>>,
    ): Boolean {
        for ((q, qCpLen) in queryTerms) {
            if (token.startsWith(q)) return true
            if (qCpLen >= FUZZY_MIN_TERM_LEN && SearchTokenizer.levenshteinAtMostOne(q, token)) {
                return true
            }
        }
        return false
    }

    override fun clear() = lock.write {
        check(!closed) { "index is closed" }
        docs.clear()
        for (f in FIELDS.indices) {
            fieldInverted[f].clear()
            fieldVocab[f].clear()
            fieldByLen[f].clear()
            totalFieldLen[f] = 0L
        }
    }

    override fun close() = lock.write {
        if (!closed) {
            docs.clear()
            for (f in FIELDS.indices) {
                fieldInverted[f].clear()
                fieldVocab[f].clear()
                fieldByLen[f].clear()
                totalFieldLen[f] = 0L
            }
            closed = true
        }
    }

    private companion object {
        val FIELDS = arrayOf(SearchField.Title, SearchField.Body, SearchField.Checklist, SearchField.PdfText)
        val FIELD_WEIGHTS = floatArrayOf(2.0f, 1.0f, 1.0f, 1.0f)
        const val EXACT_BOOST = 3.0f
        const val PREFIX_BOOST = 1.5f
        const val FUZZY_BOOST = 0.5f
        const val TIE_BREAKER = 0.1f
        const val FUZZY_MIN_TERM_LEN = 4
        const val BM25_K1 = 1.2
        const val BM25_B = 0.75
    }
}
