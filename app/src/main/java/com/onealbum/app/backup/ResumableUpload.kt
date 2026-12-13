package com.onealbum.app.backup

import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

internal data class UploadScope(val accountId: String, val driveId: String, val deviceFolderId: String)

internal data class UploadBinding(
    val scope: UploadScope,
    val slot: String,
    val parentId: String,
    val path: List<String>,
    val size: Long,
    val sourceSha256: String
) {
    val fingerprint: String
        get() = uploadFingerprint(scope.accountId, scope.driveId, scope.deviceFolderId,
            slot, parentId, size.toString(), sourceSha256, *path.toTypedArray())
}

internal fun uploadFingerprint(vararg parts: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for (part in parts) {
        val bytes = part.toByteArray(Charsets.UTF_8)
        digest.update("${bytes.size}:".toByteArray(Charsets.US_ASCII))
        digest.update(bytes)
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

internal fun uploadSlot(uri: String, sidecar: Boolean = false) =
    uploadFingerprint(uri, if (sidecar) "metadata" else "media")

internal interface UploadSessionRecords {
    fun load(binding: UploadBinding): String?
    fun save(binding: UploadBinding, url: String)
    fun remove(binding: UploadBinding)
}

internal enum class UploadSessionProblem { EXPIRED, RANGE_REJECTED }

internal class UploadSessionFailure(val problem: UploadSessionProblem) : IOException("OneDrive 上传会话不可用")

internal sealed interface ChunkResult {
    data class Pending(val ranges: List<String>) : ChunkResult
    data class Complete(val itemId: String) : ChunkResult
}

internal const val UPLOAD_ALIGNMENT = 320 * 1024
private const val CHUNK_SIZE = 16 * UPLOAD_ALIGNMENT

internal class ResumableUpload(
    private val records: UploadSessionRecords,
    private val query: (String) -> List<String>,
    private val put: (String, Long, ByteArray, Int) -> ChunkResult
) {
    fun upload(
        binding: UploadBinding,
        open: () -> InputStream,
        recover: () -> String?,
        create: () -> String
    ): String {
        val saved = records.load(binding)
        recover()?.let {
            records.remove(binding)
            return it
        }
        if (saved != null) {
            try {
                return send(binding, saved, query(saved), open)
            } catch (error: UploadSessionFailure) {
                if (error.problem != UploadSessionProblem.EXPIRED) throw error
                records.remove(binding)
                // A previous final PUT may have committed even if its response was lost.
                recover()?.let { return it }
            }
        }
        val url = create()
        records.save(binding, url)
        return try {
            send(binding, url, listOf("0-"), open)
        } catch (error: UploadSessionFailure) {
            if (error.problem != UploadSessionProblem.EXPIRED) throw error
            records.remove(binding)
            recover() ?: throw error
        }
    }

    private fun send(binding: UploadBinding, url: String, initial: List<String>, open: () -> InputStream): String {
        val buffer = ByteArray(CHUNK_SIZE)
        var expected = missingRange(initial, binding.size)
        var queriedAfterRejection = false
        var input = open()
        var position = 0L
        try {
            while (true) {
                val start = expected.first
                val count = minOf(buffer.size.toLong(), expected.last - start + 1).toInt()
                check(start + count == binding.size || count % UPLOAD_ALIGNMENT == 0) {
                    "OneDrive 返回未对齐的上传范围"
                }
                if (position > start) {
                    input.close()
                    input = open()
                    position = 0
                }
                var remaining = start - position
                while (remaining > 0) {
                    val skipped = input.skip(remaining)
                    if (skipped > 0) remaining -= skipped
                    else {
                        if (input.read() == -1) throw IOException("备份源大小已变化")
                        remaining--
                    }
                }
                var filled = 0
                while (filled < count) {
                    val read = input.read(buffer, filled, count - filled)
                    if (read <= 0) throw IOException("备份源大小已变化")
                    filled += read
                }
                position = start + count
                if (position == binding.size && input.read() != -1) throw IOException("备份源大小已变化")

                val result = try {
                    put(url, start, buffer, count)
                } catch (error: UploadSessionFailure) {
                    if (error.problem != UploadSessionProblem.RANGE_REJECTED || queriedAfterRejection) throw error
                    queriedAfterRejection = true
                    expected = missingRange(query(url), binding.size)
                    continue
                }
                when (result) {
                    is ChunkResult.Complete -> {
                        records.remove(binding)
                        return result.itemId
                    }
                    is ChunkResult.Pending -> {
                        expected = missingRange(result.ranges, binding.size)
                        check(expected.first >= position) { "OneDrive 上传进度未前进" }
                        queriedAfterRejection = false
                    }
                }
            }
        } finally {
            input.close()
        }
    }
}

internal fun missingRange(ranges: List<String>, size: Long): LongRange {
    check(size > 0) { "上传文件大小无效" }
    val parsed = ranges.map { value ->
        val pieces = value.split('-', limit = 2)
        val start = pieces.getOrNull(0)?.toLongOrNull()
        val end = pieces.getOrNull(1)?.let { if (it.isEmpty()) size - 1 else it.toLongOrNull() }
        check(start != null && end != null && start in 0 until size && end in start until size) {
            "OneDrive 返回无效的上传范围"
        }
        start..end
    }
    return parsed.minByOrNull { it.first } ?: error("OneDrive 未返回缺失的上传范围")
}
