package com.inzyhere.universalvideoextractor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Compatibility lifecycle for Android versions below 14, or when a UIDT job
 * cannot be scheduled. Stops itself when every saved torrent is paused/removed.
 */
class MobsterTorrentService : Service() {
    @Volatile private var monitorTask: ScheduledFuture<*>? = null
    private val stopping = AtomicBoolean(false)

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stopping.set(false)
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        MobsterTorrentEngine.startEngine(applicationContext)
        monitorTask?.cancel(false)
        monitorTask = monitor.scheduleWithFixedDelay({
            if (MobsterTorrentEngine.hasRunnableTransfers() == false &&
                stopping.compareAndSet(false, true)
            ) {
                MobsterTorrentEngine.stopEngine {
                    // A fresh Add/Resume request may arrive while the native
                    // session is checkpointing. Do not let this older start
                    // request stop a service instance that has since received
                    // a newer startId.
                    if (stopSelfResult(startId)) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                    }
                }
            }
        }, STARTUP_GRACE_SECONDS, MONITOR_INTERVAL_SECONDS, TimeUnit.SECONDS)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @androidx.annotation.RequiresApi(35)
    override fun onTimeout(startId: Int, fgsType: Int) {
        monitorTask?.cancel(false)
        // Android 15 allows only a few seconds after this callback. Stop the
        // foreground service immediately; the engine checkpoints asynchronously.
        stopping.set(true)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
        MobsterTorrentEngine.stopEngine()
    }

    override fun onDestroy() {
        monitorTask?.cancel(false)
        monitorTask = null
        // The idle monitor and Android 15 timeout already requested an
        // orderly checkpoint. Avoid enqueueing a second stop behind a newly
        // accepted Add/Resume command during service teardown.
        if (!stopping.get()) MobsterTorrentEngine.stopEngine()
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Torrent transfers",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Shows when BitTorrent transfers are active"
                    setShowBadge(false)
                }
            )
        }
    }

    private fun buildNotification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val pauseIntent = PendingIntent.getBroadcast(
            this,
            NOTIFICATION_ID,
            Intent(this, MobsterTorrentActionReceiver::class.java)
                .setAction(MobsterTorrentActionReceiver.ACTION_PAUSE_ALL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return builder
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Mobster torrent transfers")
            .setContentText("Peer-to-peer transfers are running")
            .addAction(android.R.drawable.ic_media_pause, "Pause transfers", pauseIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "mobster_torrent_transfers"
        private const val NOTIFICATION_ID = 4207
        private const val STARTUP_GRACE_SECONDS = 5L
        private const val MONITOR_INTERVAL_SECONDS = 3L
        private val monitor = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "mobster-torrent-fgs-monitor").apply { isDaemon = true }
        }
    }
}
