package org.samesame.notes.desktop

import org.samesame.notes.nativesearch.api.NoteSearchIndex
import org.samesame.notes.nativesearch.api.SearchDoc
import org.samesame.notes.nativesearch.kotlin.KotlinNoteSearchIndex
import org.samesame.notes.nativesearch.rust.RustNoteSearchIndex
import java.nio.file.Files
import kotlin.math.ceil
import kotlin.random.Random

/**
 * Standalone micro-benchmark comparing [RustNoteSearchIndex] (Tantivy) vs [KotlinNoteSearchIndex]
 * at 10k and 50k synthetic notes (index time + p50/p95 query latency). Not a JUnit test; excluded from CI.
 */
object SearchBenchmark {
    private val WORDS = arrayOf(
        "architecture", "roadmap", "meeting", "agenda", "quarterly", "planning", "desktop",
        "android", "notebook", "checklist", "sync", "encryption", "markdown", "handwriting",
        "ink", "render", "skia", "database", "sqlite", "search", "tantivy", "kotlin",
        "rust", "performance", "latency", "memory", "backup", "restore", "export",
        "import", "document", "attachment", "itinerary", "passport", "grocery", "recipe",
        "project", "milestone", "release", "testing", "verification", "benchmark", "index",
        "unicode", "café", "résumé", "naïve", "हिंदी", "नमस्ते", "कार्यक्रम",
    )

    private val QUERIES = arrayOf(
        "roadmap",
        "archit",
        "kuberntes",
        "meet agen",
        "café",
        "हिंदी",
        "कार्य",
        "zebracorn",
        "sync encry",
        "passpor",
    )

    @JvmStatic
    fun main(args: Array<String>) {
        for (size in intArrayOf(10_000, 50_000)) {
            val docs = generateDocs(size)
            println("=== Benchmark: $size synthetic notes ===")
            val dir = Files.createTempDirectory("ss-bench-$size")
            try {
                RustNoteSearchIndex(dir, fallbackFactory = null).use { rust ->
                    runSuite("rust", rust, docs)
                }
            } finally {
                dir.toFile().deleteRecursively()
            }
            KotlinNoteSearchIndex().use { kotlin ->
                runSuite("kotlin", kotlin, docs)
            }
        }
    }

    private fun generateDocs(count: Int): List<SearchDoc> {
        val rng = Random(42)
        return List(count) { i ->
            val t1 = WORDS[rng.nextInt(WORDS.size)]
            val t2 = WORDS[rng.nextInt(WORDS.size)]
            val b1 = WORDS[rng.nextInt(WORDS.size)]
            val b2 = WORDS[rng.nextInt(WORDS.size)]
            val b3 = WORDS[rng.nextInt(WORDS.size)]
            val b4 = WORDS[rng.nextInt(WORDS.size)]
            val rare = if (i == count / 2) "zebracorn kubernetes" else "token$i"
            SearchDoc(
                noteId = "note-$i",
                title = "$t1 $t2 $i",
                body = "$b1 $b2 $b3 $b4 $rare synthetic paragraph note $i",
                checklist = if (i % 3 == 0) "verify $t1 item $i" else "",
                pdfText = if (i % 5 == 0) "pdf appendix $b1 $b2 page $i" else "",
                modifiedAtMillis = i.toLong(),
            )
        }
    }

    private fun runSuite(label: String, index: NoteSearchIndex, docs: List<SearchDoc>) {
        val t0 = System.nanoTime()
        for (doc in docs) {
            index.upsert(doc)
        }
        // Trigger Tantivy commit + reader reload as part of indexing availability.
        index.search("roadmap", 20)
        val indexMs = (System.nanoTime() - t0) / 1_000_000.0

        // Warmup
        repeat(20) { i ->
            index.search(QUERIES[i % QUERIES.size], 20)
        }

        val latenciesMs = DoubleArray(200)
        for (i in latenciesMs.indices) {
            val q = QUERIES[i % QUERIES.size]
            val q0 = System.nanoTime()
            index.search(q, 20)
            latenciesMs[i] = (System.nanoTime() - q0) / 1_000_000.0
        }
        latenciesMs.sort()
        val p50 = percentile(latenciesMs, 50.0)
        val p95 = percentile(latenciesMs, 95.0)
        println("[$label] index=%.2f ms, p50=%.3f ms, p95=%.3f ms".format(indexMs, p50, p95))
    }

    private fun percentile(sorted: DoubleArray, pct: Double): Double {
        val idx = (ceil(pct / 100.0 * sorted.size).toInt() - 1).coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }
}
