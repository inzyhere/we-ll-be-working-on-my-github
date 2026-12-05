package com.inzyhere.universalvideoextractor

import android.app.Application
import androidx.work.Configuration

/**
 * Keeps a bounded number of independent download jobs active at once.
 * Each job can also use a small number of concurrent HLS/DASH fragments.
 */
class VidzapApplication : Application(), Configuration.Provider {
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setMaxSchedulerLimit(20)
            .setExecutor(java.util.concurrent.Executors.newFixedThreadPool(3))
            .setWorkerCoroutineContext(kotlinx.coroutines.Dispatchers.IO.limitedParallelism(3))
            .build()
}

object DownloadConcurrency {
    val permits = kotlinx.coroutines.sync.Semaphore(3)
}
