package com.onealbum.app.data

import java.io.EOFException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OfflineDownloadTransferTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun interruptionLeavesPrefixAndNextInvocationResumesFromItsLength() = runBlocking {
        val file = temp.newFile()
        try {
            downloadOfflineBytes(file, 6, { response(200, "abc") })
            fail("expected interrupted response")
        } catch (_: EOFException) {
            assertEquals("abc", file.readText())
        }
        val offsets = mutableListOf<Long>()
        downloadOfflineBytes(file, 6, { offset ->
            offsets += offset
            response(206, "def", "bytes 3-5/6", 3)
        })
        assertEquals(listOf(3L), offsets)
        assertEquals("abcdef", file.readText())
    }

    @Test fun serverIgnoringRangeReplacesThePartial() = runBlocking {
        val file = temp.newFile().apply { writeText("xyz") }
        val progress = mutableListOf<Long>()
        downloadOfflineBytes(file, 6, { offset ->
            assertEquals(3L, offset)
            response(200, "abcdef", length = 6)
        }) { progress += it }
        assertEquals(listOf(3L, 0L, 6L), progress)
        assertEquals("abcdef", file.readText())
    }

    @Test fun unsatisfiedRangeRequestsFullBodyOnce() = runBlocking {
        val file = temp.newFile().apply { writeText("abc") }
        val offsets = mutableListOf<Long>()
        downloadOfflineBytes(file, 6, { offset ->
            offsets += offset
            if (offset > 0) response(416, "") else response(200, "abcdef", length = 6)
        })
        assertEquals(listOf(3L, 0L), offsets)
        assertEquals("abcdef", file.readText())
    }

    @Test fun mismatchedRangeNeverAppends() = runBlocking {
        val file = temp.newFile().apply { writeText("abc") }
        try {
            downloadOfflineBytes(file, 6, { response(206, "def", "bytes 2-4/6", 3) })
            fail("expected a range mismatch")
        } catch (_: OfflineDownloadFailure) {
            assertEquals("abc", file.readText())
        }
    }

    @Test fun multipleBoundedResponsesAreAppendedInOrder() = runBlocking {
        val file = temp.newFile()
        val offsets = mutableListOf<Long>()
        downloadOfflineBytes(file, 6, { offset ->
            offsets += offset
            if (offset == 0L) response(206, "abc", "bytes 0-2/6", 3)
            else response(206, "def", "bytes 3-5/6", 3)
        })
        assertEquals(listOf(0L, 3L), offsets)
        assertEquals("abcdef", file.readText())
    }

    @Test fun oversizeResponseNeverLeavesACompletePartial() = runBlocking {
        val file = temp.newFile().apply { writeText("abc") }
        try {
            downloadOfflineBytes(file, 6, { response(206, "defg", "bytes 3-5/6") })
            fail("expected an oversized response")
        } catch (_: OfflineDownloadFailure) {
            assertEquals("abc", file.readText())
        }
    }

    @Test fun versionKeyIsStableAndSeparatesAccountDriveParentAndRemoteVersion() {
        val version = OfflineVersion("account", "drive", "item", "parent", "tag", 6)
        assertEquals(version.key, version.copy().key)
        listOf(
            version.copy(accountId = "other"), version.copy(driveId = "other"), version.copy(itemId = "other"),
            version.copy(parentId = "other"), version.copy(eTag = "other"), version.copy(size = 5)
        ).forEach { assertNotEquals(version.key, it.key) }
    }

    private fun response(status: Int, body: String, range: String? = null, length: Long? = null) =
        OfflineDownloadResponse(status, range, length, body.byteInputStream())
}
