package com.inzyhere.universalvideoextractor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import androidx.annotation.RequiresApi
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Android 14+ user-initiated data transfer job for long-running BitTorrent
 * transfers. It is tied to a visible Add/Resume action. The job is explicitly
 * finished when all saved transfers are paused or removed; active transfers
 * stay attached to the UIDT lifecycle and fast-resume state is saved on stop.
 */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
class MobsterTorrentTransferJobService : JobService() {

    @Volatile private var activeParams: JobParameters? = null
    @Volatile private var monitorTask: ScheduledFuture<*>? = null
    private val finishing = AtomicBoolean(false)

    override fun onStartJob(params: JobParameters): Boolean {
        activeJob.set(true)
        createNotificationChannel()
        activeParams = params
        finishing.set(false)

        val pauseIntent = PendingIntent.getBroadcast(
            this,
            NOTIFICATION_ID,
            Intent(this, MobsterTorrentActionReceiver::class.java)
                .setAction(MobsterTorrentActionReceiver.ACTION_PAUSE_ALL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Mobster torrent transfers")
            .setContentText("Peer-to-peer transfers are running")
            .addAction(android.R.drawable.ic_media_pause, "Pause transfers", pauseIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        setNotification(
            params,
            NOTIFICATION_ID,
            notification,
            JobService.JOB_END_NOTIFICATION_POLICY_DETACH
        )

        MobsterTorrentEngine.startEngine(applicationContext)
        monitorTask?.cancel(false)
        monitorTask = monitor.scheduleWithFixedDelay({
            // Give the serialized engine command queue time to restore task
            // metadata before deciding that an empty queue means completion.
            if (MobsterTorrentEngine.hasRunnableTransfers() == false &&
                finishing.compareAndSet(false, true)
            ) {
                monitorTask?.cancel(false)
                MobsterTorrentEngine.stopEngine {
                    if (activeParams === params) {
                        activeParams = null
                        activeJob.set(false)
                        jobFinished(params, false)
                    }
                }
            }
        }, STARTUP_GRACE_SECONDS, MONITOR_INTERVAL_SECONDS, TimeUnit.SECONDS)
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        activeParams = null
        monitorTask?.cancel(false)
        monitorTask = null
        finishing.set(true)
        // Save verified-piece state before the native session is stopped. Only
        // ask Android to retry when an unpaused task still exists; returning true
        // for an empty/paused queue would resurrect a job after Remove/Pause All.
        activeJob.set(false)
        val shouldRetry = MobsterTorrentEngine.hasPersistedRunnableTransfers(this)
        MobsterTorrentEngine.stopEngine()
        return shouldRetry
    }

    override fun onDestroy() {
        monitorTask?.cancel(false)
        monitorTask = null
        activeJob.set(false)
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
                    description = "Shows user-initiated BitTorrent transfers"
                    setShowBadge(false)
                }
            )
        }
    }

    companion object {
        const val JOB_ID = 4208
        private const val CHANNEL_ID = "mobster_torrent_uidt"
        private const val NOTIFICATION_ID = 4208
        private const val STARTUP_GRACE_SECONDS = 5L
        private const val MONITOR_INTERVAL_SECONDS = 3L
        // JobScheduler does not expose a running UIDT job through getPendingJob().
        // This process-local guard prevents repeated Add actions from scheduling
        // duplicate work while the same JobService instance is already active.
        private val activeJob = AtomicBoolean(false)
        private val monitor = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "mobster-uidt-monitor").apply { isDaemon = true }
        }

        @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        fun schedule(context: Context): Boolean {
            return runCatching {
                val scheduler = context.getSystemService(JobScheduler::class.java) ?: return false
                if (activeJob.get() || scheduler.getPendingJob(JOB_ID) != null) return true
                val wifiOnly = context.getSharedPreferences("vidzap_settings", Context.MODE_PRIVATE)
                    .getBoolean("downloads_wifi_only", false)
                val builder = JobInfo.Builder(
                    JOB_ID,
                    ComponentName(context, MobsterTorrentTransferJobService::class.java)
                ).setUserInitiated(true)
                if (wifiOnly) {
                    // A metered Wi-Fi connection is still Wi-Fi; do not substitute
                    // JobInfo.NETWORK_TYPE_UNMETERED for a transport requirement.
                    val wifiRequest = NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .build()
                    builder.setRequiredNetwork(wifiRequest)
                } else {
                    builder.setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                }
                scheduler.schedule(builder.build()) == JobScheduler.RESULT_SUCCESS
            }.getOrDefault(false)
        }

        /**
         * Rebuild a pending Android 14+ transfer job after the Wi-Fi-only policy
         * changes. A running UIDT job is left alive; the torrent engine enforces
         * the new policy at runtime and will pause/resume its session accordingly.
         */
        fun refreshNetworkRequirement(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || activeJob.get()) return
            runCatching {
                val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
                if (scheduler.getPendingJob(JOB_ID) != null) scheduler.cancel(JOB_ID)
                if (MobsterTorrentEngine.hasPersistedRunnableTransfers(context)) {
                    schedule(context)
                }
            }.onFailure {
                android.util.Log.w("MobsterTorrent", "Could not refresh the torrent network requirement.", it)
            }
        }

        @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        fun cancel(context: Context) {
            context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
        }
    }
}
