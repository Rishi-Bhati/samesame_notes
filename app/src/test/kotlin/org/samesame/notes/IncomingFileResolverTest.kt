package org.samesame.notes

import android.net.Uri
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class IncomingFileResolverTest {
    private val ownPackage = "org.samesame.notes"

    @Test
    fun foreignContentAllowed() {
        val uri = Uri.parse("content://com.google.android.apps.docs.storage/document/123")
        assertThat(IncomingFileResolver.isForeignContent(uri, ownPackage)).isTrue()
    }

    @Test
    fun fileSchemeRejected() {
        val uri = Uri.parse("file:///data/user/0/org.samesame.notes/files/note.txt")
        assertThat(IncomingFileResolver.isForeignContent(uri, ownPackage)).isFalse()
    }

    @Test
    fun ownPackageAuthorityRejected() {
        val uri = Uri.parse("content://org.samesame.notes/file")
        assertThat(IncomingFileResolver.isForeignContent(uri, ownPackage)).isFalse()
    }

    @Test
    fun ownSubAuthorityRejected() {
        val uri = Uri.parse("content://org.samesame.notes.files/f/123/test.pdf")
        assertThat(IncomingFileResolver.isForeignContent(uri, ownPackage)).isFalse()
    }

    @Test
    fun caseInsensitiveAuthorityBypassRejected() {
        val uri = Uri.parse("content://ORG.SAMESAME.NOTES.FILES/f/123/test.pdf")
        assertThat(IncomingFileResolver.isForeignContent(uri, ownPackage)).isFalse()
    }

    @Test
    fun userInfoAuthorityBypassRejected() {
        val uri = Uri.parse("content://attacker@org.samesame.notes.files/f/123/test.pdf")
        assertThat(IncomingFileResolver.isForeignContent(uri, ownPackage)).isFalse()
    }

    @Test
    fun portAuthorityBypassRejected() {
        val uri = Uri.parse("content://attacker:secret@ORG.SAMESAME.NOTES.FILES:8080/f/123/test.pdf")
        assertThat(IncomingFileResolver.isForeignContent(uri, ownPackage)).isFalse()
    }

    // A persisted folder grant of this app (the backup folder on external storage).
    private val backupTree = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ABackups")
    private val underBackup = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ABackups/document/primary%3ABackups%2Fa.ssnote")
    private val readGrant = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION

    @Test
    fun uriUnderOwnPersistedGrantIsRefusedWithoutAHandedOverGrant() {
        assertThat(IncomingFileResolver.isAcceptable(underBackup, ownPackage, 0, listOf(backupTree))).isFalse()
        assertThat(IncomingFileResolver.isAcceptable(underBackup.buildUpon().authority("COM.ANDROID.EXTERNALSTORAGE.DOCUMENTS").build(), ownPackage, 0, listOf(backupTree))).isFalse()
    }

    @Test
    fun uriUnderOwnPersistedGrantIsAcceptedWhenTheSenderGrantedIt() {
        assertThat(IncomingFileResolver.isAcceptable(underBackup, ownPackage, readGrant, listOf(backupTree))).isTrue()
    }

    @Test
    fun otherProvidersAreUnaffectedByTheOwnGrants() {
        val docs = Uri.parse("content://com.google.android.apps.docs.storage/document/123")
        assertThat(IncomingFileResolver.isAcceptable(docs, ownPackage, 0, listOf(backupTree))).isTrue()
        assertThat(IncomingFileResolver.isAcceptable(underBackup, ownPackage, 0, emptyList())).isTrue()
    }

    @Test
    fun foreignCheckStillAppliesWithAGrant() {
        assertThat(IncomingFileResolver.isAcceptable(Uri.parse("file:///sdcard/a.txt"), ownPackage, readGrant, emptyList())).isFalse()
    }
}
