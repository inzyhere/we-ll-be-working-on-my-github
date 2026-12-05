package com.inzyhere.universalvideoextractor

import android.content.Context
import android.net.TrafficStats
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log

/**
 * Non-invasive per-UID traffic activity sensor.
 *
 * It observes byte counters exposed by Android for the currently foreground
 * package. It does not create a VPN, intercept packets, inspect TLS, or read URLs.
 * This is a correlation signal for later media-session detection, not a media
 * source detector by itself.
 */
internal class AppNetworkActivityMonitor(
    context: Context,
    private val onTraffic: (packageName: String, rxDelta: Long, txDelta: Long, elapsedMs: Long) -> Unit = { _, _, _, _ -> }
) {
    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val prefs = appContext.getSharedPreferences("vidzap_settings", Context.MODE_PRIVATE)

    private var watchedPackage: String? = null
    private var watchedUid: Int = -1
    private var previousRx = TrafficStats.UNSUPPORTED.toLong()
    private var previousTx = TrafficStats.UNSUPPORTED.toLong()
    private var previousSampleAt = 0L
    private var running = false

    private val sampleTask = object : Runnable {
        override fun run() {
            if (!running) return
            sample()
            if (running) handler.postDelayed(this, SAMPLE_INTERVAL_MS)
        }
    }

    fun watch(packageName: String) {
        if (packageName.isBlank() || packageName == appContext.packageName) {
            stop()
            return
        }
        if (watchedPackage == packageName && running) return

        stop()
        val uid = runCatching {
            @Suppress("DEPRECATION")
            appContext.packageManager.getApplicationInfo(packageName, 0).uid
        }.getOrNull() ?: return

        watchedPackage = packageName
        watchedUid = uid
        previousRx = TrafficStats.getUidRxBytes(uid)
        previousTx = TrafficStats.getUidTxBytes(uid)
        previousSampleAt = SystemClock.elapsedRealtime()
        running = true

        prefs.edit()
            .putString(KEY_STATUS, if (previousRx >= 0L && previousTx >= 0L) "monitoring" else "unsupported")
            .putString(KEY_PACKAGE, packageName)
            .apply()

        handler.postDelayed(sampleTask, SAMPLE_INTERVAL_MS)
    }

    fun stop() {
        running = false
        handler.removeCallbacks(sampleTask)
        watchedPackage = null
        watchedUid = -1
        previousRx = TrafficStats.UNSUPPORTED.toLong()
        previousTx = TrafficStats.UNSUPPORTED.toLong()
        previousSampleAt = 0L
    }

    private fun sample() {
        val packageName = watchedPackage ?: return
        val uid = watchedUid
        if (uid < 0) return

        val rx = TrafficStats.getUidRxBytes(uid)
        val tx = TrafficStats.getUidTxBytes(uid)
        val now = SystemClock.elapsedRealtime()
        if (rx < 0L || tx < 0L) {
            prefs.edit().putString(KEY_STATUS, "unsupported").apply()
            stop()
            return
        }

        val rxDelta = if (previousRx >= 0L) (rx - previousRx).coerceAtLeast(0L) else 0L
        val txDelta = if (previousTx >= 0L) (tx - previousTx).coerceAtLeast(0L) else 0L
        val elapsed = if (previousSampleAt > 0L) now - previousSampleAt else SAMPLE_INTERVAL_MS

        previousRx = rx
        previousTx = tx
        previousSampleAt = now

        if (rxDelta > 0L || txDelta > 0L) {
            prefs.edit()
                .putString(KEY_STATUS, "active")
                .putString(KEY_LAST_PACKAGE, packageName)
                .putLong(KEY_LAST_RX_DELTA, rxDelta)
                .putLong(KEY_LAST_TX_DELTA, txDelta)
                .putLong(KEY_LAST_ACTIVITY_AT, now)
                .apply()

            Log.d(TAG, "Traffic activity: package=$packageName rx=$rxDelta tx=$txDelta elapsed=${elapsed}ms")
            onTraffic(packageName, rxDelta, txDelta, elapsed)
        }
    }

    companion object {
        private const val TAG = "VidzapNetworkSensor"
        private const val SAMPLE_INTERVAL_MS = 750L

        const val KEY_STATUS = "network_sensor_status"
        const val KEY_PACKAGE = "network_sensor_package"
        const val KEY_LAST_PACKAGE = "network_sensor_last_package"
        const val KEY_LAST_RX_DELTA = "network_sensor_last_rx_delta"
        const val KEY_LAST_TX_DELTA = "network_sensor_last_tx_delta"
        const val KEY_LAST_ACTIVITY_AT = "network_sensor_last_activity_at"
    }
}
