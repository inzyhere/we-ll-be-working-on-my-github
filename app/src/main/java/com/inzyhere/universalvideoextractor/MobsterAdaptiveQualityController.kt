package com.inzyhere.universalvideoextractor

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import java.io.IOException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener

/**
 * Live adaptive-quality guard layered over Media3's native adaptive track selector.
 *
 * Media3 still chooses between the manifest's actual representations. This
 * controller only applies a conservative upper bitrate/size envelope using
 * measured delivery throughput, decoder support, memory pressure, buffer health
 * and recent delivery errors. It never invents renditions or transcodes a file.
 */
@OptIn(UnstableApi::class)
internal class MobsterAdaptiveQualityController(
    context: Context,
    private val player: ExoPlayer,
    private val surface: String,
    private val dynamicLoadControl: MobsterDynamicLoadControl? = null
) : Player.Listener, AnalyticsListener {

    private val appContext = context.applicationContext
    private val activityManager = appContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    private val memoryInfo = ActivityManager.MemoryInfo()
    private var throughputEwmaBps = 0L
    private var lastEstimateAtMs = 0L
    private var recentDeliveryFailures = 0
    private var failureWindowStartedAtMs = 0L
    private var recentSlowLoads = 0
    private var slowLoadWindowStartedAtMs = 0L
    private var recentDroppedFrames = 0
    private var droppedFrameWindowStartedAtMs = 0L
    private var lastAppliedBitrate = Int.MAX_VALUE
    private var lastAppliedMaxWidth = 1920
    private var lastAppliedMaxHeight = 1080
    private var pendingUpgradeSinceMs = 0L
    private var lastAppliedMinBufferMs = -1
    private var lastAppliedMaxBufferMs = -1
    private var lastAppliedTargetBufferBytes = -1
    private var released = false

    init {
        player.addListener(this)
        player.addAnalyticsListener(this)
        applyPolicy("initial")
    }

    override fun onBandwidthEstimate(
        eventTime: AnalyticsListener.EventTime,
        totalLoadTimeMs: Int,
        totalBytesLoaded: Long,
        bitrateEstimate: Long
    ) {
        if (released || totalBytesLoaded <= 0L || totalLoadTimeMs <= 0) return
        val measured = bitrateEstimate.takeIf { it > 0L }
            ?: (totalBytesLoaded * 8_000L / totalLoadTimeMs).coerceAtLeast(1L)
        // Ignore implausible spikes from tiny cached loads; otherwise use a
        // smoothed estimate so quality does not oscillate between adjacent tiers.
        if (totalBytesLoaded >= 32 * 1024L) {
            throughputEwmaBps = if (throughputEwmaBps <= 0L) measured
            else (throughputEwmaBps * 0.72 + measured * 0.28).toLong()
            lastEstimateAtMs = SystemClock.elapsedRealtime()
            applyPolicy("throughput")
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        if (released || !isDeliveryFailure(error)) return
        val now = SystemClock.elapsedRealtime()
        if (failureWindowStartedAtMs == 0L || now - failureWindowStartedAtMs > FAILURE_WINDOW_MS) {
            failureWindowStartedAtMs = now
            recentDeliveryFailures = 0
        }
        recentDeliveryFailures = (recentDeliveryFailures + 1).coerceAtMost(4)
        applyPolicy("playback_error")
    }

    override fun onLoadCompleted(
        eventTime: AnalyticsListener.EventTime,
        loadEventInfo: LoadEventInfo,
        mediaLoadData: MediaLoadData
    ) {
        if (released || mediaLoadData.dataType != C.DATA_TYPE_MEDIA) return
        val now = SystemClock.elapsedRealtime()
        val durationMs = loadEventInfo.loadDurationMs.coerceAtLeast(0L)
        if (durationMs >= SLOW_LOAD_THRESHOLD_MS) {
            if (slowLoadWindowStartedAtMs == 0L || now - slowLoadWindowStartedAtMs > FAILURE_WINDOW_MS) {
                slowLoadWindowStartedAtMs = now
                recentSlowLoads = 0
            }
            recentSlowLoads = (recentSlowLoads + 1).coerceAtMost(4)
        } else if (durationMs > 0L && recentSlowLoads > 0) {
            recentSlowLoads = (recentSlowLoads - 1).coerceAtLeast(0)
        }
        applyPolicy("media_load_completed")
    }

    override fun onLoadError(
        eventTime: AnalyticsListener.EventTime,
        loadEventInfo: LoadEventInfo,
        mediaLoadData: MediaLoadData,
        error: IOException,
        wasCanceled: Boolean
    ) {
        if (released || wasCanceled || mediaLoadData.dataType != C.DATA_TYPE_MEDIA) return
        recordDeliveryFailure("media_load_error")
    }

    override fun onDroppedVideoFrames(
        eventTime: AnalyticsListener.EventTime,
        droppedFrames: Int,
        elapsedMs: Long
    ) {
        if (released || droppedFrames <= 0) return
        val now = SystemClock.elapsedRealtime()
        if (droppedFrameWindowStartedAtMs == 0L || now - droppedFrameWindowStartedAtMs > FRAME_WINDOW_MS) {
            droppedFrameWindowStartedAtMs = now
            recentDroppedFrames = 0
        }
        recentDroppedFrames = (recentDroppedFrames + droppedFrames).coerceAtMost(120)
        applyPolicy("dropped_frames")
    }

    private fun recordDeliveryFailure(reason: String) {
        val now = SystemClock.elapsedRealtime()
        if (failureWindowStartedAtMs == 0L || now - failureWindowStartedAtMs > FAILURE_WINDOW_MS) {
            failureWindowStartedAtMs = now
            recentDeliveryFailures = 0
        }
        recentDeliveryFailures = (recentDeliveryFailures + 1).coerceAtMost(4)
        applyPolicy(reason)
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (!released) applyPolicy("playback_state")
    }

    override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
        // HLS/DASH live state can become known only after the first manifest
        // refresh; recalculate the latency-oriented buffer policy on timeline updates.
        if (!released) applyPolicy("timeline")
    }

    override fun onTracksChanged(tracks: Tracks) {
        if (!released) applyPolicy("tracks")
    }

    private fun applyPolicy(reason: String) {
        if (released) return
        val now = SystemClock.elapsedRealtime()
        if (now - failureWindowStartedAtMs > FAILURE_WINDOW_MS) {
            recentDeliveryFailures = 0
            failureWindowStartedAtMs = 0L
        }
        if (now - slowLoadWindowStartedAtMs > FAILURE_WINDOW_MS) {
            recentSlowLoads = 0
            slowLoadWindowStartedAtMs = 0L
        }
        if (now - droppedFrameWindowStartedAtMs > FRAME_WINDOW_MS) {
            recentDroppedFrames = 0
            droppedFrameWindowStartedAtMs = 0L
        }
        val freshThroughput = throughputEwmaBps > 0L &&
            now - lastEstimateAtMs <= THROUGHPUT_STALE_MS
        val networkCap = if (freshThroughput) {
            (throughputEwmaBps * when {
                player.bufferedPosition - player.currentPosition < 2_000L -> 0.58
                player.bufferedPosition - player.currentPosition < 5_000L -> 0.68
                player.bufferedPosition - player.currentPosition > 12_000L -> 0.86
                else -> 0.76
            }).toLong().coerceIn(MIN_VIDEO_BITRATE_BPS, MAX_VIDEO_BITRATE_BPS)
        } else {
            // Without a useful segment sample, retain Media3's unconstrained ABR
            // behavior rather than making a guess from Android's link estimate.
            Int.MAX_VALUE.toLong()
        }

        activityManager.getMemoryInfo(memoryInfo)
        val memoryCap = when {
            memoryInfo.lowMemory || memoryInfo.availMem < 160L * 1024L * 1024L -> 1_200_000L
            memoryInfo.availMem < 280L * 1024L * 1024L -> 2_500_000L
            else -> MAX_VIDEO_BITRATE_BPS
        }
        val (decoderMaxWidth, decoderMaxHeight) = supportedVideoMaxSize()
        val bufferedAheadMs = (player.bufferedPosition - player.currentPosition).coerceAtLeast(0L)
        val memoryPressureHigh = memoryInfo.lowMemory || memoryInfo.availMem < 160L * 1024L * 1024L
        val memoryPressureMedium = memoryInfo.availMem < 280L * 1024L * 1024L
        val deliveryUnstable = recentDeliveryFailures > 0 || recentSlowLoads >= 2 ||
            (freshThroughput && bufferedAheadMs < 2_000L)
        val fastStableDelivery = freshThroughput && throughputEwmaBps >= 6_000_000L &&
            bufferedAheadMs >= 8_000L && recentDeliveryFailures == 0 && recentSlowLoads == 0
        val livePlayback = player.isCommandAvailable(Player.COMMAND_GET_CURRENT_MEDIA_ITEM) &&
            player.isCurrentMediaItemLive
        // Live broadcasts need a smaller latency-oriented reserve than VOD. Media3
        // still honors the manifest's target live offset; these bounds only prevent
        // Mobster's generic VOD recovery policy from accumulating excessive delay.
        val dynamicMinBufferMs = when {
            livePlayback && memoryPressureHigh -> 1_000
            livePlayback && deliveryUnstable -> 2_500
            livePlayback && fastStableDelivery -> 1_000
            livePlayback -> 1_800
            memoryPressureHigh -> 2_000
            deliveryUnstable -> 6_000
            fastStableDelivery -> 2_500
            else -> 3_500
        }
        val dynamicMaxBufferMs = when {
            livePlayback && memoryPressureHigh -> 4_000
            livePlayback && deliveryUnstable -> 8_000
            livePlayback && fastStableDelivery -> 6_000
            livePlayback -> 6_500
            memoryPressureHigh -> 9_000
            deliveryUnstable -> 24_000
            fastStableDelivery -> 16_000
            else -> 20_000
        }
        val dynamicTargetBytes = when {
            memoryPressureHigh -> 4 * 1024 * 1024
            memoryPressureMedium -> 7 * 1024 * 1024
            else -> 12 * 1024 * 1024
        }
        dynamicLoadControl?.updatePolicy(
            minBufferMs = dynamicMinBufferMs,
            maxBufferMs = dynamicMaxBufferMs,
            playbackBufferMs = when {
                livePlayback && fastStableDelivery -> 250
                livePlayback -> 350
                fastStableDelivery -> 350
                else -> 500
            },
            rebufferMs = when {
                livePlayback && deliveryUnstable -> 1_200
                livePlayback -> 700
                deliveryUnstable -> 1_500
                else -> 1_000
            },
            targetBufferBytes = dynamicTargetBytes,
            prioritizeTimeOverSize = !memoryPressureHigh
        )
        if (dynamicMinBufferMs != lastAppliedMinBufferMs ||
            dynamicMaxBufferMs != lastAppliedMaxBufferMs ||
            dynamicTargetBytes != lastAppliedTargetBufferBytes
        ) {
            Log.i(
                "MobsterPlaybackMetrics",
                "surface=$surface buffer_policy_ms=$dynamicMinBufferMs/$dynamicMaxBufferMs " +
                    "target_bytes=$dynamicTargetBytes memory_mb=${memoryInfo.availMem / (1024 * 1024)} " +
                    "delivery_unstable=$deliveryUnstable live=$livePlayback"
            )
            lastAppliedMinBufferMs = dynamicMinBufferMs
            lastAppliedMaxBufferMs = dynamicMaxBufferMs
            lastAppliedTargetBufferBytes = dynamicTargetBytes
        }
        val deliveryPenalty = when {
            recentDeliveryFailures >= 3 -> 0.38
            recentDeliveryFailures == 2 -> 0.52
            recentDeliveryFailures == 1 -> 0.72
            recentSlowLoads >= 3 -> 0.58
            recentSlowLoads == 2 -> 0.72
            recentSlowLoads == 1 -> 0.86
            else -> 1.0
        }
        val deliveryBase = if (networkCap == Int.MAX_VALUE.toLong()) {
            MAX_VIDEO_BITRATE_BPS
        } else networkCap
        val deliveryCap = (deliveryBase * deliveryPenalty).toLong()
        // Sustained decoder pressure is a separate device-capability signal.
        // Recover gradually as the rolling dropped-frame window expires.
        val decoderPenalty = when {
            recentDroppedFrames >= 45 -> 0.52
            recentDroppedFrames >= 20 -> 0.72
            recentDroppedFrames >= 8 -> 0.88
            else -> 1.0
        }
        val decoderCap = (MAX_VIDEO_BITRATE_BPS * decoderPenalty).toLong()
        val finalCap = minOf(networkCap, memoryCap, deliveryCap, decoderCap)
            .coerceIn(MIN_VIDEO_BITRATE_BPS, MAX_VIDEO_BITRATE_BPS).toInt()

        val sizeUpgrade = decoderMaxWidth > lastAppliedMaxWidth || decoderMaxHeight > lastAppliedMaxHeight
        val sizeDowngrade = decoderMaxWidth < lastAppliedMaxWidth || decoderMaxHeight < lastAppliedMaxHeight
        val bitrateUpgrade = finalCap > lastAppliedBitrate
        val bitrateDowngrade = finalCap < lastAppliedBitrate
        val upgradeRequested = bitrateUpgrade || sizeUpgrade
        val downgradeRequested = bitrateDowngrade || sizeDowngrade

        // Downgrades apply immediately to protect playback. Upgrades need sustained
        // headroom so noisy segment samples do not cause quality oscillation.
        if (downgradeRequested) {
            pendingUpgradeSinceMs = 0L
        } else if (upgradeRequested) {
            if (pendingUpgradeSinceMs == 0L) pendingUpgradeSinceMs = now
            if (now - pendingUpgradeSinceMs < UPGRADE_STABILITY_MS) return
        } else {
            pendingUpgradeSinceMs = 0L
        }

        if (finalCap != lastAppliedBitrate || decoderMaxWidth != lastAppliedMaxWidth || decoderMaxHeight != lastAppliedMaxHeight) {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setMaxVideoBitrate(finalCap)
                .setMaxVideoSize(decoderMaxWidth, decoderMaxHeight)
                .build()
            lastAppliedBitrate = finalCap
            lastAppliedMaxWidth = decoderMaxWidth
            lastAppliedMaxHeight = decoderMaxHeight
            pendingUpgradeSinceMs = 0L
            Log.i(
                "MobsterPlaybackMetrics",
                "surface=$surface adaptive_quality_cap_bps=$finalCap max_width=$decoderMaxWidth max_height=$decoderMaxHeight " +
                    "buffer_ms=${(player.bufferedPosition - player.currentPosition).coerceAtLeast(0)} " +
                    "throughput_bps=${if (freshThroughput) throughputEwmaBps else 0} " +
                    "memory_mb=${memoryInfo.availMem / (1024 * 1024)} delivery_failures=$recentDeliveryFailures " +
                    "slow_loads=$recentSlowLoads dropped_frames=$recentDroppedFrames " +
                    "buffer_policy_ms=$dynamicMinBufferMs/$dynamicMaxBufferMs live=$livePlayback reason=$reason"
            )
        }
    }

    private fun isDeliveryFailure(error: PlaybackException): Boolean {
        var cause: Throwable? = error
        repeat(12) {
            val current = cause ?: return false
            if (current.javaClass.simpleName in setOf(
                    "UnknownHostException", "SocketTimeoutException", "ConnectException",
                    "NoRouteToHostException", "EOFException", "HttpDataSourceException",
                    "InvalidResponseCodeException"
                )
            ) return true
            cause = current.cause
        }
        return false
    }

    private fun supportedVideoMaxSize(): Pair<Int, Int> {
        var maximumWidth = 1920
        var maximumHeight = 1080
        var foundSupportedVideo = false
        player.currentTracks.groups.forEach { group ->
            if (group.type != C.TRACK_TYPE_VIDEO) return@forEach
            for (index in 0 until group.length) {
                if (!group.isTrackSupported(index)) continue
                val format = group.getTrackFormat(index)
                if (format.width > 0 && format.height > 0) {
                    maximumWidth = maxOf(if (foundSupportedVideo) maximumWidth else 0, format.width)
                    maximumHeight = maxOf(if (foundSupportedVideo) maximumHeight else 0, format.height)
                    foundSupportedVideo = true
                }
            }
        }
        return if (foundSupportedVideo) {
            maximumWidth.coerceIn(144, 3840) to maximumHeight.coerceIn(144, 3840)
        } else {
            1920 to 1080
        }
    }

    fun release() {
        if (released) return
        released = true
        player.removeListener(this)
        player.removeAnalyticsListener(this)
    }

    private companion object {
        const val THROUGHPUT_STALE_MS = 20_000L
        const val FAILURE_WINDOW_MS = 18_000L
        const val FRAME_WINDOW_MS = 15_000L
        const val SLOW_LOAD_THRESHOLD_MS = 1_800L
        const val UPGRADE_STABILITY_MS = 8_000L
        const val MIN_VIDEO_BITRATE_BPS = 180_000L
        const val MAX_VIDEO_BITRATE_BPS = 16_000_000L
    }
}
