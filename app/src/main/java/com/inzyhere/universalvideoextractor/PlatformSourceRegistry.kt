package com.inzyhere.universalvideoextractor

import android.net.Uri

/**
 * Maps the foreground app and visible media URL to an extraction profile.
 *
 * This is routing metadata only. It does not inspect another app's private
 * player state, cookies, storage, or encrypted network traffic.
 */
internal object PlatformSourceRegistry {
    data class Profile(
        val key: String,
        val label: String,
        val kind: Kind
    )

    enum class Kind { SOCIAL_APP, CHROMIUM_BROWSER, OTHER_BROWSER, UNKNOWN }

    private val chromiumBrowsers = mapOf(
        "com.android.chrome" to "Chrome",
        "com.sec.android.app.sbrowser" to "Samsung Internet",
        "com.brave.browser" to "Brave",
        "com.microsoft.emmx" to "Microsoft Edge",
        "com.opera.browser" to "Opera",
        "com.opera.mini.native" to "Opera Mini",
        "com.vivaldi.browser" to "Vivaldi",
        "com.kiwibrowser.browser" to "Kiwi Browser",
        "com.yandex.browser" to "Yandex Browser",
        "org.cromite.cromite" to "Cromite",
        "com.ecosia.android" to "Ecosia",
        "com.duckduckgo.mobile.android" to "DuckDuckGo",
        "com.UCMobile.intl" to "UC Browser",
        "com.transsion.phoenix" to "Phoenix Browser",
        "mark.via.gp" to "Via Browser",
        "org.adblockplus.browser" to "ABP Browser",
        "com.aloha.browser" to "Aloha Browser",
        "org.chromium.chrome" to "Chromium",
        "org.bromite.chromium" to "Bromite",
        "com.opera.gx" to "Opera GX",
        "com.coccoc.trinhduyet" to "Coc Coc",
        "com.lemurbrowser.exts" to "Lemur Browser",
        "site.mises.browser" to "Mises Browser",
        "com.mycompany.app.soulbrowser" to "Soul Browser",
        "idm.internet.download.manager" to "1DM Browser",
        "net.slions.fulguris.full.playstore" to "Fulguris",
        "org.iron.srware" to "Iron Browser"
    )

    private val otherBrowsers = mapOf(
        "org.mozilla.firefox" to "Firefox",
        "org.mozilla.firefox_beta" to "Firefox Beta",
        "org.mozilla.focus" to "Firefox Focus",
        "org.mozilla.fenix" to "Firefox Nightly"
    )

    private val socialApps = mapOf(
        "com.google.android.youtube" to "YouTube",
        "com.instagram.android" to "Instagram",
        "com.facebook.katana" to "Facebook",
        "com.facebook.lite" to "Facebook Lite",
        "com.snapchat.android" to "Snapchat",
        "com.whatsapp" to "WhatsApp",
        "com.whatsapp.w4b" to "WhatsApp Business",
        "com.zhiliaoapp.musically" to "TikTok",
        "com.ss.android.ugc.trill" to "TikTok",
        "com.twitter.android" to "X",
        "com.reddit.frontpage" to "Reddit",
        "com.pinterest" to "Pinterest",
        "tv.twitch.android.app" to "Twitch",
        "org.telegram.messenger" to "Telegram",
        "com.linkedin.android" to "LinkedIn"
    )

    fun forPackage(packageName: String): Profile = when {
        socialApps.containsKey(packageName) ->
            Profile(packageName, socialApps.getValue(packageName), Kind.SOCIAL_APP)
        chromiumBrowsers.containsKey(packageName) ->
            Profile(packageName, chromiumBrowsers.getValue(packageName), Kind.CHROMIUM_BROWSER)
        otherBrowsers.containsKey(packageName) ->
            Profile(packageName, otherBrowsers.getValue(packageName), Kind.OTHER_BROWSER)
        else -> {
            val normalized = packageName.lowercase()
            val browserLike = listOf(
                "browser", "chromium", "chrome", "brave", "opera", "vivaldi",
                "kiwi", "yandex", "coccoc", "ucbrowser", "samsung"
            ).any { token -> normalized.contains(token) }
            Profile(
                packageName,
                packageName.substringAfterLast('.'),
                if (browserLike) Kind.CHROMIUM_BROWSER else Kind.UNKNOWN
            )
        }
    }

