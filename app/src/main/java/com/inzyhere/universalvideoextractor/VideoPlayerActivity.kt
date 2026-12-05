package com.inzyhere.universalvideoextractor

import android.annotation.SuppressLint
import android.app.Activity
import android.content.pm.ActivityInfo
import android.util.TypedValue
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.SystemClock
import android.view.View
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.Toast
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import org.json.JSONArray
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.FullscreenExit
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.VolumeOff
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.TextButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material.icons.outlined.Forward10
import androidx.compose.material.icons.outlined.Replay10
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.ui.PlayerView
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.TrackSelectionDialogBuilder
import com.chaquo.python.Python
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt
import org.json.JSONObject

class VideoPlayerActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra(EXTRA_PLAYER_URL).orEmpty()
        val title = intent.getStringExtra(EXTRA_PLAYER_TITLE).orEmpty().ifBlank { "Now playing" }
        val requestHeadersJson = intent.getStringExtra(EXTRA_PLAYER_HEADERS).orEmpty()
        val channelId = intent.getStringExtra(EXTRA_PLAYER_CHANNEL_ID).orEmpty().take(128)
        val channelUrl = intent.getStringExtra(EXTRA_PLAYER_CHANNEL_URL).orEmpty()
            .takeIf(::isValidPlayerUrl).orEmpty()
        val mobsterLiveStreamId = intent.getStringExtra(EXTRA_MOBSTER_LIVE_STREAM_ID)
            ?.takeIf { Regex("[A-Za-z0-9_-]{1,160}").matches(it) }
        val mobsterLiveProvider = intent.getStringExtra(EXTRA_MOBSTER_LIVE_PROVIDER)
            ?.trim()?.lowercase()
            ?.takeIf { Regex("[a-z0-9._-]{1,80}").matches(it) }
        val mobsterLiveProviderStreamId = intent.getStringExtra(EXTRA_MOBSTER_LIVE_PROVIDER_STREAM_ID)
            ?.trim()?.takeIf { it.isNotEmpty() && it.length <= 2048 }
        val recommendationSurface = intent.getStringExtra(EXTRA_PLAYER_SURFACE)
            ?.takeIf { it == "shorts" } ?: "home"
        val upNext = parsePlayerQueue(intent.getStringExtra(EXTRA_PLAYER_QUEUE_JSON).orEmpty())
        if (!isValidPlayerUrl(url)) {
            finish()
            return
        }

        var historyRecorded = false
        val historyEntry = WatchHistoryEntry(
            url = url,
            title = title,
            thumbnail = intent.getStringExtra(EXTRA_PLAYER_THUMBNAIL).orEmpty(),
            uploader = intent.getStringExtra(EXTRA_PLAYER_UPLOADER).orEmpty(),
            platform = intent.getStringExtra(EXTRA_PLAYER_PLATFORM).orEmpty().ifBlank { "Video" }
        )
        setContent {
            MobsterAppTheme {
                PlayerScreen(
                    url = url,
                    title = title,
                    youtubeId = youtubeVideoId(url),
                    requestHeadersJson = requestHeadersJson,
                    uploader = historyEntry.uploader,
                    platform = historyEntry.platform,
                    channelId = channelId,
                    channelUrl = channelUrl,
                    recommendationSurface = recommendationSurface,
                    liveStreamId = mobsterLiveStreamId,
                    liveProvider = mobsterLiveProvider,
                    liveProviderStreamId = mobsterLiveProviderStreamId,
                    upNext = upNext,
                    startFullscreen = intent.getBooleanExtra(EXTRA_START_FULLSCREEN, false),
                    onBack = { finish() },
                    onPlaybackStarted = {
                        if (!historyRecorded) {
                            WatchHistoryStore.record(this, historyEntry)
                            FeedEngagement.record(this, "watch_start", url, title,
                                historyEntry.uploader, historyEntry.platform,
                                surface = recommendationSurface)
                            historyRecorded = true
                        }
                    },
                )
            }
        }
    }

    companion object {
        const val EXTRA_PLAYER_URL = "com.inzyhere.mobster.PLAYER_URL"
        const val EXTRA_PLAYER_TITLE = "com.inzyhere.mobster.PLAYER_TITLE"
        const val EXTRA_PLAYER_THUMBNAIL = "com.inzyhere.mobster.PLAYER_THUMBNAIL"
        const val EXTRA_PLAYER_UPLOADER = "com.inzyhere.mobster.PLAYER_UPLOADER"
        const val EXTRA_PLAYER_PLATFORM = "com.inzyhere.mobster.PLAYER_PLATFORM"
        const val EXTRA_PLAYER_CHANNEL_ID = "com.inzyhere.mobster.PLAYER_CHANNEL_ID"
        const val EXTRA_PLAYER_CHANNEL_URL = "com.inzyhere.mobster.PLAYER_CHANNEL_URL"
        const val EXTRA_PLAYER_HEADERS = "com.inzyhere.mobster.PLAYER_HEADERS"
        const val EXTRA_PLAYER_SURFACE = "com.inzyhere.mobster.PLAYER_SURFACE"
        const val EXTRA_PLAYER_QUEUE_JSON = "com.inzyhere.mobster.PLAYER_QUEUE_JSON"
        const val EXTRA_START_FULLSCREEN = "com.inzyhere.mobster.START_FULLSCREEN"
        const val EXTRA_MOBSTER_LIVE_STREAM_ID = "com.inzyhere.mobster.LIVE_STREAM_ID"
        const val EXTRA_MOBSTER_LIVE_PROVIDER = "com.inzyhere.mobster.LIVE_PROVIDER"
        const val EXTRA_MOBSTER_LIVE_PROVIDER_STREAM_ID = "com.inzyhere.mobster.LIVE_PROVIDER_STREAM_ID"
    }
}


/**
 * Let a vertically scrolling Compose feed reclaim vertical drags from the
 * embedded YouTube WebView. Taps and horizontal player gestures still reach
 * the iframe; a vertical swipe is handed back to the parent scroll container.
 */
/**
 * PlayerView is a display surface here; Compose owns feed scrolling and
 * overlays own playback controls. Do not let the native view capture swipes.
 */
private class SwipeThroughMediaPlayerView(context: Context) : PlayerView(context) {
    init {
        useController = false
        isClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
    }

    // This PlayerView is display-only in the feed. Compose owns gestures and
    // controls; never let the native playback surface become the touch target
    // that blocks the parent LazyColumn while autoplay is active.
    override fun onInterceptTouchEvent(event: MotionEvent): Boolean = false

    override fun dispatchTouchEvent(event: MotionEvent): Boolean = false

    override fun onTouchEvent(event: MotionEvent): Boolean = false
}

private class SwipeAwareYouTubeWebView(context: Context) : WebView(context) {
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                // Do not lock the Compose feed as soon as a finger touches the
                // embedded player. The parent must see the gesture from DOWN so
                // it can start a vertical scroll as soon as touch slop is crossed.
                parent?.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = kotlin.math.abs(event.x - downX)
                val dy = kotlin.math.abs(event.y - downY)
                if (dy > touchSlop && dy > dx) {
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return false
                }
                if (dx > touchSlop && dx > dy) {
                    // Keep horizontal seek/player gestures inside the WebView.
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return super.onTouchEvent(event)
    }
}

internal fun youtubeVideoId(raw: String): String? =
    (MobsterPlaybackRouter.route(raw) as? MobsterPlaybackRouter.Route.OfficialPlayer)?.mediaId

internal data class PlayerQueueItem(
    val url: String,
    val title: String,
    val thumbnail: String = "",
    val uploader: String = "",
    val platform: String = "",
    val channelId: String = "",
    val channelUrl: String = ""
)

internal fun encodePlayerQueue(items: List<PlayerQueueItem>): String =
    JSONArray().apply {
        items.asSequence()
            .filter { isValidPlayerUrl(it.url) }
            .distinctBy { it.url }
            .take(20)
            .forEach { item ->
                put(
                    JSONObject()
                        .put("url", item.url.take(2048))
                        .put("title", item.title.take(300))
                        .put("thumbnail", item.thumbnail.take(2048))
                        .put("uploader", item.uploader.take(160))
                        .put("platform", item.platform.take(80))
                        .put("channelId", item.channelId.take(128))
                        .put("channelUrl", item.channelUrl.take(2048))
                )
            }
    }.toString()

private fun parsePlayerQueue(raw: String): List<PlayerQueueItem> {
    if (raw.isBlank() || raw.length > 100_000) return emptyList()
    val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
    return buildList {
        for (index in 0 until minOf(array.length(), 20)) {
            val item = array.optJSONObject(index) ?: continue
            val url = item.optString("url").take(2048)
            if (!isValidPlayerUrl(url)) continue
            add(
                PlayerQueueItem(
                    url = url,
                    title = item.optString("title", "Video").take(300).ifBlank { "Video" },
                    thumbnail = item.optString("thumbnail").take(2048),
                    uploader = item.optString("uploader").take(160),
                    platform = item.optString("platform").take(80),
                    channelId = item.optString("channelId").take(128),
                    channelUrl = item.optString("channelUrl").take(2048)
                )
            )
        }
    }.distinctBy { it.url }
}

