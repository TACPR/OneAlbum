package com.onealbum.app.data

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class OfflineVersionTest {
    private val expected = OfflineVersion("account", "drive", "item", "parent", "\"v1\"", 3)

    @Test
    fun downloadsUsingOnlyTheFreshAddressAndRechecksBeforeReturning() = runBlocking {
        val output = ByteArrayOutputStream()
        val calls = mutableListOf<String>()
        writeVerifiedOriginal(expected, output, current = {
            calls += "metadata"
            OfflineOriginal(expected, "fresh-address")
        }, open = {
            calls += it
            ByteArrayInputStream(byteArrayOf(1, 2, 3))
        })
        assertEquals(listOf("metadata", "fresh-address", "metadata"), calls)
        assertArrayEquals(byteArrayOf(1, 2, 3), output.toByteArray())
    }

    @Test
    fun resolvesContentAddressWhenMetadataOmitsIt() = runBlocking {
        val calls = mutableListOf<String>()
        writeVerifiedOriginal(expected, ByteArrayOutputStream(), current = {
            calls += "metadata"
            OfflineOriginal(expected, "")
        }, fallbackAddress = {
            calls += "resolve-content"
            "content-address"
        }, open = {
            calls += it
            ByteArrayInputStream(byteArrayOf(1, 2, 3))
        })
        assertEquals(listOf("metadata", "resolve-content", "content-address", "metadata"), calls)
    }

    @Test
    fun wrongAccountItemParentOrVersionRejectsBeforeOpening() {
        for (version in listOf(expected.copy(accountId = "other"), expected.copy(driveId = "other"),
            expected.copy(itemId = "other"), expected.copy(parentId = "other"), expected.copy(eTag = "\"v2\""))) {
            var opened = false
            assertThrows(IllegalStateException::class.java) {
                runBlocking {
                    writeVerifiedOriginal(expected, ByteArrayOutputStream(), { OfflineOriginal(version, "address") }) {
                        opened = true
                        ByteArrayInputStream(byteArrayOf(1, 2, 3))
                    }
                }
            }
            assertFalse(opened)
        }
    }

    @Test
    fun sameSizeNewVersionAndTruncationBothRejectBeforePublishing() {
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                var reads = 0
                writeVerifiedOriginal(expected, ByteArrayOutputStream(), {
                    val version = if (reads++ == 0) expected else expected.copy(eTag = "\"v2\"")
                    OfflineOriginal(version, "address")
                }) { ByteArrayInputStream(byteArrayOf(1, 2, 3)) }
            }
        }
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                writeVerifiedOriginal(expected, ByteArrayOutputStream(), { OfflineOriginal(expected, "address") }) {
                    ByteArrayInputStream(byteArrayOf(1, 2))
                }
            }
        }
    }
}
