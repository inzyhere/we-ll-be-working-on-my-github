package com.inzyhere.universalvideoextractor

import android.content.Context
import android.content.Intent

/** Single ingress for media candidates from browser, clipboard, and accessibility UI scans. */
object MediaDetectionCoordinator {
    const val ACTION_CANDIDATE = "com.inzyhere.vidzap.MEDIA_CANDIDATE"
    const val EXTRA_URL = "com.inzyhere.vidzap.MEDIA_URL"
    const val EXTRA_SOURCE = "com.inzyhere.vidzap.MEDIA_SOURCE"
    const val EXTRA_SOURCE_PACKAGE = "com.inzyhere.vidzap.MEDIA_SOURCE_PACKAGE"
    const val EXTRA_FINGERPRINT = "com.inzyhere.vidzap.MEDIA_FINGERPRINT"

    fun submit(
        context: Context,
        url: String,
        source: String,
        sourcePackage: String = context.packageName,
        fingerprint: String = ""
    ) {
        val normalized = url.trim()
        if (!normalized.startsWith("https://", true) &&
            !normalized.startsWith("http://", true)
        ) return
        val intent = Intent(ACTION_CANDIDATE).apply {
            setPackage(context.packageName)
            putExtra(EXTRA_URL, normalized)
            putExtra(EXTRA_SOURCE, source)
            putExtra(EXTRA_SOURCE_PACKAGE, sourcePackage)
            putExtra(EXTRA_FINGERPRINT, fingerprint)
        }
        context.sendBroadcast(intent)
    }
}
