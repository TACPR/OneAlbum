package com.onealbum.app.data

import android.content.Context
import android.os.SystemClock
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import com.microsoft.identity.client.exception.MsalUiRequiredException
import com.onealbum.app.auth.OneDriveAuth
import com.onealbum.app.backup.CloudMedia
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

internal data class OfflineDownloadTask(
    val key: String,
    val itemId: String,
    val state: WorkInfo.State,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val error: String?
)

internal class OfflineDownloadQueue(context: Context) {
    private val manager = WorkManager.getInstance(context)

    fun observe(accountId: String): Flow<List<OfflineDownloadTask>> =
        manager.getWorkInfosByTagFlow(accountTag(accountId)).map { works ->
            works.mapNotNull { work ->
                val key = work.tags.value("version") ?: return@mapNotNull null
                val item = work.tags.value("item") ?: return@mapNotNull null
                val total = work.tags.value("size")?.toLongOrNull() ?: return@mapNotNull null
                val newest = work.tags.value("created")?.toLongOrNull() ?: return@mapNotNull null
                newest to OfflineDownloadTask(
                    key, item, work.state,
                    if (work.state == WorkInfo.State.SUCCEEDED) total else work.progress.getLong("bytes", 0L),
                    total, work.outputData.getString("error")
                )
            }.groupBy { it.second.key }.values.map { versions ->
                versions.maxWith(compareBy({ !it.second.state.isFinished }, { it.first })).second
            }
        }

    suspend fun enqueue(accountId: String, items: List<CloudMedia>) {
        val requests = items.map { item ->
            val version = OfflineVersion(
                accountId, item.driveId.orEmpty(), item.id, item.parentId.orEmpty(), item.eTag.orEmpty(), item.size
            )
            val request = OneTimeWorkRequestBuilder<OfflineDownloadWorker>()
                .setInputData(OfflineDownloadInput(item, version).encode())
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag(accountTag(accountId))
                .addTag(tag("version", version.key))
                .addTag(tag("item", version.itemId))
                .addTag(tag("size", version.size.toString()))
                .addTag(tag("created", System.currentTimeMillis().toString()))
                .build()
            version.key to request
        }.distinctBy { it.first }
        for ((key, request) in requests) {
            manager.enqueueUniqueWork("onealbum-offline-$key", ExistingWorkPolicy.KEEP, request).await()
        }
    }
}

class OfflineDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val (item, version) = OfflineDownloadInput.decode(inputData)
            val auth = OneDriveAuth(applicationContext)
            requireOfflineDownload(auth.signedInId() == version.accountId, "请使用原 OneDrive 账号重试")
            var lastPublish = 0L
            var report = -1L
            OfflineCloudLibrary(applicationContext).download(item, version, OfflineVersionReader(auth)) { bytes ->
                val now = SystemClock.elapsedRealtime()
                if (report < 0 || bytes < report || bytes == version.size || now - lastPublish >= 750L) {
                    setProgress(workDataOf("bytes" to bytes))
                    lastPublish = now
                    report = bytes
                }
            }
            Result.success()
        } catch (error: CancellationException) {
            throw error
        } catch (error: OfflineHttpFailure) {
            if (error.retryable) Result.retry() else failure(error.message.orEmpty())
        } catch (error: OfflineDownloadFailure) {
            failure(error.message.orEmpty())
        } catch (_: MsalUiRequiredException) {
            failure("请重新登录 OneDrive")
        } catch (_: IOException) {
            Result.retry()
        } catch (_: Exception) {
            failure("离线保存失败，请重试")
        }
    }

    private fun failure(message: String): Result = Result.failure(workDataOf("error" to message))
}

private data class OfflineDownloadInput(val item: CloudMedia, val version: OfflineVersion) {
    fun encode(): Data = workDataOf(
        "account" to version.accountId, "drive" to version.driveId, "item" to version.itemId,
        "parent" to version.parentId, "eTag" to version.eTag, "size" to version.size,
        "name" to item.name, "displayName" to item.displayName, "mime" to item.mimeType,
        "createdAt" to item.createdAt, "video" to item.isVideo, "device" to item.sourceDeviceId,
        "album" to item.albumPath, "takenAt" to item.photoTakenAt, "fileCreatedAt" to item.fileCreatedAt,
        "modifiedAt" to item.modifiedAt
    )

    companion object {
        fun decode(data: Data): OfflineDownloadInput {
            fun required(key: String) = checkNotNull(data.getString(key))
            val version = OfflineVersion(
                required("account"), required("drive"), required("item"), required("parent"),
                required("eTag"), data.getLong("size", 0)
            )
            val item = CloudMedia(
                id = version.itemId, name = required("name"), displayName = required("displayName"),
                size = version.size, mimeType = required("mime"), createdAt = required("createdAt"),
                downloadUrl = "", isVideo = data.getBoolean("video", false),
                sourceDeviceId = data.getString("device"), driveId = version.driveId,
                parentId = version.parentId, eTag = version.eTag, albumPath = data.getString("album"),
                photoTakenAt = data.getString("takenAt"), fileCreatedAt = data.getString("fileCreatedAt"),
                modifiedAt = data.getString("modifiedAt")
            )
            return OfflineDownloadInput(item, version)
        }
    }
}

private fun accountTag(accountId: String) = tag("account", offlineHash(accountId))
private fun tag(field: String, value: String) = "onealbum-offline-$field:$value"

private fun Set<String>.value(field: String): String? {
    val prefix = tag(field, "")
    return firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)
}
