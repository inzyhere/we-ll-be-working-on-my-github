package com.inzyhere.universalvideoextractor

import android.content.ContentValues
import android.content.ClipboardManager
import android.widget.Toast
import android.net.Uri
import android.media.MediaExtractor
import android.media.MediaMuxer
import android.media.MediaCodec
import android.media.MediaFormat
import java.nio.ByteBuffer
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*

import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.Image
import androidx.compose.foundation.lazy.grid.items
import androidx.activity.compose.BackHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.text.DecimalFormat

const val EXTRA_ANALYZE_URL = "com.inzyhere.vidzap.ANALYZE_URL"

data class VideoFormat(
    val id: String,
    val label: String,
    val ext: String,
    val bytes: Long
)

private fun extractSharedUrl(intent: android.content.Intent): String? {
    val action = intent.action
    if (action !in setOf(
            android.content.Intent.ACTION_SEND,
            android.content.Intent.ACTION_SEND_MULTIPLE,
            android.content.Intent.ACTION_PROCESS_TEXT,
            android.content.Intent.ACTION_VIEW
        )
    ) return null

    val sharedParts = ArrayList<String>()
    intent.dataString?.let(sharedParts::add)
    intent.getCharSequenceExtra(android.content.Intent.EXTRA_TEXT)?.toString()?.let(sharedParts::add)
    intent.getCharSequenceExtra(android.content.Intent.EXTRA_PROCESS_TEXT)?.toString()?.let(sharedParts::add)
    intent.getCharSequenceExtra("android.intent.extra.HTML_TEXT")?.toString()?.let(sharedParts::add)
    intent.clipData?.let { clip ->
        for (index in 0 until clip.itemCount) {
            val item = clip.getItemAt(index)
            item.text?.toString()?.let(sharedParts::add)
            item.htmlText?.let(sharedParts::add)
            item.uri?.toString()?.let(sharedParts::add)
        }
    }
    val match = Regex("https?://[^\\s\\\"'<>]+", RegexOption.IGNORE_CASE)
        .find(sharedParts.joinToString(" "))?.value ?: return null
    val cleaned = match.replace("&amp;", "&").trimEnd('.', ',', ';', ')', ']', '}', '>')
    val parsed = runCatching { Uri.parse(cleaned) }.getOrNull() ?: return null
    return cleaned.takeIf {
        (parsed.scheme.equals("http", true) || parsed.scheme.equals("https", true)) &&
            !parsed.host.isNullOrBlank()
    }
}

internal fun ensureVidzapPython(context: android.content.Context) {
    synchronized(Python::class.java) {
        if (!Python.isStarted()) Python.start(AndroidPlatform(context.applicationContext))
    }
}

class MainActivity : ComponentActivity() {
    private var incomingAnalyzeUrl by mutableStateOf<String?>(null)

