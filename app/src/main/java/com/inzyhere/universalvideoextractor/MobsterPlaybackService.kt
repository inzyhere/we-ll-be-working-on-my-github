package com.inzyhere.universalvideoextractor

import android.content.Intent
import android.os.Binder
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import android.os.IBinder
import android.os.Handler
import android.os.SystemClock
import android.os.Looper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.chaquo.python.Python
import java.security.MessageDigest
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.source.MergingMediaSource
import org.json.JSONObject
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager
import androidx.media3.exoplayer.source.preload.PreloadManagerListener
import androidx.media3.exoplayer.source.preload.TargetPreloadStatusControl
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/**
 * Owns the app's primary player independently of VideoPlayerActivity.
 * The UI binds locally for rendering while MediaSession exposes system controls
 * and allows playback to survive Activity teardown.
 */
@OptIn(UnstableApi::class)
class MobsterPlaybackService : MediaSessionService() {
    private class HomePreloadPolicy(@Volatile var tuning: MobsterInstantPlaybackEngine.Tuning) : TargetPreloadStatusControl<Int> {
        @Volatile var currentIndex: Int = C.INDEX_UNSET
        override fun getTargetPreloadStatus(
            rankingData: Int
        ): TargetPreloadStatusControl.PreloadStatus? {
            if (currentIndex == C.INDEX_UNSET) return null
            return when (rankingData - currentIndex) {
                1 -> DefaultPreloadManager.Status(
                    DefaultPreloadManager.Status.STAGE_LOADED_FOR_DURATION_MS,
                    tuning.nextPreloadMs
                )
                2 -> if (tuning.preloadDepth >= 2) DefaultPreloadManager.Status(
                    DefaultPreloadManager.Status.STAGE_LOADED_FOR_DURATION_MS,
                    tuning.secondPreloadMs
                ) else null
                else -> null
            }
        }
    }

    private data class HomeRegisteredSource(
        val item: MediaItem,
        val source: MediaSource,
        val index: Int
    )

    private lateinit var player: ExoPlayer
    private lateinit var preloadManager: DefaultPreloadManager
    private lateinit var dynamicLoadControl: MobsterDynamicLoadControl
    private var adaptiveQualityController: MobsterAdaptiveQualityController? = null
    private val playbackTuning by lazy(LazyThreadSafetyMode.NONE) { MobsterInstantPlaybackEngine.tuning(this) }
    private val homePreloadPolicy by lazy(LazyThreadSafetyMode.NONE) { HomePreloadPolicy(playbackTuning) }
    @Volatile private var adaptiveTuning: MobsterInstantPlaybackEngine.Tuning? = null
    private fun currentPlaybackTuning() = adaptiveTuning ?: playbackTuning
    private val preloadedHomeSources = LinkedHashMap<String, HomeRegisteredSource>()
    private var intentCurrentIndex: Int = C.INDEX_UNSET
    private var mediaSession: MediaSession? = null
    private var activePlaybackKey: String? = null
    @Volatile private var prepareStartedAtMs: Long = 0L
    private var bufferingStartedAtMs: Long = 0L
    private var bufferingEventCount: Int = 0
    private var totalBufferingMs: Long = 0L
    private val localBinder = LocalBinder()
    private val preferences by lazy { getSharedPreferences("mobster_playback_state", MODE_PRIVATE) }
    private val progressHandler = Handler(Looper.getMainLooper())
    private val restoreScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var restoreJob: Job? = null
    private val checkpoint = object : Runnable {
        override fun run() {
            persistPlaybackPosition()
            progressHandler.postDelayed(this, 3_000L)
        }
    }

