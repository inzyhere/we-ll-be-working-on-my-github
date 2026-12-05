package com.inzyhere.universalvideoextractor

import android.content.Intent
import android.content.ComponentName
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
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

@Composable
fun DownloadsScreen() {
    val context = LocalContext.current
    val workManager = remember { WorkManager.getInstance(context) }
    val jobs by produceState(initialValue = emptyList<WorkInfo>(), workManager) {
        while (true) {
            value = withContext(Dispatchers.IO) { workManager.getWorkInfosByTag(DownloadWorker.TAG).get() }
            delay(1500)
        }
    }
    var refresh by remember { mutableIntStateOf(0) }
    val items by produceState(initialValue = emptyList<Pair<Uri, String>>(), refresh) {
        value = withContext(Dispatchers.IO) {
            val found = mutableListOf<Pair<Uri, String>>()
            val projection = arrayOf(
                android.provider.MediaStore.MediaColumns._ID,
                android.provider.MediaStore.MediaColumns.DISPLAY_NAME,
                android.provider.MediaStore.MediaColumns.RELATIVE_PATH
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
                    while (cursor.moveToNext()) {
                        val path = cursor.getString(pathCol) ?: ""
                        if (path.contains("Vidzap", ignoreCase = true)) {
                            val uri = Uri.withAppendedPath(
                                android.provider.MediaStore.Files.getContentUri("external"),
                                cursor.getLong(idCol).toString()
                            )
                            found.add(uri to cursor.getString(nameCol))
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
                        ?.forEach { file -> found.add(file.uri to (file.name ?: "Downloaded file")) }
                } catch (_: Exception) { }
            }
            found
        }
    }
    val activeCount = jobs.count {
        it.state == WorkInfo.State.RUNNING &&
            it.progress.getString("status") != "Waiting for a download slot"
    }
    val queuedCount = jobs.count {
        it.state == WorkInfo.State.ENQUEUED ||
            (it.state == WorkInfo.State.RUNNING && it.progress.getString("status") == "Waiting for a download slot")
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Text("Downloads", style = MaterialTheme.typography.headlineMedium)
        Text("$activeCount active · $queuedCount queued · up to 3 simultaneous downloads",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Transfers wait for a network connection and keep resumable partial files when the source supports HTTP range requests.")
        if (jobs.isEmpty()) Text("No background downloads yet.")
        jobs.sortedByDescending { it.runAttemptCount }.forEach { work ->
            val jobData = if (work.progress.getString(DownloadWorker.KEY_URL) != null) work.progress else work.outputData
            val name = jobData.getString(DownloadWorker.KEY_TITLE) ?: "Vidzap download"
            val paused = work.state == WorkInfo.State.SUCCEEDED && work.outputData.getString("status") == "paused"
            val percent = if (paused) work.outputData.getInt("percent", 0) else work.progress.getInt("percent", 0)
            val failed = work.state == WorkInfo.State.FAILED
            val running = work.state == WorkInfo.State.RUNNING || work.state == WorkInfo.State.ENQUEUED
            val status = when {
                paused -> "Paused"
                work.outputData.getString("status") == "cancelled" -> "Cancelled"
                failed -> work.outputData.getString("error") ?: "Failed"
                work.state == WorkInfo.State.SUCCEEDED -> "Completed"
                work.state == WorkInfo.State.CANCELLED -> "Cancelled"
                else -> work.progress.getString("status") ?: work.state.toString().lowercase()
            }
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(name, style = MaterialTheme.typography.titleMedium)
                    Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (running || paused) LinearProgressIndicator(progress = { if (paused) percent / 100f else percent.coerceIn(0, 100) / 100f }, modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (running && work.state == WorkInfo.State.RUNNING) TextButton(onClick = {
                            val dir = jobData.getString(DownloadWorker.KEY_JOB_DIR)
                            if (dir != null) File(dir, "control").writeText("pause")
                        }) { Text("Pause") }
                        if (running) TextButton(onClick = {
                            val dir = jobData.getString(DownloadWorker.KEY_JOB_DIR)
                            if (work.state == WorkInfo.State.RUNNING && dir != null) {
                                File(dir, "control").writeText("cancel")
                            } else {
                                workManager.cancelWorkById(work.id)
                            }
                        }) { Text("Cancel") }
                        if (paused || failed || work.state == WorkInfo.State.CANCELLED || work.outputData.getString("status") == "cancelled") Button(onClick = {
                            val dir = jobData.getString(DownloadWorker.KEY_JOB_DIR) ?: return@Button
                            val request = OneTimeWorkRequestBuilder<DownloadWorker>()
                                .setConstraints(DownloadWorker.networkConstraints())
                                .setInputData(Data.Builder().putString(DownloadWorker.KEY_URL, jobData.getString(DownloadWorker.KEY_URL))
                                    .putString(DownloadWorker.KEY_FORMAT, jobData.getString(DownloadWorker.KEY_FORMAT))
                                    .putString(DownloadWorker.KEY_TITLE, name).putString(DownloadWorker.KEY_JOB_DIR, dir).build())
                                .addTag(DownloadWorker.TAG).build()
                            workManager.enqueueUniqueWork("vidzap-download-${File(dir).name}", ExistingWorkPolicy.REPLACE, request)
                        }) { Text(if (paused) "Resume" else "Retry") }
                    }
                }
            }
        }
        Text("Saved files", style = MaterialTheme.typography.titleLarge)
        TextButton(onClick = { refresh++ }) { Text("Refresh", color = MaterialTheme.colorScheme.primary) }
        if (items.isEmpty()) Text("No Mobster downloads found yet.")
        items.forEach { (uri, name) ->
            Surface(
                onClick = {
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, context.contentResolver.getType(uri) ?: "*/*")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    try { context.startActivity(intent) } catch (_: Exception) { }
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 15.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text("Open", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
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
fun SettingsScreen(darkMode: Boolean, onThemeChange: (Boolean) -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("vidzap_settings", 0) }
    var quality by remember { mutableStateOf(prefs.getString("default_quality", "Best available") ?: "Best available") }
    var location by remember { mutableStateOf(prefs.getString("download_location", "Downloads/Vidzap") ?: "Downloads/Vidzap") }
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
    val powerManager = remember { context.getSystemService(android.content.Context.POWER_SERVICE) as PowerManager }
    val batteryUnrestricted = remember {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M)
            powerManager.isIgnoringBatteryOptimizations(context.packageName)
        else true
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(19.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("Settings", style = MaterialTheme.typography.headlineMedium)
            Text("Make Mobster work the way you want.", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        SettingsGroup("GENERAL") {
            SettingsPreferenceRow("Appearance", if (darkMode) "Dark mode" else "Light mode") {
                onThemeChange(!darkMode)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
            SettingsPreferenceRow("Language", "System default") { }
        }

        SettingsGroup("DOWNLOADS") {
            ExposedDropdownMenuBox(expanded = qualityOpen, onExpandedChange = { qualityOpen = !qualityOpen }) {
                TextField(
                    value = quality, onValueChange = {}, readOnly = true,
                    label = { Text("Default quality") },
                    modifier = Modifier.fillMaxWidth().menuAnchor(),
                    shape = RoundedCornerShape(15.dp),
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
                            prefs.edit().remove("download_tree_uri").putString("download_location", "Downloads/Vidzap").apply()
                            customFolderName = ""
                            location = "Downloads/Vidzap"
                        }) { Text("Reset") }
                    }
                }
            }
        }

        SettingsGroup("AUTOMATIC DETECTION") {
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

        if (showAccessibilityDisclosure) {
            AlertDialog(
                onDismissRequest = { showAccessibilityDisclosure = false },
                title = { Text("Allow media detection in other apps?") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("To find media while you use another app, Mobster reads text, content descriptions and URLs that the active app exposes through Android's Accessibility interface.")
                        Text("This information is processed on this device to identify a supported page. Mobster does not upload scanned screen text to a Mobster server. When you ask Mobster to inspect a candidate, it contacts the source website to check whether downloadable formats are available.")
                        Text("This does not reveal hidden player requests, private app files, or encrypted HTTPS traffic. Many native apps do not expose a usable media URL, so detection is not guaranteed. You can switch detection off at any time.")
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        prefs.edit()
                            .putBoolean("accessibility_disclosure_accepted", true)
                            .putBoolean("auto_detect", true)
                            .apply()
                        autoDetect = true
                        showAccessibilityDisclosure = false
                        if (!accessibilityEnabled) {
                            accessibilitySettingsLauncher.launch(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        }
                    }) { Text("Continue") }
                },
                dismissButton = {
                    TextButton(onClick = { showAccessibilityDisclosure = false }) { Text("Cancel") }
                }
            )
        }

        SettingsGroup("MEDIA SESSION DETECTION") {
            Text(
                if (mediaSessionAccessEnabled) "Media session access is enabled." else "Media session access is not enabled.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                "Some apps publish the current media item's URI through Android's playback session. Mobster can use that URI when available. This does not reveal private player URLs from apps that do not publish them.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(
                onClick = {
                    mediaSessionSettingsLauncher.launch(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text(if (mediaSessionAccessEnabled) "Review media session access" else "Enable media session access") }
        }

        SettingsGroup("BACKGROUND ACTIVITY") {
            Text(
                if (batteryUnrestricted) "Battery optimisation is not restricting Mobster." else "Battery optimisation may delay background detection and queued work.",
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                "Android and device manufacturers can still stop background services. Force-stopping Mobster disables its services until you open it again.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TextButton(onClick = {
                try {
                    context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                } catch (_: Exception) {
                    context.startActivity(Intent(Settings.ACTION_SETTINGS))
                }
            }) { Text("Manage battery optimisation") }
        }

        SettingsGroup("NOTIFICATIONS") {
            SettingsPreferenceRow("Download notifications", "Progress and completion alerts") { }
        }
        SettingsGroup("HELP & SUPPORT") {
            SettingsPreferenceRow("Source repository", "View Mobster on GitHub") {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/inzyhere/UniversalVideoExtractor")))
            }
        }
    }
}

@Composable
private fun SettingsGroup(title: String, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Text(title, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceVariant
        ) {
            Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
        }
    }
}

@Composable
private fun SettingsPreferenceRow(
    title: String,
    summary: String,
    trailing: @Composable () -> Unit = { Text("›", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) },
    onClick: () -> Unit = {}
) {
    Surface(onClick = onClick, color = androidx.compose.ui.graphics.Color.Transparent) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            trailing()
        }
    }
}

@Composable
fun AboutScreen() {
    val context = LocalContext.current
    fun open(url: String) {
        try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: Exception) { }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Text("About", style = MaterialTheme.typography.headlineMedium)
        Text("Mobster", style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.primary)
        Text("A lightweight video downloader built with Android, Kotlin, Jetpack Compose and yt-dlp.")
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text("Developer", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Text("inzyhere", style = MaterialTheme.typography.titleLarge)
                Text("Independent developer · Creator of Mobster")
            }
        }
        TextButton(onClick = { open("https://github.com/inzyhere") }, modifier = Modifier.fillMaxWidth()) { Text("GitHub profile · @inzyhere") }
        Button(onClick = { open("https://github.com/inzyhere/UniversalVideoExtractor") }, modifier = Modifier.fillMaxWidth()) { Text("Mobster source repository") }
        Text("Version 0.5.1 · FFmpeg stream merging", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
