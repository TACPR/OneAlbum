package com.onealbum.app.backup

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ResumableUploadTest {
    private val scope = UploadScope("account", "drive", "device")
    private val part = 16 * UPLOAD_ALIGNMENT
    private val bytes = ByteArray(part + 3).also { it[it.lastIndex] = 42 }
    private val binding = UploadBinding(scope, "slot", "parent", listOf("file"), bytes.size.toLong(), "hash")

    @Test
    fun nextWorkerQueriesServerAfterInterruptedUploadAndSendsOnlyTheMissingTail() {
        val records = Records()
        val first = ResumableUpload(records, { error("fresh session") }) { url, start, _, count ->
            assertEquals("saved", url)
            assertEquals("saved", records.load(binding))
            assertEquals(0L, start)
            assertEquals(part, count)
            throw IOException("connection dropped after the server accepted the fragment")
        }
        assertThrows(IOException::class.java) {
            first.upload(binding, bytes::inputStream, { null }, { "saved" })
        }

        val calls = mutableListOf<String>()
        val second = ResumableUpload(records, {
            calls += "GET $it"
            listOf("$part-")
        }) { url, start, payload, count ->
            calls += "PUT $url"
            assertEquals(part.toLong(), start)
            assertEquals(3, count)
            assertEquals(42, payload[count - 1].toInt())
            ChunkResult.Complete("verified-later")
        }
        assertEquals("verified-later", second.upload(binding, bytes::inputStream, { null }, { error("must resume") }))
        assertEquals(listOf("GET saved", "PUT saved"), calls)
        assertNull(records.load(binding))
    }

    @Test
    fun expiredSavedSessionIsRemovedAndInitializedOnce() {
        val records = Records().apply { save(binding, "expired") }
        var created = 0
        val sender = ResumableUpload(records, { throw UploadSessionFailure(UploadSessionProblem.EXPIRED) }) { url, start, _, count ->
            assertEquals("fresh", url)
            val end = start + count
            if (end < binding.size) ChunkResult.Pending(listOf("$end-")) else ChunkResult.Complete("id")
        }
        val id = sender.upload(binding, bytes::inputStream, { null }) {
            assertNull(records.load(binding))
            created++
            "fresh"
        }
        assertEquals("id", id)
        assertEquals(1, created)
        assertNull(records.load(binding))
    }

    @Test
    fun expiredFinalPutCanRecoverTheCommittedItemWithoutStartingAnotherUpload() {
        val records = Records().apply { save(binding, "saved") }
        var committed = false
        val sender = ResumableUpload(records, { listOf("$part-") }) { _, _, _, _ ->
            committed = true
            throw UploadSessionFailure(UploadSessionProblem.EXPIRED)
        }
        assertEquals("id", sender.upload(binding, bytes::inputStream, { if (committed) "id" else null }) {
            error("committed item must be recovered")
        })
        assertNull(records.load(binding))
    }

    @Test
    fun rangeRejectedTriggersProgressQueryAndResendsOnlyAnAlignedGap() {
        val records = Records().apply { save(binding, "saved") }
        var queried = 0
        val offsets = mutableListOf<Long>()
        val sender = ResumableUpload(records, {
            queried++
            if (queried == 1) listOf("0-") else listOf("$part-", "0-${UPLOAD_ALIGNMENT - 1}")
        }) { _, start, _, count ->
            offsets += start
            when (offsets.size) {
                1 -> throw UploadSessionFailure(UploadSessionProblem.RANGE_REJECTED)
                2 -> {
                    assertEquals(UPLOAD_ALIGNMENT, count)
                    ChunkResult.Pending(listOf("$part-"))
                }
                else -> ChunkResult.Complete("id")
            }
        }
        assertEquals("id", sender.upload(binding, bytes::inputStream, { null }, { error("must resume") }))
        assertEquals(2, queried)
        assertEquals(listOf(0L, 0L, part.toLong()), offsets)
    }

    @Test
    fun bindingChangesInvalidateTheSavedUrlAcrossAccountsDrivesFoldersPathsAndSources() {
        val variants = listOf(
            binding.copy(scope = scope.copy(accountId = "other-account")),
            binding.copy(scope = scope.copy(driveId = "other-drive")),
            binding.copy(scope = scope.copy(deviceFolderId = "new-device")),
            binding.copy(parentId = "replacement"),
            binding.copy(path = listOf("different")),
            binding.copy(size = binding.size + 1),
            binding.copy(sourceSha256 = "different-hash"),
            binding.copy(slot = "sidecar")
        )
        variants.forEach {
            assertNotEquals(binding.fingerprint, it.fingerprint)
            val records = Records().apply { save(binding, "old") }
            assertNull(records.load(it))
        }
        assertNotEquals(uploadFingerprint("a", "b/c"), uploadFingerprint("a/b", "c"))
    }

    @Test
    fun rejectsInvalidServerRanges() {
        listOf(emptyList(), listOf("3-"), listOf("2-1"), listOf("1-3"), listOf("0"), listOf("bad-")).forEach {
            assertThrows(IllegalStateException::class.java) { missingRange(it, 3) }
        }
        assertEquals(0L..1L, missingRange(listOf("2-", "0-1"), 3))
    }

    @Test
    fun transientProgressFailureKeepsTheSessionAndDoesNotCreateAnother() {
        val records = Records().apply { save(binding, "saved") }
        val sender = ResumableUpload(records, { throw IOException("timeout") }) { _, _, _, _ -> error("no range") }
        val error = assertThrows(IOException::class.java) {
            sender.upload(binding, bytes::inputStream, { null }, { error("must keep saved session") })
        }
        assertTrue(error.message.orEmpty().contains("timeout"))
        assertEquals("saved", records.load(binding))
    }

    private class Records : UploadSessionRecords {
        private val rows = mutableMapOf<String, Pair<String, String>>()

        override fun load(binding: UploadBinding): String? =
            rows[binding.slot]?.takeIf { it.first == binding.fingerprint }?.second

        override fun save(binding: UploadBinding, url: String) {
            rows[binding.slot] = binding.fingerprint to url
        }

        override fun remove(binding: UploadBinding) {
            if (load(binding) != null) rows.remove(binding.slot)
        }
    }
}
