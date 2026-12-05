package com.inzyhere.universalvideoextractor

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.content.Intent
import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.util.LruCache
import java.io.File
import java.util.UUID
import androidx.core.content.ContextCompat
import android.graphics.BitmapFactory
import android.content.Context
import android.content.ContextWrapper
import android.app.Activity
import androidx.activity.result.IntentSenderRequest
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import android.widget.Toast
import androidx.compose.foundation.Image
import coil.compose.AsyncImage
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.PhoneAuthCredential
import com.google.firebase.auth.PhoneAuthOptions
import com.google.firebase.auth.PhoneAuthProvider
import com.google.firebase.auth.PhoneMultiFactorInfo
import com.google.firebase.auth.PhoneMultiFactorGenerator
import com.google.firebase.auth.MultiFactorResolver
import com.google.firebase.auth.FirebaseAuthMultiFactorException
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

@Composable
fun MeScreen(
    onOpenHistory: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenSettings: () -> Unit = {},
    onOpenAbout: () -> Unit = {},
    notificationId: String? = null,
    notificationLaunchSequence: Int = 0,
    notification: MobsterNotification? = null,
    onNotificationHandled: () -> Unit = {},
    startInCommunity: Boolean = false,
    onExitCommunity: () -> Unit = {},
    startInAccountSettings: Boolean = false,
    onExitAccountSettings: () -> Unit = {}
) {
    val context = LocalContext.current
    val saved by MobsterCloudInteractions.savedFlow.collectAsState()
    val liked by MobsterCloudInteractions.likedFlow.collectAsState()
    val history by MobsterCloudInteractions.historyFlow.collectAsState()
    val auth = remember { FirebaseAuth.getInstance() }
    var signedInUid by remember { mutableStateOf(auth.currentUser?.takeUnless { it.isAnonymous }?.uid) }
    DisposableEffect(auth) {
        val listener = FirebaseAuth.AuthStateListener { signedInUid = it.currentUser?.takeUnless { user -> user.isAnonymous }?.uid }
        auth.addAuthStateListener(listener)
        onDispose { auth.removeAuthStateListener(listener) }
    }
    var displayName by remember(signedInUid) { mutableStateOf(auth.currentUser?.displayName?.takeIf(String::isNotBlank) ?: "Mobster user") }
    var showEditName by remember { mutableStateOf(false) }
    var nameDraft by remember(displayName) { mutableStateOf(displayName) }
    var showSettings by remember(startInAccountSettings) { mutableStateOf(startInAccountSettings) }
    var showDiscoverUsers by remember { mutableStateOf(false) }
    var showCommunity by remember(startInCommunity) { mutableStateOf(startInCommunity) }
    var profileLookupTarget by remember { mutableStateOf<String?>(null) }
    var profileLookupSequence by remember { mutableIntStateOf(0) }
    var pendingNotificationPostId by remember { mutableStateOf<String?>(null) }
    var notificationPostSequence by remember { mutableIntStateOf(0) }
    // Keep the opened inbox item highlighted after the parent clears its one-shot payload.
    var activeNotificationId by remember { mutableStateOf(notificationId) }
    var showLibrary by remember { mutableStateOf(false) }
    var showOwnProfile by remember { mutableStateOf(false) }
    var libraryTab by remember { mutableStateOf("Watch later") }
    val scope = rememberCoroutineScope()
    var profilePhoto by remember { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    var profileUsername by remember { mutableStateOf("") }
    var profileStats by remember(signedInUid, profileUsername) { mutableStateOf<MobsterPostPage?>(null) }
    var profilePhotoBusy by remember { mutableStateOf(false) }
    val profilePhotoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            val expectedUid = signedInUid ?: return@launch
            profilePhotoBusy = true
            try {
                val path = MobsterProfilePictureStorage.upload(context, uri, expectedUid)
                if (FirebaseAuth.getInstance().currentUser?.uid != expectedUid) return@launch
                val bytes = withContext(Dispatchers.IO) { MobsterProfilePictureStorage.loadBytes(path) }
                if (FirebaseAuth.getInstance().currentUser?.uid != expectedUid) return@launch
                profilePhoto = withContext(Dispatchers.Default) { decodeMobsterProfilePicture(bytes) }
                Toast.makeText(context, "Profile picture updated.", Toast.LENGTH_SHORT).show()
            } catch (error: Exception) {
                if (FirebaseAuth.getInstance().currentUser?.uid == expectedUid) {
                    Toast.makeText(context, error.localizedMessage ?: "Could not update profile picture.", Toast.LENGTH_LONG).show()
                }
            } finally {
                if (FirebaseAuth.getInstance().currentUser?.uid == expectedUid) profilePhotoBusy = false
            }
        }
    }

    LaunchedEffect(signedInUid) {
        profilePhoto = null
        profilePhotoBusy = false
        profileUsername = ""
        val expectedUid = signedInUid ?: return@LaunchedEffect
        runCatching {
            val profile = MobsterApi.myProfile(expectedUid = expectedUid)
            if (FirebaseAuth.getInstance().currentUser?.uid != expectedUid) return@runCatching
            profileUsername = profile.optString("username").trim()
            displayName = profile.optString("displayName").trim().ifBlank { auth.currentUser?.displayName ?: "Mobster user" }
            val path = profile.optString("photoPath")
            if (path.isNotBlank()) {
                val bytes = withContext(Dispatchers.IO) { MobsterProfilePictureStorage.loadBytes(path) }
                if (FirebaseAuth.getInstance().currentUser?.uid == expectedUid) {
                    profilePhoto = withContext(Dispatchers.Default) { decodeMobsterProfilePicture(bytes) }
                }
            }
        }.onFailure {
            if (FirebaseAuth.getInstance().currentUser?.uid == expectedUid) {
                android.util.Log.w("MobsterProfile", "Could not load profile header metadata", it)
            }
        }
    }

    LaunchedEffect(signedInUid, profileUsername, showSettings, showCommunity, showOwnProfile) {
        val expectedUid = signedInUid ?: return@LaunchedEffect
        val username = profileUsername.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        try {
            val page = MobsterApi.posts(username, limit = 1, expectedUid = expectedUid)
            if (FirebaseAuth.getInstance().currentUser?.uid == expectedUid &&
                profileUsername == username) {
                profileStats = page
            }
        } catch (error: Exception) {
            if (FirebaseAuth.getInstance().currentUser?.uid == expectedUid) {
                android.util.Log.w("MobsterProfile", "Could not load profile counts", error)
            }
        }
    }

    LaunchedEffect(notificationId, notificationLaunchSequence, notification) {
        if (!notificationId.isNullOrBlank()) {
            val payloadUidMatches = notification == null ||
                (signedInUid != null && FirebaseAuth.getInstance().currentUser?.uid == signedInUid)
            activeNotificationId = notificationId.takeIf { payloadUidMatches }
            showDiscoverUsers = false
            showLibrary = false
            showSettings = true
        }
        notification?.let { opened ->
            val expectedUid = signedInUid
            if (expectedUid != null && FirebaseAuth.getInstance().currentUser?.uid == expectedUid) {
                when (opened.type) {
                    "new_follower", "follow_request", "follow_accepted" -> {
                        pendingNotificationPostId = null
                        profileLookupTarget = opened.actorUsername?.takeIf(String::isNotBlank)
                        profileLookupSequence++
                    }
                    "post_comment", "post_like" -> {
                        profileLookupTarget = null
                        pendingNotificationPostId = opened.entityId?.takeIf(String::isNotBlank)
                        notificationPostSequence++
                    }
                    else -> {
                        profileLookupTarget = null
                        pendingNotificationPostId = null
                    }
                }
                if (opened.readAt == null) {
                    scope.launch {
                        runCatching {
                            MobsterApi.setNotificationRead(opened.id, true, expectedUid = expectedUid)
                        }.onFailure { failure ->
                            if (FirebaseAuth.getInstance().currentUser?.uid == expectedUid) {
                                android.util.Log.w("MobsterNotifications", "Could not mark opened notification as read", failure)
                            }
                        }
                    }
                }
            } else {
                profileLookupTarget = null
                pendingNotificationPostId = null
            }
            onNotificationHandled()
        }
    }

    // Android system Back should unwind nested Me destinations before leaving
    // the parent tab/activity. The handler is disabled on the root profile view.
    BackHandler(enabled = showCommunity || showDiscoverUsers || showLibrary || showSettings || showOwnProfile) {
        when {
            showOwnProfile -> showOwnProfile = false
            showDiscoverUsers -> showDiscoverUsers = false
            showLibrary -> showLibrary = false
            showCommunity -> if (startInCommunity) onExitCommunity() else showCommunity = false
            showSettings -> if (startInAccountSettings) onExitAccountSettings() else showSettings = false
        }
    }

    when {
        showOwnProfile -> {
            MobsterOwnProfileScreen(
                onBack = { showOwnProfile = false },
                onEditProfile = { showOwnProfile = false; showSettings = true },
                onChangeAvatar = { if (!profilePhotoBusy) profilePhotoPicker.launch("image/*") },
                avatarBitmap = profilePhoto
            )
        }
        showDiscoverUsers -> {
            MobsterDiscoverUsersScreen(
                onBack = { showDiscoverUsers = false },
                onOpenProfile = { username ->
                    profileLookupTarget = username
                    profileLookupSequence += 1
                    showDiscoverUsers = false
                }
            )
        }
        showCommunity -> {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = MobsterSpacing.md, vertical = MobsterSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = {
                        if (startInCommunity) onExitCommunity() else showCommunity = false
                    }) {
                        Icon(Icons.Outlined.ArrowBack, contentDescription = "Back")
                    }
                    Text("Community & posts", style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold)
                }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = MobsterSpacing.md, vertical = MobsterSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(MobsterSpacing.sm)
                ) {
                    item { MobsterSocialSection() }
                }
            }
        }
        showSettings -> {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = MobsterSpacing.md, vertical = MobsterSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = {
                        if (startInAccountSettings) onExitAccountSettings() else showSettings = false
                    }) {
                        Icon(Icons.Outlined.ArrowBack, contentDescription = "Back")
                    }
                    Text(
                        if (startInAccountSettings) "Account & privacy" else "Account & settings",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = MobsterSpacing.md, vertical = MobsterSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(MobsterSpacing.sm)
                ) {
                    item { MobsterNotificationsSection(
                        initialNotificationId = activeNotificationId,
                        launchSequence = notificationLaunchSequence,
                        expectedUid = signedInUid,
                        onOpenNotification = { notification ->
                            showLibrary = false
                            showDiscoverUsers = false
                            if (notification.type in setOf("new_follower", "follow_request", "follow_accepted")) {
                                showSettings = true
                                notification.actorUsername?.takeIf(String::isNotBlank)?.let { actor ->
                                    profileLookupTarget = actor
                                    profileLookupSequence += 1
                                }
                            } else if (notification.type in setOf("post_comment", "post_like") &&
                                !notification.entityId.isNullOrBlank()
                            ) {
                                // Hand the post ID to the social section, where its post state lives.
                                showSettings = true
                                pendingNotificationPostId = notification.entityId
                                notificationPostSequence += 1
                                profileLookupTarget = null
                            } else {
                                showSettings = true
                            }
                        }
                    ) }
                    item { MobsterAccountSection(displayName) }
                    item { MobsterContactEmailSection(expectedUid = signedInUid) }
                    item { MobsterUsernameCredentialSection(expectedUid = signedInUid, username = profileUsername) }
                    item { MobsterTwoFactorSection() }
                    item { MobsterSocialSection(
                        initialLookup = profileLookupTarget,
                        lookupSequence = profileLookupSequence,
                        notificationPostId = pendingNotificationPostId,
                        notificationPostSequence = notificationPostSequence
                    ) }
                    item { YouTubeAccountSection() }
                    item { FeedPersonalizationCard() }
                }
            }
        }
        showLibrary -> {
            val sourceEntries = if (libraryTab == "Watch later") saved else liked
            val historyThumbnails = remember(history) {
                history.associate { it.url to it.thumbnail }
            }
            val entries = sourceEntries.map { entry ->
                if (entry.thumbnail.isNotBlank()) entry
                else entry.copy(thumbnail = historyThumbnails[entry.url].orEmpty())
            }
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = MobsterSpacing.md, vertical = MobsterSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { showLibrary = false }) {
                        Icon(Icons.Outlined.ArrowBack, contentDescription = "Back")
                    }
                    Text("Your library", style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold)
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = MobsterSpacing.md),
                    horizontalArrangement = Arrangement.spacedBy(MobsterSpacing.xs)
                ) {
                    listOf("Watch later", "Liked videos").forEach { tab ->
                        FilterChip(
                            selected = libraryTab == tab,
                            onClick = { libraryTab = tab },
                            label = { Text(tab) }
                        )
                    }
                }
                if (signedInUid == null) {
                    Column(
                        Modifier.fillMaxSize().padding(MobsterSpacing.xl),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(Icons.Outlined.AccountCircle, contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(36.dp))
                        Spacer(Modifier.height(MobsterSpacing.sm))
                        Text("Sign in to sync your library", fontWeight = FontWeight.Medium)
                        Text("Saved and liked videos stay private to your Mobster account.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(onClick = {
                            context.startActivity(Intent(context, MobsterAuthenticationActivity::class.java))
                        }) { Text("Sign in or create account") }
                    }
                } else if (entries.isEmpty()) {
                    Column(
                        Modifier.fillMaxSize().padding(MobsterSpacing.xl),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            if (libraryTab == "Watch later") Icons.Outlined.BookmarkBorder else Icons.Outlined.ThumbUp,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(34.dp)
                        )
                        Spacer(Modifier.height(MobsterSpacing.sm))
                        Text(if (libraryTab == "Watch later") "Nothing saved yet" else "No liked videos yet",
                            fontWeight = FontWeight.Medium)
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(MobsterSpacing.md),
                        horizontalArrangement = Arrangement.spacedBy(MobsterSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(MobsterSpacing.sm)
                    ) {
                        items(entries, key = { it.url }) { entry ->
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(MobsterCorners.card),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                onClick = {
                                    context.startActivity(Intent(context, VideoPlayerActivity::class.java).apply {
                                        putExtra(VideoPlayerActivity.EXTRA_PLAYER_URL, entry.url)
                                        putExtra(VideoPlayerActivity.EXTRA_PLAYER_TITLE, entry.title)
                                        putExtra(VideoPlayerActivity.EXTRA_PLAYER_THUMBNAIL, entry.thumbnail)
                                        putExtra(VideoPlayerActivity.EXTRA_PLAYER_UPLOADER, entry.uploader)
                                        putExtra(VideoPlayerActivity.EXTRA_PLAYER_PLATFORM, entry.platform)
                                    })
                                }
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(MobsterSpacing.xs)) {
                                    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
                                        if (entry.thumbnail.isNotBlank()) {
                                            AsyncImage(
                                                model = entry.thumbnail,
                                                contentDescription = entry.title,
                                                modifier = Modifier.fillMaxSize(),
                                                contentScale = ContentScale.Crop
                                            )
                                        } else {
                                            Surface(
                                                modifier = Modifier.fillMaxSize(),
                                                color = MaterialTheme.colorScheme.surfaceVariant
                                            ) {
                                                Box(contentAlignment = Alignment.Center) {
                                                    Icon(Icons.Outlined.PlayArrow, contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.size(34.dp))
                                                }
                                            }
                                        }
                                        if (libraryTab == "Watch later") {
                                            Surface(
                                                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp),
                                                shape = CircleShape,
                                                color = MaterialTheme.colorScheme.surface.copy(alpha = .88f)
                                            ) {
                                                IconButton(
                                                    onClick = {
                                                        FeedEngagement.removeSaved(context, entry.url)
                                                    },
                                                    modifier = Modifier.size(36.dp)
                                                ) {
                                                    Icon(Icons.Outlined.BookmarkRemove,
                                                        contentDescription = "Remove from Watch later",
                                                        modifier = Modifier.size(18.dp))
                                                }
                                            }
                                        }
                                    }
                                    Column(
                                        Modifier.fillMaxWidth().padding(horizontal = MobsterSpacing.sm, vertical = MobsterSpacing.xs),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text(entry.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                            fontWeight = FontWeight.Medium,
                                            style = MaterialTheme.typography.bodyMedium)
                                        if (entry.uploader.isNotBlank()) {
                                            Text(entry.uploader,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        else -> {
            Column(
                Modifier.fillMaxSize().padding(horizontal = MobsterSpacing.md, vertical = MobsterSpacing.md),
                verticalArrangement = Arrangement.spacedBy(MobsterSpacing.md)
            ) {
                if (signedInUid == null) {
                    MobsterGlassSurface(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            Modifier.fillMaxWidth().padding(MobsterSpacing.md),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MobsterSpacing.md)
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.size(54.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Icons.Outlined.Person, contentDescription = null, modifier = Modifier.size(28.dp))
                                }
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("Your Mobster account", style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold)
                                Text("Sign in to save videos, sync history and create your profile.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Button(onClick = {
                                context.startActivity(Intent(context, MobsterAuthenticationActivity::class.java))
                            }) { Text("Sign in") }
                        }
                    }
                } else {
                    MobsterGlassSurface(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            Modifier.fillMaxWidth().padding(MobsterSpacing.md),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(54.dp),
                                onClick = { showOwnProfile = true }
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    if (profilePhoto != null) {
                                        Image(
                                            bitmap = profilePhoto!!,
                                            contentDescription = "Open profile",
                                            modifier = Modifier.fillMaxSize(),
                                            contentScale = ContentScale.Crop
                                        )
                                    } else {
                                        Text(
                                            displayName.trim().firstOrNull()?.uppercase() ?: "M",
                                            color = MaterialTheme.colorScheme.onPrimary,
                                            style = MaterialTheme.typography.headlineSmall,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                            Column(Modifier.weight(1f).padding(start = MobsterSpacing.sm),
                                verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(displayName, style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.SemiBold, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                                Text(
                                    if (profileUsername.isNotBlank()) "@$profileUsername" else "Mobster profile",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MobsterSpacing.xs)
                ) {
                    FilterChip(
                        selected = false,
                        onClick = { showOwnProfile = true },
                        label = { Text("Activity") }
                    )
                    FilterChip(
                        selected = false,
                        onClick = { libraryTab = "Watch later"; showLibrary = true },
                        label = { Text("Library") }
                    )
                }

                if (signedInUid != null) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(MobsterSpacing.xs)
                    ) {
                        MeStatTile(
                            "Posts",
                            profileStats?.postCount?.toString() ?: "—",
                            Icons.Outlined.PlayArrow,
                            Modifier.weight(1f)
                        )
                        MeStatTile(
                            "Followers",
                            profileStats?.followerCount?.toString() ?: "—",
                            Icons.Outlined.Groups,
                            Modifier.weight(1f)
                        )
                        MeStatTile(
                            "Following",
                            profileStats?.followingCount?.toString() ?: "—",
                            Icons.Outlined.Person,
                            Modifier.weight(1f)
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(MobsterSpacing.xs)) {
                    if (signedInUid != null) {
                        MeQuickAction(Icons.Outlined.BookmarkBorder, "Watch later", "Your saved videos", onClick = { libraryTab = "Watch later"; showLibrary = true })
                        MeQuickAction(Icons.Outlined.ThumbUp, "Liked videos", "Videos you have liked", onClick = { libraryTab = "Liked videos"; showLibrary = true })
                        MeQuickAction(Icons.Outlined.History, "Watch history",
                            "Pick up where you left off", onOpenHistory)
                        MeQuickAction(Icons.Outlined.Download, "Downloads",
                            "Offline videos and transfers", onOpenDownloads)
                        MeQuickAction(Icons.Outlined.PersonSearch, "Find people",
                            "Discover public and opt-in private profiles") { showDiscoverUsers = true }
                        MeQuickAction(Icons.Outlined.Person, "Account & privacy",
                            "Profile, connections and privacy controls") { showSettings = true }
                        MeQuickAction(Icons.Outlined.Settings, "Settings",
                            "Appearance, downloads and automatic detection", onOpenSettings)
                    } else {
                        MeQuickAction(Icons.Outlined.Person, "Sign in or create account",
                            "Access your saved videos and profile") {
                            context.startActivity(Intent(context, MobsterAuthenticationActivity::class.java))
                        }
                        MeQuickAction(Icons.Outlined.Download, "Downloads",
                            "Offline videos and transfers", onOpenDownloads)
                        MeQuickAction(Icons.Outlined.Settings, "Settings",
                            "Appearance, downloads and automatic detection", onOpenSettings)
                    }
                    MeQuickAction(Icons.Outlined.Groups, "Community & posts",
                        "Publish text, audio or voice and follow updates") { showCommunity = true }
                    MeQuickAction(Icons.Outlined.Info, "About Mobster",
                        "App information and project links", onOpenAbout)
                }
                Spacer(Modifier.weight(1f))
                Text("Your Mobster space", Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
    }

    if (showEditName) {
        AlertDialog(
            onDismissRequest = { showEditName = false },
            title = { Text("Edit profile") },
            text = {
                OutlinedTextField(
                    value = nameDraft,
                    onValueChange = { nameDraft = it.take(40) },
                    singleLine = true,
                    label = { Text("Display name") }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val clean = nameDraft.trim().ifBlank { "Mobster user" }
                    val expectedUid = FirebaseAuth.getInstance().currentUser?.uid
                    if (expectedUid != null) {
                        scope.launch {
                            try {
                                val current = MobsterApi.myProfile(expectedUid = expectedUid)
                                MobsterApi.updateProfile(
                                    clean,
                                    current.optString("bio"),
                                    current.optString("visibility", "private"),
                                    current.optBoolean("discoverable", false),
                                    expectedUid = expectedUid
                                )
                                if (FirebaseAuth.getInstance().currentUser?.uid != expectedUid) return@launch
                                displayName = clean
                                showEditName = false
                                Toast.makeText(context, "Display name updated.", Toast.LENGTH_SHORT).show()
                            } catch (error: Exception) {
                                if (FirebaseAuth.getInstance().currentUser?.uid == expectedUid) {
                                    Toast.makeText(
                                        context,
                                        error.localizedMessage ?: "Claim a username in Account & settings before syncing your display name.",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        }
                    } else {
                        displayName = clean
                        showEditName = false
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showEditName = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun MeStatTile(
    label: String,
    value: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.height(78.dp),
        shape = RoundedCornerShape(MobsterCorners.control),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            Modifier.fillMaxSize().padding(MobsterSpacing.sm),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(19.dp))
            Text(value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text(label, style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun MeQuickAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(MobsterCorners.control),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        onClick = onClick
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = MobsterSpacing.md, vertical = MobsterSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MobsterSpacing.sm)
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                Text(subtitle, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.Outlined.ChevronRight, contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun MobsterAccountSection(displayName: String) {
    val context = LocalContext.current
    val auth = remember { FirebaseAuth.getInstance() }
    val scope = rememberCoroutineScope()
    var user by remember { mutableStateOf(auth.currentUser) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var showDeleteConfirmation by remember { mutableStateOf(false) }
    var deletionTargetUid by remember { mutableStateOf<String?>(null) }
    var showDeleteOtp by remember { mutableStateOf(false) }
    var deleteVerificationId by remember { mutableStateOf<String?>(null) }
    var deleteOtp by remember { mutableStateOf("") }
    var deleteMfaResolver by remember { mutableStateOf<MultiFactorResolver?>(null) }
    var deleteMfaVerificationId by remember { mutableStateOf<String?>(null) }
    var deleteMfaOtp by remember { mutableStateOf("") }
    var deleteMfaResendToken by remember { mutableStateOf<PhoneAuthProvider.ForceResendingToken?>(null) }
    var showDeleteMfaOtp by remember { mutableStateOf(false) }

    DisposableEffect(auth) {
        val listener = FirebaseAuth.AuthStateListener { state -> user = state.currentUser }
        auth.addAuthStateListener(listener)
        onDispose { auth.removeAuthStateListener(listener) }
    }

    suspend fun completeAccountDeletionAfterReauth(expectedUid: String) {
        val deletingUid = FirebaseAuth.getInstance().currentUser?.uid
            ?: throw IllegalStateException("Sign in again before deleting your account.")
        if (deletingUid != expectedUid) throw IllegalStateException("The signed-in account changed. Restart account deletion.")
        MobsterApi.deleteAccount(expectedUid = deletingUid)
        MobsterCloudInteractions.clearLocalAccountCaches(context, deletingUid)
        context.getSharedPreferences("mobster_profile", Context.MODE_PRIVATE).edit().clear().apply()
        MobsterBackend.signOut(context)
        message = "Your Mobster account was deleted."
        showDeleteConfirmation = false
        showDeleteOtp = false
        showDeleteMfaOtp = false
        deleteMfaResolver = null
    }

    fun sendDeleteMfaChallenge(resolver: MultiFactorResolver, expectedUid: String, forceResend: Boolean = false) {
        val hint = resolver.hints.filterIsInstance<PhoneMultiFactorInfo>().firstOrNull()
        val host = context as? Activity
        if (hint == null || host == null) {
            busy = false
            message = "This account requires a second factor that cannot be verified here."
            return
        }
        deleteMfaResolver = resolver
        val callbacks = object : PhoneAuthProvider.OnVerificationStateChangedCallbacks() {
            override fun onVerificationCompleted(credential: PhoneAuthCredential) {
                scope.launch {
                    try {
                        val activeResolver = deleteMfaResolver
                            ?: throw IllegalStateException("The security challenge expired. Try again.")
                        val resolved = activeResolver.resolveSignIn(PhoneMultiFactorGenerator.getAssertion(credential)).await()
                        if (resolved.user?.uid != expectedUid || FirebaseAuth.getInstance().currentUser?.uid != expectedUid) {
                            throw IllegalStateException("The signed-in account changed. Restart account deletion.")
                        }
                        deleteMfaResolver = null
                        showDeleteMfaOtp = false
                        completeAccountDeletionAfterReauth(expectedUid)
                    } catch (error: Exception) {
                        message = error.localizedMessage ?: "Second-factor verification failed."
                    } finally { busy = false }
                }
            }
            override fun onVerificationFailed(error: com.google.firebase.FirebaseException) {
                busy = false
                message = error.localizedMessage ?: "Could not send the second-factor code."
            }
            override fun onCodeSent(id: String, token: PhoneAuthProvider.ForceResendingToken) {
                deleteMfaVerificationId = id
                deleteMfaResendToken = token
                showDeleteMfaOtp = true
                busy = false
            }
        }
        val builder = PhoneAuthOptions.newBuilder(auth)
            .setMultiFactorHint(hint)
            .setMultiFactorSession(resolver.session)
            .setTimeout(60L, java.util.concurrent.TimeUnit.SECONDS)
            .setActivity(host)
            .setCallbacks(callbacks)
        if (forceResend) deleteMfaResendToken?.let(builder::setForceResendingToken)
        PhoneAuthProvider.verifyPhoneNumber(builder.build())
    }

    fun finishPhoneReauthentication(credential: PhoneAuthCredential, expectedUid: String) {
        scope.launch {
            busy = true
            message = null
            try {
                val current = FirebaseAuth.getInstance().currentUser
                    ?: throw IllegalStateException("Sign in again before deleting your account.")
                if (current.uid != expectedUid) throw IllegalStateException("The signed-in account changed. Restart account deletion.")
                val result = auth.signInWithCredential(credential).await()
                if (result.user?.uid != expectedUid) {
                    auth.signOut()
                    throw IllegalStateException("That phone number belongs to a different Mobster account.")
                }
                completeAccountDeletionAfterReauth(expectedUid)
            } catch (mfa: FirebaseAuthMultiFactorException) {
                sendDeleteMfaChallenge(mfa.resolver, expectedUid)
            } catch (error: Exception) {
                message = error.localizedMessage ?: "Phone verification failed. Account deletion was not completed."
            } finally { busy = false }
        }
    }

    fun verifyDeleteMfaCode(expectedUid: String) {
        val id = deleteMfaVerificationId
        val resolver = deleteMfaResolver
        if (id.isNullOrBlank() || resolver == null || deleteMfaOtp.length !in 4..8) {
            message = "Enter the second-factor verification code."
            return
        }
        scope.launch {
            busy = true
            message = null
            try {
                val resolved = resolver.resolveSignIn(
                    PhoneMultiFactorGenerator.getAssertion(PhoneAuthProvider.getCredential(id, deleteMfaOtp))
                ).await()
                if (resolved.user?.uid != expectedUid || FirebaseAuth.getInstance().currentUser?.uid != expectedUid) {
                    throw IllegalStateException("The signed-in account changed. Restart account deletion.")
                }
                deleteMfaResolver = null
                showDeleteMfaOtp = false
                completeAccountDeletionAfterReauth(expectedUid)
            } catch (error: Exception) {
                message = error.localizedMessage ?: "Second-factor verification failed."
            } finally { busy = false }
        }
    }

    fun requestPhoneReauthentication(expectedUid: String) {
        val current = FirebaseAuth.getInstance().currentUser
        val host = context as? Activity
        val phoneNumber = current?.phoneNumber
        if (current == null || current.uid != expectedUid || host == null || phoneNumber.isNullOrBlank()) {
            message = "A verified phone number is unavailable. Reauthenticate with a linked Google account."
            return
        }
        busy = true
        message = null
        val callbacks = object : PhoneAuthProvider.OnVerificationStateChangedCallbacks() {
            override fun onVerificationCompleted(credential: PhoneAuthCredential) {
                finishPhoneReauthentication(credential, expectedUid)
            }
            override fun onVerificationFailed(error: com.google.firebase.FirebaseException) {
                busy = false
                message = error.localizedMessage ?: "Could not send the account deletion verification code."
            }
            override fun onCodeSent(id: String, token: PhoneAuthProvider.ForceResendingToken) {
                deleteVerificationId = id
                showDeleteOtp = true
                busy = false
            }
        }
        val options = PhoneAuthOptions.newBuilder(auth)
            .setPhoneNumber(phoneNumber)
            .setTimeout(60L, java.util.concurrent.TimeUnit.SECONDS)
            .setActivity(host)
            .setCallbacks(callbacks)
            .build()
        PhoneAuthProvider.verifyPhoneNumber(options)
    }

    MobsterGlassSurface(modifier = Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().padding(MobsterSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(MobsterSpacing.sm)
        ) {
            Text("MOBSTER ACCOUNT", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold,
                letterSpacing = 1.1.sp)
            Text("Your account, your community.", style = MaterialTheme.typography.titleMedium)
            if (user == null) {
                Text(
                    "Sign in to back up your profile and use Mobster features across devices. YouTube connection is separate.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = {
                        context.startActivity(Intent(context, MobsterAuthenticationActivity::class.java))
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Outlined.AccountCircle, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Sign in or create account")
                }
            } else {
                Text(displayName, style = MaterialTheme.typography.titleSmall)
                Text(user?.phoneNumber?.let { "Phone verified · $it" } ?: "Mobster account connected",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                val hasPhone = user?.providerData?.any { it.providerId == "phone" } == true
                val hasPassword = user?.providerData?.any { it.providerId == "password" } == true
                if (!hasPhone || !hasPassword) {
                    OutlinedButton(
                        onClick = {
                            context.startActivity(Intent(context, MobsterAuthenticationActivity::class.java)
                                .putExtra("mobster.complete.setup", true))
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Complete account security setup") }
                }
                if (user?.providerData?.any { it.providerId == "google.com" } == true) {
                    Text("Google connected", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                busy = true
                                message = null
                                try {
                                    user = MobsterBackend.linkGoogle(context)
                                    message = "Google connected to this Mobster account."
                                } catch (error: Exception) {
                                    message = error.localizedMessage ?: "Could not connect Google."
                                } finally { busy = false }
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Connect Google (optional)") }
                }
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            busy = true
                            message = null
                            try {
                                MobsterBackend.signOut(context)
                                message = "Signed out of Mobster."
                            } catch (error: Exception) {
                                message = error.localizedMessage ?: "Could not sign out."
                            } finally {
                                busy = false
                            }
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (busy) "Please wait…" else "Sign out") }
                OutlinedButton(
                    onClick = { showDeleteConfirmation = true },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Delete Mobster account", color = MaterialTheme.colorScheme.error)
                }
            }
            message?.let {
                Text(it, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    if (showDeleteMfaOtp) {
        AlertDialog(
            onDismissRequest = { if (!busy) showDeleteMfaOtp = false },
            title = { Text("Verify account security") },
            text = {
                OutlinedTextField(
                    value = deleteMfaOtp,
                    onValueChange = { deleteMfaOtp = it.filter(Char::isDigit).take(8) },
                    singleLine = true,
                    label = { Text("Second-factor SMS code") }
                )
            },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    val expectedUid = deletionTargetUid
                    if (expectedUid == null) message = "Restart account deletion to verify your account."
                    else verifyDeleteMfaCode(expectedUid)
                }) {
                    Text("Verify and delete")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.End) {
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            val resolver = deleteMfaResolver
                            if (resolver == null) message = "The security challenge expired. Try again."
                            else {
                                busy = true
                                sendDeleteMfaChallenge(resolver, deletionTargetUid ?: return@TextButton, forceResend = true)
                            }
                        }
                    ) { Text("Resend code") }
                    TextButton(onClick = { showDeleteMfaOtp = false }, enabled = !busy) { Text("Cancel") }
                }
            }
        )
    }

    if (showDeleteOtp) {
        AlertDialog(
            onDismissRequest = { if (!busy) showDeleteOtp = false },
            title = { Text("Verify account deletion") },
            text = {
                OutlinedTextField(
                    value = deleteOtp,
                    onValueChange = { deleteOtp = it.filter(Char::isDigit).take(8) },
                    singleLine = true,
                    label = { Text("SMS verification code") }
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        val id = deleteVerificationId
                        if (id.isNullOrBlank() || deleteOtp.length !in 4..8) {
                            message = "Enter the verification code."
                        } else {
                            val expectedUid = deletionTargetUid
                            if (expectedUid == null) message = "Restart account deletion to verify your account."
                            else finishPhoneReauthentication(PhoneAuthProvider.getCredential(id, deleteOtp), expectedUid)
                        }
                    }
                ) { Text("Verify and delete") }
            },
            dismissButton = { TextButton(onClick = { showDeleteOtp = false }, enabled = !busy) { Text("Cancel") } }
        )
    }

    if (showDeleteConfirmation) {
        AlertDialog(
            onDismissRequest = { if (!busy) showDeleteConfirmation = false },
            title = { Text("Permanently delete Mobster account?") },
            text = {
                Text(
                    "This deletes your Mobster profile, private cloud account data, username, profile picture and social connections. " +
                        "Moderation reports are retained with account identifiers removed. Your YouTube connection and files already downloaded to this device are separate."
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        val current = FirebaseAuth.getInstance().currentUser
                        val expectedUid = current?.uid
                        if (expectedUid == null) {
                            message = "Sign in again before deleting your account."
                        } else {
                            deletionTargetUid = expectedUid
                            if (current.phoneNumber != null &&
                                current.providerData.any { it.providerId == "phone" }
                            ) {
                                requestPhoneReauthentication(expectedUid)
                            } else {
                                scope.launch {
                                    busy = true
                                    message = null
                                    try {
                                        val reauthenticated = MobsterBackend.signIn(context)
                                        if (reauthenticated.uid != expectedUid ||
                                            FirebaseAuth.getInstance().currentUser?.uid != expectedUid) {
                                            auth.signOut()
                                            throw IllegalStateException("That Google account is not linked to the Mobster account being deleted.")
                                        }
                                        completeAccountDeletionAfterReauth(expectedUid)
                                    } catch (mfa: FirebaseAuthMultiFactorException) {
                                        sendDeleteMfaChallenge(mfa.resolver, expectedUid)
                                    } catch (error: Exception) {
                                        message = error.localizedMessage ?: "Account deletion could not be completed. You can retry."
                                    } finally { busy = false }
                                }
                            }
                        }
                    }
                ) {
                    Text(if (busy) "Deleting…" else "Reauthenticate & delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirmation = false }, enabled = !busy) {
                    Text("Cancel")
                }
            }
        )
    }
}


@Composable
private fun MobsterSocialSection(
    initialLookup: String? = null,
    lookupSequence: Int = 0,
    notificationPostId: String? = null,
    notificationPostSequence: Int = 0
) {
    val context = LocalContext.current
    val auth = remember { FirebaseAuth.getInstance() }
    var user by remember { mutableStateOf(auth.currentUser) }
    val scope = rememberCoroutineScope()
    DisposableEffect(auth) {
        val listener = FirebaseAuth.AuthStateListener { state -> user = state.currentUser }
        auth.addAuthStateListener(listener)
        onDispose { auth.removeAuthStateListener(listener) }
    }
    var username by remember { mutableStateOf("") }
    var displayName by remember { mutableStateOf("") }
    var bio by remember { mutableStateOf("") }
    var isPrivate by remember { mutableStateOf(true) }
    var discoverable by remember { mutableStateOf(false) }
    var lookup by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<MobsterPublicProfile?>(null) }
    var foundPosts by remember { mutableStateOf<List<MobsterPost>>(emptyList()) }
    var foundCreatorVideos by remember { mutableStateOf<List<MobsterCreatorMediaFeedItem>>(emptyList()) }
    var foundCreatorVideosCursor by remember { mutableStateOf<String?>(null) }
    var foundCreatorVideosBusy by remember { mutableStateOf(false) }

    var foundPostsCursor by remember { mutableStateOf<String?>(null) }
    var foundPostsBusy by remember { mutableStateOf(false) }
    var foundPostsRequestToken by remember { mutableStateOf(0) }
    var profileLookupToken by remember { mutableStateOf(0) }
    var inbox by remember { mutableStateOf<List<MobsterFollowRequest>>(emptyList()) }
    var blockedUsers by remember { mutableStateOf<List<MobsterFollowRequest>>(emptyList()) }
    var followState by remember { mutableStateOf("not_following") }
    var reportMenuExpanded by remember { mutableStateOf(false) }
    var reportReason by remember { mutableStateOf("spam") }
    var reportDetails by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var profileLoaded by remember { mutableStateOf(false) }
    var postDraft by remember { mutableStateOf("") }
    var myPosts by remember { mutableStateOf<List<MobsterPost>>(emptyList()) }
    var highlightedPostId by remember { mutableStateOf<String?>(null) }
    var myPostsCursor by remember { mutableStateOf<String?>(null) }
    var myPostsBusy by remember { mutableStateOf(false) }
    var myPostsRequestToken by remember { mutableStateOf(0) }

    LaunchedEffect(notificationPostId, notificationPostSequence, user?.uid) {
        val postId = notificationPostId?.takeIf(String::isNotBlank) ?: return@LaunchedEffect
        val requestUid = user?.uid ?: return@LaunchedEffect
        highlightedPostId = postId
        status = null
        try {
            val post = MobsterApi.myPost(postId, expectedUid = requestUid)
            if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                myPosts = listOf(post) + myPosts.filterNot { it.postId == post.postId }
            }
        } catch (error: Exception) {
            if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                status = error.localizedMessage ?: "Could not open the post."
            }
        }
    }
    var followingPosts by remember { mutableStateOf<List<MobsterFeedPost>>(emptyList()) }
    var followingCursor by remember { mutableStateOf<String?>(null) }
    var followingFeedBusy by remember { mutableStateOf(false) }
    var postBusy by remember { mutableStateOf(false) }
    var voiceRecorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var voiceFile by remember { mutableStateOf<File?>(null) }
    var voiceRecordingOwnerUid by remember { mutableStateOf<String?>(null) }
    var audioPickerOwnerUid by remember { mutableStateOf<String?>(null) }
    var isRecordingVoice by remember { mutableStateOf(false) }
    val startVoiceRecording: () -> Unit = {
        var recorder: MediaRecorder? = null
        var outputFile: File? = null
        try {
            val file = File(context.cacheDir, "mobster_voice_${UUID.randomUUID()}.m4a")
            outputFile = file
            recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else MediaRecorder()
            recorder!!.setAudioSource(MediaRecorder.AudioSource.MIC)
            recorder!!.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            recorder!!.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            recorder!!.setAudioSamplingRate(44_100)
            recorder!!.setAudioEncodingBitRate(96_000)
            recorder!!.setMaxFileSize(25L * 1024L * 1024L)
            recorder!!.setOutputFile(file.absolutePath)
            recorder!!.prepare()
            recorder!!.start()
            voiceFile = file
            voiceRecorder = recorder
            voiceRecordingOwnerUid = user?.uid
            isRecordingVoice = true
            status = "Recording voice… tap Stop when finished."
        } catch (error: Exception) {
            isRecordingVoice = false
            runCatching { recorder?.stop() }
            runCatching { recorder?.reset() }
            runCatching { recorder?.release() }
            voiceRecorder = null
            voiceRecordingOwnerUid = null
            outputFile?.delete()
            voiceFile?.delete()
            voiceFile = null
            status = error.localizedMessage ?: "Could not start voice recording."
        }
    }
    val microphonePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startVoiceRecording() else status = "Microphone permission is required to record a voice post."
    }
    DisposableEffect(Unit) {
        onDispose {
            runCatching { voiceRecorder?.stop() }
            runCatching { voiceRecorder?.release() }
            voiceFile?.delete()
        }
    }

    val loadMyPosts: (Boolean) -> Unit = { refresh ->
        val requestUid = user?.uid
        val requestedUsername = username
        if (requestUid != null && requestedUsername.isNotBlank()) {
            myPostsRequestToken += 1
            val requestToken = myPostsRequestToken
            scope.launch {
                myPostsBusy = true
                try {
                    val page = MobsterApi.posts(requestedUsername, if (refresh) null else myPostsCursor, expectedUid = requestUid)
                    if (requestToken == myPostsRequestToken &&
                        FirebaseAuth.getInstance().currentUser?.uid == requestUid &&
                        username == requestedUsername) {
                        myPosts = if (refresh) page.posts else myPosts + page.posts
                        myPostsCursor = page.nextCursor
                    }
                } catch (error: Exception) {
                    if (requestToken == myPostsRequestToken &&
                        FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                        status = error.localizedMessage ?: "Could not load your posts."
                    }
                } finally {
                    if (requestToken == myPostsRequestToken) myPostsBusy = false
                }
            }
        }
    }


    val loadFoundCreatorVideos: (String, Boolean) -> Unit = { profileUsername, refresh ->
        val requestUid = user?.uid
        if (requestUid != null && !foundCreatorVideosBusy) scope.launch {
            foundCreatorVideosBusy = true
            try {
                val (items, nextCursor) = MobsterApi.profileCreatorMedia(
                    profileUsername, if (refresh) null else foundCreatorVideosCursor, expectedUid = requestUid
                )
                if (FirebaseAuth.getInstance().currentUser?.uid == requestUid && found?.username == profileUsername) {
                    foundCreatorVideos = if (refresh) items else foundCreatorVideos + items
                    foundCreatorVideosCursor = nextCursor
                }
            } catch (error: Exception) {
                if (FirebaseAuth.getInstance().currentUser?.uid == requestUid && found?.username == profileUsername) {
                    if (refresh) { foundCreatorVideos = emptyList(); foundCreatorVideosCursor = null }
                    status = error.localizedMessage ?: "Could not load creator videos."
                }
            } finally {
                if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) foundCreatorVideosBusy = false
            }
        }
    }

    val loadFoundPosts: (String, Boolean) -> Unit = { profileUsername, refresh ->
        val requestUid = user?.uid
        if (requestUid != null) {
            foundPostsRequestToken += 1
            val requestToken = foundPostsRequestToken
            scope.launch {
                foundPostsBusy = true
                try {
                    val page = MobsterApi.posts(profileUsername, if (refresh) null else foundPostsCursor, expectedUid = requestUid)
                    if (requestToken == foundPostsRequestToken &&
                        FirebaseAuth.getInstance().currentUser?.uid == requestUid &&
                        found?.username == profileUsername) {
                        foundPosts = if (refresh) page.posts else foundPosts + page.posts
                        foundPostsCursor = page.nextCursor
                    }
                } catch (error: Exception) {
                    if (requestToken == foundPostsRequestToken &&
                        FirebaseAuth.getInstance().currentUser?.uid == requestUid &&
                        found?.username == profileUsername) {
                        if (refresh) {
                            foundPosts = emptyList()
                            foundPostsCursor = null
                        }
                        status = error.localizedMessage ?: "Could not load profile posts."
                    }
                } finally {
                    if (requestToken == foundPostsRequestToken) foundPostsBusy = false
                }
            }
        }
    }

    val audioPostPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val ownerUid = audioPickerOwnerUid
        audioPickerOwnerUid = null
        if (uri != null && ownerUid != null) scope.launch {
            if (FirebaseAuth.getInstance().currentUser?.uid != ownerUid) return@launch
            postBusy = true
            status = null
            try {
                MobsterApi.publishAudioPost(context, uri)
                if (FirebaseAuth.getInstance().currentUser?.uid == ownerUid) {
                    loadMyPosts(true)
                    status = "Audio post published."
                }
            } catch (error: Exception) {
                if (FirebaseAuth.getInstance().currentUser?.uid == ownerUid) {
                    status = error.localizedMessage ?: "Could not publish audio."
                }
            } finally {
                if (FirebaseAuth.getInstance().currentUser?.uid == ownerUid) postBusy = false
            }
        }
    }

    val loadFollowingFeed: (Boolean) -> Unit = { refresh ->
        val requestUid = user?.uid
        if (requestUid != null && !followingFeedBusy) scope.launch {
            followingFeedBusy = true
            try {
                val page = MobsterApi.followingFeed(if (refresh) null else followingCursor, expectedUid = requestUid)
                if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                    followingPosts = if (refresh) page.posts else followingPosts + page.posts
                    followingCursor = page.nextCursor
                }
            } catch (error: Exception) {
                if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                    status = error.localizedMessage ?: "Could not load the community feed."
                }
            } finally {
                if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                    followingFeedBusy = false
                }
            }
        }
    }

    LaunchedEffect(user?.uid) {
        MobsterAvatarImageCache.clearForAccountChange()
        val requestUid = user?.uid
        if (voiceRecorder != null) {
            runCatching { voiceRecorder?.stop() }
            runCatching { voiceRecorder?.release() }
        }
        voiceRecorder = null
        voiceFile?.delete()
        voiceFile = null
        voiceRecordingOwnerUid = null
        audioPickerOwnerUid = null
        isRecordingVoice = false
        postDraft = ""
        postBusy = false
        username = ""
        displayName = ""
        bio = ""
        isPrivate = true
        discoverable = false
        profileLoaded = false
        busy = false
        profileLookupToken += 1
        found = null
        foundPosts = emptyList()
        foundPostsCursor = null
        foundCreatorVideos = emptyList()
        foundCreatorVideosCursor = null
        foundCreatorVideosBusy = false
        foundPostsRequestToken += 1
        foundPostsBusy = false
        inbox = emptyList()
        blockedUsers = emptyList()
        followState = "not_following"
        followingFeedBusy = false
        followingPosts = emptyList()
        followingCursor = null
        myPosts = emptyList()
        myPostsCursor = null
        myPostsRequestToken += 1
        myPostsBusy = false
        if (requestUid == null) return@LaunchedEffect

        val profileResult = runCatching { MobsterApi.myProfile(expectedUid = requestUid) }
        if (FirebaseAuth.getInstance().currentUser?.uid != requestUid) return@LaunchedEffect
        profileResult.onSuccess { profile ->
            username = profile.optString("username")
            displayName = profile.optString("displayName")
            bio = profile.optString("bio")
            isPrivate = profile.optString("visibility", "private") != "public"
            discoverable = profile.optBoolean("discoverable", false)
            profileLoaded = true
        }.onFailure { status = it.localizedMessage ?: "Could not load your Mobster profile." }

        if (username.isNotBlank()) loadMyPosts(true)
        loadFollowingFeed(true)

        val inboxResult = runCatching { MobsterApi.followInbox() }
        if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
            inboxResult.onSuccess { inbox = it.requests }
        }
        val blockedResult = runCatching { MobsterApi.blockedUsers() }
        if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
            blockedResult.onSuccess { blockedUsers = it }
        }
    }

    LaunchedEffect(initialLookup, lookupSequence, user?.uid) {
        val requestedUsername = initialLookup?.takeIf(String::isNotBlank) ?: return@LaunchedEffect
        val requestUid = user?.uid ?: return@LaunchedEffect
        profileLookupToken += 1
        val requestToken = profileLookupToken
        lookup = requestedUsername
        busy = true
        status = null
        found = null
        foundPosts = emptyList()
        foundPostsCursor = null
        foundCreatorVideos = emptyList()
        foundCreatorVideosCursor = null
        foundCreatorVideosBusy = false
        foundPostsRequestToken += 1
        foundPostsBusy = false
        try {
            val profile = MobsterApi.findProfile(requestedUsername, expectedUid = requestUid)
            if (requestToken != profileLookupToken ||
                FirebaseAuth.getInstance().currentUser?.uid != requestUid) return@LaunchedEffect
            found = profile
            followState = profile.relationship
            if (profile.visibility == "public" || profile.relationship == "following") {
                loadFoundPosts(profile.username, true)
                loadFoundCreatorVideos(profile.username, true)
            }
        } catch (failure: Exception) {
            if (requestToken == profileLookupToken &&
                FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                status = failure.localizedMessage ?: "Profile not found."
            }
        } finally {
            if (requestToken == profileLookupToken) busy = false
        }
    }

    MobsterGlassSurface(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(MobsterSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(MobsterSpacing.sm)) {
            Text("PROFILE & COMMUNITY", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, letterSpacing = 1.1.sp)
            Text("Your Mobster identity", style = MaterialTheme.typography.titleLarge)
            if (user == null) {
                Text("Sign in to claim a username, manage privacy and connect with people.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                if (username.isBlank()) {
                    OutlinedTextField(value = username, onValueChange = { username = it.take(20) },
                        modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Choose username") },
                        placeholder = { Text("your_handle") })
                    Button(onClick = {
                        val requestUid = user?.uid ?: return@Button
                        val requestedUsername = username
                        scope.launch {
                            busy = true; status = null
                            try {
                                if (FirebaseAuth.getInstance().currentUser?.uid != requestUid) return@launch
                                val result = MobsterApi.claimUsername(requestedUsername, expectedUid = requestUid)
                                if (FirebaseAuth.getInstance().currentUser?.uid != requestUid) return@launch
                                username = result.optString("username", requestedUsername.trim().removePrefix("@").lowercase())
                                status = "Username claimed."
                                val p = MobsterApi.myProfile(expectedUid = requestUid)
                                if (FirebaseAuth.getInstance().currentUser?.uid != requestUid) return@launch
                                displayName = p.optString("displayName")
                                bio = p.optString("bio")
                                isPrivate = p.optString("visibility", "private") != "public"
                                discoverable = p.optBoolean("discoverable", false)
                                profileLoaded = true
                                loadMyPosts(true)
                            } catch (e: Exception) {
                                if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                                    status = e.localizedMessage ?: "Could not claim username."
                                }
                            } finally {
                                if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) busy = false
                            }
                        }
                    }, enabled = !busy && username.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                        Text(if (busy) "Please wait…" else "Claim username")
                    }
                } else {
                    Text("@$username", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    OutlinedTextField(value = displayName, onValueChange = { displayName = it.take(40) },
                        modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Display name") })
                    OutlinedTextField(value = bio, onValueChange = { bio = it.take(160) },
                        modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 3, label = { Text("Bio") })
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Private account", fontWeight = FontWeight.Medium)
                            Text("Approve follow requests before people follow you.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = isPrivate, onCheckedChange = { isPrivate = it })
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Discoverable", fontWeight = FontWeight.Medium)
                            Text("Allow people who know your username to find your profile. Private accounts still require approval.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = discoverable, onCheckedChange = { discoverable = it })
                    }
                    Button(onClick = {
                        val requestUid = user?.uid ?: return@Button
                        val requestedName = displayName
                        val requestedBio = bio
                        val requestedVisibility = if (isPrivate) "private" else "public"
                        val requestedDiscoverable = discoverable
                        scope.launch {
                            busy = true; status = null
                            try {
                                if (FirebaseAuth.getInstance().currentUser?.uid != requestUid) return@launch
                                MobsterApi.updateProfile(
                                    requestedName, requestedBio, requestedVisibility, requestedDiscoverable,
                                    expectedUid = requestUid
                                )
                                if (FirebaseAuth.getInstance().currentUser?.uid != requestUid) return@launch
                                status = "Profile and privacy settings saved."
                            } catch (e: Exception) {
                                if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                                    status = e.localizedMessage ?: "Could not save profile."
                                }
                            } finally {
                                if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) busy = false
                            }
                        }
                    }, enabled = !busy && profileLoaded, modifier = Modifier.fillMaxWidth()) {
                        Text(if (busy) "Saving…" else "Save profile & privacy")
                    }
                    HorizontalDivider()
                    Text("Your posts", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(
                        value = postDraft,
                        onValueChange = { postDraft = it.take(2000) },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2,
                        maxLines = 5,
                        label = { Text("Write a post") },
                        placeholder = { Text("Share something with your community…") }
                    )
                    Button(
                        onClick = {
                            val ownerUid = user?.uid ?: return@Button
                            val submittedText = postDraft
                            scope.launch {
                                if (FirebaseAuth.getInstance().currentUser?.uid != ownerUid) return@launch
                                postBusy = true
                                status = null
                                try {
                                    MobsterApi.publishTextPost(submittedText)
                                    if (FirebaseAuth.getInstance().currentUser?.uid == ownerUid) {
                                        postDraft = ""
                                        loadMyPosts(true)
                                        status = "Post published."
                                    }
                                } catch (error: Exception) {
                                    if (FirebaseAuth.getInstance().currentUser?.uid == ownerUid) {
                                        status = error.localizedMessage ?: "Could not publish post."
                                    }
                                } finally {
                                    if (FirebaseAuth.getInstance().currentUser?.uid == ownerUid) postBusy = false
                                }
                            }
                        },
                        enabled = !postBusy && postDraft.isNotBlank(),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(if (postBusy) "Publishing…" else "Publish text post") }
                    OutlinedButton(
                        onClick = {
                            audioPickerOwnerUid = user?.uid
                            audioPostPicker.launch("audio/*")
                        },
                        enabled = !postBusy && !isRecordingVoice,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Upload audio post") }
                    Button(
                        onClick = {
                            if (!isRecordingVoice) {
                                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                    startVoiceRecording()
                                } else {
                                    microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            } else {
                                val recorder = voiceRecorder
                                val file = voiceFile
                                val ownerUid = voiceRecordingOwnerUid
                                voiceRecorder = null
                                voiceFile = null
                                voiceRecordingOwnerUid = null
                                isRecordingVoice = false
                                val stopped = runCatching { recorder?.stop() }.isSuccess
                                runCatching { recorder?.release() }
                                if (stopped && file != null && file.isFile && file.length() > 0L &&
                                    ownerUid != null && FirebaseAuth.getInstance().currentUser?.uid == ownerUid) {
                                    scope.launch {
                                        if (FirebaseAuth.getInstance().currentUser?.uid != ownerUid) {
                                            file.delete()
                                            return@launch
                                        }
                                        postBusy = true
                                        try {
                                            MobsterApi.publishAudioPost(context, Uri.fromFile(file), voiceRecording = true)
                                            if (FirebaseAuth.getInstance().currentUser?.uid == ownerUid) {
                                                loadMyPosts(true)
                                                status = "Voice post published."
                                            }
                                        } catch (error: Exception) {
                                            if (FirebaseAuth.getInstance().currentUser?.uid == ownerUid) {
                                                status = error.localizedMessage ?: "Could not publish voice post."
                                            }
                                        } finally {
                                            file.delete()
                                            voiceFile = null
                                            if (FirebaseAuth.getInstance().currentUser?.uid == ownerUid) postBusy = false
                                        }
                                    }
                                } else {
                                    file?.delete()
                                    voiceFile = null
                                    if (ownerUid == FirebaseAuth.getInstance().currentUser?.uid) {
                                        status = "Recording was too short or could not be saved."
                                    }
                                }
                            }
                        },
                        enabled = !postBusy,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(if (isRecordingVoice) "Stop & publish voice recording" else "Record voice post") }
                    if (myPosts.isEmpty() && !myPostsBusy) {
                        Text("No posts yet.", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    myPosts.forEach { post ->
                            MobsterGlassSurface(modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(MobsterSpacing.md),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    if (post.postId == highlightedPostId) {
                                        Text(
                                            "Opened from notification",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    Text(post.type.replaceFirstChar { it.uppercase() },
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary)
                                    if (post.text.isNotBlank()) Text(post.text)
                                    if (post.mediaPath != null) MobsterPostAudioPlayer(post.postId, viewerUid = user?.uid)
                                    MobsterPostComments(post.postId, post.commentCount, viewerUid = user?.uid)
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(post.createdAt.orEmpty(), modifier = Modifier.weight(1f),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        TextButton(onClick = {
                                            val requestUid = user?.uid ?: return@TextButton
                                            scope.launch {
                                                if (FirebaseAuth.getInstance().currentUser?.uid != requestUid) return@launch
                                                try {
                                                    MobsterApi.deletePost(post.postId, expectedUid = requestUid)
                                                    if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                                                        myPosts = myPosts.filterNot { it.postId == post.postId }
                                                        status = "Post deleted."
                                                    }
                                                } catch (error: Exception) {
                                                    if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                                                        status = error.localizedMessage ?: "Could not delete post."
                                                    }
                                                }
                                            }
                                        }) { Text("Delete") }
                                    }
                                }
                            }
                    }
                    if (myPostsBusy || myPostsCursor != null) {
                        OutlinedButton(
                            onClick = { loadMyPosts(myPosts.isEmpty()) },
                            enabled = !myPostsBusy,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (myPostsBusy) "Loading your posts…" else "Load older posts")
                        }
                    }
                    HorizontalDivider()
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Following feed", style = MaterialTheme.typography.titleMedium)
                            Text("Recent posts from creators you follow",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(
                            onClick = { loadFollowingFeed(true) },
                            enabled = !followingFeedBusy
                        ) { Text("Refresh") }
                    }
                    if (followingPosts.isEmpty() && !followingFeedBusy) {
                        Text("No posts from followed creators yet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    followingPosts.forEach { entry ->
                        MobsterGlassSurface(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                Modifier.padding(MobsterSpacing.md),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(MobsterSpacing.sm)
                                ) {
                                    MobsterProfileAvatar(
                                        entry.authorPhotoPath,
                                        entry.authorDisplayName.ifBlank { entry.authorUsername },
                                        viewerUid = user?.uid.orEmpty()
                                    )
                                    Text(
                                        entry.authorDisplayName.ifBlank { "@${entry.authorUsername}" },
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                if (entry.post.text.isNotBlank()) Text(entry.post.text)
                                if (entry.post.mediaPath != null) MobsterPostAudioPlayer(entry.post.postId, viewerUid = user?.uid)
                                MobsterPostComments(entry.post.postId, entry.post.commentCount, viewerUid = user?.uid)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    TextButton(onClick = {
                                        val requestUid = user?.uid ?: return@TextButton
                                        scope.launch {
                                            if (FirebaseAuth.getInstance().currentUser?.uid != requestUid) return@launch
                                            val nextLiked = !entry.post.likedByViewer
                                            try {
                                                val (confirmedLiked, count) = MobsterApi.setPostLike(
                                                    entry.post.postId, nextLiked, expectedUid = requestUid
                                                )
                                                if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                                                    followingPosts = followingPosts.map { current ->
                                                        if (current.post.postId == entry.post.postId) {
                                                            current.copy(post = current.post.copy(
                                                                likeCount = count,
                                                                likedByViewer = confirmedLiked
                                                            ))
                                                        } else current
                                                    }
                                                }
                                            } catch (error: Exception) {
                                                if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                                                    status = error.localizedMessage ?: "Could not update reaction."
                                                }
                                            }
                                        }
                                    }) {
                                        Text(
                                            if (entry.post.likedByViewer) "Liked · ${entry.post.likeCount}"
                                            else "Like · ${entry.post.likeCount}"
                                        )
                                    }
                                    Text(entry.post.createdAt.orEmpty(),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    if (followingFeedBusy || followingCursor != null) {
                        OutlinedButton(
                            onClick = { loadFollowingFeed(false) },
                            enabled = !followingFeedBusy,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (followingFeedBusy) "Loading feed…" else "Load more posts")
                        }
                    }
                    HorizontalDivider()
                    Text("Find a Mobster", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(value = lookup, onValueChange = { lookup = it.take(20) },
                        modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Username") })
                    OutlinedButton(onClick = {
                        scope.launch {
                            val requestUid = user?.uid ?: return@launch
                            profileLookupToken += 1
                            val requestToken = profileLookupToken
                            busy = true; status = null; found = null
                            foundPosts = emptyList()
                            foundPostsCursor = null
                            foundPostsRequestToken += 1
                            foundPostsBusy = false
                            try {
                                val profile = MobsterApi.findProfile(lookup, expectedUid = requestUid)
                                if (requestToken != profileLookupToken ||
                                    FirebaseAuth.getInstance().currentUser?.uid != requestUid) return@launch
                                found = profile
                                followState = profile.relationship
                                if (profile.visibility == "public" || profile.relationship == "following") {
                                    loadFoundPosts(profile.username, true)
                                }
                            } catch (e: Exception) {
                                if (requestToken == profileLookupToken &&
                                    FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                                    foundPosts = emptyList()
                                    foundPostsCursor = null
                                    status = e.localizedMessage ?: "Profile not found."
                                }
                            } finally {
                                if (requestToken == profileLookupToken) busy = false
                            }
                        }
                    }, enabled = !busy && lookup.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                        Text("Search profile")
                    }
                    found?.let { profile ->
                        Surface(color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(MobsterCorners.card), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(MobsterSpacing.md), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(MobsterSpacing.sm)
                                ) {
                                    MobsterProfileAvatar(
                                        profile.photoPath,
                                        profile.displayName.ifBlank { profile.username },
                                        viewerUid = user?.uid.orEmpty(),
                                        allowPhoto = profile.visibility == "public" || followState == "following",
                                        size = 48.dp
                                    )
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(profile.displayName.ifBlank { profile.username },
                                            style = MaterialTheme.typography.titleMedium)
                                        Text("@${profile.username}", style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                                if (profile.bio.isNotBlank()) Text(profile.bio, style = MaterialTheme.typography.bodyMedium)

                                if (foundCreatorVideos.isNotEmpty() || foundCreatorVideosBusy || foundCreatorVideosCursor != null) {
                                    HorizontalDivider()
                                    Text("Videos", style = MaterialTheme.typography.titleSmall)
                                    foundCreatorVideos.forEach { video ->
                                        Surface(
                                            color = MaterialTheme.colorScheme.surface,
                                            shape = RoundedCornerShape(MobsterCorners.card),
                                            modifier = Modifier.fillMaxWidth().clickable {
                                                context.startActivity(Intent(context, VideoPlayerActivity::class.java).apply {
                                                    putExtra(VideoPlayerActivity.EXTRA_PLAYER_URL, video.playbackUrl)
                                                    putExtra(VideoPlayerActivity.EXTRA_PLAYER_TITLE, video.title)
                                                    putExtra(VideoPlayerActivity.EXTRA_PLAYER_UPLOADER, video.creatorDisplayName.ifBlank { video.creatorUsername })
                                                    putExtra(VideoPlayerActivity.EXTRA_PLAYER_PLATFORM, "Mobster")
                                                })
                                            }
                                        ) {
                                            Column(Modifier.padding(MobsterSpacing.md), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Text(video.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                                if (video.description.isNotBlank()) Text(video.description, style = MaterialTheme.typography.bodySmall)
                                                Text("Play video", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                            }
                                        }
                                    }
                                    if (foundCreatorVideosBusy || foundCreatorVideosCursor != null) {
                                        TextButton(
                                            onClick = { loadFoundCreatorVideos(profile.username, foundCreatorVideos.isEmpty()) },
                                            enabled = !foundCreatorVideosBusy
                                        ) { Text(if (foundCreatorVideosBusy) "Loading videos…" else "Load more videos") }
                                    }
                                }
                                if (foundPosts.isNotEmpty()) {
                                    HorizontalDivider()
                                    Text("Posts", style = MaterialTheme.typography.titleSmall)
                                    foundPosts.forEach { post ->
                                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            if (post.text.isNotBlank()) Text(post.text)
                                            if (post.mediaPath != null) MobsterPostAudioPlayer(post.postId, viewerUid = user?.uid)
                                            MobsterPostComments(post.postId, post.commentCount, viewerUid = user?.uid)
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                TextButton(onClick = {
                                                    val requestUid = user?.uid ?: return@TextButton
                                                    scope.launch {
                                                        if (FirebaseAuth.getInstance().currentUser?.uid != requestUid) return@launch
                                                        val nextLiked = !post.likedByViewer
                                                        try {
                                                            val (confirmedLiked, count) = MobsterApi.setPostLike(post.postId, nextLiked, expectedUid = requestUid)
                                                            if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                                                                foundPosts = foundPosts.map { current ->
                                                                    if (current.postId == post.postId) current.copy(
                                                                        likeCount = count, likedByViewer = confirmedLiked
                                                                    ) else current
                                                                }
                                                            }
                                                        } catch (error: Exception) {
                                                            if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                                                                status = error.localizedMessage ?: "Could not update reaction."
                                                            }
                                                        }
                                                    }
                                                }) {
                                                    Text(if (post.likedByViewer) "Liked · ${post.likeCount}" else "Like · ${post.likeCount}")
                                                }
                                                TextButton(onClick = {
                                                    val requestUid = user?.uid ?: return@TextButton
                                                    scope.launch {
                                                        if (FirebaseAuth.getInstance().currentUser?.uid != requestUid) return@launch
                                                        try {
                                                            MobsterApi.reportPost(post.postId, reportReason, reportDetails, expectedUid = requestUid)
                                                            if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                                                                status = "Post report submitted."
                                                            }
                                                        } catch (error: Exception) {
                                                            if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                                                                status = error.localizedMessage ?: "Could not report post."
                                                            }
                                                        }
                                                    }
                                                }) { Text("Report post") }
                                            }
                                        }
                                        HorizontalDivider()
                                    }
                                }
                                if (foundPostsBusy || foundPostsCursor != null) {
                                    OutlinedButton(
                                        onClick = { loadFoundPosts(profile.username, foundPosts.isEmpty()) },
                                        enabled = !foundPostsBusy,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(if (foundPostsBusy) "Loading profile posts…" else "Load older posts")
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = {
                                        val requestUid = user?.uid ?: return@Button
                                        scope.launch {
                                            if (FirebaseAuth.getInstance().currentUser?.uid != requestUid) return@launch
                                            busy = true
                                            try {
                                                val next = MobsterApi.follow(profile.username, followState != "following" && followState != "requested")
                                                if (FirebaseAuth.getInstance().currentUser?.uid != requestUid) return@launch
                                                followState = next
                                                loadFollowingFeed(true)
                                                if (next == "following" || profile.visibility == "public") {
                                                    foundPosts = emptyList()
                                                    foundPostsCursor = null
                                                    loadFoundPosts(profile.username, true)
                                                } else {
                                                    foundPosts = emptyList()
                                                    foundPostsCursor = null
                                                }
                                                status = when (next) {
                                                    "requested" -> "Follow request sent."
                                                    "following" -> "Now following @${profile.username}."
                                                    else -> "Follow updated."
                                                }
                                            } catch (e: Exception) {
                                                if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) status = e.localizedMessage
                                            } finally {
                                                if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) busy = false
                                            }
                                        }
                                    }, enabled = !busy, modifier = Modifier.weight(1f)) {
                                        Text(if (followState == "following") "Unfollow" else if (followState == "requested") "Cancel request" else "Follow")
                                    }
                                    OutlinedButton(onClick = {
                                        val requestUid = user?.uid ?: return@OutlinedButton
                                        scope.launch {
                                            if (FirebaseAuth.getInstance().currentUser?.uid != requestUid) return@launch
                                            busy = true
                                            try {
                                                MobsterApi.block(profile.username, true)
                                                if (FirebaseAuth.getInstance().currentUser?.uid != requestUid) return@launch
                                                found = null
                                                foundPosts = emptyList()
                                                foundPostsCursor = null
                                                loadFollowingFeed(true)
                                                status = "Account blocked."
                                            } catch (e: Exception) {
                                                if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) status = e.localizedMessage
                                            } finally {
                                                if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) busy = false
                                            }
                                        }
                                    }, enabled = !busy, modifier = Modifier.weight(1f)) { Text("Block") }
                                }
                                Box(Modifier.fillMaxWidth()) {
                                    OutlinedButton(onClick = { reportMenuExpanded = true }, modifier = Modifier.fillMaxWidth()) {
                                        Text("Report reason: $reportReason")
                                    }
                                    DropdownMenu(expanded = reportMenuExpanded, onDismissRequest = { reportMenuExpanded = false }) {
                                        listOf("spam", "harassment", "impersonation", "harmful_content", "other").forEach { reason ->
                                            DropdownMenuItem(text = { Text(reason.replace('_', ' ')) }, onClick = {
                                                reportReason = reason
                                                reportMenuExpanded = false
                                            })
                                        }
                                    }
                                }
                                OutlinedTextField(value = reportDetails, onValueChange = { reportDetails = it.take(500) },
                                    modifier = Modifier.fillMaxWidth(), minLines = 2, label = { Text("Optional report details") })
                                OutlinedButton(onClick = {
                                    val requestUid = user?.uid ?: return@OutlinedButton
                                    scope.launch {
                                        if (FirebaseAuth.getInstance().currentUser?.uid != requestUid) return@launch
                                        busy = true
                                        try {
                                            MobsterApi.report(profile.username, reportReason, reportDetails)
                                            if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) status = "Report submitted for review."
                                        } catch (e: Exception) {
                                            if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) status = e.localizedMessage
                                        } finally {
                                            if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) busy = false
                                        }
                                    }
                                }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Submit report") }
                            }
                        }
                    }
                    HorizontalDivider()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Follow requests", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            scope.launch {
                                runCatching { MobsterApi.followInbox() }
                                    .onSuccess { inbox = it.requests }
                                    .onFailure { status = it.localizedMessage }
                            }
                        }) { Text("Refresh") }
                    }
                    if (inbox.isEmpty()) {
                        Text("No pending requests.", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        inbox.forEach { request ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(request.displayName.ifBlank { request.username }, fontWeight = FontWeight.Medium)
                                    Text("@${request.username}", style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                TextButton(onClick = {
                                    scope.launch {
                                        try { MobsterApi.respondToFollowRequest(request.username, false); inbox = inbox.filterNot { it.username == request.username }; status = "Request declined." }
                                        catch (e: Exception) { status = e.localizedMessage }
                                    }
                                }) { Text("Decline") }
                                TextButton(onClick = {
                                    scope.launch {
                                        try { MobsterApi.respondToFollowRequest(request.username, true); inbox = inbox.filterNot { it.username == request.username }; loadFollowingFeed(true); status = "Request accepted." }
                                        catch (e: Exception) { status = e.localizedMessage }
                                    }
                                }) { Text("Accept") }
                            }
                        }
                    }
                    HorizontalDivider()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Blocked accounts", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            scope.launch {
                                runCatching { MobsterApi.blockedUsers() }
                                    .onSuccess { blockedUsers = it }
                                    .onFailure { status = it.localizedMessage }
                            }
                        }) { Text("Refresh") }
                    }
                    if (blockedUsers.isEmpty()) {
                        Text("No blocked accounts.", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        blockedUsers.forEach { blocked ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(blocked.displayName.ifBlank { blocked.username }, fontWeight = FontWeight.Medium)
                                    Text("@${blocked.username}", style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                TextButton(onClick = {
                                    scope.launch {
                                        try {
                                            MobsterApi.block(blocked.username, false)
                                            blockedUsers = blockedUsers.filterNot { it.username == blocked.username }
                                            loadFollowingFeed(true)
                                            status = "Account unblocked."
                                        } catch (e: Exception) { status = e.localizedMessage }
                                    }
                                }) { Text("Unblock") }
                            }
                        }
                    }
                }
            }
            status?.let { Text(it, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
private fun FeedPersonalizationCard() {
    val context = LocalContext.current
    var cloudSync by remember { mutableStateOf(FeedEngagement.cloudLearningSyncEnabled(context)) }
    var cloudSyncBusy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(FirebaseAuth.getInstance().currentUser?.uid) {
        val uid = FirebaseAuth.getInstance().currentUser?.uid
        cloudSync = FeedEngagement.cloudLearningSyncEnabled(context)
        if (uid != null && FeedEngagement.hasPendingCloudRevocation(context)) {
            scope.launch {
                runCatching { MobsterApi.retryCloudLearningRevocation(context) }
                cloudSync = FeedEngagement.cloudLearningSyncEnabled(context)
            }
        } else if (uid != null && FeedEngagement.shouldRefreshCloudSyncConsent(context)) {
            scope.launch {
                runCatching { MobsterApi.refreshCloudLearningConsent(context) }
                cloudSync = FeedEngagement.cloudLearningSyncEnabled(context)
            }
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(MobsterCorners.panel)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = MobsterSpacing.md, vertical = MobsterSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MobsterSpacing.md)
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Cross-device learning", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Saved items, watch history and feed activity sync privately with your account. Only aggregate recommendation-model sharing is optional.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = cloudSync,
                enabled = !cloudSyncBusy,
                onCheckedChange = syncChange@ { enabled ->
                    if (cloudSyncBusy) return@syncChange
                    if (enabled && FirebaseAuth.getInstance().currentUser == null) {
                        Toast.makeText(context, "Sign in to your Mobster account first.", Toast.LENGTH_LONG).show()
                        return@syncChange
                    }
                    if (!enabled) {
                        val uid = FirebaseAuth.getInstance().currentUser?.uid
                        FeedEngagement.setCloudLearningSyncEnabled(context, false, uid)
                        FeedEngagement.setCloudRevocationPending(context, true, uid)
                        cloudSync = false
                    }
                    scope.launch {
                        cloudSyncBusy = true
                        try {
                            val model = if (enabled) FeedEngagement.localAdaptiveRankerModel(context) else null
                            MobsterApi.setRecommendationModelSync(enabled, model)
                            val uid = FirebaseAuth.getInstance().currentUser?.uid
                            FeedEngagement.setCloudLearningSyncEnabled(
                                context, enabled, uid, blockLocallyOnDisable = false
                            )
                            FeedEngagement.setCloudRevocationPending(context, false, uid)
                            cloudSync = enabled
                        } catch (error: Exception) {
                            if (enabled) {
                                cloudSync = false
                                FeedEngagement.setCloudLearningSyncEnabled(
                                    context, false, FirebaseAuth.getInstance().currentUser?.uid
                                )
                            }
                            Toast.makeText(
                                context,
                                error.localizedMessage ?: "Could not update cross-device learning.",
                                Toast.LENGTH_LONG
                            ).show()
                        } finally {
                            cloudSyncBusy = false
                        }
                    }
                }
            )
        }
    }
}

