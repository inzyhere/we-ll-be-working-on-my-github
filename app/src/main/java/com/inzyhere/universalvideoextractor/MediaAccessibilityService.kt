package com.inzyhere.universalvideoextractor

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.chaquo.python.Python
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.util.UUID

private data class DetectedDownloadFormat(
    val id: String,
    val label: String,
    val ext: String,
    val bytes: Long
)

/**
 * Reads only accessibility nodes exposed by the foreground app. It does not
 * capture screenshots, inspect packets, or access another app's private storage.
 */
class MediaAccessibilityService : AccessibilityService() {
    private lateinit var windowManager: WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val sessionTracker by lazy { MediaSessionTracker(this) }
    private val networkMonitor by lazy {
        AppNetworkActivityMonitor(this) { app, rx, tx, elapsed ->
            sessionTracker.onTraffic(app, rx, tx, elapsed)
        }
    }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var scanRunnable: Runnable? = null
    private var receiverRegistered = false
    private var downloadButton: TextView? = null
    private var optionsCard: View? = null
    private var currentUrl = ""
    private var currentTitle = ""
    private var currentFormats: List<DetectedDownloadFormat> = emptyList()
    private var selectedIndex = 0
    private var analysisInProgress = false
    private var analysisMessage = "Checking whether this page exposes downloadable media…"
    private var enqueueInProgress = false
    private var lastCandidate = ""
    private var lastCandidateAt = 0L
    private var lastCandidateFingerprint = ""
    private var scannedNodes = 0
    private var activePackage = ""
    private var analysisGeneration = 0
    private var candidateClearRunnable: Runnable? = null

