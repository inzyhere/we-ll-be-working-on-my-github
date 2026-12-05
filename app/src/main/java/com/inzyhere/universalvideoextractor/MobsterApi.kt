package com.inzyhere.universalvideoextractor

import android.content.Context
import android.net.Uri

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.storage.FirebaseStorage
import com.google.firebase.storage.StorageMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/**
 * Build the cross-client Pulse key from a provider namespace and its stable,
 * provider-native broadcast ID. Hashing avoids collisions caused by replacing
 * punctuation or truncating long provider IDs in a shared Firestore key.
 *
 * Keep this algorithm and input normalization identical in every Mobster client.
 * PeerTube callers must first qualify the UUID/shortUUID with the canonical
 * instance hostname using mobsterPulseProviderStreamId. This is an identity
 * key only; it does not prove that the broadcast is live.
 */
internal fun mobsterPulseStreamId(provider: String, externalStreamId: String): String? {
    val canonicalProvider = provider.trim().lowercase(Locale.ROOT)
    val canonicalStreamId = externalStreamId.trim()
    if (!canonicalProvider.matches(Regex("[a-z0-9._-]{1,80}")) ||
        canonicalStreamId.isBlank() || canonicalStreamId.length > 2048) return null
    val digest = MessageDigest.getInstance("SHA-256")
        .digest("$canonicalProvider\n$canonicalStreamId".toByteArray(Charsets.UTF_8))
        .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
    return "live_$digest"
}

/**
 * Preserve the provider-native ID for existing adapters. PeerTube IDs are
 * only globally unique within an instance, so qualify them with the verified
 * HTTPS instance hostname before deriving the cross-client Pulse key.
 */