    inner class LocalBinder : Binder() {
        val player: ExoPlayer
            get() = this@MobsterPlaybackService.player

        fun play(
            source: MediaSource,
            playbackKey: String,
            restoreDescriptor: String = "",
            mediaItem: MediaItem? = null
        ) {
            restoreJob?.cancel()
            restoreJob = null
            val requestedMediaUri = mediaItem?.localConfiguration?.uri
            val currentMediaUri = player.currentMediaItem?.localConfiguration?.uri
            if (activePlaybackKey == playbackKey &&
                player.playerError == null &&
                player.playbackState != Player.STATE_IDLE &&
                player.playbackState != Player.STATE_ENDED &&
                (requestedMediaUri == null || requestedMediaUri == currentMediaUri)
            ) return
            persistPlaybackPosition()
            activePlaybackKey = playbackKey
            val state = preferences.edit().putString(KEY_ACTIVE_PLAYBACK_KEY, playbackKey)
            if (restoreDescriptor.isNotBlank()) {
                state.putString(KEY_ACTIVE_PLAYBACK_DESCRIPTOR, encryptPlaybackDescriptor(restoreDescriptor))
            } else state.remove(KEY_ACTIVE_PLAYBACK_DESCRIPTOR)
            state.putBoolean(KEY_PLAY_WHEN_READY, true).apply()
            val managedSource = mediaItem?.let { item ->
                val existing = preloadedHomeSources[item.mediaId]
                if (existing == null || existing.item != item) {
                    // A retry can resolve the same page to a refreshed signed
                    // media URL. Replace the old preload entry instead of handing
                    // the player a stale source registered under the same page key.
                    existing?.let { preloadManager.remove(it.source) }
                    val ranking = homePreloadPolicy.currentIndex.takeIf { it != C.INDEX_UNSET } ?: 0
                    preloadManager.add(source, ranking)
                    preloadedHomeSources[item.mediaId] = HomeRegisteredSource(item, source, ranking)
                    preloadManager.invalidate()
                }
                preloadManager.getMediaSource(item)
            }
            android.util.Log.d(
                "MobsterPlaybackMetrics",
                "surface=home source_handoff_preloaded=" + (managedSource != null) +
                    " media_id_hash=" +
                    (mediaItem?.mediaId ?: playbackKey).hashCode().toUInt().toString(16)
            )
            // Reset subtitle auto-selection for every new media item. A manual
            // language choice on the previous video must not leak into this one.
            mediaItem?.localConfiguration?.subtitleConfigurations?.let { subtitleTracks ->
                val defaultSubtitle = subtitleTracks.firstOrNull {
                    it.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0
                }
                val textSelection = player.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, defaultSubtitle == null)
                defaultSubtitle?.language?.takeIf { it.isNotBlank() }?.let {
                    textSelection.setPreferredTextLanguage(it)
                }
                player.trackSelectionParameters = textSelection.build()
            }
            player.setMediaSource(managedSource ?: source)
            mediaItem?.let { item ->
                val index = preloadedHomeSources[item.mediaId]?.index
                    ?: homePreloadPolicy.currentIndex.takeIf { it != C.INDEX_UNSET } ?: 0
                homePreloadPolicy.currentIndex = index
                preloadManager.setCurrentPlayingIndex(index)
                preloadManager.invalidate()
            }
            val savedPosition = preferences.getLong(positionKey(playbackKey), 0L)
            if (savedPosition > 0L) player.seekTo(savedPosition)
            prepareStartedAtMs = SystemClock.elapsedRealtime()
            android.util.Log.i(
                "MobsterPlaybackMetrics",
                "stage=prepare_start surface=home playback_key_hash=" +
                    playbackKey.hashCode().toUInt().toString(16)
            )
            player.prepare()
            player.playWhenReady = true
        }

        fun preloadResolved(pageUrl: String, title: String, payload: String, index: Int) {
            registerHomePreload(pageUrl, title, payload, index)
        }

        fun resetHomePreloads() {
            resetHomePreloadWindow()
        }

