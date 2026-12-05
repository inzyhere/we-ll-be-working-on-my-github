package com.inzyhere.universalvideoextractor

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

internal object MobsterPushRegistration {
    private const val PREFS = "mobster_push_registration"
    private const val DEVICE_IDS = "registered_device_ids"

    suspend fun registerCurrentToken(context: Context) {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        val token = FirebaseMessaging.getInstance().token.await()
        registerToken(context, token, uid)
    }

    suspend fun registerToken(context: Context, token: String, expectedUid: String? = null) {
        if (FirebaseAuth.getInstance().currentUser == null) return
        val deviceId = MobsterApi.registerPushDevice(token, expectedUid = expectedUid)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val ids = prefs.getStringSet(DEVICE_IDS, emptySet()).orEmpty().toMutableSet()
        ids.add(deviceId)
        prefs.edit().putStringSet(DEVICE_IDS, ids).apply()
    }

    suspend fun unregisterAll(context: Context) {
        if (FirebaseAuth.getInstance().currentUser == null) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val ids = prefs.getStringSet(DEVICE_IDS, emptySet()).orEmpty().toSet()
        ids.forEach { id -> runCatching { MobsterApi.unregisterPushDevice(id) } }
        prefs.edit().remove(DEVICE_IDS).apply()
    }
}

class MobsterMessagingService : FirebaseMessagingService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        serviceScope.launch {
            runCatching { MobsterPushRegistration.registerToken(applicationContext, token, uid) }
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        ensureNotificationChannel()
        val notificationId = message.data["notificationId"].orEmpty()
        val title = message.notification?.title?.takeIf(String::isNotBlank) ?: "Mobster"
        val body = message.notification?.body?.takeIf(String::isNotBlank) ?: "You have a new notification."
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (notificationId.isNotBlank()) putExtra("mobster_notification_id", notificationId)
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            notificationId.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        runCatching {
            NotificationManagerCompat.from(this).notify(notificationId.hashCode(), notification)
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "Mobster activity",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply { description = "Followers, requests and activity on your Mobster account." }
        )
    }

    companion object {
        private const val CHANNEL_ID = "mobster_notifications"
    }
}
