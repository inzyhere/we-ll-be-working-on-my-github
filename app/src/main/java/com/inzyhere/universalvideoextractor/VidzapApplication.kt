package com.inzyhere.universalvideoextractor

import android.app.Application
import androidx.work.Configuration
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.core.view.WindowCompat
import android.util.Log
import com.google.android.gms.net.CronetProviderInstaller
import java.util.concurrent.TimeUnit

class VidzapApplication : Application(), Configuration.Provider {
    override fun onCreate() {
        super.onCreate()
        MobsterCloudInteractions.start(this)
        // The recommendation worker uses account-scoped interaction signals and
        // local model caches to suggest downloads; it never downloads media automatically.
        runCatching {
            DownloadRecommendationWorker.scheduleCheck(this)
            val recommendationWork = PeriodicWorkRequestBuilder<DownloadRecommendationWorker>(
                24, TimeUnit.HOURS
            ).build()
            WorkManager.getInstance(this).enqueueUniquePeriodicWork(
                DownloadRecommendationWorker.UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                recommendationWork
            )
        }.onFailure {
            Log.w("MobsterDownloadTips", "Could not schedule smart download suggestions.", it)
        }
        // The Play Services Cronet provider is installed asynchronously. Player
        // creation remains non-blocking and keeps DefaultHttpDataSource as its
        // fallback until the provider is ready.
        runCatching {
            CronetProviderInstaller.installProvider(this)
                .addOnCompleteListener { task ->
                    if (task.isSuccessful) {
                        Log.i("MobsterCronet", "Google Play services Cronet provider is ready.")
                    } else {
                        Log.w("MobsterCronet", "Cronet provider unavailable; playback will use HTTP fallback.", task.exception)
                    }
                }
        }.onFailure {
            Log.w("MobsterCronet", "Could not request Cronet provider installation.", it)
        }
        // Keep every Activity's content below the system status/navigation bars.
        // This is applied centrally so secondary screens do not lose their top
        // tappable area on Android versions that enforce edge-to-edge layouts.
        var startedActivities = 0
        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        val pauseBackgroundPlayback = Runnable {
            if (startedActivities == 0) MobsterPlaybackService.pauseForBackground()
        }
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: android.app.Activity, state: android.os.Bundle?) {
                WindowCompat.setDecorFitsSystemWindows(activity.window, true)
            }
            override fun onActivityStarted(activity: android.app.Activity) {
                startedActivities++
                mainHandler.removeCallbacks(pauseBackgroundPlayback)
            }
            override fun onActivityResumed(activity: android.app.Activity) = Unit
            override fun onActivityPaused(activity: android.app.Activity) = Unit
            override fun onActivityStopped(activity: android.app.Activity) {
                startedActivities = (startedActivities - 1).coerceAtLeast(0)
                if (startedActivities == 0) mainHandler.postDelayed(pauseBackgroundPlayback, 350L)
            }
            override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: android.os.Bundle) = Unit
            override fun onActivityDestroyed(activity: android.app.Activity) = Unit
        })
    }
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setMaxSchedulerLimit(20)
            .setExecutor(java.util.concurrent.Executors.newFixedThreadPool(3))
            .setWorkerCoroutineContext(kotlinx.coroutines.Dispatchers.IO.limitedParallelism(3))
            .build()
}

