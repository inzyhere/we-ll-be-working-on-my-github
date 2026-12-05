package com.inzyhere.universalvideoextractor

import android.net.Uri

/**
 * Distinguish a website address from a direct media page typed into the
 * universal search field. Ordinary sites belong in Mobster Browser; known
 * public video/playlist URLs belong in the media analyzer.
 */
internal fun isDirectMediaPageUrl(raw: String): Boolean {
    val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return false
    val host = uri.host?.lowercase()?.removePrefix("www.").orEmpty()
    val path = uri.encodedPath.orEmpty().lowercase()
    if (path.matches(Regex(""".*\.(?:m3u8|mpd|mp4|m4v|webm|mov|mp3|m4a|aac|ogg)$"""))) return true

    return when {
        host == "youtu.be" -> !uri.lastPathSegment.isNullOrBlank()
        (host == "youtube.com" || host.endsWith(".youtube.com")) -> path == "/watch" || path == "/playlist" ||
            path.startsWith("/shorts/") || path.startsWith("/live/") || path.startsWith("/embed/")
        host == "youtube-nocookie.com" -> path.startsWith("/embed/")
        host == "instagram.com" -> path.startsWith("/reel/") || path.startsWith("/reels/") ||
            path.startsWith("/tv/") || path.startsWith("/p/") || path.startsWith("/stories/")
        host == "facebook.com" || host.endsWith(".facebook.com") || host == "fb.watch" ->
            path == "/watch" || path.startsWith("/watch/") || path.startsWith("/video.php") || path.startsWith("/videos/") ||
                path.startsWith("/reel/") || path.startsWith("/reels/") || path.startsWith("/share/v/")
        host == "tiktok.com" -> Regex("""^/@[^/]+/video/\d+""").containsMatchIn(path) ||
            path.startsWith("/t/")
        host == "x.com" || host == "twitter.com" ->
            Regex("""^/[^/]+/status/\d+""").containsMatchIn(path)
        host == "reddit.com" || host.endsWith(".reddit.com") ->
            path.startsWith("/r/") && path.contains("/comments/")
        host == "twitch.tv" -> path.startsWith("/videos/") || path.startsWith("/clip/")
        host == "clips.twitch.tv" -> path.trim('/').isNotBlank()
        host == "vimeo.com" -> Regex("""^/\d+""").containsMatchIn(path)
        host == "dailymotion.com" -> path.startsWith("/video/")
        host == "rumble.com" -> path.startsWith("/v/")
        host == "bilibili.com" || host == "www.bilibili.com" -> path.startsWith("/video/")
        host == "pinterest.com" || host == "pin.it" -> path.startsWith("/pin/")
        host == "bsky.app" -> path.contains("/post/")
        else -> false
    }
}
