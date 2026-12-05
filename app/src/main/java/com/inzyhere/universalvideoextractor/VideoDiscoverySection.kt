package com.inzyhere.universalvideoextractor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.content.Intent
import android.net.Uri
import java.net.HttpURLConnection
import java.net.URL
import android.webkit.CookieManager
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material.ExperimentalMaterialApi
import androidx.compose.material.pullrefresh.pullRefresh
import androidx.compose.material.pullrefresh.rememberPullRefreshState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.google.firebase.auth.FirebaseAuth
import com.chaquo.python.Python
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.debounce
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import org.json.JSONObject

private data class FeedVideo(
    val id: String,
    val title: String,
    val url: String,
    val thumbnail: String,
    val uploader: String,
    val duration: Int,
    val platform: String,
    val viewCount: Long = 0L,
    val likeCount: Long = 0L,
    val creatorFollowers: Long = 0L,
    val channelId: String = "",
    val channelUrl: String = "",
    val creatorAvatar: String = "",
    val sourceUrl: String = "",
    val license: String = "",
    val licenseUrl: String = "",
    val isLive: Boolean = false,
    val liveStatus: String = "",
    val width: Int = 0,
    val height: Int = 0
) {
    val isShort: Boolean
        get() {
            val normalizedUrl = url.lowercase()
            val host = runCatching { Uri.parse(url).host.orEmpty().lowercase() }.getOrDefault("")
            if (normalizedUrl.contains("/shorts/") || normalizedUrl.contains("/reel/") ||
                (host.endsWith("tiktok.com") && normalizedUrl.contains("/video/")) ||
                (host.endsWith("twitch.tv") && (normalizedUrl.contains("/clip/") || host.startsWith("clips."))) ||
                (host.endsWith("kick.com") && (normalizedUrl.contains("/clip/") || normalizedUrl.contains("/clips/")))) return true
            if (duration !in 1..180 || width !in 1..16384 || height !in 1..16384) return false
            val ratio = width.toFloat() / height.toFloat()
            return ratio.isFinite() && ratio in 0.45f..0.85f
        }

    /** Home uses a landscape frame for long-form videos; only explicit Shorts/Reels
     * routes retain a vertical frame. The dedicated Shorts surface is always vertical. */
    val aspectRatio: Float
        get() {
            val normalizedUrl = url.lowercase()
            val host = runCatching { Uri.parse(url).host.orEmpty().lowercase() }.getOrDefault("")
            val isExplicitShort = normalizedUrl.contains("/shorts/") ||
                normalizedUrl.contains("/reel/") ||
                (host.endsWith("tiktok.com") && normalizedUrl.contains("/video/")) ||
                (host.endsWith("twitch.tv") && (normalizedUrl.contains("/clip/") || host.startsWith("clips."))) ||
                (host.endsWith("kick.com") && (normalizedUrl.contains("/clip/") || normalizedUrl.contains("/clips/")))
            val measuredRatio = if (width in 1..16384 && height in 1..16384) {
                width.toFloat() / height.toFloat()
            } else 0f
            // Some extractors normalize Shorts/Reels to a /watch URL. Use
            // dimensions as a second signal, but never turn an ordinary
            // long-form upload into a vertical card just because it is portrait.
            val isMeasuredShort = duration in 1..180 &&
                measuredRatio.isFinite() && measuredRatio in 0.45f..0.85f
            if (!isExplicitShort && !isMeasuredShort) return 16f / 9f
            return if (measuredRatio.isFinite() && measuredRatio in 0.45f..0.85f) {
                measuredRatio
            } else 9f / 16f
        }
}

private data class FeedPlaylist(
    val id: String,
    val title: String,
    val url: String,
    val thumbnail: String,
    val uploader: String,
    val videoCount: Int,
    val platform: String
)

private fun isGenericHomeDiscoveryQuery(value: String): Boolean {
    val query = value.trim().lowercase()
    return query.isBlank() || query in setOf("popular videos", "trending videos", "for you") ||
        query.startsWith("trending videos in ") ||
        query.startsWith("popular entertainment videos in ")
}

private fun isTransientHomeDiscoveryFailure(error: Throwable): Boolean {
    var current: Throwable? = error
    repeat(12) {
        val cause = current ?: return false
        if (cause is java.net.UnknownHostException ||
            cause is java.net.SocketTimeoutException ||
            cause is java.net.ConnectException ||
            cause is java.net.NoRouteToHostException ||
            cause is java.io.EOFException ||
            cause is java.io.InterruptedIOException
        ) return true
        val message = cause.message.orEmpty().lowercase()
        if (listOf("timed out", "timeout", "connection reset", "connection refused",
                "temporary failure", "network is unreachable", "http 429", "http 502",
                "http 503", "http 504").any { message.contains(it) }) return true
        current = cause.cause
    }
    return false
}

