package com.inzyhere.universalvideoextractor

import android.content.Context
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager
import androidx.media3.exoplayer.source.preload.PreloadManagerListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.preload.TargetPreloadStatusControl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * Owns the single Shorts player and its Media3 preload manager.
 *
 * Feed pages register resolved MediaSources (including provider-specific headers,
 * merged audio/video and subtitle tracks) with their stable feed index. The shared
 * device/network policy preloads one or two upcoming items; the same builder creates
 * the player so Media3 can hand preloaded sources to playback without rebuilding them.
 *
 * All public methods must be called on the player's application looper.
 */
@OptIn(UnstableApi::class)
internal class ShortsPlaybackCoordinator(context: Context) {

    private data class RegisteredSource(
        val mediaItem: MediaItem,
        val mediaSource: MediaSource,
        val index: Int
    )

    private class FeedPreloadPolicy(@Volatile var tuning: MobsterInstantPlaybackEngine.Tuning) : TargetPreloadStatusControl<Int> {
        @Volatile
        var currentIndex: Int = C.INDEX_UNSET

        override fun getTargetPreloadStatus(
            rankingData: Int
        ): TargetPreloadStatusControl.PreloadStatus? {
            val distance = rankingData - currentIndex
            return when {
                currentIndex == C.INDEX_UNSET -> null
                distance == 1 -> DefaultPreloadManager.Status(
                    DefaultPreloadManager.Status.STAGE_LOADED_FOR_DURATION_MS,
                    tuning.nextPreloadMs
                )
                distance == 2 && tuning.preloadDepth >= 2 -> DefaultPreloadManager.Status(
                    DefaultPreloadManager.Status.STAGE_LOADED_FOR_DURATION_MS,
                    tuning.secondPreloadMs
                )
                // Do not spend network or decoder resources preloading backward pages.
                else -> null
            }
        }
    }

    private val appContext = context.applicationContext
    @Volatile private var tuning = MobsterInstantPlaybackEngine.tuning(appContext)
    val preloadDepth: Int get() = tuning.preloadDepth
    private val tuningScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val preloadPolicy = FeedPreloadPolicy(tuning)
    private val registered = LinkedHashMap<String, RegisteredSource>()
    private var activeMediaId: String? = null

    private val dynamicLoadControl = MobsterDynamicLoadControl(
        tuning.minBufferMs,
        tuning.maxBufferMs,
        tuning.playbackBufferMs,
        tuning.rebufferMs,
        if (tuning.preloadDepth >= 2) 12 * 1024 * 1024 else 8 * 1024 * 1024
    )