@Composable
private fun StatTile(label: String, value: String, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    Card(
        modifier = modifier.then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        shape = RoundedCornerShape(MobsterCorners.card),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(Modifier.padding(vertical = 14.dp, horizontal = 12.dp)) {
            Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun LibraryAction(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = MobsterTouchTarget.minimum)
                .clickable(onClick = onClick)
                .padding(vertical = MobsterSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MobsterSpacing.md)
        ) {
            Surface(
                shape = RoundedCornerShape(MobsterCorners.control),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.size(42.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(icon, null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(21.dp))
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(subtitle, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.Outlined.ChevronRight, null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
    }
}


private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
private fun YouTubeAccountSection() {
    val context = LocalContext.current
    val activity = context.findActivity()
    val scope = rememberCoroutineScope()
    val auth = remember { FirebaseAuth.getInstance() }
    var signedInUid by remember { mutableStateOf(auth.currentUser?.uid) }
    DisposableEffect(auth) {
        val listener = FirebaseAuth.AuthStateListener { signedInUid = it.currentUser?.uid }
        auth.addAuthStateListener(listener)
        onDispose { auth.removeAuthStateListener(listener) }
    }
    var authorizationUid by remember { mutableStateOf<String?>(null) }
    fun isCurrentYouTubeAccount(expectedUid: String): Boolean =
        FirebaseAuth.getInstance().currentUser?.uid.orEmpty() == expectedUid
    var loading by remember { mutableStateOf(false) }
    var accessToken by remember { mutableStateOf<String?>(null) }
    var snapshot by remember { mutableStateOf<YouTubeAccountSnapshot?>(null) }
    var selectedPlaylist by remember { mutableStateOf<YouTubePlaylistSummary?>(null) }
    var playlistVideos by remember { mutableStateOf<List<YouTubePlaylistVideo>>(emptyList()) }
    var videoIdDraft by remember { mutableStateOf("") }
    var newPlaylistTitle by remember { mutableStateOf("") }
    var showCreatePlaylist by remember { mutableStateOf(false) }
    var playlistToDelete by remember { mutableStateOf<YouTubePlaylistSummary?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    fun refreshAccount(token: String, expectedUid: String = signedInUid.orEmpty()) {
        scope.launch {
            loading = true
            errorMessage = null
            try {
                val loadedAccount = YouTubeAccountClient.loadAccount(token)
                if (!isCurrentYouTubeAccount(expectedUid)) return@launch
                snapshot = loadedAccount
                YouTubeAccountClient.saveRecommendationProfile(context, loadedAccount, expectedUid)
                YouTubeAccountSession.notifyProfileUpdated()
                val selectedId = selectedPlaylist?.id
                if (selectedId != null) {
                    val matchingPlaylist = loadedAccount.playlists.firstOrNull { it.id == selectedId }
                    selectedPlaylist = matchingPlaylist
                    if (matchingPlaylist != null) {
                        val loadedVideos = YouTubeAccountClient.loadPlaylistVideos(token, selectedId)
                        if (!isCurrentYouTubeAccount(expectedUid)) return@launch
                        playlistVideos = loadedVideos
                    } else {
                        playlistVideos = emptyList()
                    }
                }
            } catch (error: Exception) {
                if (isCurrentYouTubeAccount(expectedUid)) {
                    errorMessage = error.localizedMessage ?: "Unable to load YouTube account data."
                }
            } finally {
                if (isCurrentYouTubeAccount(expectedUid)) loading = false
            }
        }
    }

    fun selectPlaylist(playlist: YouTubePlaylistSummary) {
        val token = accessToken ?: return
        val expectedUid = signedInUid.orEmpty()
        selectedPlaylist = playlist
        scope.launch {
            loading = true
            errorMessage = null
            try {
                val loadedVideos = YouTubeAccountClient.loadPlaylistVideos(token, playlist.id)
                if (!isCurrentYouTubeAccount(expectedUid)) return@launch
                playlistVideos = loadedVideos
            } catch (error: Exception) {
                if (isCurrentYouTubeAccount(expectedUid)) {
                    errorMessage = error.localizedMessage ?: "Unable to load this playlist."
                }
            } finally {
                if (isCurrentYouTubeAccount(expectedUid)) loading = false
            }
        }
    }

    fun acceptYouTubeAuthorization(token: String?, grantedScopes: List<String>, expectedUid: String = signedInUid.orEmpty()) {
        if (FirebaseAuth.getInstance().currentUser?.uid.orEmpty() != expectedUid) return
        val requiredScopes = setOf(
            YouTubeAccountClient.READ_ONLY_SCOPE,
            YouTubeAccountClient.YOUTUBE_WRITE_SCOPE
        )
        val missingScopes = requiredScopes - grantedScopes.toSet()
        if (token.isNullOrBlank()) {
            accessToken = null
            YouTubeAccountSession.updateAccessToken(null)
            YouTubeAccountClient.clearRecommendationProfile(context, expectedUid)
            loading = false
            errorMessage = "Google did not return a YouTube access token. Try connecting again."
            return
        }
        if (missingScopes.isNotEmpty()) {
            mobsterAccountPreferences(context, "mobster_youtube_recommendations")
                .edit().putBoolean("connected", false).apply()
            accessToken = null
            YouTubeAccountSession.updateAccessToken(null)
            snapshot = null
            loading = false
            val missingLabels = missingScopes.joinToString { scope ->
                if (scope == YouTubeAccountClient.READ_ONLY_SCOPE) "YouTube read access" else "YouTube subscriptions, ratings and playlist editing access"
            }
            errorMessage = "Google did not grant $missingLabels. Mobster cannot continue until you approve the requested YouTube permissions. Reconnect and review the consent screen."
            return
        }
        // Persist only the authorization state. Access tokens stay in memory;
        // Google Play services can silently issue a fresh token on the next launch.
        mobsterAccountPreferences(context, "mobster_youtube_recommendations")
            .edit().putBoolean("connected", true).apply()
        accessToken = token
        YouTubeAccountSession.updateAccessToken(token)
        refreshAccount(token, expectedUid)
    }

    LaunchedEffect(signedInUid) {
        val expectedUid = signedInUid.orEmpty()
        accessToken = null
        YouTubeAccountSession.updateAccessToken(null)
        snapshot = null
        selectedPlaylist = null
        playlistVideos = emptyList()
        videoIdDraft = ""
        showCreatePlaylist = false
        playlistToDelete = null
        loading = false
        errorMessage = null
        val prefs = mobsterAccountPreferences(context, "mobster_youtube_recommendations")
        if (prefs.getBoolean("connected", false)) {
            loading = true
            val request = AuthorizationRequest.builder()
                .setRequestedScopes(listOf(
                    Scope(YouTubeAccountClient.READ_ONLY_SCOPE),
                    Scope(YouTubeAccountClient.YOUTUBE_WRITE_SCOPE)
                ))
                .build()
            val host = activity
            if (host != null) {
                Identity.getAuthorizationClient(host).authorize(request)
                    .addOnSuccessListener { authorization ->
                        if (!isCurrentYouTubeAccount(expectedUid)) return@addOnSuccessListener
                        if (authorization.hasResolution()) {
                            loading = false
                            errorMessage = "Your YouTube permission needs attention. Tap Reconnect to continue."
                        } else {
                            acceptYouTubeAuthorization(authorization.accessToken, authorization.grantedScopes, expectedUid)
                        }
                    }
                    .addOnFailureListener { error ->
                        if (!isCurrentYouTubeAccount(expectedUid)) return@addOnFailureListener
                        loading = false
                        errorMessage = error.localizedMessage ?: "Couldn't restore the YouTube connection. Tap Reconnect."
                    }
            } else {
                loading = false
            }
        }
    }

    val authorizationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        try {
            val authorization = Identity.getAuthorizationClient(context)
                .getAuthorizationResultFromIntent(requireNotNull(result.data) { "Google authorization returned no result." })
            acceptYouTubeAuthorization(authorization.accessToken, authorization.grantedScopes, authorizationUid ?: signedInUid.orEmpty())
        } catch (error: Exception) {
            loading = false
            errorMessage = error.localizedMessage ?: "YouTube authorization was not completed."
        }
    }

    fun connectYouTube() {
        authorizationUid = signedInUid.orEmpty()
        val expectedUid = authorizationUid.orEmpty()
        val host = activity
        if (host == null) {
            errorMessage = "YouTube authorization is unavailable from this screen."
            return
        }
        loading = true
        errorMessage = null
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(
                Scope(YouTubeAccountClient.READ_ONLY_SCOPE),
                Scope(YouTubeAccountClient.YOUTUBE_WRITE_SCOPE)
            ))
            .build()
        Identity.getAuthorizationClient(host).authorize(request)
            .addOnSuccessListener { authorization ->
                if (!isCurrentYouTubeAccount(expectedUid)) return@addOnSuccessListener
                if (authorization.hasResolution()) {
                    val pendingIntent = authorization.pendingIntent
                    if (pendingIntent == null) {
                        loading = false
                        errorMessage = "Google did not provide an authorization prompt."
                    } else {
                        authorizationLauncher.launch(
                            IntentSenderRequest.Builder(pendingIntent.intentSender).build()
                        )
                    }
                } else {
                    val token = authorization.accessToken
                    if (token.isNullOrBlank()) {
                        loading = false
                        errorMessage = "Google did not return a YouTube access token."
                    } else {
                        acceptYouTubeAuthorization(token, authorization.grantedScopes, expectedUid)
                    }
                }
            }
            .addOnFailureListener { error ->
                if (!isCurrentYouTubeAccount(expectedUid)) return@addOnFailureListener
                loading = false
                errorMessage = error.localizedMessage ?: "Could not start YouTube authorization."
            }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(MobsterCorners.panel),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Outlined.SmartDisplay, null, tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f)) {
                    Text("YouTube account", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (snapshot == null) "Connect YouTube to subscribe, like and manage your playlists"
                        else "Connected • Subscriptions, likes and playlists",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Button(
                onClick = { connectYouTube() },
                enabled = !loading,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (loading) {
                    CircularProgressIndicator(Modifier.size(17.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(9.dp))
                }
                Text(if (loading) "Restoring YouTube…" else if (snapshot == null) "Connect / Reconnect YouTube" else "Refresh library")
            }
            errorMessage?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            Text(
                "YouTube does not provide Mobster access to its private Watch Later or personal watch/search history APIs. The Watch Later and history sections below are Mobster's own library; YouTube playlists, subscriptions and liked videos are loaded separately when connected.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            snapshot?.let { account ->
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(account.channelTitle, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    "${account.subscriberCount} subscribers • ${account.videoCount} videos • ${account.viewCount} views",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Your playlists (${account.playlists.size})", modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = { showCreatePlaylist = true }, enabled = !loading) {
                        Icon(Icons.Outlined.Add, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Create")
                    }
                }
                if (account.playlists.isEmpty()) {
                    Text("No playlists yet. Create one to get started.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    account.playlists.forEach { playlist ->
                        Surface(
                            modifier = Modifier.fillMaxWidth().clickable(enabled = !loading) { selectPlaylist(playlist) },
                            color = if (selectedPlaylist?.id == playlist.id) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                            shape = RoundedCornerShape(MobsterCorners.control)
                        ) {
                            Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Outlined.PlaylistPlay, null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(8.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(playlist.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                                    Text("${playlist.videoCount} videos", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                IconButton(onClick = { playlistToDelete = playlist }, enabled = !loading) {
                                    Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete ${playlist.title}")
                                }
                            }
                        }
                    }
                }

                selectedPlaylist?.let { playlist ->
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(playlist.title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        IconButton(onClick = {
                            selectedPlaylist = null
                            playlistVideos = emptyList()
                        }) { Icon(Icons.Outlined.Close, contentDescription = "Close playlist") }
                    }
                    OutlinedTextField(
                        value = videoIdDraft,
                        onValueChange = { videoIdDraft = it.take(300) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("YouTube video link or ID") },
                        placeholder = { Text("Paste a YouTube URL or video ID") }
                    )
                    Button(
                        onClick = {
                            val token = accessToken ?: return@Button
                            val expectedUid = signedInUid.orEmpty()
                            val requestedVideoId = videoIdDraft
                            scope.launch {
                                loading = true
                                errorMessage = null
                                try {
                                    YouTubeAccountClient.addVideoToPlaylist(token, playlist.id, requestedVideoId)
                                    if (!isCurrentYouTubeAccount(expectedUid)) return@launch
                                    val updatedVideos = YouTubeAccountClient.loadPlaylistVideos(token, playlist.id)
                                    if (!isCurrentYouTubeAccount(expectedUid)) return@launch
                                    val updatedAccount = YouTubeAccountClient.loadAccount(token)
                                    if (!isCurrentYouTubeAccount(expectedUid)) return@launch
                                    videoIdDraft = ""
                                    playlistVideos = updatedVideos
                                    snapshot = updatedAccount
                                    selectedPlaylist = updatedAccount.playlists.firstOrNull { it.id == playlist.id }
                                } catch (error: Exception) {
                                    if (isCurrentYouTubeAccount(expectedUid)) {
                                        errorMessage = error.localizedMessage ?: "Could not add this video."
                                    }
                                } finally {
                                    if (isCurrentYouTubeAccount(expectedUid)) loading = false
                                }
                            }
                        },
                        enabled = !loading && videoIdDraft.isNotBlank(),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Outlined.Add, null)
                        Spacer(Modifier.width(8.dp))
                        Text("Add video to playlist")
                    }
                    if (playlistVideos.isEmpty()) {
                        Text(if (loading) "Loading playlist…" else "This playlist is empty.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        playlistVideos.forEach { video ->
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Outlined.PlayCircleOutline, null, tint = MaterialTheme.colorScheme.primary)
                                Column(
                                    Modifier.weight(1f).clickable {
                                        context.startActivity(Intent(context, BrowserActivity::class.java)
                                            .putExtra(BrowserActivity.EXTRA_START_URL, "https://www.youtube.com/watch?v=${video.videoId}"))
                                    }
                                ) {
                                    Text(video.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                                    Text(video.channelTitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                IconButton(onClick = {
                                    val token = accessToken ?: return@IconButton
                                    val expectedUid = signedInUid.orEmpty()
                                    scope.launch {
                                        loading = true
                                        errorMessage = null
                                        try {
                                            YouTubeAccountClient.removeVideoFromPlaylist(token, video.playlistItemId)
                                            if (!isCurrentYouTubeAccount(expectedUid)) return@launch
                                            val updatedVideos = YouTubeAccountClient.loadPlaylistVideos(token, playlist.id)
                                            if (!isCurrentYouTubeAccount(expectedUid)) return@launch
                                            val updatedAccount = YouTubeAccountClient.loadAccount(token)
                                            if (!isCurrentYouTubeAccount(expectedUid)) return@launch
                                            playlistVideos = updatedVideos
                                            snapshot = updatedAccount
                                            selectedPlaylist = updatedAccount.playlists.firstOrNull { it.id == playlist.id }
                                        } catch (error: Exception) {
                                            if (isCurrentYouTubeAccount(expectedUid)) {
                                                errorMessage = error.localizedMessage ?: "Could not remove this video."
                                            }
                                        } finally {
                                            if (isCurrentYouTubeAccount(expectedUid)) loading = false
                                        }
                                    }
                                }, enabled = !loading) {
                                    Icon(Icons.Outlined.RemoveCircleOutline, contentDescription = "Remove video")
                                }
                            }
                        }
                    }
                }

                Text("Subscriptions (${account.subscriptions.size})", fontWeight = FontWeight.SemiBold)
                account.subscriptions.forEach { channel ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Subscriptions, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text(channel.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Text("Liked videos (${account.likedVideos.size})", fontWeight = FontWeight.SemiBold)
                account.likedVideos.forEach { video ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.ThumbUp, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text(video.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(video.channelTitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                Text(
                    "Your YouTube likes and subscribed channels now tune recommendations in both Mobster Home and Shorts, including videos found on other platforms. This preference profile stays on this device; Google does not expose private YouTube watch/search history or Watch Later through the supported API.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(
                    onClick = {
                        val expectedUid = signedInUid.orEmpty()
                        loading = true
                        val revokeRequest = RevokeAccessRequest.builder()
                            .setScopes(listOf(
                                Scope(YouTubeAccountClient.READ_ONLY_SCOPE),
                                Scope(YouTubeAccountClient.YOUTUBE_WRITE_SCOPE)
                            ))
                            .build()
                        Identity.getAuthorizationClient(context).revokeAccess(revokeRequest)
                            .addOnSuccessListener {
                                if (!isCurrentYouTubeAccount(expectedUid)) return@addOnSuccessListener
                                mobsterAccountPreferences(context, "mobster_youtube_recommendations")
                                    .edit().putBoolean("connected", false).apply()
                                accessToken = null
                                YouTubeAccountSession.updateAccessToken(null)
                                YouTubeAccountClient.clearRecommendationProfile(context, expectedUid)
                                snapshot = null
                                selectedPlaylist = null
                                playlistVideos = emptyList()
                                errorMessage = null
                                loading = false
                            }
                            .addOnFailureListener { error ->
                                if (!isCurrentYouTubeAccount(expectedUid)) return@addOnFailureListener
                                loading = false
                                errorMessage = error.localizedMessage ?: "Could not disconnect YouTube."
                            }
                    },
                    enabled = !loading,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Disconnect YouTube account") }
            } ?: Text(
                "Connect with Google's YouTube permission to view your channel, playlists, subscriptions and liked videos, and to manage your playlists. Mobster does not store your Google password or OAuth access token.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    if (showCreatePlaylist) {
        AlertDialog(
            onDismissRequest = { showCreatePlaylist = false },
            title = { Text("Create YouTube playlist") },
            text = {
                OutlinedTextField(
                    value = newPlaylistTitle,
                    onValueChange = { newPlaylistTitle = it.take(150) },
                    singleLine = true,
                    label = { Text("Playlist name") }
                )
            },
            confirmButton = {
                TextButton(
                    enabled = newPlaylistTitle.isNotBlank() && !loading,
                    onClick = {
                        val token = accessToken ?: return@TextButton
                        val expectedUid = signedInUid.orEmpty()
                        val title = newPlaylistTitle.trim()
                        scope.launch {
                            loading = true
                            errorMessage = null
                            try {
                                val created = YouTubeAccountClient.createPlaylist(token, title)
                                if (!isCurrentYouTubeAccount(expectedUid)) return@launch
                                val updatedAccount = YouTubeAccountClient.loadAccount(token)
                                if (!isCurrentYouTubeAccount(expectedUid)) return@launch
                                snapshot = updatedAccount
                                newPlaylistTitle = ""
                                showCreatePlaylist = false
                                selectedPlaylist = updatedAccount.playlists.firstOrNull { it.id == created.id } ?: created
                                playlistVideos = emptyList()
                            } catch (error: Exception) {
                                if (isCurrentYouTubeAccount(expectedUid)) {
                                    errorMessage = error.localizedMessage ?: "Could not create playlist."
                                }
                            } finally {
                                if (isCurrentYouTubeAccount(expectedUid)) loading = false
                            }
                        }
                    }
                ) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { showCreatePlaylist = false }) { Text("Cancel") } }
        )
    }

    playlistToDelete?.let { playlist ->
        AlertDialog(
            onDismissRequest = { playlistToDelete = null },
            title = { Text("Delete playlist?") },
            text = { Text("'${playlist.title}' will be deleted from your YouTube account. This cannot be undone.") },
            confirmButton = {
                TextButton(
                    enabled = !loading,
                    onClick = {
                        val token = accessToken ?: return@TextButton
                        val expectedUid = signedInUid.orEmpty()
                        scope.launch {
                            loading = true
                            errorMessage = null
                            try {
                                YouTubeAccountClient.deletePlaylist(token, playlist.id)
                                if (!isCurrentYouTubeAccount(expectedUid)) return@launch
                                val updatedAccount = YouTubeAccountClient.loadAccount(token)
                                if (!isCurrentYouTubeAccount(expectedUid)) return@launch
                                if (selectedPlaylist?.id == playlist.id) {
                                    selectedPlaylist = null
                                    playlistVideos = emptyList()
                                }
                                playlistToDelete = null
                                snapshot = updatedAccount
                            } catch (error: Exception) {
                                if (isCurrentYouTubeAccount(expectedUid)) {
                                    errorMessage = error.localizedMessage ?: "Could not delete playlist."
                                }
                            } finally {
                                if (isCurrentYouTubeAccount(expectedUid)) loading = false
                            }
                        }
                    }
                ) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { playlistToDelete = null }) { Text("Cancel") } }
        )
    }
}


/** Decode profile images at avatar size to avoid retaining full-resolution uploads in memory. */
private fun decodeMobsterProfilePicture(
    bytes: ByteArray,
    maxDimension: Int = 512
): androidx.compose.ui.graphics.ImageBitmap? {
    if (bytes.isEmpty()) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sampleSize = 1
    while (bounds.outWidth / sampleSize > maxDimension || bounds.outHeight / sampleSize > maxDimension) {
        sampleSize *= 2
    }
    val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
}



private object MobsterAvatarImageCache {
    private val cache = object : LruCache<String, androidx.compose.ui.graphics.ImageBitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: androidx.compose.ui.graphics.ImageBitmap): Int =
            (value.width.toLong() * value.height.toLong() * 4L)
                .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
    private val loadLocks = ConcurrentHashMap<String, Mutex>()

    fun get(key: String) = cache.get(key)

    fun clearForAccountChange() {
        cache.evictAll()
    }

    suspend fun getOrLoad(
        key: String,
        loader: suspend () -> androidx.compose.ui.graphics.ImageBitmap?
    ): androidx.compose.ui.graphics.ImageBitmap? {
        cache.get(key)?.let { return it }
        val lock = loadLocks[key] ?: Mutex().let { created -> loadLocks.putIfAbsent(key, created) ?: created }
        return lock.withLock {
            cache.get(key)?.let { return@withLock it }
            val loaded = loader()
            if (loaded != null) cache.put(key, loaded)
            loaded
        }
    }
}

@Composable
private fun MobsterProfileAvatar(
    photoPath: String,
    displayName: String,
    viewerUid: String,
    allowPhoto: Boolean = true,
    size: androidx.compose.ui.unit.Dp = 40.dp
) {
    val cacheKey = "$viewerUid|$photoPath"
    var image by remember(cacheKey, allowPhoto) {
        mutableStateOf(if (allowPhoto) MobsterAvatarImageCache.get(cacheKey) else null)
    }
    LaunchedEffect(cacheKey, allowPhoto) {
        image = null
        if (!allowPhoto || photoPath.isBlank()) return@LaunchedEffect
        try {
            image = MobsterAvatarImageCache.getOrLoad(cacheKey) {
                val bytes = withContext(Dispatchers.IO) {
                    MobsterProfilePictureStorage.loadBytes(photoPath)
                }
                withContext(Dispatchers.Default) { decodeMobsterProfilePicture(bytes, maxDimension = 128) }
            }
        } catch (cancelled: java.util.concurrent.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            image = null
        }
    }
    Surface(
        modifier = Modifier.size(size),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer
    ) {
        if (image != null) {
            Image(
                bitmap = image!!,
                contentDescription = "$displayName profile picture",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        } else {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    displayName.trim().firstOrNull()?.uppercase() ?: "M",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
        }
    }
}

@Composable
private fun MobsterPostComments(postId: String, initialCount: Long = 0L, viewerUid: String? = null) {
    val scope = rememberCoroutineScope()
    var expanded by remember(postId, viewerUid) { mutableStateOf(false) }
    var comments by remember(postId, viewerUid) { mutableStateOf<List<MobsterPostComment>>(emptyList()) }
    var cursor by remember(postId, viewerUid) { mutableStateOf<String?>(null) }
    var draft by remember(postId, viewerUid) { mutableStateOf("") }
    var pendingCommentId by remember(postId, viewerUid) { mutableStateOf<String?>(null) }
    var pendingCommentText by remember(postId, viewerUid) { mutableStateOf<String?>(null) }
    var count by remember(postId, viewerUid) { mutableStateOf(initialCount.coerceAtLeast(0L)) }
    var loading by remember(postId, viewerUid) { mutableStateOf(false) }
    var sending by remember(postId, viewerUid) { mutableStateOf(false) }
    var error by remember(postId, viewerUid) { mutableStateOf<String?>(null) }

    val loadComments: (Boolean) -> Unit = { more ->
        val requestUid = viewerUid
        if (requestUid != null && FirebaseAuth.getInstance().currentUser?.uid == requestUid &&
            !loading && (more.not() || cursor != null)) scope.launch {
            loading = true
            error = null
            try {
                val page = MobsterApi.postComments(
                    postId, if (more) cursor else null, expectedUid = requestUid
                )
                if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                    comments = if (more) comments + page.comments else page.comments
                    cursor = page.nextCursor
                }
            } catch (exception: Exception) {
                if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                    error = exception.localizedMessage ?: "Could not load comments."
                }
            } finally {
                if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) loading = false
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TextButton(onClick = {
            if (expanded) expanded = false
            else {
                expanded = true
                loadComments(false)
            }
        }, modifier = Modifier.align(Alignment.Start)) {
            Text("Comments · $count")
        }
        if (expanded) {
            OutlinedTextField(
                value = draft,
                onValueChange = {
                    if (pendingCommentText != null && it.trim() != pendingCommentText) {
                        pendingCommentId = null
                        pendingCommentText = null
                    }
                    draft = it.take(1000)
                },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Write a comment…") },
                minLines = 1,
                maxLines = 4
            )
            Button(
                onClick = {
                    val requestUid = viewerUid ?: return@Button
                    if (!sending && draft.isNotBlank()) scope.launch {
                        if (FirebaseAuth.getInstance().currentUser?.uid != requestUid) return@launch
                        sending = true
                        error = null
                        try {
                            val submittedText = draft.trim()
                            val requestId = pendingCommentId ?: UUID.randomUUID().toString().also {
                                pendingCommentId = it
                                pendingCommentText = submittedText
                            }
                            MobsterApi.createPostComment(postId, submittedText, requestId, requestUid)
                            if (FirebaseAuth.getInstance().currentUser?.uid != requestUid) return@launch
                            pendingCommentId = null
                            pendingCommentText = null
                            draft = ""
                            count += 1L
                            loading = true
                            try {
                                val page = MobsterApi.postComments(postId, expectedUid = requestUid)
                                if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                                    comments = page.comments
                                    cursor = page.nextCursor
                                }
                            } catch (refreshError: Exception) {
                                if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                                    error = refreshError.localizedMessage ?: "Comment posted, but the list could not refresh."
                                }
                            } finally {
                                if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) loading = false
                            }
                        } catch (exception: Exception) {
                            if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                                error = exception.localizedMessage ?: "Could not publish comment."
                            }
                        } finally {
                            if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) sending = false
                        }
                    }
                },
                enabled = !sending && !loading && draft.isNotBlank()
            ) { Text(if (sending) "Posting…" else "Comment") }
            if (comments.isEmpty() && !loading) {
                Text("No visible comments yet.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            comments.forEach { comment ->
                Column(
                    modifier = Modifier.fillMaxWidth().padding(start = MobsterSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            comment.authorDisplayName.ifBlank { "Mobster" },
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (comment.canDelete) {
                            TextButton(onClick = {
                                val requestUid = viewerUid ?: return@TextButton
                                scope.launch {
                                    if (FirebaseAuth.getInstance().currentUser?.uid != requestUid) return@launch
                                    try {
                                        MobsterApi.deletePostComment(postId, comment.commentId, requestUid)
                                        if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                                            comments = comments.filterNot { it.commentId == comment.commentId }
                                            count = (count - 1L).coerceAtLeast(0L)
                                        }
                                    } catch (exception: Exception) {
                                        if (FirebaseAuth.getInstance().currentUser?.uid == requestUid) {
                                            error = exception.localizedMessage ?: "Could not delete comment."
                                        }
                                    }
                                }
                            }) { Text("Delete") }
                        }
                    }
                    Text(comment.text, style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (loading) {
                Text("Loading comments…", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (cursor != null && !loading) {
                TextButton(onClick = { loadComments(true) }) { Text("Load older comments") }
            }
            error?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
fun MobsterPostAudioPlayer(postId: String, viewerUid: String?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var player by remember(postId, viewerUid) { mutableStateOf<ExoPlayer?>(null) }
    var loading by remember(postId, viewerUid) { mutableStateOf(false) }
    var ready by remember(postId, viewerUid) { mutableStateOf(false) }
    var playing by remember(postId, viewerUid) { mutableStateOf(false) }
    var failed by remember(postId, viewerUid) { mutableStateOf(false) }

    DisposableEffect(player) {
        val active = player
        if (active == null) {
            onDispose { }
        } else {
            val listener = object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    ready = playbackState == Player.STATE_READY
                    loading = playbackState == Player.STATE_BUFFERING
                    if (playbackState == Player.STATE_ENDED) playing = false
                }
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    playing = isPlaying
                }
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    failed = true
                    loading = false
                }
            }
            active.addListener(listener)
            ready = active.playbackState == Player.STATE_READY
            loading = active.playbackState == Player.STATE_BUFFERING
            playing = active.isPlaying
            onDispose {
                active.removeListener(listener)
                active.release()
            }
        }
    }

    Row(verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MobsterSpacing.sm)) {
        Button(
            onClick = {
                val active = player
                if (active != null) {
                    if (active.isPlaying) active.pause()
                    else {
                        if (active.playbackState == Player.STATE_ENDED) active.seekTo(0)
                        active.play()
                    }
                } else if (!loading && !failed) {
                    scope.launch {
                        loading = true
                        try {
                            val requestUid = viewerUid ?: throw IllegalStateException("Sign in to listen to this post.")
                            val url = MobsterApi.postAudioUrl(postId, expectedUid = requestUid)
                            if (FirebaseAuth.getInstance().currentUser?.uid != requestUid) return@launch
                            val created = ExoPlayer.Builder(context).build()
                            player = created
                            created.setMediaItem(MediaItem.fromUri(url))
                            created.prepare()
                            created.playWhenReady = true
                        } catch (_: Exception) {
                            loading = false
                            failed = true
                        }
                    }
                }
            },
            enabled = !failed && (!loading || player != null)
        ) {
            Text(if (playing) "Pause audio" else if (loading) "Loading…" else "Play audio")
        }
        Text(
            when {
                failed -> "Audio unavailable"
                loading -> "Loading audio…"
                ready -> "Audio ready"
                player != null -> "Preparing audio…"
                else -> "Tap to listen"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}


@Composable
private fun MobsterDiscoverUsersScreen(
    onBack: () -> Unit,
    onOpenProfile: (String) -> Unit
) {
    val auth = remember { FirebaseAuth.getInstance() }
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var users by remember { mutableStateOf<List<MobsterDiscoverableUser>>(emptyList()) }
    var nextCursor by remember { mutableStateOf<String?>(null) }
    var searching by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var hasSearched by remember { mutableStateOf(false) }
    var searchedQuery by remember { mutableStateOf("") }
    var requestGeneration by remember { mutableIntStateOf(0) }
    val uid = auth.currentUser?.uid

    fun runSearch(cursor: String? = null) {
        if (uid == null) {
            error = "Sign in to discover people."
            return
        }
        val clean = (if (cursor == null) query else searchedQuery).trim().removePrefix("@")
        if (!clean.matches(Regex("[A-Za-z0-9_]{2,20}"))) {
            error = "Enter at least two letters, numbers or underscores."
            return
        }
        if (cursor == null) requestGeneration += 1
        val generation = requestGeneration
        scope.launch {
            if (cursor == null) searching = true else loadingMore = true
            error = null
            try {
                val page = MobsterApi.discoverUsers(clean, cursor, expectedUid = uid)
                if (generation == requestGeneration && auth.currentUser?.uid == uid) {
                    if (cursor == null) searchedQuery = clean
                    users = if (cursor == null) page.users else (users + page.users).distinctBy { it.username }
                    nextCursor = page.nextCursor
                    hasSearched = true
                }
            } catch (failure: Exception) {
                if (generation == requestGeneration && auth.currentUser?.uid == uid) {
                    error = failure.localizedMessage ?: "People search is unavailable right now."
                }
            } finally {
                if (generation == requestGeneration) {
                    searching = false
                    loadingMore = false
                }
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = MobsterSpacing.md, vertical = MobsterSpacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.Outlined.ArrowBack, contentDescription = "Back")
            }
            Text("Find people", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = MobsterSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MobsterSpacing.xs)
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = {
                    query = it.take(21)
                    error = null
                    if (it.trim().removePrefix("@") != searchedQuery) {
                        requestGeneration += 1
                        searching = false
                        loadingMore = false
                        users = emptyList()
                        nextCursor = null
                        hasSearched = false
                    }
                },
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text("Username") },
                placeholder = { Text("Search by username") },
                leadingIcon = { Icon(Icons.Outlined.AlternateEmail, contentDescription = null) }
            )
            Button(onClick = { runSearch() }, enabled = !searching && query.trim().length >= 2) {
                if (searching) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Outlined.Search, contentDescription = "Search")
                }
            }
        }
        Text(
            "Only accounts that chose to be discoverable appear. Search uses usernames, not contacts or email addresses.",
            Modifier.fillMaxWidth().padding(horizontal = MobsterSpacing.md, vertical = MobsterSpacing.xs),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (error != null) {
            Text(error!!, Modifier.padding(horizontal = MobsterSpacing.md, vertical = MobsterSpacing.xs),
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        if (hasSearched && users.isEmpty() && !searching) {
            Column(
                Modifier.fillMaxWidth().padding(MobsterSpacing.xl),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(MobsterSpacing.sm)
            ) {
                Text(
                    if (nextCursor != null) "No visible accounts on this page."
                    else "No discoverable accounts found.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (nextCursor != null) {
                    OutlinedButton(onClick = { runSearch(nextCursor) }, enabled = !loadingMore) {
                        if (loadingMore) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        else Text("Search more")
                    }
                }
            }
        } else if (!hasSearched) {
            Box(Modifier.fillMaxSize().padding(MobsterSpacing.xl), contentAlignment = Alignment.Center) {
                Text("Search a username to find people on Mobster.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = MobsterSpacing.md, vertical = MobsterSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(MobsterSpacing.xs)
            ) {
                items(users, key = { it.username }) { person ->
                    var actionBusy by remember(person.username) { mutableStateOf(false) }
                    var relationship by remember(person.username, person.relationship) {
                        mutableStateOf(person.relationship)
                    }
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(MobsterCorners.control),
                        color = MaterialTheme.colorScheme.surfaceContainerLow
                    ) {
                        Row(
                            Modifier.fillMaxWidth().clickable { onOpenProfile(person.username) }
                                .padding(MobsterSpacing.md),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MobsterSpacing.sm)
                        ) {
                            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer,
                                modifier = Modifier.size(42.dp)) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        (person.displayName.ifBlank { person.username }).firstOrNull()?.uppercase() ?: "?",
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer
                                    )
                                }
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(person.displayName.ifBlank { person.username },
                                    fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("@${person.username}" + if (person.visibility == "private") " · Private" else "",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            val actionLabel = when (relationship) {
                                "following" -> "Following"
                                "requested" -> "Requested"
                                else -> "Follow"
                            }
                            OutlinedButton(
                                onClick = {
                                    if (!actionBusy) scope.launch {
                                        actionBusy = true
                                        try {
                                            val shouldFollow = relationship == "none"
                                            relationship = MobsterApi.follow(person.username, shouldFollow, expectedUid = uid)
                                            val index = users.indexOfFirst { it.username == person.username }
                                            if (index >= 0) users = users.toMutableList().also {
                                                it[index] = it[index].copy(relationship = relationship)
                                            }
                                        } catch (failure: Exception) {
                                            error = failure.localizedMessage ?: "The follow action failed."
                                        } finally {
                                            actionBusy = false
                                        }
                                    }
                                },
                                enabled = !actionBusy,
                                contentPadding = PaddingValues(horizontal = MobsterSpacing.sm, vertical = MobsterSpacing.xs)
                            ) {
                                if (actionBusy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                else Text(actionLabel)
                            }
                        }
                    }
                }
                if (nextCursor != null) {
                    item {
                        OutlinedButton(
                            onClick = { runSearch(nextCursor) },
                            enabled = !loadingMore,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (loadingMore) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            else Text("Load more")
                        }
                    }
                }
            }
        }
    }
}



@Composable
private fun MobsterContactEmailSection(expectedUid: String?) {
    val auth = remember { FirebaseAuth.getInstance() }
    val scope = rememberCoroutineScope()
    var maskedEmail by remember(expectedUid) { mutableStateOf("") }
    var verified by remember(expectedUid) { mutableStateOf(false) }
    var draft by remember(expectedUid) { mutableStateOf(auth.currentUser?.email?.takeUnless { it.endsWith("@auth.mobster.app", ignoreCase = true) }.orEmpty()) }
    var pending by remember(expectedUid) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var resendUntil by remember { mutableLongStateOf(0L) }
    var resendSeconds by remember { mutableIntStateOf(0) }

    LaunchedEffect(resendUntil) {
        while (resendUntil > System.currentTimeMillis()) {
            resendSeconds = ((resendUntil - System.currentTimeMillis() + 999) / 1000).toInt()
            delay(1000)
        }
        resendSeconds = 0
    }

    LaunchedEffect(expectedUid) {
        val uid = expectedUid ?: return@LaunchedEffect
        runCatching {
            MobsterApi.contactEmail(expectedUid = uid)
        }.onSuccess { result ->
            if (FirebaseAuth.getInstance().currentUser?.uid == uid) {
                maskedEmail = result.first
                verified = result.second
            }
        }.onFailure { failure ->
            if (FirebaseAuth.getInstance().currentUser?.uid == uid) {
                message = failure.localizedMessage ?: "Contact email status could not be loaded."
            }
        }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().padding(MobsterSpacing.md),
            verticalArrangement = Arrangement.spacedBy(MobsterSpacing.sm)
        ) {
            Text("Private contact email", style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold)
            Text(
                when {
                    verified -> "Verified email: $maskedEmail"
                    pending -> "Verification is pending. Check your inbox, then confirm below."
                    else -> "Add a verified email for account security and Firebase multi-factor authentication."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it.take(254); message = null },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Contact email") },
                placeholder = { Text("you@example.com") },
                enabled = !busy
            )
            if (pending) {
                Button(
                    onClick = {
                        val uid = expectedUid ?: return@Button
                        scope.launch {
                            busy = true
                            message = null
                            try {
                                val user = auth.currentUser
                                    ?: throw IllegalStateException("Sign in again to verify your email.")
                                if (user.uid != uid) throw IllegalStateException("The active account changed. Retry this action.")
                                user.reload().await()
                                val refreshed = auth.currentUser
                                    ?: throw IllegalStateException("Your account session expired.")
                                if (!refreshed.isEmailVerified ||
                                    !refreshed.email.equals(draft.trim(), ignoreCase = true)) {
                                    throw IllegalStateException("The new email is not verified yet. Open the verification message first.")
                                }
                                refreshed.getIdToken(true).await()
                                MobsterApi.bindVerifiedContactEmail(expectedUid = uid)
                                val result = MobsterApi.contactEmail(expectedUid = uid)
                                maskedEmail = result.first
                                verified = result.second
                                pending = false
                                message = "Your contact email is verified."
                            } catch (failure: Exception) {
                                message = failure.localizedMessage ?: "Email verification could not be confirmed."
                            } finally { busy = false }
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("I've verified my email") }
                TextButton(
                    onClick = {
                        val uid = expectedUid ?: return@TextButton
                        scope.launch {
                            busy = true
                            message = null
                            try {
                                val user = auth.currentUser
                                    ?: throw IllegalStateException("Sign in again to resend verification.")
                                if (user.uid != uid) throw IllegalStateException("The active account changed. Retry this action.")
                                user.verifyBeforeUpdateEmail(draft.trim()).await()
                                resendUntil = System.currentTimeMillis() + 60_000L
                                message = "A new verification email has been sent."
                            } catch (failure: Exception) {
                                message = failure.localizedMessage ?: "Could not resend the verification email."
                            } finally { busy = false }
                        }
                    },
                    enabled = !busy && resendSeconds == 0
                ) {
                    Text(if (resendSeconds > 0) "Resend in ${resendSeconds}s" else "Resend verification email")
                }
            } else {
                Button(
                    onClick = {
                        val uid = expectedUid ?: return@Button
                        val email = draft.trim()
                        if (!email.matches(Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$"))) {
                            message = "Enter a valid email address."
                            return@Button
                        }
                        scope.launch {
                            busy = true
                            message = null
                            try {
                                val user = auth.currentUser
                                    ?: throw IllegalStateException("Sign in again to update your email.")
                                if (user.uid != uid) throw IllegalStateException("The active account changed. Retry this action.")
                                if (user.isEmailVerified && user.email.equals(email, ignoreCase = true)) {
                                    user.getIdToken(true).await()
                                    MobsterApi.bindVerifiedContactEmail(expectedUid = uid)
                                    val result = MobsterApi.contactEmail(expectedUid = uid)
                                    maskedEmail = result.first
                                    verified = result.second
                                    message = "Your verified email is now saved as your private contact email."
                                } else {
                                    user.verifyBeforeUpdateEmail(email).await()
                                    resendUntil = System.currentTimeMillis() + 60_000L
                                    pending = true
                                    message = "Verification email sent. Your current email remains active until you verify the replacement."
                                }
                            } catch (failure: Exception) {
                                message = failure.localizedMessage ?: "Could not send the verification email."
                            } finally { busy = false }
                        }
                    },
                    enabled = !busy && expectedUid != null,
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (verified) "Change contact email" else if (auth.currentUser?.isEmailVerified == true && auth.currentUser?.email.equals(draft.trim(), ignoreCase = true)) "Use this verified email" else "Send verification email") }
            }
            message?.let { Text(it, style = MaterialTheme.typography.bodySmall,
                color = if (it.contains("verified", ignoreCase = true) && !it.contains("not verified", ignoreCase = true))
                    MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error) }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}



@Composable
private fun MobsterUsernameCredentialSection(expectedUid: String?, username: String) {
    val auth = remember { FirebaseAuth.getInstance() }
    val scope = rememberCoroutineScope()
    var emailVerified by remember(expectedUid) { mutableStateOf(false) }
    var enrolled by remember(expectedUid) { mutableStateOf(false) }
    var enrolledUsername by remember(expectedUid) { mutableStateOf<String?>(null) }
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(expectedUid) {
        val uid = expectedUid ?: return@LaunchedEffect
        runCatching { MobsterApi.contactEmail(expectedUid = uid) }.onSuccess { email ->
            val current = auth.currentUser
            if (current?.uid == uid) emailVerified = email.second || current.isEmailVerified
        }
        runCatching { MobsterApi.usernamePasswordStatus(expectedUid = uid) }.onSuccess { status ->
            if (FirebaseAuth.getInstance().currentUser?.uid == uid) {
                enrolled = status.first
                enrolledUsername = status.second
            }
        }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().padding(MobsterSpacing.md),
            verticalArrangement = Arrangement.spacedBy(MobsterSpacing.sm)
        ) {
            Text("Username and password sign-in", style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold)
            when {
                enrolled -> Text(
                    "Username sign-in is enabled for @${enrolledUsername ?: username}. Your password is stored as a secure server-side verifier.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                !emailVerified -> Text(
                    "Verify your private contact email first. It is required before username/password sign-in can be enabled.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                else -> {
                    Text(
                        "Enable username/password sign-in for your existing Mobster account. Your account ID and social connections stay the same.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it; message = null },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("New password (10+ characters)") },
                        visualTransformation = PasswordVisualTransformation(),
                        enabled = !busy
                    )
                    OutlinedTextField(
                        value = confirmation,
                        onValueChange = { confirmation = it; message = null },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Confirm password") },
                        visualTransformation = PasswordVisualTransformation(),
                        enabled = !busy
                    )
                    Button(
                        onClick = {
                            when {
                                username.isBlank() -> message = "Your Mobster username could not be loaded. Refresh your profile and try again."
                                password.length < 10 -> message = "Use a password with at least 10 characters."
                                password.length > 128 -> message = "Password must be 128 characters or fewer."
                                password != confirmation -> message = "Passwords do not match."
                                else -> {
                                    val uid = expectedUid ?: return@Button
                                    scope.launch {
                                        busy = true
                                        message = null
                                        try {
                                            val user = auth.currentUser
                                                ?: throw IllegalStateException("Sign in again to enable username sign-in.")
                                            if (user.uid != uid) throw IllegalStateException("The active account changed. Retry this action.")
                                            val verifiedEmail = user.email
                                                ?.takeIf { user.isEmailVerified && it.isNotBlank() }
                                                ?: throw IllegalStateException("Verify your contact email before enabling username sign-in.")
                                            user.getIdToken(true).await()
                                            MobsterApi.bindVerifiedContactEmail(expectedUid = uid)
                                            val credential = EmailAuthProvider.getCredential(verifiedEmail, password)
                                            if (user.providerData.none { it.providerId == EmailAuthProvider.PROVIDER_ID }) {
                                                try {
                                                    user.linkWithCredential(credential).await()
                                                } catch (linkFailure: Exception) {
                                                    user.updatePassword(password).await()
                                                }
                                            } else {
                                                user.updatePassword(password).await()
                                            }
                                            val credentialUser = auth.currentUser
                                                ?: throw IllegalStateException("Your account session expired. Sign in again.")
                                            credentialUser.reload().await()
                                            if (auth.currentUser?.providerData?.none { it.providerId == EmailAuthProvider.PROVIDER_ID } != false) {
                                                throw IllegalStateException("Firebase could not enable email/password sign-in. Sign in again and retry.")
                                            }
                                            auth.currentUser?.getIdToken(true)?.await()
                                            MobsterApi.enrollUsernamePassword(username, password, expectedUid = uid)
                                            enrolled = true
                                            enrolledUsername = username
                                            password = ""
                                            confirmation = ""
                                            message = "Username and password sign-in is enabled."
                                        } catch (failure: Exception) {
                                            message = failure.localizedMessage ?: "Username sign-in could not be enabled."
                                        } finally { busy = false }
                                    }
                                }
                            }
                        },
                        enabled = !busy && expectedUid != null,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Enable username sign-in") }
                }
            }
            message?.let { Text(it, style = MaterialTheme.typography.bodySmall,
                color = if (it.contains("enabled", ignoreCase = true))
                    MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error) }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}
