package com.onealbum.app.backup

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.onealbum.app.auth.OneDriveAuth
import com.onealbum.app.data.MediaRepository
import com.onealbum.app.data.FolderPreferences
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class BackupWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) { uploadMutex.withLock { backup() } }

    private suspend fun backup(): Result {
        return try {
            val auth = OneDriveAuth(applicationContext)
            val sessions = EncryptedUploadSessions(applicationContext)
            sessions.retainAccount(auth.signedInId())
            val session = auth.session()
            val accountKey = session.accountId
            suspend fun checkAccount() {
                val active = auth.signedInId()
                if (active != accountKey) {
                    sessions.retainAccount(active)
                    error("当前 OneDrive 账号已变化")
                }
            }
            val graph = GraphClient(applicationContext, session.accessToken, accountKey)
            val preferences = BackupPreferences(applicationContext)
            checkAccount()
            val destination = graph.ensureDefaultDestination(accountKey).also(preferences::saveDestination)
            val store = BackupStore(applicationContext)
            val folderPreferences = FolderPreferences(applicationContext)

            val media = MediaRepository(applicationContext).loadAll()
            val records = store.records(accountKey)
            val allPending = media
                .asSequence()
                .filter { folderPreferences.isBackupEnabled(it.folderKey) }
                .filterNot { item ->
                    val record = records[item.key] ?: return@filterNot false
                    val evidence = record.verification ?: return@filterNot false
                    evidence.driveId == destination.driveId && evidence.parentId == destination.folderId &&
                        evidence.matches(item, record)
                }
                .toList()
            val scope = UploadScope(accountKey, destination.driveId, destination.folderId)
            val pendingSlots = buildSet {
                allPending.forEach {
                    val uri = it.uri.toString()
                    add(uploadSlot(uri))
                    add(uploadSlot(uri, sidecar = true))
                }
            }
            sessions.retainScope(scope, pendingSlots)
            val pending = allPending.take(25)
            pending.forEachIndexed { index, item ->
                currentCoroutineContext().ensureActive()
                checkAccount()
                store.markBackingUp(item, accountKey, destination.folderId, "uploading")
                setProgress(workDataOf("current" to item.name, "done" to index + 1, "total" to allPending.size))
                try {
                    val uploaded = graph.upload(item, destination)
                    currentCoroutineContext().ensureActive()
                    checkAccount()
                    store.markVerified(item, uploaded)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    store.markFailed(
                        item, accountKey, destination.folderId,
                        error.backupMessage()
                    )
                    throw error
                }
            }
            if (allPending.size > pending.size) Result.retry()
            else Result.success(workDataOf("uploaded" to pending.size))
        } catch (error: CancellationException) {
            throw error
        } catch (security: SecurityException) {
            Result.failure(workDataOf("error" to "没有照片读取权限"))
        } catch (error: Exception) {
            if (runAttemptCount < 3) Result.retry()
            else Result.failure(workDataOf("error" to error.backupMessage()))
        }
    }

    private companion object {
        val uploadMutex = Mutex()
    }

    private fun Exception.backupMessage(): String = when (this) {
        is IOException -> "OneDrive 连接或文件读取失败"
        is SecurityException -> "没有照片读取权限"
        is IllegalStateException -> message ?: "备份失败"
        else -> "备份失败"
    }
}