internal fun mobsterPulseProviderStreamId(
    provider: String,
    externalStreamId: String,
    pageUrl: String
): String? {
    val canonicalProvider = provider.trim().lowercase(Locale.ROOT)
    val nativeId = externalStreamId.trim()
    if (!canonicalProvider.matches(Regex("[a-z0-9._-]{1,80}")) ||
        nativeId.isBlank() || nativeId.length > 2048) return null
    if (canonicalProvider != "peertube") return nativeId

    val uri = runCatching { Uri.parse(pageUrl.trim()) }.getOrNull() ?: return null
    val host = uri.host?.lowercase(Locale.ROOT) ?: return null
    val authority = uri.authority?.lowercase(Locale.ROOT) ?: return null
    if (uri.scheme?.lowercase(Locale.ROOT) != "https" || uri.port !in listOf(-1, 443) ||
        (authority != host && authority != "$host:443")) return null
    if (!host.matches(Regex("(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")) ||
        host.matches(Regex("\\d{1,3}(?:\\.\\d{1,3}){3}")) ||
        host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local")) return null

    val match = Regex("^/videos/watch/([A-Za-z0-9_-]{6,64})/?$").matchEntire(uri.path.orEmpty())
        ?: return null
    val pageVideoId = match.groupValues[1]
    if (pageVideoId != nativeId) return null
    return "$host/$pageVideoId"
}

data class MobsterPublicProfile(
    val username: String,
    val displayName: String,
    val bio: String,
    val photoPath: String,
    val relationship: String,
    val visibility: String
)

data class MobsterDiscoverableUser(
    val username: String,
    val displayName: String,
    val visibility: String,
    val relationship: String
)

data class MobsterDiscoverableUserPage(
    val users: List<MobsterDiscoverableUser>,
    val nextCursor: String?
)

data class MobsterGlobalVideo(
    val contentId: String,
    val providerId: String,
    val providerContentId: String,
    val canonicalUrl: String,
    val title: String,
    val description: String,
    val creatorName: String,
    val creatorId: String,
    val thumbnailUrl: String,
    val publishedAt: String?,
    val contentType: String,
    val liveState: String,
    val availabilityState: String
)

data class MobsterGlobalVideoPage(
    val items: List<MobsterGlobalVideo>,
    val nextCursor: String?
)

data class MobsterFollowRequest(
    val username: String,
    val displayName: String,
    val requestedAt: String?
)

data class MobsterFollowInbox(val requests: List<MobsterFollowRequest>)

data class MobsterCreatorMediaFeedItem(
    val mediaId: String,
    val title: String,
    val description: String,
    val contentType: String,
    val sizeBytes: Long,
    val creatorUsername: String,
    val creatorDisplayName: String,
    val creatorPhotoPath: String,
    val publishedAt: String?,
    val playbackUrl: String
)

data class MobsterCreatorMedia(
    val mediaId: String,
    val title: String,
    val description: String,
    val fileName: String,
    val contentType: String,
    val sizeBytes: Long,
    val uploadState: String,
    val processingState: String,
    val rightsState: String,
    val safetyState: String,
    val moderationState: String,
    val publicationState: String,
    val detectedContainer: String?,
    val failureCode: String?
)

data class MobsterPost(
    val postId: String, val type: String, val text: String, val mediaPath: String?,
    val mediaContentType: String?, val mediaSize: Long?, val createdAt: String?,
    val likeCount: Long = 0L, val likedByViewer: Boolean = false,
    val commentCount: Long = 0L
)
data class MobsterPostPage(
    val username: String, val displayName: String, val photoPath: String,
    val posts: List<MobsterPost>, val nextCursor: String?,
    val postCount: Long = 0L, val followerCount: Long = 0L, val followingCount: Long = 0L
)
data class MobsterFeedPost(
    val post: MobsterPost,
    val authorUsername: String,
    val authorDisplayName: String,
    val authorPhotoPath: String
)
data class MobsterFeedPage(val posts: List<MobsterFeedPost>, val nextCursor: String?)

data class MobsterPostComment(
    val commentId: String,
    val postId: String,
    val text: String,
    val createdAt: String?,
    val authorUsername: String,
    val authorDisplayName: String,
    val canDelete: Boolean
)
data class MobsterCommentPage(val comments: List<MobsterPostComment>, val nextCursor: String?)

data class MobsterNotification(
    val id: String,
    val type: String,
    val actorUid: String?,
    val actorUsername: String?,
    val actorDisplayName: String?,
    val entityId: String?,
    val preview: String?,
    val readAt: String?,
    val createdAt: String?
)

data class MobsterNotificationPage(
    val items: List<MobsterNotification>,
    val nextCursor: String?,
    val unreadCountInPage: Int
)

data class MobsterNotificationPreferences(
    val pushEnabled: Boolean = true,
    val newFollower: Boolean = true,
    val followRequest: Boolean = true,
    val followAccepted: Boolean = true,
    val postComment: Boolean = true,
    val postLike: Boolean = true
)

data class MobsterPulseMoment(
    val momentId: String,
    val streamId: String,
    val expressionCounts: Map<String, Int>,
    val participantCount: Int,
    val expiresAt: String?,
    val audienceVisible: Boolean = false
)

object MobsterApi {
    // Firebase Functions default region. The function must be deployed before requests can succeed.
    private const val BASE_URL = "https://us-central1-mobster-cac5b.cloudfunctions.net/mobsterApiV1"
    private const val BACKEND_BASE_URL = "https://mobster-platform-api.onrender.com"

    private suspend fun request(
        method: String,
        path: String,
        body: JSONObject? = null,
        forceRefreshToken: Boolean = false,
        readTimeoutMs: Int = 15_000,
        expectedUid: String? = null,
        baseUrl: String = BASE_URL
    ): JSONObject = withContext(Dispatchers.IO) {
        val user = FirebaseAuth.getInstance().currentUser
            ?: throw IllegalStateException("Sign in to your Mobster account first.")
        if (expectedUid != null && user.uid != expectedUid) {
            throw IllegalStateException("The signed-in account changed. Retry this action from the active account.")
        }
        val token = user.getIdToken(forceRefreshToken).await().token
            ?: throw IllegalStateException("Could not obtain a Mobster access token.")
        if (expectedUid != null && FirebaseAuth.getInstance().currentUser?.uid != expectedUid) {
            throw IllegalStateException("The signed-in account changed. Retry this action from the active account.")
        }
        val connection = (URL(baseUrl + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 10_000
            readTimeout = readTimeoutMs
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        try {
            if (body != null) connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val contentType = connection.contentType.orEmpty()
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val raw = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val trimmed = raw.trimStart()
            val looksLikeJson = contentType.contains("json", ignoreCase = true) ||
                trimmed.startsWith("{") || trimmed.startsWith("[")
            val envelope = if (trimmed.isBlank()) JSONObject() else if (looksLikeJson) {
                runCatching { JSONObject(trimmed) }.getOrElse {
                    throw IllegalStateException("Mobster server returned invalid JSON (HTTP $status).")
                }
            } else {
                val pageHint = when {
                    trimmed.startsWith("<") -> "an HTML page"
                    contentType.isNotBlank() -> "content type $contentType"
                    else -> "a non-JSON response"
                }
                throw IllegalStateException(
                    "Mobster server returned $pageHint (HTTP $status). " +
                        "The Firebase backend endpoint may be missing, undeployed, or misconfigured. " +
                        "Firebase sign-in may have succeeded, but Mobster could not load your account."
                )
            }
            if (status !in 200..299) {
                val error = envelope.optJSONObject("error")
                throw IllegalStateException(error?.optString("message")?.takeIf { it.isNotBlank() }
                    ?: "Mobster request failed (HTTP $status).")
            }
            envelope.optJSONObject("data") ?: envelope
        } finally {
            connection.disconnect()
        }
    }

    private fun usernamePath(username: String): String =
        URLEncoder.encode(username.trim().removePrefix("@"), "UTF-8").replace("+", "%20")

    private fun parsePulseMoment(value: JSONObject): MobsterPulseMoment {
        val counts = value.optJSONObject("expressionCounts") ?: JSONObject()
        val parsedCounts = buildMap {
            val keys = counts.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                put(key, counts.optInt(key).coerceAtLeast(0))
            }
        }
        return MobsterPulseMoment(
            momentId = value.optString("momentId"),
            streamId = value.optString("streamId"),
            expressionCounts = parsedCounts,
            participantCount = value.optInt("participantCount").coerceAtLeast(0),
            expiresAt = value.optString("expiresAt").takeIf(String::isNotBlank)
        )
    }

    private fun pulseStreamPath(streamId: String): String =
        URLEncoder.encode(streamId, "UTF-8").replace("+", "%20")

    suspend fun activePulseParticipation(streamId: String): Set<String> {
        val data = request("GET", "/v1/live/${pulseStreamPath(streamId)}/pulse")
        val moments = data.optJSONArray("moments") ?: return emptySet()
        return buildSet {
            for (index in 0 until moments.length()) {
                val moment = moments.optJSONObject(index) ?: continue
                if (moment.optBoolean("viewerParticipating")) {
                    val momentId = moment.optString("momentId")
                    if (momentId.isNotBlank()) add(momentId)
                }
            }
        }
    }

    suspend fun startPulse(streamId: String, provider: String, providerStreamId: String, expression: String): MobsterPulseMoment {
        val data = request("POST", "/v1/live/${pulseStreamPath(streamId)}/pulse",
            JSONObject().put("expression", expression).put("provider", provider).put("providerStreamId", providerStreamId))
        return parsePulseMoment(data)
    }

    suspend fun joinPulse(streamId: String, momentId: String, provider: String, providerStreamId: String, expression: String): MobsterPulseMoment {
        val data = request("POST",
            "/v1/live/${pulseStreamPath(streamId)}/pulse/${URLEncoder.encode(momentId, "UTF-8")}/join",
            JSONObject().put("expression", expression).put("provider", provider).put("providerStreamId", providerStreamId))
        return parsePulseMoment(data)
    }

    suspend fun leavePulse(streamId: String, momentId: String): JSONObject =
        request("DELETE",
            "/v1/live/${pulseStreamPath(streamId)}/pulse/${URLEncoder.encode(momentId, "UTF-8")}/participation")

    suspend fun syncPrivateAccountProfile(expectedUid: String? = null): JSONObject =
        request("POST", "/v1/me/account-profile", expectedUid = expectedUid, baseUrl = BACKEND_BASE_URL)

    /** Permanently deletes the signed-in Mobster account after server-verified recent reauthentication. */
    suspend fun deleteAccount(expectedUid: String? = null): JSONObject = request(
        "DELETE",
        "/v1/me/account",
        forceRefreshToken = true,
        readTimeoutMs = 130_000,
        expectedUid = expectedUid
    )

    suspend fun claimUsername(username: String, expectedUid: String? = null): JSONObject =
        request("POST", "/v1/me/username", JSONObject().put("username", username), expectedUid = expectedUid, baseUrl = BACKEND_BASE_URL)

    suspend fun myProfile(expectedUid: String? = null): JSONObject =
        runCatching { request("GET", "/v1/me/profile", expectedUid = expectedUid, baseUrl = BACKEND_BASE_URL) }
            .getOrElse { request("GET", "/v1/me/profile", expectedUid = expectedUid) }

    /** Confirms a post that may have been committed even if its publish response was lost. */
    suspend fun myPost(postId: String, expectedUid: String? = null): MobsterPost {
        val data = request(
            "GET", "/v1/me/posts/${URLEncoder.encode(postId, "UTF-8")}",
            expectedUid = expectedUid
        )
        return MobsterPost(
            data.optString("postId"), data.optString("type"), data.optString("text"),
            data.optString("mediaPath").takeIf(String::isNotBlank),
            data.optString("mediaContentType").takeIf(String::isNotBlank),
            data.optLong("mediaSize").takeIf { data.has("mediaSize") && !data.isNull("mediaSize") },
            null
        )
    }

    suspend fun setProfilePicture(objectPath: String, expectedUid: String? = null): JSONObject =
        request(
            "PUT",
            "/v1/me/profile-picture",
            JSONObject().put("objectPath", objectPath),
            expectedUid = expectedUid
        )

    suspend fun removeProfilePicture(): JSONObject =
        request("DELETE", "/v1/me/profile-picture")

    suspend fun updateProfile(
        displayName: String,
        bio: String,
        visibility: String,
        discoverable: Boolean,
        expectedUid: String? = null
    ): JSONObject = request(
        "PATCH",
        "/v1/me/profile",
        JSONObject()
            .put("displayName", displayName.trim())
            .put("bio", bio.trim())
            .put("visibility", visibility)
            .put("discoverable", discoverable),
        expectedUid = expectedUid
    )

    suspend fun findProfile(username: String, expectedUid: String? = null): MobsterPublicProfile {
        val data = request("GET", "/v1/profiles/${usernamePath(username)}", expectedUid = expectedUid)
        return MobsterPublicProfile(
            username = data.optString("username"),
            displayName = data.optString("displayName"),
            bio = data.optString("bio"),
            photoPath = data.optString("photoPath"),
            relationship = data.optString("relationship", "none"),
            visibility = data.optString("visibility", "private")
        )
    }

    suspend fun follow(username: String, follow: Boolean, expectedUid: String? = null): String {
        val data = request(
            if (follow) "POST" else "DELETE",
            "/v1/profiles/${usernamePath(username)}/follow",
            expectedUid = expectedUid
        )
        return when (data.optString("status")) {
            "not_following" -> "none"
            "following" -> "following"
            "requested" -> "requested"
            else -> throw IllegalStateException("The follow relationship could not be updated.")
        }
    }

    /** Search only explicitly discoverable usernames; never searches private contact details. */
    suspend fun discoverUsers(
        query: String,
        cursor: String? = null,
        limit: Int = 20,
        expectedUid: String? = null
    ): MobsterDiscoverableUserPage {
        val normalized = query.trim().removePrefix("@").lowercase(Locale.ROOT)
        require(normalized.matches(Regex("[a-z0-9_]{2,20}"))) {
            "Enter at least two letters, numbers or underscores."
        }
        require(limit in 1..30) { "User search page size must be between 1 and 30." }
        val path = buildString {
            append("/v1/discover/users?q=").append(URLEncoder.encode(normalized, "UTF-8"))
            append("&limit=").append(limit)
            if (!cursor.isNullOrBlank()) {
                append("&cursor=").append(URLEncoder.encode(cursor, "UTF-8"))
            }
        }
        val data = request("GET", path, expectedUid = expectedUid)
        val array = data.optJSONArray("users") ?: JSONArray()
        val users = (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val username = item.optString("username").takeIf(String::isNotBlank) ?: return@mapNotNull null
            MobsterDiscoverableUser(
                username = username,
                displayName = item.optString("displayName"),
                visibility = item.optString("visibility", "private"),
                relationship = item.optString("relationship", "none")
            )
        }
        return MobsterDiscoverableUserPage(
            users = users,
            nextCursor = data.optString("nextCursor").takeIf(String::isNotBlank)
        )
    }

    /** Search the backend's allowlisted global video providers using a signed-in account. */
    suspend fun discoverVideos(
        query: String,
        cursor: String? = null,
        limit: Int = 20,
        regionCode: String = "IN",
        language: String? = null,
        expectedUid: String? = null
    ): MobsterGlobalVideoPage {
        require(query.trim().length in 2..200) { "Enter at least two characters to search videos." }
        require(limit in 1..20) { "Video search page size must be between 1 and 20." }
        val path = buildString {
            append("/v1/discover/videos?q=").append(URLEncoder.encode(query.trim(), "UTF-8"))
            append("&limit=").append(limit)
            append("&region=").append(URLEncoder.encode(regionCode, "UTF-8"))
            if (!language.isNullOrBlank()) {
                append("&lang=").append(URLEncoder.encode(language, "UTF-8"))
            }
            if (!cursor.isNullOrBlank()) {
                append("&cursor=").append(URLEncoder.encode(cursor, "UTF-8"))
            }
        }
        val data = request("GET", path, expectedUid = expectedUid)
        val array = data.optJSONArray("items") ?: JSONArray()
        val items = (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val url = item.optString("canonicalUrl")
            if (!url.startsWith("https://www.youtube.com/watch?v=")) return@mapNotNull null
            MobsterGlobalVideo(
                contentId = item.optString("contentId"),
                providerId = item.optString("providerId"),
                providerContentId = item.optString("providerContentId"),
                canonicalUrl = url,
                title = item.optString("title"),
                description = item.optString("description"),
                creatorName = item.optString("creatorName"),
                creatorId = item.optString("creatorId"),
                thumbnailUrl = item.optString("thumbnailUrl"),
                publishedAt = item.optString("publishedAt").takeIf(String::isNotBlank),
                contentType = item.optString("contentType", "video"),
                liveState = item.optString("liveState", "none"),
                availabilityState = item.optString("availabilityState", "unknown")
            )
        }
        return MobsterGlobalVideoPage(
            items = items,
            nextCursor = data.optString("nextCursor").takeIf(String::isNotBlank)
        )
    }

    suspend fun block(username: String, blocked: Boolean) {
        request(if (blocked) "POST" else "DELETE",
            "/v1/me/blocks/${usernamePath(username)}")
    }

    suspend fun blockedUsers(): List<MobsterFollowRequest> {
        val data = request("GET", "/v1/me/blocks")
        val array = data.optJSONArray("blocked") ?: JSONArray()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            MobsterFollowRequest(item.optString("username"), item.optString("displayName"), null)
        }
    }

    /** Refresh a private, owner-only following snapshot without blocking feed startup. */
    suspend fun refreshFollowingRecommendations(context: Context) {
        if (FirebaseAuth.getInstance().currentUser == null ||
            !FeedEngagement.shouldRefreshFollowedCreators(context)) return
        FeedEngagement.markFollowedCreatorsRefreshAttempt(context)
        val data = request("GET", "/v1/me/following")
        val array = data.optJSONArray("followed") ?: JSONArray()
        val names = buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                item.optString("username").takeIf { it.isNotBlank() }?.let { add(it) }
                item.optString("displayName").takeIf { it.isNotBlank() }?.let { add(it) }
            }
        }.distinct().take(400)
        FeedEngagement.saveFollowedCreators(context, names)
    }

    suspend fun report(username: String, reason: String, details: String) {
        request("POST", "/v1/profiles/${usernamePath(username)}/report",
            JSONObject().put("reason", reason).put("details", details))
    }

    suspend fun recommendationModel(): JSONObject =
        request("GET", "/v1/me/recommendation-model")

    private fun cloudSafeRecommendationModel(model: JSONObject): JSONObject? {
        val cloudSafe = JSONObject(model.toString())
        val sourceWeights = cloudSafe.optJSONObject("weights") ?: return null
        val safeWeights = JSONObject()
        val fixedFeatures = setOf(
            "bias", "has_thumbnail", "query_overlap", "history_overlap",
            "negative_history_overlap", "creator_affinity", "topic_affinity",
            "freshness", "popularity", "novelty", "followed_creator",
            "friend_share_signal", "friend_like_signal", "content_quality",
            "playability", "language_match"
        )
        for (surface in listOf("home", "shorts")) {
            val source = sourceWeights.optJSONObject(surface) ?: continue
            val safe = JSONObject()
            val keys = source.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (key in fixedFeatures || key.matches(Regex("surface:(home|shorts)")) ||
                    key.matches(Regex("duration:(unknown|short|medium|long)"))) {
                    safe.put(key, source.optDouble(key))
                }
            }
            if (safe.length() > 0) safeWeights.put(surface, safe)
        }
        if (safeWeights.length() == 0) return null
        cloudSafe.put("weights", safeWeights)
        // Device event timestamps are local watermarks, not cross-device data.
        val training = cloudSafe.optJSONObject("training") ?: JSONObject()
        for (surface in listOf("home", "shorts")) {
            training.optJSONObject(surface)?.put("last_event_at", 0L)
        }
        cloudSafe.put("training", training)
        return cloudSafe
    }

    suspend fun setRecommendationModelSync(enabled: Boolean, model: JSONObject? = null): JSONObject {
        val body = JSONObject().put("enabled", enabled)
        if (model != null) {
            // Only non-identifying aggregate weights leave the device. Lexical
            // word/creator/platform feature keys remain local even with sync consent.
            cloudSafeRecommendationModel(model)?.let { body.put("model", it) }
        }
        return request("PUT", "/v1/me/recommendation-model", body)
    }

    /** Retry an offline opt-out; the local block stays active until the cloud tombstone is confirmed. */
    suspend fun retryCloudLearningRevocation(context: Context) {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        if (!FeedEngagement.hasPendingCloudRevocation(context)) return
        setRecommendationModelSync(false, null)
        FeedEngagement.setCloudLearningSyncEnabled(
            context, false, uid, blockLocallyOnDisable = false
        )
        FeedEngagement.setCloudRevocationPending(context, false, uid)
    }

    /** Fetch account-level consent so a new signed-in device honors the owner's existing choice. */
    suspend fun refreshCloudLearningConsent(context: Context) {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        if (!FeedEngagement.shouldRefreshCloudSyncConsent(context)) return
        FeedEngagement.markCloudConsentCheckAttempt(context, uid)
        val remote = recommendationModel()
        if (remote.optBoolean("configured")) {
            val enabled = remote.optBoolean("enabled")
            FeedEngagement.setCloudLearningSyncEnabled(
                context, enabled, uid, blockLocallyOnDisable = false
            )
            if (!enabled) FeedEngagement.setCloudRevocationPending(context, false, uid)
        } else {
            FeedEngagement.markCloudConsentChecked(context, uid)
            if (FeedEngagement.hasPendingCloudRevocation(context)) {
                FeedEngagement.setCloudRevocationPending(context, false, uid)
            }
        }
    }

    /** Sync only the bounded model snapshot; raw watch/search events never leave the device. */
    suspend fun syncRecommendationModel(context: Context) {
        if (!FeedEngagement.cloudLearningSyncEnabled(context) ||
            !FeedEngagement.shouldAttemptCloudModelSync(context)) return
        FeedEngagement.markCloudModelSyncAttempt(context)
        val remote = recommendationModel()
        val local = FeedEngagement.localAdaptiveRankerModel(context)
        if (!remote.optBoolean("enabled")) {
            if (remote.optBoolean("configured")) {
                // A revocation from another device must not be silently re-enabled.
                FeedEngagement.setCloudLearningSyncEnabled(
                    context, false, FirebaseAuth.getInstance().currentUser?.uid,
                    blockLocallyOnDisable = false
                )
            } else {
                setRecommendationModelSync(true, local)
            }
            FeedEngagement.markCloudModelSyncSuccess(context)
            return
        }
        val cloud = remote.optJSONObject("model")
        val localTime = local?.optString("trained_at").orEmpty()
        val cloudTime = cloud?.optString("trained_at").orEmpty()
        when {
            cloud != null && (local == null || cloudTime > localTime) -> {
                FeedEngagement.importAdaptiveRankerModel(context, cloud)
            }
            local != null && (cloud == null || localTime > cloudTime) -> {
                setRecommendationModelSync(true, local)
            }
        }
        FeedEngagement.markCloudModelSyncSuccess(context)
    }

    suspend fun publishRecommendationModelIfPromoted(context: Context, model: JSONObject?) {
        if (!FeedEngagement.cloudLearningSyncEnabled(context) ||
            !FeedEngagement.shouldAttemptCloudModelSync(context) || model == null) return
        val training = model.optJSONObject("training") ?: return
        val changed = listOf("home", "shorts").any { surface ->
            training.optJSONObject(surface)?.optBoolean("updated") == true
        }
        if (changed) {
            FeedEngagement.markCloudModelSyncAttempt(context)
            setRecommendationModelSync(true, model)
            FeedEngagement.markCloudModelSyncSuccess(context)
        }
    }

    /** Publish a text-only post. Media fields are intentionally not accepted here. */
    suspend fun publishTextPost(text: String): MobsterPost {
        require(text.isNotBlank() && text.length <= 2000) { "Text posts must contain 1–2000 characters." }
        val expectedUid = FirebaseAuth.getInstance().currentUser?.uid
            ?: throw IllegalStateException("Sign in to your Mobster account first.")
        val postId = UUID.randomUUID().toString()
        val data = try {
            request("POST", "/v1/me/posts", JSONObject()
                .put("type", "text").put("text", text.trim()).put("postId", postId),
                expectedUid = expectedUid)
        } catch (error: Exception) {
            val confirmed = try { myPost(postId, expectedUid) } catch (_: Exception) { null }
            if (confirmed != null) return confirmed
            throw error
        }
        return MobsterPost(data.optString("postId"), data.optString("type"),
            data.optString("text"), null, null, null, null)
    }

    /** Upload audio, then let the API verify Storage metadata before publishing its post document. */
    suspend fun publishAudioPost(context: Context, uri: Uri, caption: String = "", voiceRecording: Boolean = false): MobsterPost {
        require(caption.length <= 500) { "Audio captions must be 500 characters or fewer." }
        val user = FirebaseAuth.getInstance().currentUser
            ?: throw IllegalStateException("Sign in to your Mobster account first.")
        val contentType = if (uri.scheme == "file") "audio/mp4" else
            context.contentResolver.getType(uri)?.substringBefore(";")?.lowercase()
                ?: throw IllegalArgumentException("The selected file has no supported audio type.")
        val allowed = setOf("audio/aac", "audio/flac", "audio/mp4", "audio/x-m4a", "audio/mpeg",
            "audio/ogg", "audio/opus", "audio/wav", "audio/x-wav")
        require(contentType in allowed) { "Only supported audio files can be attached to Mobster posts." }
        val declaredSize = if (uri.scheme == "file") {
            uri.path?.let { java.io.File(it).length() } ?: -1L
        } else {
            runCatching {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
            }.getOrDefault(-1L)
        }
        require(declaredSize != 0L) { "The selected audio file is empty or unavailable." }
        require(declaredSize < 0L || declaredSize <= 25L * 1024L * 1024L) {
            "Audio posts are limited to 25 MB."
        }
        val postId = UUID.randomUUID().toString()
        val path = "userPosts/${user.uid}/$postId/media"
        val metadata = StorageMetadata.Builder()
            .setContentType(contentType)
            .setCustomMetadata("ownerUid", user.uid)
            .setCustomMetadata("postId", postId)
            .build()
        val storageRef = FirebaseStorage.getInstance().reference.child(path)
        withContext(Dispatchers.IO) { storageRef.putFile(uri, metadata).await() }
        try {
            val data = request("POST", "/v1/me/posts", JSONObject()
                .put("type", if (voiceRecording) "voice" else "audio")
                .put("text", caption.trim()).put("postId", postId).put("mediaPath", path),
                expectedUid = user.uid)
            return MobsterPost(data.optString("postId"), data.optString("type"),
                data.optString("text"), data.optString("mediaPath"), data.optString("mediaContentType", contentType), data.optLong("mediaSize"), null)
        } catch (error: Exception) {
            val confirmed = try { myPost(postId, user.uid) } catch (_: Exception) { null }
            if (confirmed != null) return confirmed
            runCatching { withContext(Dispatchers.IO) { storageRef.delete().await() } }
            throw error
        }
    }

    suspend fun posts(username: String, cursor: String? = null, limit: Int = 20, expectedUid: String? = null): MobsterPostPage {
        require(limit in 1..30) { "Post page size must be between 1 and 30." }
        val query = buildString {
            append("?limit=").append(limit)
            if (!cursor.isNullOrBlank()) append("&cursor=").append(URLEncoder.encode(cursor, "UTF-8"))
        }
        val data = request("GET", "/v1/profiles/${usernamePath(username)}/posts$query", expectedUid = expectedUid)
        val profile = data.optJSONObject("profile") ?: JSONObject()
        val array = data.optJSONArray("posts") ?: JSONArray()
        val items = (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            MobsterPost(item.optString("postId"), item.optString("type"), item.optString("text"),
                item.optString("mediaPath").takeIf(String::isNotBlank),
                item.optString("mediaContentType").takeIf(String::isNotBlank),
                item.optLong("mediaSize").takeIf { item.has("mediaSize") && !item.isNull("mediaSize") },
                item.optString("createdAt").takeIf(String::isNotBlank),
                item.optLong("likeCount", 0L), item.optBoolean("likedByViewer", false), item.optLong("commentCount", 0L))
        }
        return MobsterPostPage(
            profile.optString("username"),
            profile.optString("displayName"),
            profile.optString("photoPath"),
            items,
            data.optString("nextCursor").takeIf(String::isNotBlank),
            profile.optLong("postCount", 0L),
            profile.optLong("followerCount", 0L),
            profile.optLong("followingCount", 0L)
        )
    }

    /** Fetches the signed-in user's privacy-filtered feed from followed creators. */
    suspend fun followingFeed(cursor: String? = null, limit: Int = 20, expectedUid: String? = null): MobsterFeedPage {
        require(limit in 1..30) { "Feed page size must be between 1 and 30." }
        val query = buildString {
            append("?limit=").append(limit)
            if (!cursor.isNullOrBlank()) append("&cursor=").append(URLEncoder.encode(cursor, "UTF-8"))
        }
        val data = request("GET", "/v1/me/feed$query", expectedUid = expectedUid)
        val array = data.optJSONArray("posts") ?: JSONArray()
        val items = (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val author = item.optJSONObject("author") ?: JSONObject()
            val post = MobsterPost(
                item.optString("postId"), item.optString("type"), item.optString("text"),
                item.optString("mediaPath").takeIf(String::isNotBlank),
                item.optString("mediaContentType").takeIf(String::isNotBlank),
                item.optLong("mediaSize").takeIf { item.has("mediaSize") && !item.isNull("mediaSize") },
                item.optString("createdAt").takeIf(String::isNotBlank),
                item.optLong("likeCount", 0L), item.optBoolean("likedByViewer", false), item.optLong("commentCount", 0L)
            )
            MobsterFeedPost(
                post,
                author.optString("username"),
                author.optString("displayName"),
                author.optString("photoPath")
            )
        }
        return MobsterFeedPage(items, data.optString("nextCursor").takeIf(String::isNotBlank))
    }

    suspend fun postComments(
        postId: String,
        cursor: String? = null,
        limit: Int = 20,
        expectedUid: String? = null
    ): MobsterCommentPage {
        require(limit in 1..30) { "Comment page size must be between 1 and 30." }
        val query = buildString {
            append("?limit=").append(limit)
            if (!cursor.isNullOrBlank()) append("&cursor=").append(URLEncoder.encode(cursor, "UTF-8"))
        }
        val data = request(
            "GET", "/v1/posts/${URLEncoder.encode(postId, "UTF-8")}/comments$query",
            expectedUid = expectedUid
        )
        val array = data.optJSONArray("comments") ?: JSONArray()
        val items = (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            MobsterPostComment(
                item.optString("commentId"), item.optString("postId"), item.optString("text"),
                item.optString("createdAt").takeIf(String::isNotBlank),
                item.optString("authorUsername"), item.optString("authorDisplayName"),
                item.optBoolean("canDelete", false)
            )
        }
        return MobsterCommentPage(items, data.optString("nextCursor").takeIf(String::isNotBlank))
    }

    /**
     * Upload a creator video through Mobster's authenticated API and owner-scoped
     * Firebase Storage path. Rights are attested by the creator; publication
     * remains blocked until independent processing, safety and moderation gates pass.
     */
    suspend fun uploadCreatorVideo(
        context: Context,
        uri: Uri,
        title: String,
        description: String,
        fileName: String,
        contentType: String,
        sizeBytes: Long,
        rightsBasis: String,
        expectedUid: String
    ): MobsterCreatorMedia {
        require(expectedUid.isNotBlank())
        require(sizeBytes in 1..(2L * 1024L * 1024L * 1024L))
        val created = request(
            "POST", "/v1/me/creator-media",
            JSONObject()
                .put("title", title)
                .put("description", description)
                .put("fileName", fileName)
                .put("contentType", contentType)
                .put("sizeBytes", sizeBytes)
                .put("rightsBasis", rightsBasis)
                .put("rightsAccepted", true),
            expectedUid = expectedUid
        )
        val mediaId = created.getString("mediaId")
        val objectPath = created.getString("objectPath")
        val metadata = StorageMetadata.Builder()
            .setContentType(contentType)
            .setCustomMetadata("ownerUid", expectedUid)
            .setCustomMetadata("mediaId", mediaId)
            .build()
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Mobster could not open the selected video.")
        input.use {
            FirebaseStorage.getInstance().reference.child(objectPath)
                .putStream(it, metadata).await()
        }
        val completed = request(
            "POST", "/v1/me/creator-media/$mediaId/complete",
            expectedUid = expectedUid
        )
        return parseCreatorMedia(completed)
    }

    suspend fun discoverCreatorMedia(
        cursor: String? = null,
        limit: Int = 20,
        expectedUid: String
    ): Pair<List<MobsterCreatorMediaFeedItem>, String?> {
        require(limit in 1..20)
        val path = buildString {
            append("/v1/discover/creator-media?limit=").append(limit)
            if (!cursor.isNullOrBlank()) append("&cursor=").append(URLEncoder.encode(cursor, "UTF-8"))
        }
        val data = request("GET", path, expectedUid = expectedUid)
        val array = data.optJSONArray("items") ?: JSONArray()
        val items = (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("mediaId").takeIf(String::isNotBlank) ?: return@mapNotNull null
            MobsterCreatorMediaFeedItem(
                mediaId = id,
                title = item.optString("title"),
                description = item.optString("description"),
                contentType = item.optString("contentType"),
                sizeBytes = item.optLong("sizeBytes"),
                creatorUsername = item.optString("creatorUsername"),
                creatorDisplayName = item.optString("creatorDisplayName"),
                creatorPhotoPath = item.optString("creatorPhotoPath"),
                publishedAt = item.optString("publishedAt").takeIf(String::isNotBlank),
                playbackUrl = item.optString("playbackUrl").takeIf { it.startsWith("https://") }
                    ?: return@mapNotNull null
            )
        }
        return items to data.optString("nextCursor").takeIf(String::isNotBlank)
    }


    suspend fun profileCreatorMedia(username: String, cursor: String? = null, limit: Int = 20, expectedUid: String): Pair<List<MobsterCreatorMediaFeedItem>, String?> {
        require(limit in 1..20)
        val path = buildString {
            append("/v1/profiles/").append(usernamePath(username)).append("/creator-media?limit=").append(limit)
            if (!cursor.isNullOrBlank()) append("&cursor=").append(URLEncoder.encode(cursor, "UTF-8"))
        }
        val data = request("GET", path, expectedUid = expectedUid)
        val array = data.optJSONArray("items") ?: JSONArray()
        val items = (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("mediaId").takeIf(String::isNotBlank) ?: return@mapNotNull null
            MobsterCreatorMediaFeedItem(
                mediaId = id, title = item.optString("title"), description = item.optString("description"),
                contentType = item.optString("contentType"), sizeBytes = item.optLong("sizeBytes"),
                creatorUsername = item.optString("creatorUsername"), creatorDisplayName = item.optString("creatorDisplayName"),
                creatorPhotoPath = item.optString("creatorPhotoPath"),
                publishedAt = item.optString("publishedAt").takeIf(String::isNotBlank),
                playbackUrl = item.optString("playbackUrl").takeIf { it.startsWith("https://") }
                    ?: return@mapNotNull null
            )
        }
        return items to data.optString("nextCursor").takeIf(String::isNotBlank)
    }

    suspend fun creatorMediaPlaybackUrl(mediaId: String, expectedUid: String): String {
        require(mediaId.matches(Regex("[0-9a-fA-F-]{36}")))
        val data = request(
            "GET", "/v1/creator-media/$mediaId/playback",
            expectedUid = expectedUid
        )
        return data.optString("url").takeIf(String::isNotBlank)
            ?: throw IllegalStateException("Mobster could not authorize this video.")
    }

    suspend fun myCreatorMedia(expectedUid: String): List<MobsterCreatorMedia> {
        val data = request("GET", "/v1/me/creator-media?limit=50", expectedUid = expectedUid)
        val items = data.optJSONArray("items") ?: JSONArray()
        return (0 until items.length()).mapNotNull { index ->
            items.optJSONObject(index)?.let(::parseCreatorMedia)
        }
    }

    private fun parseCreatorMedia(item: JSONObject): MobsterCreatorMedia =
        MobsterCreatorMedia(
            mediaId = item.optString("mediaId"),
            title = item.optString("title"),
            description = item.optString("description"),
            fileName = item.optString("fileName"),
            contentType = item.optString("contentType"),
            sizeBytes = item.optLong("sizeBytes"),
            uploadState = item.optString("uploadState"),
            processingState = item.optString("processingState"),
            rightsState = item.optString("rightsState"),
            safetyState = item.optString("safetyState"),
            moderationState = item.optString("moderationState"),
            publicationState = item.optString("publicationState"),
            detectedContainer = item.optString("detectedContainer").takeIf(String::isNotBlank),
            failureCode = item.optString("failureCode").takeIf(String::isNotBlank)
        )

    suspend fun createPostComment(
        postId: String,
        text: String,
        commentId: String = UUID.randomUUID().toString(),
        expectedUid: String? = null
    ): String {
        require(text.isNotBlank() && text.trim().length <= 1000) {
            "Comments must contain 1–1000 characters."
        }
        require(commentId.matches(Regex("[A-Za-z0-9_-]{16,80}"))) { "Invalid comment request ID." }
        val data = request("POST", "/v1/posts/${URLEncoder.encode(postId, "UTF-8")}/comments",
            JSONObject().put("text", text.trim()).put("commentId", commentId),
            expectedUid = expectedUid)
        return data.optString("commentId").takeIf(String::isNotBlank)
            ?: throw IllegalStateException("The comment could not be published.")
    }

    suspend fun deletePostComment(postId: String, commentId: String, expectedUid: String? = null) {
        request(
            "DELETE",
            "/v1/posts/${URLEncoder.encode(postId, "UTF-8")}/comments/${URLEncoder.encode(commentId, "UTF-8")}",
            expectedUid = expectedUid
        )
    }

    /** Returns a one-hour, server-authorized URL for private/public audio playback. */
    suspend fun postAudioUrl(postId: String, expectedUid: String? = null): String {
        val data = request(
            "GET", "/v1/posts/${URLEncoder.encode(postId, "UTF-8")}/audio",
            expectedUid = expectedUid
        )
        return data.optString("url").takeIf(String::isNotBlank)
            ?: throw IllegalStateException("Post audio is unavailable.")
    }

    suspend fun setPostLike(postId: String, liked: Boolean, expectedUid: String? = null): Pair<Boolean, Long> {
        val method = if (liked) "POST" else "DELETE"
        val data = request(method, "/v1/posts/${URLEncoder.encode(postId, "UTF-8")}/like", expectedUid = expectedUid)
        return data.optBoolean("liked", liked) to data.optLong("likeCount", 0L)
    }

    suspend fun reportPost(postId: String, reason: String, details: String = "", expectedUid: String? = null) {
        require(reason in setOf("spam", "harassment", "impersonation", "harmful_content", "other"))
        require(details.length <= 500)
        request("POST", "/v1/posts/${URLEncoder.encode(postId, "UTF-8")}/report",
            JSONObject().put("reason", reason).put("details", details), expectedUid = expectedUid)
    }

    suspend fun deletePost(postId: String, expectedUid: String? = null) {
        request("DELETE", "/v1/me/posts/${URLEncoder.encode(postId, "UTF-8")}", expectedUid = expectedUid)
    }

    suspend fun followInbox(): MobsterFollowInbox {
        val data = request("GET", "/v1/me/follow-requests")
        val array: JSONArray = data.optJSONArray("requests") ?: JSONArray()
        val requests = (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            MobsterFollowRequest(
                username = item.optString("username"),
                displayName = item.optString("displayName"),
                requestedAt = item.optString("requestedAt").takeIf(String::isNotBlank)
            )
        }
        return MobsterFollowInbox(requests)
    }

    suspend fun respondToFollowRequest(username: String, accept: Boolean) {
        request("POST", "/v1/me/follow-requests/${usernamePath(username)}/${if (accept) "accept" else "decline"}")
    }

    /** Fetch a private, cursor-paginated notification inbox. */
    suspend fun notifications(
        cursor: String? = null,
        limit: Int = 20,
        expectedUid: String? = null
    ): MobsterNotificationPage {
        require(limit in 1..50) { "Notification page size must be between 1 and 50." }
        val query = buildString {
            append("?limit=").append(limit)
            if (!cursor.isNullOrBlank()) append("&cursor=").append(URLEncoder.encode(cursor, "UTF-8"))
        }
        val data = request("GET", "/v1/me/notifications$query", expectedUid = expectedUid)
        val array = data.optJSONArray("items") ?: JSONArray()
        val items = (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            MobsterNotification(
                id = item.optString("id"),
                type = item.optString("type"),
                actorUid = item.optString("actorUid").takeIf(String::isNotBlank),
                actorUsername = item.optString("actorUsername").takeIf(String::isNotBlank),
                actorDisplayName = item.optString("actorDisplayName").takeIf(String::isNotBlank),
                entityId = item.optString("entityId").takeIf(String::isNotBlank),
                preview = item.optString("preview").takeIf(String::isNotBlank),
                readAt = item.optString("readAt").takeIf(String::isNotBlank),
                createdAt = item.optString("createdAt").takeIf(String::isNotBlank)
            )
        }
        return MobsterNotificationPage(
            items,
            data.optString("nextCursor").takeIf(String::isNotBlank),
            data.optInt("unreadCountInPage", 0).coerceAtLeast(0)
        )
    }

    suspend fun setNotificationRead(
        notificationId: String,
        read: Boolean,
        expectedUid: String? = null
    ) {
        require(notificationId.matches(Regex("[A-Za-z0-9_-]{16,80}"))) {
            "Invalid notification identifier."
        }
        request(
            "PATCH",
            "/v1/me/notifications/${URLEncoder.encode(notificationId, "UTF-8")}",
            JSONObject().put("read", read),
            expectedUid = expectedUid
        )
    }

    suspend fun deleteNotification(notificationId: String, expectedUid: String? = null) {
        require(notificationId.matches(Regex("[A-Za-z0-9_-]{16,80}"))) {
            "Invalid notification identifier."
        }
        request(
            "DELETE",
            "/v1/me/notifications/${URLEncoder.encode(notificationId, "UTF-8")}",
            expectedUid = expectedUid
        )
    }

    suspend fun notificationPreferences(expectedUid: String? = null): MobsterNotificationPreferences {
        val data = request("GET", "/v1/me/notification-preferences", expectedUid = expectedUid)
        return MobsterNotificationPreferences(
            pushEnabled = data.optBoolean("pushEnabled", true),
            newFollower = data.optBoolean("newFollower", true),
            followRequest = data.optBoolean("followRequest", true),
            followAccepted = data.optBoolean("followAccepted", true),
            postComment = data.optBoolean("postComment", true),
            postLike = data.optBoolean("postLike", true)
        )
    }

    suspend fun updateNotificationPreferences(
        preferences: MobsterNotificationPreferences,
        expectedUid: String? = null
    ): MobsterNotificationPreferences {
        val body = JSONObject()
            .put("pushEnabled", preferences.pushEnabled)
            .put("newFollower", preferences.newFollower)
            .put("followRequest", preferences.followRequest)
            .put("followAccepted", preferences.followAccepted)
            .put("postComment", preferences.postComment)
            .put("postLike", preferences.postLike)
        val data = request("PATCH", "/v1/me/notification-preferences", body, expectedUid = expectedUid)
        return MobsterNotificationPreferences(
            pushEnabled = data.optBoolean("pushEnabled", preferences.pushEnabled),
            newFollower = data.optBoolean("newFollower", preferences.newFollower),
            followRequest = data.optBoolean("followRequest", preferences.followRequest),
            followAccepted = data.optBoolean("followAccepted", preferences.followAccepted),
            postComment = data.optBoolean("postComment", preferences.postComment),
            postLike = data.optBoolean("postLike", preferences.postLike)
        )
    }

    /** Register the current FCM token; the backend hashes it to derive the device ID. */
    suspend fun registerPushDevice(token: String, platform: String = "android", expectedUid: String? = null): String {
        require(token.length in 100..4096 && !token.any(Char::isWhitespace)) {
            "The push registration token is invalid."
        }
        require(platform in setOf("android", "ios", "web")) { "Unsupported push platform." }
        val data = request(
            "POST",
            "/v1/me/devices",
            JSONObject().put("token", token).put("platform", platform),
            expectedUid = expectedUid
        )
        return data.optString("deviceId").takeIf(String::isNotBlank)
            ?: throw IllegalStateException("The push device could not be registered.")
    }

    /** Remove a device registration using the opaque server-generated device ID. */
    suspend fun unregisterPushDevice(deviceId: String, expectedUid: String? = null) {
        require(deviceId.matches(Regex("[a-f0-9]{64}"))) { "Invalid push device identifier." }
        request(
            "DELETE",
            "/v1/me/devices/${URLEncoder.encode(deviceId, "UTF-8")}",
            expectedUid = expectedUid
        )
    }

    /** Bind the Firebase-verified email from trusted ID-token claims to the current UID. */
    suspend fun bindVerifiedContactEmail(expectedUid: String? = null) {
        request("POST", "/v1/me/contact-email", JSONObject(), expectedUid = expectedUid)
    }

    /** Return only the signed-in user's masked private contact email and verification state. */
    suspend fun contactEmail(expectedUid: String? = null): Pair<String, Boolean> {
        val data = request("GET", "/v1/me/contact-email", expectedUid = expectedUid)
        return data.optString("email") to data.optBoolean("verified", false)
    }

    /** Enroll the currently authenticated UID for server-mediated username/password login. */
    suspend fun enrollUsernamePassword(username: String, password: String, expectedUid: String? = null) {
        require(username.matches(Regex("^[a-zA-Z0-9_]{3,20}$")))
        require(password.length in 10..128)
        request("POST", "/v1/me/username-credential",
            JSONObject().put("username", username).put("password", password),
            expectedUid = expectedUid)
    }

    /** Return whether server-mediated username/password sign-in is enrolled for this UID. */
    suspend fun usernamePasswordStatus(expectedUid: String? = null): Pair<Boolean, String?> {
        val data = request("GET", "/v1/me/username-credential", expectedUid = expectedUid)
        return data.optBoolean("enrolled", false) to data.optString("username").takeIf(String::isNotBlank)
    }

    /** Resolve the private Firebase email only after the backend verifies username and password. */
    suspend fun exchangeUsernamePassword(username: String, password: String): String = withContext(Dispatchers.IO) {
        val connection = (URL(BASE_URL + "/v1/auth/username").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10_000
            readTimeout = 15_000
            doOutput = true
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        try {
            val body = JSONObject().put("username", username).put("password", password)
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val raw = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val envelope = if (raw.isBlank()) JSONObject() else JSONObject(raw)
            if (status !in 200..299) {
                val error = envelope.optJSONObject("error")
                throw IllegalStateException(error?.optString("message")?.takeIf(String::isNotBlank)
                    ?: "Username or password is incorrect.")
            }
            envelope.optJSONObject("data")?.optString("email")
                ?.takeIf(String::isNotBlank)
                ?: throw IllegalStateException("Mobster could not resolve the verified account sign-in.")
        } finally {
            connection.disconnect()
        }
    }

    /** Keep the server-mediated password verifier in sync after phone-verified recovery. */
    suspend fun updateUsernamePasswordCredential(password: String, expectedUid: String? = null): Boolean {
        require(password.length in 10..128)
        val data = request("PUT", "/v1/me/username-credential",
            JSONObject().put("password", password), expectedUid = expectedUid)
        return data.optBoolean("updated", false)
    }

}
