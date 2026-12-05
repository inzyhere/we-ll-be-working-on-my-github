package com.inzyhere.universalvideoextractor

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowForward
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SmartDisplay
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun HomeDashboard(
    darkMode: Boolean,
    onSearch: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenSettings: () -> Unit,
    onToggleTheme: () -> Unit,
    onOpenSource: (String) -> Unit
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val accent = MaterialTheme.colorScheme.primary
    val platforms = listOf(
        Triple("YouTube", "https://www.youtube.com", Icons.Outlined.SmartDisplay),
        Triple("Instagram", "https://www.instagram.com", Icons.Outlined.PhotoCamera),
        Triple("Facebook", "https://m.facebook.com", Icons.Outlined.Public),
        Triple("Vimeo", "https://vimeo.com", Icons.Outlined.VideoLibrary)
    )

    Column(
        modifier = Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(42.dp).clip(RoundedCornerShape(14.dp))
                    .background(Brush.linearGradient(listOf(Color(0xFFFF2D55), Color(0xFFDA173B)))),
                contentAlignment = Alignment.Center
            ) {
                Text("M", color = Color.White, fontWeight = FontWeight.Black,
                    style = MaterialTheme.typography.titleLarge)
            }
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text("Mobster", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("YOUR MEDIA, ONE PLACE", style = MaterialTheme.typography.labelSmall,
                    color = muted, letterSpacing = 1.1.sp)
            }
            IconButton(onClick = onToggleTheme) {
                Icon(if (darkMode) Icons.Outlined.LightMode else Icons.Outlined.DarkMode,
                    contentDescription = if (darkMode) "Switch to light mode" else "Switch to dark mode")
            }
            IconButton(onClick = onOpenSettings) {
                Icon(Icons.Outlined.Settings, contentDescription = "Settings")
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(11.dp)) {
            Text("Make it yours", style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.SemiBold)
            Text("Find a supported video, choose its quality, and keep the download in one queue.",
                style = MaterialTheme.typography.bodyMedium, color = muted)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(27.dp),
                color = Color.Transparent
            ) {
                Column(
                    Modifier.background(
                        Brush.linearGradient(
                            if (darkMode) listOf(Color(0xFF421A27), Color(0xFF241D27), Color(0xFF171A22))
                            else listOf(Color(0xFFFFE5EA), Color(0xFFFFF0F2), Color(0xFFF5EEF2))
                        )
                    ).padding(21.dp),
                    verticalArrangement = Arrangement.spacedBy(15.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(shape = CircleShape, color = Color(0xFFFF2D55).copy(alpha = 0.13f)) {
                            Text("MEDIA DOWNLOADER", Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (darkMode) Color(0xFFFF8FA4) else Color(0xFFB51D3D),
                                fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.weight(1f))
                        Icon(Icons.Outlined.PlayArrow, null, tint = Color(0xFFFF2D55),
                            modifier = Modifier.size(27.dp))
                    }
                    Text("Save what\nmatters.", style = MaterialTheme.typography.headlineLarge,
                        fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface,
                        lineHeight = MaterialTheme.typography.headlineLarge.lineHeight)
                    Text("Paste a link or share media to Mobster. Available formats depend on the source.",
                        style = MaterialTheme.typography.bodyMedium, color = muted)
                    Button(
                        onClick = onSearch,
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFFFA233B),
                            contentColor = Color.White
                        )
                    ) {
                        Icon(Icons.Outlined.Search, null, modifier = Modifier.size(19.dp))
                        Spacer(Modifier.width(9.dp))
                        Text("Analyze a link", fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.weight(1f))
                        Icon(Icons.Outlined.ArrowForward, null, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Browse sources", style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold)
                    Text("Open a site, then use a supported capture method",
                        style = MaterialTheme.typography.bodySmall, color = muted)
                }
            }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(11.dp)
            ) {
                platforms.forEach { platform ->
                    Card(
                        onClick = { onOpenSource(platform.second) },
                        modifier = Modifier.width(126.dp),
                        shape = RoundedCornerShape(19.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        ),
                        elevation = CardDefaults.cardElevation(defaultElevation = if (darkMode) 0.dp else 1.dp)
                    ) {
                        Column(
                            Modifier.padding(horizontal = 14.dp, vertical = 15.dp),
                            verticalArrangement = Arrangement.spacedBy(11.dp)
                        ) {
                            Box(
                                Modifier.size(39.dp).clip(RoundedCornerShape(13.dp))
                                    .background(Color(0xFFFF2D55).copy(alpha = 0.12f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(platform.third, null, tint = accent, modifier = Modifier.size(22.dp))
                            }
                            Text(platform.first, style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Open site", style = MaterialTheme.typography.labelSmall, color = accent)
                                Spacer(Modifier.width(4.dp))
                                Icon(Icons.Outlined.ArrowForward, null, tint = accent,
                                    modifier = Modifier.size(13.dp))
                            }
                        }
                    }
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(11.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Your library", style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold)
                    Text("Everything you download, together", style = MaterialTheme.typography.bodySmall,
                        color = muted)
                }
                Text("View all", style = MaterialTheme.typography.labelLarge, color = accent)
            }
            Surface(
                onClick = onOpenDownloads,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {
                Row(Modifier.padding(17.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(48.dp).clip(RoundedCornerShape(15.dp))
                            .background(Color(0xFFFF2D55).copy(alpha = 0.12f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Outlined.Download, null, tint = accent, modifier = Modifier.size(24.dp))
                    }
                    Spacer(Modifier.width(13.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("Downloads", style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold)
                        Text("Active transfers and saved files", style = MaterialTheme.typography.bodySmall,
                            color = muted)
                    }
                    Icon(Icons.Outlined.ArrowForward, null, tint = muted)
                }
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(17.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Row(Modifier.padding(vertical = 5.dp, horizontal = 2.dp),
                verticalAlignment = Alignment.Top) {
                Icon(Icons.Outlined.Info, null, tint = muted, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(9.dp))
                Text("Mobster only offers downloads when a source exposes a supported, accessible media stream. Protected streams may not be available.",
                    style = MaterialTheme.typography.bodySmall, color = muted)
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}