    private val candidateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != MediaDetectionCoordinator.ACTION_CANDIDATE) return
            val url = intent.getStringExtra(MediaDetectionCoordinator.EXTRA_URL)
                ?.takeIf { it.isNotBlank() } ?: return
            val source = intent.getStringExtra(MediaDetectionCoordinator.EXTRA_SOURCE).orEmpty()
            val fingerprint = intent.getStringExtra(MediaDetectionCoordinator.EXTRA_FINGERPRINT).orEmpty()
            val sourcePackage = intent.getStringExtra(MediaDetectionCoordinator.EXTRA_SOURCE_PACKAGE)
                ?.takeIf { it.isNotBlank() }
                ?: if (source.startsWith("browser") || source == "clipboard") packageName else activePackage
            if (sourcePackage == packageName && activePackage != packageName) {
                activePackage = packageName
                clearActiveCandidate()
                sessionTracker.onForegroundAppChanged(packageName)
            }
            val settings = getSharedPreferences("vidzap_settings", MODE_PRIVATE)
            if (!settings.getBoolean("auto_detect", false) ||
                !settings.getBoolean("accessibility_disclosure_accepted", false)
            ) return
            verifyCandidate(url, sourcePackage, source, fingerprint)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        serviceInfo = serviceInfo.apply {
            eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                AccessibilityEvent.TYPE_VIEW_CLICKED or
                AccessibilityEvent.TYPE_VIEW_FOCUSED or
                AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED or
                AccessibilityEvent.TYPE_VIEW_SCROLLED
            feedbackType = android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_GENERIC
            notificationTimeout = 350
            flags = flags or
                android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        val filter = IntentFilter(MediaDetectionCoordinator.ACTION_CANDIDATE)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(candidateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(candidateReceiver, filter)
        }
        receiverRegistered = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val eventPackage = event.packageName?.toString().orEmpty()
        if (eventPackage.isBlank() || eventPackage == packageName) return
        // IMEs and System UI emit accessibility events while the underlying media
        // app remains foreground. Treating them as app switches used to clear the
        // active media session and make the floating action disappear unexpectedly.
        if (eventPackage in TRANSIENT_SYSTEM_PACKAGES ||
            eventPackage.contains("inputmethod", true) ||
            eventPackage.contains("keyboard", true)
        ) return
        val settings = getSharedPreferences("vidzap_settings", MODE_PRIVATE)
        if (!settings.getBoolean("auto_detect", false) ||
            !settings.getBoolean("accessibility_disclosure_accepted", false)
        ) {
            networkMonitor.stop()
            sessionTracker.clear()
            clearActiveCandidate()
            return
        }
        if (activePackage != eventPackage) {
            activePackage = eventPackage
            clearActiveCandidate()
            sessionTracker.onForegroundAppChanged(eventPackage)
        }
        networkMonitor.watch(eventPackage)
        scanRunnable?.let(mainHandler::removeCallbacks)
        val task = Runnable { scanVisibleWindow(eventPackage) }
        scanRunnable = task
        mainHandler.postDelayed(task, 160)
    }

    private fun scanVisibleWindow(expectedPackage: String) {
        if (activePackage != expectedPackage) return
        val root = rootInActiveWindow ?: run {
            scheduleCandidateClear(expectedPackage)
            return
        }
        val rootPackage = root.packageName?.toString().orEmpty()
        if (rootPackage.isNotBlank() && rootPackage != expectedPackage) {
            root.recycle()
            scheduleCandidateClear(expectedPackage)
            return
        }
        val candidates = LinkedHashSet<String>()
        val visibleContent = ArrayList<String>()
        scannedNodes = 0
        try {
            collectCandidates(root, candidates, visibleContent, 0)
        } finally {
            root.recycle()
        }
        val appProfile = PlatformSourceRegistry.forPackage(expectedPackage)
        // Prefer a URL that is already known to identify media. If the foreground
        // screen exposes only a page URL, allow yt-dlp to validate it when the
        // accessibility tree also exposes a playback cue. The floating action is
        // still withheld until extraction returns real formats.
        val hasPlaybackEvidence = PlatformSourceRegistry.hasMediaIntent(visibleContent)
        val candidate = candidates.firstOrNull { it == currentUrl && isLikelyMediaPage(it) }
            ?: candidates.toList().asReversed().firstOrNull(::isLikelyMediaPage)
            ?: if (hasPlaybackEvidence) candidates.toList().asReversed().firstOrNull {
                it.startsWith("https://", true) || it.startsWith("http://", true)
            } else null
        if (candidate != null) {
            candidateClearRunnable?.let(mainHandler::removeCallbacks)
            candidateClearRunnable = null
            val urlProfile = PlatformSourceRegistry.forUrl(candidate)
            val source = "accessibility:${appProfile.key}:${urlProfile.key}"
            MediaDetectionCoordinator.submit(
                this,
                candidate,
                source,
                expectedPackage,
                fingerprint = contentFingerprint(candidate, visibleContent + appProfile.key + urlProfile.key)
            )
        } else {
            // Accessibility trees can briefly lose URL nodes while feeds/player UI updates.
            // Keep the active candidate through short gaps; expire it only after a quiet window.
            scheduleCandidateClear(expectedPackage)
        }
    }

    private fun scheduleCandidateClear(expectedPackage: String) {
        candidateClearRunnable?.let(mainHandler::removeCallbacks)
        val task = Runnable {
            candidateClearRunnable = null
            if (activePackage == expectedPackage) clearActiveCandidate()
        }
        candidateClearRunnable = task
        mainHandler.postDelayed(task, 12000L)
    }

    private fun contentFingerprint(url: String, visibleContent: List<String>): String {
        val payload = url + "|" + visibleContent.joinToString("|").take(12000)
        return java.security.MessageDigest.getInstance("SHA-256")
            .digest(payload.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }
    }

    private fun clearActiveCandidate() {
        candidateClearRunnable?.let(mainHandler::removeCallbacks)
        candidateClearRunnable = null
        analysisGeneration++
        analysisInProgress = false
        analysisMessage = "No active media candidate."
        currentUrl = ""
        currentTitle = ""
        currentFormats = emptyList()
        removeOptionsCard()
        removeDownloadButton()
    }

    private fun collectCandidates(
        node: AccessibilityNodeInfo,
        output: MutableSet<String>,
        visibleContent: MutableList<String>,
        depth: Int
    ) {
        if (depth > 24 || output.size >= 30 || scannedNodes >= 500) return
        scannedNodes++
        val values = listOfNotNull(
            node.text?.toString(),
            node.contentDescription?.toString(),
            if (Build.VERSION.SDK_INT >= 26) node.hintText?.toString() else null
        )
        for (value in values) {
            val normalizedText = value.trim().replace(Regex("\\s+"), " ")
            if (normalizedText.isNotBlank() && visibleContent.size < 160) {
                visibleContent.add(normalizedText.take(240))
            }
            URL_PATTERN.findAll(value).forEach { match ->
                var candidate = match.value.trim().trimEnd('.', ',', ';', ')', ']', '}', '>')
                if (!candidate.startsWith("http://", true) && !candidate.startsWith("https://", true)) {
                    candidate = "https://$candidate"
                }
                output.add(candidate)
            }
        }
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            try {
                collectCandidates(child, output, visibleContent, depth + 1)
            } finally {
                child.recycle()
            }
            if (output.size >= 30) break
        }
    }

    private fun isLikelyMediaPage(candidate: String): Boolean {
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return false
        val host = uri.host?.lowercase()?.removePrefix("www.") ?: return false
        val path = uri.path.orEmpty().lowercase()
        val query = uri.query.orEmpty()
        val directMedia = path.endsWithAny(
            ".mp4", ".m4v", ".webm", ".m3u8", ".mpd", ".mp3", ".m4a", ".aac", ".mov", ".mkv", ".ts", ".m4s"
        ) || query.contains("mime=video", true) || query.contains("mime=audio", true)
        if (directMedia) return true

        // A platform profile is not proof of video. Some registered routes are
        // ordinary posts, image pins, text threads or creator pages. Only treat
        // a URL as self-evidently media-specific when its path identifies a
        // video/playback resource; all other page URLs need playback evidence
        // from the accessibility tree before they are submitted for extraction.
        return when {
            host == "youtube.com" || host.endsWith(".youtube.com") ->
                path == "/watch" || path.startsWith("/shorts/") || path.startsWith("/live/") || path.startsWith("/clip/")
            host == "youtu.be" -> path.length > 1
            host == "vimeo.com" || host.endsWith(".vimeo.com") ->
                path.trim('/').matches(Regex("\\d+"))
            host == "tiktok.com" || host.endsWith(".tiktok.com") ->
                Regex("/video/\\d+").containsMatchIn(path)
            host == "instagram.com" || host.endsWith(".instagram.com") ->
                path.startsWith("/reel/") || path.startsWith("/tv/")
            host == "facebook.com" || host.endsWith(".facebook.com") ->
                path.contains("/watch") || Regex("/videos?/\\d+").containsMatchIn(path) || path.contains("/reel/")
            host == "dailymotion.com" || host.endsWith(".dailymotion.com") ->
                Regex("/video/[a-z0-9]+").containsMatchIn(path)
            host == "twitch.tv" || host.endsWith(".twitch.tv") ->
                path.startsWith("/videos/") || path.contains("/clip/")
            else -> false
        }
    }

    private fun verifyCandidate(
        url: String,
        sourcePackage: String = activePackage,
        source: String = "accessibility",
        fingerprint: String = ""
    ) {
        if (sourcePackage.isBlank() || sourcePackage != activePackage) return
        // Accessibility trees mutate constantly while a feed scrolls. If the media URL
        // itself has not changed, do not restart extraction or flicker the floating action.
        if (url == currentUrl && (analysisInProgress || currentFormats.isNotEmpty())) return
        if (!sessionTracker.onCandidate(sourcePackage, url, source, fingerprint)) return
        val now = SystemClock.uptimeMillis()
        if (url == lastCandidate && fingerprint == lastCandidateFingerprint &&
            now - lastCandidateAt < 900L
        ) return
        if (!url.startsWith("https://", true) && !url.startsWith("http://", true)) return

        val generation = ++analysisGeneration
        lastCandidate = url
        lastCandidateFingerprint = fingerprint
        lastCandidateAt = now
        currentUrl = url
        currentFormats = emptyList()
        currentTitle = ""
        removeDownloadButton()
        removeOptionsCard()
        analysisInProgress = true
        analysisMessage = "Checking whether this page exposes downloadable media…"
        // Keep the overlay hidden until extraction confirms downloadable formats.
        serviceScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    ensureVidzapPython(applicationContext)
                    Python.getInstance().getModule("ytdlp_bridge")
                        .callAttr(
                            "analyze",
                            url,
                            applicationInfo.nativeLibraryDir + "/libqjs.so",
                            sourcePackage,
                            source
                        )
                        .toString()
                }
                if (generation != analysisGeneration || activePackage != sourcePackage || currentUrl != url) return@launch
                val json = JSONObject(result)
                if (!json.optBoolean("ok", true)) {
                    val reason = json.optString("error", "The extractor did not return downloadable media.")
                    analysisMessage = "Media detected, but unavailable: $reason"
                    currentFormats = emptyList()
                    removeDownloadButton()
                    return@launch
                }
                val array = json.optJSONArray("formats")
                if (array == null) {
                    analysisMessage = "No downloadable formats were exposed by this source."
                    currentFormats = emptyList()
                    removeDownloadButton()
                    return@launch
                }
                val found = buildList {
                    for (index in 0 until array.length()) {
                        val item = array.optJSONObject(index) ?: continue
                        val id = item.optString("format_id")
                        if (id.isBlank()) continue
                        val ext = item.optString("ext", "media")
                        val bytes = item.optLong("filesize", 0L)
                        val size = if (bytes > 0L) " · ${formatBytes(bytes)}" else ""
                        val resolution = item.optString("resolution", "Unknown")
                        val type = when {
                            resolution.startsWith("Audio only", true) -> "Audio"
                            item.optBoolean("separate", false) -> "Video + audio (merge)"
                            else -> "Video + audio"
                        }
                        add(DetectedDownloadFormat(id, "$resolution · $ext · $type$size", ext, bytes))
                    }
                }
                if (currentUrl != url) return@launch
                if (found.isEmpty()) {
                    analysisMessage = "No downloadable formats were exposed by this source."
                    currentFormats = emptyList()
                    removeDownloadButton()
                    return@launch
                }
                currentTitle = json.optString("title", "Media download").ifBlank { "Media download" }
                analysisMessage = "Download formats are ready."
                currentFormats = found
                val defaultId = json.optString("default_format_id")
                selectedIndex = found.indexOfFirst { it.id == defaultId }.takeIf { it >= 0 } ?: 0
                showDownloadButton()
                if (optionsCard != null) { removeOptionsCard(); showOptionsCard() }
            } catch (error: Exception) {
                if (generation == analysisGeneration) {
                    analysisMessage = "Media extraction failed: ${error.message ?: "unsupported or protected source"}"
                    currentFormats = emptyList()
                    removeDownloadButton()
                }
            } finally {
                if (generation == analysisGeneration) {
                    analysisInProgress = false
                    if (currentFormats.isEmpty()) removeDownloadButton()
                }
            }
        }
    }

    private fun showDownloadButton() {
        if (downloadButton != null || currentUrl.isBlank()) return
        val button = TextView(this).apply {
            text = "↓"
            textSize = 28f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.rgb(250, 35, 59))
                setStroke(dp(1), Color.WHITE)
            }
            elevation = dp(10).toFloat()
            contentDescription = "Download media with Mobster"
            setOnClickListener { showOptionsCard() }
        }
        val params = WindowManager.LayoutParams(
            dp(58), dp(58),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            x = dp(18)
            y = dp(150)
        }
        runCatching {
            windowManager.addView(button, params)
            downloadButton = button
            button.scaleX = 0.55f
            button.scaleY = 0.55f
            button.alpha = 0f
            fun pulse(remaining: Int) {
                if (remaining <= 0 || downloadButton !== button) return
                button.animate().alpha(1f).scaleX(1.14f).scaleY(1.14f)
                    .setDuration(250L).withEndAction {
                        button.animate().scaleX(1f).scaleY(1f).alpha(1f)
                            .setDuration(250L).withEndAction { pulse(remaining - 1) }
                            .start()
                    }.start()
            }
            pulse(4)
        }
    }

    private fun showOptionsCard() {
        if (optionsCard != null || currentUrl.isBlank()) return
        removeDownloadButton()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
            background = GradientDrawable().apply {
                setColor(Color.rgb(27, 27, 27))
                cornerRadius = dp(22).toFloat()
                setStroke(dp(1), Color.rgb(92, 82, 65))
            }
            elevation = dp(18).toFloat()
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val heading = TextView(this).apply {
            text = "Mobster · Download"
            textSize = 18f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        val close = TextView(this).apply {
            text = "×"
            textSize = 28f
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
            setOnClickListener {
                removeOptionsCard()
                showDownloadButton()
            }
        }
        header.addView(heading, LinearLayout.LayoutParams(0, dp(42), 1f))
        header.addView(close, LinearLayout.LayoutParams(dp(40), dp(42)))

        val title = TextView(this).apply {
            text = currentTitle
            textSize = 15f
            setTextColor(Color.WHITE)
            maxLines = 2
            setPadding(0, dp(8), 0, dp(8))
        }
        root.addView(header)
        root.addView(title)

        if (currentFormats.isEmpty()) {
            val message = TextView(this).apply {
                text = if (analysisInProgress) "Analysing media…" else analysisMessage
                textSize = 14f
                setTextColor(Color.LTGRAY)
                setPadding(0, dp(12), 0, dp(12))
            }
            root.addView(message)
            val closeOnly = Button(this).apply {
                text = if (analysisInProgress) "Close" else "Got it"
                isAllCaps = false
                setOnClickListener { removeOptionsCard(); showDownloadButton() }
            }
            root.addView(closeOnly, LinearLayout.LayoutParams(-1, dp(48)))
        } else {
            val qualityLabel = TextView(this).apply {
                text = "Quality and format"
                textSize = 13f
                setTextColor(Color.rgb(215, 190, 145))
                setPadding(0, dp(8), 0, dp(6))
            }
            val spinner = Spinner(this)
            val adapter = ArrayAdapter(
                this,
                android.R.layout.simple_spinner_item,
                currentFormats.map { it.label }
            ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            spinner.adapter = adapter
            spinner.setSelection(selectedIndex.coerceIn(currentFormats.indices))
            spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    selectedIndex = position
                }
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
            val download = Button(this).apply {
                text = "Download"
                isAllCaps = false
                setOnClickListener { enqueueSelectedDownload() }
            }
            root.addView(qualityLabel)
            root.addView(spinner, LinearLayout.LayoutParams(-1, dp(52)))
            root.addView(download, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(14) })
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        }
        val params = WindowManager.LayoutParams(
            minOf(resources.displayMetrics.widthPixels - dp(28), dp(380)),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.CENTER }
        runCatching {
            windowManager.addView(scroll, params)
            optionsCard = scroll
        }
    }

    private fun enqueueSelectedDownload() {
        if (enqueueInProgress) return
        val format = currentFormats.getOrNull(selectedIndex) ?: return
        val sourceUrl = currentUrl
        val title = currentTitle.ifBlank { "Vidzap download" }
        if (sourceUrl.isBlank()) return

        enqueueInProgress = true
        val jobDir = File(
            getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS),
            "vidzap_jobs/${UUID.randomUUID()}"
        )
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setConstraints(DownloadWorker.networkConstraints(this))
            .setInputData(Data.Builder()
                .putString(DownloadWorker.KEY_URL, sourceUrl)
                .putString(DownloadWorker.KEY_FORMAT, format.id)
                .putString(DownloadWorker.KEY_TITLE, title)
                .putString(DownloadWorker.KEY_JOB_DIR, jobDir.absolutePath)
                .build())
            .addTag(DownloadWorker.TAG)
            .build()

        val operation = WorkManager.getInstance(applicationContext).enqueueUniqueWork(
            "vidzap-download-${jobDir.name}",
            ExistingWorkPolicy.REPLACE,
            request
        )
        operation.result.addListener({
            try {
                operation.result.get()
                mainHandler.post {
                    enqueueInProgress = false
                    Toast.makeText(this, "Download added to queue", Toast.LENGTH_SHORT).show()
                    currentFormats = emptyList()
                    currentUrl = ""
                    currentTitle = ""
                    removeOptionsCard()
                    removeDownloadButton()
                }
            } catch (error: Exception) {
                mainHandler.post {
                    enqueueInProgress = false
                    Toast.makeText(
                        this,
                        "Could not queue download: ${error.cause?.message ?: error.message ?: "Unknown error"}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }, java.util.concurrent.Executor { command -> mainHandler.post(command) })
    }

    private fun removeDownloadButton() {
        downloadButton?.let { view -> runCatching { windowManager.removeView(view) } }
        downloadButton = null
    }

    private fun removeOptionsCard() {
        optionsCard?.let { view -> runCatching { windowManager.removeView(view) } }
        optionsCard = null
    }

    private fun formatBytes(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return String.format(java.util.Locale.US, "%.1f MB", mb)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        networkMonitor.stop()
        sessionTracker.clear()
        removeOptionsCard()
        removeDownloadButton()
        if (receiverRegistered) {
            runCatching { unregisterReceiver(candidateReceiver) }
            receiverRegistered = false
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        networkMonitor.stop()
        sessionTracker.clear()
        scanRunnable?.let(mainHandler::removeCallbacks)
        candidateClearRunnable?.let(mainHandler::removeCallbacks)
        candidateClearRunnable = null
        serviceScope.cancel()
        removeOptionsCard()
        removeDownloadButton()
        super.onDestroy()
    }

    companion object {
        private val TRANSIENT_SYSTEM_PACKAGES = setOf(
            "com.android.systemui",
            "com.google.android.inputmethod.latin",
            "com.android.inputmethod.latin",
            "com.samsung.android.honeyboard",
            "com.swiftkey.swiftkeyconfigurator",
            "com.touchtype.swiftkey",
            "com.android.launcher",
            "com.android.launcher3"
        )
        private val URL_PATTERN = Regex(
            "(?i)(?:https?://)?(?:www\\.)?(?:[a-z0-9-]+\\.)+[a-z]{2,}(?:/[^\\s<>\\\"']*)?"
        )
    }
}

private fun String.endsWithAny(vararg suffixes: String): Boolean =
    suffixes.any { endsWith(it, ignoreCase = true) }
