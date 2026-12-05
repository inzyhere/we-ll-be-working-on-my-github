package com.inzyhere.universalvideoextractor

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.view.MotionEvent
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.VolumeOff
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import android.webkit.WebSettings
import android.webkit.CookieManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.chaquo.python.Python
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import java.util.UUID

internal data class ShortFeedVideo(
    val url: String, val title: String, val thumbnail: String,
    val uploader: String, val platform: String, val duration: Int,
    val creatorFollowers: Long = 0L,
    val channelId: String = "",
    val channelUrl: String = "",
    val creatorAvatar: String = "",
    val likeCount: Long = 0L,
    val sourceUrl: String = "",
    val license: String = "",
    val licenseUrl: String = ""
)

private fun formatShortCount(value: Long): String = when {
    value >= 1_000_000_000L -> String.format(java.util.Locale.US, "%.1fB", value / 1_000_000_000.0)
    value >= 1_000_000L -> String.format(java.util.Locale.US, "%.1fM", value / 1_000_000.0)
    value >= 1_000L -> String.format(java.util.Locale.US, "%.1fK", value / 1_000.0)
    else -> value.toString()
}

/**
 * Canonical identity for a Shorts item. Providers often return the same clip
 * with tracking parameters, short links, or alternate YouTube URL forms.
 */
private fun shortsDedupKey(video: ShortFeedVideo): String {
    youtubeVideoId(video.url)?.let { return "youtube:$it" }
    val parsed = runCatching { android.net.Uri.parse(video.url) }.getOrNull()
    val host = parsed?.host?.lowercase()?.removePrefix("www.").orEmpty()
    val path = parsed?.path.orEmpty().trimEnd('/').ifBlank { "/" }.lowercase()
    if (host.isNotBlank() && path != "/") return "$host$path"
    val title = video.title.trim().lowercase().replace(Regex("\\s+"), " ")
    val creator = video.channelId.ifBlank { video.channelUrl }.ifBlank { video.uploader }
        .trim().lowercase()
    return if (title.isNotBlank() && creator.isNotBlank()) "title:$creator:$title"
        else video.url.substringBefore('?').trimEnd('/').lowercase()
}

private fun isShortFeedCandidate(url: String, duration: Int): Boolean {
    val normalized = url.lowercase()
    val explicitShortRoute = normalized.contains("/shorts/") || normalized.contains("/reel/")
    // Never render a known long-form result in the vertical Shorts player.
    // Unknown duration is not proof that a generic video is a Short.
    if (duration > 180) return false
    if (explicitShortRoute) return true
    return duration in 1..180
}

private fun readSafePlaybackHeaders(json: JSONObject?): Map<String, String> {
    if (json == null) return emptyMap()
    val allowed = setOf("user-agent", "referer", "origin", "accept", "accept-language", "cookie")
    val result = linkedMapOf<String, String>()
    val keys = json.keys()
    while (keys.hasNext()) {
        val key = keys.next()
        val value = json.optString(key).trim()
        if (key.lowercase() in allowed && value.isNotBlank() &&
            value.length <= 4096 && !value.contains('\r') && !value.contains('\n')) {
            result[key] = value
        }
    }
    return result
}