    private fun importSharedMedia(payload: SharePayload) {
        payload.mediaUris.forEach { uri ->
            val mime = runCatching { contentResolver.getType(uri) }.getOrNull()
                ?: payload.mimeType ?: "application/octet-stream"
            lifecycleScope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val originalName = contentResolver.query(
                            uri,
                            arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                            null,
                            null,
                            null
                        )?.use { cursor ->
                            if (cursor.moveToFirst()) cursor.getString(0) else null
                        }.orEmpty()
                        val extension = android.webkit.MimeTypeMap.getSingleton()
                            .getExtensionFromMimeType(mime)?.takeIf { it.isNotBlank() }
                            ?: originalName.substringAfterLast('.', "").takeIf { it.isNotBlank() }
                            ?: "media"
                        val safeBase = originalName.substringBeforeLast('.', originalName)
                            .filter { it.isLetterOrDigit() || it == ' ' || it == '_' || it == '-' || it == '.' }
                            .trim()
                            .take(80)
                            .ifBlank { "Shared_media" }
                        val directory = File(cacheDir, "shared_media").apply { mkdirs() }
                        val target = File(directory, "${java.util.UUID.randomUUID()}_${safeBase}.${extension}")
                        contentResolver.openInputStream(uri)?.use { input ->
                            target.outputStream().use { output -> input.copyTo(output) }
                        } ?: throw IllegalStateException("The shared media could not be opened.")
                        Triple(target.absolutePath, mime, originalName.ifBlank { target.name })
                    }
                }
                result.onSuccess { (sourcePath, mediaMime, displayName) ->
                    val request = OneTimeWorkRequestBuilder<SharedMediaImportWorker>()
                        .setInputData(
                            Data.Builder()
                                .putString(SharedMediaImportWorker.KEY_SOURCE_PATH, sourcePath)
                                .putString(SharedMediaImportWorker.KEY_MIME_TYPE, mediaMime)
                                .putString(SharedMediaImportWorker.KEY_DISPLAY_NAME, displayName)
                                .build()
                        )
                        .build()
                    WorkManager.getInstance(this@MainActivity).enqueue(request)
                    Toast.makeText(this@MainActivity, "Importing shared media…", Toast.LENGTH_SHORT).show()
                }.onFailure {
                    Toast.makeText(this@MainActivity, "Could not import shared media", Toast.LENGTH_SHORT).show()
                    android.util.Log.e("MobsterShare", "Shared media import failed", it)
                }
            }
        }
    }

    /**
     * Route external browser/social-app links through the same analyzer screen.
     * Chrome for Android and most Android apps hand links over via ACTION_SEND;
     * ACTION_VIEW also supports an explicit "Open with Mobster" handoff.
     */
    private fun createSharedLinkIntent(payload: SharePayload): android.content.Intent? {
        val sharedUrl = payload.url ?: return null
        val sourceKind = when (intent.action) {
            android.content.Intent.ACTION_VIEW -> "open_with"
            android.content.Intent.ACTION_SEND,
            android.content.Intent.ACTION_SEND_MULTIPLE,
            android.content.Intent.ACTION_PROCESS_TEXT -> "android_share"
            else -> "app_handoff"
        }
        return android.content.Intent(this, SearchActivity::class.java).apply {
            putExtra(SearchActivity.EXTRA_ANALYZE_URL, sharedUrl)
            putExtra(SearchActivity.EXTRA_SOURCE_KIND, sourceKind)
            putExtra(SearchActivity.EXTRA_SOURCE_PACKAGE, payload.sourcePackage.orEmpty())
            putExtra(SearchActivity.EXTRA_SHARE_DIAGNOSTICS, payload.diagnostics)
        }
    }

    private var clipboardLink by mutableStateOf<String?>(null)
    private var clipboardManager: ClipboardManager? = null
    private val clipboardListener = ClipboardManager.OnPrimaryClipChangedListener { refreshClipboardLink() }

    private fun refreshClipboardLink() {
        val raw = runCatching {
            clipboardManager?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
                ?.coerceToText(this)?.toString()?.trim().orEmpty()
        }.getOrDefault("")
        val candidate = raw.takeIf {
            (it.startsWith("https://", true) || it.startsWith("http://", true)) &&
                android.util.Patterns.WEB_URL.matcher(it).matches()
        }
        clipboardLink = candidate
        candidate?.let { MediaDetectionCoordinator.submit(this, it, "clipboard") }
    }

    override fun onResume() {
        super.onResume()
        clipboardManager = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboardManager?.addPrimaryClipChangedListener(clipboardListener)
        refreshClipboardLink()
    }

    override fun onPause() {
        clipboardManager?.removePrimaryClipChangedListener(clipboardListener)
        clipboardManager = null
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) refreshClipboardLink()
    }
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val payload = SharePayloadInspector.inspect(this, intent, referrer)
        importSharedMedia(payload)
        createSharedLinkIntent(payload)?.let(::startActivity)
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 4102)
        }
        val payload = SharePayloadInspector.inspect(this, intent, referrer)
        val sharedLinkIntent = createSharedLinkIntent(payload)
        importSharedMedia(payload)
        incomingAnalyzeUrl = null
        setContent { ExtractorApp(incomingAnalyzeUrl, clipboardLink) }
        sharedLinkIntent?.let(::startActivity)
    }
}

@Composable
private fun ExtractorApp(initialAnalyzeUrl: String? = null, clipboardUrl: String? = null) {
    val context = LocalContext.current
    var darkMode by remember { mutableStateOf(context.getSharedPreferences("vidzap_settings", 0).getBoolean("dark_mode", false)) }
    VidzapTheme(darkMode) {
        ExtractorScreen(darkMode = darkMode, onThemeChange = { darkMode = it; context.getSharedPreferences("vidzap_settings", 0).edit().putBoolean("dark_mode", it).apply() }, initialAnalyzeUrl = initialAnalyzeUrl, clipboardUrl = clipboardUrl)
    }
}

