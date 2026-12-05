package com.inzyhere.universalvideoextractor

import android.app.Notification
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import java.net.URI
import java.security.MessageDigest

/**
 * Reads only the media URI an app voluntarily publishes in its Android media-session
 * metadata. It does not inspect process memory, private databases, HTTP packets or TLS.
 *
 * The user must explicitly enable this service in Android's Notification Access settings.
 */
class MediaSessionCaptureService : NotificationListenerService() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val activeControllers = mutableMapOf<String, Pair<MediaController, MediaController.Callback>>()

    override fun onListenerConnected() {
        super.onListenerConnected()
        runCatching { activeNotifications?.forEach(::attachSession) }
            .onFailure { Log.w(TAG, "Could not enumerate active media notifications", it) }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        attachSession(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        detachSession(sbn.key)
    }

    override fun onListenerDisconnected() {
        activeControllers.values.forEach { (controller, callback) ->
            runCatching { controller.unregisterCallback(callback) }
        }
        activeControllers.clear()
        super.onListenerDisconnected()
    }

    private fun attachSession(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        val token = readMediaSessionToken(sbn.notification) ?: return
        val key = sbn.key
        detachSession(key)
        val controller = runCatching { MediaController(this, token) }.getOrNull() ?: return

        val callback = object : MediaController.Callback() {
            override fun onMetadataChanged(metadata: MediaMetadata?) {
                inspect(controller, metadata)
            }

            override fun onPlaybackStateChanged(state: PlaybackState?) {
                inspect(controller, controller.metadata)
            }

            override fun onSessionDestroyed() {
                detachSession(key)
            }
        }
        activeControllers[key] = controller to callback
        runCatching {
            controller.registerCallback(callback, mainHandler)
            inspect(controller, controller.metadata)
        }.onFailure {
            Log.w(TAG, "Could not attach to media session from ${sbn.packageName}", it)
            detachSession(key)
        }
    }

    private fun detachSession(key: String) {
        val entry = activeControllers.remove(key) ?: return
        runCatching { entry.first.unregisterCallback(entry.second) }
    }

    private fun inspect(controller: MediaController, metadata: MediaMetadata?) {
        val state = controller.playbackState?.state ?: return
        if (state != PlaybackState.STATE_PLAYING &&
            state != PlaybackState.STATE_BUFFERING &&
            state != PlaybackState.STATE_CONNECTING
        ) return

        val rawUri = metadata?.getString(MediaMetadata.METADATA_KEY_MEDIA_URI)
            ?.trim()
            ?.takeIf(::isHttpUrl)
            ?: return
        val sourcePackage = controller.packageName.takeIf { it.isNotBlank() } ?: return
        val fingerprint = sha256("$sourcePackage|$rawUri")
        MediaDetectionCoordinator.submit(
            applicationContext,
            rawUri,
            source = "media_session",
            sourcePackage = sourcePackage,
            fingerprint = fingerprint
        )
    }

    private fun isHttpUrl(value: String): Boolean {
        val uri = runCatching { URI(value) }.getOrNull() ?: return false
        return (uri.scheme.equals("https", true) || uri.scheme.equals("http", true)) &&
            !uri.host.isNullOrBlank()
    }

    private fun readMediaSessionToken(notification: Notification): MediaSession.Token? {
        val extras: Bundle = notification.extras ?: return null
        return try {
            if (Build.VERSION.SDK_INT >= 33) {
                extras.getParcelable(Notification.EXTRA_MEDIA_SESSION, MediaSession.Token::class.java)
            } else {
                @Suppress("DEPRECATION")
                extras.getParcelable(Notification.EXTRA_MEDIA_SESSION) as? MediaSession.Token
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }

    companion object {
        private const val TAG = "MobsterMediaSession"
    }
}
