package com.inzyhere.universalvideoextractor

import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.os.Environment
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.chaquo.python.Python
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.UUID

class SearchActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val incoming = intent.getStringExtra(EXTRA_ANALYZE_URL).orEmpty()
        val incomingMedia = intent.getStringExtra(EXTRA_MEDIA_URL).orEmpty()
        val incomingTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        setContent {
            val dark = getSharedPreferences("vidzap_settings", 0).getBoolean("dark_mode", false)
            VidzapTheme(dark) {
                var link by remember { mutableStateOf(incoming.ifBlank { incomingMedia }) }
                var resolvedUrl by remember { mutableStateOf(incoming.ifBlank { incomingMedia }) }
                var title by remember { mutableStateOf(incomingTitle) }
                var formats by remember { mutableStateOf(emptyList<VideoFormat>()) }
                var selected by remember { mutableStateOf("") }
                var status by remember { mutableStateOf("Share a public video link from Chrome or another app, or paste a link here.") }
                val shareDiagnostics = remember { intent.getStringExtra(EXTRA_SHARE_DIAGNOSTICS).orEmpty() }
                var analyzing by remember { mutableStateOf(false) }
                var attempted by remember { mutableStateOf(false) }
                val scope = rememberCoroutineScope()

                fun pasteLink() {
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val text = runCatching {
                        clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this@SearchActivity)?.toString()
                    }.getOrNull().orEmpty().trim()
                    if (text.isNotBlank()) {
                        link = text
                        formats = emptyList()
                        selected = ""
                        resolvedUrl = ""
                    } else Toast.makeText(this@SearchActivity, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                }

                fun queueDownload() {
                    if (selected.isBlank()) return
                    val jobDir = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "mobster_jobs/${UUID.randomUUID()}")
                    val request = OneTimeWorkRequestBuilder<DownloadWorker>()
                        .setConstraints(DownloadWorker.networkConstraints())
                        .setInputData(Data.Builder()
                            .putString(DownloadWorker.KEY_URL, resolvedUrl.ifBlank { link.trim() })
                            .putString(DownloadWorker.KEY_FORMAT, selected)
                            .putString(DownloadWorker.KEY_TITLE, title.ifBlank { "Mobster download" })
                            .putString(DownloadWorker.KEY_JOB_DIR, jobDir.absolutePath)
                            .build())
                        .addTag(DownloadWorker.TAG)
                        .build()
                    WorkManager.getInstance(this@SearchActivity).enqueueUniqueWork(
                        "mobster-download-${jobDir.name}", ExistingWorkPolicy.REPLACE, request
                    )
                    Toast.makeText(this@SearchActivity, "Downloading started...", Toast.LENGTH_SHORT).show()
                    // Close the share/analyzer task after WorkManager has accepted the job.
                    // The foreground worker continues independently of this Activity.
                    finishAffinity()
                }

                fun analyzeLink() {
                    val pageCandidate = link.trim()
                    val candidates = buildList {
                        if (isHttpUrl(pageCandidate)) add(pageCandidate)
                        if (pageCandidate == incoming && isHttpUrl(incomingMedia)) add(incomingMedia)
                    }.distinct()
                    if (candidates.isEmpty()) {
                        status = "Enter a valid http or https link."
                        attempted = true
                        return
                    }
                    scope.launch {
                        analyzing = true
                        attempted = true
                        formats = emptyList()
                        selected = ""
                        resolvedUrl = ""
                        status = if (candidates.size > 1) "Checking page and detected player source…" else "Analyzing link…"
                        var lastError = "The source did not expose downloadable formats."
                        try {
                            for (candidate in candidates) {
                                val raw = withContext(Dispatchers.IO) {
                                    ensureVidzapPython(this@SearchActivity)
                                    Python.getInstance().getModule("ytdlp_bridge")
                                        .callAttr(
                                            "analyze",
                                            candidate,
                                            applicationInfo.nativeLibraryDir + "/libqjs.so",
                                            intent.getStringExtra(EXTRA_SOURCE_PACKAGE).orEmpty(),
                                            intent.getStringExtra(EXTRA_SOURCE_KIND).orEmpty().ifBlank { "manual" }
                                        )
                                        .toString()
                                }
                                val json = JSONObject(raw)
                                if (!json.optBoolean("ok", true)) {
                                    lastError = json.optString("error", lastError)
                                    continue
                                }
                                val array = json.optJSONArray("formats")
                                val found = buildList {
                                    if (array != null) for (i in 0 until array.length()) {
                                        val item = array.optJSONObject(i) ?: continue
                                        val id = item.optString("format_id")
                                        if (id.isBlank()) continue
                                        val resolution = item.optString("resolution", "Unknown")
                                        val ext = item.optString("ext", "media")
                                        val bytes = item.optLong("filesize", 0L)
                                        val size = if (bytes > 0) " · " + formatSize(bytes) else ""
                                        val type = when {
                                            resolution.startsWith("Audio only", true) -> "Audio"
                                            item.optBoolean("separate", false) -> "Video + audio (merge)"
                                            else -> "Video + audio"
                                        }
                                        add(VideoFormat(id, "${resolution} · ${ext} · ${type}${size}", ext, bytes))
                                    }
                                }
                                if (found.isEmpty()) {
                                    lastError = "The source was recognized, but no downloadable formats were returned."
                                    continue
                                }

                                resolvedUrl = candidate
                                title = json.optString("title", incomingTitle.ifBlank { "Media" })
                                formats = found
                                val preferred = getSharedPreferences("vidzap_settings", 0)
                                    .getString("default_quality", "Best available") ?: "Best available"
                                selected = when (preferred) {
                                    "Audio only" -> found.firstOrNull { it.label.startsWith("Audio only") }?.id
                                    "Best available" -> json.optString("default_format_id").takeIf { id -> id.isNotBlank() && found.any { it.id == id } }
                                    else -> found.firstOrNull { it.label.startsWith(preferred) }?.id
                                } ?: found.firstOrNull()?.id.orEmpty()
                                status = "Found ${found.size} downloadable format(s). Choose quality and download."
                                break
                            }
                            if (formats.isEmpty()) status = lastError
                        } catch (error: Exception) {
                            status = "Analysis failed: ${error.message ?: "Unknown error"}"
                        } finally {
                            analyzing = false
                        }
                    }
                }

                LaunchedEffect(incoming, incomingMedia) {
                    if (incoming.isNotBlank() || incomingMedia.isNotBlank()) analyzeLink()
                }

                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(17.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { finish() }) {
                                Icon(Icons.Outlined.ArrowBack, "Back")
                            }
                            Text("Search & download", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        }
                        TextField(
                            value = link,
                            onValueChange = {
                                link = it
                                formats = emptyList()
                                selected = ""
                                resolvedUrl = ""
                            },
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = { Text("Paste a video or shared page URL") },
                            singleLine = true,
                            shape = RoundedCornerShape(18.dp),
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent
                            ),
                            trailingIcon = {
                                IconButton(onClick = { pasteLink() }) { Icon(Icons.Outlined.ContentPaste, "Paste link") }
                            }
                        )
                        Button(onClick = { analyzeLink() }, enabled = !analyzing && link.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                            if (analyzing) CircularProgressIndicator(Modifier.height(18.dp), strokeWidth = 2.dp)
                            else Icon(Icons.Outlined.Search, null)
                            Spacer(Modifier.padding(horizontal = 4.dp))
                            Text(if (analyzing) "Analyzing…" else "Find media")
                        }
                        Text(status, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (shareDiagnostics.isNotBlank()) {
                            Text(
                                "Share received · $shareDiagnostics",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (formats.isNotEmpty()) {
                            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text("Quality", style = MaterialTheme.typography.titleSmall)
                            formats.take(20).forEach { format ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    RadioButton(selected = selected == format.id, onClick = { selected = format.id })
                                    Text(format.label, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                            Button(onClick = { queueDownload() }, enabled = selected.isNotBlank() && !analyzing, modifier = Modifier.fillMaxWidth()) {
                                Icon(Icons.Outlined.Download, null)
                                Spacer(Modifier.padding(horizontal = 4.dp))
                                Text("Download")
                            }
                        }
                        if (attempted && formats.isEmpty() && !analyzing) {
                            Text("If the source requires sign-in, uses DRM, or hides its media URL, Mobster may not be able to extract it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val EXTRA_ANALYZE_URL = "com.inzyhere.vidzap.ANALYZE_URL"
        const val EXTRA_MEDIA_URL = "com.inzyhere.vidzap.MEDIA_URL"
        const val EXTRA_TITLE = "com.inzyhere.vidzap.MEDIA_TITLE"
        const val EXTRA_SOURCE_PACKAGE = "com.inzyhere.vidzap.SOURCE_PACKAGE"
        const val EXTRA_SOURCE_KIND = "com.inzyhere.vidzap.SOURCE_KIND"
        const val EXTRA_SHARE_DIAGNOSTICS = "com.inzyhere.vidzap.SHARE_DIAGNOSTICS"
    }
}

private fun formatSize(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return java.text.DecimalFormat("0.0").format(mb) + " MB"
}


private fun isHttpUrl(value: String): Boolean {
    val uri = runCatching { java.net.URI(value) }.getOrNull() ?: return false
    return (uri.scheme.equals("https", true) || uri.scheme.equals("http", true)) &&
        !uri.host.isNullOrBlank()
}
