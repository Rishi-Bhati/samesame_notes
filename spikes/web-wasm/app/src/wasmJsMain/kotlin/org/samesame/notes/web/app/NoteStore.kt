package org.samesame.notes.web.app

/** Where the web app keeps notes on this device (desktop-app.md 3a: interface + swappable implementation). */
interface NoteStore {
    suspend fun save(id: String, content: String)
    suspend fun load(id: String): String?
    suspend fun list(): List<String>
}

/** Origin Private File System: real files per origin, fast, in Chrome/Edge/Firefox/Safari 17+. */
class OpfsNoteStore : NoteStore {
    override suspend fun save(id: String, content: String) = opfsWrite("$id.json", content)
    override suspend fun load(id: String): String? = opfsRead("$id.json")
    override suspend fun list(): List<String> = opfsList().map { it.removeSuffix(".json") }
}
