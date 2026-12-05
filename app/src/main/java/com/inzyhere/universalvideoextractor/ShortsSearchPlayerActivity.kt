package com.inzyhere.universalvideoextractor

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import org.json.JSONArray

/**
 * A search-scoped Shorts session. It reuses the same shared player/preload
 * coordinator as the main Shorts feed, but keeps the user's search ordering.
 */
class ShortsSearchPlayerActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val itemsJson = intent.getStringExtra(EXTRA_ITEMS).orEmpty()
        val itemsArray = runCatching { JSONArray(itemsJson) }.getOrDefault(JSONArray())
        val videos = buildList {
            for (index in 0 until itemsArray.length()) {
                val item = itemsArray.optJSONObject(index) ?: continue
                val url = item.optString("url")
                if (!url.startsWith("https://") && !url.startsWith("http://")) continue
                add(
                    ShortFeedVideo(
                        url = url,
                        title = item.optString("title", "Short video"),
                        thumbnail = item.optString("thumbnail"),
                        uploader = item.optString("uploader"),
                        platform = item.optString("platform", "Video"),
                        duration = item.optInt("duration"),
                        creatorFollowers = item.optLong("channel_follower_count"),
                        channelId = item.optString("channel_id"),
                        channelUrl = item.optString("channel_url"),
                        creatorAvatar = item.optString("creator_avatar"),
                        likeCount = item.optLong("like_count")
                    )
                )
            }
        }
        if (videos.isEmpty()) {
            finish()
            return
        }
        val initialIndex = intent.getIntExtra(EXTRA_INITIAL_INDEX, 0).coerceIn(0, videos.lastIndex)
        setContent {
            MobsterAppTheme {
                ShortsFeedScreen(
                    initialVideos = videos,
                    initialIndex = initialIndex,
                    onBack = { finish() }
                )
            }
        }
    }

    companion object {
        const val EXTRA_ITEMS = "com.inzyhere.mobster.SHORTS_SEARCH_ITEMS"
        const val EXTRA_INITIAL_INDEX = "com.inzyhere.mobster.SHORTS_SEARCH_INITIAL_INDEX"
    }
}