    fun forUrl(value: String): Profile {
        val uri = runCatching { Uri.parse(value) }.getOrNull() ?: return Profile("generic", "Web media", Kind.UNKNOWN)
        val host = uri.host.orEmpty().lowercase().removePrefix("www.")
        val path = uri.path.orEmpty().lowercase()
        return when {
            host == "youtube.com" || host.endsWith(".youtube.com") || host == "youtu.be" ->
                when {
                    path.startsWith("/shorts/") -> Profile("youtube_shorts", "YouTube Shorts", Kind.SOCIAL_APP)
                    path == "/watch" || path.startsWith("/live/") || path.startsWith("/clip/") || (host == "youtu.be" && path.length > 1) ->
                        Profile("youtube", "YouTube", Kind.SOCIAL_APP)
                    else -> Profile("generic", "Web page", Kind.UNKNOWN)
                }
            host == "instagram.com" || host.endsWith(".instagram.com") ->
                when {
                    path.contains("/reel/") -> Profile("instagram_reels", "Instagram Reels", Kind.SOCIAL_APP)
                    path.startsWith("/p/") || path.startsWith("/tv/") -> Profile("instagram", "Instagram", Kind.SOCIAL_APP)
                    path.startsWith("/stories/") -> Profile("instagram_story", "Instagram Story", Kind.SOCIAL_APP)
                    else -> Profile("generic", "Web page", Kind.UNKNOWN)
                }
            host == "facebook.com" || host.endsWith(".facebook.com") || host == "fb.watch" || host.endsWith(".fb.watch") ->
                when {
                    host == "fb.watch" && path.length > 1 -> Profile("facebook_video", "Facebook Video", Kind.SOCIAL_APP)
                    path.contains("/reel") || path.startsWith("/share/r/") ->
                        Profile("facebook_reels", "Facebook Reels", Kind.SOCIAL_APP)
                    path.contains("/watch") || path.contains("/videos/") || path.startsWith("/share/v/") ->
                        Profile("facebook_video", "Facebook Video", Kind.SOCIAL_APP)
                    else -> Profile("generic", "Web page", Kind.UNKNOWN)
                }
            host == "tiktok.com" || host.endsWith(".tiktok.com") ->
                if (path.contains("/video/") || host.startsWith("vm.") || host.startsWith("vt.")) Profile("tiktok", "TikTok", Kind.SOCIAL_APP)
                else Profile("generic", "Web page", Kind.UNKNOWN)
            host == "x.com" || host == "twitter.com" || host.endsWith(".x.com") ->
                if (path.contains("/status/")) Profile("x", "X", Kind.SOCIAL_APP)
                else Profile("generic", "Web page", Kind.UNKNOWN)
            host == "reddit.com" || host.endsWith(".reddit.com") ->
                if (path.contains("/comments/") || path.startsWith("/gallery/")) Profile("reddit", "Reddit", Kind.SOCIAL_APP)
                else Profile("generic", "Web page", Kind.UNKNOWN)
            host == "vimeo.com" || host.endsWith(".vimeo.com") ->
                if (path.count { it == '/' } >= 1) Profile("vimeo", "Vimeo", Kind.UNKNOWN)
                else Profile("generic", "Web page", Kind.UNKNOWN)
            host == "twitch.tv" || host.endsWith(".twitch.tv") ->
                if (path.startsWith("/videos/") || path.startsWith("/clip/") || path.contains("/clip/")) Profile("twitch", "Twitch", Kind.SOCIAL_APP)
                else Profile("generic", "Web page", Kind.UNKNOWN)
            host == "dailymotion.com" || host.endsWith(".dailymotion.com") ->
                if (path.startsWith("/video/")) Profile("dailymotion", "Dailymotion", Kind.UNKNOWN)
                else Profile("generic", "Web page", Kind.UNKNOWN)
            host == "snapchat.com" || host.endsWith(".snapchat.com") ->
                if (path.contains("/spotlight/") || path.startsWith("/t/")) Profile("snapchat_spotlight", "Snapchat Spotlight", Kind.SOCIAL_APP)
                else Profile("generic", "Web page", Kind.UNKNOWN)
            host == "pinterest.com" || host.endsWith(".pinterest.com") ->
                if (path.startsWith("/pin/")) Profile("pinterest", "Pinterest", Kind.SOCIAL_APP)
                else Profile("generic", "Web page", Kind.UNKNOWN)
            host == "linkedin.com" || host.endsWith(".linkedin.com") ->
                if (path.contains("/posts/") || path.contains("/feed/update/")) Profile("linkedin", "LinkedIn", Kind.SOCIAL_APP)
                else Profile("generic", "Web page", Kind.UNKNOWN)
            host == "bilibili.com" || host.endsWith(".bilibili.com") ->
                if (path.startsWith("/video/")) Profile("bilibili", "Bilibili", Kind.SOCIAL_APP)
                else Profile("generic", "Web page", Kind.UNKNOWN)
            host == "vk.com" || host.endsWith(".vk.com") ->
                if (path.startsWith("/video")) Profile("vk", "VK Video", Kind.SOCIAL_APP)
                else Profile("generic", "Web page", Kind.UNKNOWN)
            host == "rumble.com" || host.endsWith(".rumble.com") ->
                if (path.startsWith("/v")) Profile("rumble", "Rumble", Kind.SOCIAL_APP)
                else Profile("generic", "Web page", Kind.UNKNOWN)
            host == "bsky.app" || host.endsWith(".bsky.app") ->
                if (path.contains("/post/")) Profile("bluesky", "Bluesky", Kind.SOCIAL_APP)
                else Profile("generic", "Web page", Kind.UNKNOWN)
            host == "soundcloud.com" || host.endsWith(".soundcloud.com") ->
                if (path.count { it == '/' } >= 1) Profile("soundcloud", "SoundCloud", Kind.SOCIAL_APP)
                else Profile("generic", "Web page", Kind.UNKNOWN)
            host == "vkvideo.ru" || host.endsWith(".vkvideo.ru") ->
                Profile("vk", "VK Video", Kind.SOCIAL_APP)
            else -> Profile("generic", "Web media", Kind.UNKNOWN)
        }
    }

    fun isBrowser(profile: Profile): Boolean =
        profile.kind == Kind.CHROMIUM_BROWSER || profile.kind == Kind.OTHER_BROWSER

    fun hasMediaIntent(text: List<String>): Boolean {
        val cues = listOf("video", "playing", "play video", "shorts", "reel", "watch", "media", "stream")
        return text.any { value ->
            val normalized = value.lowercase()
            cues.any(normalized::contains)
        }
    }
}
