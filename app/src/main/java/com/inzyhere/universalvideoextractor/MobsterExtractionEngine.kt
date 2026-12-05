package com.inzyhere.universalvideoextractor

import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/** Provider-neutral contracts; adapters must use permitted public access paths. */
internal object MobsterExtractionEngine {
    enum class DeliveryType { PROGRESSIVE, HLS, DASH, SEPARATE_TRACKS, UNKNOWN }

    data class Request(
        val sourceUrl: String,
        val headers: Map<String, String> = emptyMap(),
        val forceRefresh: Boolean = false,
        val preferredVideoCodec: String? = null,
        val maxVideoHeight: Int? = null
    )

    data class Descriptor(
        val providerId: String,
        val sourcePageUrl: String,
        val mediaUrl: String = "",
        val videoUrl: String = "",
        val audioUrl: String = "",
        val mimeType: String? = null,
        val deliveryType: DeliveryType = DeliveryType.UNKNOWN,
        val headers: Map<String, String> = emptyMap(),
        val title: String = "",
        val expiresAtEpochMs: Long? = null,
        /** Original provider payload preserves captions, descriptions and provider metadata. */
        val providerPayload: String = ""
    ) {
        fun isPlayable(): Boolean = when (deliveryType) {
            DeliveryType.SEPARATE_TRACKS -> isHttpUrl(videoUrl) && isHttpUrl(audioUrl)
            else -> isHttpUrl(mediaUrl)
        }
    }

    sealed interface Attempt {
        data class Success(val descriptor: Descriptor) : Attempt
        data class Unsupported(val reason: String = "Provider is not supported") : Attempt
        data class Failure(
            val code: String,
            val message: String,
            val retryable: Boolean = false
        ) : Attempt
    }

    interface ProviderAdapter {
        val id: String
        val priority: Int get() = 100
        fun canHandle(uri: Uri): Boolean
        suspend fun extract(request: Request): Attempt
    }

    class ProviderRegistry(adapters: List<ProviderAdapter> = emptyList()) {
        private val lock = Any()
        private val registered = LinkedHashMap<String, ProviderAdapter>()

        init { adapters.forEach(::register) }

        fun register(adapter: ProviderAdapter) = synchronized(lock) {
            require(adapter.id.isNotBlank()) { "Provider id cannot be blank" }
            require(!registered.containsKey(adapter.id)) {
                "Provider adapter already registered: " + adapter.id
            }
            registered[adapter.id] = adapter
        }

        fun adaptersFor(uri: Uri): List<ProviderAdapter> = synchronized(lock) {
            registered.values
                .filter { runCatching { it.canHandle(uri) }.getOrDefault(false) }
                .sortedBy { it.priority }
        }

        fun providerIdFor(rawUrl: String): String {
            val uri = parsePublicUri(rawUrl) ?: return "invalid"
            return adaptersFor(uri).firstOrNull()?.id ?: "generic"
        }
    }

    /** Direct media URLs bypass page extraction entirely. */
    class DirectMediaAdapter : ProviderAdapter {
        override val id = "direct"
        override val priority = 0
        private val extensions = setOf("mp4", "m4v", "webm", "mov", "mkv", "m3u8", "mpd")

        override fun canHandle(uri: Uri): Boolean =
            uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase() in extensions

        override suspend fun extract(request: Request): Attempt {
            val uri = parsePublicUri(request.sourceUrl)
                ?: return Attempt.Failure("invalid_url", "Only public HTTP(S) URLs are supported")
            if (!canHandle(uri)) return Attempt.Unsupported()
            val extension = uri.lastPathSegment.orEmpty()
                .substringAfterLast('.', "").lowercase()
            val type = when (extension) {
                "m3u8" -> DeliveryType.HLS
                "mpd" -> DeliveryType.DASH
                else -> DeliveryType.PROGRESSIVE
            }
            val mime = when (type) {
                DeliveryType.HLS -> "application/x-mpegURL"
                DeliveryType.DASH -> "application/dash+xml"
                else -> when (extension) {
                    "mp4", "m4v" -> "video/mp4"
                    "webm" -> "video/webm"
                    "mov" -> "video/quicktime"
                    "mkv" -> "video/x-matroska"
                    else -> null
                }
            }
            return Attempt.Success(
                Descriptor(
                    providerId = id,
                    sourcePageUrl = request.sourceUrl,
                    mediaUrl = request.sourceUrl,
                    mimeType = mime,
                    deliveryType = type,
                    headers = request.headers
                )
            )
        }
    }

    /**
     * Resolves public Reddit-hosted video posts from Reddit's public JSON representation.
     * This adapter never imports browser cookies or attempts to bypass account gates.
     */
    class RedditPublicMediaAdapter : ProviderAdapter {
        override val id = "reddit-public"
        override val priority = 10
        private val userAgent = "Mobster/1.0 (Android; public media resolver)"

        override fun canHandle(uri: Uri): Boolean {
            val host = uri.host?.lowercase()?.removePrefix("www.").orEmpty()
            return host == "reddit.com" || host == "redd.it"
        }