    private val renderersFactory = DefaultRenderersFactory(appContext)
        .setEnableDecoderFallback(true)
        .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)

    private val builder = DefaultPreloadManager.Builder(appContext, preloadPolicy)
        .setLoadControl(dynamicLoadControl)
        .setRenderersFactory(renderersFactory)

    val preloadManager: DefaultPreloadManager = builder.build()
    val player: ExoPlayer = builder.buildExoPlayer().apply {
        setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(),
            true
        )
        setHandleAudioBecomingNoisy(true)
        // Prefer AVC when the manifest exposes it; retain Media3 decoder
        // fallback and use the device-supported track groups for the final cap.
        trackSelectionParameters = trackSelectionParameters.buildUpon()
            .setPreferredVideoMimeType(MimeTypes.VIDEO_H264)
            .build()
    }
    private val adaptiveQualityController =
        MobsterAdaptiveQualityController(appContext, player, "shorts", dynamicLoadControl)

    init {
        tuningScope.launch {
            MobsterInstantPlaybackEngine.observeTuning(appContext).collect { updated ->
                if (updated != tuning) {
                    tuning = updated
                    preloadPolicy.tuning = updated
                    dynamicLoadControl.updatePolicy(
                        updated.minBufferMs,
                        updated.maxBufferMs,
                        updated.playbackBufferMs,
                        updated.rebufferMs,
                        if (updated.preloadDepth >= 2) 12 * 1024 * 1024 else 8 * 1024 * 1024,
                        prioritizeTimeOverSize = true
                    )
                    preloadManager.invalidate()
                    if (preloadPolicy.currentIndex != C.INDEX_UNSET) {
                        trimToWindow(preloadPolicy.currentIndex)
                    }
                    Log.i(
                        "MobsterPlaybackMetrics",
                        "surface=shorts preload_policy_updated depth=${updated.preloadDepth}"
                    )
                }
            }
        }
        Log.i(
            "MobsterPlaybackMetrics",
            "engine=instant surface=shorts preload_depth=${preloadDepth} fast_network=${tuning.fastNetwork} " +
                "buffer_ms=${tuning.minBufferMs}/${tuning.maxBufferMs}"
        )
        preloadManager.addListener(object : PreloadManagerListener {
            override fun onCompleted(mediaItem: MediaItem) {
                Log.d(
                    "MobsterPlaybackMetrics",
                    "surface=shorts preload_completed"
                )
            }

            override fun onError(exception: androidx.media3.exoplayer.source.preload.PreloadException) {
                Log.w(
                    "MobsterPlaybackMetrics",
                    "surface=shorts preload_error type=${exception.javaClass.simpleName}"
                )
            }
        })
    }

    /** Register a fully configured source. Duplicate URLs update their feed ranking. */
    fun register(mediaItem: MediaItem, mediaSource: MediaSource, index: Int) {
        val mediaId = mediaItem.mediaId.ifBlank { mediaItem.localConfiguration?.uri?.toString().orEmpty() }
        if (mediaId.isBlank()) return

        registered[mediaId]?.let { previous ->
            if (previous.mediaSource === mediaSource && previous.index == index) return
            if (activeMediaId == mediaId) {
                player.playWhenReady = false
                player.pause()
                player.stop()
                player.clearMediaItems()
                activeMediaId = null
            }
            preloadManager.remove(previous.mediaSource)
        }
        registered[mediaId] = RegisteredSource(mediaItem, mediaSource, index)
        preloadManager.add(mediaSource, index)
        preloadManager.invalidate()
        // Before the first page activates there is no authoritative center index.
        // Trimming around whichever async resolution finishes last can evict the
        // actual first-visible source when offscreen pages resolve out of order.
        // The first activate() establishes the center and applies the bounded window.
        if (preloadPolicy.currentIndex != C.INDEX_UNSET) {
            trimToWindow(preloadPolicy.currentIndex)
        }
        Log.d("MobsterPlaybackMetrics", "shorts_source_registered index=$index sources=${preloadManager.sourceCount}")
    }

    /** Update ranking and hand the manager's already-preloaded source to the one player. */
    fun activate(mediaId: String, index: Int, playWhenReady: Boolean, muted: Boolean): Boolean {
        var sourceChanged = false
        val entry = registered[mediaId]
        if (playWhenReady && entry == null) {
            // A newly visible page can race source resolution/registration.
            // Never let the previous page keep playing under the new page's UI.
            player.playWhenReady = false
            player.pause()
            return false
        }
        if (playWhenReady && entry != null && activeMediaId != mediaId) {
            val preloadedSource = preloadManager.getMediaSource(entry.mediaItem)
            val handoffSource = preloadedSource ?: entry.mediaSource
            Log.d(
                "MobsterPlaybackMetrics",
                "surface=shorts source_handoff_preloaded=${preloadedSource != null} index=$index"
            )
            // Never use the first available subtitle as a proxy for the video's
            // spoken language. Providers commonly list translated tracks first.
            val defaultSubtitle = entry.mediaItem.localConfiguration
                ?.subtitleConfigurations
                ?.firstOrNull { it.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0 }
            val textSelection = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, defaultSubtitle == null)
            defaultSubtitle?.language?.takeIf { it.isNotBlank() }?.let {
                textSelection.setPreferredTextLanguage(it)
            }
            player.trackSelectionParameters = textSelection.build()
            player.setMediaSource(handoffSource)
            player.prepare()
            activeMediaId = mediaId
            sourceChanged = true
            Log.d("MobsterPlaybackMetrics", "shorts_preloaded_source_handoff index=$index")
        }

        // Update ranking after handing the selected source to the player. This
        // reprioritizes the next item without disturbing the source being handed off.
        preloadPolicy.currentIndex = index
        preloadManager.setCurrentPlayingIndex(index)
        // Media3 1.6.1 requires an explicit invalidation after ranking changes.
        preloadManager.invalidate()

        if (playWhenReady) {
            player.volume = if (muted) 0f else 1f
            player.playWhenReady = true
            player.play()
        } else if (activeMediaId == mediaId) {
            // An off-screen page must never pause a different page's active video.
            player.playWhenReady = false
            player.pause()
        }
        trimToWindow(index)
        return sourceChanged
    }

    fun deactivate(mediaId: String) {
        if (activeMediaId == mediaId) {
            player.playWhenReady = false
            player.pause()
        }
    }

    fun pause() {
        player.playWhenReady = false
        player.pause()
    }

    /**
     * Drop every source from the previous discovery generation before a refresh.
     * Feed indices are reused after refresh, so stale entries must not remain
     * ranked beside the new feed's items.
     */
    fun resetFeed() {
        player.playWhenReady = false
        player.pause()
        player.stop()
        player.clearMediaItems()
        registered.values.forEach { preloadManager.remove(it.mediaSource) }
        registered.clear()
        activeMediaId = null
        preloadPolicy.currentIndex = C.INDEX_UNSET
        preloadManager.invalidate()
    }

    private fun trimToWindow(centerIndex: Int) {
        val iterator = registered.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (kotlin.math.abs(entry.value.index - centerIndex) > minOf(MAX_RETAINED_DISTANCE, preloadDepth)) {
                preloadManager.remove(entry.value.mediaSource)
                if (activeMediaId == entry.key) activeMediaId = null
                iterator.remove()
            }
        }
    }

    fun release() {
        tuningScope.cancel()
        player.playWhenReady = false
        player.pause()
        // Detach the active source before the preload manager releases its
        // managed sources, then release the player built from the same builder.
        player.stop()
        player.clearMediaItems()
        adaptiveQualityController.release()
        preloadManager.release()
        player.release()
        registered.clear()
        activeMediaId = null
    }

    private companion object {
        const val MAX_RETAINED_DISTANCE = 2
    }
}