@Composable
private fun ExtractorScreen(darkMode: Boolean, onThemeChange: (Boolean) -> Unit, initialAnalyzeUrl: String? = null, clipboardUrl: String? = null) {
    val context = LocalContext.current
    var activeTab by remember { mutableIntStateOf(0) }
    var url by remember { mutableStateOf("") }
    var title by remember { mutableStateOf("") }
    var formats by remember { mutableStateOf(emptyList<VideoFormat>()) }
    var selected by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("Search for a video or open a website to get started.") }
    var diagnostics by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var analyzed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    BackHandler(enabled = activeTab != 0) { activeTab = 0 }

    suspend fun analyze() {
        busy = true
        analyzed = false
        title = ""
        formats = emptyList()
        diagnostics = ""
        status = "Analyzing link…"
        try {
            val result = withContext(Dispatchers.IO) {
                ensureVidzapPython(context)
                Python.getInstance().getModule("ytdlp_bridge")
                    .callAttr("analyze", url.trim(), context.applicationInfo.nativeLibraryDir + "/libqjs.so").toString()
            }
            val json = JSONObject(result)
            if (!json.optBoolean("ok", true)) {
                val error = json.optString("error", "Unknown extraction error")
                val host = json.optString("host", "unknown host")
                val version = json.optString("yt_dlp_version", "unknown")
                diagnostics = json.optString("diagnostics", "No additional extractor details.")
                status = "Couldn't analyze $host: $error\nyt-dlp version: $version"
                analyzed = true
                return
            }
            title = json.optString("title", "Video")
            val array = json.getJSONArray("formats")
            val found = buildList {
                for (i in 0 until array.length()) {
                    val f = array.getJSONObject(i)
                    val bytes = f.optLong("filesize", 0L)
                    val size = if (bytes > 0) " • " + formatSize(bytes) else ""
                    val resolution = f.optString("resolution", "Unknown")
                    val isAudioOnly = resolution.startsWith("Audio only")
                    val formatHint = when {
                        isAudioOnly -> ""
                        f.optBoolean("separate", false) -> " • Merge required"
                        else -> " • Audio + video"
                    }
                    add(VideoFormat(
                        f.getString("format_id"),
                        resolution + " • " + f.optString("ext", "video") +
                            formatHint + size,
                        f.optString("ext", "mp4"),
                        bytes
                    ))
                }
            }
            formats = found
            val preferredQuality = context.getSharedPreferences("vidzap_settings", 0)
                .getString("default_quality", "Best available") ?: "Best available"
            selected = when (preferredQuality) {
                "Best available" -> json.optString("default_format_id")
                    .takeIf { id -> id.isNotBlank() && found.any { it.id == id } }
                    ?: found.firstOrNull()?.id.orEmpty()
                "Audio only" -> found.firstOrNull { it.label.startsWith("Audio only") }?.id
                    ?: found.firstOrNull()?.id.orEmpty()
                else -> found.firstOrNull { it.label.startsWith(preferredQuality) }?.id
                    ?: found.firstOrNull()?.id.orEmpty()
            }
            status = if (found.isEmpty()) {
                "The link was recognized, but no compatible combined or mergeable MP4/M4A formats were found."
            } else {
                "Found ${found.size} downloadable format(s). Choose a quality."
            }
            analyzed = true
        } catch (e: Exception) {
            status = "Analysis error: ${e.message ?: "Unknown error"}"
            analyzed = true
        } finally {
            busy = false
        }
    }

    LaunchedEffect(initialAnalyzeUrl) {
        if (!initialAnalyzeUrl.isNullOrBlank()) { url = initialAnalyzeUrl; analyze() }
    }

    LaunchedEffect(clipboardUrl) {
        val candidate = clipboardUrl?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        if (candidate != url) {
            url = candidate
            analyze()
        }
    }

    fun startDownload() {
        val jobDir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "vidzap_jobs/${java.util.UUID.randomUUID()}")
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setConstraints(DownloadWorker.networkConstraints())
            .setInputData(Data.Builder()
                .putString(DownloadWorker.KEY_URL, url.trim())
                .putString(DownloadWorker.KEY_FORMAT, selected)
                .putString(DownloadWorker.KEY_TITLE, title.ifBlank { "Vidzap download" })
                .putString(DownloadWorker.KEY_JOB_DIR, jobDir.absolutePath)
                .build())
            .addTag(DownloadWorker.TAG)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            "vidzap-download-${jobDir.name}", ExistingWorkPolicy.REPLACE, request
        )
        Toast.makeText(context, "Downloading started...", Toast.LENGTH_SHORT).show()
        // The toast confirms queueing; dismiss the analysis card immediately.
        title = ""
        formats = emptyList()
        selected = ""
        diagnostics = ""
        analyzed = true
        status = "Search for a video or open a website to get started."
        busy = false
    }

    var menuExpanded by remember { mutableStateOf(false) }
    val shortcuts = listOf(
        Triple("YouTube", "https://www.youtube.com", Icons.Outlined.SmartDisplay),
        Triple("Instagram", "https://www.instagram.com", Icons.Outlined.PhotoCamera),
        Triple("Facebook", "https://m.facebook.com", Icons.Outlined.Public),
        Triple("X", "https://x.com", Icons.Outlined.AlternateEmail),
        Triple("Vimeo", "https://vimeo.com", Icons.Outlined.OndemandVideo),
        Triple("Dailymotion", "https://www.dailymotion.com", Icons.Outlined.VideoLibrary)
    )
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        floatingActionButton = {
            if (clipboardUrl?.isNotBlank() == true && activeTab == 0 && !analyzed && !busy && formats.isEmpty()) {
                ExtendedFloatingActionButton(
                    onClick = {
                        if (formats.isNotEmpty() && selected.isNotBlank()) startDownload()
                        else if (!busy) scope.launch { analyze() }
                    },
                    icon = {
                        Icon(Icons.Outlined.Download, contentDescription = null,
                            modifier = Modifier.size(21.dp))
                    },
                    text = { Text(if (busy) "Checking link…" else if (formats.isNotEmpty()) "Download" else "Check link") },
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp) {
                val navColors = NavigationBarItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.primary,
                    selectedTextColor = MaterialTheme.colorScheme.primary,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
                )
                NavigationBarItem(selected = activeTab == 0, onClick = { activeTab = 0 },
                    icon = { Icon(Icons.Outlined.Home, null, modifier = Modifier.size(21.dp)) }, label = { Text("Home") }, colors = navColors)
                NavigationBarItem(selected = false, onClick = { context.startActivity(android.content.Intent(context, SearchActivity::class.java)) },
                    icon = { Icon(Icons.Outlined.Search, null, modifier = Modifier.size(21.dp)) }, label = { Text("Search") }, colors = navColors)
                NavigationBarItem(selected = activeTab == 1, onClick = { activeTab = 1 },
                    icon = { Icon(Icons.Outlined.Download, null, modifier = Modifier.size(21.dp)) }, label = { Text("Downloads") }, colors = navColors)
                NavigationBarItem(selected = activeTab == 2, onClick = { activeTab = 2 },
                    icon = { Icon(Icons.Outlined.Settings, null, modifier = Modifier.size(21.dp)) }, label = { Text("Settings") }, colors = navColors)
            }
        }
    ) { padding ->
        when (activeTab) {
            0 -> Box(Modifier.fillMaxSize().padding(padding)) {
                HomeDashboard(
                    darkMode = darkMode,
                    onSearch = { context.startActivity(android.content.Intent(context, SearchActivity::class.java)) },
                    onOpenDownloads = { activeTab = 1 },
                    onOpenSettings = { activeTab = 2 },
                    onToggleTheme = { onThemeChange(!darkMode) },
                    onOpenSource = { target ->
                        runCatching {
                            context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(target)))
                        }
                    }
                )
            }
            1 -> Box(Modifier.fillMaxSize().padding(padding)) { DownloadsScreen() }
            2 -> Box(Modifier.fillMaxSize().padding(padding)) { SettingsScreen(darkMode = darkMode, onThemeChange = onThemeChange) }
        }
    }
}

