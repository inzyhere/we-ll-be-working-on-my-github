package com.inzyhere.universalvideoextractor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import java.io.File

class DownloadActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val jobDir = intent.getStringExtra(DownloadWorker.KEY_JOB_DIR).orEmpty()
        if (jobDir.isBlank()) return
        val jobFolder = File(jobDir)
        val controlFile = File(jobFolder, "control")
        val uniqueName = DownloadWorker.uniqueName(jobFolder.name)
        when (intent.action) {
            ACTION_PAUSE -> {
                runCatching { jobFolder.mkdirs(); controlFile.writeText("pause") }
            }
            ACTION_CANCEL -> {
                runCatching { jobFolder.mkdirs(); controlFile.writeText("cancel") }
                // Match the Downloads-screen cancellation policy: running workers
                // must observe the control marker and stop Python/FFmpeg cleanly.
                // Cancelling a running CoroutineWorker here can strand its native
                // IO operation while WorkManager already reports it as cancelled.
                val pending = goAsync()
                Thread {
                    try {
                        val manager = WorkManager.getInstance(context)
                        manager.getWorkInfosForUniqueWork(uniqueName).get().forEach { work ->
                            when {
                                work.state == androidx.work.WorkInfo.State.RUNNING ||
                                    work.state == androidx.work.WorkInfo.State.ENQUEUED ||
                                    work.state == androidx.work.WorkInfo.State.BLOCKED ->
                                    DownloadTaskManager.cancel(context, work)
                                work.state == androidx.work.WorkInfo.State.SUCCEEDED &&
                                    work.outputData.getString("status") == "paused" -> {
                                    DownloadTaskManager.discardPaused(context, work)
                                }
                            }
                        }
                    } catch (error: Exception) {
                        android.util.Log.w("MobsterDownload", "Could not reconcile notification cancellation with WorkManager.", error)
                    } finally {
                        NotificationManagerCompat.from(context).cancel(pausedNotificationId(jobDir))
                        pending.finish()
                    }
                }.start()
            }
            ACTION_RESUME -> {
                val url = intent.getStringExtra(DownloadWorker.KEY_URL).orEmpty()
                val format = intent.getStringExtra(DownloadWorker.KEY_FORMAT).orEmpty()
                val title = intent.getStringExtra(DownloadWorker.KEY_TITLE).orEmpty()
                if (url.isBlank() || format.isBlank()) return
                val data = Data.Builder()
                    .putString(DownloadWorker.KEY_URL, url)
                    .putString(DownloadWorker.KEY_FORMAT, format)
                    .putString(DownloadWorker.KEY_TITLE, title)
                    .putString(DownloadWorker.KEY_JOB_DIR, jobDir)
                    .putString(DownloadWorker.KEY_HEADERS_FILE,
                        intent.getStringExtra(DownloadWorker.KEY_HEADERS_FILE))
                    .putString(DownloadWorker.KEY_AUDIO_CONVERSION,
                        intent.getStringExtra(DownloadWorker.KEY_AUDIO_CONVERSION))
                    .putLong(DownloadWorker.KEY_SCHEDULED_AT,
                        intent.getLongExtra(DownloadWorker.KEY_SCHEDULED_AT, 0L))
                    .build()
                val pending = goAsync()
                Thread {
                    try {
                        controlFile.delete()
                        val scheduledAt = data.getLong(DownloadWorker.KEY_SCHEDULED_AT, 0L)
                        val remainingDelay = (scheduledAt - System.currentTimeMillis()).coerceAtLeast(0L)
                        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
                            .setConstraints(DownloadWorker.networkConstraints(context))
                            .setInitialDelay(remainingDelay, java.util.concurrent.TimeUnit.MILLISECONDS)
                            .setInputData(data)
                            .addTag(DownloadWorker.TAG)
                            .build()
                        // Flush the new work UUID's recovery snapshot without
                        // blocking Android's notification broadcast thread.
                        DownloadTaskManager.record(context, request.id, data)
                        WorkManager.getInstance(context).enqueueUniqueWork(
                            uniqueName, ExistingWorkPolicy.REPLACE, request
                        ).result.get()
                        NotificationManagerCompat.from(context).cancel(pausedNotificationId(jobDir))
                    } catch (error: Exception) {
                        android.util.Log.e("MobsterDownload", "Could not resume the paused download.", error)
                    } finally {
                        pending.finish()
                    }
                }.start()
            }
        }
    }

    companion object {
        const val ACTION_PAUSE = "com.inzyhere.mobster.DOWNLOAD_PAUSE"
        const val ACTION_RESUME = "com.inzyhere.mobster.DOWNLOAD_RESUME"
        const val ACTION_CANCEL = "com.inzyhere.mobster.DOWNLOAD_CANCEL"

        fun pausedNotificationId(jobDir: String): Int = jobDir.hashCode() xor Int.MIN_VALUE
    }
}
