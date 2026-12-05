package com.inzyhere.universalvideoextractor

import android.content.Context
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * WorkManager owns durable execution state. SharedPreferences stores the
 * small input snapshot because WorkInfo does not expose the original input data.
 */
object DownloadTaskManager {
    private const val META_PREFS = "mobster_download_task_metadata"
    private const val HISTORY_PREFS = "mobster_download_history"
    private const val HIDDEN_IDS = "hidden_work_ids"

    fun isHidden(context: Context, workId: java.util.UUID): Boolean =
        context.getSharedPreferences(HISTORY_PREFS, Context.MODE_PRIVATE)
            .getStringSet(HIDDEN_IDS, emptySet()).orEmpty().contains(workId.toString())

    /** Hides a terminal task from the UI without deleting its output or partial files. */
    fun hideFromHistory(context: Context, workId: java.util.UUID) {
        val prefs = context.getSharedPreferences(HISTORY_PREFS, Context.MODE_PRIVATE)
        val hidden = prefs.getStringSet(HIDDEN_IDS, emptySet()).orEmpty().toMutableSet()
        hidden.add(workId.toString())
        prefs.edit().putStringSet(HIDDEN_IDS, hidden).apply()
        context.getSharedPreferences(META_PREFS, Context.MODE_PRIVATE)
            .edit().remove(workId.toString()).apply()
    }

    fun record(context: Context, workId: java.util.UUID, data: Data) {
        val json = JSONObject()
        listOf(
            DownloadWorker.KEY_URL,
            DownloadWorker.KEY_FORMAT,
            DownloadWorker.KEY_TITLE,
            DownloadWorker.KEY_JOB_DIR,
            DownloadWorker.KEY_HEADERS_FILE,
            DownloadWorker.KEY_AUDIO_CONVERSION
        ).forEach { key -> data.getString(key)?.let { json.put(key, it) } }
        if (data.getBoolean(DownloadWorker.KEY_PLAYLIST_MODE, false)) {
            json.put(DownloadWorker.KEY_PLAYLIST_MODE, true)
        }
        data.getLong(DownloadWorker.KEY_SCHEDULED_AT, 0L)
            .takeIf { it > 0L }?.let { json.put(DownloadWorker.KEY_SCHEDULED_AT, it) }
        val persisted = context.getSharedPreferences(META_PREFS, Context.MODE_PRIVATE)
            .edit().putString(workId.toString(), json.toString()).commit()
        check(persisted) { "Could not persist download task metadata before enqueueing." }
    }

    fun dataFor(work: WorkInfo, context: Context): Data {
        if (work.progress.getString(DownloadWorker.KEY_URL) != null) return work.progress
        if (work.outputData.getString(DownloadWorker.KEY_URL) != null) return work.outputData
        // The original request input is snapshotted by record() when enqueued.
        val raw = context.getSharedPreferences(META_PREFS, Context.MODE_PRIVATE)
            .getString(work.id.toString(), null) ?: return Data.EMPTY
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return Data.EMPTY
        return Data.Builder().apply {
            listOf(
                DownloadWorker.KEY_URL,
                DownloadWorker.KEY_FORMAT,
                DownloadWorker.KEY_TITLE,
                DownloadWorker.KEY_JOB_DIR,
                DownloadWorker.KEY_HEADERS_FILE,
                DownloadWorker.KEY_AUDIO_CONVERSION
            ).forEach { key ->
                if (json.has(key)) putString(key, json.optString(key).takeIf(String::isNotEmpty))
            }
            putBoolean(DownloadWorker.KEY_PLAYLIST_MODE, json.optBoolean(DownloadWorker.KEY_PLAYLIST_MODE, false))
            putLong(DownloadWorker.KEY_SCHEDULED_AT, json.optLong(DownloadWorker.KEY_SCHEDULED_AT, 0L))
        }.build()
    }

    fun pause(context: Context, work: WorkInfo) {
        if (work.state != WorkInfo.State.RUNNING &&
            work.state != WorkInfo.State.ENQUEUED &&
            work.state != WorkInfo.State.BLOCKED
        ) return
        val dir = dataFor(work, context).getString(DownloadWorker.KEY_JOB_DIR)
            ?.let { ownedJobDirectory(context, it) } ?: return
        val markerWritten = runCatching {
            dir.mkdirs()
            File(dir, "control").writeText("pause")
            true
        }.getOrDefault(false)
        if (!markerWritten) return

        // A delayed or network-blocked WorkRequest may not execute for hours,
        // so its worker cannot consume the pause marker. Stop only queued work;
        // running extractors must observe the marker and shut down gracefully.
        if (work.state == WorkInfo.State.ENQUEUED || work.state == WorkInfo.State.BLOCKED) {
            WorkManager.getInstance(context).cancelWorkById(work.id)
        }
    }

