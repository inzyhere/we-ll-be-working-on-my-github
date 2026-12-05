package com.inzyhere.universalvideoextractor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SmartDisplay
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import coil.compose.AsyncImage
import com.google.firebase.auth.FirebaseAuth
import com.chaquo.python.Python
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import android.net.Uri

private data class DiscoverySearchResult(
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
    val isLive: Boolean = false,
    val liveStatus: String = "",
    val width: Int = 0,
    val height: Int = 0
)


private fun isShortSearchResult(item: DiscoverySearchResult): Boolean {
    val url = item.url.lowercase()
    if (url.contains("/shorts/") || url.contains("/reel/")) return true
    if (item.duration !in 1..180 || item.width !in 1..16384 || item.height !in 1..16384) return false
    val ratio = item.width.toFloat() / item.height.toFloat()
    return ratio.isFinite() && ratio in 0.45f..0.85f
}

private data class DiscoveryPlaylistResult(
    val id: String,
    val title: String,
    val url: String,
    val thumbnail: String,
    val uploader: String,
    val videoCount: Int,
    val platform: String
)

class DiscoverySearchActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val initialQuery = intent.getStringExtra(EXTRA_QUERY).orEmpty()
        val initialTab = intent.getStringExtra(EXTRA_INITIAL_TAB).orEmpty()
        setContent {
            MobsterAppTheme {
                DiscoverySearchScreen(
                    initialQuery = initialQuery,
                    initialTab = initialTab,
                    onBack = { finish() },
                    onNavigate = { destination ->
                        if (destination != 6) {
                            startActivity(Intent(this@DiscoverySearchActivity, MainActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                putExtra(MainActivity.EXTRA_OPEN_TAB, destination)
                            })
                            finish()
                        }
                    },
                    onReturnResults = { term, payload ->
                        setResult(RESULT_OK, Intent().putExtra(EXTRA_RESULTS_JSON, payload)
                            .putExtra(EXTRA_RESULT_QUERY, term))
                        finish()
                    }
                )
            }
        }
    }

    companion object {
        const val EXTRA_QUERY = "com.inzyhere.mobster.DISCOVERY_QUERY"
        const val EXTRA_INITIAL_TAB = "com.inzyhere.mobster.DISCOVERY_INITIAL_TAB"
        const val EXTRA_RESULTS_JSON = "com.inzyhere.mobster.DISCOVERY_RESULTS_JSON"
        const val EXTRA_RESULT_QUERY = "com.inzyhere.mobster.DISCOVERY_RESULT_QUERY"
    }
}

