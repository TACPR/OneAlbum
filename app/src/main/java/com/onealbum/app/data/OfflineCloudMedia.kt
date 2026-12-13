package com.onealbum.app.data

import android.content.Context
import android.util.AtomicFile
import com.onealbum.app.backup.CloudMedia
import java.io.File
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

internal data class OfflineCloudMedia(val item: CloudMedia, val file: File, val version: OfflineVersion)

internal class OfflineCloudLibrary(context: Context) {
    private val root = File(context.noBackupFilesDir, "offline-media")

    fun list(accountId: String): List<OfflineCloudMedia> = synchronized(fileLock) {
        accountDirectory(accountId).listFiles().orEmpty()
            .filter { it.extension == "json" }
            .mapNotNull { read(it, accountId) }
            .sortedByDescending { it.item.createdAt }
    }

    suspend fun save(item: CloudMedia, version: OfflineVersion, reader: OfflineVersionReader) {
        download(item, version, reader)
    }

    suspend fun download(
        item: CloudMedia, version: OfflineVersion, reader: OfflineVersionReader, progress: suspend (Long) -> Unit = {}
    ) {
        check(item.id == version.itemId && item.size == version.size)
        val itemKey = offlineHash(version.driveId + "\u0000" + item.id)
        val mutex = itemLocks[(itemKey.hashCode() and Int.MAX_VALUE) % itemLocks.size]
        mutex.withLock {
            val directory = accountDirectory(version.accountId)
            check(directory.isDirectory || directory.mkdirs()) { "无法创建离线目录" }
            val record = File(directory, "$itemKey.json")
            val previous = synchronized(fileLock) { read(record, version.accountId) }
            if (previous?.version == version) {
                progress(version.size)
                return@withLock
            }
            val partial = File(directory, "download-${version.key}.part")
            val final = File(directory, "original-${version.key}.media")
            try {
                val before = reader.read(version)
                if (before.version != version) throw OfflineVersionChanged()
                if (!final.isFile || final.length() != version.size) {
                    val address = before.downloadUrl.ifBlank { reader.downloadAddress(version) }
                    downloadOfflineBytes(partial, version.size, { openOfflineOriginal(address, it) }, progress)
                }
                if (reader.read(version).version != version) throw OfflineVersionChanged()
                currentCoroutineContext().ensureActive()
                synchronized(fileLock) {
                    if (partial.isFile) {
                        if (!partial.renameTo(final)) throw IOException("无法保存离线原文件")
                    }
                    check(final.isFile && final.length() == version.size) { "离线文件大小无效" }
                    writeRecord(record, final, item, version)
                    previous?.file?.takeIf { it != final }?.delete()
                }
            } catch (error: OfflineVersionChanged) {
                partial.delete()
                final.delete()
                throw error
            }
        }
    }

    private fun writeRecord(record: File, file: File, item: CloudMedia, version: OfflineVersion) {
        val metadata = JSONObject()
            .put("file", file.name).put("id", item.id).put("name", item.name)
            .put("displayName", item.displayName).put("size", item.size)
            .put("mimeType", item.mimeType).put("createdAt", item.createdAt)
            .put("isVideo", item.isVideo).put("device", item.sourceDeviceId.orEmpty())
            .put("account", version.accountId).put("drive", version.driveId)
            .put("parent", version.parentId).put("eTag", version.eTag).put("album", item.albumPath.orEmpty())
            .put("photoTakenAt", item.photoTakenAt).put("fileCreatedAt", item.fileCreatedAt).put("modifiedAt", item.modifiedAt)
        val atomic = AtomicFile(record)
        val output = atomic.startWrite()
        try {
            output.write(metadata.toString().toByteArray(Charsets.UTF_8))
            atomic.finishWrite(output)
        } catch (error: Exception) {
            atomic.failWrite(output)
            throw error
        }
    }

    private fun read(record: File, accountId: String): OfflineCloudMedia? = runCatching {
        val data = JSONObject(AtomicFile(record).readFully().decodeToString())
        val fileName = data.getString("file")
        if (!fileName.matches(savedFileName)) return null
        val file = File(record.parentFile, fileName)
        val size = data.getLong("size")
        if (size <= 0 || !file.isFile || file.length() != size) return null
        if (data.optString("account") != accountId) return null
        val version = OfflineVersion(
            accountId, data.getString("drive"), data.getString("id"),
            data.getString("parent"), data.getString("eTag"), size
        )
        OfflineCloudMedia(
            CloudMedia(
                id = data.getString("id"),
                name = data.getString("name"),
                displayName = data.getString("displayName"),
                size = size,
                mimeType = data.getString("mimeType"),
                createdAt = data.getString("createdAt"),
                downloadUrl = "",
                isVideo = data.getBoolean("isVideo"),
                sourceDeviceId = data.optString("device").takeIf(String::isNotBlank),
                driveId = version.driveId,
                parentId = version.parentId,
                eTag = version.eTag,
                albumPath = data.optString("album"),
                photoTakenAt = data.optString("photoTakenAt").takeIf(String::isNotBlank),
                fileCreatedAt = data.optString("fileCreatedAt").takeIf(String::isNotBlank),
                modifiedAt = data.optString("modifiedAt").takeIf(String::isNotBlank)
            ),
            file,
            version
        )
    }.getOrNull()

    private fun accountDirectory(accountId: String) = File(root, offlineHash(accountId))

    private companion object {
        val savedFileName = Regex("original-(?:[0-9]+|[a-f0-9]{64})\\.media")
        val fileLock = Any()
        val itemLocks = List(32) { Mutex() }
    }
}