    fun cancel(context: Context, work: WorkInfo) {
        val data = dataFor(work, context)
        val dir = data.getString(DownloadWorker.KEY_JOB_DIR)
            ?.let { ownedJobDirectory(context, it) }
        if (dir != null) runCatching {
            dir.mkdirs()
            File(dir, "control").writeText("cancel")
        }
        // Let a running worker observe the marker and stop its extractor/FFmpeg
        // operation cleanly. Cancelling the CoroutineWorker directly can leave its Python IO thread alive while WorkManager marks the task cancelled.
        if (work.state == WorkInfo.State.ENQUEUED || work.state == WorkInfo.State.BLOCKED) {
            dir?.let {
                data.getString(DownloadWorker.KEY_HEADERS_FILE)
                    ?.let { headerPath -> ownedHeaderFile(it, headerPath) }
                    ?.let(MediaRequestHeaders::deletePersisted)
            }
            WorkManager.getInstance(context).cancelWorkById(work.id)
        }
    }

    /**
     * Resolve persisted job paths only when they are direct children of one of
     * Mobster's app-owned job roots. Control-marker writes, worker restarts and
     * recursive cleanup must all enforce the same ownership boundary.
     */
    private fun ownedJobDirectory(context: Context, path: String): File? {
        if (path.isBlank()) return null
        val canonical = runCatching { File(path).canonicalFile }.getOrNull() ?: return null
        val roots = listOfNotNull(
            context.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS),
            context.filesDir
        ).flatMap { root ->
            listOf("mobster_jobs", "vidzap_jobs").mapNotNull { directoryName ->
                runCatching { File(root, directoryName).canonicalFile }.getOrNull()
            }
        }
        return canonical.takeIf { it.parentFile in roots && it.name.isNotBlank() }
    }

    private fun ownedHeaderFile(directory: File, path: String): File? {
        val canonicalDirectory = runCatching { directory.canonicalFile }.getOrNull() ?: return null
        val canonicalHeader = runCatching { File(path).canonicalFile }.getOrNull() ?: return null
        return canonicalHeader.takeIf {
            it.parentFile == canonicalDirectory && it.name.isNotBlank()
        }
    }

    private fun deleteOwnedJobDirectory(context: Context, directory: File): Boolean {
        val canonical = ownedJobDirectory(context, directory.path) ?: return false
        return !canonical.exists() || canonical.deleteRecursively()
    }

    /** Roll back metadata and private files when a request never entered WorkManager. */
    fun cleanupUnqueued(context: Context, workId: java.util.UUID, jobDirectory: File) {
        if (!deleteOwnedJobDirectory(context, jobDirectory)) return
        context.getSharedPreferences(META_PREFS, Context.MODE_PRIVATE)
            .edit().remove(workId.toString()).commit()
    }

    fun discardPaused(context: Context, work: WorkInfo) {
        if (work.state != WorkInfo.State.SUCCEEDED ||
            work.outputData.getString("status") != "paused"
        ) return
        val data = dataFor(work, context)
        val path = data.getString(DownloadWorker.KEY_JOB_DIR) ?: return
        val directory = ownedJobDirectory(context, path) ?: return
        val headerPath = data.getString(DownloadWorker.KEY_HEADERS_FILE)
        if (headerPath != null) {
            val header = ownedHeaderFile(directory, headerPath) ?: return
            MediaRequestHeaders.deletePersisted(header)
        }
        if (!deleteOwnedJobDirectory(context, directory)) return
        hideFromHistory(context, work.id)
    }

    fun resume(context: Context, work: WorkInfo) {
        val data = dataFor(work, context)
        val dir = data.getString(DownloadWorker.KEY_JOB_DIR)
            ?.let { ownedJobDirectory(context, it) } ?: return
        val headerPath = data.getString(DownloadWorker.KEY_HEADERS_FILE)
        val headerFile = headerPath?.let { ownedHeaderFile(dir, it) }
        if (headerPath != null && headerFile == null) return
        val control = File(dir, "control")
        if (work.state == WorkInfo.State.ENQUEUED) {
            if (runCatching { control.readText().trim() }.getOrNull() == "pause") control.delete()
            restartQueued(context, work)
            return
        }
        val paused = work.state == WorkInfo.State.SUCCEEDED &&
            work.outputData.getString("status") == "paused"
        val retryable = work.state == WorkInfo.State.FAILED ||
            work.state == WorkInfo.State.CANCELLED ||
            work.outputData.getString("status") == "cancelled"
        if (!paused && !retryable) return
        control.delete()
        val requestData = Data.Builder()
            .putString(DownloadWorker.KEY_URL, data.getString(DownloadWorker.KEY_URL))
            .putString(DownloadWorker.KEY_FORMAT, data.getString(DownloadWorker.KEY_FORMAT))
            .putString(DownloadWorker.KEY_TITLE, data.getString(DownloadWorker.KEY_TITLE))
            .putString(DownloadWorker.KEY_JOB_DIR, dir.path)
            .putString(DownloadWorker.KEY_HEADERS_FILE, headerFile?.path)
            .putString(DownloadWorker.KEY_AUDIO_CONVERSION, data.getString(DownloadWorker.KEY_AUDIO_CONVERSION))
            .putString(DownloadWorker.KEY_THUMBNAIL, data.getString(DownloadWorker.KEY_THUMBNAIL))
            .putBoolean(DownloadWorker.KEY_PLAYLIST_MODE, data.getBoolean(DownloadWorker.KEY_PLAYLIST_MODE, false))
            .putLong(DownloadWorker.KEY_SCHEDULED_AT, data.getLong(DownloadWorker.KEY_SCHEDULED_AT, 0L))
            .build()
        val scheduledAt = requestData.getLong(DownloadWorker.KEY_SCHEDULED_AT, 0L)
        val remainingDelay = (scheduledAt - System.currentTimeMillis()).coerceAtLeast(0L)
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setConstraints(DownloadWorker.networkConstraints(context))
            .setInitialDelay(remainingDelay, TimeUnit.MILLISECONDS)
            .setInputData(requestData)
            .addTag(DownloadWorker.TAG)
            .build()
        record(context, request.id, requestData)
        WorkManager.getInstance(context).enqueueUniqueWork(
            DownloadWorker.uniqueName(dir.name), ExistingWorkPolicy.REPLACE, request
        )
    }

    fun restartQueued(context: Context, work: WorkInfo) {
        if (work.state != WorkInfo.State.ENQUEUED) return
        val data = dataFor(work, context)
        val dir = data.getString(DownloadWorker.KEY_JOB_DIR)
            ?.let { ownedJobDirectory(context, it) } ?: return
        val headerPath = data.getString(DownloadWorker.KEY_HEADERS_FILE)
        val headerFile = headerPath?.let { ownedHeaderFile(dir, it) }
        if (headerPath != null && headerFile == null) return
        val control = File(dir, "control")
        if (runCatching { control.readText().trim() }.getOrNull() == "pause") control.delete()
        val requestData = Data.Builder()
            .putString(DownloadWorker.KEY_URL, data.getString(DownloadWorker.KEY_URL))
            .putString(DownloadWorker.KEY_FORMAT, data.getString(DownloadWorker.KEY_FORMAT))
            .putString(DownloadWorker.KEY_TITLE, data.getString(DownloadWorker.KEY_TITLE))
            .putString(DownloadWorker.KEY_JOB_DIR, dir.path)
            .putString(DownloadWorker.KEY_HEADERS_FILE, headerFile?.path)
            .putString(DownloadWorker.KEY_AUDIO_CONVERSION, data.getString(DownloadWorker.KEY_AUDIO_CONVERSION))
            .putString(DownloadWorker.KEY_THUMBNAIL, data.getString(DownloadWorker.KEY_THUMBNAIL))
            .putBoolean(DownloadWorker.KEY_PLAYLIST_MODE, data.getBoolean(DownloadWorker.KEY_PLAYLIST_MODE, false))
            .putLong(DownloadWorker.KEY_SCHEDULED_AT, data.getLong(DownloadWorker.KEY_SCHEDULED_AT, 0L))
            .build()
        val scheduledAt = requestData.getLong(DownloadWorker.KEY_SCHEDULED_AT, 0L)
        val remainingDelay = (scheduledAt - System.currentTimeMillis()).coerceAtLeast(0L)
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setConstraints(DownloadWorker.networkConstraints(context))
            .setInitialDelay(remainingDelay, TimeUnit.MILLISECONDS)
            .setInputData(requestData)
            .addTag(DownloadWorker.TAG)
            .build()
        record(context, request.id, requestData)
        WorkManager.getInstance(context).enqueueUniqueWork(
            DownloadWorker.uniqueName(dir.name), ExistingWorkPolicy.REPLACE, request
        )
    }

    fun pauseAll(context: Context, works: List<WorkInfo>) =
        works.filter {
            it.state == WorkInfo.State.RUNNING ||
                it.state == WorkInfo.State.ENQUEUED ||
                it.state == WorkInfo.State.BLOCKED
        }.forEach { pause(context, it) }

    fun resumeAll(context: Context, works: List<WorkInfo>) =
        works.filter {
            (it.state == WorkInfo.State.SUCCEEDED && it.outputData.getString("status") == "paused") ||
                ((it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.CANCELLED) &&
                    runCatching {
                        val path = dataFor(it, context).getString(DownloadWorker.KEY_JOB_DIR)
                            ?: return@runCatching false
                        val dir = ownedJobDirectory(context, path) ?: return@runCatching false
                        File(dir, "control").readText().trim() == "pause"
                    }.getOrDefault(false))
        }.forEach { resume(context, it) }

    fun cancelAll(context: Context, works: List<WorkInfo>) =
        works.filter {
            it.state == WorkInfo.State.RUNNING ||
                it.state == WorkInfo.State.ENQUEUED ||
                it.state == WorkInfo.State.BLOCKED
        }.forEach { cancel(context, it) }
}
