package com.inzyhere.universalvideoextractor

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.documentfile.provider.DocumentFile
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.WorkManager
import androidx.work.Data
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val notificationId = id.hashCode()
    private val channelId = "vidzap_downloads"

    override suspend fun doWork(): Result {
        val url = inputData.getString(KEY_URL) ?: return Result.failure()
        val format = inputData.getString(KEY_FORMAT) ?: return Result.failure()
        val title = inputData.getString(KEY_TITLE) ?: "Vidzap download"
        val root = File(applicationContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "vidzap_jobs")
        if (!root.exists()) root.mkdirs()
        val jobDir = File(inputData.getString(KEY_JOB_DIR) ?: File(root, id.toString()).absolutePath).apply { mkdirs() }
        val headersFile = inputData.getString(KEY_HEADERS_FILE)?.let(::File)
        val headersJson = runCatching { headersFile?.takeIf { it.isFile }?.readText() ?: "{}" }.getOrDefault("{}")
        var removeHeadersAfterFinish = false
        val progressFile = File(jobDir, "progress.json")
        val controlFile = File(jobDir, "control")
        controlFile.delete()

        createChannel()
        setForeground(foregroundInfo(title, 0, "Waiting for a download slot"))
        setProgress(jobProgress(0, "Waiting for a download slot"))
        DownloadConcurrency.permits.acquire()
        try {
            // Honour a command sent while this job was waiting for a free slot.
            val queuedCommand = runCatching { controlFile.takeIf { it.exists() }?.readText()?.trim()?.lowercase() }.getOrNull()
            if (queuedCommand == "cancel") {
                removeHeadersAfterFinish = true
                return Result.success(jobResult("cancelled", 0).build())
            }
            if (queuedCommand == "pause") {
                removeHeadersAfterFinish = true
                updateNotification(title, 0, "Paused")
                return Result.success(jobResult("paused", 0).build())
            }
            setForeground(foregroundInfo(title, 0, "Preparing download"))
            setProgress(jobProgress(0, "Preparing download"))
            if (!Python.isStarted()) Python.start(AndroidPlatform(applicationContext))
            val downloader = kotlinx.coroutines.CoroutineScope(currentCoroutineContext()).async(Dispatchers.IO) {
                Python.getInstance().getModule("ytdlp_bridge")
                    .callAttr("download", url, format, jobDir.absolutePath,
                        progressFile.absolutePath, controlFile.absolutePath,
                        applicationContext.applicationInfo.nativeLibraryDir + "/libqjs.so", headersJson).toString()
            }
            while (!downloader.isCompleted) {
                val progress = readProgress(progressFile)
                val percent = progress.optInt("percent", 0).coerceIn(0, 100)
                val speed = progress.optString("speed", "")
                val line = if (speed.isNotBlank()) "$percent% · $speed" else progress.optString("status", "$percent% downloaded")
                setProgress(jobProgress(percent, line))
                setForeground(foregroundInfo(title, percent, line))
                delay(800)
            }
            val json = JSONObject(downloader.await())
            if (json.optBoolean("paused", false)) {
                removeHeadersAfterFinish = true
                val savedPercent = readProgress(progressFile).optInt("percent", 0)
                setProgress(jobProgress(savedPercent, "Paused"))
                updateNotification(title, savedPercent, "Paused")
                return Result.success(jobResult("paused", savedPercent).build())
            }
            if (json.optBoolean("cancelled", false)) {
                removeHeadersAfterFinish = true
                return Result.success(jobResult("cancelled", readProgress(progressFile).optInt("percent", 0)).build())
            }
            if (!json.optBoolean("ok", true)) throw IllegalStateException(json.optString("error", "Download failed"))
            val source = if (json.optBoolean("needs_merge", false)) {
                val video = File(json.getString("video_path"))
                val audio = File(json.getString("audio_path"))
                setProgress(jobProgress(99, "Merging audio and video with FFmpeg"))
                setForeground(foregroundInfo(title, 99, "Merging audio and video"))
                val outputExt = json.optString("output_ext", "mp4")
                val merged = withContext(Dispatchers.IO) { mergeWithFfmpeg(video, audio, outputExt, controlFile) }
                video.delete(); audio.delete()
                merged
            } else File(json.getString("path"))
            val uri = withContext(Dispatchers.IO) { publish(source) }
            if (uri == null) throw IllegalStateException("Download completed but could not be saved to the selected folder.")
            setProgress(jobProgress(100, "Completed"))
            postCompletionNotification(title)
            removeHeadersAfterFinish = true
            return Result.success(jobResult("completed", 100).putString("uri", uri.toString()).build())
        } catch (e: kotlinx.coroutines.CancellationException) {
            removeHeadersAfterFinish = true
            runCatching { controlFile.writeText("cancel") }
            throw e
        } catch (e: Exception) {
            val controlCommand = runCatching { controlFile.takeIf { it.exists() }?.readText()?.trim() }.getOrNull()
            if (controlCommand == "cancel") {
                removeHeadersAfterFinish = true
                return Result.success(jobResult("cancelled", readProgress(progressFile).optInt("percent", 0)).build())
            }
            if (controlCommand == "pause") {
                removeHeadersAfterFinish = true
                val savedPercent = readProgress(progressFile).optInt("percent", 0)
                updateNotification(title, savedPercent, "Paused")
                return Result.success(jobResult("paused", savedPercent).build())
            }
            updateNotification(title, 0, "Download failed")
            return if (runAttemptCount < 3) {
                Result.retry()
            } else {
                removeHeadersAfterFinish = true
                Result.failure(jobResult("failed", 0).putString("error", e.message ?: "Download failed").build())
            }
        } finally {
            DownloadConcurrency.permits.release()
            if (removeHeadersAfterFinish) headersFile?.delete()
        }
    }

    private fun jobProgress(percent: Int, status: String): Data = Data.Builder()
        .putInt("percent", percent).putString("status", status)
        .putString(KEY_URL, inputData.getString(KEY_URL))
        .putString(KEY_FORMAT, inputData.getString(KEY_FORMAT))
        .putString(KEY_TITLE, inputData.getString(KEY_TITLE))
        .putString(KEY_JOB_DIR, inputData.getString(KEY_JOB_DIR))
        .build()

    private fun jobResult(status: String, percent: Int): Data.Builder = Data.Builder()
        .putString("status", status).putInt("percent", percent)
        .putString(KEY_URL, inputData.getString(KEY_URL))
        .putString(KEY_FORMAT, inputData.getString(KEY_FORMAT))
        .putString(KEY_TITLE, inputData.getString(KEY_TITLE))
        .putString(KEY_JOB_DIR, inputData.getString(KEY_JOB_DIR))

    private fun readProgress(file: File): JSONObject = try {
        if (file.exists()) JSONObject(file.readText()) else JSONObject()
    } catch (_: Exception) { JSONObject() }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = applicationContext.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(channelId, "Mobster downloads", NotificationManager.IMPORTANCE_LOW))
            manager.createNotificationChannel(
                NotificationChannel(completedChannelId, "Mobster download complete", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
    }

    private fun postCompletionNotification(title: String) {
        // Never reuse the foreground notification ID: WorkManager removes its
        // foreground notification when this worker returns Result.success().
        val completedId = notificationId xor Int.MIN_VALUE
        val completed = NotificationCompat.Builder(applicationContext, completedChannelId)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText("Download completed and saved")
            .setStyle(NotificationCompat.BigTextStyle().bigText("Your download is ready in the Mobster download folder."))
            .setAutoCancel(true)
            .setOngoing(false)
            .setOnlyAlertOnce(false)
            .setProgress(0, 0, false)
            .build()
        applicationContext.getSystemService(NotificationManager::class.java)
            .notify(completedId, completed)
    }

    private fun notification(title: String, percent: Int, message: String) =
        NotificationCompat.Builder(applicationContext, channelId)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(message)
            .setOnlyAlertOnce(true)
            .setOngoing(percent in 0..99 && message != "Paused")
            .setProgress(100, percent, percent == 0)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Cancel",
                WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)
            )
            .build()

    private fun foregroundInfo(title: String, percent: Int, message: String): ForegroundInfo {
        val n = notification(title, percent, message)
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(notificationId, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else ForegroundInfo(notificationId, n)
    }

    private fun updateNotification(title: String, percent: Int, message: String) {
        applicationContext.getSystemService(NotificationManager::class.java)
            .notify(notificationId, notification(title, percent, message))
    }

    private fun publish(source: File): android.net.Uri? {
        if (Build.VERSION.SDK_INT < 29) return null
        val prefs = applicationContext.getSharedPreferences("vidzap_settings", 0)
        val customTree = prefs.getString("download_tree_uri", null)
        val movies = (prefs.getString("download_location", "Downloads/Vidzap") ?: "").startsWith("Movies/")
        val path = if (movies) Environment.DIRECTORY_MOVIES + "/Vidzap" else Environment.DIRECTORY_DOWNLOADS + "/Vidzap"
        val mime = when (source.extension.lowercase()) {
            "mp4", "m4v" -> "video/mp4"; "webm" -> "video/webm"; "mp3" -> "audio/mpeg"
            "m4a", "aac" -> "audio/mp4"; "mkv" -> "application/x-matroska"; else -> "application/octet-stream"
        }
        if (!customTree.isNullOrBlank()) {
            val tree = DocumentFile.fromTreeUri(applicationContext, android.net.Uri.parse(customTree))
                ?: throw IllegalStateException("The selected download folder is no longer available.")
            if (!tree.canWrite()) throw IllegalStateException("Vidzap cannot write to the selected folder. Choose it again in Settings.")
            val target = tree.createFile(mime, source.name)
                ?: throw IllegalStateException("Could not create the download file in the selected folder.")
            try {
                applicationContext.contentResolver.openOutputStream(target.uri)?.use { out ->
                    source.inputStream().use { it.copyTo(out) }
                } ?: throw IllegalStateException("Could not open the selected folder for writing.")
                source.delete()
                return target.uri
            } catch (e: Exception) {
                target.delete()
                throw e
            }
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, source.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, path)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = if (movies) MediaStore.Files.getContentUri("external") else MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val uri = applicationContext.contentResolver.insert(collection, values) ?: return null
        try {
            applicationContext.contentResolver.openOutputStream(uri)?.use { out -> source.inputStream().use { it.copyTo(out) } }
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            applicationContext.contentResolver.update(uri, done, null, null)
            source.delete()
            return uri
        } catch (e: Exception) {
            applicationContext.contentResolver.delete(uri, null, null)
            throw e
        }
    }

    private suspend fun mergeWithFfmpeg(video: File, audio: File, requestedExtension: String, controlFile: File): File {
        val extension = requestedExtension.lowercase().takeIf { it in setOf("mp4", "webm", "mkv") } ?: "mkv"
        val output = File(video.parentFile, video.nameWithoutExtension + "_Vidzap." + extension)
        output.delete()
        // Stream-copy only: no re-encoding and no +faststart second pass.
        val command = "-y -i '${video.absolutePath}' -i '${audio.absolutePath}' " +
            "-map 0:v:0 -map 1:a:0 -c copy '${output.absolutePath}'"
        val completed = AtomicReference<com.arthenica.ffmpegkit.FFmpegSession?>(null)
        val session = FFmpegKit.executeAsync(command, { finished -> completed.set(finished) }, null, null)
        while (completed.get() == null) {
            val control = runCatching { controlFile.takeIf { it.exists() }?.readText()?.trim()?.lowercase() }.getOrNull()
            if (control == "pause" || control == "cancel") {
                FFmpegKit.cancel(session.sessionId)
                while (completed.get() == null) kotlinx.coroutines.delay(100)
                output.delete()
                throw IllegalStateException(if (control == "pause") "VIDZAP_PAUSE_REQUESTED" else "VIDZAP_CANCEL_REQUESTED")
            }
            kotlinx.coroutines.delay(250)
        }
        val finished = completed.get() ?: session
        if (!ReturnCode.isSuccess(finished.returnCode)) {
            output.delete()
            val details = finished.failStackTrace ?: "FFmpeg exit code: ${finished.returnCode}"
            throw IllegalStateException("FFmpeg could not merge the selected streams into ${extension.uppercase()}: $details")
        }
        if (!output.exists() || output.length() == 0L) {
            output.delete()
            throw IllegalStateException("FFmpeg reported success but produced an empty merged file.")
        }
        return output
    }

    companion object {
        const val KEY_URL = "url"; const val KEY_FORMAT = "format"; const val KEY_TITLE = "title"; const val KEY_JOB_DIR = "job_dir"; const val KEY_HEADERS_FILE = "headers_file"
        const val TAG = "vidzap-download"
        private const val completedChannelId = "mobster_downloads_completed"
        fun networkConstraints() = androidx.work.Constraints.Builder()
            .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
            .build()
        fun uniqueName(id: UUID) = "vidzap-download-$id"
    }
}
