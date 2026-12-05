package com.inzyhere.universalvideoextractor

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import com.google.firebase.auth.FirebaseAuth

/** Per-install account boundary for local ranker settings that must never cross Mobster accounts. */
internal fun mobsterAccountPreferences(
    context: Context,
    namespace: String,
    accountUid: String? = FirebaseAuth.getInstance().currentUser?.uid
) = context.getSharedPreferences(
    "${namespace}_${accountUid?.takeIf { it.isNotBlank() } ?: "anonymous"}",
    Context.MODE_PRIVATE
)
object FeedEngagement {
    private const val PREFS = "mobster_engagement"
    private const val FOLLOWED_CREATORS_CACHE = "followed_creators_cache"
    private const val FOLLOWED_CREATORS_REFRESH_AT = "followed_creators_refresh_at"
    private const val FOLLOWED_CREATORS_REFRESH_UID = "followed_creators_refresh_uid"
    private const val FOLLOWED_CREATORS_CACHE_UID = "followed_creators_cache_uid"
    private const val FOLLOWED_CREATORS_REFRESH_INTERVAL_MS = 21600000L
    fun shouldRefreshFollowedCreators(context: Context): Boolean {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return false
        val prefs = engagementPrefs(context)
        if (prefs.getString(FOLLOWED_CREATORS_REFRESH_UID, null) != uid) return true
        return System.currentTimeMillis() - prefs.getLong(FOLLOWED_CREATORS_REFRESH_AT, 0L) >= FOLLOWED_CREATORS_REFRESH_INTERVAL_MS
    }
    fun markFollowedCreatorsRefreshAttempt(context: Context) {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        engagementPrefs(context).edit().putString(FOLLOWED_CREATORS_REFRESH_UID, uid).putLong(FOLLOWED_CREATORS_REFRESH_AT, System.currentTimeMillis()).apply()
    }
    fun saveFollowedCreators(context: Context, names: List<String>) {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        val clean = names.map { it.trim().removePrefix("@") }.filter(String::isNotBlank).distinct().take(400)
        engagementPrefs(context).edit().putString(FOLLOWED_CREATORS_CACHE_UID, uid).putString(FOLLOWED_CREATORS_CACHE, JSONArray(clean).toString()).apply()
    }
    private fun cachedFollowedCreators(context: Context): List<String> {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return emptyList()
        val prefs = engagementPrefs(context)
        if (prefs.getString(FOLLOWED_CREATORS_CACHE_UID, null) != uid) return emptyList()
        return runCatching { val a = JSONArray(prefs.getString(FOLLOWED_CREATORS_CACHE, "[]")); (0 until a.length()).map { a.optString(it) }.filter(String::isNotBlank) }.getOrDefault(emptyList())
    }
    private val anonymousEvents = mutableListOf<JSONObject>()

    fun clearAnonymousSessionEvents() {
        synchronized(anonymousEvents) { anonymousEvents.clear() }
    }

    private fun currentEventRows(): JSONArray {
        val rows = JSONArray()
        if (FirebaseAuth.getInstance().currentUser != null) {
            MobsterCloudInteractions.engagementEventRows().forEach(rows::put)
        } else synchronized(anonymousEvents) {
            anonymousEvents.forEach { rows.put(JSONObject(it.toString())) }
        }
        return rows
    }

    // Only ranker weights, aggregate training metadata and explicit sync consent remain local.
    private fun engagementPrefs(context: Context) = mobsterAccountPreferences(context, PREFS)

