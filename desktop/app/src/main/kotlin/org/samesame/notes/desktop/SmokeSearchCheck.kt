package org.samesame.notes.desktop

import org.samesame.notes.nativesearch.api.SearchDoc
import org.samesame.notes.nativesearch.api.SearchField
import org.samesame.notes.nativesearch.kotlin.KotlinNoteSearchIndex
import org.samesame.notes.platform.api.AppDirs
import org.samesame.notes.platform.api.FileAccess
import java.io.File
import java.io.PrintStream
import java.nio.file.Files

/**
 * `--smoke-search`: indexes 3 synthetic notes through [DesktopGraph.noteSearchIndex] in a temporary cache dir,
 * queries them (ranking, accented Latin, Hindi), verifies parity with [KotlinNoteSearchIndex], and exits 0/1.
 */
class SmokeSearchCheck(private val files: FileAccess) {
    fun run(out: PrintStream, err: PrintStream): Int {
        val temp = Files.createTempDirectory("samesame-smoke-search").toFile()
        val graph = DesktopGraph(TempAppDirs(temp), files, liveOsSources = false)
        return try {
            val index = graph.noteSearchIndex
            val kotlinFallback = KotlinNoteSearchIndex()
            try {
                val docs = listOf(
                    SearchDoc(
                        noteId = "doc-1",
                        title = "Quarterly Roadmap",
                        body = "Desktop full-text search milestone",
                        checklist = "Ship tantivy",
                        pdfText = "Architecture notes",
                        modifiedAtMillis = 100L,
                    ),
                    SearchDoc(
                        noteId = "doc-2",
                        title = "Meeting Notes",
                        body = "Discussed roadmap priorities and timeline",
                        modifiedAtMillis = 200L,
                    ),
                    SearchDoc(
                        noteId = "doc-3",
                        title = "Café Recipes",
                        body = "हिंदी व्याकरण और नोट्स",
                        modifiedAtMillis = 300L,
                    ),
                )
                for (doc in docs) {
                    index.upsert(doc)
                    kotlinFallback.upsert(doc)
                }

                val roadmapHits = index.search("roadmap", 10)
                val kotlinRoadmapHits = kotlinFallback.search("roadmap", 10)
                check(roadmapHits.map { it.noteId } == listOf("doc-1", "doc-2")) {
                    "unexpected roadmap ranking: ${roadmapHits.map { it.noteId }}"
                }
                check(roadmapHits.map { it.noteId } == kotlinRoadmapHits.map { it.noteId }) {
                    "ranking mismatch with kotlin fallback"
                }

                val cafeHits = index.search("cafe", 10)
                check(cafeHits.singleOrNull()?.noteId == "doc-3") {
                    "expected doc-3 for cafe query, got ${cafeHits.map { it.noteId }}"
                }
                check(cafeHits.single().highlights[SearchField.Title]?.map { it.slice(docs[2].title) } == listOf("Café")) {
                    "unexpected highlight for Café"
                }

                val hindiHits = index.search("हिंदी", 10)
                check(hindiHits.singleOrNull()?.noteId == "doc-3") {
                    "expected doc-3 for Hindi query, got ${hindiHits.map { it.noteId }}"
                }

                out.println("indexed: ${docs.size}")
                out.println("roadmap: ${roadmapHits.joinToString(",") { it.noteId }}")
                out.println("bound: ${index.name}")
                out.println("search: OK")
                0
            } finally {
                kotlinFallback.close()
            }
        } catch (t: Throwable) {
            err.println("search failed: ${t.javaClass.simpleName}: ${t.message}")
            1
        } finally {
            runCatching { graph.close() }
            temp.deleteRecursively()
        }
    }

    private class TempAppDirs(root: File) : AppDirs {
        override val dataDir: String = File(root, "data").path
        override val cacheDir: String = File(root, "cache").path
        override fun ensureCreated() {
            File(dataDir).mkdirs()
            File(cacheDir).mkdirs()
        }
    }

    companion object {
        const val FLAG = "--smoke-search"
    }
}