@Composable
internal fun ShortsFeedScreen(
    modifier: Modifier = Modifier,
    initialVideos: List<ShortFeedVideo> = emptyList(),
    initialIndex: Int = 0,
    onBack: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val accountToken by YouTubeAccountSession.accessToken.collectAsState()
    val playbackTuning by MobsterInstantPlaybackEngine.observeTuning(context).collectAsState()
    val playbackCoordinator = remember(context) { ShortsPlaybackCoordinator(context) }
    DisposableEffect(playbackCoordinator) {
        onDispose { playbackCoordinator.release() }
    }
    val scope = rememberCoroutineScope()
    var videos by remember(initialVideos) { mutableStateOf(initialVideos.distinctBy(::shortsDedupKey)) }
    var loading by remember(initialVideos) { mutableStateOf(initialVideos.isEmpty()) }
    // Ignore stale network completions after a refresh or a newer feed request.
    var requestGeneration by remember { mutableIntStateOf(0) }
    var page by remember { mutableIntStateOf(0) }
    var hasMore by remember(initialVideos) { mutableStateOf(initialVideos.isEmpty()) }
    var consecutiveEmptyPages by remember { mutableIntStateOf(0) }
    // Prevent the pager threshold and the delayed empty-page retry from
    // requesting the same next page at the same time.
    var retryScheduled by remember { mutableStateOf(false) }
    var autoScroll by remember {
        mutableStateOf(mobsterAccountPreferences(context, "mobster_shorts")
            .getBoolean("auto_scroll", false))
    }
    val pager = rememberPagerState(initialPage = initialIndex.coerceAtLeast(0), pageCount = { videos.size })
    val lifecycleOwner = LocalLifecycleOwner.current
    var screenResumed by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> screenResumed = true
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> screenResumed = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var error by remember { mutableStateOf("") }
    var downloadTarget by remember { mutableStateOf<ShortFeedVideo?>(null) }
    var lastPage by remember { mutableIntStateOf(-1) }

    suspend fun load(nextPage: Int, append: Boolean) {
        if (loading && append) return
        val requestId = if (append) requestGeneration else ++requestGeneration
        if (!append) consecutiveEmptyPages = 0
        var retryPage: Int? = null
        // Claim the single in-flight slot before the first suspension (cache IO).
        // Previously two callers could both pass the loading check while reading
        // cache, then launch duplicate network searches for the same page.
        loading = true
        error = ""
        try {
            val prefs = mobsterAccountPreferences(context, "mobster_shorts")
            val cacheKey = "shorts_page_$nextPage"
            run {
                val cached = withContext(Dispatchers.IO) { prefs.getString(cacheKey, null) }
                if (requestId != requestGeneration) return
                if (!cached.isNullOrBlank()) runCatching {
                    val cachedJson = JSONObject(cached)
                    // Stale-while-revalidate: show the last known Shorts page immediately,
                    // then refresh it in the background instead of a blank loading screen.
                    if (cachedJson.optBoolean("ok")) {
                        val array = cachedJson.optJSONArray("videos")
                        val restored = buildList {
                            if (array != null) for (i in 0 until array.length()) {
                                val item = array.optJSONObject(i) ?: continue
                                val url = item.optString("url")
                                val duration = item.optInt("duration")
                                if ((url.startsWith("https://") || url.startsWith("http://")) &&
                                    isShortFeedCandidate(url, duration)) {
                                    add(ShortFeedVideo(url, item.optString("title", "Short video"),
                                        item.optString("thumbnail"), item.optString("uploader"),
                                        item.optString("platform", "Video"), duration,
                                        item.optLong("channel_follower_count"), item.optString("channel_id"),
                                        item.optString("channel_url"), item.optString("creator_avatar"),
                                        item.optLong("like_count"), item.optString("source_url"),
                                        item.optString("license"), item.optString("license_url")))
                                }
                            }
                        }
                        if (restored.isNotEmpty()) {
                            videos = (if (append) videos + restored else restored).distinctBy(::shortsDedupKey)
                            page = nextPage
                            hasMore = cachedJson.optBoolean("has_more", true)
                        }
                    }
                }.onFailure { android.util.Log.w("MobsterShorts", "Ignoring invalid Shorts cache", it) }
            }
            if (requestId != requestGeneration) return
            val raw = withContext(Dispatchers.IO) {
                ensureVidzapPython(context)
                scope.launch(Dispatchers.IO) {
                    runCatching { MobsterApi.refreshFollowingRecommendations(context) }
                        .onFailure { android.util.Log.w("MobsterShorts", "Following-based recommendations unavailable; using local ranking", it) }
                }
                if (FeedEngagement.hasPendingCloudRevocation(context)) {
                    scope.launch(Dispatchers.IO) {
                        runCatching { MobsterApi.retryCloudLearningRevocation(context) }
                            .onFailure { android.util.Log.w("MobsterShorts", "Pending cloud revocation retry failed", it) }
                    }
                } else if (FeedEngagement.shouldRefreshCloudSyncConsent(context)) {
                    scope.launch(Dispatchers.IO) {
                        runCatching { MobsterApi.refreshCloudLearningConsent(context) }
                            .onFailure { android.util.Log.w("MobsterShorts", "Optional consent refresh unavailable; continuing locally", it) }
                    }
                } else if (FeedEngagement.cloudLearningSyncEnabled(context) &&
                    FeedEngagement.shouldAttemptCloudModelSync(context)) {
                    scope.launch(Dispatchers.IO) {
                        runCatching { MobsterApi.syncRecommendationModel(context) }
                            .onFailure { android.util.Log.w("MobsterShorts", "Optional recommendation sync unavailable; continuing locally", it) }
                    }
                }
                MobsterCloudInteractions.awaitEngagementEvents()
                val profile = FeedEngagement.profile(context)
                FeedEngagement.addSeenCandidates(profile, videos.map { it.url })
                Python.getInstance().getModule("feed_bridge")
                    .callAttr("search_videos", "", 12, nextPage,
                        profile.toString(), "shorts").toString()
            }
            if (requestId != requestGeneration) return
            val json = JSONObject(raw)
            json.optJSONObject("adaptive_ranker")?.let { model ->
                FeedEngagement.saveAdaptiveRankerModel(context, model)
                if (FeedEngagement.cloudLearningSyncEnabled(context)) {
                    scope.launch(Dispatchers.IO) {
                        runCatching { MobsterApi.publishRecommendationModelIfPromoted(context, model) }
                            .onFailure { android.util.Log.w("MobsterShorts", "Optional recommendation upload failed", it) }
                    }
                }
            }
            if (!json.optBoolean("ok")) {
                // A populated feed should keep searching past sparse/duplicate
                // provider pages. Only stop initial discovery after repeated
                // failures when there is nothing to show the user.
                if (videos.isNotEmpty() || consecutiveEmptyPages < 3) {
                    consecutiveEmptyPages += 1
                    retryPage = nextPage + 1
                    hasMore = true
                    error = if (videos.isEmpty()) "Searching more short-video sources…" else ""
                } else {
                    hasMore = false
                    if (videos.isEmpty()) error = json.optString("error", "Short videos are temporarily unavailable.")
                }
            } else {
                val array = json.optJSONArray("videos")
                val incoming = buildList {
                    if (array != null) for (i in 0 until array.length()) {
                        val item = array.optJSONObject(i) ?: continue
                        val url = item.optString("url")
                        val duration = item.optInt("duration")
                        if ((url.startsWith("https://") || url.startsWith("http://")) &&
                            isShortFeedCandidate(url, duration)) {
                            add(ShortFeedVideo(url, item.optString("title", "Short video"),
                                item.optString("thumbnail"), item.optString("uploader"),
                                item.optString("platform", "Video"), duration,
                                item.optLong("channel_follower_count"), item.optString("channel_id"),
                                item.optString("channel_url"), item.optString("creator_avatar"),
                                item.optLong("like_count"), item.optString("source_url"),
                                        item.optString("license"), item.optString("license_url")))
                        }
                    }
                }
                val enrichedIncoming = if (accountToken != null) {
                    val youtubeUrls = incoming.filter { it.platform.contains("youtube", true) }.map { it.url }
                    if (youtubeUrls.isEmpty()) incoming else {
                        val counts = runCatching {
                            YouTubeAccountClient.loadLikeCounts(accountToken!!, youtubeUrls)
                        }.onFailure {
                            android.util.Log.w("MobsterShorts", "Unable to refresh YouTube like counts", it)
                        }.getOrDefault(emptyMap())
                        val channelIds = incoming.filter { it.platform.contains("youtube", true) }
                            .map { it.channelId }
                        val subscriberCounts = runCatching {
                            YouTubeAccountClient.loadSubscriberCounts(accountToken!!, channelIds)
                        }.onFailure {
                            android.util.Log.w("MobsterShorts", "Unable to refresh YouTube subscriber counts", it)
                        }.getOrDefault(emptyMap())
                        incoming.map { item ->
                            val id = YouTubeAccountClient.videoIdFromUrl(item.url)
                            if (item.platform.contains("youtube", true)) item.copy(
                                likeCount = counts[id] ?: item.likeCount,
                                creatorFollowers = subscriberCounts[item.channelId] ?: item.creatorFollowers
                            ) else item
                        }
                    }
                } else incoming
                val merged = (if (append) videos + enrichedIncoming else enrichedIncoming)
                    .distinctBy(::shortsDedupKey)
                val addedCount = if (append) (merged.size - videos.size).coerceAtLeast(0) else merged.size
                val canRotateDiscovery = json.optBoolean("has_more", false)
                if (addedCount <= 0 && canRotateDiscovery &&
                    (videos.isNotEmpty() || consecutiveEmptyPages < 3)) {
                    // An exhausted/duplicate Shorts lane is not the end of the feed.
                    // Advance through the next topic/offset lanes automatically.
                    consecutiveEmptyPages += 1
                    retryPage = nextPage + 1
                    hasMore = true
                    error = if (videos.isEmpty()) "Finding more short videos…" else ""
                } else {
                    if (addedCount > 0) consecutiveEmptyPages = 0
                    videos = merged
                    page = nextPage
                    hasMore = canRotateDiscovery && (
                        addedCount > 0 || videos.isNotEmpty() || consecutiveEmptyPages < 3
                    )
                    val durableItems = JSONArray().apply {
                        merged.takeLast(400).forEach { item ->
                            put(JSONObject().put("url", item.url).put("title", item.title)
                                .put("thumbnail", item.thumbnail).put("uploader", item.uploader)
                                .put("platform", item.platform).put("duration", item.duration)
                                .put("channel_follower_count", item.creatorFollowers).put("channel_id", item.channelId)
                                .put("channel_url", item.channelUrl).put("creator_avatar", item.creatorAvatar)
                                .put("source_url", item.sourceUrl).put("license", item.license)
                                .put("license_url", item.licenseUrl)
                                .put("like_count", item.likeCount))
                        }
                    }
                    prefs.edit().putInt("last_page", nextPage)
                        .putString("shorts_items", durableItems.toString())
                        .putString(cacheKey, raw)
                        .putLong(cacheKey + "_at", System.currentTimeMillis()).apply()
                    if (videos.isEmpty()) error = "No short videos are available right now. Pull to refresh."
                    if (addedCount <= 0 && canRotateDiscovery &&
                        videos.isEmpty() && consecutiveEmptyPages >= 3) {
                        hasMore = false
                        error = "Shorts sources are temporarily returning no new videos. Pull to retry."
                    }
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            if (requestId == requestGeneration) {
                if (videos.isEmpty()) {
                    error = "Discovery failed (${t.javaClass.simpleName}): ${t.message ?: "No additional details"}"
                }
                if (isTransientDiscoveryFailure(t) &&
                    (videos.isNotEmpty() || consecutiveEmptyPages < 3)
                ) {
                    consecutiveEmptyPages += 1
                    retryPage = nextPage + 1
                    hasMore = true
                } else if (videos.isEmpty()) {
                    hasMore = false
                }
            }
            android.util.Log.e("MobsterShorts", "Short feed failed type=${t.javaClass.simpleName}")
        } finally {
            if (requestId == requestGeneration) {
                loading = false
                retryPage?.let { followingPage ->
                    retryScheduled = true
                    scope.launch {
                        // Back off on repeated empty pages instead of hammering
                        // public indexes, while keeping a populated feed endless.
                        val backoffMs = (350L * (1L shl consecutiveEmptyPages.coerceIn(0, 4)))
                            .coerceAtMost(5_000L)
                        delay(backoffMs)
                        retryScheduled = false
                        if (requestId == requestGeneration && !loading) load(followingPage, true)
                    }
                }
            }
        }
    }

    LaunchedEffect(screenResumed, initialVideos) {
        if (!screenResumed || initialVideos.isNotEmpty()) return@LaunchedEffect
        val prefs = mobsterAccountPreferences(context, "mobster_shorts")
        // A fresh activity/resume starts a new discovery lane instead of
        // replaying the same persisted 8–20 items from the previous session.
        val freshPage = prefs.getInt("refresh_seed", 0) + 1
        prefs.edit().putInt("refresh_seed", freshPage).apply()
        requestGeneration += 1
        playbackCoordinator.resetFeed()
        videos = emptyList()
        page = freshPage
        hasMore = true
        consecutiveEmptyPages = 0
        lastPage = -1
        error = "Finding fresh Shorts across platforms…"
        loading = false
        scope.launch { runCatching { pager.scrollToPage(0) } }
        load(freshPage, false)
    }
    LaunchedEffect(pager.currentPage, videos.size, hasMore, loading, retryScheduled) {
        val current = videos.getOrNull(pager.currentPage)
        if (current != null && lastPage != pager.currentPage) {
            if (lastPage >= 0) videos.getOrNull(lastPage)?.let { previous ->
                FeedEngagement.record(context, "swipe_away", previous.url, previous.title,
                    previous.uploader, previous.platform, duration = previous.duration.toLong(),
                    surface = "shorts", position = lastPage, thumbnail = previous.thumbnail)
            }
            FeedEngagement.record(context, "impression", current.url, current.title,
                current.uploader, current.platform, duration = current.duration.toLong(),
                surface = "shorts", position = pager.currentPage, thumbnail = current.thumbnail)
            lastPage = pager.currentPage
        }
        if (videos.isNotEmpty() && pager.currentPage >= videos.size - 4 &&
            hasMore && !loading && !retryScheduled) {
            load(page + 1, true)
        }
    }

    Box(modifier.fillMaxSize().background(Color.Black)) {
        if (videos.isEmpty() && loading) {
            Column(Modifier.fillMaxSize().padding(MobsterSpacing.md), verticalArrangement = Arrangement.spacedBy(MobsterSpacing.sm)) {
                repeat(2) {
                    Box(Modifier.fillMaxWidth().weight(1f).background(Color.DarkGray, RoundedCornerShape(MobsterCorners.card))) {
                        Column(Modifier.align(Alignment.BottomStart).padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(Modifier.fillMaxWidth(.72f).height(13.dp).background(Color.Gray, RoundedCornerShape(8.dp)))
                            Box(Modifier.fillMaxWidth(.42f).height(10.dp).background(Color.Gray, RoundedCornerShape(8.dp)))
                        }
                    }
                }
            }
        } else if (videos.isNotEmpty()) {
            VerticalPager(
                state = pager,
                modifier = Modifier.fillMaxSize(),
                beyondViewportPageCount = playbackTuning.preloadDepth,
                userScrollEnabled = true,
                key = { index -> videos.getOrNull(index)?.url ?: "short-page-$index" }
            ) { index ->
                val video = videos[index]
                val shouldPrepare = screenResumed && index >= pager.currentPage &&
                    index <= pager.currentPage + playbackTuning.preloadDepth
                ShortVideoPage(
                    video = video,
                    index = index,
                    playbackCoordinator = playbackCoordinator,
                    isActive = index == pager.settledPage && screenResumed,
                    shouldPrepare = shouldPrepare,
                    onEnded = {
                        FeedEngagement.record(context, "watch_complete", video.url, video.title,
                            video.uploader, video.platform, value = video.duration.toLong(),
                            duration = video.duration.toLong(), surface = "shorts", position = index, thumbnail = video.thumbnail)
                        if (autoScroll && index < videos.lastIndex) {
                            scope.launch { pager.animateScrollToPage(index + 1) }
                        }
                    },
                    onLike = { FeedEngagement.toggleReaction(context, "like", video.url, video.title, video.uploader, video.platform,
                        surface = "shorts", duration = video.duration.toLong(), thumbnail = video.thumbnail) },
                    onDislike = { FeedEngagement.toggleReaction(context, "dislike", video.url, video.title, video.uploader, video.platform,
                        surface = "shorts", duration = video.duration.toLong(), thumbnail = video.thumbnail) },
                    onSave = { FeedEngagement.toggleSaved(context, video.url, video.title, video.uploader, video.platform,
                        surface = "shorts", duration = video.duration.toLong(), thumbnail = video.thumbnail) },
                    onNotInterested = { FeedEngagement.record(context, "not_interested", video.url, video.title, video.uploader, video.platform,
                        duration = video.duration.toLong(), surface = "shorts", thumbnail = video.thumbnail) },
                    onDownload = { downloadTarget = video },
                    onOpen = {
                        context.startActivity(Intent(context, VideoPlayerActivity::class.java).apply {
                            putExtra(VideoPlayerActivity.EXTRA_PLAYER_URL, video.url)
                            putExtra(VideoPlayerActivity.EXTRA_PLAYER_TITLE, video.title)
                            putExtra(VideoPlayerActivity.EXTRA_PLAYER_THUMBNAIL, video.thumbnail)
                            putExtra(VideoPlayerActivity.EXTRA_PLAYER_UPLOADER, video.uploader)
                            putExtra(VideoPlayerActivity.EXTRA_PLAYER_PLATFORM, video.platform)
                            putExtra(VideoPlayerActivity.EXTRA_PLAYER_CHANNEL_ID, video.channelId)
                            putExtra(VideoPlayerActivity.EXTRA_PLAYER_CHANNEL_URL, video.channelUrl)
                            putExtra(VideoPlayerActivity.EXTRA_PLAYER_SURFACE, "shorts")
                        })
                    }
                )
            }
        } else {
            Column(Modifier.align(Alignment.Center).padding(MobsterSpacing.xl), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(error.ifBlank { "Shorts unavailable" }, color = Color.White)
                IconButton(onClick = { scope.launch { load(0, false) } }) {
                    Icon(Icons.Outlined.Refresh, contentDescription = "Retry", tint = Color.White)
                }
            }
        }

        Row(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding().padding(horizontal = MobsterSpacing.md, vertical = MobsterSpacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (onBack != null) {
                IconButton(onClick = onBack) {
                    Icon(Icons.Outlined.ArrowBack, contentDescription = "Back to search", tint = Color.White)
                }
            }
            Text(if (initialVideos.isNotEmpty()) "Search Shorts" else "Shorts",
                color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            if (initialVideos.isEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Auto-scroll", color = Color.White, style = MaterialTheme.typography.labelMedium)
                Switch(checked = autoScroll, onCheckedChange = {
                    autoScroll = it
                    mobsterAccountPreferences(context, "mobster_shorts")
                        .edit().putBoolean("auto_scroll", it).apply()
                })
            }
        }
        if (loading && videos.isNotEmpty()) {
            LinearProgressIndicator(Modifier.align(Alignment.BottomCenter).fillMaxWidth())
        }
    }
    downloadTarget?.let { video ->
        val cookie = runCatching { CookieManager.getInstance().getCookie(video.url).orEmpty() }.getOrDefault("")
        val headers = JSONObject().apply {
            put("referer", video.url)
            put("user-agent", runCatching { WebSettings.getDefaultUserAgent(context) }.getOrDefault(""))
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

private fun shortsCreatorKey(video: ShortFeedVideo): String =
    "${video.platform}:" + video.channelId.ifBlank { video.channelUrl }.ifBlank { video.uploader }

@OptIn(UnstableApi::class)
@Composable
private fun ShortVideoPage(
    video: ShortFeedVideo, index: Int, playbackCoordinator: ShortsPlaybackCoordinator,
    isActive: Boolean, shouldPrepare: Boolean, onEnded: () -> Unit, onLike: () -> Unit, onDislike: () -> Unit,
    onSave: () -> Unit, onNotInterested: () -> Unit, onDownload: () -> Unit, onOpen: () -> Unit
) {
    val context = LocalContext.current
    val usesOfficialYouTubePlayer = youtubeVideoId(video.url) != null
    val accountToken by YouTubeAccountSession.accessToken.collectAsState()
    val accountProfileRevision by YouTubeAccountSession.profileRevision.collectAsState()
    val actionScope = rememberCoroutineScope()
    val creatorKey = shortsCreatorKey(video)
    val mobsterCreatorFollows by MobsterCloudInteractions.creatorFollowsFlow.collectAsState()
    var creatorActionBusy by remember(creatorKey) { mutableStateOf(false) }
    var creatorFollowed by remember(creatorKey) {
        mutableStateOf(
            if (video.platform.contains("youtube", true) && video.channelId.isNotBlank())
                YouTubeAccountClient.isSubscribed(context, video.channelId)
            else mobsterCreatorFollows.contains(creatorKey)
        )
    }
    var liked by remember(video.url) {
        mutableStateOf(FeedEngagement.isLiked(context, video.url))
    }
    LaunchedEffect(mobsterCreatorFollows, creatorKey, video.platform) {
        if (!video.platform.contains("youtube", true)) {
            creatorFollowed = mobsterCreatorFollows.contains(creatorKey)
        }
    }
    LaunchedEffect(accountToken, accountProfileRevision, creatorKey, video.url) {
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
    var disliked by remember(video.url) { mutableStateOf(FeedEngagement.isDisliked(context, video.url)) }
    var saved by remember(video.url) { mutableStateOf(FeedEngagement.isSaved(context, video.url)) }
    val cloudLiked by MobsterCloudInteractions.likedFlow.collectAsState()
    val cloudDisliked by MobsterCloudInteractions.dislikedFlow.collectAsState()
    val cloudSaved by MobsterCloudInteractions.savedFlow.collectAsState()
    LaunchedEffect(cloudLiked, cloudDisliked, cloudSaved, accountToken, video.url) {
        val cloudLikeSelected = cloudLiked.any { it.url == video.url }
        liked = if (video.platform.contains("youtube", true) && accountToken != null) {
            cloudLikeSelected || YouTubeAccountClient.isVideoLiked(context, video.url)
        } else cloudLikeSelected
        disliked = cloudDisliked.any { it.url == video.url }
        saved = cloudSaved.any { it.url == video.url }
    }
        var satisfaction by remember(video.url) { mutableStateOf(FeedEngagement.satisfaction(context, video.url, "shorts")) }
    var showSatisfactionDialog by remember(video.url) { mutableStateOf(false) }
    var muted by remember(video.url) { mutableStateOf(false) }
    var subtitlesEnabled by remember(video.url) { mutableStateOf(false) }
    var manuallyPaused by remember(video.url) { mutableStateOf(false) }
    var playbackControlVisible by remember(video.url) { mutableStateOf(false) }
    var moreExpanded by remember(video.url) { mutableStateOf(false) }
    DisposableEffect(playbackCoordinator.player, video.url) {
        val player = playbackCoordinator.player
        val listener = object : Player.Listener {
            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                subtitlesEnabled = tracks.groups.any {
                    it.type == androidx.media3.common.C.TRACK_TYPE_TEXT && it.isSelected
                }
            }
        }
        val listenerAttached = runCatching {
            player.addListener(listener)
            true
        }.getOrDefault(false)
        subtitlesEnabled = runCatching {
            player.currentTracks.groups.any {
                it.type == androidx.media3.common.C.TRACK_TYPE_TEXT && it.isSelected
            }
        }.getOrDefault(false)
        onDispose {
            if (listenerAttached) runCatching { player.removeListener(listener) }
        }
    }
    var showLikeBurst by remember(video.url) { mutableStateOf(false) }
    val tapScope = rememberCoroutineScope()
    var pendingSingleTap by remember(video.url) { mutableStateOf<Job?>(null) }
    fun syncYouTubeRating(rating: String) {
        if (!video.platform.contains("youtube", true)) return
        val token = accountToken
        if (token.isNullOrBlank()) {
            if (rating == "like") Toast.makeText(
                context,
                "This like is saved in Mobster. Connect YouTube in Me to like on YouTube too.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        actionScope.launch {
            runCatching { YouTubeAccountClient.rateVideo(token, video.url, rating) }
                .onSuccess {
                    YouTubeAccountClient.updateLikedVideoCache(context, video.url, rating == "like")
                }
                .onFailure {
                    Toast.makeText(context, it.localizedMessage ?: "YouTube rating action failed.", Toast.LENGTH_LONG).show()
                }
        }
    }
    val likeBurstScale by animateFloatAsState(
        targetValue = if (showLikeBurst) 1.18f else .55f,
        label = "short-like-burst-scale"
    )
    val likeBurstAlpha by animateFloatAsState(
        targetValue = if (showLikeBurst) 1f else 0f,
        label = "short-like-burst-alpha"
    )
    LaunchedEffect(showLikeBurst) {
        if (showLikeBurst) {
            delay(720)
            showLikeBurst = false
        }
    }
    LaunchedEffect(manuallyPaused, playbackControlVisible) {
        if (!manuallyPaused && playbackControlVisible) {
            delay(1_000)
            playbackControlVisible = false
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Box(
            Modifier.fillMaxSize().pointerInput(video.url, liked) {
                var lastTapTime = 0L
                var lastTapX = 0f
                var lastTapY = 0f
                awaitEachGesture {
                    val down = awaitFirstDown(
                        requireUnconsumed = false,
                        pass = PointerEventPass.Initial
                    )
                    val downX = down.position.x
                    val downY = down.position.y
                    var moved = false
                    var tapped = false
                    while (!moved && !tapped) {
                        val event = awaitPointerEvent(PointerEventPass.Final)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        val dx = change.position.x - downX
                        val dy = change.position.y - downY
                        if (change.isConsumed || kotlin.math.sqrt(dx * dx + dy * dy) > viewConfiguration.touchSlop) {
                            moved = true
                        } else if (!change.pressed) {
                            tapped = true
                            val now = change.uptimeMillis
                            val distanceX = downX - lastTapX
                            val distanceY = downY - lastTapY
                            val closeToPrevious = kotlin.math.sqrt(
                                distanceX * distanceX + distanceY * distanceY
                            ) < viewConfiguration.touchSlop * 2f
                            if (lastTapTime > 0L && now - lastTapTime in 1L..300L && closeToPrevious) {
                                pendingSingleTap?.cancel()
                                pendingSingleTap = null
                                if (!liked) {
                                    liked = true
                                    disliked = false
                                    onLike()
                                    syncYouTubeRating("like")
                                }
                                showLikeBurst = false
                                showLikeBurst = true
                                lastTapTime = 0L
                            } else {
                                pendingSingleTap?.cancel()
                                lastTapTime = now
                                lastTapX = downX
                                lastTapY = downY
                                // Wait for the double-tap window; otherwise treat this
                                // as a normal screen-wide play/pause tap.
                                pendingSingleTap = tapScope.launch {
                                    delay(300)
                                    manuallyPaused = !manuallyPaused
                                    playbackControlVisible = true
                                    lastTapTime = 0L
                                    pendingSingleTap = null
                                }
                            }
                        }
                    }
                }
            }
        ) {
            ShortInlinePlayer(
                video = video,
                index = index,
                coordinator = playbackCoordinator,
                modifier = Modifier.fillMaxSize(),
                isActive = isActive,
                shouldPlay = isActive && !manuallyPaused,
                shouldPrepare = shouldPrepare,
                muted = muted,
                onEnded = onEnded,
                onDoubleTapLike = {
                    if (!liked) {
                        liked = true
                        disliked = false
                        onLike()
                        syncYouTubeRating("like")
                    }
                    showLikeBurst = false
                    showLikeBurst = true
                }
            )
        }
        if (showLikeBurst || likeBurstAlpha > 0f) {
            Icon(
                imageVector = Icons.Filled.Favorite,
                contentDescription = "Liked",
                tint = Color(0xFFFF315D).copy(alpha = likeBurstAlpha),
                modifier = Modifier.align(Alignment.Center).size(112.dp).graphicsLayer {
                    scaleX = likeBurstScale
                    scaleY = likeBurstScale
                    alpha = likeBurstAlpha
                }
            )
        }
        AnimatedVisibility(
            visible = manuallyPaused || playbackControlVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.Center)
        ) {
            IconButton(
                onClick = {
                    manuallyPaused = !manuallyPaused
                    playbackControlVisible = true
                },
                modifier = Modifier.size(64.dp)
                    .background(Color.Black.copy(alpha = .38f), RoundedCornerShape(50))
            ) {
                Icon(
                    imageVector = if (manuallyPaused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause,
                    contentDescription = if (manuallyPaused) "Play" else "Pause",
                    tint = Color.White,
                    modifier = Modifier.size(38.dp)
                )
            }
        }
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = MobsterSpacing.md, end = 82.dp, bottom = MobsterSpacing.xxl)) {
            Text(video.title, color = Color.White, style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis)
            // Keep required license attribution, but never expose the provider/source
            // name in the user-facing Shorts overlay.
            if (video.license.isNotBlank()) {
                Text(
                    video.license,
                    modifier = Modifier.clickable(enabled = video.licenseUrl.startsWith("https://")) {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(video.licenseUrl))) }
                    },
                    color = Color.White.copy(alpha = 0.88f),
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (video.creatorAvatar.isNotBlank()) {
                    AsyncImage(model = video.creatorAvatar, contentDescription = "Creator avatar",
                        modifier = Modifier.size(36.dp).clip(CircleShape), contentScale = ContentScale.Crop)
                } else {
                    Surface(modifier = Modifier.size(36.dp), shape = CircleShape,
                        color = Color.White.copy(alpha = .2f)) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(video.uploader.firstOrNull()?.uppercase() ?: "•", color = Color.White)
                        }
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(video.uploader.ifBlank { "Creator unavailable" }, color = Color.White,
                        modifier = Modifier.clickable(enabled = video.channelUrl.startsWith("https://") ||
                            video.channelUrl.startsWith("http://")) {
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(video.channelUrl))) }
                        },
                        style = MaterialTheme.typography.bodySmall, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
                Surface(onClick = {
                    if (video.platform.contains("youtube", true)) {
                        val token = accountToken
                        if (token.isNullOrBlank()) {
                            Toast.makeText(context, "Connect YouTube in Me to subscribe to this channel.", Toast.LENGTH_LONG).show()
                        } else if (!creatorActionBusy) {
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
                    } else if (!creatorActionBusy) {
                        val next = !creatorFollowed
                        if (!MobsterCloudInteractions.ensureSignedIn(
                                context,
                                if (next) "creator_follow" else "creator_unfollow",
                                video.url, video.title, video.uploader, video.platform,
                                video.thumbnail, creatorKey = creatorKey,
                                creatorName = video.uploader, creatorUrl = video.channelUrl
                            )) {
                            Toast.makeText(context, "Sign in to follow creators across your devices.", Toast.LENGTH_LONG).show()
                        } else if (MobsterCloudInteractions.setCreatorFollow(
                                context, creatorKey, video.uploader, video.platform,
                                video.channelUrl, next
                            )) {
                            creatorFollowed = next
                        }
                    }
                }, enabled = video.uploader.isNotBlank() && !creatorActionBusy,
                    shape = RoundedCornerShape(50),
                    color = if (creatorFollowed) Color.White.copy(alpha = .2f) else Color.White) {
                    Text(if (creatorActionBusy) "…" else if (creatorFollowed) "Following" else if (video.platform.contains("youtube", true)) "Subscribe" else "Follow",
                        Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        color = if (creatorFollowed) Color.White else Color.Black,
                        style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        Column(
            Modifier.align(Alignment.CenterEnd).padding(end = 10.dp),
            verticalArrangement = Arrangement.spacedBy(MobsterSpacing.sm),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (!usesOfficialYouTubePlayer) {
                ShortActionButton(
                    Icons.Outlined.ClosedCaption,
                    if (subtitlesEnabled) "Turn subtitles off" else "Turn subtitles on",
                    selected = subtitlesEnabled,
                    selectedColor = Color(0xFFFFD166)
                ) {
                    val player = playbackCoordinator.player
                    val hasTextTracks = runCatching {
                        player.currentTracks.groups.any { group ->
                            group.type == androidx.media3.common.C.TRACK_TYPE_TEXT &&
                                group.isSupported && group.length > 0
                        }
                    }.getOrDefault(false)
                    if (!hasTextTracks) {
                        Toast.makeText(context, "No subtitles available for this video.", Toast.LENGTH_SHORT).show()
                    } else {
                        runCatching {
                            val nextEnabled = !subtitlesEnabled
                            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                                .setTrackTypeDisabled(
                                    androidx.media3.common.C.TRACK_TYPE_TEXT,
                                    !nextEnabled
                                ).build()
                            subtitlesEnabled = nextEnabled
                        }.onFailure {
                            android.util.Log.w("MobsterShorts", "Could not toggle subtitles on the active player type=${it.javaClass.simpleName}")
                            Toast.makeText(context, "Subtitle controls are temporarily unavailable.", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            ShortActionButton(
                if (liked) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                "Like", liked, Color(0xFFFF315D)
            ) {
                liked = !liked
                if (liked) disliked = false
                onLike()
                syncYouTubeRating(if (liked) "like" else "none")
            }
            if (video.likeCount > 0L) {
                Text(formatShortCount(video.likeCount), color = Color.White,
                    style = MaterialTheme.typography.labelSmall)
            }
            ShortActionButton(Icons.Outlined.Share, "Share") {
                FeedEngagement.record(
                    context, "share_intent", video.url, video.title,
                    video.uploader, video.platform, surface = "shorts",
                    duration = video.duration.toLong(), position = index,
                    thumbnail = video.thumbnail
                )
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, video.url)
                }
                runCatching {
                    context.startActivity(Intent.createChooser(send, "Share short"))
                }.onFailure {
                    Toast.makeText(context, "Unable to share this video.", Toast.LENGTH_SHORT).show()
                }
            }
            Box {
                ShortActionButton(Icons.Outlined.MoreVert, "More actions") {
                    moreExpanded = true
                }
                DropdownMenu(
                    expanded = moreExpanded,
                    onDismissRequest = { moreExpanded = false }
                ) {
                    if (!usesOfficialYouTubePlayer) {
                        DropdownMenuItem(
                            text = { Text(if (muted) "Unmute" else "Mute") },
                            leadingIcon = { Icon(if (muted) Icons.Outlined.VolumeOff else Icons.Outlined.VolumeUp, null) },
                            onClick = { moreExpanded = false; muted = !muted }
                        )
                        DropdownMenuItem(
                            text = { Text("Choose subtitle language") },
                            leadingIcon = { Icon(Icons.Outlined.ClosedCaption, null) },
                            onClick = {
                                moreExpanded = false
                                showShortsSubtitleSelectionDialog(context, playbackCoordinator.player)
                                subtitlesEnabled = androidx.media3.common.C.TRACK_TYPE_TEXT !in
                                    playbackCoordinator.player.trackSelectionParameters.disabledTrackTypes
                            }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(if (disliked) "Remove dislike" else "Dislike") },
                        leadingIcon = { Icon(Icons.Outlined.ThumbDown, null) },
                        onClick = {
                            moreExpanded = false
                            disliked = !disliked
                            if (disliked) liked = false
                            onDislike()
                            syncYouTubeRating(if (disliked) "dislike" else "none")
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(if (saved) "Remove from saved" else "Save") },
                        leadingIcon = { Icon(Icons.Outlined.BookmarkBorder, null) },
                        onClick = { moreExpanded = false; saved = !saved; onSave() }
                    )
                    DropdownMenuItem(
                        text = { Text(if (satisfaction.isBlank()) "Feedback" else "Feedback saved") },
                        leadingIcon = { Icon(Icons.Outlined.ThumbUp, null) },
                        onClick = { moreExpanded = false; showSatisfactionDialog = true }
                    )
                    DropdownMenuItem(
                        text = { Text("Not interested") },
                        leadingIcon = { Icon(Icons.Outlined.Block, null) },
                        onClick = { moreExpanded = false; onNotInterested() }
                    )
                    DropdownMenuItem(
                        text = { Text("Download") },
                        leadingIcon = { Icon(Icons.Outlined.Download, null) },
                        onClick = { moreExpanded = false; onDownload() }
                    )
                    DropdownMenuItem(
                        text = { Text("Open full player") },
                        leadingIcon = { Icon(Icons.Outlined.PlayArrow, null) },
                        onClick = { moreExpanded = false; onOpen() }
                    )
                }
            }
        }
        if (showSatisfactionDialog) {
            AlertDialog(
                onDismissRequest = { showSatisfactionDialog = false },
                title = { Text("Was this video useful?") },
                text = { Text("Your answer helps improve your recommendations. You can change it later.") },
                confirmButton = {
                    TextButton(onClick = {
                        satisfaction = FeedEngagement.setSatisfaction(
                            context, video.url, video.title, video.uploader, video.platform,
                            surface = "shorts", duration = video.duration.toLong(),
                            position = index, thumbnail = video.thumbnail, positive = true
                        )
                        showSatisfactionDialog = false
                    }) { Text("Helpful") }
                },
                dismissButton = {
                    Row {
                        if (satisfaction.isNotBlank()) {
                            TextButton(onClick = {
                                satisfaction = FeedEngagement.setSatisfaction(
                                    context, video.url, video.title, video.uploader, video.platform,
                                    surface = "shorts", duration = video.duration.toLong(),
                                    position = index, thumbnail = video.thumbnail,
                                    positive = satisfaction == "positive"
                                )
                                showSatisfactionDialog = false
                            }) { Text("Undo") }
                        }
                        TextButton(onClick = {
                            satisfaction = FeedEngagement.setSatisfaction(
                                context, video.url, video.title, video.uploader, video.platform,
                                surface = "shorts", duration = video.duration.toLong(),
                                position = index, thumbnail = video.thumbnail, positive = false
                            )
                            showSatisfactionDialog = false
                        }) { Text("Not helpful") }
                    }
                }
            )
        }
    }
}

@OptIn(UnstableApi::class)
private fun showShortsSubtitleSelectionDialog(context: Context, player: Player) {
    val available = runCatching {
        player.currentTracks.groups.any { group ->
            group.type == androidx.media3.common.C.TRACK_TYPE_TEXT &&
                group.isSupported && group.length > 0
        }
    }.getOrElse {
        android.util.Log.w("MobsterShorts", "Could not inspect subtitle tracks on the active player type=${it.javaClass.simpleName}")
        false
    }
    if (!available) {
        Toast.makeText(context, "No subtitles available for this video.", Toast.LENGTH_SHORT).show()
        return
    }
    runCatching {
        androidx.media3.ui.TrackSelectionDialogBuilder(
            context, "Subtitles", player, androidx.media3.common.C.TRACK_TYPE_TEXT
        ).build().show()
    }.onFailure {
        android.util.Log.e("MobsterShorts", "Could not open subtitle selector type=${it.javaClass.simpleName}")
        Toast.makeText(context, "Subtitle controls are temporarily unavailable.", Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun ShortActionButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    selected: Boolean = false,
    selectedColor: Color = Color.White,
    onClick: () -> Unit
) {
    val tint by animateColorAsState(
        targetValue = if (selected) selectedColor else Color.White,
        label = "short-action-tint"
    )
    val scale by animateFloatAsState(
        targetValue = if (selected) 1.16f else 1f,
        label = "short-action-scale"
    )
    IconButton(onClick = onClick, modifier = Modifier.size(56.dp)) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = tint,
            modifier = Modifier.size(32.dp).graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
        )
    }
}

private fun isTransientDiscoveryFailure(error: Throwable): Boolean {
    var current: Throwable? = error
    repeat(10) {
        val cause = current ?: return false
        if (cause.javaClass.simpleName in setOf(
                "UnknownHostException", "SocketTimeoutException", "ConnectException",
                "NoRouteToHostException", "EOFException", "InterruptedIOException"
            )
        ) return true
        val message = cause.message.orEmpty().lowercase()
        if (listOf(
                "timed out", "timeout", "connection reset", "connection refused",
                "temporary failure", "network is unreachable", "502", "503", "504", "429"
            ).any { message.contains(it) }
        ) return true
        current = cause.cause
    }
    return false
}

private fun isTransientResolverFailure(message: String): Boolean {
    val value = message.lowercase()
    return listOf(
        "timed out", "timeout", "connection reset", "connection refused",
        "temporary failure", "network is unreachable", "http error 500",
        "http error 502", "http error 503", "http error 504", "429"
    ).any { value.contains(it) }
}

private fun shouldRefreshShortStream(error: androidx.media3.common.PlaybackException): Boolean {
    val codeName = error.errorCodeName.uppercase()
    if (codeName.contains("DRM")) return false
    if (listOf("IO", "SOURCE", "PARSING", "DECODER").any { codeName.contains(it) }) return true
    var cause: Throwable? = error
    repeat(12) {
        val current = cause ?: return false
        if (current is HttpDataSource.InvalidResponseCodeException) {
            return current.responseCode in setOf(401, 403, 404, 410, 416, 429, 500, 502, 503, 504)
        }
        val name = current.javaClass.simpleName
        if (name in setOf(
                "UnknownHostException", "SocketTimeoutException", "ConnectException",
                "NoRouteToHostException", "EOFException", "ParserException",
                "UnrecognizedInputFormatException", "InvalidResponseCodeException"
            )
        ) return true
        cause = current.cause
    }
    return false
}

@Composable
private fun ShortInlinePlayer(
    video: ShortFeedVideo,
    index: Int,
    coordinator: ShortsPlaybackCoordinator,
    modifier: Modifier,
    isActive: Boolean,
    shouldPlay: Boolean,
    shouldPrepare: Boolean,
    muted: Boolean,
    onEnded: () -> Unit,
    onDoubleTapLike: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val pageUrl = video.url
    val thumbnail = video.thumbnail
    val youtubeId = remember(pageUrl) { youtubeVideoId(pageUrl) }
    var prepared by remember(pageUrl) { mutableStateOf(false) }
    var failure by remember(pageUrl) { mutableStateOf("") }
    var buffering by remember(pageUrl) { mutableStateOf(true) }
    var firstFrameRendered by remember(pageUrl) { mutableStateOf(false) }
    var historyRecorded by remember(pageUrl) { mutableStateOf(false) }
    var lastYoutubeWatchSecond by remember(pageUrl) { mutableStateOf(0L) }
    var prepareStartedAt by remember(pageUrl) { mutableStateOf(0L) }
    var resolverRefreshToken by remember(pageUrl) { mutableIntStateOf(0) }

    val resolverHeadersJson = remember(pageUrl) {
        JSONObject().apply {
            put("referer", pageUrl)
            put("user-agent", runCatching { WebSettings.getDefaultUserAgent(context) }.getOrDefault(""))
        }.toString()
    }

    LaunchedEffect(pageUrl, shouldPrepare, resolverRefreshToken) {
        if (youtubeId != null || !shouldPrepare || prepared || failure.isNotBlank()) return@LaunchedEffect
        try {
            val resolverStartedAtMs = SystemClock.elapsedRealtime()
            android.util.Log.i(
                "MobsterPlaybackMetrics",
                "stage=resolve_start surface=shorts attempt=$resolverRefreshToken host=" +
                    runCatching { android.net.Uri.parse(pageUrl).host.orEmpty() }.getOrDefault("unknown")
            )
            val fallbackHeight = when (resolverRefreshToken) {
                0 -> null
                1 -> 720
                else -> 480
            }
            val raw = PlaybackStreamResolver.resolve(
                context,
                pageUrl,
                resolverHeadersJson,
                forceRefresh = resolverRefreshToken > 0,
                preferredVideoCodec = if (resolverRefreshToken > 0) "avc1" else null,
                maxVideoHeight = fallbackHeight
            )
            val result = JSONObject(raw)
            android.util.Log.i(
                "MobsterPlaybackMetrics",
                "stage=resolve_complete surface=shorts attempt=$resolverRefreshToken " +
                    "duration_ms=${SystemClock.elapsedRealtime() - resolverStartedAtMs} " +
                    "success=${result.optBoolean("ok")} provider=${result.optString("provider_id", "unknown")}"
            )
            if (!result.optBoolean("ok")) {
                val detail = result.optString("error", "This source did not provide a playable video stream.")
                val errorCode = result.optString("error_code")
                val requiresOfficialPlayer = errorCode in setOf(
                    "official_player_required", "invalid_source_url", "drm_restricted"
                )
                val transientFailure = result.optBoolean("retryable") || isTransientResolverFailure(detail)
                val canTryLowerQuality = errorCode in setOf(
                    "compatible_stream_unavailable", "compatible_codec_unavailable"
                )
                if (resolverRefreshToken < 2 && (transientFailure || canTryLowerQuality) && !requiresOfficialPlayer) {
                    if (transientFailure) delay(400L * (resolverRefreshToken + 1))
                    android.util.Log.w(
                        "MobsterPlaybackMetrics",
                        "surface=shorts resolver_fallback_retry attempt=${resolverRefreshToken + 1} code=$errorCode"
                    )
                    resolverRefreshToken += 1
                    failure = ""
                } else {
                    failure = when {
                        requiresOfficialPlayer -> "This video must be played on its original platform."
                        errorCode == "authentication_required" || errorCode == "access_denied" ->
                            "This source requires access that Mobster cannot provide. Open the original platform."
                        errorCode == "rate_limited" ->
                            "The provider is temporarily limiting requests. Try again later."
                        else -> "This video couldn't be played right now. Retry or open the original source."
                    }
                }
                return@LaunchedEffect
            }

            val stream = result.optString("url")
            val videoTrack = result.optString("video_url")
            val audioTrack = result.optString("audio_url")
            val streamHeaders = readSafePlaybackHeaders(result.optJSONObject("http_headers"))
            val videoHeaders = readSafePlaybackHeaders(result.optJSONObject("video_headers"))
            val audioHeaders = readSafePlaybackHeaders(result.optJSONObject("audio_headers"))
            val subtitleConfigurations = buildList {
                val subtitleArray = result.optJSONArray("subtitles")
                if (subtitleArray != null) for (subtitleIndex in 0 until subtitleArray.length()) {
                    val track = subtitleArray.optJSONObject(subtitleIndex) ?: continue
                    val trackUrl = track.optString("url")
                    val language = track.optString("language")
                    val mime = when (track.optString("ext").lowercase()) {
                        "vtt" -> MimeTypes.TEXT_VTT
                        "srt" -> MimeTypes.APPLICATION_SUBRIP
                        "ttml" -> MimeTypes.APPLICATION_TTML
                        "ass", "ssa" -> MimeTypes.TEXT_SSA
                        else -> null
                    }
                    if ((trackUrl.startsWith("https://") || trackUrl.startsWith("http://")) && mime != null) {
                        val configuration = MediaItem.SubtitleConfiguration.Builder(android.net.Uri.parse(trackUrl))
                            .setMimeType(mime)
                            .setLanguage(language)
                            .setLabel(track.optString("name").ifBlank { language })
                            .setRoleFlags(androidx.media3.common.C.ROLE_FLAG_SUBTITLE)
                        if (track.optBoolean("is_default", false)) {
                            configuration.setSelectionFlags(androidx.media3.common.C.SELECTION_FLAG_DEFAULT)
                        }
                        add(configuration.build())
                    }
                }
            }

            val mediaItem: MediaItem
            val mediaSource: androidx.media3.exoplayer.source.MediaSource
            val mediaSourceBuildStartedAtMs = SystemClock.elapsedRealtime()
            if (videoTrack.isNotBlank() && audioTrack.isNotBlank()) {
                mediaItem = MediaItem.Builder().setMediaId(pageUrl).setUri(videoTrack)
                    .setMimeType(MobsterInstantPlaybackEngine.inferMimeType(videoTrack, result.optString("mime_type")))
                    .setSubtitleConfigurations(subtitleConfigurations).build()
                val videoSource = MediaPlaybackCache.mediaSourceFactory(context, videoHeaders)
                    .createMediaSource(mediaItem)
                val audioSource = MediaPlaybackCache.mediaSourceFactory(context, audioHeaders)
                    .createMediaSource(MediaItem.fromUri(audioTrack))
                mediaSource = MergingMediaSource(true, videoSource, audioSource)
                android.util.Log.d(
                    "MobsterPlaybackMetrics",
                    "stage=media_source_built surface=shorts mode=merged_tracks " +
                        "media_source_build_ms=${SystemClock.elapsedRealtime() - mediaSourceBuildStartedAtMs}"
                )
            } else if (stream.startsWith("https://") || stream.startsWith("http://")) {
                mediaItem = MediaItem.Builder().setMediaId(pageUrl).setUri(stream)
                    .setMimeType(MobsterInstantPlaybackEngine.inferMimeType(stream, result.optString("mime_type")))
                    .setSubtitleConfigurations(subtitleConfigurations).build()
                mediaSource = MediaPlaybackCache.mediaSourceFactory(context, streamHeaders)
                    .createMediaSource(mediaItem)
                android.util.Log.d(
                    "MobsterPlaybackMetrics",
                    "stage=media_source_built surface=shorts mode=single " +
                        "media_source_build_ms=${SystemClock.elapsedRealtime() - mediaSourceBuildStartedAtMs}"
                )
            } else {
                if (resolverRefreshToken < 2) {
                    resolverRefreshToken += 1
                    failure = ""
                } else {
                    failure = "This video couldn't be played right now. Retry or open the original source."
                }
                return@LaunchedEffect
            }

            android.util.Log.d(
                "MobsterPlaybackMetrics",
                "stage=source_registered surface=shorts resolve_to_register_ms=" +
                    (SystemClock.elapsedRealtime() - resolverStartedAtMs)
            )
            coordinator.register(mediaItem, mediaSource, index)
            prepared = true
            buffering = true
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.e("MobsterShorts", "Short playback preparation failed host=${runCatching { Uri.parse(pageUrl).host }.getOrNull() ?: "unknown"} error=${error.javaClass.simpleName}")
            val detail = error.message ?: "Playback unavailable"
            if (resolverRefreshToken < 2 && isTransientResolverFailure(detail)) {
                delay(400L * (resolverRefreshToken + 1))
                resolverRefreshToken += 1
                failure = ""
            } else {
                failure = "This video couldn't be played right now. Retry or open the original source."
            }
        }
    }

    LaunchedEffect(prepared, isActive, shouldPlay, muted, pageUrl, index) {
        if (prepared) {
            if (shouldPlay) {
                val sourceChanged = coordinator.activate(pageUrl, index, true, muted)
                if (sourceChanged) {
                    firstFrameRendered = false
                    buffering = true
                    prepareStartedAt = SystemClock.elapsedRealtime()
                }
            } else {
                coordinator.deactivate(pageUrl)
            }
        }
    }

    // The coordinator owns one shared ExoPlayer. Only the active page may
    // attribute its position to a video; inactive pager pages must not poll it
    // or accidentally credit the active video's watch time to their own URL.
    LaunchedEffect(shouldPlay, pageUrl) {
        if (youtubeId != null || !shouldPlay) return@LaunchedEffect
        var lastRecordedSecond = 0L
        while (true) {
            val player = coordinator.player
            // A swipe can activate the next page before Media3 completes the
            // source handoff. Do not attribute the previous item's final seconds
            // to the newly active page during that transition.
            if (player.isPlaying && player.currentMediaItem?.mediaId == pageUrl) {
                val second = player.currentPosition / 1000L
                if (second >= lastRecordedSecond + 5L) {
                    FeedEngagement.record(context, "watch_duration", pageUrl, video.title,
                        video.uploader, video.platform, value = second,
                        duration = video.duration.toLong(), surface = "shorts")
                    lastRecordedSecond = second
                }
            }
            delay(1000)
        }
    }

    DisposableEffect(coordinator, pageUrl, isActive) {
        if (youtubeId != null || !isActive) {
            onDispose { }
        } else {
            val player = coordinator.player
            var bufferingStartedAt = 0L
            var bufferingEvents = 0
            var totalBufferingMs = 0L
            val listener = object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    buffering = playbackState == Player.STATE_BUFFERING
                    if (playbackState == Player.STATE_BUFFERING && bufferingStartedAt == 0L) {
                        bufferingStartedAt = SystemClock.elapsedRealtime()
                    } else if (playbackState == Player.STATE_READY && bufferingStartedAt > 0L) {
                        val elapsed = SystemClock.elapsedRealtime() - bufferingStartedAt
                        totalBufferingMs += elapsed
                        bufferingEvents += 1
                        android.util.Log.d("MobsterPlaybackMetrics",
                            "surface=shorts rebuffer_ms=$elapsed events=$bufferingEvents total_ms=$totalBufferingMs")
                        bufferingStartedAt = 0L
                    }
                    if (playbackState == Player.STATE_READY && !historyRecorded) {
                        historyRecorded = true
                        WatchHistoryStore.record(context, WatchHistoryEntry(
                            pageUrl, video.title, thumbnail, video.uploader, video.platform
                        ))
                        FeedEngagement.record(context, "watch_start", pageUrl, video.title,
                            video.uploader, video.platform, duration = video.duration.toLong(),
                            surface = "shorts", thumbnail = thumbnail)
                    }
                    if (playbackState == Player.STATE_ENDED) onEnded()
                }

                override fun onRenderedFirstFrame() {
                    firstFrameRendered = true
                    buffering = false
                    if (prepareStartedAt > 0L) {
                        android.util.Log.i("MobsterPlaybackMetrics",
                            "stage=first_frame surface=shorts activation_to_frame_ms=${SystemClock.elapsedRealtime() - prepareStartedAt}")
                        prepareStartedAt = 0L
                    }
                }

                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    android.util.Log.e("MobsterShorts", "Shorts playback failed host=${runCatching { Uri.parse(pageUrl).host }.getOrNull() ?: "unknown"} error=${error.javaClass.simpleName}")
                    buffering = false
                    if (resolverRefreshToken < 2 && shouldRefreshShortStream(error)) {
                        android.util.Log.w(
                            "MobsterPlaybackMetrics",
                            "surface=shorts stream_refresh_retry attempt=${resolverRefreshToken + 1}"
                        )
                        resolverRefreshToken += 1
                        prepared = false
                        failure = ""
                    } else {
                        failure = "This video couldn't be played after recovery attempts. Open the original source or try another video."
                    }
                }
            }
            player.addListener(listener)
            onDispose { player.removeListener(listener) }
        }
    }

    Box(modifier) {
        if (youtubeId != null) {
            if (isActive) {
                YouTubeCustomPlayer(
                    videoId = youtubeId,
                    modifier = Modifier.fillMaxSize(),
                    onPlaybackStarted = {
                        if (!historyRecorded) {
                            historyRecorded = true
                            WatchHistoryStore.record(context, WatchHistoryEntry(
                                pageUrl, video.title, thumbnail, video.uploader, video.platform
                            ))
                            FeedEngagement.record(context, "watch_start", pageUrl, video.title,
                                video.uploader, video.platform, duration = video.duration.toLong(),
                                surface = "shorts", thumbnail = thumbnail)
                        }
                    },
                    isFullscreen = false,
                    onToggleFullscreen = {},
                    onDownload = {},
                    onDoubleTapLike = onDoubleTapLike,
                    shouldPlay = shouldPlay,
                    onEnded = onEnded,
                    onProgress = { positionMs, _ ->
                        val second = positionMs / 1000L
                        if (second >= lastYoutubeWatchSecond + 5L) {
                            FeedEngagement.record(context, "watch_duration", pageUrl, video.title,
                                video.uploader, video.platform, value = second,
                                duration = video.duration.toLong(), surface = "shorts")
                            lastYoutubeWatchSecond = second
                        }
                    },
                    showFullscreenButton = false
                )
            } else if (thumbnail.isNotBlank()) {
                AsyncImage(model = thumbnail, contentDescription = null,
                    modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
        } else if (!isActive) {
            if (thumbnail.isNotBlank()) {
                AsyncImage(model = thumbnail, contentDescription = null,
                    modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            }
        } else if (failure.isNotBlank()) {
            Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                Column(
                    Modifier.fillMaxWidth().padding(MobsterSpacing.xl),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(MobsterSpacing.sm)
                ) {
                    Text(failure, color = Color.White)
                    Row(horizontalArrangement = Arrangement.spacedBy(MobsterSpacing.sm)) {
                        TextButton(onClick = {
                            failure = ""
                            prepared = false
                            resolverRefreshToken = (resolverRefreshToken + 1).coerceAtMost(2)
                        }) { Text("Retry") }
                        TextButton(onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(pageUrl)))
                            }
                        }) { Text("Open original") }
                    }
                }
            }
        } else if (!prepared) {
            ShortsVideoLoader()
        } else {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    SwipeThroughPlayerView(ctx).apply {
                        player = coordinator.player
                        useController = false
                        resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
                        setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                    }
                },
                update = { view -> view.player = coordinator.player },
                onRelease = { view -> view.player = null }
            )
            if (!firstFrameRendered || buffering) {
                ShortsVideoLoader()
            }
        }
    }
}


private class SwipeThroughPlayerView(context: Context) : PlayerView(context) {
    init {
        // This is a video surface, not a touch controller. Let Compose's
        // VerticalPager own vertical gestures instead of allowing PlayerView
        // to claim the gesture stream after a few page transitions.
        useController = false
        isClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        configureMobsterSubtitleStyle(12f, 0.045f)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean = false
}

@Composable
private fun ShortsVideoLoader() {
    // One viewport-sized loading layer belongs to the active player. Do not
    // compose a second poster/player-shaped card over the same video surface.
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = .52f)),
        contentAlignment = Alignment.Center
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(32.dp),
            color = Color.White,
            strokeWidth = 2.5.dp
        )
    }
}