private fun formatSize(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return DecimalFormat("0.0").format(mb) + " MB"
}

private fun copyToDownloads(source: File, context: android.content.Context): Uri? {
    if (android.os.Build.VERSION.SDK_INT < 29) return null
    val folder = context.getSharedPreferences("vidzap_settings", 0)
        .getString("download_location", "Downloads/Vidzap") ?: "Downloads/Vidzap"
    val relativePath = if (folder.startsWith("Movies/")) {
        Environment.DIRECTORY_MOVIES + "/Vidzap"
    } else {
        Environment.DIRECTORY_DOWNLOADS + "/Vidzap"
    }
    val mime = when (source.extension.lowercase()) {
        "mp4", "m4v" -> "video/mp4"
        "webm" -> "video/webm"
        "mp3" -> "audio/mpeg"
        "m4a", "aac" -> "audio/mp4"
        else -> "application/octet-stream"
    }
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, source.name)
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
    }
    val collection = if (folder.startsWith("Movies/")) {
        MediaStore.Files.getContentUri("external")
    } else {
        MediaStore.Downloads.EXTERNAL_CONTENT_URI
    }
    val uri = context.contentResolver.insert(collection, values) ?: return null
    context.contentResolver.openOutputStream(uri)?.use { output ->
        source.inputStream().use { input -> input.copyTo(output) }
    }
    return uri
}


