package com.inzyhere.universalvideoextractor

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.ValueCallback
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ArrowForward
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

class BrowserActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        val startUrl = intent.getStringExtra(EXTRA_START_URL).orEmpty().ifBlank { "https://www.google.com" }
        setContent {
            MobsterAppTheme {
                MobsterBrowser(startUrl = startUrl, onDownload = { mediaUrl, headersJson ->
                    startActivity(android.content.Intent(this, SearchActivity::class.java).apply {
                        putExtra(SearchActivity.EXTRA_ANALYZE_URL, mediaUrl)
                        putExtra(SearchActivity.EXTRA_REQUEST_HEADERS, headersJson)
                    })
                }, onDownloadPlaylist = { playlistUrl, headersJson ->
                    startActivity(android.content.Intent(this, SearchActivity::class.java).apply {
                        putExtra(SearchActivity.EXTRA_ANALYZE_URL, playlistUrl)
                        putExtra(SearchActivity.EXTRA_REQUEST_HEADERS, headersJson)
                        putExtra(SearchActivity.EXTRA_SOURCE_KIND, "in_app_browser")
                    })
                }, onPlay = { mediaUrl, headersJson ->
                    startActivity(android.content.Intent(this, VideoPlayerActivity::class.java).apply {
                        putExtra(VideoPlayerActivity.EXTRA_PLAYER_URL, mediaUrl)
                        putExtra(VideoPlayerActivity.EXTRA_PLAYER_TITLE, "Web video")
                        putExtra(VideoPlayerActivity.EXTRA_PLAYER_HEADERS, headersJson)
                    })
                })
            }
        }
    }

    companion object { const val EXTRA_START_URL = "com.inzyhere.mobster.BROWSER_START_URL" }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun MobsterBrowser(
    startUrl: String,
    onDownload: (String, String) -> Unit,
    onDownloadPlaylist: (String, String) -> Unit,
    onPlay: (String, String) -> Unit
) {
    val context = LocalContext.current
    val browserPrefs = remember(context) { context.getSharedPreferences("mobster_browser", Context.MODE_PRIVATE) }
    fun readBrowserUrls(key: String): List<String> = runCatching {
        val saved = org.json.JSONArray(browserPrefs.getString(key, "[]"))
        (0 until saved.length()).mapNotNull { index ->
            saved.optString(index).takeIf { it.startsWith("https://") || it.startsWith("http://") }
        }
    }.getOrDefault(emptyList())
    fun writeBrowserUrls(key: String, urls: List<String>) {
        val json = org.json.JSONArray()
        urls.forEach { json.put(it) }
        browserPrefs.edit().putString(key, json.toString()).apply()
    }
    var history by remember { mutableStateOf(readBrowserUrls("history")) }
    var bookmarks by remember { mutableStateOf(readBrowserUrls("bookmarks")) }
    var showHistory by remember { mutableStateOf(false) }
    var showBookmarks by remember { mutableStateOf(false) }
    val currentUrl = remember { mutableStateOf(startUrl) }
    val address = remember { mutableStateOf(startUrl) }
    val detectedMedia = remember { mutableStateOf("") }
    val detectedHeaders = remember { mutableStateOf("") }
    val progress = remember { mutableStateOf(0) }
    val webViewState = remember { mutableStateOf<WebView?>(null) }
    val pendingFileChooser = remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    val fileChooserLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = pendingFileChooser.value
        if (callback != null) {
            val data = result.data
            val selected = if (result.resultCode == Activity.RESULT_OK) {
                val clip = data?.clipData
                when {
                    clip != null -> Array(clip.itemCount) { index -> clip.getItemAt(index).uri }
                    data?.data != null -> arrayOf(data.data!!)
                    else -> null
                }
            } else null
            callback.onReceiveValue(selected)
            pendingFileChooser.value = null
        }
    }
    var webViewGeneration by remember { mutableStateOf(0) }

    fun pageRequestHeaders(): String {
        val pageUrl = currentUrl.value
        if (!pageUrl.startsWith("https://") && !pageUrl.startsWith("http://")) return ""
        val cookie = android.webkit.CookieManager.getInstance().getCookie(pageUrl).orEmpty()
        val headers = if (cookie.isNotBlank()) mapOf("Cookie" to cookie) else emptyMap()
        return MediaRequestHeaders.fromMap(
            headers,
            fallbackReferer = pageUrl,
            fallbackUserAgent = webViewState.value?.settings?.userAgentString
        )
    }

    fun navigate(raw: String) {
        val value = raw.trim()
        if (value.isBlank()) return
        val target = when {
            value.startsWith("https://") || value.startsWith("http://") -> value
            value.contains(".") && !value.contains(" ") -> "https://$value"
            else -> "https://www.google.com/search?q=" + Uri.encode(value)
        }
        address.value = target
        webViewState.value?.loadUrl(target)
    }

    BackHandler(enabled = webViewState.value?.canGoBack() == true) {
        webViewState.value?.goBack()
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = MobsterSpacing.xs, vertical = MobsterSpacing.xs).heightIn(min = MobsterTouchTarget.minimum),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (webViewState.value?.canGoBack() == true) webViewState.value?.goBack() }) {
                Icon(Icons.Outlined.ArrowBack, contentDescription = "Back")
            }
            IconButton(onClick = { if (webViewState.value?.canGoForward() == true) webViewState.value?.goForward() }) {
                Icon(Icons.Outlined.ArrowForward, contentDescription = "Forward")
            }
            TextField(
                value = address.value, onValueChange = { address.value = it },
                modifier = Modifier.weight(1f), singleLine = true,
                shape = RoundedCornerShape(MobsterCorners.control),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent
                ),
                placeholder = { Text("Search or enter address") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { navigate(address.value) })
            )
            IconButton(onClick = { navigate(address.value) }) {
                Icon(Icons.Outlined.Search, contentDescription = "Go")
            }
            IconButton(onClick = {
                val page = currentUrl.value
                if (page.startsWith("https://") || page.startsWith("http://")) {
                    bookmarks = if (page in bookmarks) bookmarks.filterNot { it == page }
                    else (listOf(page) + bookmarks).take(200)
                    writeBrowserUrls("bookmarks", bookmarks)
                }
            }) {
                Icon(Icons.Outlined.BookmarkBorder, contentDescription = "Save or remove bookmark",
                    tint = if (currentUrl.value in bookmarks) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            }
            IconButton(onClick = { showHistory = true }) {
                Icon(Icons.Outlined.History, contentDescription = "Browsing history")
            }
        }
        if (progress.value in 1..99) {
            androidx.compose.material3.LinearProgressIndicator(progress = { progress.value / 100f },
                modifier = Modifier.fillMaxWidth())
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
        key(webViewGeneration) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                WebView(ctx).apply {
                    webViewState.value = this
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.loadsImagesAutomatically = true
                    android.webkit.CookieManager.getInstance().setAcceptCookie(true)
                    android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    settings.mediaPlaybackRequiresUserGesture = true
                    settings.loadsImagesAutomatically = true
                    webChromeClient = object : WebChromeClient() {
                        override fun onShowFileChooser(
                            webView: WebView?,
                            filePathCallback: ValueCallback<Array<Uri>>?,
                            fileChooserParams: WebChromeClient.FileChooserParams?
                        ): Boolean {
                            pendingFileChooser.value?.onReceiveValue(null)
                            pendingFileChooser.value = filePathCallback
                            if (filePathCallback == null || fileChooserParams == null) {
                                pendingFileChooser.value = null
                                return false
                            }
                            return try {
                                val pickerIntent = fileChooserParams.createIntent().apply {
                                    addCategory(Intent.CATEGORY_OPENABLE)
                                    putExtra(
                                        Intent.EXTRA_ALLOW_MULTIPLE,
                                        fileChooserParams.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE
                                    )
                                    val accepted = fileChooserParams.acceptTypes
                                        .map { it.trim() }
                                        .filter { it.isNotBlank() && it != "*/*" }
                                        .distinct()
                                    if (accepted.size == 1) type = accepted.first()
                                    else if (accepted.isNotEmpty()) {
                                        type = "*/*"
                                        putExtra(Intent.EXTRA_MIME_TYPES, accepted.toTypedArray())
                                    } else type = "*/*"
                                }
                                fileChooserLauncher.launch(Intent.createChooser(pickerIntent, "Choose file"))
                                true
                            } catch (_: Exception) {
                                pendingFileChooser.value?.onReceiveValue(null)
                                pendingFileChooser.value = null
                                true
                            }
                        }

                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                            progress.value = newProgress
                            view?.url?.let { currentUrl.value = it; address.value = it }
                        }
                    }
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                            val target = request?.url?.toString().orEmpty()
                            if (target.startsWith("http://", ignoreCase = true) ||
                                target.startsWith("https://", ignoreCase = true)) return false

                            // Instagram's web player can redirect its Play button to an
                            // Android intent:// applink. WebView cannot navigate that scheme.
                            // Hand the intent to Android; if no app can handle it, stay in
                            // Mobster and open the canonical public Reel URL instead.
                            if (target.startsWith("intent:", ignoreCase = true)) {
                                val parsed = runCatching {
                                    Intent.parseUri(target, Intent.URI_INTENT_SCHEME)
                                }.getOrNull()
                                val fallback = parsed?.getStringExtra("browser_fallback_url")
                                    ?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                                    ?: instagramWebFallback(target)
                                val launchable = parsed?.apply {
                                    addCategory(Intent.CATEGORY_BROWSABLE)
                                    component = null
                                    selector = null
                                }
                                val openedExternally = runCatching {
                                    if (launchable != null && launchable.resolveActivity(context.packageManager) != null) {
                                        context.startActivity(launchable)
                                        true
                                    } else false
                                }.getOrDefault(false)
                                if (!openedExternally && !fallback.isNullOrBlank()) {
                                    address.value = fallback
                                    view?.loadUrl(fallback)
                                }
                                return true
                            }

                            // Never let unsupported schemes such as intent:// reach WebView.
                            return true
                        }
                        override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                            detectedMedia.value = ""
                            detectedHeaders.value = ""
                            url?.let { currentUrl.value = it; address.value = it }
                        }
                        override fun onPageFinished(view: WebView?, url: String?) {
                            url?.let {
                                currentUrl.value = it
                                address.value = it
                                if (it.startsWith("https://") || it.startsWith("http://")) {
                                    history = (listOf(it) + history.filterNot { saved -> saved == it }).take(100)
                                    writeBrowserUrls("history", history)
                                }
                            }
                            view?.evaluateJavascript(
                                "(function(){var v=document.querySelectorAll('video');for(var i=0;i<v.length;i++){var s=v[i].currentSrc||v[i].src||(v[i].querySelector('source')||{}).src;if(s&&/^https?:/.test(s))return s;}return '';})()"
                            ) { value ->
                                val candidate = runCatching { org.json.JSONTokener(value).nextValue() as? String }.getOrNull().orEmpty()
                                if (candidate.startsWith("https://") || candidate.startsWith("http://")) {
                                    detectedMedia.value = candidate
                                    val cookie = url?.let {
                                        android.webkit.CookieManager.getInstance().getCookie(it)
                                    }.orEmpty()
                                    detectedHeaders.value = MediaRequestHeaders.fromMap(
                                        if (cookie.isNotBlank()) mapOf("Cookie" to cookie) else emptyMap(),
                                        fallbackReferer = url,
                                        fallbackUserAgent = view?.settings?.userAgentString
                                    )
                                }
                            }
                        }
                        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): android.webkit.WebResourceResponse? {
                            val mediaUri = request?.url
                            val raw = mediaUri?.toString().orEmpty()
                            val host = mediaUri?.host.orEmpty().lowercase()
                            val path = mediaUri?.encodedPath.orEmpty().lowercase()
                            val query = mediaUri?.encodedQuery.orEmpty().lowercase()
                            val mediaExtension = Regex("""\.(?:m3u8|mpd|mp4|m4v|webm|mov|mp3|m4a|aac|ogg)(?:$|/)""")
                                .containsMatchIn(path)
                            val mimeQuery = Regex("""(?:^|&)mime=(?:audio|video)(?:%2f|/)""")
                                .containsMatchIn(query)
                            // YouTube media URLs are commonly extensionless /videoplayback endpoints.
                            val youtubeMedia = host.endsWith(".googlevideo.com") && path.startsWith("/videoplayback")
                            val candidate = mediaExtension || mimeQuery || youtubeMedia
                            if (candidate && (raw.startsWith("https://") || raw.startsWith("http://"))) {
                                val requestHeaders = request?.requestHeaders.orEmpty()
                                val webView = view ?: return null
                                webView.post {
                                    val pageUrl = webView.url ?: currentUrl.value
                                    val headersWithCookies = requestHeaders.toMutableMap()
                                    if (headersWithCookies.keys.none { it.equals("cookie", ignoreCase = true) }) {
                                        val cookieManager = android.webkit.CookieManager.getInstance()
                                        val mediaCookie = cookieManager.getCookie(raw).orEmpty()
                                        val pageCookie = cookieManager.getCookie(pageUrl).orEmpty()
                                        val cookie = mediaCookie.ifBlank { pageCookie }
                                        if (cookie.isNotBlank()) headersWithCookies["Cookie"] = cookie
                                    }
                                    detectedHeaders.value = MediaRequestHeaders.fromMap(
                                        headersWithCookies,
                                        fallbackReferer = pageUrl,
                                        fallbackUserAgent = webView.settings.userAgentString
                                    )
                                    detectedMedia.value = raw
                                }
                            }
                            return null
                        }
                        override fun onRenderProcessGone(
                            view: WebView,
                            detail: android.webkit.RenderProcessGoneDetail
                        ): Boolean {
                            // A renderer crash leaves this WebView unusable. Destroy it and
                            // let Compose create a fresh instance at the last known page URL.
                            view.stopLoading()
                            view.destroy()
                            webViewState.value = null
                            detectedMedia.value = ""
                            detectedHeaders.value = ""
                            progress.value = 0
                            webViewGeneration += 1
                            return true
                        }
                    }
                    loadUrl(currentUrl.value.ifBlank { startUrl })
                }
            },
            update = { if (it.url.isNullOrBlank()) it.loadUrl(currentUrl.value.ifBlank { startUrl }) }
        )
        }
        if (detectedMedia.value.isNotBlank() || isProbablePlaylistUrl(currentUrl.value)) {
            Column(
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.End
            ) {
                if (detectedMedia.value.isNotBlank()) {
                    SmallFloatingActionButton(
                        onClick = { onPlay(detectedMedia.value, detectedHeaders.value) },
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                    ) {
                        Icon(Icons.Outlined.PlayArrow, contentDescription = "Play in Mobster")
                    }
                    SmallFloatingActionButton(
                        onClick = { onDownload(detectedMedia.value, detectedHeaders.value) },
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ) {
                        Icon(Icons.Outlined.Download, contentDescription = "Download detected media")
                    }
                }
                if (isProbablePlaylistUrl(currentUrl.value)) {
                    SmallFloatingActionButton(
                        onClick = {
                            val headers = detectedHeaders.value.ifBlank { pageRequestHeaders() }
                            onDownloadPlaylist(currentUrl.value, headers)
                        },
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                    ) {
                        Icon(
                            Icons.Outlined.Download,
                            contentDescription = "Download complete playlist as one video"
                        )
                    }
                }
            }
        }
        }
        if (showHistory) {
            AlertDialog(
                onDismissRequest = { showHistory = false },
                title = { Text("History") },
                text = {
                    Column {
                        if (history.isEmpty()) Text("No browsing history yet.")
                        history.take(12).forEach { item ->
                            TextButton(onClick = { showHistory = false; navigate(item) }) {
                                Text(item, maxLines = 1)
                            }
                        }
                    }
                },
                confirmButton = {
                    Row {
                        TextButton(onClick = { history = emptyList(); writeBrowserUrls("history", history) }) { Text("Clear") }
                        TextButton(onClick = { showHistory = false }) { Text("Close") }
                    }
                }
            )
        }
        if (showBookmarks) {
            AlertDialog(
                onDismissRequest = { showBookmarks = false },
                title = { Text("Bookmarks") },
                text = {
                    Column {
                        if (bookmarks.isEmpty()) Text("No bookmarks saved yet.")
                        bookmarks.take(12).forEach { item ->
                            TextButton(onClick = { showBookmarks = false; navigate(item) }) {
                                Text(item, maxLines = 1)
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { showBookmarks = false }) { Text("Close") } }
            )
        }
        Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (detectedMedia.value.isBlank()) "Browse the web" else "Media candidate detected",
                    modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = { showBookmarks = true }) { Text("Saved") }
                IconButton(onClick = { webViewState.value?.reload() }) {
                    Icon(Icons.Outlined.Refresh, contentDescription = "Refresh")
                }
            }
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            pendingFileChooser.value?.onReceiveValue(null)
            pendingFileChooser.value = null
            webViewState.value?.apply { stopLoading(); loadUrl("about:blank"); destroy() }
            webViewState.value = null
        }
    }
}

private fun instagramWebFallback(intentUrl: String): String? {
    val decoded = runCatching { Uri.decode(intentUrl) }.getOrDefault(intentUrl)
    val reelId = Regex("""/reel/([A-Za-z0-9_-]+)""", RegexOption.IGNORE_CASE)
        .find(decoded)?.groupValues?.getOrNull(1)
    return reelId?.let { "https://www.instagram.com/reel/$it/" }
}
