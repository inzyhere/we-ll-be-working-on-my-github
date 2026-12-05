package com.inzyhere.universalvideoextractor

import android.content.Context
import android.widget.Toast
import android.os.Environment
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
import java.util.concurrent.TimeUnit

private data class SheetDownloadFormat(
    val id: String,
    val resolution: String,
    val ext: String,
    val bytes: Long,
    val bitrate: Long,
    val sizeEstimated: Boolean,
    val audioOnly: Boolean,
    val separate: Boolean
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadOptionsSheet(
    url: String,
    mediaTitle: String,
    onDismiss: () -> Unit,
    headersJson: String = "",
    thumbnailUrl: String = ""
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var formats by remember(url, headersJson) { mutableStateOf(emptyList<SheetDownloadFormat>()) }
    var selected by remember(url, headersJson) { mutableStateOf<Set<String>>(emptySet()) }
    var status by remember(url, headersJson) { mutableStateOf("Checking available qualities…") }
    var analyzing by remember(url, headersJson) { mutableStateOf(true) }
    var queueing by remember(url, headersJson) { mutableStateOf(false) }
    var scheduledAtMillis by remember(url, headersJson) { mutableStateOf<Long?>(null) }
    var audioOutputFormat by remember(url, headersJson) { mutableStateOf("original") }

    LaunchedEffect(url, headersJson) {
        analyzing = true
        try {
            val raw = withContext(Dispatchers.IO) {
                ensureVidzapPython(context)
                Python.getInstance().getModule("ytdlp_bridge").callAttr(
                    "analyze", url,
                    context.applicationInfo.nativeLibraryDir + "/libqjs.so",
                    "", "player", headersJson
                ).toString()
            }
            val json = JSONObject(raw)
            val array = json.optJSONArray("formats")
            val durationSeconds = json.optDouble("duration", 0.0).coerceAtLeast(0.0)
            val found = buildList {
                if (array != null) for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val id = item.optString("format_id")
                    if (id.isBlank()) continue
                    val resolution = item.optString("resolution", "Original quality")
                    val ext = item.optString("ext", "media")
                    val reportedBytes = item.optLong("filesize", 0L).takeIf { it > 0L }
                        ?: item.optLong("filesize_approx", 0L).takeIf { it > 0L }
                    val bitrateKbps = item.optDouble("tbr", item.optDouble("abr", 0.0))
                        .coerceAtLeast(0.0)
                    // yt-dlp often has no byte count for adaptive formats. Use
                    // duration × bitrate as a clearly marked estimate, never
                    // present it as a provider-reported exact size.
                    val estimatedBytes = if (reportedBytes == null && durationSeconds > 0.0 && bitrateKbps > 0.0) {
                        (durationSeconds * bitrateKbps * 1000.0 / 8.0).toLong()
                    } else null
                    add(SheetDownloadFormat(
                        id, resolution, ext, reportedBytes ?: estimatedBytes ?: 0L,
                        bitrateKbps.toLong(), reportedBytes == null && estimatedBytes != null,
                        resolution.startsWith("Audio only", ignoreCase = true),
                        item.optBoolean("separate", false)
                    ))
                }
            }
            formats = found
            val preferred = context.getSharedPreferences("vidzap_settings", Context.MODE_PRIVATE)
                .getString("default_quality", "Best available") ?: "Best available"
            val preferredId = json.optString("default_format_id").takeIf { id -> id.isNotBlank() && found.any { it.id == id } }
                ?: found.firstOrNull { it.resolution.startsWith(preferred, true) }?.id
                ?: found.firstOrNull()?.id.orEmpty()
            selected = if (preferredId.isBlank()) emptySet() else setOf(preferredId)
            status = if (found.isEmpty()) json.optString("error",
                "No downloadable formats were exposed by this source.")
                else "Choose a quality, then tap Download."
        } catch (error: Exception) {
            status = "Couldn't inspect this video: ${error.message ?: "unknown error"}"
        } finally {
            analyzing = false
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, shape = RoundedCornerShape(topStart = MobsterCorners.sheet, topEnd = MobsterCorners.sheet)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = MobsterSpacing.lg, end = MobsterSpacing.lg, bottom = MobsterSpacing.xxl),
            verticalArrangement = Arrangement.spacedBy(MobsterSpacing.md)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MobsterSpacing.md),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AsyncImage(
                    model = thumbnailUrl.ifBlank { null },
                    contentDescription = mediaTitle,
                    modifier = Modifier.width(116.dp).height(76.dp)
                        .clip(RoundedCornerShape(MobsterCorners.control)),
                    contentScale = ContentScale.Crop
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("SAVE OFFLINE", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                    Text(mediaTitle.ifBlank { "Your video" }, style = MaterialTheme.typography.titleMedium,
                        maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    Text("Choose quality and estimated size", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (analyzing) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MobsterSpacing.sm)) {
                    CircularProgressIndicator()
                    Text(status, style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                Text(status, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("${selected.size} quality option(s) selected", style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary)
                formats.forEach { format ->
                    val isSelected = format.id in selected
                    Surface(
                        modifier = Modifier.fillMaxWidth().clickable {
                            selected = if (isSelected) selected - format.id else selected + format.id
                        },
                        shape = RoundedCornerShape(MobsterCorners.control),
                        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = MobsterSpacing.sm, vertical = MobsterSpacing.xs),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MobsterSpacing.sm)
                        ) {
                            Checkbox(checked = isSelected, onCheckedChange = { checked ->
                                selected = if (checked) selected + format.id else selected - format.id
                            })
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(format.resolution, style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold)
                                Text(
                                    buildList {
                                        add(format.ext.uppercase())
                                        if (format.separate) add("Separate streams · merged")
                                        if (format.bitrate > 0) add("${format.bitrate.toInt()} kbps")
                                    }.joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    if (format.bytes > 0L) (if (format.sizeEstimated) "~" else "") +
                                        String.format(java.util.Locale.US, "%.1f MB", format.bytes / 1048576.0)
                                    else "Size unknown",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                if (format.sizeEstimated) Text(
                                    "ESTIMATED",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(if (format.audioOnly) "AUDIO" else "VIDEO",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                if (formats.any { it.id in selected && it.audioOnly }) {
                    Text("Audio output", style = MaterialTheme.typography.titleSmall)
                    listOf(
                        "original" to "Keep source format",
                        "mp3" to "Convert to MP3",
                        "m4a" to "Convert to M4A (AAC)",
                        "flac" to "Convert to FLAC",
                        "wav" to "Convert to WAV",
                        "ogg" to "Convert to OGG (Vorbis)"
                    ).forEach { (value, label) ->
                        Row(Modifier.fillMaxWidth().heightIn(min = MobsterTouchTarget.minimum).clickable { audioOutputFormat = value }, verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = audioOutputFormat == value, onClick = { audioOutputFormat = value })
                            Text(label, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                DownloadScheduleSelector(
                    scheduledAtMillis = scheduledAtMillis,
                    onScheduleChanged = { scheduledAtMillis = it },
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = {
                        if (selected.isEmpty() || queueing) return@Button
                        queueing = true
                        val selectedFormats = selected.toList()
                        val formatSnapshot = formats.associateBy { it.id }
                        val scheduleSnapshot = scheduledAtMillis ?: 0L
                        val conversionSnapshot = audioOutputFormat
                        val titleSnapshot = mediaTitle
                        scope.launch {
                            try {
                                val queueResult = withContext(Dispatchers.IO) {
                                    val manager = WorkManager.getInstance(context)
                                    val now = System.currentTimeMillis()
                                    val initialDelayMillis = (scheduleSnapshot - now).coerceAtLeast(0L)
                                    var queuedCount = 0
                                    val failures = mutableListOf<String>()
                                    selectedFormats.forEach { formatId ->
                                        val downloadRoot = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                                            ?: context.filesDir
                                        val jobDir = File(downloadRoot, "mobster_jobs/${UUID.randomUUID()}")
                                        var requestId: UUID? = null
                                        try {
                                            val headerFile = MediaRequestHeaders.persist(jobDir, headersJson)
                                            val formatLabel = formatSnapshot[formatId]?.let { "${it.resolution} ${it.ext}" }.orEmpty()
                                            val baseTitle = titleSnapshot.ifBlank { "Mobster download" }
                                            val jobTitle = if (selectedFormats.size > 1) "$baseTitle · $formatLabel" else baseTitle
                                            val input = Data.Builder()
                                                .putString(DownloadWorker.KEY_URL, url)
                                                .putString(DownloadWorker.KEY_FORMAT, formatId)
                                                .putString(DownloadWorker.KEY_TITLE, jobTitle)
                                                .putString(DownloadWorker.KEY_JOB_DIR, jobDir.absolutePath)
                                                .putLong(DownloadWorker.KEY_SCHEDULED_AT, scheduleSnapshot)
                                            if (formatSnapshot[formatId]?.audioOnly == true) {
                                                input.putString(DownloadWorker.KEY_AUDIO_CONVERSION, conversionSnapshot)
                                            }
                                            headerFile?.let { input.putString(DownloadWorker.KEY_HEADERS_FILE, it) }
                                            val requestData = input.build()
                                            val request = OneTimeWorkRequestBuilder<DownloadWorker>()
                                                .setConstraints(DownloadWorker.networkConstraints(context))
                                                .setInitialDelay(initialDelayMillis, TimeUnit.MILLISECONDS)
                                                .setInputData(requestData)
                                                .addTag(DownloadWorker.TAG)
                                                .build()
                                            requestId = request.id
                                            DownloadTaskManager.record(context, request.id, requestData)
                                            manager.enqueueUniqueWork(
                                                "mobster-download-${jobDir.name}", ExistingWorkPolicy.KEEP, request
                                            ).result.get()
                                            queuedCount++
                                        } catch (error: Exception) {
                                            DownloadTaskManager.cleanupUnqueued(context, requestId ?: UUID.randomUUID(), jobDir)
                                            failures += "${formatSnapshot[formatId]?.resolution ?: formatId}: ${error.message ?: "queue failed"}"
                                        }
                                    }
                                    check(queuedCount > 0) {
                                        failures.firstOrNull() ?: "No download could be added to the queue."
                                    }
                                    queuedCount to failures
                                }
                                val (queuedCount, failures) = queueResult
                                val message = buildString {
                                    append(if (scheduleSnapshot > System.currentTimeMillis()) "Scheduled " else "Queued ")
                                    append("$queuedCount of ${selectedFormats.size} download(s)")
                                    if (failures.isNotEmpty()) append(". ${failures.size} could not be queued.")
                                }
                                Toast.makeText(context, message, if (failures.isEmpty()) Toast.LENGTH_SHORT else Toast.LENGTH_LONG).show()
                                onDismiss()
                            } catch (error: Exception) {
                                queueing = false
                                Toast.makeText(
                                    context,
                                    "Couldn't queue download: ${error.message ?: "try again"}",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    },
                    enabled = selected.isNotEmpty() && !queueing,
                    modifier = Modifier.fillMaxWidth().height(54.dp),
                    shape = RoundedCornerShape(MobsterCorners.control)
                ) {
                    Text(if (queueing) "Starting…" else if (selected.size > 1) "Download ${selected.size} formats" else "Download")
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}
