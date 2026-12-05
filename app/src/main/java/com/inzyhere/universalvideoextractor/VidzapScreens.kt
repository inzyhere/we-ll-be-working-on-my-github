package com.inzyhere.universalvideoextractor

import android.content.Context
import android.graphics.Bitmap
import android.util.Size
import android.widget.Toast
import android.content.Intent
import android.content.ComponentName
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.documentfile.provider.DocumentFile
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.work.WorkManager
import androidx.work.WorkInfo
import androidx.work.Data
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.ExistingWorkPolicy
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import coil.compose.AsyncImage

private data class SavedMediaItem(
    val uri: Uri,
    val name: String,
    val thumbnail: Bitmap?,
    val mimeType: String?
)

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun DownloadsScreen() {
    val context = LocalContext.current
    val workManager = remember { WorkManager.getInstance(context) }
    val torrentDownloads by MobsterTorrentEngine.downloads.collectAsState()
    val hasSavedTorrentTasks by MobsterTorrentEngine.hasSavedTasks.collectAsState()
    var showAddTorrent by remember { mutableStateOf(false) }
    var selectedDownloadsTab by remember { mutableStateOf("All") }
    var magnetDraft by remember { mutableStateOf("") }
    var sequentialTorrent by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val torrentFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        MobsterTorrentEngine.addTorrentFile(context, uri, sequentialTorrent)
                    }
                }.onSuccess {
                    sequentialTorrent = false
                    showAddTorrent = false
                    Toast.makeText(context, "Torrent added", Toast.LENGTH_SHORT).show()
                }.onFailure {
                    Toast.makeText(context, it.message ?: "Could not add torrent file", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
    LaunchedEffect(Unit) { MobsterTorrentEngine.restoreServiceIfNeeded(context) }
    val jobs by produceState(initialValue = emptyList<WorkInfo>(), workManager) {
        while (true) {
            value = withContext(Dispatchers.IO) { workManager.getWorkInfosByTag(DownloadWorker.TAG).get() }
            delay(1500)
        }
    }
    var refresh by remember { mutableIntStateOf(0) }
    var hiddenIds by remember {
        mutableStateOf(
            context.getSharedPreferences("mobster_download_history", Context.MODE_PRIVATE)
                .getStringSet("hidden_work_ids", emptySet()).orEmpty().toSet()
        )
    }
    val visibleJobs = jobs.filterNot { hiddenIds.contains(it.id.toString()) }
    var knownDownloadStates by remember { mutableStateOf<Map<String, WorkInfo.State>>(emptyMap()) }
    var downloadStatesInitialized by remember { mutableStateOf(false) }
    LaunchedEffect(jobs) {
        if (!downloadStatesInitialized) {
            knownDownloadStates = jobs.associate { it.id.toString() to it.state }
            downloadStatesInitialized = true
        } else {
            jobs.forEach { work ->
                val key = work.id.toString()
                val previous = knownDownloadStates[key]
                if (previous != null && previous != work.state) {
                    val result = work.outputData.getString("status").orEmpty()
                    val title = DownloadTaskManager.dataFor(work, context)
                        .getString(DownloadWorker.KEY_TITLE).orEmpty()
                    when {
                        work.state == WorkInfo.State.SUCCEEDED && result == "completed" ->
                            Toast.makeText(context, "Download complete · ${title.ifBlank { "Your video is ready" }}", Toast.LENGTH_SHORT).show()
                        work.state == WorkInfo.State.FAILED ->
                            Toast.makeText(context, "Download failed · ${title.ifBlank { "Check the download details" }}", Toast.LENGTH_LONG).show()
                        work.state == WorkInfo.State.CANCELLED ->
                            Toast.makeText(context, "Download cancelled", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            knownDownloadStates = jobs.associate { it.id.toString() to it.state }
        }
    }
    val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
    val activeNetwork = connectivity.activeNetwork
    val capabilities = activeNetwork?.let(connectivity::getNetworkCapabilities)
    val hasValidatedInternet = capabilities?.let {
        it.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            it.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    } == true
    val wifiOnlyEnabled = context.getSharedPreferences("vidzap_settings", Context.MODE_PRIVATE)
        .getBoolean("downloads_wifi_only", false)
    val isWifi = MobsterNetworkPolicy.hasValidatedWifi(context)
    val queuedReason = when {
        !hasValidatedInternet -> "No validated internet connection detected. Check mobile data and app data access."
        wifiOnlyEnabled && !isWifi -> "Wi-Fi-only is enabled, so downloads are waiting for Wi-Fi. Turn it off to use 5G."
        else -> "Internet is available. Queued downloads are waiting for a free WorkManager worker."
    }
    val items by produceState(initialValue = emptyList<SavedMediaItem>(), refresh) {
        value = withContext(Dispatchers.IO) {
            val found = mutableListOf<SavedMediaItem>()
            val projection = arrayOf(
                android.provider.MediaStore.MediaColumns._ID,
                android.provider.MediaStore.MediaColumns.DISPLAY_NAME,
                android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
                android.provider.MediaStore.MediaColumns.MIME_TYPE
            )
            try {
                context.contentResolver.query(
                    android.provider.MediaStore.Files.getContentUri("external"),
                    projection, null, null,
                    android.provider.MediaStore.MediaColumns.DATE_ADDED + " DESC"
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(android.provider.MediaStore.MediaColumns._ID)
                    val nameCol = cursor.getColumnIndexOrThrow(android.provider.MediaStore.MediaColumns.DISPLAY_NAME)
                    val pathCol = cursor.getColumnIndexOrThrow(android.provider.MediaStore.MediaColumns.RELATIVE_PATH)
                    val mimeCol = cursor.getColumnIndexOrThrow(android.provider.MediaStore.MediaColumns.MIME_TYPE)
                    while (cursor.moveToNext()) {
                        val path = cursor.getString(pathCol) ?: ""
                        if (path.contains("Mobster", ignoreCase = true) || path.contains("Vidzap", ignoreCase = true)) {
                            val uri = Uri.withAppendedPath(
                                android.provider.MediaStore.Files.getContentUri("external"),
                                cursor.getLong(idCol).toString()
                            )
                            val mime = cursor.getString(mimeCol)
                            val thumbnail = if (android.os.Build.VERSION.SDK_INT >= 29 && mime?.startsWith("video/", true) == true) {
                                runCatching { context.contentResolver.loadThumbnail(uri, Size(480, 270), null) }.getOrNull()
                            } else null
                            found.add(SavedMediaItem(uri, cursor.getString(nameCol), thumbnail, mime))
                        }
                    }
                }
            } catch (_: Exception) { }
            val customTree = context.getSharedPreferences("vidzap_settings", 0)
                .getString("download_tree_uri", null)
            if (!customTree.isNullOrBlank()) {
                try {
                    DocumentFile.fromTreeUri(context, Uri.parse(customTree))?.listFiles()
                        ?.filter { it.isFile }
                        ?.forEach { file ->
                            val mime = file.type
                            val thumbnail = if (mime?.startsWith("video/", true) == true) {
                                runCatching { context.contentResolver.loadThumbnail(file.uri, Size(480, 270), null) }.getOrNull()
                            } else null
                            found.add(SavedMediaItem(file.uri, file.name ?: "Downloaded file", thumbnail, mime))
                        }
                } catch (_: Exception) { }
            }
            found
        }
    }
    val activeCount = visibleJobs.count {
        it.state == WorkInfo.State.RUNNING &&
            it.progress.getString("status") != "Waiting for a download slot"
    }
    val queuedCount = visibleJobs.count {
        it.state == WorkInfo.State.ENQUEUED ||
            (it.state == WorkInfo.State.RUNNING && it.progress.getString("status") == "Waiting for a download slot")
    }
    val completedJobs = visibleJobs.filter {
        it.state == WorkInfo.State.SUCCEEDED && it.outputData.getString("status") == "completed"
    }
    val downloadingJobs = visibleJobs.filter {
        it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED ||
            it.state == WorkInfo.State.BLOCKED ||
            (it.state == WorkInfo.State.SUCCEEDED && it.outputData.getString("status") == "paused")
    }
    val jobsForTab = when (selectedDownloadsTab) {
        "Downloading" -> downloadingJobs
        "Completed" -> completedJobs
        else -> visibleJobs
    }
    Column(
        Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = MobsterSpacing.lg, vertical = MobsterSpacing.md),
        verticalArrangement = Arrangement.spacedBy(MobsterSpacing.md)
    ) {
        Column(
            Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(MobsterSpacing.xs)
        ) {
            MobsterPageHeading(
                kicker = "OFFLINE LIBRARY",
                title = "Downloads",
                description = if (activeCount + queuedCount == 0) "Your offline library"
                    else "${activeCount} active · ${queuedCount} queued"
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { showAddTorrent = true }) { Text("Add torrent") }
            }
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(MobsterSpacing.xs)
        ) {
            listOf("All", "Downloading", "Completed").forEach { tab ->
                FilterChip(
                    selected = selectedDownloadsTab == tab,
                    onClick = { selectedDownloadsTab = tab },
                    label = { Text(tab) }
                )
            }
        }

        if (selectedDownloadsTab != "Completed") {
        if (wifiOnlyEnabled && !isWifi && (queuedCount > 0 || torrentDownloads.isNotEmpty())) {
            Surface(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(MobsterCorners.control),
                color = MaterialTheme.colorScheme.secondaryContainer
            ) {
                Text(
                    "Waiting for Wi-Fi",
                    Modifier.padding(horizontal = MobsterSpacing.md, vertical = MobsterSpacing.sm),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
        }

        if (torrentDownloads.isEmpty() && hasSavedTorrentTasks) {
            TextButton(onClick = { MobsterTorrentEngine.resumeAll(context) }) {
                Text("Resume saved torrent transfers")
            }
        }

        if (torrentDownloads.isNotEmpty()) {
            Text("DOWNLOADING", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary)
        }

        torrentDownloads.forEach { torrent ->
            var menuExpanded by remember(torrent.id) { mutableStateOf(false) }
            Surface(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(MobsterCorners.card),
                color = MaterialTheme.colorScheme.surfaceContainerLow
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(MobsterSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(MobsterSpacing.xs)
                ) {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(torrent.name, style = MaterialTheme.typography.titleSmall, maxLines = 2)
                            Text(
                                when {
                                    torrent.seeding -> "Seeding"
                                    torrent.paused -> "Paused"
                                    else -> "Downloading · ↓ ${formatTorrentRate(torrent.downloadBytesPerSecond)}"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { menuExpanded = true }) { Text("⋮") }
                        DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                            DropdownMenuItem(
                                text = { Text(if (torrent.paused) "Resume" else "Pause") },
                                onClick = {
                                    menuExpanded = false
                                    if (torrent.paused) MobsterTorrentEngine.resume(context, torrent.id)
                                    else MobsterTorrentEngine.pause(torrent.id)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Remove transfer") },
                                onClick = { menuExpanded = false; MobsterTorrentEngine.remove(torrent.id) }
                            )
                        }
                    }
                    LinearProgressIndicator(progress = { torrent.progress }, modifier = Modifier.fillMaxWidth())
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("${(torrent.progress * 100).toInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("${formatTorrentBytes(torrent.downloadedBytes)} / ${formatTorrentBytes(torrent.totalBytes)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        if (selectedDownloadsTab == "Downloading" && torrentDownloads.isEmpty() && jobsForTab.isEmpty()) {
            Text("No downloads in progress.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        }
    if (jobsForTab.isNotEmpty()) {
        Text(
            when (selectedDownloadsTab) {
                "Downloading" -> "DOWNLOADING"
                "Completed" -> "COMPLETED"
                else -> "DOWNLOAD ACTIVITY"
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary
        )
    }
        jobsForTab.sortedByDescending { it.runAttemptCount }.forEach { work ->
            val jobData = DownloadTaskManager.dataFor(work, context)
            val name = jobData.getString(DownloadWorker.KEY_TITLE) ?: "Mobster download"
            val scheduledAt = jobData.getLong(DownloadWorker.KEY_SCHEDULED_AT, 0L)
            val scheduledLabel = if (scheduledAt > System.currentTimeMillis()) {
                java.text.DateFormat.getDateTimeInstance().format(java.util.Date(scheduledAt))
            } else null
            val paused = work.state == WorkInfo.State.SUCCEEDED && work.outputData.getString("status") == "paused"
            val percent = when {
                paused || work.state == WorkInfo.State.FAILED || work.state == WorkInfo.State.SUCCEEDED ->
                    work.outputData.getInt("percent", work.progress.getInt("percent", 0))
                else -> work.progress.getInt("percent", 0)
            }.coerceIn(0, 100)
            val failed = work.state == WorkInfo.State.FAILED
            val running = work.state == WorkInfo.State.RUNNING || work.state == WorkInfo.State.ENQUEUED
            val terminal = work.state == WorkInfo.State.SUCCEEDED ||
                work.state == WorkInfo.State.FAILED || work.state == WorkInfo.State.CANCELLED
            val status = when {
                paused -> "Paused"
                failed -> "Couldn't finish"
                work.state == WorkInfo.State.SUCCEEDED -> "Completed"
                work.state == WorkInfo.State.CANCELLED -> "Cancelled"
                scheduledLabel != null -> "Scheduled · ${scheduledLabel}"
                work.state == WorkInfo.State.ENQUEUED && wifiOnlyEnabled && !isWifi -> "Waiting for Wi-Fi"
                work.state == WorkInfo.State.ENQUEUED && !hasValidatedInternet -> "Waiting for connection"
                work.state == WorkInfo.State.ENQUEUED -> "Queued"
                else -> work.progress.getString("status") ?: "Downloading"
            }
            var menuExpanded by remember(work.id) { mutableStateOf(false) }
            Surface(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(MobsterCorners.card),
                color = MaterialTheme.colorScheme.surfaceContainerLow
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(MobsterSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(MobsterSpacing.xs)
                ) {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 2)
                            Text(status, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        }
                        IconButton(onClick = { menuExpanded = true }) { Text("⋮") }
                        DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                            if (running) {
                                DropdownMenuItem(text = { Text("Cancel") }, onClick = {
                                    menuExpanded = false
                                    DownloadTaskManager.cancel(context, work)
                                })
                            }
                            if (paused) {
                                DropdownMenuItem(text = { Text("Cancel and delete partial files") }, onClick = {
                                    menuExpanded = false
                                    DownloadTaskManager.discardPaused(context, work)
                                    hiddenIds = hiddenIds + work.id.toString()
                                })
                            }
                            if (paused || failed || work.state == WorkInfo.State.CANCELLED) {
                                DropdownMenuItem(text = { Text(if (paused) "Resume" else "Retry") }, onClick = {
                                    menuExpanded = false
                                    DownloadTaskManager.resume(context, work)
                                })
                            }
                            if (work.state == WorkInfo.State.ENQUEUED) {
                                DropdownMenuItem(text = { Text("Restart") }, onClick = {
                                    menuExpanded = false
                                    DownloadTaskManager.restartQueued(context, work)
                                })
                            }
                            if (terminal) {
                                DropdownMenuItem(text = { Text("Remove from list") }, onClick = {
                                    menuExpanded = false
                                    DownloadTaskManager.hideFromHistory(context, work.id)
                                    hiddenIds = hiddenIds + work.id.toString()
                                })
                            }
                        }
                    }
                    if (work.state == WorkInfo.State.ENQUEUED || work.state == WorkInfo.State.BLOCKED ||
                        (work.state == WorkInfo.State.RUNNING && percent == 0)) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            when {
                                work.state == WorkInfo.State.SUCCEEDED && work.outputData.getString("status") == "completed" -> "Complete"
                                paused -> "${percent}% · Paused"
                                failed -> "${percent}% · Failed"
                                else -> "${percent}%"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (running) {
                            TextButton(onClick = { DownloadTaskManager.pause(context, work) }) { Text("Pause") }
                        } else if (paused) {
                            TextButton(onClick = { DownloadTaskManager.resume(context, work) }) { Text("Resume") }
                        }
                    }
                }
            }
        }

        if (selectedDownloadsTab != "Downloading") {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("COMPLETED FILES", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary)
            TextButton(onClick = { refresh++ }) { Text("Refresh") }
        }
        if (items.isEmpty()) {
            Text("Completed downloads will appear here.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            androidx.compose.foundation.layout.FlowRow(
                modifier = Modifier.fillMaxWidth(),
                maxItemsInEachRow = 2,
                horizontalArrangement = Arrangement.spacedBy(MobsterSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(MobsterSpacing.sm)
            ) {
                items.forEach { item ->
                    var menuExpanded by remember(item.uri) { mutableStateOf(false) }
                    Surface(
                        modifier = Modifier.fillMaxWidth(.48f),
                        shape = RoundedCornerShape(MobsterCorners.control),
                        color = MaterialTheme.colorScheme.surfaceContainerLow
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(MobsterSpacing.xs)) {
                            Box(Modifier.fillMaxWidth()) {
                                Surface(
                                    onClick = {
                                        val isVideo = item.mimeType?.startsWith("video/", true) == true
                                        val intent = if (isVideo) {
                                            Intent(context, LocalVideoPlayerActivity::class.java).apply {
                                                putExtra(LocalVideoPlayerActivity.EXTRA_MEDIA_URI, item.uri.toString())
                                                putExtra(LocalVideoPlayerActivity.EXTRA_MEDIA_TITLE, item.name)
                                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            }
                                        } else {
                                            Intent(Intent.ACTION_VIEW).apply {
                                                setDataAndType(item.uri, item.mimeType ?: context.contentResolver.getType(item.uri) ?: "*/*")
                                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            }
                                        }
                                        runCatching { context.startActivity(intent) }
                                            .onFailure { Toast.makeText(context, "Can't open this downloaded file.", Toast.LENGTH_SHORT).show() }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    shape = RoundedCornerShape(MobsterCorners.control)
                                ) {
                                    if (item.thumbnail != null) {
                                        AsyncImage(
                                            model = item.thumbnail,
                                            contentDescription = item.name,
                                            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
                                            contentScale = androidx.compose.ui.layout.ContentScale.Crop
                                        )
                                    } else {
                                        Box(
                                            Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                                                .background(MaterialTheme.colorScheme.surfaceVariant),
                                            contentAlignment = androidx.compose.ui.Alignment.Center
                                        ) {
                                            Text(if (item.mimeType?.startsWith("audio/", true) == true) "♫" else "▶",
                                                style = MaterialTheme.typography.headlineMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                                Box(Modifier.align(androidx.compose.ui.Alignment.TopEnd).padding(4.dp)) {
                                    TextButton(onClick = { menuExpanded = true }) { Text("⋮") }
                                    DropdownMenu(
                                        expanded = menuExpanded,
                                        onDismissRequest = { menuExpanded = false }
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("Play") },
                                            onClick = {
                                                menuExpanded = false
                                                val isVideo = item.mimeType?.startsWith("video/", true) == true
                                                val intent = if (isVideo) {
                                                    Intent(context, LocalVideoPlayerActivity::class.java).apply {
                                                        putExtra(LocalVideoPlayerActivity.EXTRA_MEDIA_URI, item.uri.toString())
                                                        putExtra(LocalVideoPlayerActivity.EXTRA_MEDIA_TITLE, item.name)
                                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                    }
                                                } else {
                                                    Intent(Intent.ACTION_VIEW).apply {
                                                        setDataAndType(item.uri, item.mimeType ?: context.contentResolver.getType(item.uri) ?: "*/*")
                                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                    }
                                                }
                                                runCatching { context.startActivity(intent) }
                                                    .onFailure { Toast.makeText(context, "Can't open this downloaded file.", Toast.LENGTH_SHORT).show() }
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Delete") },
                                            onClick = {
                                                menuExpanded = false
                                                val removed = runCatching {
                                                    context.contentResolver.delete(item.uri, null, null) > 0
                                                }.getOrDefault(false) || runCatching {
                                                    DocumentFile.fromSingleUri(context, item.uri)?.delete() == true
                                                }.getOrDefault(false)
                                                if (removed) {
                                                    refresh++
                                                    Toast.makeText(context, "Deleted", Toast.LENGTH_SHORT).show()
                                                } else {
                                                    Toast.makeText(context, "Couldn't delete this file.", Toast.LENGTH_SHORT).show()
                                                }
                                            }
                                        )
                                    }
                                }
                            }
                            Text(
                                item.name,
                                Modifier.padding(horizontal = MobsterSpacing.sm, vertical = MobsterSpacing.xs),
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 2,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
        }
    }

    if (showAddTorrent) {
        AlertDialog(
            onDismissRequest = { showAddTorrent = false },
            title = { Text("Add torrent") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(MobsterSpacing.sm)) {
                    OutlinedTextField(
                        value = magnetDraft,
                        onValueChange = { magnetDraft = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Magnet link") },
                        placeholder = { Text("magnet:?xt=urn:btih:...") },
                        minLines = 2
                    )
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(checked = sequentialTorrent, onCheckedChange = { sequentialTorrent = it })
                        Text("Download in order for preview")
                    }
                    TextButton(
                        onClick = { torrentFilePicker.launch(arrayOf("*/*")) },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Choose torrent file") }
                }
            },
            confirmButton = {
                Button(
                    enabled = magnetDraft.trim().startsWith("magnet:?"),
                    onClick = {
                        runCatching {
                            MobsterTorrentEngine.addMagnet(context, magnetDraft.trim(), sequentialTorrent)
                        }.onSuccess {
                            magnetDraft = ""
                            sequentialTorrent = false
                            showAddTorrent = false
                        }.onFailure {
                            Toast.makeText(context, it.message ?: "Invalid magnet link", Toast.LENGTH_LONG).show()
                        }
                    }
                ) { Text("Start") }
            },
            dismissButton = { TextButton(onClick = { showAddTorrent = false }) { Text("Cancel") } }
        )
    }
}


private fun isMediaAccessibilityEnabled(context: android.content.Context): Boolean {
    val expected = ComponentName(context, MediaAccessibilityService::class.java).flattenToString()
    val enabled = Settings.Secure.getString(
        context.contentResolver,
        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
    ).orEmpty()
    return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
}

private fun isMediaSessionAccessEnabled(context: android.content.Context): Boolean {
    val expected = ComponentName(context, MediaSessionCaptureService::class.java).flattenToString()
    val enabled = Settings.Secure.getString(
        context.contentResolver,
        "enabled_notification_listeners"
    ).orEmpty()
    return enabled.split(':').any {
        ComponentName.unflattenFromString(it)?.flattenToString()?.equals(expected, ignoreCase = true) == true
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    themeMode: String,
    onThemeModeChange: (String) -> Unit,
    onBack: () -> Unit,
    onOpenAccountPrivacy: () -> Unit = {},
    onOpenAbout: () -> Unit = {}
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("vidzap_settings", 0) }
    val accountScope = rememberCoroutineScope()
    var quality by remember { mutableStateOf(prefs.getString("default_quality", "Best available") ?: "Best available") }
    var location by remember { mutableStateOf(prefs.getString("download_location", "Downloads/Mobster") ?: "Downloads/Mobster") }
    var wifiOnlyDownloads by remember { mutableStateOf(prefs.getBoolean("downloads_wifi_only", false)) }
    var downloadRecommendations by remember {
        mutableStateOf(
            prefs.getBoolean(DownloadRecommendationWorker.KEY_ENABLED, true) &&
                androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()
        )
    }
    val downloadRecommendationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val canNotify = granted && androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()
        downloadRecommendations = canNotify
        prefs.edit().putBoolean(DownloadRecommendationWorker.KEY_ENABLED, canNotify).apply()
        if (canNotify) DownloadRecommendationWorker.scheduleCheck(context)
        Toast.makeText(
            context,
            if (canNotify) "Smart download suggestions enabled" else "Allow Mobster notifications to receive download suggestions",
            Toast.LENGTH_SHORT
        ).show()
    }
    fun updateDownloadRecommendations(enabled: Boolean) {
        if (!enabled) {
            downloadRecommendations = false
            prefs.edit().putBoolean(DownloadRecommendationWorker.KEY_ENABLED, false).apply()
        } else if (android.os.Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            downloadRecommendationPermissionLauncher.launch("android.permission.POST_NOTIFICATIONS")
        } else if (!androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            context.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            )
        } else {
            downloadRecommendations = true
            prefs.edit().putBoolean(DownloadRecommendationWorker.KEY_ENABLED, true).apply()
            DownloadRecommendationWorker.scheduleCheck(context)
        }
    }
    fun updateWifiOnlyDownloads(enabled: Boolean) {
        wifiOnlyDownloads = enabled
        prefs.edit().putBoolean("downloads_wifi_only", enabled).apply()
        MobsterTorrentTransferJobService.refreshNetworkRequirement(context)
        // WorkManager snapshots constraints when a request is enqueued. Rebuild
        // only unpaused queued jobs so turning Wi-Fi-only off can release them
        // onto mobile data, and turning it on tightens their network policy.
        accountScope.launch {
            val queued = withContext(Dispatchers.IO) {
                WorkManager.getInstance(context).getWorkInfosByTag(DownloadWorker.TAG).get()
            }
            queued.filter { work ->
                work.state == WorkInfo.State.ENQUEUED && runCatching {
                    val dir = DownloadTaskManager.dataFor(work, context)
                        .getString(DownloadWorker.KEY_JOB_DIR) ?: return@runCatching false
                    val command = File(dir, "control").takeIf { it.isFile }
                        ?.readText()?.trim()?.lowercase()
                    command.isNullOrBlank()
                }.getOrDefault(false)
            }.forEach { DownloadTaskManager.restartQueued(context, it) }
        }
    }
    var autoDetect by remember {
        mutableStateOf(
            prefs.getBoolean("auto_detect", false) &&
                prefs.getBoolean("accessibility_disclosure_accepted", false)
        )
    }
    var showAccessibilityDisclosure by remember { mutableStateOf(false) }
    var qualityOpen by remember { mutableStateOf(false) }
    val customTree = remember { prefs.getString("download_tree_uri", null) }
    var customFolderName by remember { mutableStateOf(customTree?.let {
        DocumentFile.fromTreeUri(context, Uri.parse(it))?.name
    } ?: "") }
    var accessibilityEnabled by remember { mutableStateOf(isMediaAccessibilityEnabled(context)) }
    var mediaSessionAccessEnabled by remember { mutableStateOf(isMediaSessionAccessEnabled(context)) }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                prefs.edit().putString("download_tree_uri", uri.toString()).apply()
                customFolderName = DocumentFile.fromTreeUri(context, uri)?.name ?: "Selected folder"
                location = "Custom folder"
            } catch (_: Exception) { }
        }
    }
    val accessibilitySettingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        accessibilityEnabled = isMediaAccessibilityEnabled(context)
        if (!accessibilityEnabled) {
            autoDetect = false
            prefs.edit().putBoolean("auto_detect", false).apply()
        }
    }
    val requestAccessibilitySetup = {
        if (prefs.getBoolean("accessibility_disclosure_accepted", false)) {
            autoDetect = true
            prefs.edit().putBoolean("auto_detect", true).apply()
            if (!accessibilityEnabled) {
                accessibilitySettingsLauncher.launch(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        } else {
            showAccessibilityDisclosure = true
        }
    }
    val mediaSessionSettingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { mediaSessionAccessEnabled = isMediaSessionAccessEnabled(context) }
    val qualities = listOf("Best available", "1080p", "720p", "480p", "360p", "Audio only")
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = MobsterSpacing.lg, vertical = MobsterSpacing.md),
        verticalArrangement = Arrangement.spacedBy(MobsterSpacing.lg)
    ) {
        TextButton(onClick = onBack) { Text("Back to Me") }
        MobsterPageHeading(
            kicker = "MAKE IT YOURS",
            title = "Settings",
            description = "Make Mobster work the way you want."
        )

        SettingsGroup("ACCOUNT & PRIVACY") {
            SettingsPreferenceRow(
                "Account & privacy",
                "Profile, credentials, security and social settings"
            ) { onOpenAccountPrivacy() }
        }

        SettingsGroup("APPEARANCE") {
            Column(verticalArrangement = Arrangement.spacedBy(MobsterSpacing.xs)) {
                Text(
                    "Choose how Mobster looks on this device.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MobsterSpacing.xs)
                ) {
                    listOf("system" to "System", "light" to "Light", "dark" to "Dark").forEach { (value, label) ->
                        FilterChip(
                            modifier = Modifier.weight(1f).heightIn(min = MobsterTouchTarget.minimum),
                            selected = themeMode == value,
                            onClick = { onThemeModeChange(value) },
                            label = {
                                Text(
                                    label,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                )
                            }
                        )
                    }
                }
            }
        }

        SettingsGroup("NOTIFICATIONS") {
            SettingsPreferenceRow(
                "Smart download suggestions",
                if (downloadRecommendations) "Occasional suggestions based on videos you watch, replay or save" else "Disabled",
                trailing = {
                    Switch(checked = downloadRecommendations, onCheckedChange = ::updateDownloadRecommendations)
                },
                onClick = { updateDownloadRecommendations(!downloadRecommendations) }
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
            SettingsPreferenceRow(
                "App notifications",
                "Manage Mobster notification permissions in Android settings"
            ) {
                context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                )
            }
        }

        SettingsGroup("PLAYBACK & DATA") {
            SettingsPreferenceRow(
                "Media session access",
                if (mediaSessionAccessEnabled) "Enabled · Mobster can read Android media session metadata" else "Disabled · Enable to detect media sessions from other apps",
                trailing = { Text("Manage", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) },
                onClick = {
                    mediaSessionSettingsLauncher.launch(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                }
            )
        }

        SettingsGroup("DOWNLOADS & STORAGE") {
            SettingsPreferenceRow(
                "Download on Wi-Fi only",
                if (wifiOnlyDownloads) "Queued and resumed downloads wait for a Wi-Fi connection before starting" else "Downloads may use mobile data",
                trailing = {
                    Switch(checked = wifiOnlyDownloads, onCheckedChange = ::updateWifiOnlyDownloads)
                },
                onClick = { updateWifiOnlyDownloads(!wifiOnlyDownloads) }
            )
            ExposedDropdownMenuBox(expanded = qualityOpen, onExpandedChange = { qualityOpen = !qualityOpen }) {
                TextField(
                    value = quality, onValueChange = {}, readOnly = true,
                    label = { Text("Default quality") },
                    modifier = Modifier.fillMaxWidth().menuAnchor(),
                    shape = RoundedCornerShape(MobsterCorners.control),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                        focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                        unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent
                    )
                )
                ExposedDropdownMenu(expanded = qualityOpen, onDismissRequest = { qualityOpen = false }) {
                    qualities.forEach { item ->
                        DropdownMenuItem(text = { Text(item) }, onClick = {
                            quality = item
                            prefs.edit().putString("default_quality", item).apply()
                            qualityOpen = false
                        })
                    }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Storage path", style = MaterialTheme.typography.titleSmall)
                Text(
                    if (customFolderName.isNotBlank()) customFolderName else location,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { folderPicker.launch(null) }) { Text("Choose folder") }
                    if (customFolderName.isNotBlank()) {
                        TextButton(onClick = {
                            prefs.edit().remove("download_tree_uri").putString("download_location", "Downloads/Mobster").apply()
                            customFolderName = ""
                            location = "Downloads/Mobster"
                        }) { Text("Reset") }
                    }
                }
            }
        }

        SettingsGroup("ACCESSIBILITY & AUTOMATIC DETECTION") {
            SettingsPreferenceRow(
                "Detect media in other apps",
                if (autoDetect) "Enabled" else "Disabled",
                trailing = {
                    Switch(checked = autoDetect, onCheckedChange = { enabled ->
                        if (enabled) {
                            requestAccessibilitySetup()
                        } else {
                            autoDetect = false
                            prefs.edit().putBoolean("auto_detect", false).apply()
                        }
                    })
                }
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
            Text(
                if (accessibilityEnabled) "Accessibility service is enabled." else "Accessibility service needs to be enabled in Android Settings.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                "Mobster can only inspect information an app exposes through Android's accessibility interface. It cannot read another app's private player data or decrypt its HTTPS traffic.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            androidx.compose.material3.Button(
                onClick = { requestAccessibilitySetup() },
                modifier = Modifier.fillMaxWidth()
            ) { Text(if (accessibilityEnabled) "Review accessibility access" else "Enable accessibility detection") }
        }

        SettingsGroup("HELP & SUPPORT") {
            SettingsPreferenceRow(
                "About Mobster",
                "App information and project links"
            ) { onOpenAbout() }
        }
    }
}

@Composable
private fun SettingsGroup(title: String, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    MobsterSettingsPanel(title = title, content = content)
}

@Composable
private fun SettingsPreferenceRow(
    title: String,
    summary: String,
    trailing: @Composable () -> Unit = { Text("›", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) },
    onClick: () -> Unit = {}
) {
    Surface(onClick = onClick, color = androidx.compose.ui.graphics.Color.Transparent) {
        Row(Modifier.fillMaxWidth().heightIn(min = MobsterTouchTarget.minimum), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MobsterSpacing.xxs)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            trailing()
        }
    }
}

@Composable
fun AboutScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val versionName = remember(context) {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Unknown"
    }
    fun open(url: String) {
        try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: Exception) { }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        TextButton(onClick = onBack) { Text("Back") }
        MobsterPageHeading(
            kicker = "THE PLATFORM",
            title = "About Mobster",
            description = "A relationship-first social platform for people, creators and communities. Discovery, media and collaboration bring people together."
        )
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(MobsterCorners.panel), color = MaterialTheme.colorScheme.surfaceVariant) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text("Developer", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Text("inzyhere", style = MaterialTheme.typography.titleLarge)
                Text("Independent developer · Creator of Mobster")
            }
        }
        TextButton(onClick = { open("https://github.com/inzyhere") }, modifier = Modifier.fillMaxWidth()) { Text("GitHub profile · @inzyhere") }
        Button(onClick = { open("https://github.com/inzyhere/UniversalVideoExtractor") }, modifier = Modifier.fillMaxWidth()) { Text("Mobster source repository") }
        Text("Version $versionName · Android", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}


private fun formatTorrentBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = listOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1024.0 && unit < units.lastIndex) {
        value /= 1024.0
        unit++
    }
    return String.format(java.util.Locale.US, "%.1f %s", value, units[unit])
}

private fun formatTorrentRate(bytesPerSecond: Int): String =
    formatTorrentBytes(bytesPerSecond.toLong()) + "/s"
