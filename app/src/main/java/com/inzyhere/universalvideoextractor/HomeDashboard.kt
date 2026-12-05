package com.inzyhere.universalvideoextractor

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize

@Composable
fun HomeDashboard(
    onSearch: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenSource: (String) -> Unit,
    onOpenHistory: () -> Unit = {},
    onOpenShorts: () -> Unit = {},
    onOpenNotifications: () -> Unit = {},
    onOpenCommunity: () -> Unit = {},
    homeReselectKey: Int = 0
) {
    VideoDiscoverySection(
        modifier = Modifier.fillMaxSize(),
        homeReselectKey = homeReselectKey,
        onSearch = onSearch,
        onOpenDownloads = onOpenDownloads,
        onOpenHistory = onOpenHistory,
        onOpenShorts = onOpenShorts,
        onOpenNotifications = onOpenNotifications,
        onOpenCommunity = onOpenCommunity
    )
}
