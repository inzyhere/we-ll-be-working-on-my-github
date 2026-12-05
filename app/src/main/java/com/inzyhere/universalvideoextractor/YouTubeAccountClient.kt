package com.inzyhere.universalvideoextractor

import android.content.Context
import com.google.firebase.auth.FirebaseAuth
import org.json.JSONArray
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class YouTubePlaylistSummary(
    val id: String,
    val title: String,
    val videoCount: Int
)

data class YouTubePlaylistVideo(
    val playlistItemId: String,
    val videoId: String,
    val title: String,
    val channelTitle: String
)

data class YouTubeSubscriptionSummary(
    val channelId: String,
    val title: String
)

data class YouTubeLikedVideoSummary(
    val videoId: String,
    val title: String,
    val channelTitle: String
)

data class YouTubeAccountSnapshot(
    val channelId: String,
    val channelTitle: String,
    val subscriberCount: String,
    val videoCount: String,
    val viewCount: String,
    val playlists: List<YouTubePlaylistSummary>,
    val subscriptions: List<YouTubeSubscriptionSummary>,
    val likedVideos: List<YouTubeLikedVideoSummary>
)

/**
 * Official YouTube Data API client. The management scope is requested only
 * after the user explicitly chooses to connect/manage their YouTube account.
 * Access tokens are held in memory by the UI and are never persisted here.
 */
object YouTubeAccountClient {
    private const val RECOMMENDATION_PREFS = "mobster_youtube_recommendations"

    /**
     * Store only derived recommendation signals on-device, never the OAuth token.
     * These signals personalize both mixed-platform feeds after the user connects YouTube.
     */
    fun saveRecommendationProfile(context: Context, snapshot: YouTubeAccountSnapshot, accountUid: String? = FirebaseAuth.getInstance().currentUser?.uid) {
        val subscriptions = JSONArray()
        snapshot.subscriptions.forEach { channel ->
            if (channel.title.isNotBlank()) subscriptions.put(channel.title)
        }
        val likedTitles = JSONArray()
        val likedChannels = JSONArray()
        val likedVideoIds = JSONArray()
        snapshot.likedVideos.forEach { video ->
            if (video.videoId.isNotBlank()) likedVideoIds.put(video.videoId)
            if (video.title.isNotBlank()) likedTitles.put(video.title)
            if (video.channelTitle.isNotBlank()) likedChannels.put(video.channelTitle)
        }
        val channelIds = JSONArray()
        snapshot.subscriptions.forEach { channel ->
            if (channel.channelId.isNotBlank()) channelIds.put(channel.channelId)
        }
        mobsterAccountPreferences(context, RECOMMENDATION_PREFS, accountUid).edit()
            .putBoolean("connected", true)
            .putString("subscribed_channel_ids", channelIds.toString())
            .putString("subscribed_channels", subscriptions.toString())
            .putString("liked_titles", likedTitles.toString())
            .putString("liked_channels", likedChannels.toString())
            .putString("liked_video_ids", likedVideoIds.toString())
            .putLong("updated_at", System.currentTimeMillis())
            .apply()
    }

    fun recommendationProfile(context: Context): JSONObject {
        val prefs = mobsterAccountPreferences(context, RECOMMENDATION_PREFS)
        return JSONObject()
            .put("youtube_account_connected", prefs.getBoolean("connected", false))
            .put("youtube_subscribed_channels", JSONArray(prefs.getString("subscribed_channels", "[]")))
            .put("youtube_liked_titles", JSONArray(prefs.getString("liked_titles", "[]")))
            .put("youtube_liked_channels", JSONArray(prefs.getString("liked_channels", "[]")))
            .put("youtube_liked_video_ids", JSONArray(prefs.getString("liked_video_ids", "[]")))
            .put("youtube_profile_updated_at", prefs.getLong("updated_at", 0L))
    }

    fun isAccountConnected(context: Context): Boolean =
        mobsterAccountPreferences(context, RECOMMENDATION_PREFS)
            .getBoolean("connected", false)

