package com.onealbum.app.ui

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class Android10CleanupTest {
    @Test
    fun authorizedRetryRevalidatesAndKeepsChangedOriginal() {
        val permissionRequired = SecurityException()
        var verifications = 0
        var deletionAttempts = 0
        val verify: suspend () -> Boolean = { ++verifications == 1 }
        val delete: () -> Int = {
            deletionAttempts++
            throw permissionRequired
        }
        assertSame(permissionRequired, assertThrows(SecurityException::class.java) {
            runBlocking { deleteAfterCleanupVerification({ true }, verify, delete) }
        })
        assertFalse(runBlocking { deleteAfterCleanupVerification({ true }, verify, delete) })
        assertEquals(2, verifications)
        assertEquals(1, deletionAttempts)
    }

    @Test
    fun confirmationExpiringDuringVerificationPreventsDelete() = runBlocking {
        var fresh = true
        val removed = deleteAfterCleanupVerification({ fresh }, {
            fresh = false
            true
        }) { error("Must preserve the original") }
        assertFalse(removed)
    }

    @Test
    fun reportsSuccessOnlyWhenExactlyOneVerifiedRowIsDeleted() = runBlocking {
        assertTrue(deleteAfterCleanupVerification({ true }, { true }) { 1 })
        assertFalse(deleteAfterCleanupVerification({ true }, { true }) { 0 })
    }
}
