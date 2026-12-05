package com.inzyhere.universalvideoextractor

import android.content.Context
import android.os.SystemClock
import java.util.UUID

/**
 * Correlates foreground-app identity, content candidates and UID traffic.
 * Traffic is supporting evidence only; it never yields decrypted URLs.
 */
internal class MediaSessionTracker(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("vidzap_settings", Context.MODE_PRIVATE)

    private var sessionId = ""
    private var foregroundPackage = ""
    private var lastCandidate = ""
    private var lastCandidateSource = ""
    private var lastFingerprint = ""
    private var lastCandidateAt = 0L
    private var trafficEvents = 0
    private var totalRxBytes = 0L
    private var totalTxBytes = 0L
    private var lastTrafficAt = 0L

    @Synchronized
    fun onForegroundAppChanged(packageName: String) {
        if (packageName.isBlank() || packageName == foregroundPackage) return
        foregroundPackage = packageName
        sessionId = UUID.randomUUID().toString()
        resetCandidate()
        trafficEvents = 0
        totalRxBytes = 0L
        totalTxBytes = 0L
        lastTrafficAt = 0L
        persist("app_changed")
    }

    @Synchronized
    fun onCandidate(
        packageName: String,
        url: String,
        source: String,
        fingerprint: String = ""
    ): Boolean {
        if (packageName.isBlank() || packageName != foregroundPackage || url.isBlank()) return false
        val identity = fingerprint.ifBlank { url }
        if (url == lastCandidate && identity == lastFingerprint) return false

        lastCandidate = url
        lastCandidateSource = source
        lastFingerprint = identity
        lastCandidateAt = SystemClock.elapsedRealtime()
        persist("candidate_changed")
        return true
    }

    @Synchronized
    fun onTraffic(packageName: String, rxDelta: Long, txDelta: Long, elapsedMs: Long) {
        if (packageName.isBlank() || packageName != foregroundPackage) return
        if (rxDelta <= 0L && txDelta <= 0L) return

        trafficEvents++
        totalRxBytes += rxDelta.coerceAtLeast(0L)
        totalTxBytes += txDelta.coerceAtLeast(0L)
        lastTrafficAt = SystemClock.elapsedRealtime()
        persist("traffic")
    }

    @Synchronized
    fun clear() {
        foregroundPackage = ""
        sessionId = ""
        resetCandidate()
        trafficEvents = 0
        totalRxBytes = 0L
        totalTxBytes = 0L
        lastTrafficAt = 0L
        persist("idle")
    }

    private fun resetCandidate() {
        lastCandidate = ""
        lastCandidateSource = ""
        lastFingerprint = ""
        lastCandidateAt = 0L
    }

    private fun persist(state: String) {
        prefs.edit()
            .putString(KEY_SESSION_ID, sessionId)
            .putString(KEY_FOREGROUND_PACKAGE, foregroundPackage)
            .putString(KEY_CURRENT_CANDIDATE, lastCandidate)
            .putString(KEY_CANDIDATE_SOURCE, lastCandidateSource)
            .putString(KEY_CANDIDATE_FINGERPRINT, lastFingerprint)
            .putLong(KEY_CANDIDATE_AT, lastCandidateAt)
            .putInt(KEY_TRAFFIC_EVENTS, trafficEvents)
            .putLong(KEY_TOTAL_RX, totalRxBytes)
            .putLong(KEY_TOTAL_TX, totalTxBytes)
            .putLong(KEY_LAST_TRAFFIC_AT, lastTrafficAt)
            .putString(KEY_SESSION_STATE, state)
            .apply()
    }

    companion object {
        const val KEY_SESSION_ID = "media_session_id"
        const val KEY_FOREGROUND_PACKAGE = "media_session_foreground_package"
        const val KEY_CURRENT_CANDIDATE = "media_session_current_candidate"
        const val KEY_CANDIDATE_SOURCE = "media_session_candidate_source"
        const val KEY_CANDIDATE_FINGERPRINT = "media_session_candidate_fingerprint"
        const val KEY_CANDIDATE_AT = "media_session_candidate_at"
        const val KEY_TRAFFIC_EVENTS = "media_session_traffic_events"
        const val KEY_TOTAL_RX = "media_session_total_rx"
        const val KEY_TOTAL_TX = "media_session_total_tx"
        const val KEY_LAST_TRAFFIC_AT = "media_session_last_traffic_at"
        const val KEY_SESSION_STATE = "media_session_state"
    }
}
