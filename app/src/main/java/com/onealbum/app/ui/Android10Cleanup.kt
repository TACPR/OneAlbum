package com.onealbum.app.ui

import android.app.RecoverableSecurityException
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.provider.MediaStore
import com.onealbum.app.auth.OneDriveAuth
import com.onealbum.app.backup.BackupRecord
import com.onealbum.app.backup.BackupStore
import com.onealbum.app.backup.verifyForLocalCleanup
import com.onealbum.app.data.MediaItem
import com.onealbum.app.data.MediaRepository
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class CleanupCandidate(val item: MediaItem, val record: BackupRecord)
internal class CleanupAuthorizationRequired(val sender: IntentSender) : Exception()

internal suspend fun deleteConfirmedAndroid10Item(
    context: Context,
    repository: MediaRepository,
    auth: OneDriveAuth,
    candidate: CleanupCandidate,
    isFresh: () -> Boolean
): Boolean {
    val (item, confirmedRecord) = candidate
    val account = confirmedRecord.accountKey
    val uri = repository.mediaStoreUri(item)
    return deleteAfterCleanupVerification(isFresh, verify = {
        val current = BackupStore(context).use { it.recordFor(item, account) }
        current != null &&
            current.verification == confirmedRecord.verification &&
            auth.signedInId() == account &&
            repository.isCurrent(uri, item) &&
            verifyForLocalCleanup(context, item, current) &&
            repository.isCurrent(uri, item) &&
            auth.signedInId() == account
    }) { deleteMediaStoreItem(context, uri, item) }
}

internal suspend fun deleteAfterCleanupVerification(
    isFresh: () -> Boolean,
    verify: suspend () -> Boolean,
    delete: () -> Int
): Boolean {
    if (!isFresh() || !verify()) return false
    currentCoroutineContext().ensureActive()
    return isFresh() && delete() == 1
}

private fun deleteMediaStoreItem(context: Context, uri: Uri, item: MediaItem): Int = try {
    context.contentResolver.delete(
        uri,
        "${MediaStore.MediaColumns.SIZE} = ? AND ${MediaStore.MediaColumns.DATE_MODIFIED} = ?",
        arrayOf(item.size.toString(), item.dateModifiedSeconds.toString())
    )
} catch (error: RecoverableSecurityException) {
    throw CleanupAuthorizationRequired(error.userAction.actionIntent.intentSender)
}
