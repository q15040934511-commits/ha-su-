package com.xpanmode.app.prototype

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.io.File
import java.io.FileInputStream
import java.io.IOException

/**
 * Publishes a finalized JPEG or DNG photo into Pictures/Hassle Kam.
 *
 * The source file is retained by the caller and is not deleted here, so a
 * failed media-library copy can be retried without losing the captured photo.
 */
object PhotoMediaStorePublisher {
    @Throws(IOException::class)
    fun publish(
        context: Context,
        sourceFile: File,
        displayName: String = sourceFile.name
    ): Uri {
        require(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "This publisher requires Android 10 or later."
        }
        require(sourceFile.isFile && sourceFile.length() > 0L) {
            "The source photo does not exist or is empty."
        }

        val extension = sourceFile.extension.lowercase()
        val mimeType = when (extension) {
            "jpg", "jpeg" -> "image/jpeg"
            "dng" -> "image/x-adobe-dng"
            else -> throw IOException("Unsupported photo extension: $extension")
        }
        val safeName = if (displayName.substringAfterLast('.', "").isNotBlank()) {
            displayName
        } else {
            "$displayName.$extension"
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Hassle Kam")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("MediaStore could not create the photo entry.")

        try {
            val output = resolver.openOutputStream(uri, "w")
                ?: throw IOException("MediaStore could not open the photo output stream.")
            output.use { target ->
                FileInputStream(sourceFile).use { input ->
                    input.copyTo(target)
                }
            }

            val publishedValues = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            val updated = resolver.update(uri, publishedValues, null, null)
            if (updated <= 0) {
                throw IOException("MediaStore could not finalize the photo entry.")
            }
            return uri
        } catch (t: Throwable) {
            try { resolver.delete(uri, null, null) } catch (_: Exception) {}
            throw IOException("Unable to publish the photo to the media library.", t)
        }
    }
}
