package com.onealbum.app.backup

import android.content.Context
import com.onealbum.app.auth.OneDriveAuth
import com.onealbum.app.data.MediaItem
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class BackupVerification(
    val accountKey: String,
    val driveId: String,
    val deviceId: String,
    val parentId: String,
    val remoteId: String,
    val eTag: String,
    val sourceUri: String,
    val sourceSize: Long,
    val sha256: String
) {
    internal fun matches(item: MediaItem, record: BackupRecord): Boolean =
        matchesSource(item.uri.toString(), item.size) &&
            record.status == BackupStatus.BACKED_UP && record.mediaKey == item.key &&
            record.modifiedSeconds == item.dateModifiedSeconds &&
            record.accountKey == accountKey && record.destinationId == parentId && record.remoteId == remoteId

    internal fun matchesSource(uri: String, size: Long): Boolean =
        sourceUri == uri && sourceSize == size && sourceSize > 0 &&
            sha256.matches(Regex("[0-9a-f]{64}")) &&
            listOf(accountKey, driveId, deviceId, parentId, remoteId, eTag).none { it.isBlank() }

    internal fun encode(): String = JSONObject()
        .put("account", accountKey).put("drive", driveId).put("device", deviceId)
        .put("parent", parentId).put("remote", remoteId).put("tag", eTag)
        .put("uri", sourceUri).put("size", sourceSize).put("sha256", sha256).toString()

    internal companion object {
        fun decode(value: String?): BackupVerification? {
            if (value.isNullOrBlank()) return null
            return runCatching {
                val json = JSONObject(value)
                BackupVerification(
                    json.getString("account"), json.getString("drive"), json.getString("device"),
                    json.getString("parent"), json.getString("remote"), json.getString("tag"),
                    json.getString("uri"), json.getLong("size"), json.getString("sha256")
                )
            }.getOrNull()
        }
    }
}

internal fun digestSha256(input: InputStream, expectedSize: Long): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(256 * 1024)
    var size = 0L
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        size += read
        check(size <= expectedSize) { "读取内容大小已变化" }
        digest.update(buffer, 0, read)
    }
    check(size == expectedSize) { "读取内容大小不匹配" }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

suspend fun verifyForLocalCleanup(context: Context, item: MediaItem, record: BackupRecord): Boolean =
    withContext(Dispatchers.IO) {
        val evidence = record.verification ?: return@withContext false
        if (!evidence.matches(item, record)) return@withContext false
        try {
            val auth = OneDriveAuth(context.applicationContext)
            val session = auth.session()
            if (session.accountId != evidence.accountKey) return@withContext false
            val graph = GraphClient(context, session.accessToken, session.accountId)
            graph.verifyRecordedBackup(item, evidence) && auth.signedInId() == evidence.accountKey
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            false
        }
    }