    fun record(
        context: Context,
        type: String,
        url: String,
        title: String,
        creator: String = "",
        platform: String = "",
        topic: String = "",
        value: Long = 0L,
        duration: Long = 0L,
        surface: String = "home",
        position: Int = -1,
        thumbnail: String = ""
    ) {
        val rows = currentEventRows()
        val lastAt = if (rows.length() > 0) rows.optJSONObject(rows.length() - 1)?.optLong("at") ?: 0L else 0L
        val eventAt = maxOf(System.currentTimeMillis(), lastAt + 1L)
        if (type == "impression") {
            for (i in rows.length() - 1 downTo 0) {
                val old = rows.optJSONObject(i) ?: continue
                val sameExposure = old.optString("type") == type && old.optString("url") == url && old.optString("surface", "home") == surface
                if (sameExposure && eventAt - old.optLong("at") < 30_000L) return
            }
        }
        val event = JSONObject().put("type", type).put("url", url).put("title", title)
            .put("creator", creator).put("platform", platform).put("topic", topic)
            .put("query", topic).put("value", value).put("duration", duration)
            .put("surface", surface).put("position", position).put("thumbnail", thumbnail).put("at", eventAt)
        if (FirebaseAuth.getInstance().currentUser != null) {
            MobsterCloudInteractions.recordEngagementEvent(context, event)
        } else {
            synchronized(anonymousEvents) {
                if (type == "watch_duration") anonymousEvents.removeAll {
                    it.optString("type") == type && it.optString("url") == url && it.optString("surface", "home") == surface
                }
                anonymousEvents.add(JSONObject(event.toString()))
                while (anonymousEvents.size > 1000) anonymousEvents.removeAt(0)
            }
        }
        val shouldCheckDownloadSuggestion = type in setOf("save", "watch_complete", "replay") ||
            (type == "watch_duration" && value >= 30L && value % 30L == 0L)
        if (shouldCheckDownloadSuggestion) DownloadRecommendationWorker.scheduleCheck(context)
    }

    fun searchHistory(context: Context): List<String> {
        val rows = currentEventRows()
        val seen = linkedSetOf<String>()
        for (i in rows.length() - 1 downTo 0) {
            val event = rows.optJSONObject(i) ?: continue
            if (event.optString("type") != "search") continue
            event.optString("title").trim().takeIf(String::isNotBlank)?.let(seen::add)
            if (seen.size >= 20) break
        }
        return seen.toList()
    }

    fun removeSearchHistory(context: Context, term: String): List<String> {
        if (FirebaseAuth.getInstance().currentUser != null) {
            MobsterCloudInteractions.removeSearchHistory(context, term)
        } else synchronized(anonymousEvents) {
            anonymousEvents.removeAll { it.optString("type") == "search" && it.optString("title") == term }
        }
        return searchHistory(context)
    }

    fun clearSearchHistory(context: Context): List<String> {
        if (FirebaseAuth.getInstance().currentUser != null) {
            MobsterCloudInteractions.clearSearchHistory(context)
        } else synchronized(anonymousEvents) {
            anonymousEvents.removeAll { it.optString("type") == "search" }
        }
        return searchHistory(context)
    }

    fun wasWatched(context: Context, url: String): Boolean {
        val rows = currentEventRows()
        for (i in 0 until rows.length()) {
            val event = rows.optJSONObject(i) ?: continue
            if (event.optString("url") == url && event.optString("type") in setOf("watch_start", "watch_duration", "watch_complete", "replay")) return true
        }
        return false
    }
    /**
     * Adds the currently loaded candidates without discarding impressions from
     * earlier pages or app sessions. The list is bounded and ordered oldest to
     * newest so the ranker can use it as a durable novelty hint.
     */
    fun addSeenCandidates(profile: JSONObject, urls: Collection<String>, limit: Int = 1000) {
        val ordered = linkedSetOf<String>()
        val previous = profile.optJSONArray("seen_urls") ?: JSONArray()
        for (i in 0 until previous.length()) {
            previous.optString(i).takeIf { it.isNotBlank() }?.let(ordered::add)
        }
        urls.forEach { it.trim().takeIf(String::isNotBlank)?.let(ordered::add) }
        val bounded = ordered.toList().takeLast(limit.coerceAtLeast(1))
        profile.put("seen_urls", JSONArray(bounded))
    }

