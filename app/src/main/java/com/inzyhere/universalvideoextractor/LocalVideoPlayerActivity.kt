package com.inzyhere.universalvideoextractor

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Replay10
import androidx.compose.material.icons.outlined.Forward10
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay

@UnstableApi
class LocalVideoPlayerActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mediaUri = intent.getStringExtra(EXTRA_MEDIA_URI)?.let(Uri::parse)
        val title = intent.getStringExtra(EXTRA_MEDIA_TITLE).orEmpty().ifBlank { "Downloaded video" }
        if (mediaUri == null || !mediaUri.scheme.equals("content", true) &&
            !mediaUri.scheme.equals("file", true)
        ) {
            finish()
            return
        }
        setContent {
            MobsterAppTheme {
                val context = LocalContext.current
                val lifecycleOwner = LocalLifecycleOwner.current
                val player = remember(mediaUri) {
                    ExoPlayer.Builder(context).build().apply {
                        setMediaItem(MediaItem.fromUri(mediaUri))
                        playWhenReady = true
                        prepare()
                    }
                }
                var isPlaying by remember(player) { mutableStateOf(player.isPlaying) }
                var positionMs by remember(player) { mutableLongStateOf(0L) }
                var durationMs by remember(player) { mutableLongStateOf(0L) }
                var controlsVisible by remember(player) { mutableStateOf(true) }
                var controlsRevision by remember(player) { mutableIntStateOf(0) }
                var isSeeking by remember(player) { mutableStateOf(false) }
                var seekDraft by remember(player) { mutableStateOf(0f) }

                DisposableEffect(player, lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_STOP) {
                            // Downloaded media must not keep playing after the app is backgrounded.
                            player.pause()
                            isPlaying = false
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose {
                        lifecycleOwner.lifecycle.removeObserver(observer)
                        player.release()
                    }
                }

                LaunchedEffect(player) {
                    while (true) {
                        isPlaying = player.isPlaying
                        durationMs = player.duration.takeIf { it > 0L } ?: 0L
                        if (!isSeeking) {
                            positionMs = player.currentPosition.coerceAtLeast(0L)
                            seekDraft = if (durationMs > 0L) {
                                (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
                            } else 0f
                        }
                        delay(350L)
                    }
                }

                LaunchedEffect(controlsRevision, controlsVisible, isPlaying, isSeeking) {
                    if (controlsVisible && isPlaying && !isSeeking) {
                        delay(2_800L)
                        controlsVisible = false
                    }
                }

                Surface(Modifier.fillMaxSize(), color = Color.Black) {
                    Box(Modifier.fillMaxSize()) {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { viewContext ->
                                PlayerView(viewContext).apply {
                                    useController = false
                                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                                    setOnClickListener {
                                        controlsVisible = !controlsVisible
                                        controlsRevision++
                                    }
                                    this.player = player
                                }
                            },
                            update = {
                                it.player = player
                                it.setOnClickListener {
                                    controlsVisible = !controlsVisible
                                    controlsRevision++
                                }
                            }
                        )

                        if (controlsVisible) {
                            Row(
                                Modifier.align(Alignment.TopStart)
                                    .fillMaxWidth()
                                    .background(Color.Black.copy(alpha = .30f))
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(onClick = { finish() }) {
                                    Icon(Icons.Outlined.ArrowBack, contentDescription = "Back",
                                        tint = Color.White)
                                }
                                Text(
                                    title,
                                    modifier = Modifier.weight(1f),
                                    color = Color.White,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1
                                )
                            }

                            Row(
                                Modifier.align(Alignment.Center),
                                horizontalArrangement = Arrangement.spacedBy(28.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(
                                    onClick = {
                                        player.seekTo((player.currentPosition - 10_000L).coerceAtLeast(0L))
                                        controlsRevision++
                                    },
                                    modifier = Modifier.size(52.dp)
                                        .background(Color.Black.copy(alpha = .42f), CircleShape)
                                ) {
                                    Icon(Icons.Outlined.Replay10, contentDescription = "Back 10 seconds",
                                        tint = Color.White, modifier = Modifier.size(28.dp))
                                }
                                IconButton(
                                    onClick = {
                                        if (player.isPlaying) player.pause() else player.play()
                                        isPlaying = player.isPlaying
                                        controlsVisible = true
                                        controlsRevision++
                                    },
                                    modifier = Modifier.size(68.dp)
                                        .background(Color.Black.copy(alpha = .56f), CircleShape)
                                ) {
                                    Icon(
                                        if (isPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                                        contentDescription = if (isPlaying) "Pause" else "Play",
                                        tint = Color.White,
                                        modifier = Modifier.size(40.dp)
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        val end = durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE
                                        player.seekTo((player.currentPosition + 10_000L).coerceAtMost(end))
                                        controlsRevision++
                                    },
                                    modifier = Modifier.size(52.dp)
                                        .background(Color.Black.copy(alpha = .42f), CircleShape)
                                ) {
                                    Icon(Icons.Outlined.Forward10, contentDescription = "Forward 10 seconds",
                                        tint = Color.White, modifier = Modifier.size(28.dp))
                                }
                            }

                            Column(
                                Modifier.align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .background(Color.Black.copy(alpha = .38f))
                                    .padding(horizontal = 16.dp, vertical = 10.dp)
                            ) {
                                Slider(
                                    value = seekDraft,
                                    onValueChange = {
                                        isSeeking = true
                                        seekDraft = it
                                        controlsRevision++
                                    },
                                    onValueChangeFinished = {
                                        if (durationMs > 0L) {
                                            val target = (seekDraft * durationMs).toLong()
                                            player.seekTo(target)
                                            positionMs = target
                                        }
                                        isSeeking = false
                                    },
                                    enabled = durationMs > 0L
                                )
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(formatPlaybackTime(if (isSeeking && durationMs > 0L)
                                        (seekDraft * durationMs).toLong() else positionMs),
                                        color = Color.White, style = MaterialTheme.typography.labelSmall)
                                    Text(formatPlaybackTime(durationMs), color = Color.White,
                                        style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val EXTRA_MEDIA_URI = "com.inzyhere.mobster.LOCAL_MEDIA_URI"
        const val EXTRA_MEDIA_TITLE = "com.inzyhere.mobster.LOCAL_MEDIA_TITLE"
    }
}

private fun formatPlaybackTime(milliseconds: Long): String {
    if (milliseconds <= 0L) return "0:00"
    val totalSeconds = milliseconds / 1_000L
    val hours = totalSeconds / 3_600L
    val minutes = (totalSeconds % 3_600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}
