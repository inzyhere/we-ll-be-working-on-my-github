package com.inzyhere.universalvideoextractor

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject
import java.util.Date
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Account-owned video interactions. Firestore is the source of truth; the
 * in-memory maps are only a live UI cache and are discarded on account change.
 */
object MobsterCloudInteractions {
    private const val TAG = "MobsterCloudData"
    private const val MAX_HISTORY_ENTRIES = 500
    private const val MAX_ENGAGEMENT_EVENTS = 1000
    private val ENGAGEMENT_EVENT_TYPES = setOf(
        "impression", "watch_start", "watch_duration", "watch_complete", "replay", "search",
        "like", "unlike", "dislike", "undislike", "save", "unsave", "not_interested",
        "undo_not_interested", "swipe_away", "satisfied", "not_satisfied", "undo_satisfaction", "share_intent"
    )
    private val auth by lazy { FirebaseAuth.getInstance() }
    private val db by lazy { FirebaseFirestore.getInstance() }
    private var authListener: FirebaseAuth.AuthStateListener? = null
    private var activeUid: String? = null
    private var appContext: Context? = null
    private var savedListener: ListenerRegistration? = null
    private var likedListener: ListenerRegistration? = null
    private var dislikedListener: ListenerRegistration? = null
    private var feedbackListener: ListenerRegistration? = null
    private var historyListener: ListenerRegistration? = null
    private var creatorFollowsListener: ListenerRegistration? = null
    private var engagementListener: ListenerRegistration? = null

    private val saved = ConcurrentHashMap<String, WatchHistoryEntry>()
    private val liked = ConcurrentHashMap<String, WatchHistoryEntry>()
    private val disliked = ConcurrentHashMap<String, WatchHistoryEntry>()
    private val history = ConcurrentHashMap<String, WatchHistoryEntry>()
    private val creatorFollows = ConcurrentHashMap<String, Map<String, Any>>()
    private val engagementEvents = ConcurrentHashMap<String, JSONObject>()
    private var eventWritesSincePrune = 0
    private val feedback = ConcurrentHashMap<String, ConcurrentHashMap<String, String>>()
    private val savedState = MutableStateFlow<List<WatchHistoryEntry>>(emptyList())
    private val likedState = MutableStateFlow<List<WatchHistoryEntry>>(emptyList())
    private val dislikedState = MutableStateFlow<List<WatchHistoryEntry>>(emptyList())
    private val historyState = MutableStateFlow<List<WatchHistoryEntry>>(emptyList())
    private val creatorFollowsState = MutableStateFlow<Set<String>>(emptySet())
    private val engagementEventsReadyState = MutableStateFlow(false)
    private val creatorFollowsReadyState = MutableStateFlow(false)
    private val accountInteractionsReadyState = MutableStateFlow(false)
    private val engagementEventsRevisionState = MutableStateFlow(0)
    private val loadedInitialCollections = mutableSetOf<String>()
    private val requiredInitialCollections = setOf("saved", "liked", "disliked", "feedback", "history", "creatorFollows", "engagementEvents")

    val savedFlow: StateFlow<List<WatchHistoryEntry>> = savedState
    val likedFlow: StateFlow<List<WatchHistoryEntry>> = likedState
    val dislikedFlow: StateFlow<List<WatchHistoryEntry>> = dislikedState
    val historyFlow: StateFlow<List<WatchHistoryEntry>> = historyState
    val creatorFollowsFlow: StateFlow<Set<String>> = creatorFollowsState
    val engagementEventsRevisionFlow: StateFlow<Int> = engagementEventsRevisionState

    private fun publishSaved() { savedState.value = saved.values.sortedByDescending { it.watchedAt } }
    private fun publishLiked() { likedState.value = liked.values.sortedByDescending { it.watchedAt } }
    private fun publishDisliked() { dislikedState.value = disliked.values.sortedByDescending { it.watchedAt } }
    private fun publishHistory() { historyState.value = history.values.sortedByDescending { it.watchedAt } }
    private fun publishCreatorFollows() { creatorFollowsState.value = creatorFollows.keys.toSet() }
    private fun publishEngagementEvents() { engagementEventsRevisionState.value += 1 }
    fun engagementEventRows(): List<JSONObject> = engagementEvents.values.sortedBy { it.optLong("at") }.map { JSONObject(it.toString()) }
    fun creatorFollowKeys(): List<String> = creatorFollows.keys.toList()
    fun creatorFollowNames(): List<String> = creatorFollows.values.mapNotNull { it["creatorName"] as? String }.filter(String::isNotBlank).distinct()
    suspend fun awaitEngagementEvents(timeoutMs: Long = 4_000L) {
        if (auth.currentUser == null) return
        withTimeoutOrNull(timeoutMs) {
            engagementEventsReadyState.first { it }
            creatorFollowsReadyState.first { it }
            accountInteractionsReadyState.first { it }
        }
    }

    private fun markInitialCollectionReady(uid: String, collection: String) {
        synchronized(loadedInitialCollections) {
            if (auth.currentUser?.uid != uid) return
            loadedInitialCollections.add(collection)
            accountInteractionsReadyState.value =
                loadedInitialCollections.containsAll(requiredInitialCollections)
        }
    }

