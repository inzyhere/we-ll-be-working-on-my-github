package com.inzyhere.universalvideoextractor

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.chaquo.python.Python
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Foreground-only clipboard prompt. Android restricts background clipboard reads;
 * this intentionally never requests overlay permission or watches clipboard in background.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ClipboardDownloadPrompt(
    url: String?,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var title by remember(url) { mutableStateOf("Checking video…") }
    var thumbnail by remember(url) { mutableStateOf("") }
    var source by remember(url) { mutableStateOf("") }
    var loading by remember(url) { mutableStateOf(true) }
    var canDownload by remember(url) { mutableStateOf(false) }
    var showQualityPicker by remember(url) { mutableStateOf(false) }
    var dismissed by remember(url) { mutableStateOf(false) }

    fun dismissPrompt() {
        dismissed = true
        onDismiss()
    }

    LaunchedEffect(url) {
        val candidate = url?.takeIf { value ->
            val parsed = runCatching { Uri.parse(value) }.getOrNull()
            (parsed?.scheme.equals("https", true) || parsed?.scheme.equals("http", true)) &&
                !parsed?.host.isNullOrBlank()
        } ?: return@LaunchedEffect
        loading = true
        canDownload = false
        try {
            val raw = withContext(Dispatchers.IO) {
                ensureVidzapPython(context)
                Python.getInstance().getModule("ytdlp_bridge").callAttr(
                    "analyze",
                    candidate,
                    context.applicationInfo.nativeLibraryDir + "/libqjs.so"
                ).toString()
            }
            val json = JSONObject(raw)
            if (json.optBoolean("ok", false)) {
                title = json.optString("title").ifBlank { "Video ready to download" }
                thumbnail = json.optString("thumbnail")
                source = json.optString("extractor").ifBlank {
                    Uri.parse(candidate).host.orEmpty().removePrefix("www.")
                }
                canDownload = json.optJSONArray("formats")?.length()?.let { it > 0 } == true
            } else {
                title = "This link couldn't be prepared"
                source = Uri.parse(candidate).host.orEmpty().removePrefix("www.")
            }
        } catch (error: Exception) {
            title = "Couldn't load video details"
            source = error.message.orEmpty().take(100)
        } finally {
            loading = false
        }
    }

    if (url.isNullOrBlank() || dismissed) return

    if (showQualityPicker) {
        DownloadOptionsSheet(
            url = url,
            mediaTitle = title,
            thumbnailUrl = thumbnail,
            onDismiss = {
                showQualityPicker = false
                dismissPrompt()
            }
        )
    } else {
        ModalBottomSheet(
            onDismissRequest = { dismissPrompt() },
            shape = RoundedCornerShape(topStart = MobsterCorners.sheet, topEnd = MobsterCorners.sheet)
        ) {
            Column(
                Modifier.fillMaxWidth().padding(
                    start = MobsterSpacing.lg,
                    end = MobsterSpacing.lg,
                    bottom = MobsterSpacing.xxl
                ),
                verticalArrangement = Arrangement.spacedBy(MobsterSpacing.md)
            ) {
                Text(
                    "VIDEO LINK DETECTED",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MobsterSpacing.md),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        modifier = Modifier.size(width = 116.dp, height = 76.dp),
                        shape = RoundedCornerShape(MobsterCorners.control),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        if (thumbnail.isNotBlank()) {
                            AsyncImage(
                                model = thumbnail,
                                contentDescription = title,
                                modifier = Modifier.clip(RoundedCornerShape(MobsterCorners.control)),
                                contentScale = ContentScale.Crop
                            )
                        } else if (loading) {
                            Column(Modifier.padding(4.dp), verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                            }
                        }
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            source.ifBlank { Uri.parse(url).host.orEmpty() },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            if (loading) "Fetching title and thumbnail…" else if (canDownload)
                                "Ready · Choose your quality" else "This source may not expose downloadable formats",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Text(
                    Uri.parse(url).host.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MobsterSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = { dismissPrompt() },
                        modifier = Modifier.weight(1f).height(52.dp)
                    ) { Text("Not now") }
                    Button(
                        onClick = { showQualityPicker = true },
                        enabled = !loading && canDownload,
                        modifier = Modifier.weight(1f).height(52.dp)
                    ) {
                        androidx.compose.material3.Icon(
                            Icons.Outlined.Download,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.size(8.dp))
                        Text("Download")
                    }
                }
            }
        }
    }
}