    fun clearRecommendationProfile(context: Context, accountUid: String? = FirebaseAuth.getInstance().currentUser?.uid) {
        mobsterAccountPreferences(context, RECOMMENDATION_PREFS, accountUid).edit().clear().apply()
        YouTubeAccountSession.notifyProfileUpdated()
    }

    const val READ_ONLY_SCOPE = "https://www.googleapis.com/auth/youtube.readonly"
    const val YOUTUBE_WRITE_SCOPE = "https://www.googleapis.com/auth/youtube.force-ssl"
    private const val API_BASE = "https://www.googleapis.com/youtube/v3/"

    suspend fun loadAccount(accessToken: String): YouTubeAccountSnapshot = withContext(Dispatchers.IO) {
        requireToken(accessToken)
        val channelResponse = request("GET", "channels", mapOf(
            "part" to "snippet,statistics,contentDetails",
            "mine" to "true",
            "maxResults" to "1"
        ), accessToken)
        val channel = channelResponse.optJSONArray("items")?.optJSONObject(0)
            ?: throw IllegalStateException("This Google account does not have an accessible YouTube channel.")
        val channelSnippet = channel.optJSONObject("snippet") ?: JSONObject()
        val channelStats = channel.optJSONObject("statistics") ?: JSONObject()

        val playlists = getAllItems("playlists", mapOf(
            "part" to "snippet,contentDetails",
            "mine" to "true",
            "maxResults" to "50"
        ), accessToken).map { item ->
            val snippet = item.optJSONObject("snippet") ?: JSONObject()
            val details = item.optJSONObject("contentDetails") ?: JSONObject()
            YouTubePlaylistSummary(
                id = item.optString("id"),
                title = snippet.optString("title", "Untitled playlist"),
                videoCount = details.optInt("itemCount")
            )
        }

        val subscriptions = getAllItems("subscriptions", mapOf(
            "part" to "snippet",
            "mine" to "true",
            "maxResults" to "50"
        ), accessToken).map { item ->
            val snippet = item.optJSONObject("snippet") ?: JSONObject()
            val resource = snippet.optJSONObject("resourceId") ?: JSONObject()
            YouTubeSubscriptionSummary(
                channelId = resource.optString("channelId"),
                title = snippet.optString("title", "YouTube channel")
            )
        }

        val likesPlaylistId = channel.optJSONObject("contentDetails")
            ?.optJSONObject("relatedPlaylists")
            ?.optString("likes")
            ?.takeIf { it.isNotBlank() }
        val likedVideos = if (likesPlaylistId == null) emptyList() else {
            getAllItems("playlistItems", mapOf(
                "part" to "snippet,contentDetails",
                "playlistId" to likesPlaylistId,
                "maxResults" to "50"
            ), accessToken).map { item ->
                val snippet = item.optJSONObject("snippet") ?: JSONObject()
                val details = item.optJSONObject("contentDetails") ?: JSONObject()
                YouTubeLikedVideoSummary(
                    videoId = details.optString("videoId"),
                    title = snippet.optString("title", "YouTube video"),
                    channelTitle = snippet.optString("videoOwnerChannelTitle")
                )
            }.filter { it.videoId.isNotBlank() }
        }

        YouTubeAccountSnapshot(
            channelId = channel.optString("id"),
            channelTitle = channelSnippet.optString("title", "YouTube channel"),
            subscriberCount = channelStats.optString("subscriberCount", "Hidden"),
            videoCount = channelStats.optString("videoCount", "0"),
            viewCount = channelStats.optString("viewCount", "0"),
            playlists = playlists,
            subscriptions = subscriptions,
            likedVideos = likedVideos
        )
    }

