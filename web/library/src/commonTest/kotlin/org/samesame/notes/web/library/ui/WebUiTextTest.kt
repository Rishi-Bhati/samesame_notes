package org.samesame.notes.web.library.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WebUiTextTest {
    @Test
    fun pairingDefaultPrefersSavedSession() {
        assertEquals(
            "https://a.example",
            PairingServerDefault.resolve("https://a.example/", "https://b.example", true, "https://c.example"),
        )
    }

    @Test
    fun pairingDefaultUsesOriginOnlyWhenServedByCloud() {
        assertEquals("https://cloud.example", PairingServerDefault.resolve(null, "https://cloud.example", true, null))
        assertEquals("https://last.example", PairingServerDefault.resolve(null, "http://localhost:8090", false, "https://last.example"))
        assertEquals("", PairingServerDefault.resolve(null, "http://localhost:8090", false, null))
        assertEquals("", PairingServerDefault.resolve("", "http://localhost:8090", false, "  "))
    }

    @Test
    fun pairingUrlNormalisation() {
        assertEquals("https://x.example", PairingServerDefault.normalize("  https://x.example// "))
        assertNull(PairingServerDefault.normalize("x.example"))
        assertNull(PairingServerDefault.normalize("https://"))
        assertNull(PairingServerDefault.normalize("javascript:alert(1)"))
    }

    @Test
    fun cloudHealthDetection() {
        assertTrue(PairingServerDefault.isCloudHealthBody("""{"ok":true,"service": "samesame-cloud","mode":"hosted"}"""))
        assertFalse(PairingServerDefault.isCloudHealthBody("""{"ok":false}"""))
        assertFalse(PairingServerDefault.isCloudHealthBody("<!doctype html><html>"))
        assertFalse(PairingServerDefault.isCloudHealthBody(null))
    }

    @Test
    fun folderDeleteWording() {
        assertEquals("“Work” will be deleted.", FolderDeletePrompt.message("Work", 0))
        assertEquals("“Work” will be deleted. Its 1 note stays in All notes.", FolderDeletePrompt.message("Work", 1))
        assertEquals("“Work” will be deleted. Its 3 notes stay in All notes.", FolderDeletePrompt.message("Work", 3))
        assertEquals("Folder “Work” deleted", FolderDeletePrompt.doneBanner("Work", 0))
        assertEquals("Folder “Work” deleted · 1 note moved to All notes", FolderDeletePrompt.doneBanner("Work", 1))
        assertEquals("Folder “Work” deleted · 3 notes moved to All notes", FolderDeletePrompt.doneBanner("Work", 3))
    }
}
