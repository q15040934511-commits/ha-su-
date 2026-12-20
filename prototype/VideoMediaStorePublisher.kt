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
 * Publishes a finalized MP4 file to Movies/Hassle Kam through MediaStore.
 *
 * Call only after VideoRecorder.stop() succeeds and its muxer has been released.
 * This class does not publish incomplete / temporary recordings.
 */
object VideoMediaStorePublisher {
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
            "The source MP4 does not exist or is empty."
        }

        val safeName = if (displayName.endsWith(".mp4", ignoreCase = true)) {
            displayName
        } else {
            "$displayName.mp4"
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/Hassle Kam")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("MediaStore could not create the video entry.")

        try {
            val output = resolver.openOutputStream(uri, "w")
                ?: throw IOException("MediaStore could not open the output stream.")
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
                throw IOException("MediaStore could not finalize the video entry.")
            }
            return uri
        } catch (t: Throwable) {
            try { resolver.delete(uri, null, null) } catch (_: Exception) {}
            throw IOException("Unable to publish MP4 to the media library.", t)
        }
    }
}