    suspend fun loadPlaylistVideos(accessToken: String, playlistId: String): List<YouTubePlaylistVideo> =
        withContext(Dispatchers.IO) {
            requireToken(accessToken)
            getAllItems("playlistItems", mapOf(
                "part" to "snippet,contentDetails",
                "playlistId" to playlistId,
                "maxResults" to "50"
            ), accessToken).map { item ->
                val snippet = item.optJSONObject("snippet") ?: JSONObject()
                val details = item.optJSONObject("contentDetails") ?: JSONObject()
                YouTubePlaylistVideo(
                    playlistItemId = item.optString("id"),
                    videoId = details.optString("videoId"),
                    title = snippet.optString("title", "YouTube video"),
                    channelTitle = snippet.optString("videoOwnerChannelTitle")
                )
            }.filter { it.playlistItemId.isNotBlank() && it.videoId.isNotBlank() }
        }

    suspend fun createPlaylist(accessToken: String, title: String): YouTubePlaylistSummary =
        withContext(Dispatchers.IO) {
            requireToken(accessToken)
            val cleanTitle = title.trim()
            require(cleanTitle.isNotBlank()) { "Enter a playlist name." }
            val body = JSONObject()
                .put("snippet", JSONObject().put("title", cleanTitle))
                .put("status", JSONObject().put("privacyStatus", "private"))
            val created = request("POST", "playlists", mapOf("part" to "snippet,status"), accessToken, body)
            YouTubePlaylistSummary(
                id = created.optString("id"),
                title = created.optJSONObject("snippet")?.optString("title") ?: cleanTitle,
                videoCount = 0
            )
        }

    suspend fun addVideoToPlaylist(accessToken: String, playlistId: String, videoId: String) =
        withContext(Dispatchers.IO) {
            requireToken(accessToken)
            val cleanId = normalizeVideoId(videoId)
            require(cleanId.isNotBlank()) { "Enter a valid YouTube video URL or ID." }
            val body = JSONObject().put("snippet", JSONObject()
                .put("playlistId", playlistId)
                .put("resourceId", JSONObject()
                    .put("kind", "youtube#video")
                    .put("videoId", cleanId)))
            request("POST", "playlistItems", mapOf("part" to "snippet"), accessToken, body)
        }

    suspend fun removeVideoFromPlaylist(accessToken: String, playlistItemId: String) =
        withContext(Dispatchers.IO) {
            requireToken(accessToken)
            request("DELETE", "playlistItems", mapOf("id" to playlistItemId), accessToken)
        }

    suspend fun deletePlaylist(accessToken: String, playlistId: String) =
        withContext(Dispatchers.IO) {
            requireToken(accessToken)
            request("DELETE", "playlists", mapOf("id" to playlistId), accessToken)
        }

    fun isVideoLiked(context: Context, videoUrlOrId: String): Boolean {
        val videoId = normalizeVideoId(videoUrlOrId)
        if (videoId.isBlank()) return false
        val raw = mobsterAccountPreferences(context, RECOMMENDATION_PREFS)
            .getString("liked_video_ids", "[]")
        val ids = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        return (0 until ids.length()).any { ids.optString(it) == videoId }
    }

    fun updateLikedVideoCache(context: Context, videoUrlOrId: String, liked: Boolean) {
        val videoId = normalizeVideoId(videoUrlOrId)
        if (videoId.isBlank()) return
        val prefs = mobsterAccountPreferences(context, RECOMMENDATION_PREFS)
        val ids = runCatching { JSONArray(prefs.getString("liked_video_ids", "[]")) }
            .getOrDefault(JSONArray())
        val values = (0 until ids.length()).map { ids.optString(it) }.filter { it.isNotBlank() }.toMutableSet()
        if (liked) values.add(videoId) else values.remove(videoId)
        prefs.edit().putString("liked_video_ids", JSONArray(values.toList()).toString()).apply()
        YouTubeAccountSession.notifyProfileUpdated()
    }

    fun isSubscribed(context: Context, channelId: String): Boolean {
        if (channelId.isBlank()) return false
        val stored = mobsterAccountPreferences(context, RECOMMENDATION_PREFS)
            .getString("subscribed_channel_ids", "[]")
        val ids = runCatching { JSONArray(stored) }.getOrDefault(JSONArray())
        return (0 until ids.length()).any { ids.optString(it) == channelId }
    }

