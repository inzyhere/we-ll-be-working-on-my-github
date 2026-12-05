package com.inzyhere.universalvideoextractor

import android.app.ActivityManager
import android.content.Context
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.util.Log
import androidx.media3.common.MimeTypes
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Device/network-aware policy shared by Mobster's feed players.
 *
 * This is a client-side playback coordinator, not a CDN or extractor. It
 * budgets preloading and startup buffers according to the current device.
 */
internal object MobsterInstantPlaybackEngine {
    private val tuningState = MutableStateFlow(
        Tuning(
            preloadDepth = 1,
            nextPreloadMs = 2_000L,
            secondPreloadMs = 0L,
            minBufferMs = 3_500,
            maxBufferMs = 20_000,
            playbackBufferMs = 500,
            rebufferMs = 1_200,
            fastNetwork = false
        )
    )
    private val monitoringLock = Any()
    @Volatile private var monitoringStarted = false

    data class Tuning(
        val preloadDepth: Int,
        val nextPreloadMs: Long,
        val secondPreloadMs: Long,
        val minBufferMs: Int,
        val maxBufferMs: Int,
        val playbackBufferMs: Int,
        val rebufferMs: Int,
        val fastNetwork: Boolean
    )

    fun observeTuning(context: Context): StateFlow<Tuning> {
        val app = context.applicationContext
        refreshTuning(app)
        if (!monitoringStarted) synchronized(monitoringLock) {
            if (!monitoringStarted) {
                runCatching {
                    val manager = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                    manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                        override fun onAvailable(network: android.net.Network) = refreshTuning(app)
                        override fun onLost(network: android.net.Network) = refreshTuning(app)
                        override fun onCapabilitiesChanged(
                            network: android.net.Network,
                            networkCapabilities: NetworkCapabilities
                        ) = refreshTuning(app)
                    })
                    // Data Saver changes do not consistently emit network capability
                    // callbacks, so observe Android's dedicated restriction broadcast.
                    ContextCompat.registerReceiver(
                        app,
                        object : BroadcastReceiver() {
                            override fun onReceive(context: Context?, intent: Intent?) {
                                refreshTuning(app)
                            }
                        },
                        IntentFilter(ConnectivityManager.ACTION_RESTRICT_BACKGROUND_CHANGED),
                        ContextCompat.RECEIVER_NOT_EXPORTED
                    )
                    app.registerComponentCallbacks(object : ComponentCallbacks2 {
                        override fun onTrimMemory(level: Int) {
                            if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) refreshTuning(app)
                        }
                        override fun onLowMemory() = refreshTuning(app)
                        override fun onConfigurationChanged(newConfig: Configuration) = Unit
                    })
                    monitoringStarted = true
                }.onFailure {
                    Log.w(
                        "MobsterPlaybackMetrics",
                        "network_monitor_registration_failed type=${it.javaClass.simpleName}"
                    )
                }
            }
        }
        return tuningState.asStateFlow()
    }

    private fun refreshTuning(context: Context) {
        val next = tuning(context)
        if (tuningState.value != next) {
            tuningState.value = next
            Log.i(
                "MobsterPlaybackMetrics",
                "network_policy_changed preload_depth=${next.preloadDepth} " +
                    "fast_network=${next.fastNetwork} buffer_ms=${next.minBufferMs}/${next.maxBufferMs}"
            )
        }
    }

    fun tuning(context: Context): Tuning {
        val app = context.applicationContext
        val activityManager = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memoryClass = runCatching { activityManager.memoryClass }.getOrDefault(192)
        val memoryInfo = ActivityManager.MemoryInfo()
        runCatching { activityManager.getMemoryInfo(memoryInfo) }
        val capabilities = runCatching {
            val manager = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            manager.activeNetwork?.let(manager::getNetworkCapabilities)
        }.getOrNull()
        val downstreamKbps = capabilities?.linkDownstreamBandwidthKbps ?: 0
        val unmetered = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
        val connected = capabilities?.let {
            it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } == true
        val backgroundRestricted = runCatching {
            val manager = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            // WHITELISTED means this app is explicitly allowed to use background
            // data while Data Saver is enabled. Only ENABLED represents an
            // actual restriction for this app; treating every non-DISABLED
            // state as restricted unnecessarily disables the second preload.
            manager.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
        }.getOrDefault(false)
        val networkThreshold = if (unmetered) 5_000 else 8_000
        val fastNetwork = connected && downstreamKbps >= networkThreshold && !backgroundRestricted
        val enoughMemory = memoryClass >= 256 && !memoryInfo.lowMemory &&
            memoryInfo.availMem >= 300L * 1024L * 1024L
        // Two ahead is reserved for devices with memory headroom and measured
        // network capacity. Metered/data-saver/low-memory conditions stay conservative.
        val depth = if (enoughMemory && fastNetwork) 2 else 1
        return if (depth == 2) {
            Tuning(
                preloadDepth = 2,
                nextPreloadMs = 3_000L,
                secondPreloadMs = 1_000L,
                minBufferMs = 2_500,
                maxBufferMs = 18_000,
                playbackBufferMs = 350,
                rebufferMs = 900,
                fastNetwork = true
            )
        } else {
            Tuning(
                preloadDepth = 1,
                nextPreloadMs = 2_000L,
                secondPreloadMs = 0L,
                minBufferMs = 3_500,
                maxBufferMs = 20_000,
                playbackBufferMs = 500,
                rebufferMs = 1_200,
                fastNetwork = false
            )
        }
    }

    /** Explicit MIME hints keep HLS/DASH adaptive manifests recognizable even
     * when a provider appends signed query parameters to the manifest URL. */
    fun inferMimeType(rawUrl: String, declaredMimeType: String? = null): String? {
        val declared = declaredMimeType.orEmpty().lowercase()
        if ("mpegurl" in declared || "m3u8" in declared) return MimeTypes.APPLICATION_M3U8
        if ("dash+xml" in declared || "mpd" in declared) return MimeTypes.APPLICATION_MPD
        val path = runCatching { Uri.parse(rawUrl).lastPathSegment.orEmpty() }
            .getOrDefault(rawUrl.substringBefore('?').substringAfterLast('/'))
            .lowercase()
        return when {
            path.endsWith(".m3u8") -> MimeTypes.APPLICATION_M3U8
            path.endsWith(".mpd") -> MimeTypes.APPLICATION_MPD
            else -> null
        }
    }
}