@Composable
private fun DiscoverySearchScreen(
    initialQuery: String,
    initialTab: String,
    onBack: () -> Unit,
    onNavigate: (Int) -> Unit,
    onReturnResults: (String, String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val defaultQuery = initialQuery.trim()
    var query by remember { mutableStateOf(defaultQuery) }
    var selectedTab by remember {
        mutableStateOf(
            initialTab.takeIf { it in setOf("All", "Videos", "Music", "Shorts", "Live") } ?: "All"
        )
    }
    var results by remember { mutableStateOf(emptyList<DiscoverySearchResult>()) }
    var globalResults by remember { mutableStateOf(emptyList<DiscoverySearchResult>()) }
    var playlists by remember { mutableStateOf(emptyList<DiscoveryPlaylistResult>()) }
    var suggestions by remember { mutableStateOf(emptyList<String>()) }
    val auth = remember { FirebaseAuth.getInstance() }
    var signedInUid by remember { mutableStateOf(auth.currentUser?.takeUnless { it.isAnonymous }?.uid) }
    DisposableEffect(auth) {
        val listener = FirebaseAuth.AuthStateListener {
            signedInUid = it.currentUser?.takeUnless { user -> user.isAnonymous }?.uid
        }
        auth.addAuthStateListener(listener)
        onDispose { auth.removeAuthStateListener(listener) }
    }
    val engagementEventsRevision by MobsterCloudInteractions.engagementEventsRevisionFlow.collectAsState()
    var history by remember { mutableStateOf(FeedEngagement.searchHistory(context)) }
    LaunchedEffect(signedInUid, engagementEventsRevision) {
        MobsterCloudInteractions.awaitEngagementEvents()
        history = FeedEngagement.searchHistory(context)
    }
    var loading by remember { mutableStateOf(false) }
    var hasMore by remember { mutableStateOf(false) }
    var globalCursor by remember { mutableStateOf<String?>(null) }
    var page by remember { mutableStateOf(0) }
    var consecutiveEmptyPages by remember { mutableStateOf(0) }
    var searchGeneration by remember { mutableStateOf(0) }
    var status by remember { mutableStateOf("Search videos, music and creators across supported platforms") }
    var hasSearched by remember { mutableStateOf(false) }

    fun surfaceFor(tab: String): String = when (tab) {
        "Videos" -> "videos"
        "Music" -> "music"
        "Shorts" -> "shorts"
        "Live" -> "live"
        else -> "search"
    }

    fun openMedia(item: DiscoverySearchResult) {
        FeedEngagement.record(context, "watch_start", item.url, item.title, item.uploader, item.platform, query)
        if (selectedTab == "Shorts") {
            val session = JSONArray().apply {
                results.forEach { result ->
                    put(JSONObject().put("url", result.url).put("title", result.title)
                        .put("thumbnail", result.thumbnail).put("uploader", result.uploader)
                        .put("platform", result.platform).put("duration", result.duration)
                        .put("channel_follower_count", result.creatorFollowers)
                        .put("channel_id", result.channelId).put("channel_url", result.channelUrl)
                        .put("creator_avatar", result.creatorAvatar).put("like_count", result.likeCount))
                }
            }
            val startIndex = results.indexOfFirst { it.url == item.url }.coerceAtLeast(0)
            context.startActivity(Intent(context, ShortsSearchPlayerActivity::class.java).apply {
                putExtra(ShortsSearchPlayerActivity.EXTRA_ITEMS, session.toString())
                putExtra(ShortsSearchPlayerActivity.EXTRA_INITIAL_INDEX, startIndex)
            })
            return
        }
        context.startActivity(Intent(context, VideoPlayerActivity::class.java).apply {
            putExtra(VideoPlayerActivity.EXTRA_PLAYER_URL, item.url)
            putExtra(VideoPlayerActivity.EXTRA_PLAYER_TITLE, item.title)
            putExtra(VideoPlayerActivity.EXTRA_PLAYER_THUMBNAIL, item.thumbnail)
            putExtra(VideoPlayerActivity.EXTRA_PLAYER_UPLOADER, item.uploader)
            putExtra(VideoPlayerActivity.EXTRA_PLAYER_PLATFORM, item.platform)
            putExtra(VideoPlayerActivity.EXTRA_PLAYER_CHANNEL_ID, item.channelId)
            putExtra(VideoPlayerActivity.EXTRA_PLAYER_CHANNEL_URL, item.channelUrl)
            val currentIndex = results.indexOfFirst { it.url == item.url }
            val queue = if (item.isLive || currentIndex < 0) emptyList() else {
                results.drop(currentIndex + 1)
                    .filterNot { it.isLive || isShortSearchResult(it) }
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
            }
            putExtra(VideoPlayerActivity.EXTRA_PLAYER_QUEUE_JSON, encodePlayerQueue(queue))
            // A provider-qualified stable key lets Mobster viewers watching the
            // same live broadcast share one Pulse audience. VOD stays untouched.
            if (item.isLive && item.id.isNotBlank()) {
                val pulseProviderStreamId = mobsterPulseProviderStreamId(item.platform, item.id, item.url)
                val pulseStreamId = pulseProviderStreamId?.let { mobsterPulseStreamId(item.platform, it) }
                if (!pulseStreamId.isNullOrBlank()) {
                    putExtra(VideoPlayerActivity.EXTRA_MOBSTER_LIVE_STREAM_ID, pulseStreamId)
                    putExtra(VideoPlayerActivity.EXTRA_MOBSTER_LIVE_PROVIDER, item.platform.lowercase())
                    putExtra(VideoPlayerActivity.EXTRA_MOBSTER_LIVE_PROVIDER_STREAM_ID, pulseProviderStreamId.orEmpty())
                }
            }
        })
    }

    var downloadTarget by remember { mutableStateOf<DiscoverySearchResult?>(null) }

    fun downloadMedia(item: DiscoverySearchResult) {
        downloadTarget = item
    }

    fun returnResultsToHome() {
        val payload = JSONArray().apply {
            results.forEach { item ->
                put(JSONObject().put("id", item.id).put("title", item.title)
                    .put("url", item.url).put("thumbnail", item.thumbnail)
                    .put("uploader", item.uploader).put("duration", item.duration)
                    .put("platform", item.platform).put("view_count", item.viewCount)
                    .put("like_count", item.likeCount).put("channel_follower_count", item.creatorFollowers)
                    .put("channel_id", item.channelId).put("channel_url", item.channelUrl)
                    .put("creator_avatar", item.creatorAvatar)
                    .put("is_live", item.isLive).put("live_status", item.liveStatus)
                    .put("width", item.width).put("height", item.height))
            }
        }
        onReturnResults(query, payload.toString())
    }


    fun runSearch(term: String, tab: String = selectedTab, append: Boolean = false) {
        val clean = term.trim()
        if (clean.isBlank() || (append && loading)) return
        val candidateAddress = if (clean.startsWith("http://", true) || clean.startsWith("https://", true)) {
            clean
        } else {
            "https://$clean"
        }
        val parsed = runCatching { Uri.parse(candidateAddress) }.getOrNull()
        val host = parsed?.host.orEmpty().lowercase().removePrefix("www.")
        val validDomain = Regex("^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}$")
            .matches(host)
        val webAddress = parsed != null &&
            (parsed.scheme.equals("http", true) || parsed.scheme.equals("https", true)) &&
            validDomain && !clean.any { it.isWhitespace() }
        if (webAddress) {
            if (isDirectMediaPageUrl(candidateAddress)) {
                context.startActivity(Intent(context, SearchActivity::class.java).apply {
                    putExtra(SearchActivity.EXTRA_ANALYZE_URL, candidateAddress)
                })
            } else {
                context.startActivity(Intent(context, BrowserActivity::class.java).apply {
                    putExtra(BrowserActivity.EXTRA_START_URL, candidateAddress)
                })
            }
            return
        }
        query = clean
        selectedTab = tab
        hasSearched = true
        focusManager.clearFocus()
        suggestions = emptyList()
        if (!append) {
            searchGeneration += 1
            page = 0
            globalCursor = null
            globalResults = emptyList()
            hasMore = false
            consecutiveEmptyPages = 0
            results = emptyList()
            playlists = emptyList()
            FeedEngagement.record(context, "search", "", clean, topic = tab.lowercase())
            history = FeedEngagement.searchHistory(context)
        }
        val requestId = searchGeneration
        loading = true
        status = if (append) "Loading more results…" else "Searching across platforms…"

        // The authenticated global provider is supplemental: local discovery
        // continues independently and remains usable if the server or its
        // provider quota is unavailable.
        if (signedInUid != null && tab != "Shorts" && tab != "Music" &&
            (!append || globalCursor != null)
        ) {
            val expectedUid = signedInUid
            val cursor = if (append) globalCursor else null
            scope.launch {
                val globalPage = runCatching {
                    val locale = java.util.Locale.getDefault()
                    val region = locale.country.uppercase()
                        .takeIf { it.matches(Regex("[A-Z]{2}")) } ?: "IN"
                    MobsterApi.discoverVideos(
                        clean,
                        cursor = cursor,
                        limit = 20,
                        regionCode = region,
                        language = locale.language.takeIf { it.matches(Regex("[a-zA-Z]{2,3}")) },
                        expectedUid = expectedUid
                    )
                }.getOrNull() ?: return@launch

                if (requestId != searchGeneration ||
                    query.trim() != clean ||
                    selectedTab != tab ||
                    FirebaseAuth.getInstance().currentUser?.takeUnless { it.isAnonymous }?.uid != expectedUid
                ) return@launch

                globalCursor = globalPage.nextCursor
                val discovered = globalPage.items
                    .filter { tab != "Live" || it.liveState == "live" }
                    .map { item ->
                        DiscoverySearchResult(
                            id = item.providerContentId,
                            title = item.title,
                            url = item.canonicalUrl,
                            thumbnail = item.thumbnailUrl,
                            uploader = item.creatorName,
                            duration = 0,
                            platform = "YouTube",
                            channelId = item.creatorId,
                            isLive = item.liveState == "live",
                            liveStatus = item.liveState
                        )
                    }
                globalResults = (globalResults + discovered).distinctBy { it.url }
                results = (results + discovered).distinctBy { it.url }
                hasMore = hasMore || globalCursor != null
                if (discovered.isNotEmpty()) status = "${results.size} results"
            }
        }

        scope.launch {
            try {
                val raw = withContext(Dispatchers.IO) {
                    ensureVidzapPython(context)
                    MobsterCloudInteractions.awaitEngagementEvents()
                val profile = FeedEngagement.profile(context)
                    profile.put("seen_urls", JSONArray(results.map { it.url }))
                    Python.getInstance().getModule("feed_bridge")
                        .callAttr("search_videos", clean, 24, if (append) page + 1 else 0,
                            profile.toString(), surfaceFor(tab)).toString()
                }
                if (requestId != searchGeneration) return@launch
                val json = JSONObject(raw)
                page = if (append) page + 1 else 0
                if (!json.optBoolean("ok")) {
                    val combined = (if (append) results else emptyList()) + globalResults
                    results = combined.distinctBy { it.url }
                    hasMore = json.optBoolean("has_more", false) || globalCursor != null
                    status = if (results.isNotEmpty()) "${results.size} results"
                        else if (hasMore) "No matches in this batch · checking more sources…"
                        else json.optString("error", "No results found. Try another search.")
                    if (hasMore && consecutiveEmptyPages < 3) {
                        consecutiveEmptyPages += 1
                        val retryNumber = consecutiveEmptyPages
                        scope.launch {
                            delay(300L * retryNumber)
                            while (loading && query.trim() == clean && selectedTab == tab) delay(100)
                            if (requestId == searchGeneration && query.trim() == clean && selectedTab == tab && hasMore) {
                                runSearch(clean, tab, append = true)
                            }
                        }
                    }
                } else {
                    val playlistArray = json.optJSONArray("playlists") ?: JSONArray()
                    val foundPlaylists = buildList {
                        for (index in 0 until playlistArray.length()) {
                            val item = playlistArray.optJSONObject(index) ?: continue
                            val url = item.optString("url")
                            if (!url.startsWith("https://") && !url.startsWith("http://")) continue
                            add(DiscoveryPlaylistResult(
                                item.optString("id", url),
                                item.optString("title", "Playlist"),
                                url,
                                item.optString("thumbnail"),
                                item.optString("uploader"),
                                item.optInt("playlist_count"),
                                item.optString("platform", "YouTube")
                            ))
                        }
                    }
                    playlists = (if (append) playlists + foundPlaylists else foundPlaylists).distinctBy { it.url }
                    val array = json.optJSONArray("videos") ?: JSONArray()
                    val found = buildList {
                        for (index in 0 until array.length()) {
                            val item = array.optJSONObject(index) ?: continue
                            val url = item.optString("url")
                            if (!url.startsWith("https://") && !url.startsWith("http://")) continue
                            add(DiscoverySearchResult(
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
                                item.optString("channel_id"),
                                item.optString("channel_url"),
                                item.optString("creator_avatar"),
                                item.optBoolean("is_live"),
                                item.optString("live_status"),
                                item.optInt("width"),
                                item.optInt("height")
                            ))
                        }
                    }
                    val combinedFound = found + globalResults
                    results = (if (append) results + combinedFound else combinedFound).distinctBy { it.url }
                    val sourceHasMore = json.optBoolean("has_more", false)
                    hasMore = sourceHasMore || globalCursor != null
                    status = if (results.isEmpty() && playlists.isEmpty()) {
                        if (sourceHasMore) "No matches in this batch · checking more sources…"
                        else "No results found. Try a different phrase."
                    } else "${results.size} results"
                    if (combinedFound.isEmpty() && foundPlaylists.isEmpty() && hasMore && consecutiveEmptyPages < 3) {
                        consecutiveEmptyPages += 1
                        val retryNumber = consecutiveEmptyPages
                        scope.launch {
                            delay(300L * retryNumber)
                            while (loading && query.trim() == clean && selectedTab == tab) delay(100)
                            if (requestId == searchGeneration && query.trim() == clean && selectedTab == tab && hasMore) {
                                runSearch(clean, tab, append = true)
                            }
                        }
                    } else if (combinedFound.isNotEmpty() || foundPlaylists.isNotEmpty()) {
                        consecutiveEmptyPages = 0
                    }
                }
            } catch (error: Exception) {
                if (requestId == searchGeneration) {
                    status = "Search failed. Check your connection and try again."
                    android.util.Log.e("MobsterSearch", "Discovery search failed", error)
                }
            } finally {
                if (requestId == searchGeneration) loading = false
            }
        }
    }

    LaunchedEffect(query) {
        val term = query.trim()
        if (term.length < 2 || hasSearched && term == initialQuery) {
            suggestions = emptyList()
        } else {
            delay(240)
            suggestions = withContext(Dispatchers.IO) { fetchDiscoverySuggestions(term) }
        }
    }

    LaunchedEffect(defaultQuery) {
        if (defaultQuery.isNotBlank()) runSearch(defaultQuery)
    }

    BackHandler(onBack = onBack)

    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = MobsterSpacing.xxs, end = MobsterSpacing.sm, top = MobsterSpacing.xs, bottom = MobsterSpacing.xs).heightIn(min = MobsterTouchTarget.minimum),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.Outlined.ArrowBack, contentDescription = "Back")
            }
            TextField(
                value = query,
                onValueChange = { query = it; hasSearched = false },
                modifier = Modifier.weight(1f),
                singleLine = true,
                shape = RoundedCornerShape(MobsterCorners.control),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent
                ),
                placeholder = { Text("Search videos, creators, music...") },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                trailingIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = { runSearch(query) },
                            enabled = query.isNotBlank()
                        ) {
                            Icon(Icons.Outlined.Search, contentDescription = "Search")
                        }
                        if (query.isNotBlank()) IconButton(onClick = {
                            query = ""
                            results = emptyList()
                            globalResults = emptyList()
                            globalCursor = null
                            playlists = emptyList()
                            hasMore = false
                            hasSearched = false
                        }) {
                            Icon(Icons.Outlined.Clear, contentDescription = "Clear search")
                        }
                        IconButton(onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val pasted = runCatching {
                                clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
                                    ?.coerceToText(context)?.toString()?.trim()
                            }.getOrNull().orEmpty()
                            if (pasted.isNotBlank()) query = pasted
                            else Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                        }) {
                            Icon(Icons.Outlined.ContentPaste, contentDescription = "Paste link")
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { runSearch(query) })
            )
        }

        if (suggestions.isNotEmpty() && !hasSearched) {
            Surface(
                modifier = Modifier.fillMaxWidth().padding(horizontal = MobsterSpacing.md),
                shape = RoundedCornerShape(MobsterCorners.card),
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {
                Column {
                    suggestions.take(7).forEach { suggestion ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = MobsterTouchTarget.minimum).clickable { runSearch(suggestion) }
                                .padding(horizontal = MobsterSpacing.md, vertical = MobsterSpacing.xs),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Outlined.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(suggestion, Modifier.padding(start = MobsterSpacing.sm), maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }

        if (!hasSearched && suggestions.isEmpty() && query.isBlank()) {
            Text("Popular Topics", Modifier.padding(start = MobsterSpacing.md, top = MobsterSpacing.lg, bottom = MobsterSpacing.sm),
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Column(
                Modifier.fillMaxWidth().padding(horizontal = MobsterSpacing.md),
                verticalArrangement = Arrangement.spacedBy(MobsterSpacing.xs)
            ) {
                listOf(
                    listOf("Trending", "Music"),
                    listOf("Gaming", "Comedy")
                ).forEach { rowTerms ->
                    Row(horizontalArrangement = Arrangement.spacedBy(MobsterSpacing.xs)) {
                        rowTerms.forEach { term ->
                            FilterChip(
                                selected = false,
                                onClick = { runSearch(term) },
                                label = { Text(term) }
                            )
                        }
                    }
                }
            }
            if (history.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = MobsterSpacing.md, end = MobsterSpacing.sm, top = MobsterSpacing.lg),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Recent searches", style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = {
                        history = FeedEngagement.clearSearchHistory(context)
                    }) { Text("Clear all") }
                }
                history.take(8).forEach { term ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = MobsterTouchTarget.minimum).clickable { runSearch(term) }
                            .padding(horizontal = MobsterSpacing.md, vertical = MobsterSpacing.xs),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Outlined.History, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(term, Modifier.weight(1f).padding(start = 12.dp), maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                        IconButton(onClick = { history = FeedEngagement.removeSearchHistory(context, term) }) {
                            Icon(Icons.Outlined.Clear, contentDescription = "Remove search")
                        }
                    }
                }
            }
        }

        if (!hasSearched && query.isBlank()) {
            Box(
                modifier = Modifier.fillMaxWidth().weight(1f).padding(horizontal = MobsterSpacing.md),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(MobsterSpacing.sm)
                ) {
                    Icon(
                        Icons.Outlined.Search,
                        contentDescription = null,
                        modifier = Modifier.size(64.dp),
                        tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.78f)
                    )
                    Text(
                        "Search anything you love",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "Explore videos, music, creators and live streams",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        if (hasSearched) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = MobsterSpacing.sm, vertical = MobsterSpacing.xs),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf("All", "Videos", "Music", "Shorts", "Live").forEach { tab ->
                    FilterChip(
                        selected = selectedTab == tab,
                        onClick = { if (selectedTab != tab) runSearch(query, tab) },
                        label = { Text(tab) },
                        leadingIcon = if (selectedTab == tab) {
                            { Icon(if (tab == "Music") Icons.Outlined.MusicNote else Icons.Outlined.SmartDisplay, null, Modifier.size(16.dp)) }
                        } else null
                    )
                }
            }
        }

        if (hasSearched) {
            Text(status, Modifier.fillMaxWidth().padding(horizontal = MobsterSpacing.md, vertical = MobsterSpacing.xxs),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (results.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = MobsterSpacing.md),
                    horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { returnResultsToHome() }) {
                        Text("Show ${results.size} results in Home")
                    }
                }
            }
            if (selectedTab == "Shorts") {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MobsterSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(MobsterSpacing.md),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        horizontal = MobsterSpacing.md, vertical = MobsterSpacing.sm
                    )
                ) {
                    if (results.isEmpty() && loading) {
                        gridItems(List(6) { it }) { Box(Modifier.fillMaxWidth().height(270.dp).background(
                            MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(MobsterCorners.card))) }
                    }
                    gridItems(results, key = { it.url }) { item ->
                        ShortsSearchGridCard(item, onPlay = { openMedia(item) }, onDownload = { downloadMedia(item) })
                    }
                    item {
                        if (loading && results.isNotEmpty()) CircularProgressIndicator(Modifier.padding(16.dp).size(22.dp))
                        else if (hasMore) TextButton(onClick = { runSearch(query, selectedTab, append = true) }) {
                            Text("Load more")
                        }
                    }
                }
            } else {
                LazyColumn(
                    Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(MobsterSpacing.sm),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = MobsterSpacing.sm, vertical = MobsterSpacing.xs)
                ) {
                    if (results.isEmpty() && loading) {
                        items(5) {
                            Box(Modifier.fillMaxWidth().height(112.dp).background(
                                MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(MobsterCorners.card)))
                        }
                    }
                    if (results.isEmpty() && playlists.isEmpty() && !loading) {
                        item {
                            Surface(
                                onClick = { runSearch(query, selectedTab, append = hasMore) },
                                modifier = Modifier.fillMaxWidth().heightIn(min = MobsterTouchTarget.minimum),
                                shape = RoundedCornerShape(MobsterCorners.card),
                                color = MaterialTheme.colorScheme.surfaceVariant
                            ) {
                                Column(Modifier.padding(MobsterSpacing.md), verticalArrangement = Arrangement.spacedBy(MobsterSpacing.xs)) {
                                    Text(if (hasMore) "Still searching" else "No results found", style = MaterialTheme.typography.titleMedium)
                                    Text(if (hasMore) "This batch had no new matches. Load the next batch or wait for the next source response."
                                        else "Try another search or retry this one.", style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(if (hasMore) "Load more results" else "Retry search",
                                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                    items(playlists, key = { "playlist:${it.url}" }) { playlist ->
                        Card(
                            modifier = Modifier.fillMaxWidth().clickable {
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
                                    modifier = Modifier.size(width = 112.dp, height = 76.dp), contentScale = ContentScale.Crop)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text("PLAYLIST · ${playlist.platform}", style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary)
                                    Text(playlist.title, style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text("${playlist.uploader.ifBlank { playlist.platform }} · " +
                                        (if (playlist.videoCount > 0) "${playlist.videoCount} videos" else "Playlist"),
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    items(results, key = { it.url }) { item ->
                        SearchResultCard(item = item, onPlay = { openMedia(item) }, onDownload = { downloadMedia(item) })
                    }
                    item {
                        if (loading && results.isNotEmpty()) {
                            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.Center) {
                                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                            }
                        } else if (hasMore) {
                            Surface(
                                onClick = { runSearch(query, selectedTab, append = true) },
                                modifier = Modifier.fillMaxWidth().heightIn(min = MobsterTouchTarget.minimum),
                                shape = RoundedCornerShape(MobsterCorners.control),
                                color = MaterialTheme.colorScheme.surfaceVariant
                            ) {
                                Text("Load more results", Modifier.padding(MobsterSpacing.md),
                                    color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        }
        MobsterBottomBar(selectedTab = 6, onSelect = { destination ->
            if (destination != 6) onNavigate(destination)
        })
    }
    downloadTarget?.let { item ->
        val headers = org.json.JSONObject().apply {
            put("referer", item.url)
            put("user-agent", runCatching { android.webkit.WebSettings.getDefaultUserAgent(context) }.getOrDefault(""))
            android.webkit.CookieManager.getInstance().getCookie(item.url)?.takeIf { it.isNotBlank() }?.let {
                put("cookie", it)
            }
        }.toString()
        DownloadOptionsSheet(
            url = item.url,
            mediaTitle = item.title,
            thumbnailUrl = item.thumbnail,
            headersJson = headers,
            onDismiss = { downloadTarget = null }
        )
    }
}


@Composable
private fun ShortsSearchGridCard(
    item: DiscoverySearchResult,
    onPlay: () -> Unit,
    onDownload: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Card(
            modifier = Modifier.fillMaxWidth().clickable(onClick = onPlay),
            shape = RoundedCornerShape(MobsterCorners.card),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Box(Modifier.fillMaxWidth().aspectRatio(0.58f)) {
                if (item.thumbnail.isNotBlank()) {
                    AsyncImage(model = item.thumbnail, contentDescription = item.title,
                        modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                } else {
                    Icon(Icons.Outlined.PlayArrow, null, Modifier.align(Alignment.Center).size(42.dp))
                }
                if (item.duration > 0) {
                    Surface(Modifier.align(Alignment.TopEnd).padding(7.dp),
                        color = Color.Black.copy(alpha = 0.72f), shape = RoundedCornerShape(6.dp)) {
                        Text(formatSearchDuration(item.duration), Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                            color = Color.White, style = MaterialTheme.typography.labelSmall)
                    }
                }
                Surface(
                    Modifier.align(Alignment.BottomStart).fillMaxWidth(),
                    color = Color.Black.copy(alpha = 0.72f),
                    shape = RoundedCornerShape(bottomStart = MobsterCorners.card, bottomEnd = MobsterCorners.card)
                ) {
                    Text(item.title, Modifier.padding(horizontal = 9.dp, vertical = 8.dp),
                        color = Color.White, style = MaterialTheme.typography.labelLarge,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            if (item.creatorAvatar.isNotBlank()) {
                AsyncImage(model = item.creatorAvatar, contentDescription = "Creator avatar",
                    modifier = Modifier.size(36.dp).clip(CircleShape), contentScale = ContentScale.Crop)
            } else {
                Surface(modifier = Modifier.size(36.dp), shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceVariant) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(item.uploader.firstOrNull()?.uppercase() ?: "•",
                            style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(item.uploader.ifBlank { item.platform }, style = MaterialTheme.typography.labelMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    buildList {
                        if (item.viewCount > 0) add("${formatSearchCount(item.viewCount)} views")
                        add(item.platform)
                    }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                if (item.creatorFollowers > 0L) Text(
                    "${formatSearchCount(item.creatorFollowers)} ${if (item.platform.contains("youtube", true)) "subscribers" else "followers"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = onDownload, modifier = Modifier.size(38.dp)) {
                Icon(Icons.Outlined.Download, contentDescription = "Download Short",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private fun formatSearchCount(value: Long): String = when {
    value >= 1_000_000_000L -> String.format(java.util.Locale.US, "%.1fB", value / 1_000_000_000.0)
    value >= 1_000_000L -> String.format(java.util.Locale.US, "%.1fM", value / 1_000_000.0)
    value >= 1_000L -> String.format(java.util.Locale.US, "%.1fK", value / 1_000.0)
    else -> value.toString()
}

@Composable
private fun SearchResultCard(
    item: DiscoverySearchResult,
    onPlay: () -> Unit,
    onDownload: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(MobsterCorners.card),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Row(Modifier.fillMaxWidth().padding(MobsterSpacing.sm), horizontalArrangement = Arrangement.spacedBy(MobsterSpacing.sm)) {
            Box(Modifier.size(width = 132.dp, height = 88.dp).background(
                MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(MobsterCorners.control)
            ).clickable(onClick = onPlay)) {
                if (item.thumbnail.isNotBlank()) {
                    AsyncImage(model = item.thumbnail, contentDescription = item.title,
                        modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                } else {
                    Icon(Icons.Outlined.PlayArrow, null, Modifier.align(Alignment.Center).size(34.dp))
                }
                if (item.duration > 0) {
                    Surface(Modifier.align(Alignment.BottomEnd).padding(5.dp),
                        color = Color.Black.copy(alpha = 0.78f), shape = RoundedCornerShape(5.dp)) {
                        Text(formatSearchDuration(item.duration), Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                            color = Color.White, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MobsterSpacing.xxs)) {
                Text(item.title, style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(item.uploader.ifBlank { item.platform }, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (item.isLive) {
                    Surface(
                        shape = RoundedCornerShape(5.dp),
                        color = Color(0xFFD92D3A)
                    ) {
                        Text(
                            "LIVE",
                            Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Text(item.platform, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.weight(1f))
                Row(horizontalArrangement = Arrangement.spacedBy(MobsterSpacing.xxs), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onPlay, modifier = Modifier.size(MobsterTouchTarget.minimum)) {
                        Icon(Icons.Outlined.PlayArrow, contentDescription = "Play")
                    }
                    IconButton(onClick = onDownload, modifier = Modifier.size(MobsterTouchTarget.minimum)) {
                        Icon(Icons.Outlined.Download, contentDescription = "Download")
                    }
                }
            }
        }
    }
}

private fun fetchDiscoverySuggestions(query: String): List<String> {
    // Opening a connection can itself throw (DNS, proxy, malformed URL, etc.).
    // Keep that operation inside the guarded block so suggestion failures never
    // crash the search screen.
    var connection: HttpURLConnection? = null
    return try {
        val encodedQuery = Uri.encode(query.trim().take(160))
        connection = URL(
            "https://suggestqueries.google.com/complete/search?client=firefox&q=$encodedQuery"
        ).openConnection() as? HttpURLConnection ?: return emptyList()
        connection.connectTimeout = 2500
        connection.readTimeout = 2500
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", "Mobster/1.0")
        if (connection.responseCode !in 200..299) return emptyList()

        val root = JSONArray(connection.inputStream.bufferedReader().use { it.readText() })
        val values = root.optJSONArray(1) ?: return emptyList()
        buildList {
            for (index in 0 until values.length()) {
                val value = values.optString(index).trim()
                if (value.isNotBlank()) add(value)
            }
        }.distinct().take(7)
    } catch (_: Exception) {
        // Suggestions are optional; search itself must remain usable offline.
        emptyList()
    } finally {
        connection?.disconnect()
    }
}

private fun formatSearchDuration(seconds: Int): String {
    val safe = seconds.coerceAtLeast(0)
    return "${safe / 60}:${(safe % 60).toString().padStart(2, '0')}"
}
