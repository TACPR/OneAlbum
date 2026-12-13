package com.onealbum.app.data

import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class OfflineDownloadResponse(
    val status: Int,
    val range: String?,
    val length: Long?,
    val input: InputStream
) : Closeable {
    override fun close() = input.close()
}

internal suspend fun downloadOfflineBytes(
    file: File,
    size: Long,
    open: (Long) -> OfflineDownloadResponse,
    progress: suspend (Long) -> Unit = {}
) {
    if (file.length() > size) RandomAccessFile(file, "rw").use { it.setLength(0) }
    var offset = file.length()
    progress(offset)
    var resetAfter416 = false
    val buffer = ByteArray(256 * 1024)
    while (offset < size) {
        currentCoroutineContext().ensureActive()
        open(offset).use { response ->
            if (response.status == 416 && offset > 0 && !resetAfter416) {
                RandomAccessFile(file, "rw").use { it.setLength(0) }
                offset = 0
                resetAfter416 = true
                progress(offset)
                return@use
            }
            val end = when (response.status) {
                200 -> {
                    requireOfflineDownload(response.length == null || response.length == size, "原文件大小已变化")
                    if (offset > 0) {
                        RandomAccessFile(file, "rw").use { it.setLength(0) }
                        offset = 0
                        progress(offset)
                    }
                    size - 1
                }
                206 -> offlineRangeEnd(response.range, offset, size).also {
                    requireOfflineDownload(response.length == null || response.length == it - offset + 1,
                        "原文件分片长度无效")
                }
                else -> throw offlineHttpFailure(response.status, "原文件下载")
            }
            val start = offset
            RandomAccessFile(file, "rw").use { output ->
                requireOfflineDownload(output.length() == offset, "本地离线分片已变化")
                output.seek(offset)
                try {
                    while (offset <= end) {
                        currentCoroutineContext().ensureActive()
                        val count = response.input.read(buffer, 0, minOf(buffer.size.toLong(), end - offset + 1).toInt())
                        if (count <= 0) throw EOFException("原文件下载中断")
                        if (offset + count - 1 == end && response.input.read() != -1) {
                            output.setLength(start)
                            throw OfflineDownloadFailure("原文件响应超过声明大小")
                        }
                        output.write(buffer, 0, count)
                        offset += count
                        progress(offset)
                    }
                } finally {
                    output.fd.sync()
                }
            }
        }
    }
}

internal fun offlineRangeEnd(header: String?, start: Long, size: Long): Long {
    val range = header?.let { Regex("bytes (\\d+)-(\\d+)/(\\d+)").matchEntire(it) }
    val first = range?.groupValues?.get(1)?.toLongOrNull()
    val last = range?.groupValues?.get(2)?.toLongOrNull()
    val total = range?.groupValues?.get(3)?.toLongOrNull()
    requireOfflineDownload(first == start && last != null && last in start until size && total == size,
        "原文件分片范围无效")
    return checkNotNull(last)
}

internal fun openOfflineOriginal(address: String, offset: Long): OfflineDownloadResponse {
    var url = try {
        URL(address)
    } catch (_: IOException) {
        throw OfflineDownloadFailure("原文件下载地址无效")
    }
    repeat(6) {
        requireOfflineDownload(url.protocol == "https" && url.userInfo == null && url.host.isNotBlank(),
            "原文件下载地址无效")
        val connection = (url.openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 30_000
            readTimeout = 30_000
            setRequestProperty("Accept-Encoding", "identity")
            if (offset > 0) setRequestProperty("Range", "bytes=$offset-")
        }
        try {
            val status = connection.responseCode
            if (status == 416) {
                connection.disconnect()
                return OfflineDownloadResponse(status, null, null, ByteArray(0).inputStream())
            }
            if (status == 200 || status == 206) {
                val encoding = connection.getHeaderField("Content-Encoding")
                requireOfflineDownload(encoding == null || encoding.equals("identity", true), "原文件编码不支持续传")
                val input = object : FilterInputStream(connection.inputStream) {
                    override fun close() {
                        try { super.close() } finally { connection.disconnect() }
                    }
                }
                return OfflineDownloadResponse(
                    status, connection.getHeaderField("Content-Range"),
                    connection.getHeaderField("Content-Length")?.toLongOrNull(), input
                )
            }
            if (status !in listOf(301, 302, 303, 307, 308)) throw offlineHttpFailure(status, "原文件下载")
            val location = connection.getHeaderField("Location")
                ?: throw OfflineDownloadFailure("原文件下载跳转无效")
            url = URL(url, location)
        } catch (_: IOException) {
            connection.disconnect()
            throw IOException("原文件下载连接中断")
        } catch (error: Exception) {
            connection.disconnect()
            throw error
        }
        connection.disconnect()
    }
    throw OfflineDownloadFailure("原文件下载跳转次数过多")
}
