package com.inzyhere.universalvideoextractor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Notification action that checkpoints and pauses every torrent gracefully. */
class MobsterTorrentActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == ACTION_PAUSE_ALL) {
            MobsterTorrentEngine.pauseAll(context.applicationContext)
        }
    }

    companion object {
        const val ACTION_PAUSE_ALL = "com.inzyhere.mobster.action.PAUSE_ALL_TORRENTS"
    }
}
