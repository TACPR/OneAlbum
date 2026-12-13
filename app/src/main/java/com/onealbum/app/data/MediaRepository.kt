package com.onealbum.app.data

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MediaRepository(private val context: Context) {
    fun mediaStoreUri(item: MediaItem): android.net.Uri {
        val collection = if (item.isVideo) {
            MediaStore.Video.Media.getContentUri(item.volumeName)
        } else {
            MediaStore.Images.Media.getContentUri(item.volumeName)
        }
        return ContentUris.withAppendedId(collection, item.id)
    }

    fun isCurrent(uri: android.net.Uri, item: MediaItem): Boolean {
        val fields = arrayOf(MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED)
        return context.contentResolver.query(uri, fields, null, null, null)?.use {
            it.moveToFirst() && it.getLong(0) == item.size && it.getLong(1) == item.dateModifiedSeconds
        } == true
    }

    fun isMissing(uri: android.net.Uri): Boolean =
        context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)
            ?.use { !it.moveToFirst() } == true

    suspend fun loadAll(limit: Int? = null): List<MediaItem> = withContext(Dispatchers.IO) {
        val collection = MediaStore.Files.getContentUri("external")
        val projection = buildList {
            add(MediaStore.Files.FileColumns._ID)
            add(MediaStore.Files.FileColumns.MEDIA_TYPE)
            add(MediaStore.MediaColumns.DISPLAY_NAME)
            add(MediaStore.MediaColumns.MIME_TYPE)
            add(MediaStore.MediaColumns.SIZE)
            add(MediaStore.Images.Media.DATE_TAKEN)
            add(MediaStore.MediaColumns.DATE_MODIFIED)
            add(MediaStore.MediaColumns.WIDTH)
            add(MediaStore.MediaColumns.HEIGHT)
            add(MediaStore.Video.VideoColumns.DURATION)
            add(MediaStore.Images.ImageColumns.BUCKET_ID)
            add(MediaStore.Images.ImageColumns.BUCKET_DISPLAY_NAME)
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                add(MediaStore.MediaColumns.RELATIVE_PATH)
                add(MediaStore.MediaColumns.VOLUME_NAME)
            }
        }.toTypedArray()
        val selection = buildString {
            append("(${MediaStore.Files.FileColumns.MEDIA_TYPE}=? OR ")
            append("${MediaStore.Files.FileColumns.MEDIA_TYPE}=?)")
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                append(" AND ${MediaStore.MediaColumns.IS_PENDING}=0")
            }
        }
        val args = arrayOf(
            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
            MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString()
        )
        val sort = "${MediaStore.Images.Media.DATE_TAKEN} DESC, ${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
        val items = mutableListOf<MediaItem>()
        context.contentResolver.query(collection, projection, selection, args, sort)?.use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
            val typeColumn = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
            val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val mimeColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
            val sizeColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            val takenColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
            val modifiedColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
            val pathColumn = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
            val widthColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.WIDTH)
            val heightColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.HEIGHT)
            val durationColumn = cursor.getColumnIndex(MediaStore.Video.VideoColumns.DURATION)
            val bucketIdColumn = cursor.getColumnIndex(MediaStore.Images.ImageColumns.BUCKET_ID)
            val bucketNameColumn = cursor.getColumnIndex(MediaStore.Images.ImageColumns.BUCKET_DISPLAY_NAME)
            val volumeColumn = cursor.getColumnIndex(MediaStore.MediaColumns.VOLUME_NAME)
            while (cursor.moveToNext() && (limit == null || items.size < limit)) {
                val id = cursor.getLong(idColumn)
                val type = cursor.getInt(typeColumn)
                items += MediaItem(
                    id = id,
                    uri = ContentUris.withAppendedId(collection, id),
                    name = cursor.getString(nameColumn) ?: "media_$id",
                    mimeType = cursor.getString(mimeColumn) ?: "application/octet-stream",
                    size = cursor.getLong(sizeColumn),
                    dateTaken = cursor.getLong(takenColumn),
                    dateModifiedSeconds = cursor.getLong(modifiedColumn),
                    relativePath = if (pathColumn >= 0) cursor.getString(pathColumn).orEmpty() else "",
                    isVideo = type == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO,
                    width = cursor.getInt(widthColumn),
                    height = cursor.getInt(heightColumn),
                    durationMs = if (durationColumn >= 0) cursor.getLong(durationColumn) else 0,
                    bucketId = if (bucketIdColumn >= 0) cursor.getLong(bucketIdColumn) else 0,
                    bucketName = if (bucketNameColumn >= 0) cursor.getString(bucketNameColumn).orEmpty() else "",
                    volumeName = if (volumeColumn >= 0) cursor.getString(volumeColumn).orEmpty().ifBlank { "external_primary" }
                    else "external_primary"
                )
            }
        }
        items
    }
}
