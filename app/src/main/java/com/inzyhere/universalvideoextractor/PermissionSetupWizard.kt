package com.inzyhere.universalvideoextractor

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

private data class SetupPermissionStatus(
    val notifications: Boolean,
    val accessibility: Boolean,
    val mediaSession: Boolean,
    val battery: Boolean
)

@Composable
internal fun PermissionSetupWizard(onFinish: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val prefs = remember { context.getSharedPreferences("vidzap_settings", Context.MODE_PRIVATE) }
    var refreshKey by remember { mutableStateOf(0) }
    var showDisclosure by remember { mutableStateOf(false) }
    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) DownloadRecommendationWorker.scheduleCheck(context)
        refreshKey++
    }

    fun status(): SetupPermissionStatus = SetupPermissionStatus(
        notifications = Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
        accessibility = isAccessibilityEnabled(context),
        mediaSession = isMediaSessionEnabled(context),
        battery = Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
            (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
                .isIgnoringBatteryOptimizations(context.packageName)
    )

    var current by remember { mutableStateOf(status()) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                current = status()
                refreshKey++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // Re-read after an in-app runtime permission result.
    androidx.compose.runtime.LaunchedEffect(refreshKey) { current = status() }

    fun openSettings(action: String) {
        runCatching { context.startActivity(Intent(action)) }
            .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) } }
    }

    AlertDialog(
        onDismissRequest = onFinish,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Set up Mobster")
                Text(
                    "A few Android permissions unlock background and cross-app features.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 470.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SetupPermissionRow(
                    title = "Notifications",
                    detail = "Show download progress, completion alerts and smart offline-download suggestions.",
                    enabled = current.notifications,
                    actionLabel = if (current.notifications) "Allowed" else "Allow",
                    onClick = {
                        if (Build.VERSION.SDK_INT >= 33) {
                            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                )
                SetupPermissionRow(
                    title = "Accessibility service",
                    detail = "Detect supported media links while you use other apps. Mobster reads only information exposed through Android's accessibility interface; detection is optional.",
                    enabled = current.accessibility,
                    actionLabel = if (current.accessibility) "Enabled" else "Review",
                    onClick = {
                        if (prefs.getBoolean("accessibility_disclosure_accepted", false)) {
                            prefs.edit().putBoolean("auto_detect", true).apply()
                            openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                        } else showDisclosure = true
                    }
                )
                SetupPermissionRow(
                    title = "Notification access · Media sessions",
                    detail = "Read media-session metadata that another app voluntarily publishes. It does not expose private player URLs.",
                    enabled = current.mediaSession,
                    actionLabel = if (current.mediaSession) "Enabled" else "Review",
                    onClick = { openSettings(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS) }
                )
                SetupPermissionRow(
                    title = "Battery optimisation",
                    detail = "Allow Mobster more freedom to continue background work. Android may still limit background execution.",
                    enabled = current.battery,
                    actionLabel = if (current.battery) "Unrestricted" else "Manage",
                    onClick = { openSettings(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) }
                )
                Text(
                    "You stay in control. Each special access is granted in Android Settings and can be revoked there. You can skip setup and use Mobster without enabling cross-app detection.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(onClick = onFinish) { Text("Continue to Mobster") }
        },
        dismissButton = {
            OutlinedButton(onClick = onFinish) { Text("Skip for now") }
        },
        shape = RoundedCornerShape(MobsterCorners.sheet)
    )

    if (showDisclosure) {
        AlertDialog(
            onDismissRequest = { showDisclosure = false },
            title = { Text("Allow media detection in other apps?") },
            text = {
                Text(
                    "To detect supported media while you use another app, Mobster reads text, content descriptions and URLs exposed by that app through Android Accessibility. This information is processed locally and is not uploaded to Mobster servers. Many apps do not expose usable media URLs, so detection is not guaranteed. You can turn this feature off in Settings."
                )
            },
            confirmButton = {
                Button(onClick = {
                    prefs.edit()
                        .putBoolean("accessibility_disclosure_accepted", true)
                        .putBoolean("auto_detect", true)
                        .apply()
                    showDisclosure = false
                    openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                }) { Text("I understand · Continue") }
            },
            dismissButton = {
                OutlinedButton(onClick = { showDisclosure = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun SetupPermissionRow(
    title: String,
    detail: String,
    enabled: Boolean,
    actionLabel: String,
    onClick: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(MobsterCorners.card)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(13.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    if (enabled) "Granted" else "Not enabled",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            OutlinedButton(onClick = onClick) { Text(actionLabel) }
        }
    }
}

private fun isAccessibilityEnabled(context: Context): Boolean {
    val expected = ComponentName(context, MediaAccessibilityService::class.java).flattenToString()
    val enabled = Settings.Secure.getString(
        context.contentResolver,
        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
    ).orEmpty()
    return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
}

private fun isMediaSessionEnabled(context: Context): Boolean {
    val expected = ComponentName(context, MediaSessionCaptureService::class.java).flattenToString()
    val enabled = Settings.Secure.getString(
        context.contentResolver,
        "enabled_notification_listeners"
    ).orEmpty()
    return enabled.split(':').any {
        ComponentName.unflattenFromString(it)?.flattenToString()?.equals(expected, ignoreCase = true) == true
    }
}
