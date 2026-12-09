package org.samesame.notes.core.document.bundle

import kotlin.random.Random
import org.samesame.notes.core.model.document.NOTE_DOCUMENT_FORMAT_VERSION
import org.samesame.notes.core.model.document.NoteDocument

/**
 * The document upgrades that change data, in common code so the JVM store (`NoteDocumentMigrations`) and the web's
 * [NoteBundle] reader share one implementation. Every other step from v2 to the current version only adds defaulted
 * fields: decoding with the current serializer is that migration and only the version is stamped.
 */
object DocumentUpgrade {
    /** Oldest `document.json` version a bundle can hold (v1 needs the catalog title, see `NoteDocumentMigrations.v1ToV2`). */
    const val OLDEST_VERSION = 2

    /**
     * [document], decoded from a file of [fromVersion] (2 until the current version), upgraded to the current version:
     * every step after [fromVersion] in order. [newId] supplies ids for v11 -> v12.
     */
    fun upgrade(document: NoteDocument, fromVersion: Int, newId: () -> String = ::randomUuid): NoteDocument {
        require(fromVersion in OLDEST_VERSION until NOTE_DOCUMENT_FORMAT_VERSION) { "Unsupported note format version $fromVersion" }
        var doc = document
        if (fromVersion <= 5) doc = v5ToV6(doc)
        doc = v11ToV12(doc, newId)
        return doc.copy(formatVersion = NOTE_DOCUMENT_FORMAT_VERSION)
    }

    /**
     * v5 -> v6 only adds the defaulted `PageSpec.size`. A v5 page has none, which means "the note's global page ratio",
     * so every old page (imported PDF pages included) keeps exactly its old shape.
     */
    fun v5ToV6(v5: NoteDocument): NoteDocument = v5.copy(
        formatVersion = NOTE_DOCUMENT_FORMAT_VERSION,
        pages = v5.pages.map { if (it.size == null) it else it.copy(size = null) },
    )

    /**
     * v11 -> v12 (stable ids for sync) adds no fields. A recording or PDF markup whose id is blank or repeats an earlier
     * one gets a fresh id, so the ids of one note are unique per kind. Pages and inline objects are referenced by name
     * (ink file, body runs) and are left alone; page files get their ids as they are read (page layer v3).
     * Idempotent: a document that already has unique ids comes back equal apart from the version.
     */
    fun v11ToV12(v11: NoteDocument, newId: () -> String = ::randomUuid): NoteDocument {
        val usedRecordings = HashSet<String>()
        val recordings = v11.recordings.map { r ->
            if (r.id.isNotBlank() && usedRecordings.add(r.id)) r else r.copy(id = freshUnique(usedRecordings, newId))
        }
        val usedMarkup = HashSet<String>()
        val pages = v11.pages.map { page ->
            if (page.textMarkup.isEmpty()) page else page.copy(
                textMarkup = page.textMarkup.map { m ->
                    if (m.id.isNotBlank() && usedMarkup.add(m.id)) m else m.copy(id = freshUnique(usedMarkup, newId))
                },
            )
        }
        return v11.copy(formatVersion = NOTE_DOCUMENT_FORMAT_VERSION, recordings = recordings, pages = pages)
    }

    private fun freshUnique(used: MutableSet<String>, newId: () -> String): String {
        var id = newId()
        while (!used.add(id)) id = newId()
        return id
    }

    /** A random (version 4) UUID in the usual 8-4-4-4-12 lower-case form, like `java.util.UUID.randomUUID()`. */
    fun randomUuid(): String {
        val b = Random.nextBytes(16)
        b[6] = ((b[6].toInt() and 0x0F) or 0x40).toByte()
        b[8] = ((b[8].toInt() and 0x3F) or 0x80).toByte()
        val hex = "0123456789abcdef"
        val sb = StringBuilder(36)
        for (i in 0 until 16) {
            if (i == 4 || i == 6 || i == 8 || i == 10) sb.append('-')
            val v = b[i].toInt() and 0xFF
            sb.append(hex[v ushr 4]).append(hex[v and 0x0F])
        }
        return sb.toString()
    }
}