    fun profile(context: Context): JSONObject {
        val rows = currentEventRows()
        val watched = JSONArray()
        val searched = JSONArray()
        val liked = JSONArray()
        val disliked = JSONArray()
        val skipped = JSONArray()
        val saved = JSONArray()
        val creators = JSONObject()
        val topics = JSONObject()
        val seen = JSONArray()
        val blocked = linkedSetOf<String>()
        // Keep the latest explicit skip state per video. Undoing "not interested"
        // must remove that negative signal, but a separate swipe-away remains.
        val skippedByUrl = linkedMapOf<String, MutableList<Pair<String, String>>>()
        for (i in 0 until rows.length()) {
            val e = rows.optJSONObject(i) ?: continue
            val title = e.optString("title")
            val creator = e.optString("creator")
            val topic = e.optString("topic")
            val url = e.optString("url")
            val type = e.optString("type")
            when (type) {
                "watch_start", "watch_complete", "replay" -> if (title.isNotBlank()) watched.put(title)
                "watch_duration" -> if (e.optLong("value") >= 8L && title.isNotBlank()) watched.put(title)
                "search" -> if (title.isNotBlank()) searched.put(title)
                "like" -> if (title.isNotBlank()) liked.put(title)
                "dislike" -> if (title.isNotBlank()) disliked.put(title)
                "swipe_away" -> if (title.isNotBlank()) {
                    skippedByUrl.getOrPut(url.ifBlank { "swipe:$i" }) { mutableListOf() }
                        .add("swipe_away" to title)
                }
                "not_interested" -> if (title.isNotBlank()) {
                    skippedByUrl.getOrPut(url.ifBlank { "not_interested:$i" }) { mutableListOf() }
                        .add("not_interested" to title)
                }
                "undo_not_interested" -> {
                    val previous = skippedByUrl[url]
                    val lastNotInterested = previous?.indexOfLast { it.first == "not_interested" } ?: -1
                    if (lastNotInterested >= 0) previous?.removeAt(lastNotInterested)
                    if (previous.isNullOrEmpty()) skippedByUrl.remove(url)
                }
                "save" -> if (title.isNotBlank()) saved.put(title)
            }
            if (type == "impression" && url.isNotBlank()) seen.put(url)
            if (type == "not_interested" && url.isNotBlank()) blocked.add(url)
            if (type == "undo_not_interested" && url.isNotBlank()) blocked.remove(url)
            val weight = when (type) {
                "watch_complete", "replay", "like", "save" -> 2
                "watch_start", "watch_duration" -> 1
                "dislike", "not_interested", "swipe_away" -> -2
                "unlike", "unsave", "undislike", "undo_not_interested" -> 2
                else -> 0
            }
            val adjustedWeight = when (type) {
                "unlike", "unsave" -> -2
                else -> weight
            }
            if (adjustedWeight != 0 && creator.isNotBlank()) {
                creators.put(creator, creators.optInt(creator, 0) + adjustedWeight)
            }
            if (adjustedWeight != 0 && topic.isNotBlank()) {
                topics.put(topic, topics.optInt(topic, 0) + adjustedWeight)
            }
        }
        skippedByUrl.values.flatten().forEach { (_, skippedTitle) -> skipped.put(skippedTitle) }
        val currentLiked = JSONArray().apply {
            MobsterCloudInteractions.likedEntries().forEach { if (it.title.isNotBlank()) put(it.title) }
        }
        val currentDisliked = JSONArray().apply {
            MobsterCloudInteractions.dislikedEntries().forEach { if (it.title.isNotBlank()) put(it.title) }
        }
        val currentSaved = JSONArray().apply {
            MobsterCloudInteractions.savedEntries().forEach { if (it.title.isNotBlank()) put(it.title) }
        }
        val feedbackEvents = JSONArray()
        val firstFeedback = (rows.length() - 500).coerceAtLeast(0)
        for (i in firstFeedback until rows.length()) {
            val event = rows.optJSONObject(i) ?: continue
            if (event.optString("type") in setOf(
                    "impression", "watch_start", "watch_duration", "watch_complete",
                    "replay", "like", "unlike", "dislike", "undislike", "save", "unsave",
                    "not_interested", "undo_not_interested", "swipe_away",
                    "satisfied", "not_satisfied", "undo_satisfaction", "share_intent"
                )) feedbackEvents.put(JSONObject(event.toString()))
        }
        val personalizationStrength = engagementPrefs(context)
            .getInt("personalization_strength", 65).coerceIn(0, 100) / 100.0
        val followedCreators = JSONArray().apply {
            (MobsterCloudInteractions.creatorFollowNames() + cachedFollowedCreators(context)).distinct().forEach(::put)
        }
        val followedCreatorKeys = MobsterCloudInteractions.creatorFollowKeys()
        val profile = JSONObject()
            .put("followed_creators", followedCreators)
            .put("followed_creator_keys", JSONArray(followedCreatorKeys.toList()))
            .put("personalization_strength", personalizationStrength)
            .put("watched_titles", watched).put("searched_queries", searched)
            .put("liked_titles", currentLiked).put("disliked_titles", currentDisliked)
            .put("skipped_titles", skipped).put("saved_titles", currentSaved)
            .put("seen_urls", seen).put("blocked_urls", JSONArray(blocked.toList()))
            .put("creator_affinity", creators).put("topic_affinity", topics)
            .put("feedback_events", feedbackEvents)
        prefsModel(context)?.let { profile.put("reference_ranker", it) }
        adaptiveModel(context)?.let { profile.put("adaptive_ranker", it) }
        // YouTube-derived interests influence both Home and Shorts, including
        // candidates from non-YouTube platforms. No OAuth token leaves the UI.
        val youtubeProfile = YouTubeAccountClient.recommendationProfile(context)
        val youtubeKeys = youtubeProfile.keys()
        while (youtubeKeys.hasNext()) {
            val key = youtubeKeys.next()
            profile.put(key, youtubeProfile.get(key))
        }
        return profile
    }

