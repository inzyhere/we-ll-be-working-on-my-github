package com.inzyhere.universalvideoextractor

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import java.io.File

/**
 * Publishes a file explicitly shared by the user from another app.
 * The temporary content:// grant is consumed by MainActivity and copied into
 * Vidzap's private cache before this worker is queued.
 */
class SharedMediaImportWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val sourcePath = inputData.getString(KEY_SOURCE_PATH) ?: return Result.failure()
        val mimeType = inputData.getString(KEY_MIME_TYPE) ?: "application/octet-stream"
        val displayName = inputData.getString(KEY_DISPLAY_NAME) ?: File(sourcePath).name
        val source = File(sourcePath)
        if (!source.isFile || source.length() <= 0L) return Result.failure()

        if (Build.VERSION.SDK_INT < 29) return Result.failure()
        val safeName = displayName.replace(Regex("[\\\\/:*?\"<>|]+"), "_").trim().ifBlank { source.name }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Vidzap")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = applicationContext.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return Result.retry()
        return try {
            resolver.openOutputStream(uri)?.use { output ->
                source.inputStream().use { input -> input.copyTo(output) }
            } ?: throw IllegalStateException("Could not open the Vidzap download destination.")
            val completed = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            resolver.update(uri, completed, null, null)
            source.delete()
            Result.success()
        } catch (_: Exception) {
            resolver.delete(uri, null, null)
            Result.retry()
        }
    }

    companion object {
        const val KEY_SOURCE_PATH = "shared_media_source_path"
        const val KEY_MIME_TYPE = "shared_media_mime_type"
        const val KEY_DISPLAY_NAME = "shared_media_display_name"
    }
}