/**
 * Muxes an MP4 video-only stream and an M4A/AAC audio-only stream without
 * transcoding. This supports compatible MP4 codecs on the current Android device.
 */
private fun mergeSeparateStreams(videoFile: File, audioFile: File): File {
    if (!videoFile.isFile || !audioFile.isFile) {
        throw IllegalStateException("One of the downloaded media streams is missing.")
    }

    val outputFile = File(videoFile.parentFile, videoFile.nameWithoutExtension + "_Vidzap.mp4")
    if (outputFile.exists()) outputFile.delete()

    val videoExtractor = MediaExtractor()
    val audioExtractor = MediaExtractor()
    var muxer: MediaMuxer? = null
    var muxerStarted = false

    try {
        videoExtractor.setDataSource(videoFile.absolutePath)
        audioExtractor.setDataSource(audioFile.absolutePath)

        var videoSourceTrack = -1
        var audioSourceTrack = -1
        var videoFormat: MediaFormat? = null
        var audioFormat: MediaFormat? = null

        for (i in 0 until videoExtractor.trackCount) {
            val format = videoExtractor.getTrackFormat(i)
            if (format.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) {
                videoSourceTrack = i
                videoFormat = format
                break
            }
        }
        for (i in 0 until audioExtractor.trackCount) {
            val format = audioExtractor.getTrackFormat(i)
            if (format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                audioSourceTrack = i
                audioFormat = format
                break
            }
        }
        if (videoSourceTrack < 0 || audioSourceTrack < 0 ||
            videoFormat == null || audioFormat == null
        ) {
            throw IllegalStateException("The selected streams do not contain compatible audio and video tracks.")
        }

        videoExtractor.selectTrack(videoSourceTrack)
        audioExtractor.selectTrack(audioSourceTrack)

        muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val outputVideoTrack = muxer.addTrack(videoFormat)
        val outputAudioTrack = muxer.addTrack(audioFormat)
        muxer.start()
        muxerStarted = true

        fun copySamples(extractor: MediaExtractor, outputTrack: Int, format: MediaFormat) {
            val maxInput = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
            } else {
                1024 * 1024
            }
            val buffer = ByteBuffer.allocateDirect(maxOf(maxInput, 1024 * 1024))
            val info = MediaCodec.BufferInfo()
            while (true) {
                buffer.clear()
                val sampleSize = extractor.readSampleData(buffer, 0)
                if (sampleSize < 0) break
                info.set(0, sampleSize, extractor.sampleTime, extractor.sampleFlags)
                muxer!!.writeSampleData(outputTrack, buffer, info)
                if (!extractor.advance()) break
            }
        }

        copySamples(videoExtractor, outputVideoTrack, videoFormat)
        copySamples(audioExtractor, outputAudioTrack, audioFormat)
        return outputFile
    } catch (e: Exception) {
        outputFile.delete()
        throw IllegalStateException("Could not combine the separate streams: \${e.message}", e)
    } finally {
        if (muxerStarted) {
            try { muxer?.stop() } catch (_: Exception) {}
        }
        try { muxer?.release() } catch (_: Exception) {}
        videoExtractor.release()
        audioExtractor.release()
    }
}
