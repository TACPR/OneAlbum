package com.onealbum.app.backup

import java.net.URL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupPolicyTest {
    @Test
    fun restorePathAllowsMediaFoldersAndNormalizesSlash() {
        assertEquals("DCIM/Camera/", safeRestoreRelativePath("/DCIM/Camera", false))
        assertEquals("Pictures/Screenshots/", safeRestoreRelativePath("Pictures\\Screenshots", false))
        assertEquals("Movies/Clips/", safeRestoreRelativePath("Movies/Clips/", true))
    }

    @Test
    fun restorePathRejectsTraversalAndWrongMediaRoot() {
        assertEquals("", safeRestoreRelativePath("Pictures/../Secrets", false))
        assertEquals("", safeRestoreRelativePath("Downloads/", false))
        assertEquals("", safeRestoreRelativePath("Movies/", false))
    }

    @Test
    fun modifiedMediaIsNotBackedUp() {
        assertEquals(
            BackupStatus.NOT_BACKED_UP,
            effectiveBackupStatus(BackupStatus.BACKED_UP, 100, 101)
        )
        assertEquals(
            BackupStatus.BACKED_UP,
            effectiveBackupStatus(BackupStatus.BACKED_UP, 100, 100)
        )
        assertEquals(
            BackupStatus.NOT_BACKED_UP,
            effectiveBackupStatus(null, null, 100)
        )
    }

    @Test
    fun streamingDigestRequiresExactlyTheExpectedBytes() {
        val bytes = "abc".toByteArray()
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            digestSha256(bytes.inputStream(), 3)
        )
        assertThrows(IllegalStateException::class.java) { digestSha256(bytes.inputStream(), 2) }
        assertThrows(IllegalStateException::class.java) { digestSha256(bytes.inputStream(), 4) }
    }

    @Test
    fun remoteNameIsStableForRetriesAndDistinguishesBothPayloadAndSource() {
        fun name(uri: String, hash: String) = backupRemoteName(15, false, 8, "a/b.jpg", uri, hash)
        val uri = "content://media/external/images/media/8"
        val original = name(uri, "digest-a")
        assertEquals(original, name(uri, "digest-a"))
        assertNotEquals(original, name(uri, "digest-b"))
        assertNotEquals(original, name("content://media/sdcard/images/media/8", "digest-a"))
        assertTrue(original.endsWith("_a_b.jpg"))
    }

    @Test
    fun graphBearerOnlyTargetsGraphV1OverDefaultHttpsPort() {
        assertTrue(isGraphEndpoint(URL("https://graph.microsoft.com/v1.0/me/drive")))
        assertFalse(isGraphEndpoint(URL("https://graph.microsoft.com.example/v1.0/me/drive")))
        assertFalse(isGraphEndpoint(URL("https://graph.microsoft.com:8443/v1.0/me/drive")))
        assertFalse(isGraphEndpoint(URL("http://graph.microsoft.com/v1.0/me/drive")))
        assertFalse(isGraphEndpoint(URL("https://some-user@graph.microsoft.com/v1.0/me/drive")))
    }

    @Test
    fun remoteVerificationRejectsWrongDriveParentVersionAndSize() {
        val remote = RemoteBackupVersion("file-id", "A.jpg", 3, true, "drive", "device-folder", "eTag")
        fun verify(candidate: RemoteBackupVersion) = candidate.matches("file-id", "a.jpg", 3, "drive", "device-folder")
        assertTrue(verify(remote))
        assertFalse(verify(remote.copy(id = "replacement")))
        assertFalse(verify(remote.copy(drive = "other-drive")))
        assertFalse(verify(remote.copy(parent = "different-directory")))
        assertFalse(verify(remote.copy(size = 4)))
        assertFalse(verify(remote.copy(tag = "")))
        assertFalse(verify(remote.copy(isFile = false)))
    }

    @Test
    fun cleanupEvidenceRequiresSourceIdentityBytesAndAllVerificationFields() {
        val proof = BackupVerification("account", "drive", "device", "parent", "file", "tag", "uri", 3, "a".repeat(64))
        assertTrue(proof.matchesSource("uri", 3))
        assertFalse(proof.matchesSource("replacement-uri", 3))
        assertFalse(proof.matchesSource("uri", 4))
        assertFalse(proof.copy(accountKey = "").matchesSource("uri", 3))
        assertFalse(proof.copy(sha256 = "short-hash").matchesSource("uri", 3))
    }
}
