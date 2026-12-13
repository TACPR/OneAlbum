package com.onealbum.app.data

import android.net.Uri

data class MediaItem(
    val id: Long,
    val uri: Uri,
    val name: String,
    val mimeType: String,
    val size: Long,
    val dateTaken: Long,
    val dateModifiedSeconds: Long,
    val relativePath: String,
    val isVideo: Boolean,
    val width: Int = 0,
    val height: Int = 0,
    val durationMs: Long = 0,
    val orientation: Int = 0,
    val bucketId: Long = 0,
    val bucketName: String = "",
    val volumeName: String = "external_primary"
) {
    val key: String get() = "${if (isVideo) "v" else "i"}:$id"
    val folderKey: String
        get() = "$volumeName|${relativePath.ifBlank { "bucket:$bucketId:$bucketName" }}"
}

data class DeviceFolder(
    val key: String,
    val name: String,
    val path: String,
    val volumeName: String,
    val itemCount: Int,
    val cover: MediaItem?,
    val visible: Boolean,
    val backupEnabled: Boolean,
    val backedUpCount: Int = 0
)

data class GalleryItem(
    val media: MediaItem,
    val favorite: Boolean = false,
    val archived: Boolean = false,
    val trashedAt: Long? = null
) {
    val key: String get() = media.key
}

data class Album(
    val id: Long,
    val name: String,
    val createdAt: Long,
    val mediaKeys: Set<String> = emptySet()
)
