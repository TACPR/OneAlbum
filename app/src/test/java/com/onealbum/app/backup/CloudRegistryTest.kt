package com.onealbum.app.backup

import org.junit.Assert.*
import org.junit.Test

class CloudRegistryTest {
    private val id = "abcdef00-0000-4000-8000-000000000001"
    private val binding = RegistryBinding("account", "drive", RegistryKind.COLLECTION, id, "folder", "item")
    private val tag = "\"{item},1\""
    private val entry = CloudRegistryEntry(CloudCollection(id, "Family", emptySet()), tag, binding)

    @Test fun onlyCanonicalUuidsCanBecomeRegistryFileNames() {
        assertEquals("$id.json", registryFileName(id))
        for (invalid in listOf(id.uppercase(), "../$id", "$id.json", "$id/..", "abc-1-1-1-1")) {
            assertThrows(IllegalArgumentException::class.java) { registryFileName(invalid) }
        }
    }

    @Test fun staleEtagsAndEntriesFromAnotherScopeFailBeforeWrite() {
        assertEquals(tag, registryUpdateTag(binding, tag, entry))
        for (other in listOf(
            binding.copy(account = "new"), binding.copy(drive = "new"),
            binding.copy(kind = RegistryKind.DEVICE), binding.copy(id = "new"),
            binding.copy(parent = "new"), binding.copy(item = "new")
        )) {
            assertThrows(CloudRegistryConflict::class.java) { registryUpdateTag(other, tag, entry) }
        }
        assertThrows(CloudRegistryConflict::class.java) { registryUpdateTag(binding, "\"{item},2\"", entry) }
    }

    @Test fun rejectsWeakWildcardAndInjectedEtags() {
        assertTrue(validRegistryTag(tag))
        for (invalid in listOf("*", "W/$tag", "\"a\",\"b\"", "\"a\r\nb\"", "\"\"")) {
            assertFalse(validRegistryTag(invalid))
        }
    }

    @Test fun validatesUserFieldsAndMemberIds() {
        validateRegistryDevice(CloudDevice(id, "设备 A", 0))
        validateRegistryCollection(CloudCollection(id, "家庭", setOf(id)))
        assertThrows(IllegalArgumentException::class.java) { validateRegistryDevice(CloudDevice(id, "手机", -1)) }
        assertThrows(IllegalArgumentException::class.java) { validateRegistryDevice(CloudDevice(id, "设备\n", 10)) }
        assertThrows(IllegalArgumentException::class.java) {
            validateRegistryCollection(CloudCollection(id, "照片", setOf("../unknown")))
        }
    }

    @Test fun contentReadLimitAppliesEvenWithoutContentLength() {
        val limit = 64 * 1024
        val full = ByteArray(limit) { 42 }
        assertArrayEquals(full, registryReadLimited(full.inputStream(), limit))
        assertThrows(CloudRegistryFailure::class.java) {
            registryReadLimited((full + byteArrayOf(1)).inputStream(), limit)
        }
    }
}
