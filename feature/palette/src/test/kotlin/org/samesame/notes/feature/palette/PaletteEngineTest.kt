package org.samesame.notes.feature.palette

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaletteEngineTest {
    private val source = object : PaletteSource {
        override fun notes() = listOf(
            PaletteItem("note:1", PaletteSection.Notes, "Meeting notes", detail = "Work", modifiedAt = 100L),
            PaletteItem("note:2", PaletteSection.Notes, "Secret diary", locked = true, modifiedAt = 300L),
            PaletteItem("note:3", PaletteSection.Notes, "Shopping list", detail = "Personal", modifiedAt = 200L),
        )

        override fun commands() = listOf(
            PaletteItem("cmd:new", PaletteSection.Commands, "New note", shortcut = "Ctrl+N", enabled = true),
            PaletteItem("cmd:hidden", PaletteSection.Commands, "New folder", enabled = false),
            PaletteItem("cmd:settings", PaletteSection.Commands, "Settings…", shortcut = "Ctrl+,", enabled = true),
        )

        override fun folders() = listOf(
            PaletteItem("folder:work", PaletteSection.Folders, "Work"),
            PaletteItem("folder:school", PaletteSection.Folders, "School"),
        )

        override fun tags() = listOf(
            PaletteItem("tag:trip", PaletteSection.Tags, "#trip"),
        )

        override fun settings() = listOf(
            PaletteItem("set:theme", PaletteSection.Settings, "Theme", detail = "General"),
        )

        override fun pageCount() = 5
    }

    @Test fun `empty query shows recent notes by modifiedAt and enabled commands`() {
        val engine = PaletteEngine()
        val res = engine.search("", source)
        assertEquals(listOf(PaletteSection.Notes, PaletteSection.Commands), res.groups.map { it.section })
        assertEquals(listOf("note:2", "note:3", "note:1"), res.groups[0].rows.map { it.item.key })
        assertEquals(listOf("cmd:new", "cmd:settings"), res.groups[1].rows.map { it.item.key })
    }

    @Test fun `recency promotes previously used items on tie and empty query`() {
        val engine = PaletteEngine()
        engine.recordUse(source.notes().first { it.key == "note:1" }, 500L)
        val res = engine.search("", source)
        assertEquals("note:1", res.groups[0].rows.first().item.key)
    }

    @Test fun `prefixes filter sections cleanly`() {
        val engine = PaletteEngine()
        val cmds = engine.search(">", source)
        assertEquals(listOf(PaletteSection.Commands), cmds.groups.map { it.section })
        assertEquals(2, cmds.rows.size)

        val folders = engine.search("@w", source)
        assertEquals(listOf(PaletteSection.Folders), folders.groups.map { it.section })
        assertEquals("folder:work", folders.rows.single().item.key)

        val tags = engine.search("#tr", source)
        assertEquals(listOf(PaletteSection.Tags), tags.groups.map { it.section })
        assertEquals("tag:trip", tags.rows.single().item.key)
    }

    @Test fun `page prefix resolves valid page numbers only`() {
        val engine = PaletteEngine()
        val p3 = engine.search(":3", source)
        assertFalse(p3.noResults)
        assertEquals(3, p3.query.pageNumber)
        assertEquals(PaletteEngine.pageKey(3), p3.rows.single().item.key)

        val p9 = engine.search(":9", source)
        assertTrue(p9.noResults)
        assertNull(PaletteQuery.parse(":0").pageNumber)
    }

    @Test fun `disabled commands never appear`() {
        val engine = PaletteEngine()
        val res = engine.search(">New", source)
        assertEquals(listOf("cmd:new"), res.rows.map { it.item.key })
    }
}
