package org.samesame.notes.core.document.bundle

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.samesame.notes.core.ink.format.Inflater
import org.samesame.notes.core.ink.format.InkLayerFile
import org.samesame.notes.core.ink.format.KotlinInflater
import org.samesame.notes.core.ink.format.LayerElement
import org.samesame.notes.core.model.Limits
import org.samesame.notes.core.model.document.NOTE_DOCUMENT_FORMAT_VERSION
import org.samesame.notes.core.model.document.NoteDocument
import org.samesame.notes.core.model.document.NoteJson

/**
 * A `.ssnote` opened in common code, for the web app: the document, its page layers (decoded ink and objects, no
 * libink), media and the `.sdocx` extras. The mobile/desktop store keeps working on files; this type is the portable
 * view `web:app` (and later sync) uses.
 *
 * The bundle layout is the one `core:document`'s store writes:
 * `manifest.json`, `document.json`, `ink/<pageId>.ink`, `media/<name>`, `sdocx/...` (and, for "Save as file", the
 * `files/files.json` + `files/<sha256>` section of container v3).
 */
class NoteBundle(
    val noteId: String,
    val document: NoteDocument,
    val containerVersion: Int,
    val layers: Map<String, List<LayerElement>>,
    val media: Map<String, ByteArray>,
    val extras: Map<String, ByteArray>,
    val files: Map<String, ByteArray>,
) {
    /** The ink layer of page [pageId]; elements in z-order (first = bottom). */
    fun layer(pageId: String): List<LayerElement> = layers[pageId] ?: emptyList()

    companion object {
        const val FORMAT_NAME = "samesame-note"
        const val MANIFEST_FILE = "manifest.json"
        const val DOCUMENT_FILE = "document.json"
        const val INK_DIR = "ink/"
        const val MEDIA_DIR = "media/"
        const val SDOCX_DIR = "sdocx/"
        const val FILES_DIR = "files/"

        /** Container v1 is a plain ZIP; v2 adds the locked layout; v3 adds the linked-files section. */
        const val CONTAINER_VERSION = 2
        const val MAX_CONTAINER_VERSION = 3

        /**
         * Opens [bytes]; throws [NoteBundleException] for a broken archive, a newer container, or a locked note
         * (whose content is encrypted with a key this reader does not have).
         */
        fun read(bytes: ByteArray, inflater: Inflater = KotlinInflater): NoteBundle {
            val zip = ZipArchive.open(bytes, inflater)
            val manifestBytes = zip.read(MANIFEST_FILE)
                ?: throw NoteBundleException("Bundle has no $MANIFEST_FILE")
            if (manifestBytes.size > Limits.MAX_MANIFEST_BYTES) throw NoteBundleException("Manifest is too large")
            val manifest = try {
                NoteJson.parseToJsonElement(manifestBytes.decodeToString()).jsonObject
            } catch (e: Exception) {
                throw NoteBundleException("Bad manifest", e)
            }
            if (manifest.string("format") != FORMAT_NAME) throw NoteBundleException("Not a SameSame note")
            val containerVersion = manifest["containerVersion"]?.jsonPrimitive?.intOrNull ?: 1
            if (containerVersion > MAX_CONTAINER_VERSION) {
                throw NoteBundleException("Container version $containerVersion is newer than this app supports")
            }
            if (containerVersion >= 2 && manifest.string("locked") == "true") {
                throw NoteBundleException("Note is locked: its content needs the note key")
            }
            val noteId = manifest.string("noteId") ?: throw NoteBundleException("Bad manifest")
            return readContent(zip, noteId, containerVersion, inflater)
        }

        /**
         * Opens the plain inner ZIP of a locked note, after its `payload.enc` was decrypted. The inner archive has no
         * manifest (the locked container's manifest stayed outside the encryption), so [noteId] comes from it.
         */
        fun readLockedPayload(bytes: ByteArray, noteId: String, inflater: Inflater = KotlinInflater): NoteBundle =
            readContent(ZipArchive.open(bytes, inflater), noteId, CONTAINER_VERSION, inflater)

        private fun readContent(
            zip: ZipArchive,
            noteId: String,
            containerVersion: Int,
            inflater: Inflater,
        ): NoteBundle {
            val documentBytes = zip.read(DOCUMENT_FILE)
                ?: throw NoteBundleException("Bundle has no $DOCUMENT_FILE")
            if (documentBytes.size > Limits.MAX_DOCUMENT_JSON_BYTES) {
                throw NoteBundleException("$DOCUMENT_FILE is too large")
            }
            val documentText = documentBytes.decodeToString()
            val version = try {
                NoteJson.parseToJsonElement(documentText).jsonObject["formatVersion"]?.jsonPrimitive?.intOrNull ?: 1
            } catch (e: Exception) {
                throw NoteBundleException("Cannot read $DOCUMENT_FILE", e)
            }
            if (version > NOTE_DOCUMENT_FORMAT_VERSION) {
                throw NoteBundleException("Note format version $version is newer than this app supports")
            }
            if (version < DocumentUpgrade.OLDEST_VERSION) {
                throw NoteBundleException("Note format version $version needs the app's importer")
            }
            val document = try {
                NoteDocument.fromJson(documentText)
            } catch (e: Exception) {
                throw NoteBundleException("Cannot read $DOCUMENT_FILE", e)
            }
            // The same steps as NoteDocumentStore on the JVM (DocumentUpgrade holds the ones that change data).
            val upgraded = if (version < NOTE_DOCUMENT_FORMAT_VERSION) DocumentUpgrade.upgrade(document, version) else document
            val pageIds = upgraded.pages.map { it.id }.toSet()
            val layers = LinkedHashMap<String, List<LayerElement>>()
            for (pageId in pageIds) {
                val ink = zip.read(INK_DIR + pageId + ".ink") ?: continue
                layers[pageId] = try {
                    InkLayerFile.read(ink, inflater)
                } catch (e: Exception) {
                    throw NoteBundleException("Cannot read ink of page $pageId", e)
                }
            }
            val media = LinkedHashMap<String, ByteArray>()
            val extras = LinkedHashMap<String, ByteArray>()
            val files = LinkedHashMap<String, ByteArray>()
            for (name in zip.names) {
                val target = when {
                    name.startsWith(MEDIA_DIR) && name.length > MEDIA_DIR.length -> media
                    name.startsWith(SDOCX_DIR) && name.length > SDOCX_DIR.length -> extras
                    name.startsWith(FILES_DIR) && name != FILES_DIR + "files.json" && name.length > FILES_DIR.length -> files
                    else -> null
                } ?: continue
                target[name] = zip.read(name)!!
            }
            return NoteBundle(noteId, upgraded, containerVersion, layers, media, extras, files)
        }
    }
}