        fun pause() = player.pause()
        fun resume() = player.play()
        fun setAudioOnly(enabled: Boolean) {
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(if (enabled) C.AUDIO_CONTENT_TYPE_MUSIC else C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                true
            )
        }
        fun stopPlayback() {
            restoreJob?.cancel()
            restoreJob = null
            player.stop()
            player.clearMediaItems()
            preloadedHomeSources.values.forEach { preloadManager.remove(it.source) }
            preloadedHomeSources.clear()
            homePreloadPolicy.currentIndex = C.INDEX_UNSET
            preloadManager.invalidate()
            activePlaybackKey = null
            preferences.edit().remove(KEY_ACTIVE_PLAYBACK_KEY)
                .remove(KEY_ACTIVE_PLAYBACK_DESCRIPTOR).remove(KEY_PLAY_WHEN_READY).apply()
            stopSelf()
        }
    }

    override fun onCreate() {
        super.onCreate()
        runningInstance = this
        restoreScope.launch {
            MobsterInstantPlaybackEngine.observeTuning(this@MobsterPlaybackService).collect { updated ->
                val previous = currentPlaybackTuning()
                adaptiveTuning = updated
                if (updated != previous && ::preloadManager.isInitialized) {
                    homePreloadPolicy.tuning = updated
                    if (::dynamicLoadControl.isInitialized) {
                        dynamicLoadControl.updatePolicy(
                            updated.minBufferMs,
                            updated.maxBufferMs,
                            updated.playbackBufferMs,
                            updated.rebufferMs,
                            if (updated.preloadDepth >= 2) 12 * 1024 * 1024 else 8 * 1024 * 1024,
                            prioritizeTimeOverSize = true
                        )
                    }
                    val center = homePreloadPolicy.currentIndex
                    if (center != C.INDEX_UNSET) {
                        val iterator = preloadedHomeSources.entries.iterator()
                        while (iterator.hasNext()) {
                            val entry = iterator.next()
                            if (entry.key != activePlaybackKey &&
                                kotlin.math.abs(entry.value.index - center) > updated.preloadDepth
                            ) {
                                preloadManager.remove(entry.value.source)
                                iterator.remove()
                            }
                        }
                    }
                    preloadManager.invalidate()
                    android.util.Log.i(
                        "MobsterPlaybackMetrics",
                        "surface=home preload_policy_updated depth=${updated.preloadDepth}"
                    )
                }
            }
        }
        val activeTuning = currentPlaybackTuning()
        homePreloadPolicy.tuning = activeTuning
        android.util.Log.i(
            "MobsterPlaybackMetrics",
            "engine=instant surface=home preload_depth=${activeTuning.preloadDepth} " +
                "fast_network=${activeTuning.fastNetwork} " +
                "buffer_ms=${activeTuning.minBufferMs}/${activeTuning.maxBufferMs}"
        )
        // The same mutable load-control policy is shared by the Home player and
        // preload manager, so buffer limits can adapt without rebuilding playback.
        dynamicLoadControl = MobsterDynamicLoadControl(
            activeTuning.minBufferMs,
            activeTuning.maxBufferMs,
            activeTuning.playbackBufferMs,
            activeTuning.rebufferMs,
            if (activeTuning.preloadDepth >= 2) 16 * 1024 * 1024 else 10 * 1024 * 1024
        )
        val renderersFactory = DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
        val preloadBuilder = DefaultPreloadManager.Builder(this, homePreloadPolicy)
            .setLoadControl(dynamicLoadControl)
            .setRenderersFactory(renderersFactory)
        preloadManager = preloadBuilder.build()
        val playerBuilder = ExoPlayer.Builder(this, renderersFactory)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
        player = preloadBuilder.buildExoPlayer(playerBuilder)
        adaptiveQualityController = MobsterAdaptiveQualityController(this, player, "home", dynamicLoadControl)
        // Prefer broadly hardware-supported AVC when an adaptive manifest offers
        // multiple codecs. This is a preference, not a claim that every device's
        // VP9 decoder is broken; decoder fallback remains enabled above.
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setPreferredVideoMimeType(MimeTypes.VIDEO_H264)
            .build()
        preloadManager.addListener(object : PreloadManagerListener {
            override fun onCompleted(mediaItem: MediaItem) {
                android.util.Log.d(
                    "MobsterPlaybackMetrics",
                    "surface=home preload_completed media_id_hash=" +
                        mediaItem.mediaId.hashCode().toUInt().toString(16)
                )
            }
            override fun onError(exception: androidx.media3.exoplayer.source.preload.PreloadException) {
                // Preload exception messages can embed signed media URLs. Keep
                // diagnostics to the exception type, never its message/stack.
                android.util.Log.w(
                    "MobsterPlaybackMetrics",
                    "surface=home preload_error type=${exception.javaClass.simpleName}"
                )
            }
        })
        val savedSpeed = preferences.getFloat("playback_speed", 1f).coerceIn(0.25f, 3f)
        player.setPlaybackSpeed(savedSpeed)
        mediaSession = MediaSession.Builder(this, player).build()
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlayingNow: Boolean) {
                isPlaying = isPlayingNow
                persistPlaybackPosition()
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_BUFFERING && bufferingStartedAtMs == 0L) {
                    bufferingStartedAtMs = SystemClock.elapsedRealtime()
                } else if (playbackState == Player.STATE_READY && bufferingStartedAtMs > 0L) {
                    val elapsed = SystemClock.elapsedRealtime() - bufferingStartedAtMs
                    totalBufferingMs += elapsed
                    bufferingEventCount += 1
                    android.util.Log.d(
                        "MobsterPlaybackMetrics",
                        "surface=home rebuffer_ms=$elapsed events=$bufferingEventCount total_ms=$totalBufferingMs"
                    )
                    bufferingStartedAtMs = 0L
                }
                if (playbackState == Player.STATE_ENDED) {
                    activePlaybackKey?.let { preferences.edit().remove(positionKey(it)).apply() }
                    activePlaybackKey = null
                    preferences.edit().remove(KEY_ACTIVE_PLAYBACK_KEY)
                        .remove(KEY_ACTIVE_PLAYBACK_DESCRIPTOR).remove(KEY_PLAY_WHEN_READY).apply()
                } else {
                    persistPlaybackPosition()
                }
            }
            override fun onRenderedFirstFrame() {
                val startedAt = prepareStartedAtMs
                if (startedAt > 0L) {
                    android.util.Log.i(
                        "MobsterPlaybackMetrics",
                        "surface=home prepare_to_first_frame_ms=${SystemClock.elapsedRealtime() - startedAt}"
                    )
                    prepareStartedAtMs = 0L
                }
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                android.util.Log.w(
                    "MobsterPlaybackMetrics",
                    "surface=full player_error=${error.errorCodeName}"
                )
            }
            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                persistPlaybackPosition()
            }
        })
        restoreLastPlayback()
        progressHandler.post(checkpoint)
    }

    private fun restoreLastPlayback() {
        val key = preferences.getString(KEY_ACTIVE_PLAYBACK_KEY, null) ?: return
        val storedDescriptor = preferences.getString(KEY_ACTIVE_PLAYBACK_DESCRIPTOR, null) ?: return
        val descriptor = runCatching { decryptPlaybackDescriptor(storedDescriptor) }.getOrElse {
            android.util.Log.w("MobsterPlayback", "Saved playback credentials could not be decrypted type=${it.javaClass.simpleName}")
            clearSavedPlayback()
            return
        }
        if (!storedDescriptor.startsWith("v1:")) {
            runCatching {
                preferences.edit().putString(
                    KEY_ACTIVE_PLAYBACK_DESCRIPTOR, encryptPlaybackDescriptor(descriptor)
                ).apply()
            }.onFailure {
                android.util.Log.w("MobsterPlayback", "Unable to secure legacy playback descriptor type=${it.javaClass.simpleName}")
            }
        }
        val savedPosition = preferences.getLong(positionKey(key), 0L).coerceAtLeast(0L)
        // A process restart must never resume video in the background.
        val wasPlaying = false
        preferences.edit().putBoolean(KEY_PLAY_WHEN_READY, false).apply()
        val json = runCatching { JSONObject(descriptor) }.getOrElse {
            clearSavedPlayback()
            return
        }
        val pageUrl = json.optString("page_url")
        if (pageUrl.startsWith("https://") || pageUrl.startsWith("http://")) {
            // CDN URLs are commonly signed and short-lived. Re-extract from the
            // original page after process death instead of blindly replaying them.
            restoreJob = restoreScope.launch {
                try {
                    val resolverHeaders = buildMap {
                        put("Referer", pageUrl)
                        put("User-Agent", android.webkit.WebSettings.getDefaultUserAgent(this@MobsterPlaybackService))
                        val cookie = runCatching {
                            android.webkit.CookieManager.getInstance().getCookie(pageUrl)
                        }.getOrNull().orEmpty()
                        if (cookie.isNotBlank()) put("Cookie", cookie)
                    }
                    val raw = PlaybackStreamResolver.resolve(
                        this@MobsterPlaybackService,
                        pageUrl,
                        JSONObject(resolverHeaders).toString(),
                        forceRefresh = true
                    )
                    val fresh = JSONObject(raw)
                    require(fresh.optBoolean("ok")) {
                        fresh.optString("error", "The source could not provide a fresh stream.")
                    }
                    if (activePlaybackKey != null && activePlaybackKey != key) return@launch
                    val source = createResolvedMediaSource(fresh)
                    val freshDescriptor = JSONObject()
                        .put("page_url", pageUrl)
                        .put("stream_url", fresh.optString("url"))
                        .put("headers", fresh.optJSONObject("http_headers") ?: JSONObject())
                    if (fresh.optString("video_url").isNotBlank() && fresh.optString("audio_url").isNotBlank()) {
                        freshDescriptor.put("video_url", fresh.optString("video_url"))
                            .put("audio_url", fresh.optString("audio_url"))
                            .put("video_headers", fresh.optJSONObject("video_headers") ?: JSONObject())
                            .put("audio_headers", fresh.optJSONObject("audio_headers") ?: JSONObject())
                    }
                    preferences.edit().putString(
                        KEY_ACTIVE_PLAYBACK_DESCRIPTOR, encryptPlaybackDescriptor(freshDescriptor.toString())
                    ).apply()
                    activePlaybackKey = key
                    player.setMediaSource(source)
                    player.seekTo(savedPosition)
                    player.prepare()
                    player.playWhenReady = wasPlaying
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    android.util.Log.w("MobsterPlayback", "Fresh playback restoration failed type=${error.javaClass.simpleName}")
                    // Keep the encrypted source-page descriptor so a later user
                    // retry can resolve again; don't discard recoverable history.
                    player.stop()
                }
            }
            return
        }
        // Backward compatibility for descriptors written before source-page
        // restoration was introduced.
        runCatching {
            val source = createResolvedMediaSource(json)
            activePlaybackKey = key
            player.setMediaSource(source)
            player.seekTo(savedPosition)
            player.prepare()
            player.playWhenReady = wasPlaying
        }.onFailure {
            android.util.Log.w("MobsterPlayback", "Unable to restore previous playback source type=${it.javaClass.simpleName}")
            clearSavedPlayback()
        }
    }

    @OptIn(UnstableApi::class)
    private fun createResolvedMediaItem(
        json: JSONObject,
        title: String = json.optString("title", "Video"),
        mediaId: String = json.optString("page_url")
    ): MediaItem {
        val videoUrl = json.optString("video_url")
        val url = videoUrl.ifBlank { json.optString("url").ifBlank { json.optString("stream_url") } }
        require(url.startsWith("https://") || url.startsWith("http://")) {
            "Resolved playback URL is invalid"
        }
        val subtitles = buildList {
            var defaultTrackAssigned = false
            val tracks = json.optJSONArray("subtitles") ?: return@buildList
            for (index in 0 until tracks.length()) {
                val track = tracks.optJSONObject(index) ?: continue
                val trackUrl = track.optString("url")
                val language = track.optString("language")
                val mime = when (track.optString("ext").lowercase()) {
                    "vtt" -> MimeTypes.TEXT_VTT
                    "srt" -> MimeTypes.APPLICATION_SUBRIP
                    "ttml" -> MimeTypes.APPLICATION_TTML
                    "ass", "ssa" -> MimeTypes.TEXT_SSA
                    else -> null
                }
                if ((trackUrl.startsWith("https://") || trackUrl.startsWith("http://")) && mime != null) {
                    val configuration = MediaItem.SubtitleConfiguration.Builder(android.net.Uri.parse(trackUrl))
                        .setMimeType(mime)
                        .setLanguage(language)
                        .setLabel(track.optString("name").ifBlank { language })
                        .setRoleFlags(C.ROLE_FLAG_SUBTITLE)
                    if (track.optBoolean("is_default", false) && !defaultTrackAssigned) {
                        configuration.setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                        defaultTrackAssigned = true
                    }
                    add(configuration.build())
                }
            }
        }
        return MediaItem.Builder()
            .setMediaId(mediaId.ifBlank { url })
            .setUri(url)
            .setMimeType(MobsterInstantPlaybackEngine.inferMimeType(url, json.optString("mime_type")))
            .setMediaMetadata(
                androidx.media3.common.MediaMetadata.Builder()
                    .setTitle(title).setDisplayTitle(title).build()
            )
            .setSubtitleConfigurations(subtitles)
            .build()
    }

    /**
     * Drop stale entries when Home starts a fresh query/refresh. Keep the
     * currently playing managed source attached; removing it mid-playback can
     * interrupt the active player. All other entries belong to the old feed.
     */
    private fun resetHomePreloadWindow() {
        if (!::preloadManager.isInitialized) return
        val iterator = preloadedHomeSources.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key != activePlaybackKey) {
                preloadManager.remove(entry.value.source)
                iterator.remove()
            }
        }
        val activeIndex = activePlaybackKey?.let { preloadedHomeSources[it]?.index }
        homePreloadPolicy.currentIndex = activeIndex ?: C.INDEX_UNSET
        if (activeIndex != null) preloadManager.setCurrentPlayingIndex(activeIndex)
        preloadManager.invalidate()
        android.util.Log.d(
            "MobsterPlaybackMetrics",
            "surface=home preload_window_reset retained_active=" + (activeIndex != null) +
                " count=" + preloadedHomeSources.size
        )
    }

    private fun registerHomePreload(pageUrl: String, title: String, payload: String, index: Int) {
        if (!::preloadManager.isInitialized || index < 0) return
        try {
            val json = JSONObject(payload)
            if (!json.optBoolean("ok")) return
            json.put("page_url", pageUrl)
            json.put("title", title)
            val item = createResolvedMediaItem(json, title, pageUrl)
            homePreloadPolicy.currentIndex = intentCurrentIndex.takeIf { it != C.INDEX_UNSET } ?: index
            preloadedHomeSources[pageUrl]?.let { existing ->
                if (existing.item == item && existing.index == index) {
                    preloadManager.setCurrentPlayingIndex(homePreloadPolicy.currentIndex)
                    preloadManager.invalidate()
                    return
                }
                preloadManager.remove(existing.source)
                preloadedHomeSources.remove(pageUrl)
            }
            val mediaSourceBuildStartedAtMs = SystemClock.elapsedRealtime()
            val source = createResolvedMediaSource(json, item)
            android.util.Log.d(
                "MobsterPlaybackMetrics",
                "stage=media_source_built surface=home mode=preload " +
                    "media_source_build_ms=${SystemClock.elapsedRealtime() - mediaSourceBuildStartedAtMs}"
            )
            preloadedHomeSources[pageUrl] = HomeRegisteredSource(item, source, index)
            preloadManager.add(source, index)
            preloadManager.setCurrentPlayingIndex(homePreloadPolicy.currentIndex)
            preloadManager.invalidate()
            val iterator = preloadedHomeSources.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (kotlin.math.abs(entry.value.index - homePreloadPolicy.currentIndex) > playbackTuning.preloadDepth &&
                    entry.key != activePlaybackKey
                ) {
                    preloadManager.remove(entry.value.source)
                    iterator.remove()
                }
            }
            android.util.Log.d(
                "MobsterPlaybackMetrics",
                "surface=home source_registered index=" + index +
                    " current=" + homePreloadPolicy.currentIndex +
                    " count=" + preloadedHomeSources.size
            )
        } catch (error: Exception) {
            android.util.Log.w("MobsterPreload", "Unable to register Home media source type=${error.javaClass.simpleName}")
        }
    }

    private fun createResolvedMediaSource(
        json: JSONObject,
        item: MediaItem = createResolvedMediaItem(json)
    ): MediaSource {
        fun headers(name: String): Map<String, String> {
            val obj = json.optJSONObject(name) ?: return emptyMap()
            val result = linkedMapOf<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val header = keys.next()
                result[header] = obj.optString(header)
            }
            return result
        }
        val videoUrl = json.optString("video_url")
        val audioUrl = json.optString("audio_url")
        return if (videoUrl.isNotBlank() && audioUrl.isNotBlank()) {
            val video = MediaPlaybackCache.mediaSourceFactory(this, headers("video_headers"))
                .createMediaSource(item)
            val audio = MediaPlaybackCache.mediaSourceFactory(this, headers("audio_headers"))
                .createMediaSource(MediaItem.fromUri(audioUrl))
            MergingMediaSource(true, video, audio)
        } else {
            val url = json.optString("url").ifBlank { json.optString("stream_url") }
            require(url.startsWith("https://") || url.startsWith("http://")) {
                "Resolved playback URL is invalid"
            }
            MediaPlaybackCache.mediaSourceFactory(this, headers("http_headers").ifEmpty { headers("headers") })
                .createMediaSource(item)
        }
    }

    private fun clearSavedPlayback() {
        preferences.edit().remove(KEY_ACTIVE_PLAYBACK_KEY)
            .remove(KEY_ACTIVE_PLAYBACK_DESCRIPTOR).remove(KEY_PLAY_WHEN_READY).apply()
    }

    private fun pauseForBackgroundInternal() {
        if (!::player.isInitialized) return
        player.pause()
        persistPlaybackPosition()
        preferences.edit().putBoolean(KEY_PLAY_WHEN_READY, false).apply()
        // Remove external transport controls so they cannot restart video.
        mediaSession?.release()
        mediaSession = null
        stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_PLAYBACK) {
            localBinder.stopPlayback()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_PAUSE_FOR_BACKGROUND) {
            if (::player.isInitialized) {
                player.pause()
                persistPlaybackPosition()
                preferences.edit().putBoolean(KEY_PLAY_WHEN_READY, false).apply()
            }
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_RESET_HOME_PRELOADS) {
            resetHomePreloadWindow()
        }
        if (intent?.action == ACTION_PRELOAD_RESOLVED) {
            val pageUrl = intent.getStringExtra(EXTRA_PRELOAD_URL).orEmpty()
            val title = intent.getStringExtra(EXTRA_PRELOAD_TITLE).orEmpty()
            val payload = intent.getStringExtra(EXTRA_PRELOAD_PAYLOAD).orEmpty()
            val index = intent.getIntExtra(EXTRA_PRELOAD_INDEX, -1)
            intentCurrentIndex = intent.getIntExtra(EXTRA_PRELOAD_CURRENT_INDEX, C.INDEX_UNSET)
            if (pageUrl.isNotBlank() && payload.isNotBlank()) {
                registerHomePreload(pageUrl, title, payload, index)
            }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onBind(intent: Intent?): IBinder {
        return if (intent?.action == ACTION_LOCAL_BIND) localBinder
        else requireNotNull(super.onBind(intent)) { "MediaSessionService did not provide its session binder" }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession?.takeIf { controllerInfo.isTrusted || controllerInfo.packageName == packageName }

    override fun onTaskRemoved(rootIntent: Intent?) {
        persistPlaybackPosition()
        if (!player.isPlaying) stopSelf()
    }

    /**
     * Playback descriptors may contain signed URLs, cookies, and authorization
     * headers. Encrypt them with an Android Keystore key instead of persisting
     * those credentials as plaintext in SharedPreferences.
     */
    private fun playbackDescriptorKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(KEY_PLAYBACK_DESCRIPTOR_KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_PLAYBACK_DESCRIPTOR_KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private fun encryptPlaybackDescriptor(value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, playbackDescriptorKey())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val payload = cipher.iv + encrypted
        return "v1:" + Base64.encodeToString(payload, Base64.NO_WRAP)
    }

    private fun decryptPlaybackDescriptor(value: String): String {
        // Migrate descriptors written by earlier builds: encrypt them on the
        // next playback write, but never treat ciphertext as a URL/JSON string.
        if (!value.startsWith("v1:")) return value
        val payload = Base64.decode(value.substring(3), Base64.NO_WRAP)
        require(payload.size > 12) { "Saved playback descriptor is truncated" }
        val iv = payload.copyOfRange(0, 12)
        val ciphertext = payload.copyOfRange(12, payload.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, playbackDescriptorKey(), GCMParameterSpec(128, iv))
        return cipher.doFinal(ciphertext).toString(Charsets.UTF_8)
    }

    private fun persistPlaybackPosition() {
        if (!::player.isInitialized) return
        val key = activePlaybackKey ?: return
        if (player.playbackState == Player.STATE_ENDED) {
            preferences.edit().remove(positionKey(key)).apply()
            return
        }
        preferences.edit().putLong(positionKey(key), player.currentPosition.coerceAtLeast(0L))
            .putBoolean(KEY_PLAY_WHEN_READY, player.playWhenReady).apply()
    }

    private fun positionKey(key: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        return "position_" + digest.joinToString("") { "%02x".format(it) }
    }

    override fun onDestroy() {
        persistPlaybackPosition()
        progressHandler.removeCallbacks(checkpoint)
        restoreScope.cancel()
        isPlaying = false
        if (runningInstance === this) runningInstance = null
        mediaSession?.release()
        mediaSession = null
        if (::player.isInitialized) {
            adaptiveQualityController?.release()
            adaptiveQualityController = null
            player.stop()
            player.clearMediaItems()
            if (::preloadManager.isInitialized) preloadManager.release()
            player.release()
        }
        preloadedHomeSources.clear()
        super.onDestroy()
    }

    companion object {
        @Volatile private var runningInstance: MobsterPlaybackService? = null

        /** Pause active video when the app leaves the foreground; never resume it automatically. */
        fun pauseForBackground() {
            runningInstance?.pauseForBackgroundInternal()
        }

        @Volatile var isPlaying: Boolean = false
            private set
        const val ACTION_LOCAL_BIND = "com.inzyhere.mobster.LOCAL_PLAYBACK_BIND"
        const val ACTION_STOP_PLAYBACK = "com.inzyhere.mobster.STOP_PLAYBACK"
        const val ACTION_PAUSE_FOR_BACKGROUND = "com.inzyhere.mobster.PAUSE_FOR_BACKGROUND"
        const val ACTION_PRELOAD_RESOLVED = "com.inzyhere.mobster.PRELOAD_RESOLVED"
        const val ACTION_RESET_HOME_PRELOADS = "com.inzyhere.mobster.RESET_HOME_PRELOADS"
        const val EXTRA_PRELOAD_URL = "preload_url"
        const val EXTRA_PRELOAD_TITLE = "preload_title"
        const val EXTRA_PRELOAD_PAYLOAD = "preload_payload"
        const val EXTRA_PRELOAD_INDEX = "preload_index"
        const val EXTRA_PRELOAD_CURRENT_INDEX = "preload_current_index"
        private const val KEY_ACTIVE_PLAYBACK_KEY = "active_playback_key"
        private const val KEY_ACTIVE_PLAYBACK_DESCRIPTOR = "active_playback_descriptor"
        private const val KEY_PLAYBACK_DESCRIPTOR_KEY_ALIAS = "mobster_playback_descriptor_v1"
        private const val KEY_PLAY_WHEN_READY = "play_when_ready"
    }
}