    fun updateSubscriptionCache(
        context: Context,
        channelId: String,
        subscribed: Boolean,
        channelTitle: String = ""
    ) {
        if (channelId.isBlank()) return
        val prefs = mobsterAccountPreferences(context, RECOMMENDATION_PREFS)
        val ids = runCatching { JSONArray(prefs.getString("subscribed_channel_ids", "[]")) }
            .getOrDefault(JSONArray())
        val values = (0 until ids.length()).map { ids.optString(it) }.filter { it.isNotBlank() }.toMutableSet()
        if (subscribed) values.add(channelId) else values.remove(channelId)
        val titles = runCatching { JSONArray(prefs.getString("subscribed_channels", "[]")) }
            .getOrDefault(JSONArray())
        val titleValues = (0 until titles.length()).map { titles.optString(it) }
            .filter { it.isNotBlank() }.toMutableSet()
        if (channelTitle.isNotBlank()) {
            if (subscribed) titleValues.add(channelTitle) else titleValues.remove(channelTitle)
        }
        prefs.edit()
            .putString("subscribed_channel_ids", JSONArray(values.toList()).toString())
            .putString("subscribed_channels", JSONArray(titleValues.toList()).toString())
            .putLong("updated_at", System.currentTimeMillis())
            .apply()
        YouTubeAccountSession.notifyProfileUpdated()
    }

    suspend fun setSubscription(accessToken: String, channelId: String, subscribe: Boolean) =
        withContext(Dispatchers.IO) {
            requireToken(accessToken)
            require(channelId.matches(Regex("UC[A-Za-z0-9_-]{20,}"))) {
                "This result does not include a valid YouTube channel ID."
            }
            val existing = getAllItems("subscriptions", mapOf(
                "part" to "id,snippet",
                "mine" to "true",
                "forChannelId" to channelId,
                "maxResults" to "1"
            ), accessToken).firstOrNull()
            if (subscribe && existing == null) {
                val body = JSONObject().put("snippet", JSONObject().put("resourceId",
                    JSONObject().put("kind", "youtube#channel").put("channelId", channelId)))
                request("POST", "subscriptions", mapOf("part" to "snippet"), accessToken, body)
            } else if (!subscribe && existing != null) {
                request("DELETE", "subscriptions", mapOf("id" to existing.optString("id")), accessToken)
            }
        }

    suspend fun loadSubscriberCounts(accessToken: String, channelIds: List<String>): Map<String, Long> =
        withContext(Dispatchers.IO) {
            requireToken(accessToken)
            val ids = channelIds.filter { it.matches(Regex("UC[A-Za-z0-9_-]{20,}")) }.distinct().take(50)
            if (ids.isEmpty()) return@withContext emptyMap()
            val response = request("GET", "channels", mapOf(
                "part" to "statistics",
                "id" to ids.joinToString(","),
                "maxResults" to ids.size.toString()
            ), accessToken)
            val items = response.optJSONArray("items") ?: return@withContext emptyMap()
            buildMap {
                for (index in 0 until items.length()) {
                    val item = items.optJSONObject(index) ?: continue
                    val statistics = item.optJSONObject("statistics") ?: continue
                    if (statistics.has("subscriberCount") &&
                        !statistics.optBoolean("hiddenSubscriberCount", false)
                    ) {
                        put(item.optString("id"), statistics.optLong("subscriberCount"))
                    }
                }
            }
        }

    suspend fun loadLikeCounts(accessToken: String, videoUrls: List<String>): Map<String, Long> =
        withContext(Dispatchers.IO) {
            requireToken(accessToken)
            val ids = videoUrls.mapNotNull(::normalizeVideoId).distinct().take(50)
            if (ids.isEmpty()) return@withContext emptyMap()
            val response = request("GET", "videos", mapOf(
                "part" to "statistics",
                "id" to ids.joinToString(","),
                "maxResults" to ids.size.toString()
            ), accessToken)
            val items = response.optJSONArray("items") ?: return@withContext emptyMap()
            buildMap {
                for (index in 0 until items.length()) {
                    val item = items.optJSONObject(index) ?: continue
                    val statistics = item.optJSONObject("statistics") ?: continue
                    if (statistics.has("likeCount")) {
                        put(item.optString("id"), statistics.optLong("likeCount"))
                    }
                }
            }
        }

