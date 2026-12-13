package com.onealbum.app.edit

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.os.Build
import android.provider.MediaStore
import com.onealbum.app.R
import com.onealbum.app.data.MediaItem
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object PhotoEditor {
    suspend fun rotateAndSaveCopy(context: Context, media: MediaItem): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            require(!media.isVideo) { context.getString(R.string.gallery_no_video_rotate) }
            val bitmap = decodeSampled(context, media, 4096)
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(90f) }, true)
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "edited_${System.currentTimeMillis()}_${media.name.substringBeforeLast('.')}" + ".jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= 29) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/OneAlbum")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: error(context.getString(R.string.gallery_edit_create_failed))
            try {
                context.contentResolver.openOutputStream(uri)?.use { output ->
                    check(rotated.compress(Bitmap.CompressFormat.JPEG, 94, output)) { context.getString(R.string.gallery_edit_encode_failed) }
                } ?: error(context.getString(R.string.gallery_edit_write_failed))
                if (Build.VERSION.SDK_INT >= 29) {
                    values.clear(); values.put(MediaStore.Images.Media.IS_PENDING, 0)
                    context.contentResolver.update(uri, values, null, null)
                }
            } catch (error: Exception) {
                context.contentResolver.delete(uri, null, null)
                throw error
            } finally {
                if (rotated !== bitmap) rotated.recycle()
                bitmap.recycle()
            }
        }
    }

    private fun decodeSampled(context: Context, media: MediaItem, maxSide: Int): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(media.uri).use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (bounds.outWidth / sample > maxSide || bounds.outHeight / sample > maxSide) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return context.contentResolver.openInputStream(media.uri).useInput(context) {
            BitmapFactory.decodeStream(it, null, options) ?: error(context.getString(R.string.gallery_edit_decode_failed, media.name))
        }
    }

    private inline fun <T> InputStream?.useInput(context: Context, block: (InputStream) -> T): T {
        val stream = this ?: error(context.getString(R.string.gallery_edit_read_failed))
        return stream.use(block)
    }
}
