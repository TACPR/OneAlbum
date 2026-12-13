package com.onealbum.app.backup

import java.net.URL
import java.security.MessageDigest

internal fun isGraphEndpoint(url: URL): Boolean =
    url.protocol == "https" && url.host.equals("graph.microsoft.com", ignoreCase = true) &&
        url.port in listOf(-1, 443) && url.userInfo == null && url.path.startsWith("/v1.0/")

internal data class RemoteBackupVersion(
    val id: String,
    val name: String,
    val size: Long,
    val isFile: Boolean,
    val drive: String?,
    val parent: String?,
    val tag: String
) {
    fun matches(id: String, name: String, size: Long, drive: String, parent: String): Boolean =
        this.id == id && this.name.equals(name, true) && this.size == size &&
            isFile && this.drive == drive && this.parent == parent && tag.isNotBlank()
}

internal fun backupRemoteName(
    modified: Long, isVideo: Boolean, mediaId: Long, name: String, sourceUri: String, sha256: String
): String {
    val identity = MessageDigest.getInstance("SHA-256").digest("$sourceUri:$sha256".toByteArray())
        .take(20).joinToString("") { "%02x".format(it) }
    val cleanName = name.replace(Regex("[\\\\/:*?\"<>|#%\\p{Cntrl}]"), "_").trim().trimEnd('.')
    val dot = cleanName.lastIndexOf('.')
    val extension = if (dot in 1 until cleanName.lastIndex && cleanName.length - dot <= 12) cleanName.substring(dot) else ""
    val stem = cleanName.removeSuffix(extension).take(100).trimEnd { it.isHighSurrogate() }.ifBlank { "media" }
    return "${modified}_${if (isVideo) "v" else "i"}_${mediaId}_${identity}_$stem$extension"
}

internal fun safeRestoreRelativePath(path: String, isVideo: Boolean): String {
    val normalized = path.replace('\\', '/').trimStart('/')
    if (normalized.isBlank()) return ""
    val clean = if (normalized.endsWith('/')) normalized else "$normalized/"
    if (clean.split('/').any { it == ".." }) return ""
    val allowed = if (isVideo) listOf("DCIM/", "Movies/", "Pictures/")
    else listOf("DCIM/", "Pictures/")
    return clean.takeIf { value -> allowed.any { value.startsWith(it, ignoreCase = true) } }.orEmpty()
}

internal fun effectiveBackupStatus(
    recordStatus: BackupStatus?,
    recordModifiedSeconds: Long?,
    mediaModifiedSeconds: Long
): BackupStatus = if (recordModifiedSeconds == mediaModifiedSeconds) {
    recordStatus ?: BackupStatus.NOT_BACKED_UP
} else BackupStatus.NOT_BACKED_UP
