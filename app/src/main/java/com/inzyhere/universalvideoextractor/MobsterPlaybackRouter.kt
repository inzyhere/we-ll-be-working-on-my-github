package com.inzyhere.universalvideoextractor

import android.net.Uri

/**
 * Capability-first routing for every surface that needs to play a source URL.
 *
 * This router does not extract URLs itself. It selects the permitted playback
 * path; provider adapters and the shared Media3 player perform that path.
 */
internal object MobsterPlaybackRouter {

    sealed interface Route {
        data class OfficialPlayer(
            val providerId: String,
            val mediaId: String
        ) : Route

        data class NativeMedia(
            val delivery: Delivery,
            val mimeType: String?
        ) : Route

        data class ResolveProvider(
            val providerId: String
        ) : Route

        data object WebPageFallback : Route
        data object Invalid : Route
    }

    enum class Delivery { PROGRESSIVE, HLS, DASH }

    fun route(rawUrl: String): Route {
        val uri = runCatching { Uri.parse(rawUrl) }.getOrNull() ?: return Route.Invalid
        val scheme = uri.scheme?.lowercase()
        val host = uri.host?.lowercase()?.removePrefix("www.").orEmpty()
        val port = uri.port
        val standardPort = port == -1 ||
            (scheme == "http" && port == 80) ||
            (scheme == "https" && port == 443)
        if ((scheme != "https" && scheme != "http") || host.isBlank() ||
            uri.userInfo != null || !standardPort
        ) return Route.Invalid

        youtubeVideoId(rawUrl)?.let { return Route.OfficialPlayer("youtube", it) }

        // An Internet Archive details page can have an item identifier that
        // looks like a media filename. Route details pages to the metadata
        // adapter before applying direct-file extension detection.
        if (host == "archive.org" && uri.pathSegments.firstOrNull() == "details") {
            return Route.ResolveProvider("internet-archive")
        }

        val path = uri.lastPathSegment.orEmpty().substringAfterLast('.', "").lowercase()
        val manifestHints = listOf("format", "type", "mime", "protocol", "manifest_type")
            .mapNotNull { uri.getQueryParameter(it)?.lowercase() }
        val hasHlsHint = manifestHints.any {
            it == "hls" || it.contains("m3u8") || it.contains("mpegurl")
        }
        val hasDashHint = manifestHints.any { it == "mpd" || it.contains("dash") }
        when {
            path == "m3u8" || hasHlsHint ->
                return Route.NativeMedia(Delivery.HLS, "application/x-mpegURL")
            path == "mpd" || hasDashHint ->
                return Route.NativeMedia(Delivery.DASH, "application/dash+xml")
            path in setOf("mp4", "m4v") ->
                return Route.NativeMedia(Delivery.PROGRESSIVE, "video/mp4")
            path == "webm" ->
                return Route.NativeMedia(Delivery.PROGRESSIVE, "video/webm")
            path == "mov" ->
                return Route.NativeMedia(Delivery.PROGRESSIVE, "video/quicktime")
            path == "mkv" ->
                return Route.NativeMedia(Delivery.PROGRESSIVE, "video/x-matroska")
        }

        val provider = when {
            host == "reddit.com" || host == "redd.it" -> "reddit-public"
            host == "archive.org" -> "internet-archive"
            host == "peertube.org" || host.endsWith(".peertube.org") -> "peertube"
            host == "commons.wikimedia.org" || host.endsWith(".wikimedia.org") -> "wikimedia-commons"
            host == "vimeo.com" || host.endsWith(".vimeo.com") -> "vimeo"
            host == "tiktok.com" || host.endsWith(".tiktok.com") -> "tiktok"
            host == "soundcloud.com" || host.endsWith(".soundcloud.com") -> "soundcloud"
            host == "twitch.tv" || host.endsWith(".twitch.tv") -> "twitch"
            host == "kick.com" || host.endsWith(".kick.com") -> "kick"
            host == "rumble.com" || host.endsWith(".rumble.com") -> "rumble"
            host == "dailymotion.com" || host.endsWith(".dailymotion.com") -> "dailymotion"
            else -> "generic"
        }
        return Route.ResolveProvider(provider)
    }

    fun youtubeVideoId(rawUrl: String): String? {
        val uri = runCatching { Uri.parse(rawUrl) }.getOrNull() ?: return null
        val host = uri.host?.lowercase()?.removePrefix("www.").orEmpty()
        val youtubeHost = host == "youtube.com" || host.endsWith(".youtube.com") ||
            host == "youtube-nocookie.com" || host.endsWith(".youtube-nocookie.com")
        return when {
            host == "youtu.be" -> uri.lastPathSegment
            youtubeHost && uri.path == "/watch" -> uri.getQueryParameter("v")
            youtubeHost && uri.path?.startsWith("/shorts/") == true -> uri.pathSegments.getOrNull(1)
            youtubeHost && uri.path?.startsWith("/live/") == true -> uri.pathSegments.getOrNull(1)
            youtubeHost && uri.path?.startsWith("/embed/") == true -> uri.pathSegments.getOrNull(1)
            else -> null
        }?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{6,20}")) }
    }
}