/**
 * Writes a [NoteBundle] back as a plain (unlocked) container: `manifest.json`, `document.json`, one entry per page
 * layer, media, `.sdocx` extras and linked files. Ink and media are stored, JSON is "deflated", like the app.
 */
object NoteBundleWriter {
    fun write(bundle: NoteBundle): ByteArray {
        val manifest: JsonObject = buildJsonObject {
            put("format", NoteBundle.FORMAT_NAME)
            put("formatVersion", NOTE_DOCUMENT_FORMAT_VERSION)
            put("containerVersion", NoteBundle.CONTAINER_VERSION)
            put("noteId", bundle.noteId)
        }
        val zip = ZipWriter()
        zip.add(NoteBundle.MANIFEST_FILE, manifest.toString().encodeToByteArray())
        zip.add(NoteBundle.DOCUMENT_FILE, NoteJson.encodeToString(NoteDocument.serializer(), bundle.document).encodeToByteArray())
        for (page in bundle.document.pages) {
            val elements = bundle.layers[page.id] ?: continue
            zip.add(NoteBundle.INK_DIR + page.id + ".ink", InkLayerFile.write(elements), deflate = false)
        }
        for ((name, data) in bundle.media) zip.add(name, data, deflate = false)
        for ((name, data) in bundle.extras) zip.add(name, data, deflate = false)
        for ((name, data) in bundle.files) zip.add(name, data, deflate = false)
        return zip.toByteArray()
    }
}

private fun JsonObject.string(key: String): String? =
    (this[key] ?: return null).let { runCatching { it.jsonPrimitive.content }.getOrNull() }
