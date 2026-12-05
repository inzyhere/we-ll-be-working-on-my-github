package com.inzyhere.universalvideoextractor

import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId

/**
 * Mutable, bounded buffer policy shared by a playback player and its preload manager.
 *
 * DefaultLoadControl still owns allocator lifecycle and track-based allocation.
 * These overrides apply live time/byte thresholds without rebuilding the player.
 */
@OptIn(UnstableApi::class)
internal class MobsterDynamicLoadControl(
    minBufferMs: Int,
    maxBufferMs: Int,
    playbackBufferMs: Int,
    rebufferMs: Int,
    targetBufferBytes: Int,
    prioritizeTimeOverSize: Boolean = true
) : DefaultLoadControl() {

    data class Policy(
        val minBufferMs: Int,
        val maxBufferMs: Int,
        val playbackBufferMs: Int,
        val rebufferMs: Int,
        val targetBufferBytes: Int,
        val prioritizeTimeOverSize: Boolean
    )

    @Volatile
    private var policy = Policy(
        minBufferMs.coerceAtLeast(500),
        maxBufferMs.coerceAtLeast(minBufferMs.coerceAtLeast(500)),
        playbackBufferMs.coerceIn(0, minBufferMs.coerceAtLeast(500)),
        rebufferMs.coerceIn(0, minBufferMs.coerceAtLeast(500)),
        targetBufferBytes.coerceAtLeast(1 * 1024 * 1024),
        prioritizeTimeOverSize
    )

    fun updatePolicy(
        minBufferMs: Int,
        maxBufferMs: Int,
        playbackBufferMs: Int,
        rebufferMs: Int,
        targetBufferBytes: Int,
        prioritizeTimeOverSize: Boolean
    ) {
        val minMs = minBufferMs.coerceIn(500, 30_000)
        policy = Policy(
            minBufferMs = minMs,
            maxBufferMs = maxBufferMs.coerceIn(minMs, 45_000),
            playbackBufferMs = playbackBufferMs.coerceIn(0, minMs),
            rebufferMs = rebufferMs.coerceIn(0, minMs),
            targetBufferBytes = targetBufferBytes.coerceIn(2 * 1024 * 1024, 24 * 1024 * 1024),
            prioritizeTimeOverSize = prioritizeTimeOverSize
        )
    }

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
        val current = policy
        var minimumBufferUs = current.minBufferMs * 1_000L
        if (parameters.playbackSpeed > 1f) {
            minimumBufferUs = Util.getMediaDurationForPlayoutDuration(
                minimumBufferUs,
                parameters.playbackSpeed
            ).coerceAtMost(current.maxBufferMs * 1_000L)
        }
        minimumBufferUs = minimumBufferUs.coerceAtLeast(500_000L)
        val maximumBufferUs = current.maxBufferMs * 1_000L
        val targetBytesReached = getAllocator().getTotalBytesAllocated() >= current.targetBufferBytes

        return when {
            parameters.bufferedDurationUs < minimumBufferUs ->
                current.prioritizeTimeOverSize || !targetBytesReached
            parameters.bufferedDurationUs >= maximumBufferUs || targetBytesReached -> false
            else -> true
        }
    }

    override fun shouldContinuePreloading(
        timeline: Timeline,
        mediaPeriodId: MediaPeriodId,
        bufferedDurationUs: Long
    ): Boolean {
        val current = policy
        // Preloads and the active player share the allocator. Stop speculative
        // loading at the shared memory budget instead of starving the visible item.
        return bufferedDurationUs < current.maxBufferMs * 1_000L &&
            getAllocator().getTotalBytesAllocated() < current.targetBufferBytes
    }

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        val current = policy
        val bufferedPlayoutUs = Util.getPlayoutDurationForMediaDuration(
            parameters.bufferedDurationUs,
            parameters.playbackSpeed
        )
        var requiredPlayoutUs = if (parameters.rebuffering) {
            current.rebufferMs * 1_000L
        } else {
            current.playbackBufferMs * 1_000L
        }
        if (parameters.targetLiveOffsetUs != C.TIME_UNSET) {
            requiredPlayoutUs = minOf(parameters.targetLiveOffsetUs / 2L, requiredPlayoutUs)
        }
        val targetBytesReached = getAllocator().getTotalBytesAllocated() >= current.targetBufferBytes
        return requiredPlayoutUs <= 0L ||
            bufferedPlayoutUs >= requiredPlayoutUs ||
            (!current.prioritizeTimeOverSize && targetBytesReached)
    }
}