@Composable
private fun PlayerScreen(
    url: String,
    title: String,
    youtubeId: String?,
    requestHeadersJson: String,
    uploader: String,
    platform: String,
    channelId: String,
    channelUrl: String,
    recommendationSurface: String,
    liveStreamId: String?,
    liveProvider: String?,
    liveProviderStreamId: String?,
    upNext: List<PlayerQueueItem>,
    startFullscreen: Boolean,
    onBack: () -> Unit,
    onPlaybackStarted: () -> Unit
) {
    val context = LocalContext.current
    var showDownloadOptions by remember(url) { mutableStateOf(false) }
    var fullscreen by remember(url) { mutableStateOf(startFullscreen) }
    var description by remember(url) { mutableStateOf("") }
    var descriptionExpanded by remember(url) { mutableStateOf(false) }
    var liked by remember(url) { mutableStateOf(FeedEngagement.isLiked(context, url)) }
    var disliked by remember(url) { mutableStateOf(FeedEngagement.isDisliked(context, url)) }
    var saved by remember(url) { mutableStateOf(FeedEngagement.isSaved(context, url)) }
    val playerPreferences = remember(context) {
        context.getSharedPreferences("mobster_player", Context.MODE_PRIVATE)
    }
    var autoplayNext by remember(url) {
        mutableStateOf(playerPreferences.getBoolean("autoplay_next", false))
    }
    var nextNavigationStarted by remember(url) { mutableStateOf(false) }
    val accountToken by YouTubeAccountSession.accessToken.collectAsState()
    val accountProfileRevision by YouTubeAccountSession.profileRevision.collectAsState()
    val mobsterCreatorFollows by MobsterCloudInteractions.creatorFollowsFlow.collectAsState()
    val actionScope = rememberCoroutineScope()
    val isYouTubeCreator = platform.contains("youtube", true)
    val creatorKey = "$platform:" + channelId.ifBlank { channelUrl }.ifBlank { uploader }
    var creatorActionBusy by remember(creatorKey) { mutableStateOf(false) }
    var creatorFollowed by remember(creatorKey) {
        mutableStateOf(
            if (isYouTubeCreator && channelId.isNotBlank()) {
                YouTubeAccountClient.isSubscribed(context, channelId)
            } else {
                mobsterCreatorFollows.contains(creatorKey)
            }
        )
    }

    LaunchedEffect(mobsterCreatorFollows, creatorKey, isYouTubeCreator) {
        if (!isYouTubeCreator) creatorFollowed = mobsterCreatorFollows.contains(creatorKey)
    }
    LaunchedEffect(accountToken, accountProfileRevision, channelId, isYouTubeCreator) {
        if (isYouTubeCreator) {
            creatorFollowed = accountToken != null && channelId.isNotBlank() &&
                YouTubeAccountClient.isSubscribed(context, channelId)
        }
    }

    fun launchQueuedVideo(item: PlayerQueueItem, remaining: List<PlayerQueueItem>) {
        if (nextNavigationStarted) return
        nextNavigationStarted = true
        val nextIntent = Intent(context, VideoPlayerActivity::class.java).apply {
            putExtra(VideoPlayerActivity.EXTRA_PLAYER_URL, item.url)
            putExtra(VideoPlayerActivity.EXTRA_PLAYER_TITLE, item.title)
            putExtra(VideoPlayerActivity.EXTRA_PLAYER_THUMBNAIL, item.thumbnail)
            putExtra(VideoPlayerActivity.EXTRA_PLAYER_UPLOADER, item.uploader)
            putExtra(VideoPlayerActivity.EXTRA_PLAYER_PLATFORM, item.platform)
            putExtra(VideoPlayerActivity.EXTRA_PLAYER_CHANNEL_ID, item.channelId)
            putExtra(VideoPlayerActivity.EXTRA_PLAYER_CHANNEL_URL, item.channelUrl)
            putExtra(VideoPlayerActivity.EXTRA_PLAYER_SURFACE, recommendationSurface)
            putExtra(VideoPlayerActivity.EXTRA_PLAYER_QUEUE_JSON, encodePlayerQueue(remaining))
        }
        runCatching {
            context.startActivity(nextIntent)
            (context as? Activity)?.finish()
        }.onFailure {
            nextNavigationStarted = false
            Toast.makeText(context, "Couldn't open the next video.", Toast.LENGTH_SHORT).show()
        }
    }

    fun advanceQueue() {
        if (autoplayNext) upNext.firstOrNull()?.let { launchQueuedVideo(it, upNext.drop(1)) }
    }

    fun toggleCreatorFollow() {
        if (creatorActionBusy) return
        if (isYouTubeCreator) {
            val token = accountToken
            if (token.isNullOrBlank()) {
                Toast.makeText(context, "Connect YouTube in Me to subscribe to this channel.", Toast.LENGTH_LONG).show()
                return
            }
            if (channelId.isBlank()) return
            val next = !creatorFollowed
            actionScope.launch {
                creatorActionBusy = true
                try {
                    YouTubeAccountClient.setSubscription(token, channelId, next)
                    YouTubeAccountClient.updateSubscriptionCache(context, channelId, next, uploader)
                    creatorFollowed = next
                    Toast.makeText(
                        context,
                        if (next) "Subscribed on YouTube" else "Unsubscribed on YouTube",
                        Toast.LENGTH_SHORT
                    ).show()
                } catch (error: Exception) {
                    Toast.makeText(
                        context,
                        error.localizedMessage ?: "YouTube subscription failed.",
                        Toast.LENGTH_LONG
                    ).show()
                } finally {
                    creatorActionBusy = false
                }
            }
        } else {
            val next = !creatorFollowed
            if (!MobsterCloudInteractions.ensureSignedIn(
                    context,
                    pendingAction = if (next) "creator_follow" else "creator_unfollow",
                    url = url,
                    title = title,
                    creator = uploader,
                    platform = platform,
                    surface = recommendationSurface,
                    creatorKey = creatorKey,
                    creatorName = uploader,
                    creatorUrl = channelUrl
                )
            ) {
                Toast.makeText(context, "Sign in to follow creators across your devices.", Toast.LENGTH_LONG).show()
            } else if (MobsterCloudInteractions.setCreatorFollow(
                    context, creatorKey, uploader, platform, channelUrl, next
                )
            ) {
                creatorFollowed = next
            }
        }
    }
    val activity = context as? Activity
    val originalRequestedOrientation = remember(activity) {
        activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
    val originalSystemUiVisibility = remember(activity) {
        activity?.window?.decorView?.systemUiVisibility ?: View.SYSTEM_UI_FLAG_VISIBLE
    }

    // Fullscreen is a dedicated player surface: lock to landscape, draw edge-to-edge,
    // and hide both system bars. Restore the exact prior window/orientation state on exit.
    DisposableEffect(fullscreen, activity) {
        val window = activity?.window
        val decor = window?.decorView
        if (fullscreen) {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            window?.let { androidx.core.view.WindowCompat.setDecorFitsSystemWindows(it, false) }
            decor?.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
        } else {
            activity?.requestedOrientation = originalRequestedOrientation
            window?.let { androidx.core.view.WindowCompat.setDecorFitsSystemWindows(it, true) }
            decor?.systemUiVisibility = originalSystemUiVisibility
        }
        onDispose {
            activity?.requestedOrientation = originalRequestedOrientation
            decor?.systemUiVisibility = originalSystemUiVisibility
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            if (!fullscreen) {
                Row(
                    Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = MobsterSpacing.md, vertical = MobsterSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack) { Icon(Icons.Outlined.ArrowBack, contentDescription = "Back") }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text("NOW PLAYING", style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                    IconButton(onClick = { fullscreen = true }) {
                        Icon(Icons.Outlined.Fullscreen, contentDescription = "Enter fullscreen")
                    }
                }
            }

            // A single stable player instance serves compact and fullscreen layouts.
            Box(
                modifier = if (fullscreen) Modifier.fillMaxSize()
                    else Modifier.fillMaxWidth().aspectRatio(16f / 9f)
            ) {
                if (youtubeId != null) {
                    // Use YouTube's official embedded player for playback. The
                    // yt-dlp resolver remains the download/metadata path, but a
                    // PO-token or anti-bot challenge must not prevent ordinary
                    // playback when YouTube permits its embed player.
                    YouTubeCustomPlayer(
                        videoId = youtubeId,
                        mediaTitle = title,
                        modifier = Modifier.fillMaxSize(),
                        onPlaybackStarted = onPlaybackStarted,
                        isFullscreen = fullscreen,
                        onToggleFullscreen = { fullscreen = !fullscreen },
                        onDownload = { showDownloadOptions = true },
                        onEnded = { advanceQueue() }
                    )
                } else {
                    ResolvedMediaPlayer(
                        pageUrl = url,
                        mediaTitle = title,
                        requestHeadersJson = requestHeadersJson,
                        modifier = Modifier.fillMaxSize(),
                        uploader = uploader,
                        platform = platform,
                        recommendationSurface = recommendationSurface,
                        onPlaybackStarted = onPlaybackStarted,
                        isFullscreen = fullscreen,
                        onToggleFullscreen = { fullscreen = !fullscreen },
                        onDownload = { showDownloadOptions = true },
                        onMetadata = { description = it },
                        onEnded = { advanceQueue() }
                    )
                }

                if (fullscreen && title.isNotBlank()) {
                    Surface(
                        modifier = Modifier.align(Alignment.TopStart).padding(16.dp),
                        color = androidx.compose.ui.graphics.Color.Black.copy(alpha = .68f),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            title,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            color = androidx.compose.ui.graphics.Color.White,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                        )
                    }
                }

                // Pulse is mounted only for an eligible currently-live session opened in Mobster.
                // Ordinary VOD and third-party playback never receive this layer.
                if (!liveStreamId.isNullOrBlank() &&
                    !liveProvider.isNullOrBlank() &&
                    !liveProviderStreamId.isNullOrBlank()
                ) {
                    MobsterPulseOverlay(
                        streamId = liveStreamId.orEmpty(),
                        provider = liveProvider.orEmpty(),
                        providerStreamId = liveProviderStreamId.orEmpty(),
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            if (!fullscreen) {
                Column(
                    Modifier.weight(1f).fillMaxWidth().navigationBarsPadding()
                        .verticalScroll(rememberScrollState()).padding(MobsterSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                    if (uploader.isNotBlank() || channelId.isNotBlank() || channelUrl.isNotBlank()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Surface(
                                modifier = Modifier.size(40.dp),
                                shape = RoundedCornerShape(50),
                                color = MaterialTheme.colorScheme.surfaceVariant
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        uploader.firstOrNull()?.uppercase() ?: "C",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Text(
                                uploader.ifBlank { "Creator" },
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1
                            )
                            if ((isYouTubeCreator && channelId.isNotBlank()) ||
                                (!isYouTubeCreator && uploader.isNotBlank())
                            ) {
                                Surface(
                                    onClick = ::toggleCreatorFollow,
                                    enabled = !creatorActionBusy,
                                    shape = RoundedCornerShape(50.dp),
                                    color = if (creatorFollowed) MaterialTheme.colorScheme.surfaceVariant
                                        else MaterialTheme.colorScheme.primary,
                                    contentColor = if (creatorFollowed) MaterialTheme.colorScheme.onSurfaceVariant
                                        else MaterialTheme.colorScheme.onPrimary
                                ) {
                                    Text(
                                        when {
                                            creatorActionBusy -> "…"
                                            isYouTubeCreator && creatorFollowed -> "Subscribed"
                                            isYouTubeCreator -> "Subscribe"
                                            creatorFollowed -> "Following"
                                            else -> "Follow"
                                        },
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                }
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (liveStreamId.isNullOrBlank()) {
                            TextButton(onClick = {
                                FeedEngagement.toggleReaction(
                                    context, "like", url, title, uploader, platform,
                                    surface = recommendationSurface
                                )
                                liked = FeedEngagement.isLiked(context, url)
                                disliked = FeedEngagement.isDisliked(context, url)
                            }) {
                                Icon(Icons.Outlined.FavoriteBorder, contentDescription = null,
                                    tint = if (liked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(if (liked) "Liked" else "Like")
                            }
                            TextButton(onClick = {
                                FeedEngagement.toggleReaction(
                                    context, "dislike", url, title, uploader, platform,
                                    surface = recommendationSurface
                                )
                                liked = FeedEngagement.isLiked(context, url)
                                disliked = FeedEngagement.isDisliked(context, url)
                            }) {
                                Icon(Icons.Outlined.ThumbDown, contentDescription = null,
                                    tint = if (disliked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(if (disliked) "Disliked" else "Dislike")
                            }
                        }
                        TextButton(onClick = {
                            saved = FeedEngagement.toggleSaved(
                                context, url, title, uploader, platform,
                                surface = recommendationSurface
                            )
                        }) {
                            Icon(Icons.Outlined.BookmarkBorder, contentDescription = null,
                                tint = if (saved) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(if (saved) "Saved" else "Save")
                        }
                        TextButton(onClick = {
                            FeedEngagement.record(
                                context, "share_intent", url, title, uploader, platform,
                                surface = recommendationSurface
                            )
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, url)
                            }
                            runCatching {
                                context.startActivity(Intent.createChooser(send, "Share video"))
                            }.onFailure {
                                Toast.makeText(context, "Unable to share this video.", Toast.LENGTH_SHORT).show()
                            }
                        }) {
                            Icon(Icons.Outlined.Share, contentDescription = null)
                            Text("Share")
                        }
                    }
                    if (description.isNotBlank()) {
                        Text(
                            description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = if (descriptionExpanded) Int.MAX_VALUE else 4
                        )
                        if (description.length > 180) {
                            Text(
                                if (descriptionExpanded) "Show less" else "Show more",
                                modifier = Modifier.clickable { descriptionExpanded = !descriptionExpanded },
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    } else {
                        Text(
                            "Description isn't available from this source.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (upNext.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(MobsterSpacing.xs)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "Up next",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Spacer(Modifier.weight(1f))
                                Text("Autoplay", style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Switch(
                                    checked = autoplayNext,
                                    onCheckedChange = {
                                        autoplayNext = it
                                        playerPreferences.edit().putBoolean("autoplay_next", it).apply()
                                    }
                                )
                            }
                            upNext.take(5).forEachIndexed { index, item ->
                                Surface(
                                    onClick = { launchQueuedVideo(item, upNext.drop(index + 1)) },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(MobsterCorners.card),
                                    color = MaterialTheme.colorScheme.surfaceVariant
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(MobsterSpacing.xs),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(MobsterSpacing.sm)
                                    ) {
                                        if (item.thumbnail.startsWith("https://") || item.thumbnail.startsWith("http://")) {
                                            AsyncImage(
                                                model = item.thumbnail,
                                                contentDescription = item.title,
                                                modifier = Modifier.size(width = 112.dp, height = 63.dp)
                                                    .clip(RoundedCornerShape(MobsterCorners.control)),
                                                contentScale = ContentScale.Crop
                                            )
                                        } else {
                                            Box(
                                                modifier = Modifier.size(width = 112.dp, height = 63.dp)
                                                    .background(MaterialTheme.colorScheme.surface,
                                                        RoundedCornerShape(MobsterCorners.control)),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(Icons.Outlined.PlayArrow, contentDescription = null)
                                            }
                                        }
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(item.title, style = MaterialTheme.typography.titleSmall,
                                                maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                            Text(item.uploader.ifBlank { item.platform },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(MobsterSpacing.sm))
                    Button(
                        onClick = { showDownloadOptions = true },
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                        shape = RoundedCornerShape(MobsterCorners.card)
                    ) {
                        Icon(Icons.Outlined.Download, contentDescription = null)
                        Text("  Check download options")
                    }
                    OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) {
                        Text("Close player")
                    }
                }
            }
        }
    }

    if (showDownloadOptions) {
        DownloadOptionsSheet(
            url = url,
            mediaTitle = title,
            onDismiss = { showDownloadOptions = false },
            headersJson = requestHeadersJson
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun YouTubeCustomPlayer(
    videoId: String,
    mediaTitle: String = "",
    showPlayerMenu: Boolean = true,
    modifier: Modifier = Modifier,
    onPlaybackStarted: () -> Unit,
    isFullscreen: Boolean,
    onToggleFullscreen: () -> Unit,
    onDownload: () -> Unit,
    onDoubleTapLike: (() -> Unit)? = null,
    autoplayMuted: Boolean = false,
    shouldPlay: Boolean? = null,
    onEnded: (() -> Unit)? = null,
    onProgress: ((positionMs: Long, durationMs: Long) -> Unit)? = null,
    showFullscreenButton: Boolean = true,
    externalPlaybackControl: Boolean = false,
    onPlayingChanged: (Boolean) -> Unit = {},
    onUserInteraction: () -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var webView by remember(videoId) { mutableStateOf<WebView?>(null) }
    DisposableEffect(lifecycleOwner, webView) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                webView?.evaluateJavascript("mobsterPause()", null)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var playing by remember(videoId) { mutableStateOf(false) }
    var ended by remember(videoId) { mutableStateOf(false) }
    var playerReady by remember(videoId) { mutableStateOf(false) }
    var currentPositionMs by remember(videoId) { mutableStateOf(0L) }
    var totalDurationMs by remember(videoId) { mutableStateOf(0L) }
    var muted by remember(videoId) { mutableStateOf(autoplayMuted) }
    var captionsEnabled by remember(videoId) { mutableStateOf(false) }
    var playerMenuExpanded by remember(videoId) { mutableStateOf(false) }
    var fullscreenControlsVisible by remember(videoId) { mutableStateOf(true) }
    var controlsInteractionVersion by remember(videoId) { mutableIntStateOf(0) }
    var playbackFeedback by remember(videoId) { mutableStateOf("") }
    var feedbackVersion by remember(videoId) { mutableIntStateOf(0) }
    fun showPlaybackFeedback(value: String) {
        playbackFeedback = value
        feedbackVersion += 1
    }
    LaunchedEffect(feedbackVersion) {
        if (playbackFeedback.isNotBlank()) {
            delay(700)
            playbackFeedback = ""
        }
    }
    fun revealFullscreenControls() {
        fullscreenControlsVisible = true
        controlsInteractionVersion += 1
    }

    LaunchedEffect(isFullscreen) {
        revealFullscreenControls()
    }
    LaunchedEffect(playing) {
        if (!playing) revealFullscreenControls()
    }
    LaunchedEffect(isFullscreen, fullscreenControlsVisible, controlsInteractionVersion, playing) {
        if (fullscreenControlsVisible && playing) {
            delay(3_000)
            fullscreenControlsVisible = false
        }
    }

    LaunchedEffect(webView, playerReady, shouldPlay) {
        val activeWebView = webView
        if (activeWebView != null && playerReady && shouldPlay != null) {
            activeWebView.evaluateJavascript(
                if (shouldPlay) "mobsterPlay()" else "mobsterPause()",
                null
            )
        }
    }

    // Progress polling is only useful while this player is visible. Suspend the
    // WebView bridge loop when the Activity is backgrounded to avoid waking it
    // every 400 ms while playback is already paused.
    LaunchedEffect(webView, lifecycleOwner) {
        if (webView != null) {
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    webView?.evaluateJavascript("mobsterGetProgress()") { raw ->
                        val payload = runCatching {
                            org.json.JSONTokener(raw).nextValue() as? String
                        }.getOrNull()
                        val values = payload?.let {
                            runCatching { org.json.JSONArray(it) }.getOrNull()
                        }
                        if (values != null && values.length() >= 2) {
                            val position = (values.optDouble(0, 0.0) * 1000.0)
                                .toLong().coerceAtLeast(0L)
                            val duration = (values.optDouble(1, 0.0) * 1000.0)
                                .toLong().coerceAtLeast(0L)
                            currentPositionMs = position
                            totalDurationMs = duration
                            onProgress?.invoke(position, duration)
                        }
                        // Keep the JavaScript callback's return type explicitly Unit.
                        Unit
                    }
                    kotlinx.coroutines.delay(400)
                }
            }
        }
    }

    Box(
        modifier.fillMaxSize().then(
            if (isFullscreen) Modifier.pointerInput(isFullscreen, onToggleFullscreen) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var totalX = 0f
                    var totalY = 0f
                    var lastPosition = down.position
                    var downwardDrag = false
                    var released = false
                    do {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        val delta = change.position - lastPosition
                        totalX += delta.x
                        totalY += delta.y
                        lastPosition = change.position
                        if (!downwardDrag && totalY > viewConfiguration.touchSlop &&
                            totalY > kotlin.math.abs(totalX) * 1.2f
                        ) downwardDrag = true
                        if (downwardDrag) change.consume()
                        released = !change.pressed
                    } while (!released)
                    if (downwardDrag && totalY > size.height * 0.16f) onToggleFullscreen()
                }
            } else Modifier
        )
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { viewContext ->
                SwipeAwareYouTubeWebView(viewContext).apply {
                    webView = this
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    // WebView defaults to an opaque surface even when the HTML
                    // body is transparent; clear it so the poster/video has no
                    // black or white control-panel rectangle behind it.
                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.mediaPlaybackRequiresUserGesture = false
                    webChromeClient = WebChromeClient()
                    webViewClient = WebViewClient()
                    addJavascriptInterface(object {
                        @android.webkit.JavascriptInterface
                        fun onPlayerReady() {
                            context.mainExecutor.execute { playerReady = true }
                        }

                        @android.webkit.JavascriptInterface
                        fun onPlayerStateChanged(state: Int) {
                            context.mainExecutor.execute {
                                val wasPlaying = playing
                                playing = state == 1
                                onPlayingChanged(state == 1)
                                if (state == 1) {
                                    ended = false
                                    onPlaybackStarted()
                                }
                                if (state == 0) {
                                    ended = true
                                    if (totalDurationMs > 0L) currentPositionMs = totalDurationMs
                                    if (wasPlaying) onEnded?.invoke()
                                }
                            }
                        }

                        @android.webkit.JavascriptInterface
                        fun onCaptionsChanged(enabled: Boolean) {
                            context.mainExecutor.execute { captionsEnabled = enabled }
                        }
                    }, "MobsterBridge")
                    val html = """
                        <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1">
                        <style>
                          html,body,#player{margin:0;width:100%;height:100%;background:transparent;overflow:hidden}
                          #player-error{display:none;position:absolute;left:0;right:0;bottom:0;padding:12px;
                            background:rgba(0,0,0,.88);color:#fff;font:14px sans-serif;z-index:10}
                        </style></head>
                        <body><div id="player"></div><div id="player-error"></div>
                        <script>
                          var mobsterPlayer;
                          function onYouTubeIframeAPIReady(){
                            mobsterPlayer=new YT.Player('player',{
                              width:'100%',height:'100%',videoId:'$videoId',
                              playerVars:{playsinline:1,controls:0,disablekb:0,rel:0,enablejsapi:1,
                                origin:'https://www.youtube-nocookie.com'},
                              events:{
                                onReady:function(){
                                  window.mobsterReady=true;
                                  // WebView autoplay can leave the IFrame API at zero volume
                                  // even when Mobster did not request muted playback.
                                  if(!mobsterInitialMuted){
                                    mobsterPlayer.unMute();
                                    mobsterPlayer.setVolume(100);
                                  }
                                  MobsterBridge.onPlayerReady();
                                  window.setTimeout(mobsterEnableDefaultCaptions,700);
                                },
                                onStateChange:function(event){MobsterBridge.onPlayerStateChanged(event.data);},
                                onError:function(event){
                                  var box=document.getElementById('player-error');
                                  if(box){box.textContent='YouTube cannot play this video here (error '+event.data+'). Try opening the original video in YouTube.';box.style.display='block';}
                                }
                              }
                            });
                          }
                          var mobsterInitialMuted = $autoplayMuted;
                          function mobsterPlay(){if(mobsterPlayer){if(mobsterInitialMuted){mobsterPlayer.mute();mobsterInitialMuted=false;}mobsterPlayer.playVideo();}}
                          function mobsterPause(){if(mobsterPlayer)mobsterPlayer.pauseVideo();}
                          function mobsterReplay(){if(mobsterPlayer){mobsterPlayer.seekTo(0,true);mobsterPlayer.playVideo();}}
                          function mobsterSeek(seconds){if(mobsterPlayer)mobsterPlayer.seekTo(Math.max(0,seconds),true);}
                          function mobsterSeekRelative(delta){if(mobsterPlayer)mobsterPlayer.seekTo(Math.max(0,mobsterPlayer.getCurrentTime()+delta),true);}
                          function mobsterGetProgress(){
                            if(!mobsterPlayer)return JSON.stringify([0,0]);
                            return JSON.stringify([mobsterPlayer.getCurrentTime()||0,mobsterPlayer.getDuration()||0]);
                          }
                          function mobsterEnableDefaultCaptions(){
                            if(!mobsterPlayer)return false;
                            try {
                              mobsterPlayer.loadModule('captions');
                              var applyDefault=function(){
                                try {
                                  var tracks=mobsterPlayer.getOption('captions','tracklist')||[];
                                  var preferred=tracks.find(function(track){return track&&track.isDefault===true;});
                                  if(preferred){
                                    mobsterPlayer.setOption('captions','track',preferred);
                                    MobsterBridge.onCaptionsChanged(true);
                                    return true;
                                  }
                                } catch(e) {}
                                return false;
                              };
                              if(applyDefault())return true;
                              window.setTimeout(function(){if(!applyDefault())MobsterBridge.onCaptionsChanged(false);},900);
                            } catch(e) {}
                            return false;
                          }
                          function mobsterToggleMute(){
                            if(!mobsterPlayer)return false;
                            if(mobsterPlayer.isMuted())mobsterPlayer.unMute();else mobsterPlayer.mute();
                            return mobsterPlayer.isMuted();
                          }
                          function mobsterToggleCaptions(){
                            if(!mobsterPlayer)return 'unavailable';
                            try {
                              var current=mobsterPlayer.getOption('captions','track');
                              if(current&&current.languageCode){
                                mobsterPlayer.unloadModule('captions');
                                return 'off';
                              }
                              mobsterPlayer.loadModule('captions');
                              var applyFirstTrack=function(){
                                try {
                                  var tracks=mobsterPlayer.getOption('captions','tracklist')||[];
                                  var preferred=tracks.find(function(track){return track&&track.isDefault===true;});
                                  if(preferred){
                                    mobsterPlayer.setOption('captions','track',preferred);
                                    MobsterBridge.onCaptionsChanged(true);
                                    return true;
                                  }
                                } catch(e) {}
                                return false;
                              };
                              if(applyFirstTrack())return 'on';
                              window.setTimeout(function(){
                                if(!applyFirstTrack())MobsterBridge.onCaptionsChanged(false);
                              },600);
                              return 'loading';
                            } catch(e) {}
                            return 'unavailable';
                          }
                          var tag=document.createElement('script');tag.src='https://www.youtube.com/iframe_api';
                          document.head.appendChild(tag);
                        </script></body></html>
                    """.trimIndent()
                    loadDataWithBaseURL("https://www.youtube-nocookie.com", html, "text/html", "UTF-8", null)
                }
            },
            update = { webView = it }
        )

        if (!playerReady) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                androidx.compose.material3.CircularProgressIndicator(
                    modifier = Modifier.size(34.dp),
                    color = androidx.compose.ui.graphics.Color.White,
                    strokeWidth = 2.5.dp
                )
            }
        }

        if (!externalPlaybackControl) {
            Box(
                Modifier.fillMaxSize().pointerInput(videoId, playing, isFullscreen) {
                    detectTapGestures(
                        onTap = {
                            onUserInteraction()
                            if (!fullscreenControlsVisible) {
                                revealFullscreenControls()
                            } else if (isFullscreen) {
                                revealFullscreenControls()
                            } else if (playing) {
                                webView?.evaluateJavascript("mobsterPause()", null)
                                showPlaybackFeedback("pause")
                            } else {
                                val shouldReplay = ended || (totalDurationMs > 0L &&
                                    currentPositionMs >= (totalDurationMs - 750L).coerceAtLeast(0L))
                                webView?.evaluateJavascript(if (shouldReplay) "mobsterReplay()" else "mobsterPlay()", null)
                                if (shouldReplay) {
                                    ended = false
                                    currentPositionMs = 0L
                                }
                                showPlaybackFeedback("play")
                                onPlaybackStarted()
                            }
                        },
                        onDoubleTap = { point ->
                            onUserInteraction()
                            revealFullscreenControls()
                            if (onDoubleTapLike != null) {
                                onDoubleTapLike.invoke()
                            } else {
                                val forward = point.x >= size.width / 2f
                                val delta = if (forward) 10 else -10
                                webView?.evaluateJavascript("mobsterSeekRelative($delta)", null)
                                showPlaybackFeedback(if (forward) "seek_forward" else "seek_backward")
                            }
                        }
                    )
                }
            )
        }

        if (fullscreenControlsVisible) {
        Row(
            Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(MobsterSpacing.xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = {
                revealFullscreenControls()
                webView?.evaluateJavascript("mobsterToggleCaptions()") { value ->
                    val result = runCatching {
                        org.json.JSONTokener(value).nextValue() as? String
                    }.getOrNull()
                    if (result == "on") captionsEnabled = true
                    else if (result == "off") captionsEnabled = false
                    else if (result == "loading") {
                        Toast.makeText(context, "Loading captions…", Toast.LENGTH_SHORT).show()
                    } else Toast.makeText(context, "Captions aren't available for this video.", Toast.LENGTH_SHORT).show()
                }
            }) {
                Icon(
                    Icons.Outlined.ClosedCaption,
                    contentDescription = if (captionsEnabled) "Turn captions off" else "Turn captions on",
                    tint = if (captionsEnabled) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.White,
                    modifier = Modifier.size(20.dp)
                )
            }
            if (showPlayerMenu) {
                Box {
                    IconButton(onClick = { revealFullscreenControls(); playerMenuExpanded = true }) {
                        Icon(Icons.Outlined.MoreVert, contentDescription = "More player actions",
                            tint = androidx.compose.ui.graphics.Color.White)
                    }
                    DropdownMenu(
                        expanded = playerMenuExpanded,
                        onDismissRequest = { playerMenuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text(if (muted) "Unmute" else "Mute") },
                            leadingIcon = { Icon(if (muted) Icons.Outlined.VolumeOff else Icons.Outlined.VolumeUp, null) },
                            onClick = {
                                playerMenuExpanded = false
                                webView?.evaluateJavascript("mobsterToggleMute()") { value ->
                                    muted = value.trim() == "true"
                                }
                            }
                        )
                        if (isFullscreen) {
                            DropdownMenuItem(
                                text = { Text("Download") },
                                leadingIcon = { Icon(Icons.Outlined.Download, null) },
                                onClick = { playerMenuExpanded = false; onDownload() }
                            )
                        }
                    }
                }
                }
        }
        }
        if (showFullscreenButton && fullscreenControlsVisible) {
            IconButton(
                onClick = { revealFullscreenControls(); onToggleFullscreen() },
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 8.dp, bottom = 30.dp)
            ) {
                Icon(
                    if (isFullscreen) Icons.Outlined.FullscreenExit else Icons.Outlined.Fullscreen,
                    contentDescription = if (isFullscreen) "Exit fullscreen" else "Enter fullscreen",
                    tint = androidx.compose.ui.graphics.Color.White,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
        AnimatedVisibility(
            visible = playbackFeedback == "seek_forward" || playbackFeedback == "seek_backward",
            modifier = Modifier.align(Alignment.Center),
            enter = fadeIn() + scaleIn(initialScale = .65f),
            exit = fadeOut() + scaleOut(targetScale = .8f)
        ) {
            Row(
                Modifier.background(androidx.compose.ui.graphics.Color.Black.copy(alpha = .62f), RoundedCornerShape(24.dp))
                    .padding(horizontal = 22.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    if (playbackFeedback == "seek_forward") Icons.Outlined.Forward10 else Icons.Outlined.Replay10,
                    contentDescription = null,
                    tint = androidx.compose.ui.graphics.Color.White,
                    modifier = Modifier.size(34.dp)
                )
                Text("10s", color = androidx.compose.ui.graphics.Color.White,
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }
        }
        if (playbackFeedback.isNotBlank() &&
            playbackFeedback != "seek_forward" && playbackFeedback != "seek_backward") {
            Box(
                Modifier.align(Alignment.Center).size(56.dp)
                    .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = .58f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (playbackFeedback == "play") Icons.Outlined.PlayArrow else Icons.Outlined.Pause,
                    contentDescription = null,
                    tint = androidx.compose.ui.graphics.Color.White,
                    modifier = Modifier.size(30.dp)
                )
            }
        }
        if (isFullscreen && fullscreenControlsVisible) {
            IconButton(
                onClick = {
                    revealFullscreenControls()
                    if (playing) {
                        webView?.evaluateJavascript("mobsterPause()", null)
                        showPlaybackFeedback("pause")
                    } else {
                        webView?.evaluateJavascript("mobsterPlay()", null)
                        showPlaybackFeedback("play")
                        onPlaybackStarted()
                    }
                },
                modifier = Modifier.align(Alignment.Center).size(56.dp)
                    .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = .55f), CircleShape)
            ) {
                Icon(
                    if (playing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                    contentDescription = if (playing) "Pause" else "Play",
                    tint = androidx.compose.ui.graphics.Color.White,
                    modifier = Modifier.size(30.dp)
                )
            }
        }
        if (fullscreenControlsVisible) {
        MobsterSlimSeekBar(
            positionMs = currentPositionMs,
            durationMs = totalDurationMs,
            onSeek = { target ->
                revealFullscreenControls()
                webView?.evaluateJavascript("mobsterSeek(${target / 1000f})", null)
                currentPositionMs = target
            },
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp)
        )
        }
    }

    DisposableEffect(videoId) {
        onDispose {
            webView?.apply { stopLoading(); loadUrl("about:blank"); destroy() }
            webView = null
        }
    }
}
private fun isTransientPlaybackResolutionFailure(message: String): Boolean {
    val value = message.lowercase()
    return listOf(
        "timed out", "timeout", "connection reset", "connection refused",
        "temporary failure", "network is unreachable", "502", "503", "504", "429"
    ).any { value.contains(it) }
}

@OptIn(UnstableApi::class)
@Composable
fun ResolvedMediaPlayer(
    pageUrl: String,
    mediaTitle: String,
    requestHeadersJson: String,
    modifier: Modifier = Modifier,
    thumbnailUrl: String = "",
    autoplayMuted: Boolean = false,
    uploader: String = "",
    platform: String = "",
    recommendationSurface: String = "home",
    showPlayerMenu: Boolean = true,
    onPlaybackStarted: () -> Unit,
    isFullscreen: Boolean = false,
    onToggleFullscreen: () -> Unit = {},
    onDownload: () -> Unit = {},
    onDoubleTapLike: (() -> Unit)? = null,
    onMetadata: (String) -> Unit = {},
    onEnded: (() -> Unit)? = null,
    onPlayingChanged: (Boolean) -> Unit = {},
    onUserInteraction: () -> Unit = {}
) {
    val context = LocalContext.current
    var playbackBinder by remember { mutableStateOf<MobsterPlaybackService.LocalBinder?>(null) }
    DisposableEffect(context) {
        val appContext = context.applicationContext
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                playbackBinder = service as? MobsterPlaybackService.LocalBinder
            }
            override fun onServiceDisconnected(name: ComponentName) {
                playbackBinder = null
            }
        }
        val serviceIntent = Intent(appContext, MobsterPlaybackService::class.java)
        runCatching { appContext.startService(serviceIntent) }
        val bindIntent = Intent(appContext, MobsterPlaybackService::class.java)
            .setAction(MobsterPlaybackService.ACTION_LOCAL_BIND)
        val bound = runCatching {
            appContext.bindService(bindIntent, connection, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        onDispose {
            if (bound) runCatching { appContext.unbindService(connection) }
            playbackBinder = null
        }
    }
    var resolveAttempt by remember(pageUrl, requestHeadersJson) { mutableStateOf(0) }
    var automaticNetworkRecoveryAttempts by remember(pageUrl, requestHeadersJson) { mutableIntStateOf(0) }
    var automaticDecoderRecoveryAttempts by remember(pageUrl, requestHeadersJson) { mutableIntStateOf(0) }
    var preferAvcOnNextResolve by remember(pageUrl, requestHeadersJson) { mutableStateOf(false) }
    var streamUrl by remember(pageUrl, requestHeadersJson) { mutableStateOf("") }
    var videoTrackUrl by remember(pageUrl, requestHeadersJson) { mutableStateOf("") }
    var audioTrackUrl by remember(pageUrl, requestHeadersJson) { mutableStateOf("") }
    var resolvedMimeType by remember(pageUrl, requestHeadersJson) { mutableStateOf("") }
    var resolvedHeight by remember(pageUrl, requestHeadersJson) { mutableIntStateOf(0) }
    var preferredMaxVideoHeight by remember(pageUrl, requestHeadersJson) { mutableIntStateOf(0) }
    var resolvedIsLive by remember(pageUrl, requestHeadersJson) { mutableStateOf(false) }
    var retryDelayMs by remember(pageUrl, requestHeadersJson) { mutableStateOf(0L) }
    var httpHeaders by remember(pageUrl, requestHeadersJson) { mutableStateOf(emptyMap<String, String>()) }
    var videoHeaders by remember(pageUrl, requestHeadersJson) { mutableStateOf(emptyMap<String, String>()) }
    var audioHeaders by remember(pageUrl, requestHeadersJson) { mutableStateOf(emptyMap<String, String>()) }
    var subtitleConfigurations by remember(pageUrl, requestHeadersJson) {
        mutableStateOf(emptyList<MediaItem.SubtitleConfiguration>())
    }
    var error by remember(pageUrl, requestHeadersJson) { mutableStateOf("") }
    var firstFrameRendered by remember(pageUrl) { mutableStateOf(false) }
    var resolveCompletedAtMs by remember(pageUrl) { mutableStateOf(0L) }
    var mediaSourceSubmittedAtMs by remember(pageUrl) { mutableStateOf(0L) }
    var playbackBuffering by remember(pageUrl) { mutableStateOf(false) }
    var audioOnlyPlayback by remember(pageUrl) { mutableStateOf(false) }
    var playbackFeedback by remember(pageUrl) { mutableStateOf("") }
    var feedbackVersion by remember(pageUrl) { mutableIntStateOf(0) }
    fun showPlaybackFeedback(value: String) {
        playbackFeedback = value
        feedbackVersion += 1
    }
    LaunchedEffect(feedbackVersion) {
        if (playbackFeedback.isNotBlank()) {
            delay(700)
            playbackFeedback = ""
        }
    }
    var gestureMessage by remember(pageUrl) { mutableStateOf("") }
    LaunchedEffect(pageUrl, requestHeadersJson, resolveAttempt) {
        if (retryDelayMs > 0L) {
            error = "Reconnecting to live stream…"
            delay(retryDelayMs)
            retryDelayMs = 0L
        }
        streamUrl = ""
        resolveCompletedAtMs = 0L
        mediaSourceSubmittedAtMs = 0L
        playbackBuffering = false
        videoTrackUrl = ""
        audioTrackUrl = ""
        resolvedMimeType = ""
        resolvedHeight = 0
        resolvedIsLive = false
        httpHeaders = emptyMap()
        videoHeaders = emptyMap()
        audioHeaders = emptyMap()
        subtitleConfigurations = emptyList()
        error = ""
        try {
            // Public extraction never imports browser cookies or account credentials.
            val resolverHeaders = runCatching {
                val headers = JSONObject(requestHeadersJson.ifBlank { "{}" })
                if (!headers.has("Referer") && !headers.has("referer")) headers.put("Referer", pageUrl)
                if (!headers.has("User-Agent") && !headers.has("user-agent")) {
                    headers.put("User-Agent", android.webkit.WebSettings.getDefaultUserAgent(context))
                }
                headers.toString()
            }.getOrDefault(requestHeadersJson)
            // The shared resolver owns capability routing, safe header filtering,
            // direct-media fast paths and provider adapter selection for every surface.
            val resolveStartedAtMs = SystemClock.elapsedRealtime()
            val sourceHost = runCatching { Uri.parse(pageUrl).host.orEmpty() }.getOrDefault("unknown")
            android.util.Log.i(
                "MobsterPlaybackMetrics",
                "stage=resolve_start surface=$recommendationSurface attempt=$resolveAttempt host=$sourceHost"
            )
            val raw = PlaybackStreamResolver.resolve(
                context,
                pageUrl,
                resolverHeaders,
                forceRefresh = resolveAttempt > 0,
                preferredVideoCodec = if (preferAvcOnNextResolve) "avc1" else null,
                maxVideoHeight = preferredMaxVideoHeight.takeIf { it > 0 }
            )
            val resolveElapsedMs = SystemClock.elapsedRealtime() - resolveStartedAtMs
            resolveCompletedAtMs = SystemClock.elapsedRealtime()
            val json = JSONObject(raw)
            android.util.Log.i(
                "MobsterPlaybackMetrics",
                "stage=resolve_complete surface=$recommendationSurface attempt=$resolveAttempt " +
                    "duration_ms=$resolveElapsedMs success=" + json.optBoolean("ok") +
                    " provider=" + json.optString("provider_id", "unknown")
            )
            if (json.optBoolean("ok")) {
                streamUrl = json.optString("url")
                videoTrackUrl = json.optString("video_url")
                audioTrackUrl = json.optString("audio_url")
                resolvedMimeType = json.optString("mime_type")
                resolvedHeight = json.optInt("height", 0).coerceIn(0, 4320)
                resolvedIsLive = json.optBoolean("is_live") ||
                    json.optString("live_status").equals("is_live", true)
                fun readHeaders(key: String): Map<String, String> {
                    val source = json.optJSONObject(key) ?: return emptyMap()
                    val result = linkedMapOf<String, String>()
                    val keys = source.keys()
                    while (keys.hasNext()) {
                        val name = keys.next()
                        val value = source.optString(name)
                        if (value.isNotBlank()) result[name] = value
                    }
                    return result
                }
                httpHeaders = readHeaders("http_headers")
                videoHeaders = readHeaders("video_headers")
                audioHeaders = readHeaders("audio_headers")
                onMetadata(json.optString("description"))
                val subtitleArray = json.optJSONArray("subtitles")
                subtitleConfigurations = buildList {
                    var defaultTrackAssigned = false
                    if (subtitleArray != null) for (index in 0 until subtitleArray.length()) {
                        val track = subtitleArray.optJSONObject(index) ?: continue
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
                            val label = track.optString("name").ifBlank { language }
                            val configuration = MediaItem.SubtitleConfiguration.Builder(Uri.parse(trackUrl))
                                .setMimeType(mime)
                                .setLanguage(language)
                                .setLabel(label)
                                .setRoleFlags(C.ROLE_FLAG_SUBTITLE)
                            // Only auto-select the track yt-dlp identified as matching
                            // the source audio language. Never default an unrelated translation.
                            if (track.optBoolean("is_default", false) && !defaultTrackAssigned) {
                                configuration.setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                                defaultTrackAssigned = true
                            }
                            add(configuration.build())
                        }
                    }
                }
            } else {
                val detail = json.optString("error", "This source did not expose a playable stream.")
                val retryableFailure = json.optBoolean("retryable") ||
                    isTransientPlaybackResolutionFailure(detail)
                if (retryableFailure && automaticNetworkRecoveryAttempts < 2) {
                    automaticNetworkRecoveryAttempts++
                    error = "Retrying stream resolution…"
                    delay(350L * automaticNetworkRecoveryAttempts)
                    resolveAttempt += 1
                    return@LaunchedEffect
                }
                error = detail
                // Never load the source webpage as a substitute for a video stream.
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            android.util.Log.e("MobsterPlayer", "Playback URL resolution failed host=${runCatching { Uri.parse(pageUrl).host }.getOrNull() ?: "unknown"} error=${e.javaClass.simpleName}")
            val detail = e.message ?: "Could not resolve this video."
            if (isTransientPlaybackResolutionFailure(detail) && automaticNetworkRecoveryAttempts < 2) {
                automaticNetworkRecoveryAttempts++
                error = "Retrying stream resolution…"
                delay(350L * automaticNetworkRecoveryAttempts)
                resolveAttempt += 1
                return@LaunchedEffect
            }
            error = detail
            // Keep the failure visible; a webpage is not a playable video.
        }
    }

    val resolved = streamUrl.isNotBlank() || (videoTrackUrl.isNotBlank() && audioTrackUrl.isNotBlank())
    if (!resolved) {
        Box(
            modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black),
            contentAlignment = Alignment.Center
        ) {
            if (thumbnailUrl.isNotBlank()) {
                coil.compose.AsyncImage(
                    model = thumbnailUrl,
                    contentDescription = mediaTitle,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = androidx.compose.ui.layout.ContentScale.Fit
                )
            }
            if (error.isBlank()) {
                androidx.compose.material3.CircularProgressIndicator()
            } else {
                Column(
                    Modifier.fillMaxWidth().padding(MobsterSpacing.md),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(error, color = androidx.compose.ui.graphics.Color.White)
                    Spacer(Modifier.height(12.dp))
                    if (pageUrl.startsWith("https://") || pageUrl.startsWith("http://")) {
                        // A source may be metadata-only, login-gated or unsupported
                        // by native playback. Offer the permitted original player
                        // instead of leaving the user at a dead-end error screen.
                        OutlinedButton(onClick = {
                            runCatching {
                                context.startActivity(Intent(context, BrowserActivity::class.java).apply {
                                    putExtra(BrowserActivity.EXTRA_START_URL, pageUrl)
                                })
                            }
                        }) {
                            Text("Open source in Mobster Browser")
                        }
                        Spacer(Modifier.height(6.dp))
                        OutlinedButton(onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(pageUrl)))
                            }
                        }) {
                            Text("Open with another app")
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    OutlinedButton(onClick = {
                        error = ""
                        resolveAttempt += 1
                    }) {
                        Text("Retry video extraction")
                    }
                }
            }
        }
    } else {
        val player = playbackBinder?.player
        if (player == null) {
            Box(modifier, contentAlignment = Alignment.Center) {
                androidx.compose.material3.CircularProgressIndicator()
            }
        } else {
        LaunchedEffect(player) {            val audioOnlyPreference = context.getSharedPreferences("mobster_playback_state", 0)
                .getBoolean("audio_only", false)
            audioOnlyPlayback = audioOnlyPreference
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, audioOnlyPreference).build()
            playbackBinder?.setAudioOnly(audioOnlyPreference)
            var lastRecordedSecond = 0L
            while (true) {
                if (player.isPlaying) {
                    val second = player.currentPosition / 1000L
                    if (second >= lastRecordedSecond + 5L) {
                        FeedEngagement.record(context, "watch_duration", pageUrl, mediaTitle,
                            uploader, platform, value = second,
                            duration = (player.duration / 1000L).coerceAtLeast(0L),
                            surface = recommendationSurface, thumbnail = thumbnailUrl)
                        lastRecordedSecond = second
                    }
                }
                delay(1000)
            }
        }
        var playerFailure by remember(pageUrl) { mutableStateOf("") }
        DisposableEffect(player, streamUrl, videoTrackUrl, audioTrackUrl, subtitleConfigurations, resolveAttempt) {
            val listener = object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    firstFrameRendered = true
                    playbackBuffering = false
                    val now = SystemClock.elapsedRealtime()
                    val host = runCatching { Uri.parse(pageUrl).host.orEmpty() }.getOrDefault("unknown")
                    android.util.Log.i(
                        "MobsterPlaybackMetrics",
                        "stage=first_frame surface=$recommendationSurface host=$host " +
                            "source_to_frame_ms=" +
                            (now - mediaSourceSubmittedAtMs).takeIf { mediaSourceSubmittedAtMs > 0L } +
                            " resolve_to_frame_ms=" +
                            (now - resolveCompletedAtMs).takeIf { resolveCompletedAtMs > 0L }
                    )
                }
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    onPlayingChanged(isPlaying)
                    if (isPlaying) onPlaybackStarted()
                }
                override fun onPlaybackStateChanged(playbackState: Int) {
                    playbackBuffering = playbackState == Player.STATE_BUFFERING
                    if (playbackState == Player.STATE_ENDED) {
                        FeedEngagement.record(context, "watch_complete", pageUrl, mediaTitle,
                            uploader, platform, value = (player.duration / 1000L).coerceAtLeast(0L),
                            duration = (player.duration / 1000L).coerceAtLeast(0L),
                            surface = recommendationSurface, thumbnail = thumbnailUrl)
                        onEnded?.invoke()
                    }
                }
                override fun onPlayerError(playbackError: androidx.media3.common.PlaybackException) {
                    // Do not log source URLs: signed CDN URLs may contain temporary tokens.
                    android.util.Log.e(
                        "MobsterPlayer",
                        "Media3 error=${playbackError.errorCodeName} code=${playbackError.errorCode}"
                    )
                    firstFrameRendered = false
                    playbackBuffering = false
                    val causes = generateSequence(playbackError as Throwable?) { it.cause }
                        .take(12).toList()
                    val causeSummary = causes.joinToString(" | ") { cause ->
                        cause.javaClass.simpleName
                    }
                    android.util.Log.w("MobsterPlayer", "Playback cause chain: " + causeSummary)
                    val recoverableNetworkFailure =
                        playbackError.errorCodeName.contains("NETWORK", ignoreCase = true) ||
                        causes.any { cause ->
                            val name = cause.javaClass.simpleName
                            name.contains("HttpDataSource", ignoreCase = true) ||
                                name.contains("InvalidResponseCode", ignoreCase = true) ||
                                name.contains("Cronet", ignoreCase = true) ||
                                name.contains("NetworkException", ignoreCase = true) ||
                                name.contains("QuicException", ignoreCase = true) ||
                                name.contains("UrlRequestException", ignoreCase = true) ||
                                name in setOf("UnknownHostException", "SocketTimeoutException",
                                    "InterruptedIOException", "ConnectException", "NoRouteToHostException")
                        }
                    val decoderFailure =
                        playbackError.errorCodeName.contains("DECOD", ignoreCase = true) ||
                        causes.any { cause ->
                            val name = cause.javaClass.simpleName
                            name.contains("MediaCodec", ignoreCase = true) ||
                                name.contains("Decoder", ignoreCase = true) ||
                                name.contains("VideoRenderer", ignoreCase = true)
                        }
                    val adaptiveManifest = resolvedMimeType.contains("mpegurl", true) ||
                        resolvedMimeType.contains("dash", true) ||
                        streamUrl.substringBefore('?').endsWith(".m3u8", true) ||
                        streamUrl.substringBefore('?').endsWith(".mpd", true)
                    val nextProgressiveHeight = when {
                        resolvedHeight > 720 -> 720
                        resolvedHeight > 480 -> 480
                        resolvedHeight > 360 -> 360
                        resolvedHeight > 240 -> 240
                        else -> 0
                    }
                    val shouldRefreshNetwork = recoverableNetworkFailure && automaticNetworkRecoveryAttempts < 2
                    val shouldRefreshDecoder = decoderFailure && automaticDecoderRecoveryAttempts < 1
                    val mediaItemIsLive = resolvedIsLive ||
                        (player.isCommandAvailable(Player.COMMAND_GET_CURRENT_MEDIA_ITEM) &&
                            player.isCurrentMediaItemLive)
                    if (shouldRefreshNetwork && mediaItemIsLive) {
                        val nextAttempt = automaticNetworkRecoveryAttempts + 1
                        retryDelayMs = (1_000L shl (nextAttempt - 1).coerceIn(0, 3))
                            .coerceAtMost(8_000L)
                    }
                    if (shouldRefreshNetwork || shouldRefreshDecoder) {
                        // HLS/DASH already adapt through Media3. For a known fixed
                        // progressive rendition, retry with the next lower real
                        // format ceiling rather than repeatedly requesting the same file.
                        if (shouldRefreshNetwork &&
                            (!adaptiveManifest || preferredMaxVideoHeight > 0) &&
                            nextProgressiveHeight > 0
                        ) {
                            android.util.Log.i(
                                "MobsterPlaybackMetrics",
                                "progressive_recovery from_height=$resolvedHeight max_height=$nextProgressiveHeight"
                            )
                            preferredMaxVideoHeight = nextProgressiveHeight
                        }
                        // Permit at most two retries per failure class. This covers
                        // expiring CDN URLs and transient segment failures without
                        // creating an unbounded resolve/reprepare loop.
                        if (shouldRefreshNetwork) automaticNetworkRecoveryAttempts++
                        if (shouldRefreshDecoder) {
                            automaticDecoderRecoveryAttempts++
                            preferAvcOnNextResolve = true
                        }
                        playerFailure = ""
                        error = if (shouldRefreshDecoder) {
                            "Trying a compatible video stream…"
                        } else {
                            "Refreshing the stream…"
                        }
                        streamUrl = ""
                        videoTrackUrl = ""
                        audioTrackUrl = ""
                        resolveAttempt += 1
                    } else {
                        playerFailure = playbackError.message ?: "This video could not continue playing."
                        streamUrl = ""
                        videoTrackUrl = ""
                        audioTrackUrl = ""
                        error = when {
                            decoderFailure -> "The device could not decode this video stream. Try another available quality or source."
                            recoverableNetworkFailure -> "The stream connection failed again. Check the connection and retry."
                            else -> playerFailure
                        }
                    }
                }
            }
            player.addListener(listener)
            fun mediaSourceFactory(headers: Map<String, String>): DefaultMediaSourceFactory =
                MediaPlaybackCache.mediaSourceFactory(context, headers)
            try {
                val mediaSourceBuildStartedAtMs = SystemClock.elapsedRealtime()
                if (videoTrackUrl.isNotBlank() && audioTrackUrl.isNotBlank()) {
                    val videoFactory = mediaSourceFactory(videoHeaders)
                    val audioFactory = mediaSourceFactory(audioHeaders)
                    val videoItem = MediaItem.Builder().setMediaId(pageUrl).setUri(videoTrackUrl)
                        .setMimeType(MobsterInstantPlaybackEngine.inferMimeType(videoTrackUrl, resolvedMimeType))
                        .setMediaMetadata(androidx.media3.common.MediaMetadata.Builder().setTitle(mediaTitle).setDisplayTitle(mediaTitle).build())
                        .setSubtitleConfigurations(subtitleConfigurations).build()
                    val videoSource = videoFactory.createMediaSource(videoItem)
                    val audioSource = audioFactory.createMediaSource(MediaItem.fromUri(audioTrackUrl))
                    val mergedSource = MergingMediaSource(true, videoSource, audioSource)
                    android.util.Log.d(
                        "MobsterPlaybackMetrics",
                        "stage=media_source_built surface=$recommendationSurface mode=merged_tracks " +
                            "media_source_build_ms=${SystemClock.elapsedRealtime() - mediaSourceBuildStartedAtMs}"
                    )
                    val restoreDescriptor = JSONObject()
                        .put("page_url", pageUrl)
                        .put("video_url", videoTrackUrl).put("audio_url", audioTrackUrl)
                        .put("video_headers", JSONObject(videoHeaders))
                        .put("audio_headers", JSONObject(audioHeaders)).toString()
                    mediaSourceSubmittedAtMs = SystemClock.elapsedRealtime()
                    android.util.Log.d(
                        "MobsterPlaybackMetrics",
                        "stage=source_submitted surface=$recommendationSurface mode=merged_tracks " +
                            "resolve_to_submit_ms=" +
                            (mediaSourceSubmittedAtMs - resolveCompletedAtMs).takeIf { resolveCompletedAtMs > 0L }
                    )
                    playbackBinder?.play(
                        mergedSource,
                        pageUrl,
                        restoreDescriptor,
                        videoItem
                    )
                } else {
                    val factory = mediaSourceFactory(httpHeaders)
                    val item = MediaItem.Builder().setMediaId(pageUrl).setUri(streamUrl)
                        .setMimeType(MobsterInstantPlaybackEngine.inferMimeType(streamUrl, resolvedMimeType))
                        .setMediaMetadata(androidx.media3.common.MediaMetadata.Builder().setTitle(mediaTitle).setDisplayTitle(mediaTitle).build())
                        .setSubtitleConfigurations(subtitleConfigurations).build()
                    val mediaSource = factory.createMediaSource(item)
                    android.util.Log.d(
                        "MobsterPlaybackMetrics",
                        "stage=media_source_built surface=$recommendationSurface mode=single " +
                            "media_source_build_ms=${SystemClock.elapsedRealtime() - mediaSourceBuildStartedAtMs}"
                    )
                    val restoreDescriptor = JSONObject()
                        .put("page_url", pageUrl)
                        .put("stream_url", streamUrl).put("headers", JSONObject(httpHeaders)).toString()
                    mediaSourceSubmittedAtMs = SystemClock.elapsedRealtime()
                    android.util.Log.d(
                        "MobsterPlaybackMetrics",
                        "stage=source_submitted surface=$recommendationSurface mode=single " +
                            "resolve_to_submit_ms=" +
                            (mediaSourceSubmittedAtMs - resolveCompletedAtMs).takeIf { resolveCompletedAtMs > 0L }
                    )
                    playbackBinder?.play(mediaSource, pageUrl, restoreDescriptor, item)
                }
            } catch (playbackError: Exception) {
                android.util.Log.e("MobsterPlayer", "Could not prepare media source host=${runCatching { Uri.parse(pageUrl).host }.getOrNull() ?: "unknown"} error=${playbackError.javaClass.simpleName}")
                playerFailure = playbackError.message ?: "This video could not be prepared."
            }
            onDispose {
                player.removeListener(listener)
                // The service owns the player; keep it alive for background playback.
            }
        }
        var muted by remember(pageUrl) { mutableStateOf(autoplayMuted) }
        var subtitlesEnabled by remember(pageUrl) { mutableStateOf(false) }
        var playerMenuExpanded by remember(pageUrl) { mutableStateOf(false) }
        DisposableEffect(player) {
            val trackListener = object : Player.Listener {
                override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                    subtitlesEnabled = tracks.groups.any { it.type == C.TRACK_TYPE_TEXT && it.isSelected }
                }
            }
            player.addListener(trackListener)
            onDispose { player.removeListener(trackListener) }
        }
        LaunchedEffect(player, pageUrl, autoplayMuted) {
            muted = autoplayMuted
            player.volume = if (autoplayMuted) 0f else 1f
        }
        val playerContent: @Composable (Modifier) -> Unit = { surfaceModifier ->
        if (playerFailure.isNotBlank()) {
            Box(surfaceModifier, contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(playerFailure, Modifier.padding(18.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = {
                        playerFailure = ""
                        resolveAttempt += 1
                    }) { Text("Retry playback") }
                }
            }
        } else {
            var currentPosition by remember(player) { mutableStateOf(player.currentPosition.coerceAtLeast(0L)) }
            var totalDuration by remember(player) { mutableStateOf(player.duration.takeIf { it > 0L } ?: 0L) }
            var isLiveStream by remember(player) {
                mutableStateOf(
                    player.isCommandAvailable(Player.COMMAND_GET_CURRENT_MEDIA_ITEM) &&
                        player.isCurrentMediaItemLive
                )
            }
            var canSeekToLive by remember(player) {
                mutableStateOf(player.isCommandAvailable(Player.COMMAND_SEEK_TO_DEFAULT_POSITION))
            }
            var playerIsPlaying by remember(player) { mutableStateOf(player.isPlaying) }
            var fullscreenControlsVisible by remember(player) { mutableStateOf(true) }
            var controlsInteractionVersion by remember(player) { mutableIntStateOf(0) }
            fun revealFullscreenControls() {
                fullscreenControlsVisible = true
                controlsInteractionVersion += 1
            }
            LaunchedEffect(isFullscreen) {
                revealFullscreenControls()
            }
            LaunchedEffect(playerIsPlaying) {
                if (!playerIsPlaying) revealFullscreenControls()
            }
            LaunchedEffect(isFullscreen, fullscreenControlsVisible, controlsInteractionVersion, playerIsPlaying) {
                if (fullscreenControlsVisible && playerIsPlaying) {
                    delay(3_000)
                    fullscreenControlsVisible = false
                }
            }
            LaunchedEffect(gestureMessage) {
                if (gestureMessage.startsWith("10s")) {
                    delay(700)
                    if (gestureMessage.startsWith("10s")) gestureMessage = ""
                }
            }
            LaunchedEffect(player) {
                while (true) {
                    currentPosition = player.currentPosition.coerceAtLeast(0L)
                    totalDuration = player.duration.takeIf { it > 0L } ?: 0L
                    playerIsPlaying = player.isPlaying
                    playbackBuffering = player.playbackState == Player.STATE_BUFFERING
                    isLiveStream = player.isCommandAvailable(Player.COMMAND_GET_CURRENT_MEDIA_ITEM) &&
                        player.isCurrentMediaItemLive
                    canSeekToLive = player.isCommandAvailable(Player.COMMAND_SEEK_TO_DEFAULT_POSITION)
                    delay(250)
                }
            }
            Box(surfaceModifier) {

                if (isLiveStream) {
                    Surface(
                        modifier = Modifier.align(
                            if (isFullscreen) Alignment.TopEnd else Alignment.TopStart
                        ).padding(12.dp).then(
                            if (canSeekToLive) Modifier.clickable { player.seekToDefaultPosition() }
                            else Modifier
                        ),
                        color = androidx.compose.ui.graphics.Color(0xFFD32F2F),
                        contentColor = androidx.compose.ui.graphics.Color.White,
                        shape = RoundedCornerShape(50),
                        shadowElevation = 3.dp
                    ) {
                        Text(
                            if (canSeekToLive) "LIVE · TAP TO GO LIVE" else "LIVE",
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                AnimatedVisibility(
                    visible = gestureMessage.startsWith("10s"),
                    modifier = Modifier.align(Alignment.Center),
                    enter = fadeIn() + scaleIn(initialScale = .65f),
                    exit = fadeOut() + scaleOut(targetScale = .8f)
                ) {
                    Row(
                        Modifier.background(androidx.compose.ui.graphics.Color.Black.copy(alpha = .62f), RoundedCornerShape(24.dp))
                            .padding(horizontal = 22.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            if (gestureMessage.contains("⏩")) Icons.Outlined.Forward10 else Icons.Outlined.Replay10,
                            contentDescription = null,
                            tint = androidx.compose.ui.graphics.Color.White,
                            modifier = Modifier.size(34.dp)
                        )
                        Text("10s", color = androidx.compose.ui.graphics.Color.White,
                            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    }
                }
                if (gestureMessage.isNotBlank() && !gestureMessage.startsWith("10s")) {
                    Text(gestureMessage, Modifier.align(Alignment.Center)
                        .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = .55f), RoundedCornerShape(MobsterCorners.control))
                        .padding(horizontal = 14.dp, vertical = 8.dp), color = androidx.compose.ui.graphics.Color.White)
                }
                AndroidView(
                    modifier = Modifier.fillMaxSize()
                        .pointerInput(player, isFullscreen, onToggleFullscreen) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                var totalX = 0f
                                var totalY = 0f
                                var lastPosition = down.position
                                var horizontalDrag = false
                                var fullscreenDismissDrag = false
                                var released = false
                                do {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    val delta = change.position - lastPosition
                                    totalX += delta.x
                                    totalY += delta.y
                                    lastPosition = change.position
                                    if (!horizontalDrag && !fullscreenDismissDrag) {
                                        val slop = viewConfiguration.touchSlop
                                        if (kotlin.math.abs(totalX) > slop || kotlin.math.abs(totalY) > slop) {
                                            if (kotlin.math.abs(totalX) > kotlin.math.abs(totalY)) {
                                                horizontalDrag = true
                                            } else if (isFullscreen && totalY > 0f) {
                                                fullscreenDismissDrag = true
                                            }
                                        }
                                    }
                                    if (horizontalDrag || fullscreenDismissDrag) change.consume()
                                    released = !change.pressed
                                } while (!released)
                                if (horizontalDrag && kotlin.math.abs(totalX) > 24f) {
                                    val seekDelta = (totalX / size.width * 120_000L).toLong()
                                    player.seekTo((player.currentPosition + seekDelta).coerceAtLeast(0L))
                                } else if (fullscreenDismissDrag && totalY > size.height * 0.16f) {
                                    onToggleFullscreen()
                                }
                            }
                        },
                                        factory = { ctx -> SwipeThroughMediaPlayerView(ctx).apply {
                        this.player = player
                        configureMobsterSubtitleStyle(18f)
                        useController = false
                        setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                        setBackgroundColor(android.graphics.Color.TRANSPARENT)
                        setKeepContentOnPlayerReset(true)
                        resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
                    } },
                    update = {
                        it.player = player
                        it.useController = false
                    }
                )

                // Keep the poster visible until the first decoded frame arrives.
                if (!firstFrameRendered && thumbnailUrl.isNotBlank()) {
                    coil.compose.AsyncImage(
                        model = thumbnailUrl,
                        contentDescription = mediaTitle,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = androidx.compose.ui.layout.ContentScale.Fit
                    )
                }
                if (playbackBuffering || (!audioOnlyPlayback && !firstFrameRendered)) {
                    Box(
                        Modifier.fillMaxSize().background(
                            androidx.compose.ui.graphics.Color.Black.copy(alpha = if (firstFrameRendered) .28f else .12f)
                        ),
                        contentAlignment = Alignment.Center
                    ) {
                        androidx.compose.material3.CircularProgressIndicator(
                            modifier = Modifier.size(36.dp),
                            color = androidx.compose.ui.graphics.Color.White,
                            strokeWidth = 3.dp
                        )
                    }
                }

                // Double-tap hit area stays clear of the bottom controls. It is a
                // transparent Compose layer, so the native PlayerView cannot swallow it.
                Box(
                    Modifier.align(Alignment.TopCenter).fillMaxWidth().fillMaxHeight(.78f)
                        .pointerInput(player, onDoubleTapLike, isFullscreen) {
                            detectTapGestures(
                                onTap = {
                                    onUserInteraction()
                                    if (isFullscreen) {
                                        revealFullscreenControls()
                                    } else if (player.isPlaying) {
                                        player.pause()
                                        showPlaybackFeedback("pause")
                                    } else {
                                        if (player.playbackState == Player.STATE_ENDED) {
                                            player.seekTo(0L)
                                            currentPosition = 0L
                                        }
                                        player.play()
                                        showPlaybackFeedback("play")
                                    }
                                },
                                onDoubleTap = { point ->
                                    onUserInteraction()
                                    revealFullscreenControls()
                                    if (onDoubleTapLike != null) {
                                        onDoubleTapLike.invoke()
                                    } else {
                                        val forward = point.x >= size.width / 2f
                                        val target = if (forward) player.currentPosition + 10_000L
                                            else (player.currentPosition - 10_000L).coerceAtLeast(0L)
                                        player.seekTo(target)
                                        currentPosition = target
                                        gestureMessage = if (forward) "10s ⏩⏩" else "10s ⏪⏪"
                                    }
                                }
                            )
                        }
                )

                // Keep the two minimal controls and hairline seek track available
                // over the poster as well as after the first decoded frame.
                if (fullscreenControlsVisible) {
                Row(
                    Modifier.align(Alignment.TopEnd).padding(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = {
                        revealFullscreenControls()
                        runCatching {
                            val hasTextTracks = player.currentTracks.groups.any { group ->
                                group.type == C.TRACK_TYPE_TEXT && group.isSupported && group.length > 0
                            }
                            if (!hasTextTracks) {
                                Toast.makeText(context, "No subtitles available for this video.", Toast.LENGTH_SHORT).show()
                            } else {
                                val nextEnabled = !subtitlesEnabled
                                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !nextEnabled).build()
                                subtitlesEnabled = nextEnabled
                            }
                        }.onFailure { error ->
                            android.util.Log.e("MobsterPlayer", "Could not toggle subtitles type=${error.javaClass.simpleName}")
                            Toast.makeText(context, "Subtitle controls are temporarily unavailable.", Toast.LENGTH_SHORT).show()
                        }
                    }) {
                        Icon(
                            Icons.Outlined.ClosedCaption,
                            contentDescription = if (subtitlesEnabled) "Turn subtitles off" else "Turn subtitles on",
                            tint = if (subtitlesEnabled) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    if (showPlayerMenu) {
                        Box {
                            IconButton(onClick = { revealFullscreenControls(); playerMenuExpanded = true }) {
                                Icon(Icons.Outlined.MoreVert, contentDescription = "More player actions",
                                    tint = androidx.compose.ui.graphics.Color.White)
                            }
                            DropdownMenu(
                                expanded = playerMenuExpanded,
                                onDismissRequest = { playerMenuExpanded = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text(if (muted) "Unmute" else "Mute") },
                                    leadingIcon = { Icon(if (muted) Icons.Outlined.VolumeOff else Icons.Outlined.VolumeUp, null) },
                                    onClick = {
                                        playerMenuExpanded = false
                                        muted = !muted
                                        player.volume = if (muted) 0f else 1f
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Choose subtitle track") },
                                    leadingIcon = { Icon(Icons.Outlined.ClosedCaption, null) },
                                    onClick = {
                                        playerMenuExpanded = false
                                        showSafeTrackSelectionDialog(context, player, C.TRACK_TYPE_TEXT, "Subtitles") {
                                            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Video quality") },
                                    onClick = {
                                        playerMenuExpanded = false
                                        showSafeTrackSelectionDialog(context, player, C.TRACK_TYPE_VIDEO, "Video quality") {
                                            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                )
                                if (isFullscreen) {
                                    DropdownMenuItem(
                                        text = { Text("Download") },
                                        leadingIcon = { Icon(Icons.Outlined.Download, null) },
                                        onClick = { playerMenuExpanded = false; onDownload() }
                                    )
                                }
                            }
                        }
                        }
                }
                }
                if (fullscreenControlsVisible) {
                    IconButton(
                        onClick = { revealFullscreenControls(); onToggleFullscreen() },
                        modifier = Modifier.align(Alignment.BottomEnd).padding(end = 8.dp, bottom = 30.dp)
                    ) {
                        Icon(
                            if (isFullscreen) Icons.Outlined.FullscreenExit else Icons.Outlined.Fullscreen,
                            contentDescription = if (isFullscreen) "Exit fullscreen" else "Enter fullscreen",
                            tint = androidx.compose.ui.graphics.Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                if (playbackFeedback.isNotBlank()) {
                    Box(
                        Modifier.align(Alignment.Center).size(56.dp)
                            .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = .58f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (playbackFeedback == "play") Icons.Outlined.PlayArrow else Icons.Outlined.Pause,
                            contentDescription = null,
                            tint = androidx.compose.ui.graphics.Color.White,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                }
                if (isFullscreen && fullscreenControlsVisible) {
                    IconButton(
                        onClick = {
                            revealFullscreenControls()
                            if (playerIsPlaying) {
                                player.pause()
                                showPlaybackFeedback("pause")
                            } else {
                                if (player.playbackState == Player.STATE_ENDED) {
                                    player.seekTo(0L)
                                    currentPosition = 0L
                                }
                                player.play()
                                showPlaybackFeedback("play")
                            }
                        },
                        modifier = Modifier.align(Alignment.Center).size(56.dp)
                            .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = .55f), CircleShape)
                    ) {
                        Icon(
                            if (playerIsPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                            contentDescription = if (playerIsPlaying) "Pause" else "Play",
                            tint = androidx.compose.ui.graphics.Color.White,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                }
                if (fullscreenControlsVisible) {
                MobsterSlimSeekBar(
                    positionMs = currentPosition,
                    durationMs = totalDuration,
                    onSeek = { target ->
                        revealFullscreenControls()
                        player.seekTo(target)
                        currentPosition = target
                    },
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
                }
        }
        }
        }
        // Keep one PlayerView/AndroidView in the same Compose position.
        // Moving it into a Dialog on fullscreen entry disposed the compact view
        // and created a second native view, which could flash white or lose its
        // rendered surface while the same ExoPlayer instance was being reused.
        // The parent already expands this surface to the full window in
        // fullscreen mode, so only its modifier needs to change.
        playerContent(
            if (isFullscreen) {
                Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black)
            } else {
                modifier
            }
        )
    }
}
}

@Composable
private fun MobsterSlimSeekBar(
    positionMs: Long,
    durationMs: Long,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val progress = if (durationMs > 0L) {
        (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f
    Column(
        modifier = modifier.pointerInput(durationMs) {
            if (durationMs > 0L) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    fun update(x: Float) {
                        if (size.width > 0) {
                            onSeek((x / size.width).coerceIn(0f, 1f).times(durationMs).toLong())
                        }
                    }
                    update(down.position.x)
                    down.consume()
                    var change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                    while (change?.pressed == true) {
                        update(change.position.x)
                        change.consume()
                        change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                    }
                }
            }
        }
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 3.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                formatPlayerTime(positionMs),
                color = androidx.compose.ui.graphics.Color.White,
                style = MaterialTheme.typography.labelSmall
            )
            Text(
                if (durationMs > 0L) "-${formatPlayerTime((durationMs - positionMs).coerceAtLeast(0L))}" else "LIVE",
                color = androidx.compose.ui.graphics.Color.White,
                style = MaterialTheme.typography.labelSmall
            )
        }
        Box(Modifier.fillMaxWidth().height(18.dp)) {
            Box(
                Modifier.align(Alignment.CenterStart).fillMaxWidth()
                    .height(2.dp)
                    .background(androidx.compose.ui.graphics.Color.White.copy(alpha = .32f))
            )
            Box(
                Modifier.align(Alignment.CenterStart).fillMaxWidth(progress)
                    .height(2.5.dp)
                    .background(androidx.compose.ui.graphics.Color.White)
            )
            Box(Modifier.align(Alignment.CenterStart).fillMaxWidth(progress).height(10.dp)) {
                Box(
                    Modifier.align(Alignment.CenterEnd).size(5.dp)
                        .background(androidx.compose.ui.graphics.Color.White, CircleShape)
                )
            }
        }
    }
}

private fun formatPlayerTime(milliseconds: Long): String {
    val totalSeconds = (milliseconds.coerceAtLeast(0L) / 1000L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) "%d:%02d:%02d".format(hours, minutes, seconds)
    else "%d:%02d".format(minutes, seconds)
}

private fun showSafeTrackSelectionDialog(
    context: Context,
    player: Player,
    trackType: Int,
    title: String,
    onUnavailable: (String) -> Unit
) {
    val availableTrackCount = runCatching {
        player.currentTracks.groups
            .filter { group -> group.type == trackType && group.isSupported }
            .sumOf { group -> group.length }
    }.getOrElse { error ->
        android.util.Log.e("MobsterPlayer", "Could not inspect $title tracks type=${error.javaClass.simpleName}")
        0
    }
    // A single video format is not a quality choice. Text tracks remain useful
    // even when there is only one, because the user may need to enable it.
    val available = if (trackType == C.TRACK_TYPE_VIDEO) {
        availableTrackCount > 1
    } else {
        availableTrackCount > 0
    }
    if (!available) {
        onUnavailable(
            when (trackType) {
                C.TRACK_TYPE_TEXT -> "No subtitles available"
                C.TRACK_TYPE_VIDEO -> "No alternate quality available"
                else -> "No alternate audio tracks available"
            }
        )
        return
    }
    runCatching {
        TrackSelectionDialogBuilder(context, title, player, trackType).build().show()
    }.onFailure { error ->
        android.util.Log.e("MobsterPlayer", "Could not open $title selector type=${error.javaClass.simpleName}")
        onUnavailable("Couldn't open $title options")
    }
}

private fun titleForMedia(value: String): String =
    runCatching { Uri.parse(value).host.orEmpty() }.getOrDefault("").ifBlank { "Mobster video" }

internal fun PlayerView.configureMobsterSubtitleStyle(
    textSizeSp: Float,
    bottomPaddingFraction: Float = 0.10f
) {
    subtitleView?.apply {
        setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
        setApplyEmbeddedStyles(false)
        setApplyEmbeddedFontSizes(false)
        setStyle(CaptionStyleCompat(
            android.graphics.Color.WHITE,
            android.graphics.Color.TRANSPARENT,
            android.graphics.Color.TRANSPARENT,
            CaptionStyleCompat.EDGE_TYPE_OUTLINE,
            android.graphics.Color.BLACK,
            null
        ))
        setBottomPaddingFraction(bottomPaddingFraction.coerceIn(0f, 0.25f))
    }
}

private fun isValidPlayerUrl(value: String): Boolean {
    val uri = runCatching { Uri.parse(value) }.getOrNull() ?: return false
    return (uri.scheme.equals("https", true) || uri.scheme.equals("http", true)) && !uri.host.isNullOrBlank()
}