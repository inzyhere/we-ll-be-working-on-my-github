package com.inzyhere.universalvideoextractor

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.launch

@Composable
internal fun MobsterNotificationsSection(
    initialNotificationId: String? = null,
    launchSequence: Int = 0,
    expectedUid: String? = FirebaseAuth.getInstance().currentUser?.takeUnless { it.isAnonymous }?.uid,
    startExpanded: Boolean = false,
    onOpenNotification: (MobsterNotification) -> Unit = {}
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val items = remember { mutableStateListOf<MobsterNotification>() }
    var preferences by remember { mutableStateOf(MobsterNotificationPreferences()) }
    var nextCursor by remember { mutableStateOf<String?>(null) }
    var expanded by remember { mutableStateOf(startExpanded || !initialNotificationId.isNullOrBlank()) }
    var loading by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var preferenceSaving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    // Every inbox request belongs to one authenticated account generation.
    // Late responses from a previous account must never repopulate this screen.
    var requestGeneration by remember { mutableStateOf(0) }
    var pendingPermissionUid by remember { mutableStateOf<String?>(null) }

    fun loadFirstPage() {
        if (loading) return
        val requestUid = expectedUid
        if (requestUid.isNullOrBlank()) {
            items.clear()
            nextCursor = null
            preferences = MobsterNotificationPreferences()
            loaded = true
            error = null
            return
        }
        val generation = requestGeneration
        scope.launch {
            loading = true
            error = null
            try {
                val page = MobsterApi.notifications(limit = 20, expectedUid = requestUid)
                if (generation != requestGeneration || FirebaseAuth.getInstance().currentUser?.uid != requestUid) return@launch
                items.clear()
                items.addAll(page.items)
                nextCursor = page.nextCursor
                if (!initialNotificationId.isNullOrBlank()) {
                    val target = page.items.firstOrNull { it.id == initialNotificationId }
                    if (target != null && target.readAt == null) {
                        runCatching { MobsterApi.setNotificationRead(target.id, true, expectedUid = requestUid) }
                            .onSuccess {
                                if (generation == requestGeneration && FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                                    val index = items.indexOfFirst { it.id == target.id }
                                    if (index >= 0) items[index] = target.copy(readAt = "read")
                                }
                            }
                    }
                }
                val serverPreferences = MobsterApi.notificationPreferences(expectedUid = requestUid)
                if (generation != requestGeneration || FirebaseAuth.getInstance().currentUser?.uid != requestUid) return@launch
                val permissionGranted = Build.VERSION.SDK_INT < 33 ||
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                preferences = serverPreferences.copy(pushEnabled = serverPreferences.pushEnabled && permissionGranted)
                loaded = true
            } catch (failure: Exception) {
                if (generation == requestGeneration && FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                    error = failure.localizedMessage ?: "Notifications could not be loaded."
                }
            } finally {
                if (generation == requestGeneration) loading = false
            }
        }
    }

    LaunchedEffect(expectedUid, initialNotificationId, launchSequence, startExpanded) {
        requestGeneration += 1
        items.clear()
        nextCursor = null
        preferences = MobsterNotificationPreferences()
        loaded = false
        loading = false
        preferenceSaving = false
        pendingPermissionUid = null
        error = null
        if (expectedUid.isNullOrBlank()) {
            loaded = true
            return@LaunchedEffect
        }
        if (startExpanded || !initialNotificationId.isNullOrBlank() || expanded) loadFirstPage()
    }

    fun updatePreference(next: MobsterNotificationPreferences) {
        val requestUid = expectedUid ?: return
        if (preferenceSaving) return
        val generation = requestGeneration
        scope.launch {
            val previous = preferences
            preferenceSaving = true
            preferences = next
            try {
                val saved = MobsterApi.updateNotificationPreferences(next, expectedUid = requestUid)
                if (generation == requestGeneration && FirebaseAuth.getInstance().currentUser?.uid == requestUid) preferences = saved
            } catch (failure: Exception) {
                if (generation == requestGeneration && FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                    preferences = previous
                    error = failure.localizedMessage ?: "Notification preferences could not be saved."
                }
            } finally {
                if (generation == requestGeneration) preferenceSaving = false
            }
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val requestUid = pendingPermissionUid
        pendingPermissionUid = null
        if (requestUid == null || FirebaseAuth.getInstance().currentUser?.uid != requestUid) return@rememberLauncherForActivityResult
        if (granted) updatePreference(preferences.copy(pushEnabled = true))
        else error = "Allow notifications in Android settings to enable push alerts. Your inbox remains available here."
    }

    MobsterGlassSurface(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Notifications, contentDescription = null)
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Text("Notifications", fontWeight = FontWeight.SemiBold)
                    Text(
                        "Your activity inbox and push preferences",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    if (expanded) "Hide" else "Open",
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable {
                        expanded = !expanded
                        if (expanded && !loaded) loadFirstPage()
                    }.padding(8.dp)
                )
            }
            if (expanded) {
                if (expectedUid.isNullOrBlank()) {
                    Text("Sign in to see your Mobster activity and notification preferences.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(onClick = {
                        context.startActivity(android.content.Intent(context, MobsterAuthenticationActivity::class.java))
                    }) { Text("Sign in") }
                } else {
                if (loading && !loaded) {
                    CircularProgressIndicator()
                }
                error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                if (loaded) {
                    Text("Push preferences", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    NotificationPreferenceRow("All push notifications", preferences.pushEnabled, enabled = !preferenceSaving) { enabled ->
                        if (!enabled) {
                            updatePreference(preferences.copy(pushEnabled = false))
                        } else if (Build.VERSION.SDK_INT >= 33 &&
                            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                        ) {
                            pendingPermissionUid = expectedUid
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            updatePreference(preferences.copy(pushEnabled = true))
                        }
                    }
                    NotificationPreferenceRow("New followers", preferences.newFollower, enabled = !preferenceSaving) {
                        updatePreference(preferences.copy(newFollower = it))
                    }
                    NotificationPreferenceRow("Follow requests", preferences.followRequest, enabled = !preferenceSaving) {
                        updatePreference(preferences.copy(followRequest = it))
                    }
                    NotificationPreferenceRow("Accepted follow requests", preferences.followAccepted, enabled = !preferenceSaving) {
                        updatePreference(preferences.copy(followAccepted = it))
                    }
                    NotificationPreferenceRow("Post comments", preferences.postComment, enabled = !preferenceSaving) {
                        updatePreference(preferences.copy(postComment = it))
                    }
                    NotificationPreferenceRow("Post likes", preferences.postLike, enabled = !preferenceSaving) {
                        updatePreference(preferences.copy(postLike = it))
                    }
                    Text("Recent activity", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    if (!initialNotificationId.isNullOrBlank() && items.any { it.id == initialNotificationId }) {
                        Text("Opened from your notification.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary)
                    }
                    if (items.isEmpty()) {
                        Text("You're all caught up.", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    items.forEach { notification ->
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 4.dp)
                                .clickable {
                                    val requestUid = expectedUid
                                    val generation = requestGeneration
                                    if (requestUid != null && FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                                        onOpenNotification(notification)
                                    }
                                    if (notification.readAt == null && requestUid != null &&
                                        FirebaseAuth.getInstance().currentUser?.uid == requestUid
                                    ) {
                                        scope.launch {
                                            runCatching {
                                                MobsterApi.setNotificationRead(
                                                    notification.id,
                                                    true,
                                                    expectedUid = requestUid
                                                )
                                            }.onSuccess {
                                                if (generation == requestGeneration && FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                                                    val index = items.indexOfFirst { row -> row.id == notification.id }
                                                    if (index >= 0) items[index] = notification.copy(readAt = "read")
                                                }
                                            }.onFailure {
                                                if (generation == requestGeneration && FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                                                    error = it.localizedMessage ?: "Could not update notification."
                                                }
                                            }
                                        }
                                    }
                                }
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        notification.actorDisplayName?.takeIf(String::isNotBlank)
                                            ?: notification.actorUsername?.let { "@$it" }
                                            ?: notification.type.replace('_', ' ').replaceFirstChar { it.uppercase() },
                                        fontWeight = if (notification.readAt == null) FontWeight.SemiBold else FontWeight.Normal
                                    )
                                    Text(
                                        notification.preview?.takeIf(String::isNotBlank)
                                            ?: notification.type.replace('_', ' '),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    notification.createdAt?.let {
                                        Text(it, style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.outline)
                                    }
                                }
                                if (notification.readAt == null) {
                                    Text(
                                        "Mark read",
                                        color = MaterialTheme.colorScheme.primary,
                                        style = MaterialTheme.typography.labelMedium,
                                        modifier = Modifier.clickable {
                                            val requestUid = expectedUid ?: return@clickable
                                            val generation = requestGeneration
                                            scope.launch {
                                                runCatching { MobsterApi.setNotificationRead(notification.id, true, expectedUid = requestUid) }
                                                    .onSuccess {
                                                        if (generation != requestGeneration || FirebaseAuth.getInstance().currentUser?.uid != requestUid) return@onSuccess
                                                        val index = items.indexOfFirst { row -> row.id == notification.id }
                                                        if (index >= 0) items[index] = notification.copy(readAt = "read")
                                                    }
                                                    .onFailure {
                                                        if (generation == requestGeneration && FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                                                            error = it.localizedMessage ?: "Could not update notification."
                                                        }
                                                    }
                                            }
                                        }.padding(6.dp)
                                    )
                                }
                                IconButton(onClick = {
                                    val requestUid = expectedUid ?: return@IconButton
                                    val generation = requestGeneration
                                    scope.launch {
                                        runCatching { MobsterApi.deleteNotification(notification.id, expectedUid = requestUid) }
                                            .onSuccess {
                                                if (generation == requestGeneration && FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                                                    items.removeAll { row -> row.id == notification.id }
                                                }
                                            }
                                            .onFailure {
                                                if (generation == requestGeneration && FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                                                    error = it.localizedMessage ?: "Could not delete notification."
                                                }
                                            }
                                    }
                                }) {
                                    Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete notification")
                                }
                            }
                        }
                    }
                    if (nextCursor != null) {
                        Button(
                            onClick = {
                                val requestUid = expectedUid ?: return@Button
                                val generation = requestGeneration
                                if (!loading) scope.launch {
                                    loading = true
                                    try {
                                        val page = MobsterApi.notifications(cursor = nextCursor, limit = 20, expectedUid = requestUid)
                                        if (generation != requestGeneration || FirebaseAuth.getInstance().currentUser?.uid != requestUid) return@launch
                                        items.addAll(page.items)
                                        nextCursor = page.nextCursor
                                    } catch (failure: Exception) {
                                        if (generation == requestGeneration && FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                                            error = failure.localizedMessage ?: "More notifications could not be loaded."
                                        }
                                    } finally {
                                        if (generation == requestGeneration) loading = false
                                    }
                                }
                            },
                            enabled = !loading
                        ) { Text(if (loading) "Loading…" else "Load more") }
                    }
                }
                }
            }
        }
    }
}

@Composable
private fun NotificationPreferenceRow(
    label: String,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}