    suspend fun rateVideo(accessToken: String, videoUrlOrId: String, rating: String) =
        withContext(Dispatchers.IO) {
            requireToken(accessToken)
            require(rating in setOf("like", "dislike", "none")) { "Unsupported YouTube rating." }
            val videoId = normalizeVideoId(videoUrlOrId)
            require(videoId.isNotBlank()) { "This result does not include a valid YouTube video ID." }
            request("POST", "videos/rate", mapOf("id" to videoId, "rating" to rating), accessToken)
        }

    fun videoIdFromUrl(input: String): String = normalizeVideoId(input)

    private fun normalizeVideoId(input: String): String {
        val value = input.trim()
        if (value.matches(Regex("[A-Za-z0-9_-]{11}"))) return value
        val normalizedUrl = if (value.contains("://")) value else "https://$value"
        val uri = runCatching { java.net.URI(normalizedUrl) }.getOrNull() ?: return ""
        val host = uri.host?.lowercase().orEmpty()
        return when {
            host == "youtu.be" || host.endsWith(".youtu.be") ->
                uri.path.trim('/').substringBefore('/').takeIf { it.matches(Regex("[A-Za-z0-9_-]{11}")) }.orEmpty()
            host == "youtube.com" || host.endsWith(".youtube.com") ->
                (uri.rawQuery.orEmpty().split('&').firstOrNull { it.startsWith("v=") }?.substringAfter("v=")
                    ?: listOf("/shorts/", "/live/", "/embed/", "/v/").firstNotNullOfOrNull { prefix ->
                        uri.path.substringAfter(prefix, "").substringBefore('/')
                            .takeIf { it.isNotBlank() }
                    })
                    ?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{11}")) }.orEmpty()
            else -> ""
        }
    }

    private fun getAllItems(
        path: String,
        parameters: Map<String, String>,
        accessToken: String
    ): List<JSONObject> {
        val results = mutableListOf<JSONObject>()
        var pageToken: String? = null
        do {
            val pageParameters = parameters.toMutableMap()
            pageToken?.let { pageParameters["pageToken"] = it }
            val response = request("GET", path, pageParameters, accessToken)
            val items = response.optJSONArray("items")
            if (items != null) {
                for (index in 0 until items.length()) {
                    items.optJSONObject(index)?.let(results::add)
                }
            }
            pageToken = response.optString("nextPageToken").takeIf { it.isNotBlank() }
        } while (pageToken != null)
        return results
    }

    private fun request(
        method: String,
        path: String,
        parameters: Map<String, String>,
        accessToken: String,
        body: JSONObject? = null
    ): JSONObject {
        val query = parameters.entries.joinToString("&") { (key, value) ->
            "${encode(key)}=${encode(value)}"
        }
        val connection = (URL(API_BASE + path + if (query.isBlank()) "" else "?$query")
            .openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("Authorization", "Bearer $accessToken")
            setRequestProperty("Accept", "application/json")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        try {
            if (body != null) {
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val responseBody = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                val apiError = runCatching {
                    JSONObject(responseBody).optJSONObject("error")?.optString("message")
                }.getOrNull().orEmpty()
                throw IllegalStateException(
                    if (apiError.isNotBlank()) "YouTube API error ($status): $apiError"
                    else "YouTube API request failed ($status)."
                )
            }
            return if (responseBody.isBlank()) JSONObject() else JSONObject(responseBody)
        } finally {
            connection.disconnect()
        }
    }

    private fun requireToken(accessToken: String) {
        require(accessToken.isNotBlank()) { "YouTube authorization did not return an access token." }
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name())
}