        override suspend fun extract(request: Request): Attempt = withContext(Dispatchers.IO) {
            val original = runCatching { URL(request.sourceUrl) }.getOrNull()
                ?: return@withContext Attempt.Failure("reddit_invalid_url", "Invalid Reddit URL")
            val host = original.host.lowercase().removePrefix("www.")
            if (host != "reddit.com" && host != "redd.it") {
                return@withContext Attempt.Unsupported()
            }

            fun open(url: URL): HttpURLConnection =
                (url.openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 4_500
                    readTimeout = 4_500
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", userAgent)
                    setRequestProperty("Accept", "application/json")
                }

            try {
                val cleanPage = original.toString().substringBefore('#').substringBefore('?').trimEnd('/')
                val resolvedPage = if (host == "redd.it") {
                    val redirect = open(URL(cleanPage))
                    try {
                        if (redirect.responseCode !in 200..399) {
                            return@withContext Attempt.Failure(
                                "reddit_redirect_failed",
                                "Reddit short link could not be resolved (" + redirect.responseCode + ")",
                                retryable = true
                            )
                        }
                        redirect.url.toString().substringBefore('#').substringBefore('?').trimEnd('/')
                    } finally {
                        redirect.disconnect()
                    }
                } else cleanPage

                val jsonUrl = URL(resolvedPage + ".json?raw_json=1")
                val connection = open(jsonUrl)
                val body = try {
                    val status = connection.responseCode
                    if (status == 401 || status == 403) {
                        return@withContext Attempt.Failure(
                            "reddit_auth_required",
                            "Reddit did not expose this post publicly. Open the original post in Reddit if it requires an account; Mobster will not bypass that restriction.",
                            retryable = false
                        )
                    }
                    if (status == 429) {
                        return@withContext Attempt.Failure(
                            "reddit_rate_limited",
                            "Reddit is temporarily rate-limiting public media metadata.",
                            retryable = true
                        )
                    }
                    if (status !in 200..299) {
                        return@withContext Attempt.Failure(
                            "reddit_metadata_unavailable",
                            "Reddit public metadata request failed (" + status + ")",
                            retryable = true
                        )
                    }
                    connection.inputStream.bufferedReader().use { it.readText() }
                } finally {
                    connection.disconnect()
                }

                // A successful HTTP response can still be a Reddit login/challenge
                // page or an API error document. Do not pass those pages to yt-dlp:
                // it cannot make private content public and may misleadingly report
                // that browser cookies are required.
                val root = runCatching { JSONArray(body) }.getOrElse {
                    return@withContext Attempt.Failure(
                        "reddit_public_metadata_unavailable",
                        "Reddit did not return public post metadata. Open the original post in Reddit; Mobster will not bypass an account or access restriction.",
                        retryable = false
                    )
                }
                val listing = root.optJSONObject(0)?.optJSONObject("data")
                val children = listing?.optJSONArray("children")
                val post = children?.optJSONObject(0)?.optJSONObject("data")
                    ?: return@withContext Attempt.Unsupported("Reddit response contains no public post")

                val mediaCandidates = buildList {
                    post.optJSONObject("secure_media")?.optJSONObject("reddit_video")?.let(::add)
                    post.optJSONObject("media")?.optJSONObject("reddit_video")?.let(::add)
                    val crossposts = post.optJSONArray("crosspost_parent_list")
                    if (crossposts != null) for (index in 0 until crossposts.length()) {
                        val parent = crossposts.optJSONObject(index) ?: continue
                        parent.optJSONObject("secure_media")?.optJSONObject("reddit_video")?.let(::add)
                        parent.optJSONObject("media")?.optJSONObject("reddit_video")?.let(::add)
                    }
                }
                val video = mediaCandidates.firstOrNull()
                    ?: return@withContext Attempt.Unsupported("Reddit post does not expose a Reddit-hosted video")

                val duration = video.optLong("duration", 0L)
                val hls = video.optString("hls_url").takeIf { it.startsWith("https://") || it.startsWith("http://") }
                val dash = video.optString("dash_url").takeIf { it.startsWith("https://") || it.startsWith("http://") }
                val progressive = video.optString("fallback_url").takeIf {
                    it.startsWith("https://") || it.startsWith("http://")
                }
                val selected = (if (duration > 180L) hls ?: dash ?: progressive else progressive ?: hls ?: dash)
                    ?: return@withContext Attempt.Unsupported("Reddit video has no public playable URL")
                val delivery = when {
                    selected.substringBefore('?').endsWith(".m3u8", true) -> DeliveryType.HLS
                    selected.substringBefore('?').endsWith(".mpd", true) -> DeliveryType.DASH
                    else -> DeliveryType.PROGRESSIVE
                }
                val mime = when (delivery) {
                    DeliveryType.HLS -> "application/x-mpegURL"
                    DeliveryType.DASH -> "application/dash+xml"
                    else -> "video/mp4"
                }
                Attempt.Success(
                    Descriptor(
                        providerId = id,
                        sourcePageUrl = request.sourceUrl,
                        mediaUrl = selected,
                        mimeType = mime,
                        deliveryType = delivery,
                        headers = mapOf("Referer" to resolvedPage, "User-Agent" to userAgent),
                        title = post.optString("title", "Reddit video")
                    )
                )
            } catch (error: Exception) {
                Attempt.Failure(
                    "reddit_public_extraction_failed",
                    "Reddit public media extraction failed",
                    retryable = true
                )
            }
        }
    }

    /**
     * Resolves public PeerTube videos through the instance's documented public
     * videos API. No account token, browser cookie or private endpoint is used.
     */
    class InternetArchivePublicMediaAdapter : ProviderAdapter {
        override val id = "internet-archive-public"
        override val priority = 20
        private val userAgent = "Mobster/1.0 (Android; public media resolver)"
        private data class ArchiveFile(val name: String, val size: Long, val extension: String)