    private const val REFERENCE_MODEL = "vidmate_ranker_model"
    private const val ADAPTIVE_MODEL = "mobster_adaptive_ranker"

    private fun adaptiveModel(context: Context): JSONObject? = runCatching {
        engagementPrefs(context)
            .getString(ADAPTIVE_MODEL, null)?.let(::JSONObject)
    }.getOrNull()

    fun cloudLearningSyncEnabled(context: Context): Boolean {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return false
        val prefs = engagementPrefs(context)
        return prefs.getBoolean("cloud_learning_sync_enabled", false) &&
            prefs.getString("cloud_learning_sync_uid", null) == uid
    }

    fun setCloudLearningSyncEnabled(
        context: Context, enabled: Boolean, uid: String? = null,
        blockLocallyOnDisable: Boolean = true
    ) {
        val prefs = engagementPrefs(context)
        val editor = prefs.edit().putBoolean("cloud_learning_sync_enabled", enabled)
        if (!uid.isNullOrBlank()) {
            editor.putString("cloud_consent_checked_uid", uid)
                .putLong("cloud_consent_check_at", System.currentTimeMillis())
        }
        if (enabled && !uid.isNullOrBlank()) {
            editor.putString("cloud_learning_sync_uid", uid)
                .remove("cloud_learning_sync_blocked_$uid")
                .remove("cloud_revocation_pending_$uid")
            if (prefs.getString("cloud_learning_sync_blocked_uid", null) == uid) {
                editor.remove("cloud_learning_sync_blocked_uid")
            }
            if (prefs.getString("cloud_revocation_pending_uid", null) == uid) {
                editor.remove("cloud_revocation_pending_uid")
            }
        } else {
            editor.remove("cloud_learning_sync_uid")
            if (!uid.isNullOrBlank()) {
                if (blockLocallyOnDisable) editor.putBoolean("cloud_learning_sync_blocked_$uid", true)
                else editor.remove("cloud_learning_sync_blocked_$uid")
                if (prefs.getString("cloud_learning_sync_blocked_uid", null) == uid) {
                    editor.remove("cloud_learning_sync_blocked_uid")
                }
            }
        }
        editor.apply()
    }

    fun setCloudRevocationPending(context: Context, pending: Boolean, uid: String? = null) {
        if (uid.isNullOrBlank()) return
        val prefs = engagementPrefs(context)
        val editor = prefs.edit().putBoolean("cloud_revocation_pending_$uid", pending)
        if (prefs.getString("cloud_revocation_pending_uid", null) == uid) {
            editor.remove("cloud_revocation_pending_uid")
        }
        editor.apply()
    }

    fun hasPendingCloudRevocation(context: Context): Boolean {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return false
        val prefs = engagementPrefs(context)
        return prefs.getBoolean("cloud_revocation_pending_$uid", false) ||
            prefs.getString("cloud_revocation_pending_uid", null) == uid
    }

    fun cloudLearningSyncLocallyBlocked(context: Context): Boolean {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return false
        val prefs = engagementPrefs(context)
        return prefs.getBoolean("cloud_learning_sync_blocked_$uid", false) ||
            prefs.getString("cloud_learning_sync_blocked_uid", null) == uid
    }

    fun shouldRefreshCloudSyncConsent(context: Context): Boolean {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return false
        if (cloudLearningSyncLocallyBlocked(context)) return false
        val prefs = engagementPrefs(context)
        val checkedUid = prefs.getString("cloud_consent_checked_uid", null)
        val lastCheck = prefs.getLong("cloud_consent_check_at", 0L)
        val now = System.currentTimeMillis()
        val attemptUid = prefs.getString("cloud_consent_attempt_uid", null)
        val lastAttempt = prefs.getLong("cloud_consent_attempt_at", 0L)
        if (attemptUid == uid && now - lastAttempt < 15L * 60L * 1000L) return false
        return checkedUid != uid || now - lastCheck >= 15L * 60L * 1000L
    }