@OptIn(ExperimentalMaterialApi::class, FlowPreview::class)
@Composable
fun VideoDiscoverySection(
    modifier: Modifier = Modifier,
    homeReselectKey: Int = 0,
    onSearch: () -> Unit = {},
    onOpenDownloads: () -> Unit = {},
    onOpenHistory: () -> Unit = {},
    onOpenShorts: () -> Unit = {},
    onOpenNotifications: () -> Unit = {},
    onOpenCommunity: () -> Unit = {}
) {
    val context = LocalContext.current
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val accountToken by YouTubeAccountSession.accessToken.collectAsState()
    val playbackTuning by MobsterInstantPlaybackEngine.observeTuning(context).collectAsState()
    val scope = rememberCoroutineScope()
    // Search input stays empty; discovery runs independently.
    var query by remember { mutableStateOf("") }
    var feedQuery by remember { mutableStateOf("") }
    var videos by remember { mutableStateOf(emptyList<FeedVideo>()) }
    var playlists by remember { mutableStateOf(emptyList<FeedPlaylist>()) }
    var loading by remember { mutableStateOf(true) }
    // A newer refresh/search invalidates older in-flight results so slow providers
    // cannot overwrite the feed the user most recently requested.
    var requestGeneration by remember { mutableIntStateOf(0) }
    var page by remember { mutableIntStateOf(0) }
    var hasMore by remember { mutableStateOf(true) }
    var consecutiveEmptyPages by remember { mutableIntStateOf(0) }
    val listState = rememberLazyListState()
    var message by remember { mutableStateOf("Loading your feed…") }
    val feedCategories = remember { homeFeedCategories() }
    // LazyColumn has a variable number of non-video rows (empty-state text,
    // loading placeholders, and playlists). Compute the true first video index
    // instead of assuming a fixed offset; the old hard-coded -4 skipped the
    // first visible videos and prevented Home autoplay on a normal feed.
    val videoItemsStartIndex = 0 +
        (if (message.isNotBlank() && videos.isEmpty() && playlists.isEmpty()) 1 else 0) +
        (if (videos.isEmpty() && playlists.isEmpty() && loading) 1 else 0) +
        playlists.size
    var refreshing by remember { mutableStateOf(false) }
    var refreshMode by remember { mutableStateOf(false) }
    var downloadTarget by remember { mutableStateOf<FeedVideo?>(null) }
    var activePlayer by remember { mutableStateOf<FeedVideo?>(null) }
    val latestActivePlayer = androidx.compose.runtime.rememberUpdatedState(activePlayer)
    androidx.compose.runtime.DisposableEffect(context) {
        onDispose {
            // The service owns the player independently of the card composition.
            // If Home itself leaves composition, do not leave its autoplay audio running.
            if (latestActivePlayer.value != null) {
                context.startService(
                    Intent(context, MobsterPlaybackService::class.java)
                        .setAction(MobsterPlaybackService.ACTION_STOP_PLAYBACK)
                )
            }
        }
    }
    // A source opened in Browser must not immediately auto-start again when Home regains focus.
    var suppressedAutoPlayUrl by remember { mutableStateOf("") }
    var retryScheduled by remember { mutableStateOf(false) }
    var manuallyClosedVideo by remember { mutableStateOf("") }

    val searchLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            val payload = result.data?.getStringExtra(DiscoverySearchActivity.EXTRA_RESULTS_JSON).orEmpty()
            val term = result.data?.getStringExtra(DiscoverySearchActivity.EXTRA_RESULT_QUERY).orEmpty()
            val array = runCatching { org.json.JSONArray(payload) }.getOrNull()
            val returned = buildList {
                if (array != null) for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val url = item.optString("url")
                    if (url.startsWith("https://") || url.startsWith("http://")) {
                        add(FeedVideo(item.optString("id", url), item.optString("title", "Video"),
                            url, item.optString("thumbnail"), item.optString("uploader"),
                            item.optInt("duration"), item.optString("platform", "Video"),
                            item.optLong("view_count"), item.optLong("like_count"),
                            item.optLong("channel_follower_count"), item.optString("channel_id"),
                            item.optString("channel_url"), item.optString("creator_avatar"), item.optString("source_url"),
                            item.optString("license"), item.optString("license_url"),
                            item.optBoolean("is_live"), item.optString("live_status"), item.optInt("width"), item.optInt("height")))
                    }
                }
            }.distinctBy { it.url }
            if (returned.isNotEmpty()) {
                retryScheduled = false
                refreshing = false
                refreshMode = false
                requestGeneration += 1
                loading = false
                videos = returned
                playlists = emptyList()
                page = 0
                hasMore = false
                feedQuery = term.trim()
                query = feedQuery
                message = "Search results"
                activePlayer = null
                manuallyClosedVideo = ""
                val saved = org.json.JSONArray().apply {
                    returned.forEach { item ->
                        put(JSONObject().put("id", item.id).put("title", item.title)
                            .put("url", item.url).put("thumbnail", item.thumbnail)
                            .put("uploader", item.uploader).put("duration", item.duration)
                                                .put("platform", item.platform).put("view_count", item.viewCount)
                            .put("like_count", item.likeCount).put("channel_follower_count", item.creatorFollowers)
                            .put("channel_id", item.channelId).put("channel_url", item.channelUrl)
                            .put("creator_avatar", item.creatorAvatar)
                            .put("source_url", item.sourceUrl).put("license", item.license)
                            .put("license_url", item.licenseUrl)
                            .put("is_live", item.isLive).put("live_status", item.liveStatus)
                            .put("width", item.width).put("height", item.height))
                    }
                }
                mobsterAccountPreferences(context, "mobster_discovery").edit()
                    .putString("last_query", feedQuery).putInt("last_page", 0)
                    .putString("feed_items", saved.toString()).apply()
                scope.launch { listState.scrollToItem(0) }
            }
        }
    }

    suspend fun load(
        search: String,
        requestedPage: Int = 0,
        append: Boolean = false,
        force: Boolean = false
    ) {
        if (loading && append && !force) return
        // Claim the loading slot before cache I/O so simultaneous scroll signals
        // cannot start duplicate requests for the same page.
        loading = true
        val requestId = if (append) requestGeneration else ++requestGeneration
        if (!append) {
            retryScheduled = false
            refreshMode = false
            refreshing = false
            // A refresh or new query starts a new feed generation. Clear stale
            // MediaSources before the new page indices are registered.
            context.startService(
                Intent(context, MobsterPlaybackService::class.java)
                    .setAction(MobsterPlaybackService.ACTION_RESET_HOME_PRELOADS)
            )
            consecutiveEmptyPages = 0
            playlists = emptyList()
        }
        var retryPage: Int? = null
        val prefs = mobsterAccountPreferences(context, "mobster_discovery")
        val cacheKey = "feed_cache_" + (search.trim().lowercase() + ":" + requestedPage).hashCode()
        // Render the last successful page immediately, then revalidate it from the network.
        // A short TTL avoids treating cached discovery results as permanently fresh.
        run {
            val cached = withContext(Dispatchers.IO) { prefs.getString(cacheKey, null) }
            if (requestId != requestGeneration) return
            if (!cached.isNullOrBlank()) {
                runCatching {
                    val cachedJson = JSONObject(cached)
                    if (cachedJson.optBoolean("ok")) {
                        val cachedArray = cachedJson.optJSONArray("videos")
                        val cachedVideos = buildList {
                            if (cachedArray != null) for (i in 0 until cachedArray.length()) {
                                val item = cachedArray.optJSONObject(i) ?: continue
                                val url = item.optString("url")
                                if (url.startsWith("https://") || url.startsWith("http://")) add(
                                    FeedVideo(item.optString("id", url), item.optString("title", "Video"),
                                        url, item.optString("thumbnail"), item.optString("uploader"),
                                        item.optInt("duration"), item.optString("platform", "Video"),
                                        item.optLong("view_count"), item.optLong("like_count"),
                                        item.optLong("channel_follower_count"), item.optString("channel_id"),
                                item.optString("channel_url"), item.optString("creator_avatar"), item.optString("source_url"),
                            item.optString("license"), item.optString("license_url"),
                                        item.optBoolean("is_live"), item.optString("live_status"), item.optInt("width"), item.optInt("height"))
                                )
                            }
                        }
                        val cachedPlaylistArray = cachedJson.optJSONArray("playlists")
                        val cachedPlaylists = buildList {
                            if (cachedPlaylistArray != null) for (i in 0 until cachedPlaylistArray.length()) {
                                val item = cachedPlaylistArray.optJSONObject(i) ?: continue
                                val url = item.optString("url")
                                if (url.startsWith("https://") || url.startsWith("http://")) add(
                                    FeedPlaylist(item.optString("id", url), item.optString("title", "Playlist"),
                                        url, item.optString("thumbnail"), item.optString("uploader"),
                                        item.optInt("playlist_count"), item.optString("platform", "YouTube"))
                                )
                            }
                        }
                        if (cachedPlaylists.isNotEmpty()) playlists = cachedPlaylists
                        if (cachedVideos.isNotEmpty() || cachedPlaylists.isNotEmpty()) {
                            videos = (if (append) {
                                if (refreshMode) cachedVideos + videos else videos + cachedVideos
                            } else cachedVideos).distinctBy { it.url }
                            // Cached entries improve perceived speed but are not proof
                            // that the network refresh found new content.
                            page = requestedPage
                            hasMore = cachedJson.optBoolean("has_more", true)
                            message = "Showing saved discovery · updating feed…"
                        }
                    }
                }.onFailure { android.util.Log.w("MobsterFeed", "Ignoring invalid feed cache", it) }
            }
        }
        if (requestId != requestGeneration) return
        message = if (videos.isEmpty()) "Finding videos across platforms…" else "Updating your feed…"
        try {
            val raw = withContext(Dispatchers.IO) {
                ensureVidzapPython(context)
                scope.launch(Dispatchers.IO) {
                    runCatching { MobsterApi.refreshFollowingRecommendations(context) }
                        .onFailure { android.util.Log.w("MobsterFeed", "Following-based recommendations unavailable; using local ranking", it) }
                }
                if (FeedEngagement.hasPendingCloudRevocation(context)) {
                    scope.launch(Dispatchers.IO) {
                        runCatching { MobsterApi.retryCloudLearningRevocation(context) }
                            .onFailure { android.util.Log.w("MobsterFeed", "Pending cloud revocation retry failed", it) }
                    }
                } else if (FeedEngagement.shouldRefreshCloudSyncConsent(context)) {
                    scope.launch(Dispatchers.IO) {
                        runCatching { MobsterApi.refreshCloudLearningConsent(context) }
                            .onFailure { android.util.Log.w("MobsterFeed", "Optional consent refresh unavailable; continuing locally", it) }
                    }
                } else if (FeedEngagement.cloudLearningSyncEnabled(context) &&
                    FeedEngagement.shouldAttemptCloudModelSync(context)) {
                    scope.launch(Dispatchers.IO) {
                        runCatching { MobsterApi.syncRecommendationModel(context) }
                            .onFailure { android.util.Log.w("MobsterFeed", "Optional recommendation sync unavailable; continuing locally", it) }
                    }
                }
                MobsterCloudInteractions.awaitEngagementEvents()
                val profile = FeedEngagement.profile(context)
                FeedEngagement.addSeenCandidates(profile, videos.map { it.url })
                val discoverySurface = when (search.trim().lowercase()) {
                    "live videos" -> "live"
                    "music videos" -> "music"
                    else -> "home"
                }
                Python.getInstance().getModule("feed_bridge")
                    .callAttr("search_videos", search, 10, requestedPage, profile.toString(), discoverySurface).toString()
            }
            if (requestId != requestGeneration) return
            val json = JSONObject(raw)
            val creatorVideos = if (!append && search.isBlank()) {
                withContext(Dispatchers.IO) {
                    runCatching {
                        val uid = FirebaseAuth.getInstance().currentUser?.uid
                            ?: return@runCatching emptyList()
                        MobsterApi.discoverCreatorMedia(limit = 20, expectedUid = uid).first.map { item ->
                            FeedVideo(
                                id = "mobster_creator_${item.mediaId}",
                                title = item.title,
                                url = item.playbackUrl,
                                thumbnail = "",
                                uploader = item.creatorDisplayName.ifBlank { item.creatorUsername },
                                duration = 0,
                                platform = "Mobster",
                                channelId = item.creatorUsername
                            )
                        }
                    }.onFailure {
                        android.util.Log.w("MobsterFeed", "Creator video discovery unavailable", it)
                    }.getOrDefault(emptyList())
                }
            } else emptyList()
            json.optJSONObject("adaptive_ranker")?.let { model ->
                FeedEngagement.saveAdaptiveRankerModel(context, model)
                if (FeedEngagement.cloudLearningSyncEnabled(context)) {
                    scope.launch(Dispatchers.IO) {
                        runCatching { MobsterApi.publishRecommendationModelIfPromoted(context, model) }
                            .onFailure { android.util.Log.w("MobsterFeed", "Optional recommendation upload failed", it) }
                    }
                }
            }
            page = requestedPage
            if (!json.optBoolean("ok")) {
                val canRotateDiscovery = isGenericHomeDiscoveryQuery(search)
                if (canRotateDiscovery) {
                    consecutiveEmptyPages = (consecutiveEmptyPages + 1).coerceAtMost(10)
                    hasMore = true
                    if (refreshMode && consecutiveEmptyPages >= 3) {
                        refreshing = false
                        refreshMode = false
                        message = "No new videos yet. Keep scrolling or pull to try again."
                    } else {
                        retryPage = requestedPage + 1
                        message = if (videos.isEmpty()) "Finding recommendations…" else "Finding more recommendations…"
                    }
                } else {
                    if (creatorVideos.isNotEmpty()) {
                        videos = creatorVideos
                        message = "Creator videos"
                    }
                    hasMore = false
                    if (refreshMode) {
                        refreshing = false
                        refreshMode = false
                    }
                    if (videos.isEmpty()) message = "Recommendations are temporarily unavailable. Pull to retry."
                }
            } else {
                val array = json.optJSONArray("videos")
                val found = buildList {
                    if (array != null) for (i in 0 until array.length()) {
                        val item = array.optJSONObject(i) ?: continue
                        val url = item.optString("url")
                        if (!url.startsWith("https://") && !url.startsWith("http://")) continue
                        add(FeedVideo(
                            item.optString("id", url),
                            item.optString("title", "Video"),
                            url,
                            item.optString("thumbnail"),
                            item.optString("uploader"),
                            item.optInt("duration"),
                            item.optString("platform", "Video"),
                            item.optLong("view_count"),
                            item.optLong("like_count"),
                            item.optLong("channel_follower_count"),
                            item.optString("channel_id"), item.optString("channel_url"),
                            item.optString("creator_avatar"), item.optString("source_url"),
                            item.optString("license"), item.optString("license_url"),
                            item.optBoolean("is_live"), item.optString("live_status"), item.optInt("width"), item.optInt("height")
                        ))
                    }
                }
                // Render provider results immediately. Account statistics are useful
                // decoration, not a prerequisite for showing or starting the video.
                val enrichedFound = found
                val playlistArray = json.optJSONArray("playlists")
                val foundPlaylists = buildList {
                    if (playlistArray != null) for (i in 0 until playlistArray.length()) {
                        val item = playlistArray.optJSONObject(i) ?: continue
                        val url = item.optString("url")
                        if (url.startsWith("https://") || url.startsWith("http://")) add(
                            FeedPlaylist(item.optString("id", url), item.optString("title", "Playlist"),
                                url, item.optString("thumbnail"), item.optString("uploader"),
                                item.optInt("playlist_count"), item.optString("platform", "YouTube"))
                        )
                    }
                }
                if (!append) playlists = foundPlaylists
                val merged = if (append) {
                    (if (refreshMode) enrichedFound + videos else videos + enrichedFound).distinctBy { it.url }
                } else enrichedFound.distinctBy { it.url }
                // Creator uploads are added only to the live in-memory feed. Signed URLs
                // are deliberately excluded from persistent discovery caches.
                val renderedFeed = (merged + creatorVideos).distinctBy { it.id }
                val addedCount = if (append) merged.size - videos.size else renderedFeed.size
                val canRotateDiscovery = isGenericHomeDiscoveryQuery(search)
                if (addedCount <= 0 && canRotateDiscovery) {
                    // Generic Home discovery keeps rotating regional/topic lanes when
                    // a provider repeats results. Do not falsely end the feed after 3 pages.
                    consecutiveEmptyPages = (consecutiveEmptyPages + 1).coerceAtMost(10)
                    hasMore = true
                    if (refreshMode && consecutiveEmptyPages >= 3) {
                        refreshing = false
                        refreshMode = false
                        message = "No new videos yet. Keep scrolling or pull to try again."
                    } else {
                        retryPage = requestedPage + 1
                        message = if (videos.isEmpty()) "Searching more video sources…" else "Finding more videos…"
                    }
                } else {
                    if (addedCount > 0) consecutiveEmptyPages = 0
                    hasMore = json.optBoolean("has_more", false) || canRotateDiscovery
                    videos = renderedFeed
                    val enrichmentToken = accountToken
                    val youtubeItems = found.filter { it.platform.contains("youtube", true) }
                    if (enrichmentToken != null && youtubeItems.isNotEmpty()) {
                        scope.launch {
                            val urls = youtubeItems.map { it.url }
                            val channelIds = youtubeItems.map { it.channelId }
                            val counts = runCatching {
                                YouTubeAccountClient.loadLikeCounts(enrichmentToken, urls)
                            }.onFailure {
                                android.util.Log.w("MobsterFeed", "Unable to refresh YouTube like counts", it)
                            }.getOrDefault(emptyMap())
                            val subscriberCounts = runCatching {
                                YouTubeAccountClient.loadSubscriberCounts(enrichmentToken, channelIds)
                            }.onFailure {
                                android.util.Log.w("MobsterFeed", "Unable to refresh YouTube subscriber counts", it)
                            }.getOrDefault(emptyMap())
                            if (requestId == requestGeneration && accountToken == enrichmentToken) {
                                val enrichedByUrl = youtubeItems.associate { item ->
                                    val id = YouTubeAccountClient.videoIdFromUrl(item.url)
                                    item.url to item.copy(
                                        likeCount = counts[id] ?: item.likeCount,
                                        creatorFollowers = subscriberCounts[item.channelId] ?: item.creatorFollowers
                                    )
                                }
                                videos = videos.map { current -> enrichedByUrl[current.url] ?: current }
                            }
                        }
                    }
                    if (refreshMode && addedCount > 0) {
                        refreshing = false
                        refreshMode = false
                    }
                    page = requestedPage
                    val durableItems = org.json.JSONArray().apply {
                        merged.takeLast(400).forEach { item ->
                            put(JSONObject().put("id", item.id).put("title", item.title)
                                .put("url", item.url).put("thumbnail", item.thumbnail)
                                .put("uploader", item.uploader).put("duration", item.duration)
                                                            .put("platform", item.platform).put("view_count", item.viewCount)
                                .put("like_count", item.likeCount).put("channel_follower_count", item.creatorFollowers)
                                .put("channel_id", item.channelId).put("channel_url", item.channelUrl)
                                .put("creator_avatar", item.creatorAvatar)
                            .put("source_url", item.sourceUrl).put("license", item.license)
                            .put("license_url", item.licenseUrl)
                            .put("is_live", item.isLive).put("live_status", item.liveStatus)
                            .put("width", item.width).put("height", item.height))
                        }
                    }
                    prefs.edit().putString("last_query", search).putInt("last_page", requestedPage)
                        .putString("feed_items", durableItems.toString())
                        .putString(cacheKey, raw).putLong(cacheKey + "_at", System.currentTimeMillis()).apply()
                    message = if (videos.isEmpty()) {
                        "No recommendations available right now. Pull to retry."
                    } else {
                        "Recommended for you"
                    }
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (requestId == requestGeneration) {
                if (isGenericHomeDiscoveryQuery(search) && isTransientHomeDiscoveryFailure(error)) {
                    consecutiveEmptyPages = (consecutiveEmptyPages + 1).coerceAtMost(10)
                    if (videos.isNotEmpty() || consecutiveEmptyPages < 3) {
                        retryPage = requestedPage
                        hasMore = true
                        message = if (videos.isEmpty()) "Connection interrupted · retrying discovery…" else "Connection interrupted · finding more videos…"
                    } else {
                        hasMore = false
                        if (refreshMode) {
                            refreshing = false
                            refreshMode = false
                        }
                        message = "Couldn't connect to video sources. Pull to try again."
                    }
                } else {
                    message = if (videos.isEmpty()) {
                        "Recommendations are temporarily unavailable. Pull to retry."
                    } else {
                        "Couldn't load more recommendations. Try again shortly."
                    }
                }
            }
            android.util.Log.e("MobsterFeed", "Feed load failed", error)
        } finally {
            if (requestId == requestGeneration) {
                loading = false
                if (retryPage != null) {
                    val nextPage = retryPage
                    retryScheduled = true
                    val backoffMs = (350L * (1L shl consecutiveEmptyPages.coerceIn(0, 6)))
                        .coerceAtMost(30_000L)
                    scope.launch {
                        delay(backoffMs)
                        if (requestId == requestGeneration) {
                            retryScheduled = false
                            if (!loading) load(search, nextPage, true)
                        }
                    }
                } else if (refreshMode) {
                    refreshing = false
                    refreshMode = false
                }
            }
        }
    }

    // A Home-tab reselect refreshes discovery only when the feed is already at
    // the top. Away from the top it simply returns the user to the beginning.
    fun refreshHomeFeed() {
        scope.launch {
            refreshing = true
            refreshMode = true
            loading = true
            consecutiveEmptyPages = 0
            retryScheduled = false
            requestGeneration += 1
            hasMore = true
            feedQuery = feedQuery.ifBlank { query }
            val prefs = mobsterAccountPreferences(context, "mobster_discovery")
            val refreshPage = maxOf(
                prefs.getInt("home_refresh_seed", 0),
                prefs.getInt("last_page", 0) + 1
            ) + 1
            prefs.edit().putInt("home_refresh_seed", refreshPage).apply()
            page = refreshPage
            listState.animateScrollToItem(0)
            try {
                load(feedQuery, refreshPage, true, force = true)
            } finally {
                if (!retryScheduled && refreshMode) {
                    refreshing = false
                    refreshMode = false
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        val prefs = mobsterAccountPreferences(context, "mobster_discovery")
        val restored = withContext(Dispatchers.IO) {
            runCatching {
                val array = org.json.JSONArray(prefs.getString("feed_items", "[]"))
                buildList {
                    for (i in 0 until array.length()) {
                        val item = array.optJSONObject(i) ?: continue
                        val url = item.optString("url")
                        if (url.startsWith("https://") || url.startsWith("http://")) add(
                            FeedVideo(item.optString("id", url), item.optString("title", "Video"),
                                url, item.optString("thumbnail"), item.optString("uploader"),
                                item.optInt("duration"), item.optString("platform", "Video"),
                                item.optLong("view_count"), item.optLong("like_count"),
                                item.optLong("channel_follower_count"),
                            item.optString("channel_id"), item.optString("channel_url"),
                            item.optString("creator_avatar"), item.optString("source_url"),
                            item.optString("license"), item.optString("license_url"),
                            item.optBoolean("is_live"), item.optString("live_status"), item.optInt("width"), item.optInt("height")
                        ))
                    }
                }
            }.getOrElse { emptyList() }
        }
        val savedQuery = (prefs.getString("last_query", "") ?: "").takeUnless {
            it.equals("popular videos", true) || it.equals("trending videos", true) ||
                it.startsWith("trending videos in ", true) ||
                it.startsWith("popular entertainment videos in ", true)
        }.orEmpty()
        val savedPage = prefs.getInt("last_page", -1)
        if (restored.isNotEmpty() && savedPage >= 0) {
            videos = restored.distinctBy { it.url }
            feedQuery = savedQuery
            page = savedPage
            message = "Restored your feed · finding new videos…"
        }
        loading = false

        val isFirstDiscovery = restored.isEmpty() &&
            !prefs.getBoolean("cold_start_recommendations_initialized", false)
        if (isFirstDiscovery) {
            prefs.edit().putBoolean("cold_start_recommendations_initialized", true).apply()
            query = ""
            feedQuery = ""
            page = 0
            hasMore = true
            load("", 0, false)
            return@LaunchedEffect
        }

        val nextDiscoveryPage = if (restored.isNotEmpty() && savedPage >= 0) {
            maxOf(prefs.getInt("home_refresh_seed", 0), savedPage) + 1
        } else {
            0
        }
        prefs.edit().putInt("home_refresh_seed", nextDiscoveryPage).apply()
        // Keep the last feed visible while requesting a genuinely new discovery
        // lane on every fresh Home entry, rather than replaying the same cached page.
        page = nextDiscoveryPage
        load(savedQuery, nextDiscoveryPage, false)
    }

    // Resolve the visible item and upcoming items concurrently. The shared
    // resolver cache lets the eventual player reuse the exact fresh result.
    LaunchedEffect(videos, activePlayer, playbackTuning.preloadDepth) {
        val activeIndex = activePlayer?.let { active -> videos.indexOfFirst { it.url == active.url } } ?: -1
        val firstIndex = if (activeIndex >= 0) activeIndex + 1 else 0
        val candidates = (firstIndex until minOf(videos.size, firstIndex + playbackTuning.preloadDepth))
            .mapNotNull { index -> videos.getOrNull(index)?.let { index to it } }
        kotlinx.coroutines.coroutineScope {
            candidates.map { (candidateIndex, candidate) ->
                async {
                    try {
                        val headers = JSONObject().apply {
                            put("referer", candidate.url)
                            put("user-agent", runCatching {
                                android.webkit.WebSettings.getDefaultUserAgent(context)
                            }.getOrDefault(""))
                        }.toString()
                        val payload = PlaybackStreamResolver.resolve(context, candidate.url, headers)
                        context.startService(
                            Intent(context, MobsterPlaybackService::class.java).apply {
                                action = MobsterPlaybackService.ACTION_PRELOAD_RESOLVED
                                putExtra(MobsterPlaybackService.EXTRA_PRELOAD_URL, candidate.url)
                                putExtra(MobsterPlaybackService.EXTRA_PRELOAD_TITLE, candidate.title)
                                putExtra(MobsterPlaybackService.EXTRA_PRELOAD_PAYLOAD, payload)
                                putExtra(MobsterPlaybackService.EXTRA_PRELOAD_INDEX, candidateIndex)
                                putExtra(
                                    MobsterPlaybackService.EXTRA_PRELOAD_CURRENT_INDEX,
                                    if (activeIndex >= 0) activeIndex else firstIndex
                                )
                            }
                        )
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        android.util.Log.d("MobsterPreload", "Upcoming feed item resolution deferred", error)
                    }
                }
            }.forEach { it.await() }
        }
    }

    LaunchedEffect(homeReselectKey) {
        if (homeReselectKey > 0) {
            val alreadyAtTop = listState.firstVisibleItemIndex == 0 &&
                listState.firstVisibleItemScrollOffset == 0
            if (alreadyAtTop) refreshHomeFeed()
            else listState.animateScrollToItem(0)
        }
    }

    fun openWebSearch(term: String) {
        val value = term.trim()
        val target = when {
            value.startsWith("https://", true) || value.startsWith("http://", true) -> value
            value.contains(".") && !value.contains(" ") &&
                android.util.Patterns.WEB_URL.matcher(value).matches() -> "https://$value"
            else -> "https://www.google.com/search?q=" + Uri.encode(value)
        }
        context.startActivity(Intent(context, BrowserActivity::class.java).apply {
            putExtra(BrowserActivity.EXTRA_START_URL, target)
        })
    }

    fun submitFeedSearch(term: String) {
        val value = term.trim()
        if (value.isBlank()) return
        val candidateAddress = if (value.startsWith("http://", true) || value.startsWith("https://", true)) {
            value
        } else {
            "https://$value"
        }
        val parsed = runCatching { Uri.parse(candidateAddress) }.getOrNull()
        val host = parsed?.host.orEmpty().lowercase().removePrefix("www.")
        val validDomain = Regex("^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}$")
            .matches(host)
        val isAddress = parsed != null &&
            (parsed.scheme.equals("https", true) || parsed.scheme.equals("http", true)) &&
            validDomain && !value.any { it.isWhitespace() }
        if (isAddress) {
            if (isDirectMediaPageUrl(candidateAddress)) {
                context.startActivity(Intent(context, SearchActivity::class.java).apply {
                    putExtra(SearchActivity.EXTRA_ANALYZE_URL, candidateAddress)
                })
            } else {
                context.startActivity(Intent(context, BrowserActivity::class.java).apply {
                    putExtra(BrowserActivity.EXTRA_START_URL, candidateAddress)
                })
            }
        } else {
            searchLauncher.launch(Intent(context, DiscoverySearchActivity::class.java).apply {
                putExtra(DiscoverySearchActivity.EXTRA_QUERY, value)
            })
        }
    }

    // Select the Home card nearest the viewport centre. Only that card owns
    // the shared player, so scrolling replaces the current source.
    LaunchedEffect(listState, videos, videoItemsStartIndex) {
        snapshotFlow {
            val layout = listState.layoutInfo
            val center = (layout.viewportStartOffset + layout.viewportEndOffset) / 2
            layout.visibleItemsInfo.mapNotNull { info ->
                val video = videos.getOrNull(info.index - videoItemsStartIndex) ?: return@mapNotNull null
                video to abs((info.offset + info.size / 2) - center)
            }.minByOrNull { it.second }?.first
        }.distinctUntilChanged().debounce(180).collect { candidate ->
            if (candidate == null || candidate.url == suppressedAutoPlayUrl) {
                // A Home player is service-owned, so removing its card from the
                // composition does not stop playback by itself. Stop it explicitly.
                if (activePlayer != null) {
                    context.startService(Intent(context, MobsterPlaybackService::class.java)
                        .setAction(MobsterPlaybackService.ACTION_STOP_PLAYBACK))
                    activePlayer = null
                }
            } else if (candidate.url != manuallyClosedVideo && activePlayer?.url != candidate.url) {
                // Stop the previous service-owned item before handing ownership to
                // the newly centred card; otherwise the old audio can outlive its view.
                if (activePlayer != null) {
                    context.startService(Intent(context, MobsterPlaybackService::class.java)
                        .setAction(MobsterPlaybackService.ACTION_STOP_PLAYBACK))
                }
                suppressedAutoPlayUrl = ""
                manuallyClosedVideo = ""
                activePlayer = candidate
            }
        }
    }

    LaunchedEffect(listState, videos, feedQuery, videoItemsStartIndex) {
        var previouslyVisible = emptySet<String>()
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.mapNotNull { info ->
            videos.getOrNull(info.index - videoItemsStartIndex)?.let { video -> (info.index - videoItemsStartIndex) to video }
        } }.collect { visible ->
            val currentUrls = visible.map { it.second.url }.toSet()
            visible.forEach { (position, video) ->
                FeedEngagement.record(context, "impression", video.url, video.title,
                    video.uploader, video.platform, feedQuery,
                    duration = video.duration.toLong(), surface = "home", position = position)
            }
            (previouslyVisible - currentUrls).forEach { url ->
                videos.firstOrNull { it.url == url }?.let { departed ->
                    if (!FeedEngagement.wasWatched(context, departed.url)) {
                        FeedEngagement.record(context, "swipe_away", departed.url, departed.title,
                            departed.uploader, departed.platform, feedQuery,
                            duration = departed.duration.toLong(), surface = "home",
                            position = videos.indexOfFirst { it.url == departed.url })
                    }
                }
            }
            previouslyVisible = currentUrls
        }
    }

    LaunchedEffect(listState, videos.size, hasMore, feedQuery, loading, retryScheduled) {
        if (retryScheduled) return@LaunchedEffect
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .distinctUntilChanged()
            .collect { lastVisible ->
                val total = listState.layoutInfo.totalItemsCount
                if (!loading && hasMore && total > 0 && lastVisible >= total - 6) {
                    load(feedQuery, page + 1, true)
                }
            }
    }

    val pullRefreshState = rememberPullRefreshState(
        refreshing = refreshing,
        onRefresh = { refreshHomeFeed() }
    )
    Box(modifier.fillMaxSize().pullRefresh(pullRefreshState)) {
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = MobsterSpacing.md, vertical = MobsterSpacing.xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary, modifier = Modifier.size(34.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.PlayArrow, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary)
                }
            }
            Text(
                "Mobster",
                modifier = Modifier.padding(start = MobsterSpacing.sm).weight(1f),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            IconButton(onClick = onOpenNotifications) {
                Icon(Icons.Outlined.Notifications, contentDescription = "Notifications")
            }
            IconButton(onClick = onSearch) {
                Icon(Icons.Outlined.Search, contentDescription = "Search")
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = MobsterSpacing.md),
            horizontalArrangement = Arrangement.spacedBy(MobsterSpacing.xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                Modifier.weight(1f).padding(vertical = MobsterSpacing.xs),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    "Watch",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
                Box(
                    Modifier.fillMaxWidth().height(2.dp).background(
                        MaterialTheme.colorScheme.primary,
                        RoundedCornerShape(2.dp)
                    )
                )
            }
            TextButton(onClick = onSearch, modifier = Modifier.weight(1f)) {
                Text("Discover")
            }
            TextButton(onClick = onOpenCommunity, modifier = Modifier.weight(1f)) {
                Text("Connect")
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = MobsterSpacing.md).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            feedCategories.forEach { category ->
                Surface(
                    onClick = {
                        val term = if (category == "For You") "" else "$category videos"
                        query = term
                        feedQuery = term
                        if (term.isNotBlank()) FeedEngagement.record(context, "search", "", term)
                        page = 0; hasMore = true
                        scope.launch { load(term, 0, false) }
                    },
                    shape = RoundedCornerShape(MobsterCorners.control),
                    color = if ((category == "For You" && feedQuery.isBlank()) ||
                        (category != "For You" && feedQuery == "$category videos")) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Text(category, Modifier.heightIn(min = MobsterTouchTarget.minimum).padding(horizontal = MobsterSpacing.md, vertical = MobsterSpacing.xs),
                        style = MaterialTheme.typography.labelLarge,
                        color = if ((category == "For You" && feedQuery.isBlank()) ||
                            (category != "For You" && feedQuery == "$category videos")) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    LazyColumn(
        modifier = Modifier.weight(1f).fillMaxWidth(),
        state = listState,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = 0.dp, top = 0.dp, end = 0.dp, bottom = MobsterSpacing.xl
        ),
        verticalArrangement = Arrangement.spacedBy(MobsterSpacing.sm)
    ) {
        if (message.isNotBlank() && videos.isEmpty() && playlists.isEmpty()) {
            item {
                Text(message, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (videos.isEmpty() && playlists.isEmpty() && loading) {
            items(1, key = { "initial-skeleton-$it" }) { FeedSkeletonCard() }
        }
        items(playlists, key = { "playlist:${it.url}" }) { playlist ->
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MobsterSpacing.md)
                    .clickable {
                        context.startActivity(Intent(context, SearchActivity::class.java).apply {
                            putExtra(SearchActivity.EXTRA_ANALYZE_URL, playlist.url)
                            putExtra(SearchActivity.EXTRA_TITLE, playlist.title)
                        })
                    },
                shape = RoundedCornerShape(MobsterCorners.card),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Row(Modifier.fillMaxWidth().padding(MobsterSpacing.sm),
                    horizontalArrangement = Arrangement.spacedBy(MobsterSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically) {
                    AsyncImage(model = playlist.thumbnail.ifBlank { null }, contentDescription = playlist.title,
                        modifier = Modifier.size(width = 124.dp, height = 84.dp),
                        contentScale = ContentScale.Crop)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(playlist.title, style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        items(videos, key = { it.url }) { video ->
            Box(Modifier.animateItem()) {
            FeedVideoCard(
                video = video,
                isPlaying = activePlayer?.url == video.url,
                isFullscreen = false,
                onFullscreenChange = { enterFullscreen ->
                    if (enterFullscreen) {
                        context.startService(Intent(context, MobsterPlaybackService::class.java)
                            .setAction(MobsterPlaybackService.ACTION_STOP_PLAYBACK))
                        activePlayer = null
                        context.startActivity(Intent(context, VideoPlayerActivity::class.java).apply {
                            putExtra(VideoPlayerActivity.EXTRA_PLAYER_URL, video.url)
                            putExtra(VideoPlayerActivity.EXTRA_PLAYER_TITLE, video.title)
                            putExtra(VideoPlayerActivity.EXTRA_PLAYER_THUMBNAIL, video.thumbnail)
                            putExtra(VideoPlayerActivity.EXTRA_PLAYER_UPLOADER, video.uploader)
                            putExtra(VideoPlayerActivity.EXTRA_PLAYER_PLATFORM, video.platform)
                            putExtra(VideoPlayerActivity.EXTRA_PLAYER_CHANNEL_ID, video.channelId)
                            putExtra(VideoPlayerActivity.EXTRA_PLAYER_CHANNEL_URL, video.channelUrl)
                            putExtra(VideoPlayerActivity.EXTRA_PLAYER_SURFACE, "home")
                            putExtra(
                                VideoPlayerActivity.EXTRA_PLAYER_QUEUE_JSON,
                                encodePlayerQueue(
                                    videos.dropWhile { it.url != video.url }.drop(1)
                                        .filter { !it.isLive && !it.isShort }
                                        .take(20)
                                        .map {
                                            PlayerQueueItem(
                                                url = it.url,
                                                title = it.title,
                                                thumbnail = it.thumbnail,
                                                uploader = it.uploader,
                                                platform = it.platform,
                                                channelId = it.channelId,
                                                channelUrl = it.channelUrl
                                            )
                                        }
                                )
                            )
                            putExtra(VideoPlayerActivity.EXTRA_START_FULLSCREEN, false)
                        })
                    }
                },
                onClosePlayer = {
                    context.startService(Intent(context, MobsterPlaybackService::class.java).setAction(MobsterPlaybackService.ACTION_STOP_PLAYBACK))
                    manuallyClosedVideo = activePlayer?.url.orEmpty()
                    activePlayer = null
                },
                onLike = {
                    val selected = FeedEngagement.toggleReaction(context, "like", video.url, video.title,
                        video.uploader, video.platform, feedQuery, surface = "home",
                        duration = video.duration.toLong(), position = videos.indexOf(video),
                        thumbnail = video.thumbnail)
                    Toast.makeText(context, if (selected) "Added to your likes" else "Like removed", Toast.LENGTH_SHORT).show()
                },
                onDislike = {
                    val selected = FeedEngagement.toggleReaction(context, "dislike", video.url, video.title,
                        video.uploader, video.platform, feedQuery, surface = "home",
                        duration = video.duration.toLong(), position = videos.indexOf(video),
                        thumbnail = video.thumbnail)
                    Toast.makeText(context, if (selected) "Feedback saved · showing less like this" else "Dislike removed", Toast.LENGTH_SHORT).show()
                },
                onSave = {
                    val saved = FeedEngagement.toggleSaved(context, video.url, video.title,
                        video.uploader, video.platform, feedQuery, surface = "home",
                        duration = video.duration.toLong(), position = videos.indexOf(video),
                        thumbnail = video.thumbnail)
                    Toast.makeText(context, if (saved) "Saved to your collection" else "Removed from saved videos", Toast.LENGTH_SHORT).show()
                },
                onPlay = {
                    FeedEngagement.record(context, "watch_start", video.url, video.title, video.uploader, video.platform, feedQuery, duration = video.duration.toLong(), surface = "home", position = videos.indexOf(video), thumbnail = video.thumbnail)
                    rememberWatched(context, video.title)
                    // Explicit user play overrides a previous "Open original" suppression.
                    suppressedAutoPlayUrl = ""
                    manuallyClosedVideo = ""
                    activePlayer = video
                },
                onDownload = { downloadTarget = video },
                onOpen = {
                    // Transfer playback ownership to Browser: stop the Home service
                    // before launching the original source and suppress this card's
                    // automatic restart when the user returns to the feed.
                    suppressedAutoPlayUrl = video.url
                    context.startService(Intent(context, MobsterPlaybackService::class.java)
                        .setAction(MobsterPlaybackService.ACTION_STOP_PLAYBACK))
                    activePlayer = null
                    context.startActivity(Intent(context, BrowserActivity::class.java).apply {
                        putExtra(BrowserActivity.EXTRA_START_URL, video.url)
                    })
                },
                onCopy = { copyFeedLink(context, video.url) }
            )
            }
        }
        if (videos.isNotEmpty() && loading) {
            items(2, key = { "append-skeleton-$it" }) { FeedSkeletonCard() }
        }
        item {
            when {
                loading -> Text("Loading more videos…", Modifier.fillMaxWidth().padding(8.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                retryScheduled -> Text("Finding more videos…", Modifier.fillMaxWidth().padding(8.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                hasMore && videos.isNotEmpty() -> Surface(
                    onClick = { scope.launch { load(feedQuery, page + 1, true) } },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Text("Load more videos", Modifier.padding(15.dp),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
                videos.isNotEmpty() || playlists.isNotEmpty() -> Text("You're all caught up.", Modifier.fillMaxWidth().padding(8.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                !loading -> Surface(
                    onClick = {
                        page = 0
                        hasMore = true
                        scope.launch { load(feedQuery, 0, false) }
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = MobsterTouchTarget.minimum),
                    shape = RoundedCornerShape(MobsterCorners.card),
                    color = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Column(Modifier.padding(MobsterSpacing.md), verticalArrangement = Arrangement.spacedBy(MobsterSpacing.xs)) {
                        Text("No videos loaded", style = MaterialTheme.typography.titleMedium)
                        Text(
                            message.ifBlank { "Discovery returned no videos. Check your connection and retry." },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text("Retry discovery", style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
    }
    androidx.compose.material.pullrefresh.PullRefreshIndicator(
        refreshing = refreshing,
        state = pullRefreshState,
        modifier = Modifier.align(Alignment.TopCenter)
    )
    }
    downloadTarget?.let { video ->
        val cookie = runCatching { CookieManager.getInstance().getCookie(video.url).orEmpty() }.getOrDefault("")
        val headers = JSONObject().apply {
            put("referer", video.url)
            put("user-agent", runCatching { android.webkit.WebSettings.getDefaultUserAgent(context) }.getOrDefault(""))
            if (cookie.isNotBlank()) put("cookie", cookie)
        }.toString()
        DownloadOptionsSheet(
            url = video.url,
            mediaTitle = video.title,
            onDismiss = { downloadTarget = null },
            headersJson = headers,
            thumbnailUrl = video.thumbnail
        )
    }
}

private fun formatFeedCount(value: Long): String = when {
    value >= 1_000_000_000L -> String.format(java.util.Locale.US, "%.1fB", value / 1_000_000_000.0)
    value >= 1_000_000L -> String.format(java.util.Locale.US, "%.1fM", value / 1_000_000.0)
    value >= 1_000L -> String.format(java.util.Locale.US, "%.1fK", value / 1_000.0)
    else -> value.toString()
}

private fun fetchWebSuggestions(query: String): List<String> {
    val connection = (URL("https://suggestqueries.google.com/complete/search?client=firefox&q=" +
        Uri.encode(query)).openConnection() as HttpURLConnection).apply {
        connectTimeout = 2500
        readTimeout = 2500
        requestMethod = "GET"
        setRequestProperty("User-Agent", "Mobster/1.0")
    }
    return try {
        val body = connection.inputStream.bufferedReader().use { it.readText() }
        val root = org.json.JSONArray(body)
        val values = root.optJSONArray(1) ?: return emptyList()
        buildList {
            for (i in 0 until values.length()) {
                val value = values.optString(i).trim()
                if (value.isNotBlank()) add(value)
            }
        }.distinct().take(6)
    } catch (_: Exception) {
        emptyList()
    } finally {
        connection.disconnect()
    }
}

private suspend fun regionalDiscoveryLabel(context: Context): String =
    withContext(Dispatchers.IO) {
        val country = java.util.Locale.getDefault()
            .getDisplayCountry(java.util.Locale.ENGLISH).ifBlank { "India" }
        val granted = androidx.core.content.ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.ACCESS_COARSE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!granted) return@withContext country

        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager
            ?: return@withContext country
        val location = listOf(
            android.location.LocationManager.NETWORK_PROVIDER,
            android.location.LocationManager.PASSIVE_PROVIDER
        ).mapNotNull { provider ->
            runCatching { manager.getLastKnownLocation(provider) }.getOrNull()
        }.maxByOrNull { it.time }?.takeIf {
            it.time > 0L && System.currentTimeMillis() - it.time <= 7L * 24L * 60L * 60L * 1_000L
        } ?: return@withContext country

        val address = runCatching {
            @Suppress("DEPRECATION")
            android.location.Geocoder(context, java.util.Locale.getDefault())
                .getFromLocation(location.latitude, location.longitude, 1)
                ?.firstOrNull()
        }.getOrNull()
        val locality = address?.locality ?: address?.subAdminArea ?: address?.adminArea
        listOf(locality, address?.adminArea, country)
            .filterNotNull().map { it.trim() }.filter { it.isNotBlank() }.distinct()
            .joinToString(" ").ifBlank { country }
    }

private fun findMobsterActivity(context: Context): android.app.Activity? {
    var current: android.content.Context = context
    while (true) {
        if (current is android.app.Activity) return current
        val wrapper = current as? android.content.ContextWrapper ?: return null
        current = wrapper.baseContext
    }
}

@Composable
private fun FeedVideoCard(
    video: FeedVideo,
    isPlaying: Boolean,
    isFullscreen: Boolean,
    onFullscreenChange: (Boolean) -> Unit,
    onClosePlayer: () -> Unit,
    onPlay: () -> Unit,
    onLike: () -> Unit,
    onDislike: () -> Unit,
    onSave: () -> Unit,
    onDownload: () -> Unit,
    onOpen: () -> Unit,
    onCopy: () -> Unit
) {
    val context = LocalContext.current
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val accountToken by YouTubeAccountSession.accessToken.collectAsState()
    val accountProfileRevision by YouTubeAccountSession.profileRevision.collectAsState()
    val actionScope = rememberCoroutineScope()
    var creatorActionBusy by remember(video.channelId) { mutableStateOf(false) }
    var creatorFollowed by remember(video.channelId) {
        mutableStateOf(video.channelId.isNotBlank() && YouTubeAccountClient.isSubscribed(context, video.channelId))
    }
    var liked by remember(video.url) {
        mutableStateOf(FeedEngagement.isLiked(context, video.url))
    }
    var disliked by remember(video.url) { mutableStateOf(FeedEngagement.isDisliked(context, video.url)) }
    var saved by remember(video.url) { mutableStateOf(FeedEngagement.isSaved(context, video.url)) }
    val cloudLiked by MobsterCloudInteractions.likedFlow.collectAsState()
    val cloudDisliked by MobsterCloudInteractions.dislikedFlow.collectAsState()
    val cloudSaved by MobsterCloudInteractions.savedFlow.collectAsState()
    var moreExpanded by remember(video.url) { mutableStateOf(false) }
    var playerIsActuallyPlaying by remember(video.url) { mutableStateOf(false) }
    var playerOverlayVisible by remember(video.url) { mutableStateOf(true) }
    var playerOverlayInteractionRevision by remember(video.url) { mutableIntStateOf(0) }

    fun revealPlayerOverlay() {
        playerOverlayVisible = true
        playerOverlayInteractionRevision += 1
    }

    LaunchedEffect(isPlaying, playerIsActuallyPlaying, playerOverlayVisible, playerOverlayInteractionRevision, moreExpanded) {
        if (!isPlaying) {
            playerIsActuallyPlaying = false
            playerOverlayVisible = true
        } else if (!playerIsActuallyPlaying || moreExpanded) {
            playerOverlayVisible = true
        } else if (playerOverlayVisible) {
            delay(3_000)
            playerOverlayVisible = false
        }
    }

    LaunchedEffect(accountToken, accountProfileRevision, video.channelId, video.url) {
        if (video.platform.contains("youtube", true)) {
            if (accountToken != null) {
                if (video.channelId.isNotBlank()) {
                    creatorFollowed = YouTubeAccountClient.isSubscribed(context, video.channelId)
                }
                liked = FeedEngagement.isLiked(context, video.url) ||
                    YouTubeAccountClient.isVideoLiked(context, video.url)
            } else if (!YouTubeAccountClient.isAccountConnected(context)) {
                creatorFollowed = false
                liked = FeedEngagement.isLiked(context, video.url)
            }
        }
    }

    LaunchedEffect(cloudLiked, cloudDisliked, cloudSaved, accountToken, video.url) {
        val cloudLikeSelected = cloudLiked.any { it.url == video.url }
        liked = if (video.platform.contains("youtube", true) && accountToken != null) {
            cloudLikeSelected || YouTubeAccountClient.isVideoLiked(context, video.url)
        } else cloudLikeSelected
        disliked = cloudDisliked.any { it.url == video.url }
        saved = cloudSaved.any { it.url == video.url }
    }

    fun setLiked(next: Boolean) {
        if (liked == next) return
        liked = next
        if (next) disliked = false
        onLike()
        if (video.platform.contains("youtube", true)) {
            val token = accountToken
            if (token != null) {
                val rating = if (next) "like" else "none"
                actionScope.launch {
                    runCatching { YouTubeAccountClient.rateVideo(token, video.url, rating) }
                        .onSuccess {
                            YouTubeAccountClient.updateLikedVideoCache(context, video.url, rating == "like")
                        }
                        .onFailure {
                            Toast.makeText(context, it.localizedMessage ?: "YouTube like action failed.", Toast.LENGTH_LONG).show()
                        }
                }
            } else if (next) {
                Toast.makeText(context, "This like is saved in Mobster. Connect YouTube in Me to like on YouTube too.", Toast.LENGTH_LONG).show()
            }
        }
    }

    fun toggleCreatorSubscription() {
        val token = accountToken
        if (token.isNullOrBlank()) {
            Toast.makeText(context, "Connect YouTube in Me to subscribe to this channel.", Toast.LENGTH_LONG).show()
            return
        }
        if (video.channelId.isBlank() || creatorActionBusy) return
        val next = !creatorFollowed
        actionScope.launch {
            creatorActionBusy = true
            try {
                YouTubeAccountClient.setSubscription(token, video.channelId, next)
                YouTubeAccountClient.updateSubscriptionCache(context, video.channelId, next, video.uploader)
                creatorFollowed = next
                Toast.makeText(context, if (next) "Subscribed on YouTube" else "Unsubscribed on YouTube", Toast.LENGTH_SHORT).show()
            } catch (error: Exception) {
                Toast.makeText(context, error.localizedMessage ?: "YouTube subscription failed.", Toast.LENGTH_LONG).show()
            } finally {
                creatorActionBusy = false
            }
        }
    }

    fun toggleDislike() {
        disliked = !disliked
        if (disliked) liked = false
        onDislike()
    }

    fun toggleSaved() {
        saved = !saved
        onSave()
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = MobsterSpacing.md)
            .clipToBounds(),
        shape = RoundedCornerShape(MobsterCorners.card),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column(Modifier.fillMaxWidth()) {
            if (isPlaying) {
                val headers = JSONObject().apply {
                    put("referer", video.url)
                    put("user-agent", runCatching { android.webkit.WebSettings.getDefaultUserAgent(context) }.getOrDefault(""))
                }.toString()
                val officialYouTubeId = if (video.platform.contains("youtube", true))
                    youtubeVideoId(video.url) else null
                val playbackStarted = {
                    WatchHistoryStore.record(context, WatchHistoryEntry(
                        url = video.url, title = video.title, thumbnail = video.thumbnail,
                        uploader = video.uploader, platform = video.platform
                    ))
                }
                val downloadAction = {
                    revealPlayerOverlay()
                    onFullscreenChange(false)
                    onDownload()
                }
                val pulseProvider = when (video.platform.trim().lowercase()) {
                    "youtube", "youtube.com", "youtu.be" -> "youtube"
                    else -> video.platform.trim().lowercase()
                }
                val pulseProviderStreamId = mobsterPulseProviderStreamId(pulseProvider, video.id, video.url)
                val pulseStreamId = if (video.isLive) {
                    pulseProviderStreamId?.let { mobsterPulseStreamId(pulseProvider, it) }
                } else null

                // Reserve the exact source aspect ratio before playback starts. The
                // thumbnail and player now occupy identical bounds, avoiding the
                // small-then-expand jump and preventing artificial digital zoom.
                val feedAspectRatio = video.aspectRatio.takeIf { it.isFinite() && it in 0.45f..2.4f }
                    ?: (16f / 9f)
                Box(Modifier.fillMaxWidth().aspectRatio(feedAspectRatio).clipToBounds()) {
                    if (officialYouTubeId != null) {
                        YouTubeCustomPlayer(
                            videoId = officialYouTubeId,
                            mediaTitle = video.title,
                            showPlayerMenu = false,
                            modifier = Modifier.fillMaxSize(),
                            onPlaybackStarted = playbackStarted,
                            isFullscreen = isFullscreen,
                            onToggleFullscreen = { revealPlayerOverlay(); onFullscreenChange(!isFullscreen) },
                            onDownload = downloadAction,
                            onDoubleTapLike = { if (!video.isLive) setLiked(true) },
                            autoplayMuted = false,
                            shouldPlay = isPlaying,
                            onPlayingChanged = { playerIsActuallyPlaying = it },
                            onUserInteraction = ::revealPlayerOverlay
                        )
                    } else {
                        ResolvedMediaPlayer(
                            pageUrl = video.url,
                            mediaTitle = video.title,
                            requestHeadersJson = headers,
                            modifier = Modifier.fillMaxSize(),
                            thumbnailUrl = video.thumbnail,
                            autoplayMuted = false,
                            uploader = video.uploader,
                            platform = video.platform,
                            recommendationSurface = "home",
                            showPlayerMenu = false,
                            isFullscreen = isFullscreen,
                            onToggleFullscreen = { revealPlayerOverlay(); onFullscreenChange(!isFullscreen) },
                            onDoubleTapLike = { if (!video.isLive) setLiked(true) },
                            onDownload = downloadAction,
                            onPlaybackStarted = playbackStarted,
                            onPlayingChanged = { playerIsActuallyPlaying = it },
                            onUserInteraction = ::revealPlayerOverlay
                        )
                    }
                    if (!pulseStreamId.isNullOrBlank()) {
                        MobsterPulseOverlay(
                            streamId = pulseStreamId,
                            provider = pulseProvider,
                            providerStreamId = pulseProviderStreamId.orEmpty(),
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    if (playerOverlayVisible) {
                        Row(
                            modifier = Modifier.align(Alignment.TopCenter)
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.End
                        ) {
                            if (!video.isLive) {
                                IconButton(onClick = { revealPlayerOverlay(); setLiked(!liked) }) {
                                    Icon(
                                        if (liked) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                                        contentDescription = if (liked) "Unlike" else "Like",
                                        tint = if (liked) Color(0xFFFF315D) else Color.White
                                    )
                                }
                            }
                            IconButton(onClick = downloadAction) {
                                Icon(Icons.Outlined.Download, contentDescription = "Download", tint = Color.White)
                            }
                            if (isLandscape) {
                                FeedVideoOverflowMenu(
                                    expanded = moreExpanded,
                                    onExpandedChange = { moreExpanded = it; if (it) revealPlayerOverlay() },
                                    video = video,
                                    liked = liked,
                                    disliked = disliked,
                                    saved = saved,
                                    creatorFollowed = creatorFollowed,
                                    creatorActionBusy = creatorActionBusy,
                                    onToggleCreatorFollow = ::toggleCreatorSubscription,
                                    onToggleLike = { setLiked(!liked) },
                                    onToggleDislike = ::toggleDislike,
                                    onToggleSave = ::toggleSaved,
                                    onDownload = downloadAction,
                                    onShare = { shareFeedVideo(context, video) },
                                    onOpen = onOpen,
                                    onCopy = onCopy,
                                    modifier = Modifier
                                )
                            }
                        }
                        IconButton(
                            onClick = onClosePlayer,
                            modifier = Modifier.align(Alignment.TopStart).padding(4.dp)
                                .background(Color.Black.copy(alpha = 0.55f), CircleShape)
                        ) {
                            Icon(Icons.Outlined.Close, contentDescription = "Close player", tint = Color.White)
                        }
                    }
                }
            } else {
                Box(Modifier.fillMaxWidth()) {
                    AsyncImage(
                        model = video.thumbnail.ifBlank { null },
                        contentDescription = video.title,
                        modifier = Modifier.fillMaxWidth().aspectRatio(video.aspectRatio)
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .pointerInput(video.url, liked) {
                                detectTapGestures(
                                    onTap = { onPlay() },
                                    onDoubleTap = { if (!video.isLive) setLiked(true) }
                                )
                            },
                        contentScale = ContentScale.Crop
                    )
                    if (video.thumbnail.isBlank()) {
                        Box(
                            Modifier.fillMaxWidth().aspectRatio(video.aspectRatio)
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .pointerInput(video.url, liked) {
                                    detectTapGestures(onTap = { onPlay() })
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Outlined.PlayArrow,
                                contentDescription = "Play video",
                                modifier = Modifier.size(54.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    val streamBadge = when {
                        video.isLive -> "LIVE"
                        video.liveStatus == "is_upcoming" -> "UPCOMING"
                        video.liveStatus == "was_live" -> "ENDED"
                        video.isShort -> "SHORT"
                        else -> ""
                    }
                    if (streamBadge.isNotBlank()) {
                        Surface(
                            modifier = Modifier.align(Alignment.TopStart).padding(10.dp),
                            shape = RoundedCornerShape(6.dp),
                            color = if (video.isLive) Color(0xFFD32F2F) else Color.Black.copy(alpha = 0.78f)
                        ) {
                            Text(
                                streamBadge,
                                Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    if (video.duration > 0) {
                        Surface(
                            modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp),
                            shape = RoundedCornerShape(6.dp),
                            color = Color.Black.copy(alpha = 0.78f)
                        ) {
                            Text(
                                "${video.duration / 60}:${(video.duration % 60).toString().padStart(2, '0')}",
                                Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                    IconButton(
                        onClick = onPlay,
                        modifier = Modifier.align(Alignment.Center).size(52.dp)
                            .background(Color.Black.copy(alpha = 0.48f), RoundedCornerShape(50))
                    ) {
                        Icon(Icons.Outlined.PlayArrow, contentDescription = "Play",
                            tint = Color.White, modifier = Modifier.size(32.dp))
                    }
                    if (isLandscape) {
                        FeedVideoOverflowMenu(
                            expanded = moreExpanded,
                            onExpandedChange = { moreExpanded = it },
                            video = video,
                            liked = liked,
                            disliked = disliked,
                            saved = saved,
                            creatorFollowed = creatorFollowed,
                            creatorActionBusy = creatorActionBusy,
                            onToggleCreatorFollow = ::toggleCreatorSubscription,
                            onToggleLike = { setLiked(!liked) },
                            onToggleDislike = ::toggleDislike,
                            onToggleSave = ::toggleSaved,
                            onDownload = onDownload,
                            onShare = { shareFeedVideo(context, video) },
                            onOpen = onOpen,
                            onCopy = onCopy,
                            modifier = Modifier.align(Alignment.TopEnd).padding(4.dp)
                        )
                    }
                    Column(
                        Modifier.align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .background(Color.Black.copy(alpha = 0.58f))
                            .padding(start = MobsterSpacing.md, end = 72.dp, top = MobsterSpacing.sm, bottom = MobsterSpacing.sm)
                    ) {
                        Text(
                            video.title,
                            color = Color.White,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            video.platform,
                            color = Color.White.copy(alpha = 0.82f),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FeedVideoOverflowMenu(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    video: FeedVideo,
    liked: Boolean,
    disliked: Boolean,
    saved: Boolean,
    creatorFollowed: Boolean,
    creatorActionBusy: Boolean,
    onToggleCreatorFollow: () -> Unit,
    onToggleLike: () -> Unit,
    onToggleDislike: () -> Unit,
    onToggleSave: () -> Unit,
    onDownload: () -> Unit,
    onShare: () -> Unit,
    onOpen: () -> Unit,
    onCopy: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    fun openMetadataUrl(url: String) {
        if (!url.startsWith("https://") && !url.startsWith("http://")) return
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }
    var detailsExpanded by remember(video.url) { mutableStateOf(false) }
    Box(modifier) {
        IconButton(
            onClick = { onExpandedChange(true) },
            modifier = Modifier.size(MobsterTouchTarget.minimum)
        ) {
            Icon(Icons.Outlined.MoreVert, contentDescription = "More video actions", tint = Color.White)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { onExpandedChange(false) }) {
            DropdownMenuItem(
                text = { Text(if (saved) "Remove from saved" else "Save") },
                leadingIcon = { Icon(Icons.Outlined.BookmarkBorder, contentDescription = null) },
                onClick = { onExpandedChange(false); onToggleSave() }
            )
            DropdownMenuItem(
                text = { Text("Share") },
                leadingIcon = { Icon(Icons.Outlined.Share, contentDescription = null) },
                onClick = { onExpandedChange(false); onShare() }
            )
            DropdownMenuItem(
                text = { Text("Video details") },
                onClick = { onExpandedChange(false); detailsExpanded = true }
            )
        }
        if (detailsExpanded) {
            AlertDialog(
                onDismissRequest = { detailsExpanded = false },
                title = { Text("Video details") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(MobsterSpacing.xs)) {
                        Text(video.title, style = MaterialTheme.typography.titleMedium)
                        if (video.uploader.isNotBlank()) Text("Creator · ${video.uploader}")
                        Text("Platform · ${video.platform}")
                        if (video.sourceUrl.isNotBlank()) TextButton(onClick = { openMetadataUrl(video.sourceUrl) }) {
                            Text("Open source")
                        }
                        if (video.license.isNotBlank()) {
                            Text("License · ${video.license}")
                            if (video.licenseUrl.isNotBlank()) TextButton(onClick = { openMetadataUrl(video.licenseUrl) }) {
                                Text("Open license")
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { detailsExpanded = false }) { Text("Close") }
                },
            )
        }
    }
}

private fun homeFeedCategories(): List<String> = listOf(
    "For You",
    "Trending",
    "Music",
    "Live"
)

private fun rememberWatched(context: Context, title: String) {
    val prefs = mobsterAccountPreferences(context, "mobster_discovery")
    val history = prefs.getString("watched_titles", "").orEmpty().split("\n")
        .filter { it.isNotBlank() }.toMutableList()
    history.remove(title)
    history.add(0, title)
    prefs.edit().putString("watched_titles", history.take(50).joinToString("\n")).apply()
}

private fun shareFeedVideo(context: Context, video: FeedVideo) {
    FeedEngagement.record(context, "share_intent", video.url, video.title,
        video.uploader, video.platform, surface = "home", duration = video.duration.toLong())
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, video.url)
    }
    runCatching { context.startActivity(Intent.createChooser(send, "Share video")) }
        .onFailure { Toast.makeText(context, "Unable to share this video.", Toast.LENGTH_SHORT).show() }
}

private fun copyFeedLink(context: Context, url: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("Video link", url))
    Toast.makeText(context, "Video link copied", Toast.LENGTH_SHORT).show()
}


@Composable
private fun FeedSkeletonCard() {
    val shape = RoundedCornerShape(MobsterCorners.card)
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(Modifier.padding(MobsterSpacing.md), verticalArrangement = Arrangement.spacedBy(MobsterSpacing.sm)) {
            Box(
                Modifier.fillMaxWidth().height(190.dp).clip(RoundedCornerShape(13.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(38.dp).clip(RoundedCornerShape(50))
                    .background(MaterialTheme.colorScheme.surfaceVariant))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Box(Modifier.fillMaxWidth(0.78f).height(12.dp).clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant))
                    Box(Modifier.fillMaxWidth(0.46f).height(10.dp).clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant))
                }
            }
        }
    }
}