        override fun canHandle(uri: Uri): Boolean {
            val host = uri.host?.lowercase()?.removePrefix("www.").orEmpty()
            val identifier = uri.pathSegments.getOrNull(1).orEmpty()
            return uri.scheme.equals("https", true) &&
                (uri.port == -1 || uri.port == 443) &&
                uri.userInfo.isNullOrBlank() &&
                host == "archive.org" &&
                uri.pathSegments.firstOrNull() == "details" &&
                Regex("[A-Za-z0-9._-]{1,120}").matches(identifier)
        }

        override suspend fun extract(request: Request): Attempt = withContext(Dispatchers.IO) {
            val page = parsePublicUri(request.sourceUrl)
                ?: return@withContext Attempt.Failure("archive_invalid_url", "Invalid Internet Archive URL")
            val identifier = page.pathSegments.getOrNull(1).orEmpty()
            if (!Regex("[A-Za-z0-9._-]{1,120}").matches(identifier)) {
                return@withContext Attempt.Unsupported("Invalid Internet Archive item identifier")
            }
            val connection = try {
                (URL("https://archive.org/metadata/" + identifier).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 3_000
                    readTimeout = 4_000
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", userAgent)
                    setRequestProperty("Accept", "application/json")
                }
            } catch (error: Exception) {
                return@withContext Attempt.Failure(
                    "archive_connection_failed",
                    "Internet Archive metadata request failed",
                    retryable = true
                )
            }

            try {
                when (val status = connection.responseCode) {
                    403, 404 -> return@withContext Attempt.Unsupported(
                        "Internet Archive item is not publicly available"
                    )
                    429 -> return@withContext Attempt.Failure(
                        "archive_rate_limited", "Internet Archive is rate-limiting metadata requests", true
                    )
                    in 500..599 -> return@withContext Attempt.Failure(
                        "archive_server_error", "Internet Archive returned HTTP " + status, true
                    )
                    in 200..299 -> Unit
                    else -> return@withContext Attempt.Unsupported(
                        "Internet Archive metadata endpoint did not accept this item"
                    )
                }
                val body = connection.inputStream.use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > 2 * 1024 * 1024) {
                            return@withContext Attempt.Failure(
                                "archive_metadata_too_large",
                                "Internet Archive metadata exceeded the safe response limit",
                                retryable = true
                            )
                        }
                        output.write(buffer, 0, count)
                    }
                    output.toString(Charsets.UTF_8.name())
                }
                val json = runCatching { JSONObject(body) }.getOrNull()
                    ?: return@withContext Attempt.Failure(
                        "archive_invalid_metadata", "Internet Archive returned invalid metadata", true
                    )
                if (json.optBoolean("is_dark") || json.optBoolean("is_private")) {
                    return@withContext Attempt.Unsupported(
                        "Internet Archive item is private or unavailable"
                    )
                }
                if (request.preferredVideoCodec?.lowercase() in setOf("avc1", "avc", "h264")) {
                    // The metadata API does not expose codec details. Let the
                    // strict AVC yt-dlp fallback inspect alternate renditions.
                    return@withContext Attempt.Unsupported("Codec-aware AVC fallback required")
                }
                val metadata = json.optJSONObject("metadata") ?: JSONObject()
                val files = json.optJSONArray("files") ?: JSONArray()
                val extensionOrder = mapOf("mp4" to 0, "m4v" to 1, "webm" to 2)
                val candidates = (0 until files.length()).mapNotNull { index ->
                    val file = files.optJSONObject(index) ?: return@mapNotNull null
                    if (file.optBoolean("private")) return@mapNotNull null
                    val name = file.optString("name")
                    if (name.isBlank() || name.length > 240 || name == "." || name == ".." ||
                        name.contains('/') || name.contains('\\') || name.any { it.code < 32 } ||
                        name.startsWith(".")) return@mapNotNull null
                    val extension = name.substringAfterLast('.', "").lowercase()
                    if (extension !in extensionOrder) return@mapNotNull null
                    val format = file.optString("format").lowercase()
                    if (listOf("thumbnail", "metadata", "text", "zip", "torrent").any { format.contains(it) }) {
                        return@mapNotNull null
                    }
                    val size = file.optString("size").replace(",", "").toLongOrNull() ?: 0L
                    if (size <= 0L) return@mapNotNull null
                    ArchiveFile(name, size, extension)
                }
                val selected = candidates.sortedWith(
                    compareBy<ArchiveFile> { extensionOrder[it.extension] ?: Int.MAX_VALUE }
                        .thenByDescending { it.size }
                ).firstOrNull() ?: return@withContext Attempt.Unsupported(
                    "Internet Archive item has no supported public video file"
                )
                val mediaUrl = "https://archive.org/download/" + Uri.encode(identifier) +
                    "/" + Uri.encode(selected.name)
                val mime = when (selected.extension) {
                    "webm" -> "video/webm"
                    "ogv" -> "video/ogg"
                    else -> "video/mp4"
                }
                val playbackHeaders = mapOf(
                    "Referer" to request.sourceUrl,
                    "User-Agent" to userAgent
                )
                // PlaybackStreamResolver preserves a provider payload verbatim.
                // It must therefore contain the same canonical fields as every
                // other successful resolver response, not just archive metadata.
                val payload = JSONObject()
                    .put("ok", true)
                    .put("url", mediaUrl)
                    .put("video_url", "")
                    .put("audio_url", "")
                    .put("title", metadata.optString("title", selected.name))
                    .put("mime_type", mime)
                    .put("http_headers", JSONObject(playbackHeaders))
                    .put("mode", "direct")
                    .put("resolution_path", "native_extraction_engine")
                    .put("provider_id", id)
                    .put("license_url", metadata.optString("licenseurl"))
                    .put("rights", metadata.optString("rights"))
                    .put("content_length", selected.size)
                    .toString()
                Attempt.Success(
                    Descriptor(
                        providerId = id,
                        sourcePageUrl = request.sourceUrl,
                        mediaUrl = mediaUrl,
                        mimeType = mime,
                        deliveryType = DeliveryType.PROGRESSIVE,
                        headers = playbackHeaders,
                        title = metadata.optString("title", selected.name),
                        providerPayload = payload
                    )
                )
            } catch (error: Exception) {
                Attempt.Failure(
                    "archive_public_extraction_failed",
                    "Internet Archive public media resolution failed",
                    retryable = true
                )
            } finally {
                connection.disconnect()
            }
        }
    }

    class PeerTubePublicMediaAdapter : ProviderAdapter {
        override val id = "peertube-public"
        override val priority = 15
        private val userAgent = "Mobster/1.0 (Android; public media resolver)"

        private data class ProgressiveFile(
            val url: String,
            val height: Int,
            val mimeType: String
        )

        private fun isSafeHttpsMediaUrl(raw: String): Boolean = runCatching {
            val uri = Uri.parse(raw)
            uri.scheme.equals("https", true) &&
                !uri.host.isNullOrBlank() &&
                uri.userInfo.isNullOrBlank() &&
                (uri.port == -1 || uri.port == 443)
        }.getOrDefault(false)

        override fun canHandle(uri: Uri): Boolean {
            val path = uri.path.orEmpty()
            return uri.scheme.equals("https", true) &&
                (uri.port == -1 || uri.port == 443) &&
                uri.userInfo.isNullOrBlank() &&
                Regex("/videos/watch/[A-Za-z0-9_-]{16,64}/?").containsMatchIn(path)
        }

        override suspend fun extract(request: Request): Attempt = withContext(Dispatchers.IO) {
            val page = parsePublicUri(request.sourceUrl)
                ?: return@withContext Attempt.Failure("peertube_invalid_url", "Invalid PeerTube URL")
            val match = Regex("/videos/watch/([A-Za-z0-9_-]{16,64})").find(page.path.orEmpty())
                ?: return@withContext Attempt.Unsupported()
            val videoId = match.groupValues[1]
            val apiUrl = URL("https://" + page.host + "/api/v1/videos/" + videoId)
            val connection = try {
                (apiUrl.openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 3_000
                    readTimeout = 3_500
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", userAgent)
                    setRequestProperty("Accept", "application/json")
                }
            } catch (error: Exception) {
                return@withContext Attempt.Failure(
                    "peertube_connection_failed",
                    "PeerTube API connection failed",
                    retryable = true
                )
            }

            try {
                when (val status = connection.responseCode) {
                    401, 403 -> return@withContext Attempt.Failure(
                        "peertube_access_denied",
                        "This PeerTube video is not publicly available",
                        retryable = false
                    )
                    404 -> return@withContext Attempt.Unsupported("No public PeerTube video at this URL")
                    429 -> return@withContext Attempt.Failure(
                        "peertube_rate_limited", "PeerTube is rate-limiting public metadata", true
                    )
                    in 500..599 -> return@withContext Attempt.Failure(
                        "peertube_server_error", "PeerTube instance returned HTTP " + status, true
                    )
                    in 200..299 -> Unit
                    else -> return@withContext Attempt.Unsupported("PeerTube public API did not accept this URL")
                }
                val body = connection.inputStream.bufferedReader().use { it.readText() }
                val json = runCatching { JSONObject(body) }.getOrNull()
                    ?: return@withContext Attempt.Failure(
                        "peertube_invalid_metadata", "PeerTube returned invalid public metadata", true
                    )

                // PeerTube privacy is an enum. Never infer public access from a
                // successful metadata response: only the explicit PUBLIC value
                // is eligible for native playback.
                val privacy = json.optJSONObject("privacy")
                val privacyId = privacy?.optInt("id", -1) ?: json.optInt("privacy", -1)
                val privacyLabel = privacy?.optString("label").orEmpty()
                if (privacyId != 1 && !privacyLabel.equals("public", ignoreCase = true)) {
                    return@withContext Attempt.Failure(
                        "peertube_not_public",
                        "Only explicitly public PeerTube videos can play natively",
                        retryable = false
                    )
                }
                val state = json.optJSONObject("state")
                if (state != null && state.optInt("id", -1) != 1) {
                    return@withContext Attempt.Failure(
                        "peertube_not_published",
                        "This PeerTube video is not published yet",
                        retryable = false
                    )
                }
                if (request.preferredVideoCodec?.lowercase() in setOf("avc1", "avc", "h264")) {
                    // The PeerTube public API does not reliably expose codec
                    // metadata. The strict AVC fallback can inspect alternatives.
                    return@withContext Attempt.Unsupported("Codec-aware AVC fallback required")
                }

                val playlist = json.optJSONArray("streamingPlaylists") ?: JSONArray()
                val playlistUrl = (0 until playlist.length()).asSequence()
                    .mapNotNull { playlist.optJSONObject(it)?.optString("playlistUrl") }
                    .firstOrNull {
                        isSafeHttpsMediaUrl(it) &&
                            Uri.parse(it).path.orEmpty().endsWith(".m3u8", true)
                    }

                val files = json.optJSONArray("files") ?: JSONArray()
                val candidates = (0 until files.length()).mapNotNull { index ->
                    val file = files.optJSONObject(index) ?: return@mapNotNull null
                    if (file.has("hasVideo") && !file.optBoolean("hasVideo")) return@mapNotNull null
                    val url = file.optString("fileUrl")
                    if (!isSafeHttpsMediaUrl(url)) return@mapNotNull null
                    val resolution = file.optJSONObject("resolution")
                    val declaredHeight = file.optInt("height", 0)
                    val height = if (declaredHeight > 0) declaredHeight
                        else resolution?.optInt("id") ?: 0
                    if (height <= 0) return@mapNotNull null
                    val extension = Uri.parse(url).lastPathSegment.orEmpty()
                        .substringAfterLast('.', "").lowercase()
                    val mime = file.optString("mimeType").takeIf { it.startsWith("video/") }
                        ?: when (extension) {
                            "webm" -> "video/webm"
                            "ogv" -> "video/ogg"
                            "mp4", "m4v" -> "video/mp4"
                            else -> return@mapNotNull null
                        }
                    ProgressiveFile(url, height, mime)
                }
                val progressive = candidates.filter { it.height <= 1080 }
                    .maxByOrNull { it.height }
                    ?: candidates.filter { it.height > 1080 }.minByOrNull { it.height }

                val selected = playlistUrl ?: progressive?.url
                    ?: return@withContext Attempt.Unsupported(
                        "PeerTube did not expose a supported public HLS playlist or progressive file"
                    )
                val isHls = playlistUrl != null
                val liveStatus = json.optString("liveStatus").ifBlank {
                    json.optString("live_status")
                }.lowercase()
                val isLive = json.optBoolean("isLive") || json.optBoolean("is_live") ||
                    liveStatus == "is_live"
                val mimeType = if (isHls) "application/x-mpegURL" else progressive?.mimeType
                val mediaHeaders = mapOf("Referer" to request.sourceUrl, "User-Agent" to userAgent)
                val providerPayload = JSONObject()
                    .put("ok", true)
                    .put("url", selected)
                    .put("video_url", "")
                    .put("audio_url", "")
                    .put("title", json.optString("name", "PeerTube video"))
                    .put("mime_type", mimeType.orEmpty())
                    .put("http_headers", JSONObject(mediaHeaders))
                    .put("mode", if (isHls) "manifest" else "direct")
                    .put("is_live", isLive)
                    .put("live_status", liveStatus.ifBlank { if (isLive) "is_live" else "not_live" })
                    .put("height", progressive?.height ?: 0)
                    .toString()
                Attempt.Success(
                    Descriptor(
                        providerId = id,
                        sourcePageUrl = request.sourceUrl,
                        mediaUrl = selected,
                        mimeType = mimeType,
                        deliveryType = if (isHls) DeliveryType.HLS else DeliveryType.PROGRESSIVE,
                        headers = mediaHeaders,
                        title = json.optString("name", "PeerTube video"),
                        providerPayload = providerPayload
                    )
                )
            } catch (error: Exception) {
                Attempt.Failure(
                    "peertube_public_extraction_failed",
                    "PeerTube public extraction failed",
                    retryable = true
                )
            } finally {
                connection.disconnect()
            }
        }
    }

    /**
     * Generic public-page adapter for sites that expose a direct media URL in
     * standard Open Graph, Twitter player-stream, HTML video/source or JSON-LD
     * metadata. It deliberately does not execute page JavaScript or defeat gates.
     */
    class PublicPageMetadataAdapter : ProviderAdapter {
        override val id = "public-page-metadata"
        override val priority = 90
        private val knownProviderHosts = setOf(
            "youtube.com", "youtu.be", "reddit.com", "redd.it", "instagram.com", "archive.org",
            "facebook.com", "fb.watch", "tiktok.com", "x.com", "twitter.com",
            "twitch.tv", "vimeo.com", "dailymotion.com", "pinterest.com",
            "pinterest.ca", "bilibili.com", "vk.com", "rumble.com",
            "soundcloud.com", "bandcamp.com", "peertube.social"
        )

        override fun canHandle(uri: Uri): Boolean {
            val host = uri.host?.lowercase()?.removePrefix("www.").orEmpty()
            if (host.isBlank()) return false
            if (knownProviderHosts.any { host == it || host.endsWith(".$it") }) return false
            // PeerTube is federated: instances use arbitrary hostnames.
            if (Regex("/videos/watch/[A-Za-z0-9_-]{16,64}").containsMatchIn(uri.path.orEmpty())) {
                return false
            }
            return true
        }

        override suspend fun extract(request: Request): Attempt = withContext(Dispatchers.IO) {
            val page = runCatching { URL(request.sourceUrl) }.getOrNull()
                ?: return@withContext Attempt.Failure("metadata_invalid_url", "Invalid public page URL")
            val connection = runCatching { page.openConnection() as HttpURLConnection }.getOrNull()
                ?: return@withContext Attempt.Unsupported()
            try {
                connection.instanceFollowRedirects = true
                connection.connectTimeout = 2_500
                connection.readTimeout = 2_500
                connection.requestMethod = "GET"
                connection.setRequestProperty("User-Agent", request.headers["User-Agent"]
                    ?: "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36")
                connection.setRequestProperty("Accept", "text/html,application/xhtml+xml,video/*,application/vnd.apple.mpegurl,application/dash+xml;q=0.9,*/*;q=0.5")
                request.headers.forEach { (name, value) ->
                    if (!name.equals("Host", true) && !name.equals("Content-Length", true)) {
                        connection.setRequestProperty(name, value)
                    }
                }

                val status = connection.responseCode
                if (status == 401 || status == 403) {
                    return@withContext Attempt.Failure(
                        "public_page_access_denied",
                        "The page does not expose public media to Mobster.",
                        retryable = false
                    )
                }
                if (status == 429) {
                    return@withContext Attempt.Failure(
                        "public_page_rate_limited", "The source is rate-limiting public requests.", true
                    )
                }
                if (status !in 200..299) {
                    return@withContext if (status >= 500) {
                        Attempt.Failure("public_page_server_error", "Source returned HTTP $status", true)
                    } else Attempt.Unsupported("No public media metadata on this page")
                }

                val contentType = connection.contentType.orEmpty().substringBefore(';').trim().lowercase()
                val finalPageUrl = connection.url.toString()
                val headers = buildMap {
                    putAll(request.headers)
                    put("Referer", finalPageUrl)
                    if (!containsKey("User-Agent")) put("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36")
                }

                fun descriptor(mediaUrl: String, mime: String?): Descriptor? {
                    if (!isHttpUrl(mediaUrl)) return null
                    val path = Uri.parse(mediaUrl).lastPathSegment.orEmpty().lowercase()
                    val extension = path.substringAfterLast('.', "")
                    val delivery = when {
                        extension == "m3u8" || mime?.contains("mpegurl", true) == true -> DeliveryType.HLS
                        extension == "mpd" || mime?.contains("dash", true) == true -> DeliveryType.DASH
                        else -> DeliveryType.PROGRESSIVE
                    }
                    val resolvedMime = mime?.takeIf { it.startsWith("video/") || it.contains("mpegurl", true) || it.contains("dash", true) }
                        ?: when (extension) {
                            "mp4", "m4v" -> "video/mp4"
                            "webm" -> "video/webm"
                            "m3u8" -> "application/x-mpegURL"
                            "mpd" -> "application/dash+xml"
                            else -> null
                        }
                    if (resolvedMime == null && delivery == DeliveryType.PROGRESSIVE) return null
                    return Descriptor(
                        providerId = id,
                        sourcePageUrl = request.sourceUrl,
                        mediaUrl = mediaUrl,
                        mimeType = resolvedMime,
                        deliveryType = delivery,
                        headers = headers
                    )
                }

                // Some hosts serve the media itself from an extensionless URL.
                if (contentType.startsWith("video/") ||
                    contentType.contains("mpegurl") || contentType.contains("dash+xml")) {
                    descriptor(finalPageUrl, contentType)?.let {
                        return@withContext Attempt.Success(it)
                    }
                }

                if (!(contentType.contains("html") || contentType.isBlank() || contentType.contains("xhtml"))) {
                    return@withContext Attempt.Unsupported("Page does not expose a supported public video MIME type")
                }

                val html = connection.inputStream.bufferedReader().use { reader ->
                    val output = StringBuilder()
                    val buffer = CharArray(8_192)
                    var total = 0
                    while (total < 1_000_000) {
                        val count = reader.read(buffer, 0, minOf(buffer.size, 1_000_000 - total))
                        if (count <= 0) break
                        output.append(buffer, 0, count)
                        total += count
                    }
                    output.toString()
                }

                fun attributes(tag: String): Map<String, String> {
                    val pattern = Regex("""([A-Za-z_:][A-Za-z0-9_.:-]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""")
                    return pattern.findAll(tag).associate { match ->
                        val value = match.groups[2]?.value ?: match.groups[3]?.value ?: match.groups[4]?.value.orEmpty()
                        match.groupValues[1].lowercase() to android.text.Html.fromHtml(
                            value, android.text.Html.FROM_HTML_MODE_LEGACY
                        ).toString()
                    }
                }

                val candidates = mutableListOf<Pair<String, String?>>()
                var pageVideoMime: String? = null
                Regex("(?is)<meta\\b[^>]*>").findAll(html).forEach { match ->
                    val attrs = attributes(match.value)
                    val key = (attrs["property"] ?: attrs["name"] ?: "").lowercase()
                    if (key == "og:video:type" || key == "twitter:player:stream:content_type") {
                        pageVideoMime = attrs["content"]
                    }
                    if (key in setOf("og:video:secure_url", "og:video:url", "og:video", "twitter:player:stream")) {
                        candidates += (attrs["content"].orEmpty() to
                            (attrs["type"] ?: attrs["content_type"] ?: pageVideoMime))
                    }
                }
                Regex("(?is)<(?:video|source)\\b[^>]*>").findAll(html).forEach { match ->
                    val attrs = attributes(match.value)
                    (attrs["src"] ?: attrs["data-src"] ?: attrs["data-video-url"]
                        ?: attrs["data-hls-src"] ?: attrs["data-mp4-src"])
                        ?.let { candidates += it to attrs["type"] }
                }
                Regex("(?is)<link\\b[^>]*>").findAll(html).forEach { match ->
                    val attrs = attributes(match.value)
                    if (attrs["as"].equals("video", true) || attrs["rel"].orEmpty().contains("preload", true)) {
                        attrs["href"]?.let { candidates += it to attrs["type"] }
                    }
                }
                Regex("\"contentUrl\"\\s*:\\s*\"((?:\\\\.|[^\"])*)\"").findAll(html).forEach { match ->
                    candidates += match.groupValues[1].replace("\\/", "/") to null
                }

                for ((rawCandidate, rawMime) in candidates) {
                    if (rawCandidate.isBlank() || rawCandidate.startsWith("blob:", true) ||
                        rawCandidate.startsWith("data:", true) || rawCandidate.startsWith("javascript:", true)) continue
                    val absolute = runCatching { URL(URL(finalPageUrl), rawCandidate).toString() }.getOrNull()
                        ?: continue
                    val mime = (rawMime ?: pageVideoMime)?.substringBefore(';')?.trim()?.lowercase()
                    descriptor(absolute, mime)?.let { return@withContext Attempt.Success(it) }
                }
                Attempt.Unsupported("The public page contains no direct video URL in standard metadata")
            } catch (error: Exception) {
                Attempt.Failure(
                    "public_page_metadata_failed",
                    "Public page metadata extraction failed",
                    retryable = true
                )
            } finally {
                connection.disconnect()
            }
        }
    }

    /** Keeps the existing yt-dlp bridge behind the same adapter contract. */
    class YtDlpFallbackAdapter(
        private val resolver: suspend (Request) -> Attempt
    ) : ProviderAdapter {
        override val id = "yt-dlp"
        override val priority = Int.MAX_VALUE
        override fun canHandle(uri: Uri): Boolean = true
        override suspend fun extract(request: Request): Attempt = resolver(request)
    }

    class Engine(
        val registry: ProviderRegistry,
        maxConcurrentExtractions: Int = 3,
        private val adapterTimeoutMs: Long = 12_000L,
        private val adapterQueueTimeoutMs: Long = 3_000L
    ) {
        private val permits = Semaphore(maxConcurrentExtractions.coerceAtLeast(1))
        private val providerFailures = ConcurrentHashMap<String, FailureState>()

        init {
            require(adapterTimeoutMs > 0L)
            require(adapterQueueTimeoutMs > 0L)
        }

        suspend fun resolve(request: Request): Attempt {
            val uri = parsePublicUri(request.sourceUrl)
                ?: return Attempt.Failure(
                    "invalid_url",
                    "Only public HTTP(S) media pages and direct media URLs are supported"
                )
            val candidates = registry.adaptersFor(uri)
            if (candidates.isEmpty()) return Attempt.Unsupported("No adapter registered")

            val fallback = candidates.filterIsInstance<YtDlpFallbackAdapter>().firstOrNull()
            // Progressive quality fallback must inspect alternate formats instead
            // of accepting the same first native rendition again. Keep the fallback
            // inside the normal semaphore, timeout and circuit-breaker path below.
            val nativeAdapters = if (request.maxVideoHeight != null) emptyList()
                else candidates.filterNot { it is YtDlpFallbackAdapter }
            val nativeResult = if (nativeAdapters.isEmpty()) {
                Attempt.Unsupported("No native provider adapter matched")
            } else {
                resolveNativeInParallel(nativeAdapters, request)
            }

            if (nativeResult is Attempt.Success) return nativeResult
            if (nativeResult is Attempt.Failure && !nativeResult.retryable) return nativeResult

            // The broad yt-dlp path is deliberately last: it runs only after all
            // matching native adapters have completed without a playable result.
            if (fallback != null && !isCoolingDown(fallback, request)) {
                when (val result = executeAdapter(fallback, request)) {
                    is Attempt.Success -> {
                        if (result.descriptor.isPlayable()) {
                            providerFailures.remove(failureKey(fallback, request))
                            return result
                        }
                        recordFailure(fallback, request)
                        return Attempt.Failure(
                            "invalid_descriptor",
                            "Fallback returned no valid playable HTTP(S) media URL",
                            retryable = true
                        )
                    }
                    is Attempt.Failure -> {
                        if (result.retryable && result.code != "provider_queue_timeout") recordFailure(fallback, request)
                        return result
                    }
                    is Attempt.Unsupported -> providerFailures.remove(failureKey(fallback, request))
                }
            }

            return nativeResult
        }

        /**
         * Race only the native adapters that match this URL. The first validated
         * playable result wins; slower siblings are cancelled. yt-dlp is not raced
         * against native providers, so a generic scrape cannot steal a native win.
         */
        private suspend fun resolveNativeInParallel(
            adapters: List<ProviderAdapter>,
            request: Request
        ): Attempt = coroutineScope {
            val eligible = adapters.filterNot { isCoolingDown(it, request) }
            if (eligible.isEmpty()) {
                return@coroutineScope Attempt.Unsupported("Matching native adapters are cooling down")
            }

            val completed = Channel<Pair<ProviderAdapter, Attempt>>(Channel.UNLIMITED)
            val jobs = eligible.map { adapter ->
                launch {
                    completed.send(adapter to executeAdapter(adapter, request))
                }
            }

            var remaining = jobs.size
            var lastFailure: Attempt.Failure? = null
            var terminalFailure: Attempt.Failure? = null

            while (remaining > 0) {
                val (adapter, result) = completed.receive()
                remaining--
                when (result) {
                    is Attempt.Success -> {
                        if (result.descriptor.isPlayable()) {
                            providerFailures.remove(failureKey(adapter, request))
                            jobs.forEach { it.cancel() }
                            return@coroutineScope result
                        }
                        recordFailure(adapter, request)
                        lastFailure = Attempt.Failure(
                            "invalid_descriptor",
                            adapter.id + " returned no valid playable HTTP(S) media URL",
                            retryable = true
                        )
                    }
                    is Attempt.Unsupported -> providerFailures.remove(failureKey(adapter, request))
                    is Attempt.Failure -> {
                        lastFailure = result
                        if (result.retryable && result.code != "provider_queue_timeout") recordFailure(adapter, request)
                        else terminalFailure = result
                    }
                }
            }

            terminalFailure ?: lastFailure
                ?: Attempt.Unsupported("No native adapter could resolve this source")
        }

        private suspend fun executeAdapter(
            adapter: ProviderAdapter,
            request: Request
        ): Attempt {
            val startedAt = System.nanoTime()
            var permitAcquiredAt = 0L
            var adapterFinishedAt = 0L
            val result = try {
                // Bound queue admission separately from provider execution. This
                // keeps local contention from consuming the provider's full timeout.
                withTimeout(adapterQueueTimeoutMs) { permits.acquire() }
                permitAcquiredAt = System.nanoTime()
                try {
                    withTimeout(adapterTimeoutMs) { adapter.extract(request) }
                        .also { adapterFinishedAt = System.nanoTime() }
                } finally {
                    permits.release()
                }
            } catch (cancelled: CancellationException) {
                if (cancelled !is TimeoutCancellationException) throw cancelled
                adapterFinishedAt = System.nanoTime()
                if (permitAcquiredAt == 0L) {
                    Attempt.Failure("provider_queue_timeout", adapter.id + " queue wait timed out", true)
                } else {
                    Attempt.Failure("provider_timeout", adapter.id + " timed out", true)
                }
            } catch (error: Exception) {
                adapterFinishedAt = System.nanoTime()
                Attempt.Failure(
                    "provider_error",
                    "Provider extraction failed (" + error.javaClass.simpleName + ")",
                    true
                )
            }
            val outcome = when (result) {
                is Attempt.Success -> if (result.descriptor.isPlayable()) "playable" else "invalid_result"
                is Attempt.Unsupported -> "unsupported"
                is Attempt.Failure -> "failure:${result.code}"
            }
            val finishedAt = adapterFinishedAt.takeIf { it > 0L } ?: System.nanoTime()
            val queueWaitMs = if (permitAcquiredAt > 0L)
                (permitAcquiredAt - startedAt) / 1_000_000L else (finishedAt - startedAt) / 1_000_000L
            val executionMs = if (permitAcquiredAt > 0L)
                (finishedAt - permitAcquiredAt) / 1_000_000L else 0L
            val elapsedMs = (finishedAt - startedAt) / 1_000_000L
            // Separate semaphore contention from provider work. Never log source URLs,
            // signed media URLs, cookies or request headers.
            Log.i(
                "MobsterExtractionMetrics",
                "adapter_id=${adapter.id} queue_wait_ms=$queueWaitMs " +
                    "execution_ms=$executionMs total_ms=$elapsedMs outcome=$outcome"
            )
            return result
        }

        private fun failureKey(adapter: ProviderAdapter, request: Request): String {
            val host = Uri.parse(request.sourceUrl).host?.lowercase().orEmpty()
            return adapter.id + "@" + host
        }

        private fun isCoolingDown(adapter: ProviderAdapter, request: Request): Boolean {
            val key = failureKey(adapter, request)
            val now = System.nanoTime()
            val state = providerFailures[key] ?: return false
            if (now - state.lastFailureAtNanos > FAILURE_WINDOW_NANOS) {
                providerFailures.remove(key, state)
                return false
            }
            return state.openUntilNanos > now
        }

        private fun recordFailure(adapter: ProviderAdapter, request: Request) {
            val key = failureKey(adapter, request)
            val now = System.nanoTime()
            providerFailures.compute(key) { _, previous ->
                val recent = previous?.takeIf { now - it.lastFailureAtNanos <= FAILURE_WINDOW_NANOS }
                val failures = (recent?.failures ?: 0) + 1
                val cooldownSeconds = if (failures < 3) 0L else
                    (15L * (1L shl (failures - 3).coerceAtMost(4))).coerceAtMost(240L)
                FailureState(
                    failures = failures,
                    openUntilNanos = now + cooldownSeconds * 1_000_000_000L,
                    lastFailureAtNanos = now
                )
            }
            if (providerFailures.size > MAX_FAILURE_STATES) {
                providerFailures.entries.forEach { entry ->
                    if (now - entry.value.lastFailureAtNanos > FAILURE_WINDOW_NANOS) {
                        providerFailures.remove(entry.key, entry.value)
                    }
                }
                val overflow = (providerFailures.size - MAX_FAILURE_STATES).coerceAtLeast(0)
                if (overflow > 0) {
                    providerFailures.entries
                        .sortedBy { it.value.lastFailureAtNanos }
                        .take(overflow)
                        .forEach { providerFailures.remove(it.key, it.value) }
                }
            }
        }

        private data class FailureState(
            val failures: Int,
            val openUntilNanos: Long,
            val lastFailureAtNanos: Long
        )

        private companion object {
            const val FAILURE_WINDOW_NANOS = 600_000_000_000L
            const val MAX_FAILURE_STATES = 512
        }
    }

    fun defaultRegistry(resolver: suspend (Request) -> Attempt): ProviderRegistry =
        ProviderRegistry(listOf(
            DirectMediaAdapter(),
            RedditPublicMediaAdapter(),
            PeerTubePublicMediaAdapter(),
            InternetArchivePublicMediaAdapter(),
            PublicPageMetadataAdapter(),
            YtDlpFallbackAdapter(resolver)
        ))

    fun isHttpUrl(raw: String): Boolean = parsePublicUri(raw) != null

    private fun parsePublicUri(raw: String): Uri? {
        val uri = runCatching { Uri.parse(raw.trim()) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        if (uri.host.isNullOrBlank() || !uri.userInfo.isNullOrBlank()) return null
        return uri
    }
}