    private fun key(url: String): String = MessageDigest.getInstance("SHA-256")
        .digest(url.trim().toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    private fun validVideoUrl(url: String): Boolean =
        url.length in 1..2048 && (url.startsWith("https://") || url.startsWith("http://"))

    @Synchronized
    fun start(context: Context? = null) {
        if (context != null) appContext = context.applicationContext
        if (authListener != null) return
        // These legacy global stores predate Mobster accounts and cannot be
        // safely attributed to one UID. Do not leak them into the first account.
        // Unscoped legacy stores cannot be safely attributed to a Firebase UID.
        // Remove them instead of exposing one install's previous user's activity.
        listOf(
            "mobster_search",
            "mobster_creator_follows",
            "mobster_watch_history",
            "mobster_engagement",
            "mobster_profile",
            "mobster_youtube_recommendations",
            "mobster_watch_history_anonymous",
            "mobster_engagement_anonymous",
            "mobster_creator_follows_anonymous",
            "mobster_profile_anonymous",
            "mobster_youtube_recommendations_anonymous",
            "mobster_search_anonymous"
        ).forEach { legacyName ->
            appContext?.getSharedPreferences(legacyName, Context.MODE_PRIVATE)?.edit()?.clear()?.apply()
        }
        authListener = FirebaseAuth.AuthStateListener { firebaseAuth ->
            bindAccount(firebaseAuth.currentUser?.uid)
        }.also(auth::addAuthStateListener)
    }

    @Synchronized
    private fun bindAccount(uid: String?) {
        if (uid == activeUid) return
        savedListener?.remove()
        likedListener?.remove()
        dislikedListener?.remove()
        feedbackListener?.remove()
        historyListener?.remove()
        creatorFollowsListener?.remove()
        engagementListener?.remove()
        savedListener = null
        likedListener = null
        dislikedListener = null
        feedbackListener = null
        historyListener = null
        creatorFollowsListener = null
        engagementListener = null
        activeUid = uid
        FeedEngagement.clearAnonymousSessionEvents()
        saved.clear()
        liked.clear()
        disliked.clear()
        feedback.clear()
        history.clear()
        creatorFollows.clear()
        engagementEvents.clear()
        publishEngagementEvents()
        eventWritesSincePrune = 0
        engagementEventsReadyState.value = uid.isNullOrBlank()
        creatorFollowsReadyState.value = uid.isNullOrBlank()
        synchronized(loadedInitialCollections) { loadedInitialCollections.clear() }
        accountInteractionsReadyState.value = uid.isNullOrBlank()
        publishCreatorFollows()
        publishSaved()
        publishLiked()
        publishDisliked()
        publishHistory()
        if (uid.isNullOrBlank()) return

        val account = db.collection("users").document(uid)
        savedListener = account.collection("savedVideos").addSnapshotListener { snapshot, error ->
            if (error != null) { Log.w(TAG, "Saved videos sync failed.", error); markInitialCollectionReady(uid, "saved"); return@addSnapshotListener }
            if (auth.currentUser?.uid != uid) return@addSnapshotListener
            saved.clear()
            snapshot?.documents?.forEach { document ->
                parseEntry(document)?.let { saved[it.url] = it }
            }
            publishSaved()
            markInitialCollectionReady(uid, "saved")
        }
        likedListener = account.collection("likedVideos").addSnapshotListener { snapshot, error ->
            if (error != null) { Log.w(TAG, "Liked videos sync failed.", error); markInitialCollectionReady(uid, "liked"); return@addSnapshotListener }
            if (auth.currentUser?.uid != uid) return@addSnapshotListener
            liked.clear()
            snapshot?.documents?.forEach { document ->
                parseEntry(document)?.let { liked[it.url] = it }
            }
            publishLiked()
            markInitialCollectionReady(uid, "liked")
        }
        dislikedListener = account.collection("dislikedVideos").addSnapshotListener { snapshot, error ->
            if (error != null) { Log.w(TAG, "Disliked videos sync failed.", error); markInitialCollectionReady(uid, "disliked"); return@addSnapshotListener }
            if (auth.currentUser?.uid != uid) return@addSnapshotListener
            disliked.clear()
            snapshot?.documents?.forEach { document ->
                parseEntry(document)?.let { disliked[it.url] = it }
            }
            publishDisliked()
            markInitialCollectionReady(uid, "disliked")
        }
        feedbackListener = account.collection("videoFeedback").addSnapshotListener { snapshot, error ->
            if (error != null) { Log.w(TAG, "Video feedback sync failed.", error); markInitialCollectionReady(uid, "feedback"); return@addSnapshotListener }
            if (auth.currentUser?.uid != uid) return@addSnapshotListener
            feedback.clear()
            snapshot?.documents?.forEach { document ->
                val url = document.getString("url") ?: return@forEach
                val values = ConcurrentHashMap<String, String>()
                listOf("home", "shorts").forEach { surface ->
                    val value = document.getString("satisfaction_$surface").orEmpty()
                    if (value == "positive" || value == "negative") values[surface] = value
                }
                if (values.isNotEmpty()) feedback[url] = values
            }
            markInitialCollectionReady(uid, "feedback")
        }
        historyListener = account.collection("history")
            .orderBy("watchedAt", Query.Direction.DESCENDING)
            .limit(MAX_HISTORY_ENTRIES.toLong())
            .addSnapshotListener { snapshot, error ->
            if (error != null) { Log.w(TAG, "Watch history sync failed.", error); markInitialCollectionReady(uid, "history"); return@addSnapshotListener }
            if (auth.currentUser?.uid != uid) return@addSnapshotListener
            history.clear()
            snapshot?.documents?.forEach { document ->
                parseEntry(document)?.let { history[it.url] = it }
            }
            publishHistory()
            markInitialCollectionReady(uid, "history")
        }
        engagementListener = account.collection("engagementEvents")
            .orderBy("at", Query.Direction.DESCENDING)
            .limit(MAX_ENGAGEMENT_EVENTS.toLong())
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.w(TAG, "Recommendation event sync failed.", error)
                    engagementEventsReadyState.value = true
                    markInitialCollectionReady(uid, "engagementEvents")
                    return@addSnapshotListener
                }
                if (auth.currentUser?.uid != uid) return@addSnapshotListener
                engagementEvents.clear()
                snapshot?.documents?.forEach { document ->
                    val row = document.data ?: return@forEach
                    val at = document.getTimestamp("at")?.toDate()?.time
                        ?: document.getLong("at") ?: 0L
                    val json = JSONObject()
                        .put("type", row["type"]?.toString().orEmpty())
                        .put("url", row["url"]?.toString().orEmpty())
                        .put("title", row["title"]?.toString().orEmpty())
                        .put("creator", row["creator"]?.toString().orEmpty())
                        .put("platform", row["platform"]?.toString().orEmpty())
                        .put("topic", row["topic"]?.toString().orEmpty())
                        .put("query", row["query"]?.toString().orEmpty())
                        .put("value", (row["value"] as? Number)?.toLong() ?: 0L)
                        .put("duration", (row["duration"] as? Number)?.toLong() ?: 0L)
                        .put("surface", row["surface"]?.toString().orEmpty().ifBlank { "home" })
                        .put("position", (row["position"] as? Number)?.toInt() ?: -1)
                        .put("thumbnail", row["thumbnail"]?.toString().orEmpty())
                        .put("at", at)
                    engagementEvents[document.id] = json
                }
                engagementEventsReadyState.value = true
                publishEngagementEvents()
                markInitialCollectionReady(uid, "engagementEvents")
            }
        creatorFollowsListener = account.collection("creatorFollows").addSnapshotListener { snapshot, error ->
            if (error != null) { Log.w(TAG, "Creator follows sync failed.", error); creatorFollowsReadyState.value = true; markInitialCollectionReady(uid, "creatorFollows"); return@addSnapshotListener }
            if (auth.currentUser?.uid != uid) return@addSnapshotListener
            creatorFollows.clear()
            snapshot?.documents?.forEach { document ->
                val creatorKey = document.getString("creatorKey") ?: document.id
                if (creatorKey.isNotBlank()) creatorFollows[creatorKey] = document.data.orEmpty()
            }
            publishCreatorFollows()
            creatorFollowsReadyState.value = true
            markInitialCollectionReady(uid, "creatorFollows")
        }
        appContext?.let { migrateLegacyInteractions(it, uid); migrateLegacyCreatorFollows(it, uid) }
    }

    fun recordEngagementEvent(context: Context, event: JSONObject): Boolean {
        val (uid, account) = accountFor(context, requireLogin = false) ?: return false
        val type = event.optString("type")
        val url = event.optString("url")
        val surface = event.optString("surface", "home")
        if (type !in ENGAGEMENT_EVENT_TYPES || url.length > 2048 ||
            (url.isNotBlank() && !validVideoUrl(url))) return false
        val eventId = if (type == "watch_duration") key("$type|$surface|$url")
            else UUID.randomUUID().toString()
        val at = event.optLong("at", System.currentTimeMillis()).coerceAtLeast(0L)
        val row = mapOf<String, Any>(
            "type" to type.take(40),
            "url" to url.take(2048),
            "title" to event.optString("title").take(300),
            "creator" to event.optString("creator").take(200),
            "platform" to event.optString("platform").take(80),
            "topic" to event.optString("topic").take(300),
            "query" to event.optString("query").take(300),
            "value" to event.optLong("value").coerceAtLeast(0L),
            "duration" to event.optLong("duration").coerceAtLeast(0L),
            "surface" to surface.take(32),
            "position" to event.optInt("position").coerceAtLeast(-1),
            "thumbnail" to event.optString("thumbnail").take(2048),
            "at" to Date(at),
            "updatedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp()
        )
        val eventJson = JSONObject()
            .put("type", type.take(40))
            .put("url", url.take(2048))
            .put("title", event.optString("title").take(300))
            .put("creator", event.optString("creator").take(200))
            .put("platform", event.optString("platform").take(80))
            .put("topic", event.optString("topic").take(300))
            .put("query", event.optString("query").take(300))
            .put("value", event.optLong("value").coerceAtLeast(0L))
            .put("duration", event.optLong("duration").coerceAtLeast(0L))
            .put("surface", surface.take(32))
            .put("position", event.optInt("position").coerceAtLeast(-1))
            .put("thumbnail", event.optString("thumbnail").take(2048))
            .put("at", at)
        val previousEvent = engagementEvents.put(eventId, eventJson)
        publishEngagementEvents()
        account.collection("engagementEvents").document(eventId).set(row)
            .addOnFailureListener { error ->
                if (auth.currentUser?.uid == uid) {
                    if (previousEvent == null) engagementEvents.remove(eventId)
                    else engagementEvents[eventId] = previousEvent
                    publishEngagementEvents()
                    Log.w(TAG, "Could not sync recommendation event.", error)
                }
            }
        eventWritesSincePrune += 1
        if (eventWritesSincePrune >= 50) {
            eventWritesSincePrune = 0
            account.collection("engagementEvents")
                .orderBy("at", Query.Direction.DESCENDING)
                .limit((MAX_ENGAGEMENT_EVENTS + 1).toLong())
                .get()
                .addOnSuccessListener { snapshot ->
                    if (auth.currentUser?.uid != uid || snapshot.size() <= MAX_ENGAGEMENT_EVENTS) return@addOnSuccessListener
                    val commits = snapshot.documents.drop(MAX_ENGAGEMENT_EVENTS).chunked(400).map { oldDocuments ->
                        val batch = db.batch()
                        oldDocuments.forEach { batch.delete(it.reference) }
                        batch.commit()
                    }
                    com.google.android.gms.tasks.Tasks.whenAll(commits)
                        .addOnFailureListener { error ->
                            Log.w(TAG, "Could not prune old recommendation events.", error)
                        }
                }
                .addOnFailureListener { error ->
                    Log.w(TAG, "Could not load recommendation events for pruning.", error)
                }
        }
        return true
    }

    fun removeSearchHistory(context: Context, term: String) {
        val (uid, account) = accountFor(context, requireLogin = false) ?: return
        val removedEvents = engagementEvents.entries
            .filter { (_, event) -> event.optString("type") == "search" && event.optString("title") == term }
            .associate { (id, event) -> id to JSONObject(event.toString()) }
        removedEvents.keys.forEach { engagementEvents.remove(it) }
        publishEngagementEvents()
        account.collection("engagementEvents").whereEqualTo("type", "search").get()
            .addOnSuccessListener { snapshot ->
                if (auth.currentUser?.uid != uid) return@addOnSuccessListener
                val commits = snapshot.documents.filter { it.getString("title") == term }
                    .chunked(400).map { chunk ->
                        val batch = db.batch()
                        chunk.forEach { batch.delete(it.reference) }
                        batch.commit()
                    }
                com.google.android.gms.tasks.Tasks.whenAll(commits)
                    .addOnFailureListener { error ->
                        if (auth.currentUser?.uid == uid) { engagementEvents.putAll(removedEvents); publishEngagementEvents() }
                        Log.w(TAG, "Could not remove search history.", error)
                    }
            }
            .addOnFailureListener { error ->
                if (auth.currentUser?.uid == uid) { engagementEvents.putAll(removedEvents); publishEngagementEvents() }
                Log.w(TAG, "Could not load search history for removal.", error)
            }
    }

    fun clearSearchHistory(context: Context) {
        val (uid, account) = accountFor(context, requireLogin = false) ?: return
        val removedEvents = engagementEvents.entries
            .filter { (_, event) -> event.optString("type") == "search" }
            .associate { (id, event) -> id to JSONObject(event.toString()) }
        removedEvents.keys.forEach { engagementEvents.remove(it) }
        publishEngagementEvents()
        account.collection("engagementEvents").whereEqualTo("type", "search").get()
            .addOnSuccessListener { snapshot ->
                if (auth.currentUser?.uid != uid) return@addOnSuccessListener
                val commits = snapshot.documents.chunked(400).map { chunk ->
                    val batch = db.batch()
                    chunk.forEach { batch.delete(it.reference) }
                    batch.commit()
                }
                com.google.android.gms.tasks.Tasks.whenAll(commits)
                    .addOnFailureListener { error ->
                        if (auth.currentUser?.uid == uid) { engagementEvents.putAll(removedEvents); publishEngagementEvents() }
                        Log.w(TAG, "Could not clear all search history.", error)
                    }
            }
            .addOnFailureListener { error ->
                if (auth.currentUser?.uid == uid) { engagementEvents.putAll(removedEvents); publishEngagementEvents() }
                Log.w(TAG, "Could not load search history for clearing.", error)
            }
    }

    fun setCreatorFollow(
        context: Context,
        creatorKey: String,
        creatorName: String,
        platform: String,
        creatorUrl: String,
        followed: Boolean
    ): Boolean {
        if (creatorKey.isBlank() || creatorKey.length > 2048 || platform.isBlank()) return false
        val (uid, account) = accountFor(context) ?: return false
        val ref = account.collection("creatorFollows").document(key(creatorKey))
        val previous = creatorFollows[creatorKey]
        if (followed) {
            val row = mapOf(
                "creatorKey" to creatorKey,
                "creatorName" to creatorName.take(160),
                "platform" to platform.take(80),
                "creatorUrl" to creatorUrl.take(2048),
                "updatedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp()
            )
            creatorFollows[creatorKey] = row
            publishCreatorFollows()
            ref.set(row).addOnFailureListener { error ->
                if (auth.currentUser?.uid == uid) {
                    if (previous == null) creatorFollows.remove(creatorKey)
                    else creatorFollows[creatorKey] = previous
                    publishCreatorFollows()
                }
                Log.w(TAG, "Could not follow creator in account.", error)
            }
        } else {
            creatorFollows.remove(creatorKey)
            publishCreatorFollows()
            ref.delete().addOnFailureListener { error ->
                if (auth.currentUser?.uid == uid && previous != null) {
                    creatorFollows[creatorKey] = previous
                    publishCreatorFollows()
                }
                Log.w(TAG, "Could not unfollow creator in account.", error)
            }
        }
        return true
    }

    private fun migrateLegacyCreatorFollows(context: Context, uid: String) {
        if (auth.currentUser?.uid != uid) return
        val prefs = mobsterAccountPreferences(context, "mobster_creator_follows", uid)
        val legacy = prefs.getStringSet("followed", emptySet()).orEmpty().filter(String::isNotBlank)
        if (legacy.isEmpty()) return
        val account = db.collection("users").document(uid)
        val tasks = legacy.chunked(400).map { chunk ->
            val batch = db.batch()
            chunk.forEach { creatorKey ->
                batch.set(account.collection("creatorFollows").document(key(creatorKey)), mapOf(
                    "creatorKey" to creatorKey.take(2048),
                    "creatorName" to "",
                    "platform" to creatorKey.substringBefore(':').take(80),
                    "creatorUrl" to "",
                    "updatedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp()
                ), SetOptions.merge())
            }
            batch.commit()
        }
        if (tasks.isEmpty()) return
        com.google.android.gms.tasks.Tasks.whenAll(tasks).addOnSuccessListener {
            if (auth.currentUser?.uid == uid) prefs.edit().remove("followed").apply()
        }.addOnFailureListener { error ->
            Log.w(TAG, "Legacy creator follows migration will retry after account sync.", error)
        }
    }

    private fun parseEntry(document: DocumentSnapshot): WatchHistoryEntry? {
        val url = document.getString("url")?.takeIf(::validVideoUrl) ?: return null
        val timestamp = document.getTimestamp("updatedAt")?.toDate()?.time
            ?: document.getTimestamp("watchedAt")?.toDate()?.time
            ?: document.getTimestamp("savedAt")?.toDate()?.time
            ?: document.getLong("watchedAt")
            ?: 0L
        return WatchHistoryEntry(
            url = url,
            title = (document.getString("title") ?: "Video").take(300),
            thumbnail = (document.getString("thumbnail") ?: "").take(2048),
            uploader = (document.getString("creator") ?: document.getString("uploader") ?: "").take(200),
            platform = (document.getString("platform") ?: "Video").take(80),
            watchedAt = timestamp
        )
    }

    private fun accountFor(context: Context, requireLogin: Boolean = true): Pair<String, com.google.firebase.firestore.DocumentReference>? {
        start(context)
        val uid = auth.currentUser?.uid
        if (uid.isNullOrBlank()) {
            if (requireLogin) runCatching {
                context.startActivity(Intent(context, MobsterAuthenticationActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            return null
        }
        if (activeUid != uid) bindAccount(uid)
        return uid to db.collection("users").document(uid)
    }

    fun clearLocalAccountCaches(context: Context, uid: String) {
        if (uid.isBlank()) return
        listOf("mobster_engagement", "mobster_watch_history", "mobster_creator_follows", "mobster_profile", "mobster_youtube_recommendations")
            .forEach { namespace ->
                mobsterAccountPreferences(context, namespace, uid).edit().clear().commit()
            }
    }

    fun ensureSignedIn(
        context: Context,
        pendingAction: String? = null,
        url: String = "",
        title: String = "",
        creator: String = "",
        platform: String = "",
        thumbnail: String = "",
        surface: String = "home",
        creatorKey: String = "",
        creatorName: String = "",
        creatorUrl: String = ""
    ): Boolean {
        start(context)
        if (auth.currentUser?.uid != null) {
            accountFor(context)
            return true
        }
        val intent = Intent(context, MobsterAuthenticationActivity::class.java)
            .putExtra("mobster.pending.action", pendingAction)
            .putExtra("mobster.pending.url", url)
            .putExtra("mobster.pending.title", title)
            .putExtra("mobster.pending.creator", creator)
            .putExtra("mobster.pending.platform", platform)
            .putExtra("mobster.pending.thumbnail", thumbnail)
            .putExtra("mobster.pending.surface", surface)
            .putExtra("mobster.pending.creator_key", creatorKey)
            .putExtra("mobster.pending.creator_name", creatorName)
            .putExtra("mobster.pending.creator_url", creatorUrl)
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
        return false
    }

    fun completePendingAction(context: Context, intent: Intent) {
        val action = intent.getStringExtra("mobster.pending.action") ?: return
        val url = intent.getStringExtra("mobster.pending.url").orEmpty()
        if (url.isBlank() && action !in setOf("creator_follow", "creator_unfollow")) return
        val entry = WatchHistoryEntry(
            url = url,
            title = intent.getStringExtra("mobster.pending.title").orEmpty().ifBlank { "Video" },
            thumbnail = intent.getStringExtra("mobster.pending.thumbnail").orEmpty(),
            uploader = intent.getStringExtra("mobster.pending.creator").orEmpty(),
            platform = intent.getStringExtra("mobster.pending.platform").orEmpty().ifBlank { "Video" }
        )
        val surface = intent.getStringExtra("mobster.pending.surface").orEmpty().ifBlank { "home" }
        val eventType = when (action) {
            "save" -> "save"
            "like" -> "like"
            "dislike" -> "dislike"
            "satisfaction_positive" -> "satisfied"
            "satisfaction_negative" -> "not_satisfied"
            else -> null
        }
        when (action) {
            "save" -> setSaved(context, entry, true)
            "like" -> setLiked(context, entry, true)
            "dislike" -> setDisliked(context, entry, true)
            "satisfaction_positive" -> setSatisfaction(context, url, surface, "positive")
            "satisfaction_negative" -> setSatisfaction(context, url, surface, "negative")
            "creator_follow", "creator_unfollow" -> setCreatorFollow(
                context,
                intent.getStringExtra("mobster.pending.creator_key").orEmpty(),
                intent.getStringExtra("mobster.pending.creator_name").orEmpty(),
                intent.getStringExtra("mobster.pending.platform").orEmpty(),
                intent.getStringExtra("mobster.pending.creator_url").orEmpty(),
                action == "creator_follow"
            )
        }
        if (eventType != null) {
            FeedEngagement.record(
                context, eventType, url, entry.title, entry.uploader, entry.platform,
                surface = surface, thumbnail = entry.thumbnail
            )
        }
    }

    fun isSaved(url: String): Boolean = saved.containsKey(url)
    fun isLiked(url: String): Boolean = liked.containsKey(url)
    fun isDisliked(url: String): Boolean = disliked.containsKey(url)
    fun satisfaction(url: String, surface: String): String =
        feedback[url]?.get(surface).orEmpty()

    fun setSatisfaction(context: Context, url: String, surface: String, selected: String): String {
        if (!validVideoUrl(url) || surface !in setOf("home", "shorts") || selected !in setOf("positive", "negative")) return ""
        val (uid, account) = accountFor(context) ?: return ""
        val previous = satisfaction(url, surface)
        val next = if (previous == selected) "" else selected
        val values = feedback.getOrPut(url) { ConcurrentHashMap() }
        if (next.isBlank()) values.remove(surface) else values[surface] = next
        if (values.isEmpty()) feedback.remove(url)
        account.collection("videoFeedback").document(key(url)).set(
            mapOf(
                "url" to url,
                "satisfaction_$surface" to next.ifBlank { null },
                "updatedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp()
            ),
            SetOptions.merge()
        ).addOnFailureListener { error ->
            if (auth.currentUser?.uid == uid) {
                if (previous.isBlank()) values.remove(surface) else { values[surface] = previous; feedback[url] = values }
                if (values.isEmpty()) feedback.remove(url)
            }
            Log.w(TAG, "Could not sync video feedback.", error)
        }
        return next
    }
    fun savedEntries(): List<WatchHistoryEntry> = saved.values.sortedByDescending { it.watchedAt }
    fun likedEntries(): List<WatchHistoryEntry> = liked.values.sortedByDescending { it.watchedAt }
    fun dislikedEntries(): List<WatchHistoryEntry> = disliked.values.sortedByDescending { it.watchedAt }
    fun historyEntries(): List<WatchHistoryEntry> = history.values.sortedByDescending { it.watchedAt }

    fun setSaved(context: Context, entry: WatchHistoryEntry, selected: Boolean): Boolean {
        if (!validVideoUrl(entry.url)) return false
        val (uid, account) = accountFor(context) ?: return false
        val ref = account.collection("savedVideos").document(key(entry.url))
        val previous = saved[entry.url]
        if (selected) {
            saved[entry.url] = entry.copy(watchedAt = System.currentTimeMillis())
            publishSaved()
            ref.set(mapOf(
                "url" to entry.url, "title" to entry.title.take(300), "creator" to entry.uploader.take(200),
                "platform" to entry.platform.take(80), "thumbnail" to entry.thumbnail.take(2048),
                "savedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp(),
                "updatedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp()
            )).addOnFailureListener { error ->
                if (auth.currentUser?.uid == uid) { if (previous == null) saved.remove(entry.url) else saved[entry.url] = previous; publishSaved() }
                Log.w(TAG, "Could not save video to account.", error)
            }
        } else {
            saved.remove(entry.url)
            publishSaved()
            ref.delete().addOnFailureListener { error ->
                if (auth.currentUser?.uid == uid && previous != null) { saved[entry.url] = previous; publishSaved() }
                Log.w(TAG, "Could not remove saved video from account.", error)
            }
        }
        return selected
    }

    fun setLiked(context: Context, entry: WatchHistoryEntry, selected: Boolean): Boolean {
        if (!validVideoUrl(entry.url)) return false
        val (uid, account) = accountFor(context) ?: return false
        val likedRef = account.collection("likedVideos").document(key(entry.url))
        val dislikedRef = account.collection("dislikedVideos").document(key(entry.url))
        val previousLiked = liked[entry.url]
        val previousDisliked = disliked[entry.url]
        val batch = db.batch()
        if (selected) {
            disliked.remove(entry.url)
            publishDisliked()
            liked[entry.url] = entry.copy(watchedAt = System.currentTimeMillis())
            publishLiked()
            batch.delete(dislikedRef)
            batch.set(likedRef, mapOf(
                "url" to entry.url, "title" to entry.title.take(300), "creator" to entry.uploader.take(200),
                "platform" to entry.platform.take(80), "thumbnail" to entry.thumbnail.take(2048),
                "likedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp(),
                "updatedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp()
            ))
        } else {
            liked.remove(entry.url)
            publishLiked()
            batch.delete(likedRef)
        }
        batch.commit().addOnFailureListener { error ->
            if (auth.currentUser?.uid == uid) {
                if (previousLiked == null) liked.remove(entry.url) else liked[entry.url] = previousLiked
                if (previousDisliked == null) disliked.remove(entry.url) else disliked[entry.url] = previousDisliked
                publishLiked()
                publishDisliked()
            }
            Log.w(TAG, "Could not update account video reaction.", error)
        }
        return selected
    }

    fun setDisliked(context: Context, entry: WatchHistoryEntry, selected: Boolean): Boolean {
        if (!validVideoUrl(entry.url)) return false
        val (uid, account) = accountFor(context) ?: return false
        val likedRef = account.collection("likedVideos").document(key(entry.url))
        val dislikedRef = account.collection("dislikedVideos").document(key(entry.url))
        val previousLiked = liked[entry.url]
        val previousDisliked = disliked[entry.url]
        val batch = db.batch()
        if (selected) {
            liked.remove(entry.url)
            publishLiked()
            disliked[entry.url] = entry.copy(watchedAt = System.currentTimeMillis())
            publishDisliked()
            batch.delete(likedRef)
            batch.set(dislikedRef, mapOf(
                "url" to entry.url, "title" to entry.title, "creator" to entry.uploader,
                "platform" to entry.platform, "thumbnail" to entry.thumbnail,
                "dislikedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp(),
                "updatedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp()
            ))
        } else {
            disliked.remove(entry.url)
            publishDisliked()
            batch.delete(dislikedRef)
        }
        batch.commit().addOnFailureListener { error ->
            if (auth.currentUser?.uid == uid) {
                if (previousLiked == null) liked.remove(entry.url) else liked[entry.url] = previousLiked
                if (previousDisliked == null) disliked.remove(entry.url) else disliked[entry.url] = previousDisliked
                publishLiked()
                publishDisliked()
            }
            Log.w(TAG, "Could not update account video reaction.", error)
        }
        return selected
    }

    fun recordHistory(context: Context, entry: WatchHistoryEntry) {
        if (!validVideoUrl(entry.url)) return
        val (uid, account) = accountFor(context, requireLogin = false) ?: return
        val now = System.currentTimeMillis()
        val updated = entry.copy(
            title = entry.title.take(300),
            thumbnail = entry.thumbnail.take(2048),
            uploader = entry.uploader.take(200),
            platform = entry.platform.take(80),
            watchedAt = now
        )
        val previous = history[entry.url]
        history[entry.url] = updated
        publishHistory()
        account.collection("history").document(key(entry.url)).set(mapOf(
            "url" to entry.url, "title" to entry.title.take(300), "thumbnail" to entry.thumbnail.take(2048),
            "uploader" to entry.uploader.take(200), "platform" to entry.platform.take(80),
            "watchedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp(),
            "updatedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp()
        ), SetOptions.merge()).addOnSuccessListener {
            if (auth.currentUser?.uid == uid) {
                account.collection("history")
                    .orderBy("watchedAt", Query.Direction.DESCENDING)
                    .limit((MAX_HISTORY_ENTRIES + 1).toLong())
                    .get()
                    .addOnSuccessListener { snapshot ->
                        if (auth.currentUser?.uid != uid || snapshot.size() <= MAX_HISTORY_ENTRIES) return@addOnSuccessListener
                        val commits = snapshot.documents.drop(MAX_HISTORY_ENTRIES).chunked(400).map { oldDocuments ->
                            val batch = db.batch()
                            oldDocuments.forEach { batch.delete(it.reference) }
                            batch.commit()
                        }
                        com.google.android.gms.tasks.Tasks.whenAll(commits)
                            .addOnFailureListener { error ->
                                Log.w(TAG, "Could not prune old watch history.", error)
                            }
                    }
            }
        }.addOnFailureListener { error ->
            if (auth.currentUser?.uid == uid) { if (previous == null) history.remove(entry.url) else history[entry.url] = previous; publishHistory() }
            Log.w(TAG, "Could not sync watch history.", error)
        }
    }

    private val WATCH_EVENT_TYPES = setOf("watch_start", "watch_duration", "watch_complete", "replay")

    private fun removeWatchEvents(context: Context, url: String? = null) {
        val (uid, account) = accountFor(context, requireLogin = false) ?: return
        val removedEvents = engagementEvents.entries
            .filter { (_, event) ->
                event.optString("type") in WATCH_EVENT_TYPES &&
                    (url == null || event.optString("url") == url)
            }
            .associate { (id, event) -> id to JSONObject(event.toString()) }
        removedEvents.keys.forEach { engagementEvents.remove(it) }
        publishEngagementEvents()
        val query = if (url.isNullOrBlank()) account.collection("engagementEvents")
            else account.collection("engagementEvents").whereEqualTo("url", url)
        query.get().addOnSuccessListener { snapshot ->
            if (auth.currentUser?.uid != uid) return@addOnSuccessListener
            val commits = snapshot.documents.filter { it.getString("type") in WATCH_EVENT_TYPES }
                .chunked(400).map { chunk ->
                    val batch = db.batch()
                    chunk.forEach { batch.delete(it.reference) }
                    batch.commit()
                }
            com.google.android.gms.tasks.Tasks.whenAll(commits)
                .addOnFailureListener { error ->
                    if (auth.currentUser?.uid == uid) { engagementEvents.putAll(removedEvents); publishEngagementEvents() }
                    Log.w(TAG, "Could not delete all matching watch activity events.", error)
                }
        }.addOnFailureListener { error ->
            if (auth.currentUser?.uid == uid) { engagementEvents.putAll(removedEvents); publishEngagementEvents() }
            Log.w(TAG, "Could not clear matching watch activity events.", error)
        }
    }

    fun removeHistory(context: Context, url: String) {
        if (!validVideoUrl(url)) return
        val (uid, account) = accountFor(context) ?: return
        val previous = history.remove(url)
        publishHistory()
        account.collection("history").document(key(url))
            .delete()
            .addOnSuccessListener {
                if (auth.currentUser?.uid == uid) removeWatchEvents(context, url)
            }
            .addOnFailureListener { error ->
                if (auth.currentUser?.uid == uid && previous != null) { history[url] = previous; publishHistory() }
                Log.w(TAG, "Could not remove history entry.", error)
            }
    }

    fun clearHistory(context: Context) {
        val (uid, account) = accountFor(context) ?: return
        val historyTask = account.collection("history").get()
        val watchEventsTask = account.collection("engagementEvents")
            .whereIn("type", WATCH_EVENT_TYPES.toList())
            .get()
        com.google.android.gms.tasks.Tasks.whenAllSuccess<com.google.firebase.firestore.QuerySnapshot>(
            historyTask, watchEventsTask
        ).addOnSuccessListener { snapshots ->
            if (auth.currentUser?.uid != uid || snapshots.size < 2) return@addOnSuccessListener
            val documents = snapshots.flatMap { it.documents }
            val commits = documents.distinctBy { it.reference.path }.chunked(400).map { chunk ->
                val batch = db.batch()
                chunk.forEach { batch.delete(it.reference) }
                batch.commit()
            }
            com.google.android.gms.tasks.Tasks.whenAll(commits)
                .addOnSuccessListener {
                    if (auth.currentUser?.uid != uid) return@addOnSuccessListener
                    history.clear()
                    publishHistory()
                    engagementEvents.entries.removeIf { (_, event) ->
                        event.optString("type") in WATCH_EVENT_TYPES
                    }
                    publishEngagementEvents()
                }
                .addOnFailureListener { error ->
                    Log.w(TAG, "Could not clear all account watch history.", error)
                }
        }.addOnFailureListener { error ->
            Log.w(TAG, "Could not load account history for clearing.", error)
        }
    }
    /**
     * One-time, idempotent migration of the previous UID-isolated local save,
     * like and history records. Legacy keys are cleared only after every cloud
     * batch commits successfully for the same authenticated UID.
     */
    private fun migrateLegacyInteractions(context: Context, uid: String) {
        if (auth.currentUser?.uid != uid) return
        val historyPrefs = mobsterAccountPreferences(context, "mobster_watch_history", uid)
        val engagementPrefs = mobsterAccountPreferences(context, "mobster_engagement", uid)
        val historyRows = runCatching {
            JSONArray(historyPrefs.getString("entries", "[]") ?: "[]")
        }.getOrElse { JSONArray() }
        val states = runCatching {
            JSONObject(engagementPrefs.getString("video_states", "{}") ?: "{}")
        }.getOrElse { JSONObject() }
        val legacyEvents = runCatching {
            JSONArray(engagementPrefs.getString("events", "[]") ?: "[]")
        }.getOrElse { JSONArray() }
        val writes = mutableListOf<Pair<String, Map<String, Any>>>()
        for (i in 0 until historyRows.length()) {
            val item = historyRows.optJSONObject(i) ?: continue
            val url = item.optString("url")
            if ((!url.startsWith("https://") && !url.startsWith("http://")) || url.length > 2048) continue
            val at = item.optLong("watchedAt", System.currentTimeMillis()).coerceAtLeast(0L)
            writes.add(Pair("history", mapOf<String, Any>(
                "url" to url, "title" to item.optString("title", "Video").take(300),
                "thumbnail" to item.optString("thumbnail").take(2048), "uploader" to item.optString("uploader").take(200),
                "platform" to item.optString("platform", "Video").take(80), "watchedAt" to Date(at),
                "updatedAt" to Date(at)
            )))
        }
        val keys = states.keys()
        while (keys.hasNext()) {
            val url = keys.next()
            if ((!url.startsWith("https://") && !url.startsWith("http://")) || url.length > 2048) continue
            val item = states.optJSONObject(url) ?: continue
            val base = mutableMapOf<String, Any>(
                "url" to url, "title" to item.optString("title", "Video").take(300),
                "creator" to item.optString("creator").take(200), "platform" to item.optString("platform", "Video").take(80),
                "thumbnail" to item.optString("thumbnail").take(2048),
                "updatedAt" to Date(item.optLong("updatedAt", System.currentTimeMillis()).coerceAtLeast(0L))
            )
            if (item.optBoolean("saved")) writes.add(Pair("savedVideos", base + mapOf("savedAt" to Date(item.optLong("updatedAt", System.currentTimeMillis())))))
            if (item.optBoolean("liked")) writes.add(Pair("likedVideos", base + mapOf("likedAt" to Date(item.optLong("updatedAt", System.currentTimeMillis())))))
            if (item.optBoolean("disliked")) writes.add(Pair("dislikedVideos", base + mapOf("dislikedAt" to Date(item.optLong("updatedAt", System.currentTimeMillis())))))
            val feedbackFields = mutableMapOf<String, Any>(
                "url" to url,
                "updatedAt" to Date(item.optLong("updatedAt", System.currentTimeMillis()).coerceAtLeast(0L))
            )
            listOf("home", "shorts").forEach { surface ->
                val value = item.optString("satisfaction_$surface")
                if (value == "positive" || value == "negative") feedbackFields["satisfaction_$surface"] = value
            }
            if (feedbackFields.size > 1) writes.add(Pair("videoFeedback", feedbackFields))
        }
        val firstRetainedEvent = (legacyEvents.length() - MAX_ENGAGEMENT_EVENTS).coerceAtLeast(0)
        for (i in firstRetainedEvent until legacyEvents.length()) {
            val event = legacyEvents.optJSONObject(i) ?: continue
            val type = event.optString("type")
            if (type !in ENGAGEMENT_EVENT_TYPES) continue
            val at = event.optLong("at", System.currentTimeMillis()).coerceAtLeast(0L)
            val surface = event.optString("surface", "home").ifBlank { "home" }
            val url = event.optString("url")
            val eventId = key("$type|$surface|$url|$at|$i")
            writes.add(Pair("engagementEvents", mapOf<String, Any>(
                "eventId" to eventId,
                "type" to type.take(40),
                "url" to url.take(2048),
                "title" to event.optString("title").take(300),
                "creator" to event.optString("creator").take(200),
                "platform" to event.optString("platform").take(80),
                "topic" to event.optString("topic").take(300),
                "query" to event.optString("query").take(300),
                "value" to event.optLong("value").coerceAtLeast(0L),
                "duration" to event.optLong("duration").coerceAtLeast(0L),
                "surface" to surface.take(32),
                "position" to event.optInt("position").coerceAtLeast(-1),
                "thumbnail" to event.optString("thumbnail").take(2048),
                "at" to Date(at),
                "updatedAt" to Date(at)
            )))
        }
        val account = db.collection("users").document(uid)
        val tasks = writes.chunked(400).map { chunk ->
            val batch = db.batch()
            chunk.forEach { (collection, fields) ->
                val url = fields["url"] as? String ?: ""
                val documentId = fields["eventId"] as? String ?: key(url)
                batch.set(account.collection(collection).document(documentId), fields - "eventId", SetOptions.merge())
            }
            batch.commit()
        }
        if (tasks.isEmpty()) {
            historyPrefs.edit().remove("entries").apply()
            engagementPrefs.edit().remove("video_states").remove("events").remove("last_event_at").apply()
            return
        }
        com.google.android.gms.tasks.Tasks.whenAll(tasks).addOnSuccessListener {
            if (auth.currentUser?.uid == uid) {
                historyPrefs.edit().remove("entries").apply()
                engagementPrefs.edit().remove("video_states").remove("events").remove("last_event_at").apply()
            }
        }.addOnFailureListener { error ->
            Log.w(TAG, "Legacy interaction migration will retry after the next account sync.", error)
        }
    }

}
