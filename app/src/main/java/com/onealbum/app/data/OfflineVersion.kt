package com.onealbum.app.data

import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

internal data class OfflineVersion(
    val accountId: String,
    val driveId: String,
    val itemId: String,
    val parentId: String,
    val eTag: String,
    val size: Long
) {
    init {
        require(accountId.isNotBlank() && driveId.isNotBlank() && itemId.isNotBlank() &&
            parentId.isNotBlank() && eTag.isNotBlank() && size > 0)
    }

    val key: String get() = offlineHash(
        listOf(accountId, driveId, itemId, parentId, eTag, size.toString()).joinToString("") { "${it.length}:$it" }
    )
}

internal data class OfflineOriginal(val version: OfflineVersion, val downloadUrl: String)

internal open class OfflineDownloadFailure(message: String) : IllegalStateException(message)

internal class OfflineVersionChanged : OfflineDownloadFailure("云端原文件已变化，请刷新后重新选择")

internal class OfflineHttpFailure(val status: Int, operation: String) :
    OfflineDownloadFailure("$operation 失败（HTTP $status）") {
    val retryable: Boolean get() = status in listOf(408, 425, 429) || status in 500..599
}

internal fun offlineHttpFailure(status: Int, operation: String) = OfflineHttpFailure(status, operation)

internal fun offlineHash(value: String): String =
    MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

internal fun requireOfflineDownload(condition: Boolean, message: String) {
    if (!condition) throw OfflineDownloadFailure(message)
}

internal suspend fun writeVerifiedOriginal(
    expected: OfflineVersion,
    output: OutputStream,
    current: suspend () -> OfflineOriginal,
    fallbackAddress: suspend () -> String = { "" },
    open: (String) -> InputStream
) {
    val before = current()
    requireOfflineDownload(before.version == expected, "云端原文件已变化，请刷新后重新选择")
    val address = before.downloadUrl.ifBlank { fallbackAddress() }
    requireOfflineDownload(address.isNotBlank(), "未取得原文件下载地址")
    open(address).use { input ->
        var remaining = expected.size
        val buffer = ByteArray(256 * 1024)
        while (remaining > 0) {
            val count = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
            requireOfflineDownload(count > 0, "原文件下载不完整")
            output.write(buffer, 0, count)
            remaining -= count
        }
        requireOfflineDownload(input.read() == -1, "原文件大小已变化")
    }
    requireOfflineDownload(current().version == expected, "下载期间云端原文件已变化，请刷新后重新选择")
}
