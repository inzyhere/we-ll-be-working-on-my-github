package com.inzyhere.universalvideoextractor

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.WorkManager
import androidx.work.ExistingWorkPolicy
import androidx.work.Data
import androidx.work.OneTimeWorkRequestBuilder
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import android.net.Uri
import java.net.HttpURLConnection
import java.net.URL
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.android.gms.tasks.Tasks

/**
 * Suggests one offline download at a time using the current account's cloud-backed
 * engagement snapshot and local ranker cache. It never starts a download automatically
 * or uploads interaction events itself.
 */
class DownloadRecommendationWorker(
    context: Context,
    params: WorkerParameters
) : Worker(context, params) {

    private data class Candidate(
        val url: String,
        var title: String,
        var platform: String,
        var thumbnail: String = "",
        var score: Int = 0,
        var lastEngagedAt: Long = 0L,
        var reason: String = ""
    )

    override fun doWork(): Result {
        val scheduledUid = inputData.getString(KEY_ACCOUNT_UID) ?: return Result.success()
        val currentUid = FirebaseAuth.getInstance().currentUser?.uid.orEmpty()
        if (scheduledUid != currentUid) return Result.success()
        val accountUid = scheduledUid.takeIf { it.isNotBlank() } ?: return Result.success()
        val settings = applicationContext.getSharedPreferences("vidzap_settings", Context.MODE_PRIVATE)
        if (!settings.getBoolean(KEY_ENABLED, true)) return Result.success()
        if (!NotificationManagerCompat.from(applicationContext).areNotificationsEnabled()) {
            return Result.success()
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return Result.success()

        val now = System.currentTimeMillis()
        val state = mobsterAccountPreferences(applicationContext, PREFS, accountUid)
        if (now - state.getLong(KEY_LAST_SENT_AT, 0L) < COOLDOWN_MS) return Result.success()

        // Interaction events are account data in Firestore now. WorkManager may
        // run in a fresh process, so read the authenticated account directly
        // instead of relying on the UI listener cache or a removed local event log.
        val eventSnapshot = try {
            Tasks.await(
                FirebaseFirestore.getInstance()
                    .collection("users").document(accountUid)
                    .collection("engagementEvents")
                    .orderBy("at", Query.Direction.DESCENDING)
                    .limit(1000)
                    .get()
            )
        } catch (error: Exception) {
            return Result.retry()
        }
        val events = JSONArray()
        eventSnapshot.documents.asReversed().forEach { document ->
            val row = document.data ?: return@forEach
            val at = document.getTimestamp("at")?.toDate()?.time
                ?: document.getLong("at") ?: 0L
            events.put(JSONObject()
                .put("type", row["type"]?.toString().orEmpty())
                .put("url", row["url"]?.toString().orEmpty())
                .put("title", row["title"]?.toString().orEmpty())
                .put("creator", row["creator"]?.toString().orEmpty())
                .put("platform", row["platform"]?.toString().orEmpty())
                .put("topic", row["topic"]?.toString().orEmpty())
                .put("query", row["query"]?.toString().orEmpty())
                .put("value", (row["value"] as? Number)?.toLong() ?: 0L)
                .put("duration", (row["duration"] as? Number)?.toLong() ?: 0L)
                .put("surface", row["surface"]?.toString().orEmpty())
                .put("position", (row["position"] as? Number)?.toInt() ?: -1)
                .put("thumbnail", row["thumbnail"]?.toString().orEmpty())
                .put("at", at))
        }
        val candidates = linkedMapOf<String, Candidate>()
        val blockedAt = linkedMapOf<String, Long>()
        val watchedUrls = linkedSetOf<String>()
        var latestWatchedTitle = ""
        var latestWatchedTopic = ""
        var latestWatchedAt = 0L

        for (index in 0 until events.length()) {
            val event = events.optJSONObject(index) ?: continue
            val url = event.optString("url").trim()
            if (!url.startsWith("https://") && !url.startsWith("http://")) continue
            val type = event.optString("type")
            val at = event.optLong("at", 0L)
            if (at <= 0L || now - at > MAX_EVENT_AGE_MS) continue
            if (type in setOf("watch_start", "watch_duration", "watch_complete", "replay")) {
                watchedUrls.add(url)
                if (type in setOf("watch_complete", "replay") && at >= latestWatchedAt) {
                    latestWatchedAt = at
                    latestWatchedTitle = event.optString("title").trim()
                    latestWatchedTopic = event.optString("topic").trim()
                }
            }
            if (type in setOf("dislike", "not_interested", "swipe_away")) {
                blockedAt[url] = at
                continue
            }
            if (type in setOf("undislike", "undo_not_interested")) {
                blockedAt.remove(url)
                continue
            }
            candidates[url]?.let { existing ->
                event.optString("thumbnail").takeIf { it.startsWith("https://") || it.startsWith("http://") }
                    ?.let { existing.thumbnail = it }
                event.optString("title").takeIf { it.isNotBlank() }?.let { existing.title = it }
                event.optString("platform").takeIf { it.isNotBlank() }?.let { existing.platform = it }
            }
            val points = when (type) {
                "save" -> 5
                "unsave" -> -5
                "watch_complete" -> 4
                "replay" -> 2
                "like" -> 1
                "unlike" -> -1
                "watch_duration" -> {
                    val watched = event.optLong("value", 0L)
                    val duration = event.optLong("duration", 0L)
                    when {
                        watched >= 45L && duration > 0L && watched.toDouble() / duration >= 0.65 -> 4
                        watched >= 90L -> 3
                        watched >= 30L -> 2
                        else -> 0
                    }
                }
                else -> 0
            }
            if (points == 0) continue
            val candidate = candidates.getOrPut(url) {
                Candidate(url, event.optString("title").ifBlank { "A video you watched" },
                    event.optString("platform"), event.optString("thumbnail"))
            }
            candidate.score += points
            if (blockedAt[url]?.let { at > it } == true) blockedAt.remove(url)
            if (points > 0 && at >= candidate.lastEngagedAt) {
                candidate.lastEngagedAt = at
                candidate.title = event.optString("title").ifBlank { candidate.title }
                candidate.platform = event.optString("platform").ifBlank { candidate.platform }
                candidate.thumbnail = event.optString("thumbnail").ifBlank { candidate.thumbnail }
                candidate.reason = when (type) {
                    "save" -> "You saved this video"
                    "watch_complete" -> "You watched this all the way through"
                    "replay" -> "You watched this more than once"
                    else -> "You spent time watching this"
                }
            }
        }

        val recentlyRecommended = runCatching {
            JSONArray(state.getString(KEY_RECENT_URLS, "[]")).let { array ->
                (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }.toSet()
            }
        }.getOrDefault(emptySet())

        val watchedContentKeys = watchedUrls.map(::contentIdentity).toSet()
        val recentContentKeys = recentlyRecommended.map(::contentIdentity).toSet()
        val blockedContentKeys = blockedAt.keys.map(::contentIdentity).toSet()

        val activeOrCompletedUrls = runCatching {
            WorkManager.getInstance(applicationContext).getWorkInfosByTag(DownloadWorker.TAG).get()
                .filter { work ->
                    work.state == androidx.work.WorkInfo.State.RUNNING ||
                        work.state == androidx.work.WorkInfo.State.ENQUEUED ||
                        work.state == androidx.work.WorkInfo.State.BLOCKED ||
                        (work.state == androidx.work.WorkInfo.State.SUCCEEDED &&
                            work.outputData.getString("status") == "completed")
                }
                .mapNotNull { work ->
                    DownloadTaskManager.dataFor(work, applicationContext)
                        .getString(DownloadWorker.KEY_URL)?.takeIf(String::isNotBlank)
                }.toSet()
        }.getOrDefault(emptySet())

        val activeOrCompletedContentKeys = activeOrCompletedUrls.map(::contentIdentity).toSet()

        // A completed video is a topic seed, never a notification candidate.
        // Search for a different public video related to that viewing context and
        // reject anything already watched, recently suggested, or downloaded.
        val seed = candidates.values
            .asSequence()
            .filter { it.score >= MIN_SCORE && it.url !in blockedAt }
            .maxWithOrNull(compareBy<Candidate> { it.score }.thenBy { it.lastEngagedAt })
            ?: return Result.success()
        val usefulTopic = latestWatchedTopic.takeUnless {
            it.equals("popular videos", true) || it.equals("trending videos", true) ||
                it.equals("for you", true)
        }.orEmpty()
        val discoveryQuery = usefulTopic.ifBlank { latestWatchedTitle.ifBlank { seed.title } }
        if (discoveryQuery.isBlank()) return Result.success()
        val profile = FeedEngagement.profile(applicationContext).apply {
            put("seen_urls", JSONArray(watchedUrls + recentlyRecommended + seed.url))
            put("blocked_urls", JSONArray(blockedAt.keys))
        }
        val related = runCatching {
            if (!Python.isStarted()) Python.start(AndroidPlatform(applicationContext))
            val raw = Python.getInstance().getModule("feed_bridge")
                .callAttr("search_videos", discoveryQuery, 12, 0, profile.toString(), "search").toString()
            val items = JSONObject(raw).optJSONArray("videos") ?: JSONArray()
            (0 until items.length()).asSequence()
                .mapNotNull { items.optJSONObject(it) }
                .mapNotNull { item ->
                    val candidateUrl = item.optString("url").trim()
                    val candidateTitle = item.optString("title").ifBlank { "A video related to your interests" }
                    val normalizedSeedTitle = seed.title.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()
                    val normalizedCandidateTitle = candidateTitle.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()
                    val candidateContentKey = contentIdentity(candidateUrl)
                    if ((!candidateUrl.startsWith("https://") && !candidateUrl.startsWith("http://")) ||
                        normalizedCandidateTitle == normalizedSeedTitle ||
                        candidateContentKey in watchedContentKeys ||
                        candidateContentKey == contentIdentity(seed.url) ||
                        candidateContentKey in recentContentKeys ||
                        candidateContentKey in activeOrCompletedContentKeys ||
                        candidateContentKey in blockedContentKeys ||
                        item.optBoolean("is_live") ||
                        item.optString("live_status").equals("is_upcoming", true)
                    ) return@mapNotNull null
                    Candidate(
                        candidateUrl,
                        candidateTitle,
                        item.optString("platform"),
                        item.optString("thumbnail"),
                        score = MIN_SCORE,
                        lastEngagedAt = now,
                        reason = "Based on what you've been watching"
                    )
                }
                .firstOrNull()
        }.onFailure {
            android.util.Log.w("MobsterDownloadTips", "Related-video discovery unavailable.", it)
        }.getOrNull() ?: return Result.success()
        val best = related

        return try {
            val manager = applicationContext.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= 26) {
                manager.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "Smart download suggestions",
                        NotificationManager.IMPORTANCE_DEFAULT).apply {
                        description = "Occasional offline-download suggestions based on your on-device viewing activity."
                    }
                )
            }
            val openIntent = Intent(applicationContext, SearchActivity::class.java).apply {
                putExtra(EXTRA_ANALYZE_URL, best.url)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val pendingIntent = PendingIntent.getActivity(
                applicationContext, best.url.hashCode(), openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
            )
            val detail = listOf(best.reason, best.platform.takeIf(String::isNotBlank))
                .filterNotNull().joinToString(" · ")
            val poster = loadNotificationPoster(best.thumbnail)
            val notificationBuilder = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("Keep this video for offline viewing?")
                .setContentText(best.title)
                .setStyle(NotificationCompat.BigTextStyle().bigText("$detail. Open Mobster to choose a quality and download it."))
                .setContentIntent(pendingIntent)
                .addAction(android.R.drawable.stat_sys_download, "Download", pendingIntent)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            if (poster != null) {
                notificationBuilder.setLargeIcon(poster)
                    .setStyle(NotificationCompat.BigPictureStyle().bigPicture(poster).bigLargeIcon(poster))
            }
            // Abort if the active account changed while candidates were being ranked.
            if (FirebaseAuth.getInstance().currentUser?.uid.orEmpty() != scheduledUid) {
                return Result.success()
            }
            val notification = notificationBuilder.build()
            NotificationManagerCompat.from(applicationContext).notify(NOTIFICATION_ID, notification)

            val history = JSONArray()
            (recentlyRecommended + best.url).toList().takeLast(30).forEach { history.put(it) }
            state.edit()
                .putLong(KEY_LAST_SENT_AT, now)
                .putString(KEY_RECENT_URLS, history.toString())
                .apply()
            Result.success()
        } catch (error: SecurityException) {
            android.util.Log.w("MobsterDownloadTips", "Notification permission is unavailable.", error)
            Result.success()
        } catch (error: Exception) {
            android.util.Log.e("MobsterDownloadTips", "Could not post download suggestion.", error)
            Result.retry()
        }
    }

    /**
     * Normalize common provider URL variants so tracking parameters, alternate
     * watch paths, and mobile/short-link forms do not produce duplicate tips.
     */
    private fun contentIdentity(rawUrl: String): String {
        val uri = Uri.parse(rawUrl.trim())
        val host = uri.host.orEmpty().lowercase().removePrefix("www.")
        val segments = uri.pathSegments
        fun after(marker: String): String? {
            val index = segments.indexOfFirst { it.equals(marker, ignoreCase = true) }
            return segments.getOrNull(index + 1)?.takeIf(String::isNotBlank)
        }
        val providerId = when {
            host == "youtu.be" -> segments.firstOrNull()
            host == "youtube.com" || host == "m.youtube.com" ||
                host == "music.youtube.com" || host == "youtube-nocookie.com" ->
                uri.getQueryParameter("v")
                    ?: after("shorts") ?: after("embed") ?: after("live")
            host == "instagram.com" || host == "m.instagram.com" ->
                after("reel") ?: after("p") ?: after("tv")
            host == "facebook.com" || host == "m.facebook.com" || host == "fb.watch" ->
                uri.getQueryParameter("v") ?: after("reel") ?: after("videos")
            host == "archive.org" ->
                after("details") ?: after("download")
            else -> {
                val videosIndex = segments.indexOfFirst { it.equals("videos", true) }
                val nextSegment = segments.getOrNull(videosIndex + 1)
                val videoIdIndex = if (nextSegment?.equals("watch", ignoreCase = true) == true) {
                    videosIndex + 2
                } else videosIndex + 1
                segments.getOrNull(videoIdIndex)?.takeIf(String::isNotBlank) ?: after("w")
            }
        }
        if (!providerId.isNullOrBlank()) {
            val provider = when {
                host.contains("youtube") || host == "youtu.be" -> "youtube"
                host.contains("instagram") -> "instagram"
                host.contains("facebook") || host == "fb.watch" -> "facebook"
                host == "archive.org" -> "archive"
                else -> host
            }
            return "$provider:$providerId"
        }
        val ignoredParameters = setOf(
            "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content",
            "fbclid", "gclid", "igsh", "si", "feature", "ref", "ref_src", "t"
        )
        val normalized = uri.buildUpon().clearQuery().fragment(null)
        uri.queryParameterNames.sorted().filterNot { it.lowercase() in ignoredParameters }.forEach { key ->
            uri.getQueryParameters(key).sorted().forEach { value ->
                normalized.appendQueryParameter(key, value)
            }
        }
        return normalized.build().toString().trimEnd('/').ifBlank { rawUrl.trim() }
    }

    private fun loadNotificationPoster(rawUrl: String): Bitmap? {
        if (!rawUrl.startsWith("https://") && !rawUrl.startsWith("http://")) return null
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(rawUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 2500
                readTimeout = 2500
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mobster/1.0")
            }
            if (connection.responseCode !in 200..299) return null
            val output = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count <= 0) break
                    total += count
                    if (total > 2 * 1024 * 1024) return null
                    output.write(buffer, 0, count)
                }
            }
            val bytes = output.toByteArray()
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val sample = maxOf(1, maxOf(bounds.outWidth / 512, bounds.outHeight / 512))
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (error: Exception) {
            android.util.Log.w("MobsterDownloadTips", "Could not load suggestion thumbnail.", error)
            null
        } finally {
            connection?.disconnect()
        }
    }

    companion object {
        const val KEY_ENABLED = "download_recommendations_enabled"
        private const val PREFS = "mobster_download_recommendations"
        private const val KEY_LAST_SENT_AT = "last_sent_at"
        private const val KEY_RECENT_URLS = "recent_urls"
        private const val CHANNEL_ID = "mobster_download_suggestions"
        private const val NOTIFICATION_ID = 0x4D0B
        private const val MIN_SCORE = 4
        private const val COOLDOWN_MS = 36L * 60L * 60L * 1000L
        private const val MAX_EVENT_AGE_MS = 30L * 24L * 60L * 60L * 1000L
        const val UNIQUE_WORK_NAME = "mobster-smart-download-suggestions"

        private const val CHECK_WORK_NAME = "mobster-smart-download-suggestions-check"
        private const val KEY_ACCOUNT_UID = "account_uid"

        /** Debounced one-shot check after a meaningful account interaction event. */
        fun scheduleCheck(context: Context) {
            val enabled = context.getSharedPreferences("vidzap_settings", Context.MODE_PRIVATE)
                .getBoolean(KEY_ENABLED, true)
            if (!enabled) return
            val uid = FirebaseAuth.getInstance().currentUser?.uid.orEmpty()
            val request = OneTimeWorkRequestBuilder<DownloadRecommendationWorker>()
                .setInputData(Data.Builder().putString(KEY_ACCOUNT_UID, uid).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "$CHECK_WORK_NAME:${uid.ifBlank { "anonymous" }}",
                ExistingWorkPolicy.KEEP,
                request
            )
        }
    }
}