    fun markCloudConsentCheckAttempt(context: Context, uid: String) {
        engagementPrefs(context).edit()
            .putString("cloud_consent_attempt_uid", uid)
            .putLong("cloud_consent_attempt_at", System.currentTimeMillis()).apply()
    }

    fun markCloudConsentChecked(context: Context, uid: String) {
        val now = System.currentTimeMillis()
        engagementPrefs(context).edit()
            .putString("cloud_consent_checked_uid", uid)
            .putLong("cloud_consent_check_at", now)
            .putString("cloud_consent_attempt_uid", uid)
            .putLong("cloud_consent_attempt_at", now).apply()
    }

    fun shouldAttemptCloudModelSync(context: Context): Boolean {
        val prefs = engagementPrefs(context)
        val lastAttempt = prefs.getLong("cloud_model_sync_attempt_at", 0L)
        return System.currentTimeMillis() - lastAttempt >= 15L * 60L * 1000L
    }

    fun markCloudModelSyncAttempt(context: Context) {
        engagementPrefs(context).edit()
            .putLong("cloud_model_sync_attempt_at", System.currentTimeMillis()).apply()
    }

    fun markCloudModelSyncSuccess(context: Context) {
        engagementPrefs(context).edit()
            .putLong("cloud_model_sync_success_at", System.currentTimeMillis()).apply()
    }

    fun localAdaptiveRankerModel(context: Context): JSONObject? {
        val model = adaptiveModel(context) ?: return null
        return model.takeIf { (it.optJSONObject("weights")?.length() ?: 0) > 0 }
    }

    /** Import only model weights/aggregate metrics; local event watermarks never cross devices. */
    fun importAdaptiveRankerModel(context: Context, remote: JSONObject?): Boolean {
        remote ?: return false
        val imported = runCatching { JSONObject(remote.toString()) }.getOrNull() ?: return false
        val remoteWeights = imported.optJSONObject("weights") ?: return false
        val existing = adaptiveModel(context)
        val existingWeights = existing?.optJSONObject("weights")
        val mergedWeights = JSONObject()
        val aggregateFeatures = setOf(
            "bias", "has_thumbnail", "query_overlap", "history_overlap",
            "negative_history_overlap", "creator_affinity", "topic_affinity",
            "freshness", "popularity", "novelty"
        )
        for (surface in listOf("home", "shorts")) {
            val merged = JSONObject()
            val local = existingWeights?.optJSONObject(surface)
            if (local != null) {
                val keys = local.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    // Preserve this device's private lexical preferences.
                    if (key !in aggregateFeatures &&
                        !key.matches(Regex("surface:(home|shorts)")) &&
                        !key.matches(Regex("duration:(unknown|short|medium|long)"))) {
                        merged.put(key, local.optDouble(key))
                    }
                }
            }
            val remote = remoteWeights.optJSONObject(surface)
            if (remote != null) {
                val keys = remote.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    merged.put(key, remote.optDouble(key))
                }
            }
            if (merged.length() > 0) mergedWeights.put(surface, merged)
        }
        imported.put("weights", mergedWeights)
        val training = imported.optJSONObject("training") ?: return false
        for (surface in listOf("home", "shorts")) {
            training.optJSONObject(surface)?.let { row ->
                row.put("last_event_at", 0L)
                    .put("updated", false).put("promoted", false)
                    .put("rejected", false).put("rebuilt", false)
            }
        }
        imported.put("training", training)
        return saveAdaptiveRankerModel(context, imported)
    }

    /**
     * Persists only bounded local ranking weights and aggregate training
     * counts. Raw account events live in Firestore; anonymous events are session-only.
     */
    fun saveAdaptiveRankerModel(context: Context, candidate: JSONObject?): Boolean {
        candidate ?: return false
        if (candidate.toString().length > 64 * 1024 ||
            candidate.optInt("version") != 1 ||
            candidate.optString("algorithm") != "mobster_local_pairwise_v1") return false
        val sourceWeights = candidate.optJSONObject("weights") ?: return false
        val safeWeights = JSONObject()
        var totalWeights = 0
        for (surface in listOf("home", "shorts")) {
            val source = sourceWeights.optJSONObject(surface) ?: continue
            val safe = JSONObject()
            val keys = source.keys()
            while (keys.hasNext() && totalWeights < 400) {
                val key = keys.next()
                if (key.length !in 1..120) continue
                val value = source.optDouble(key, Double.NaN)
                if (!value.isFinite()) continue
                safe.put(key, value.coerceIn(-5.0, 5.0))
                totalWeights++
            }
            if (safe.length() > 0) safeWeights.put(surface, safe)
        }
        val training = candidate.optJSONObject("training") ?: JSONObject()
        val safeTraining = JSONObject()
        for (surface in listOf("home", "shorts")) {
            val row = training.optJSONObject(surface) ?: continue
            safeTraining.put(surface, JSONObject()
                .put("examples", row.optInt("examples").coerceIn(0, 100_000))
                .put("positive", row.optInt("positive").coerceIn(0, 100_000))
                .put("negative", row.optInt("negative").coerceIn(0, 100_000))
                .put("pairs", row.optInt("pairs").coerceIn(0, 100_000))
                .put("updated", row.optBoolean("updated"))
                .put("promoted", row.optBoolean("promoted"))
                .put("rejected", row.optBoolean("rejected"))
                .put("rebuilt", row.optBoolean("rebuilt"))
                .put("candidate_accuracy", row.optDouble("candidate_accuracy", Double.NaN)
                    .takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: JSONObject.NULL)
                .put("incumbent_accuracy", row.optDouble("incumbent_accuracy", Double.NaN)
                    .takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: JSONObject.NULL)
                .put("holdout_pairs", row.optInt("holdout_pairs").coerceIn(0, 100_000))
                .put("candidate_loss", row.optDouble("candidate_loss", Double.NaN)
                    .takeIf { it.isFinite() && it >= 0.0 }?.coerceAtMost(100.0) ?: JSONObject.NULL)
                .put("incumbent_loss", row.optDouble("incumbent_loss", Double.NaN)
                    .takeIf { it.isFinite() && it >= 0.0 }?.coerceAtMost(100.0) ?: JSONObject.NULL)
                .put("last_event_at", row.optLong("last_event_at").coerceAtLeast(0L)))
        }
        if (safeTraining.length() == 0) return false
        val safeModel = JSONObject()
            .put("version", 1)
            .put("algorithm", "mobster_local_pairwise_v1")
            .put("trained_at", candidate.optString("trained_at").take(40))
            .put("weights", safeWeights)
            .put("training", safeTraining)
        return engagementPrefs(context).edit()
            .putString(ADAPTIVE_MODEL, safeModel.toString()).commit()
    }

    private fun prefsModel(context: Context): JSONObject? = runCatching {
        engagementPrefs(context)
            .getString(REFERENCE_MODEL, null)?.let(::JSONObject)
    }.getOrNull()

    fun referenceRankerSummary(context: Context): String {
        val model = prefsModel(context)
            ?: return "Using Mobster's on-device learner; no VidMate reference model is installed."
        val weights = model.optJSONObject("weights") ?: return "Reference model file is invalid."
        val surfaces = listOf("home", "shorts").filter {
            (weights.optJSONObject(it)?.length() ?: 0) > 0
        }
        val training = model.optJSONObject("training")
        val sessions = training?.optInt("valid_sessions", model.optInt("sessions")) 
            ?: model.optInt("sessions")
        val surfaceLabel = surfaces.joinToString(" and ") {
            if (it == "home") "Home" else "Shorts"
        }
        return if (surfaces.isEmpty()) "Reference model has no supported feed weights."
        else "Reference model installed for $surfaceLabel · $sessions captured sessions."
    }

    /** Installs weights distilled from actual VidMate feed-order observations. */
    fun installReferenceRankerModel(context: Context, rawModel: String): Boolean {
        if (rawModel.length > 512 * 1024) return false
        val model = runCatching { JSONObject(rawModel) }.getOrNull() ?: return false
        if (model.optInt("version") != 1) return false
        val weights = model.optJSONObject("weights") ?: return false
        val hasSurfaceWeights = listOf("home", "shorts").any { surface ->
            val objectWeights = weights.optJSONObject(surface)
            objectWeights != null && objectWeights.length() > 0
        }
        if (!hasSurfaceWeights) return false
        engagementPrefs(context).edit()
            .putString(REFERENCE_MODEL, model.toString()).apply()
        return true
    }

    fun isLiked(context: Context, url: String): Boolean = MobsterCloudInteractions.isLiked(url)

    fun isDisliked(context: Context, url: String): Boolean = MobsterCloudInteractions.isDisliked(url)

    fun isSaved(context: Context, url: String): Boolean = MobsterCloudInteractions.isSaved(url)

    fun satisfaction(context: Context, url: String, surface: String = "home"): String =
        MobsterCloudInteractions.satisfaction(url, surface)

    /** Explicit, reversible satisfaction feedback; never inferred from watch time. */
    fun setSatisfaction(
        context: Context, url: String, title: String, creator: String = "",
        platform: String = "", surface: String = "home", duration: Long = 0L,
        position: Int = -1, thumbnail: String = "", positive: Boolean
    ): String {
        if (url.isBlank() || !MobsterCloudInteractions.ensureSignedIn(
                context, if (positive) "satisfaction_positive" else "satisfaction_negative",
                url, title, creator, platform, thumbnail, surface
            )) return ""
        val selected = if (positive) "positive" else "negative"
        val next = MobsterCloudInteractions.setSatisfaction(context, url, surface, selected)
        val eventType = if (next.isBlank()) "undo_satisfaction"
            else if (positive) "satisfied" else "not_satisfied"
        record(context, eventType, url, title, creator, platform,
            duration = duration, surface = surface, position = position, thumbnail = thumbnail)
        return next
    }

    fun toggleReaction(context: Context, type: String, url: String, title: String,
                       creator: String = "", platform: String = "", topic: String = "",
                       surface: String = "home", duration: Long = 0L, position: Int = -1,
                       thumbnail: String = ""): Boolean {
        require(type == "like" || type == "dislike")
        if (!MobsterCloudInteractions.ensureSignedIn(context, type, url, title, creator, platform, thumbnail = thumbnail)) return false
        val wasSelected = if (type == "like") MobsterCloudInteractions.isLiked(url)
            else MobsterCloudInteractions.isDisliked(url)
        val selected = !wasSelected
        val entry = WatchHistoryEntry(url, title, thumbnail, creator, platform)
        if (type == "like") MobsterCloudInteractions.setLiked(context, entry, selected)
        else MobsterCloudInteractions.setDisliked(context, entry, selected)
        if (selected) record(context, type, url, title, creator, platform, topic,
            duration = duration, surface = surface, position = position, thumbnail = thumbnail)
        else record(context, "un$type", url, title, creator, platform, topic,
            duration = duration, surface = surface, position = position, thumbnail = thumbnail)
        return selected
    }

    fun toggleSaved(context: Context, url: String, title: String,
                    creator: String = "", platform: String = "", topic: String = "",
                    surface: String = "home", duration: Long = 0L, position: Int = -1,
                    thumbnail: String = ""): Boolean {
        if (!MobsterCloudInteractions.ensureSignedIn(context, "save", url, title, creator, platform, thumbnail = thumbnail)) return false
        val saved = !MobsterCloudInteractions.isSaved(url)
        MobsterCloudInteractions.setSaved(context, WatchHistoryEntry(
            url, title, thumbnail, creator, platform
        ), saved)
        record(context, if (saved) "save" else "unsave", url, title, creator, platform, topic,
            duration = duration, surface = surface, position = position, thumbnail = thumbnail)
        return saved
    }

    fun savedEntries(context: Context): List<WatchHistoryEntry> = MobsterCloudInteractions.savedEntries()
    fun likedEntries(context: Context): List<WatchHistoryEntry> = MobsterCloudInteractions.likedEntries()

    fun importSavedFromCloud(context: Context, url: String, title: String, creator: String,
                              platform: String, savedAt: Long) {
        if (!url.startsWith("https://") && !url.startsWith("http://")) return
        MobsterCloudInteractions.setSaved(
            context,
            WatchHistoryEntry(url, title, uploader = creator, platform = platform, watchedAt = savedAt),
            true
        )
    }


    fun removeSaved(context: Context, url: String) {
        val old = MobsterCloudInteractions.savedEntries().firstOrNull { it.url == url } ?: return
        MobsterCloudInteractions.setSaved(context, old, false)
        record(context, "unsave", url, old.title, old.uploader, old.platform)
    }

    fun removeLike(context: Context, url: String) {
        val old = MobsterCloudInteractions.likedEntries().firstOrNull { it.url == url } ?: return
        MobsterCloudInteractions.setLiked(context, old, false)
        record(context, "unlike", url, old.title, old.uploader, old.platform)
    }

}
