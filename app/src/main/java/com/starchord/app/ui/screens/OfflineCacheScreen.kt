package com.starchord.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.starchord.app.core.model.CellularBitratePolicy
import com.starchord.app.core.model.OfflineCacheLimitPolicy
import com.starchord.app.player.OfflineDownloadProgress
import com.starchord.app.ui.components.SecondaryText
import com.starchord.app.ui.components.SingleLineText
import com.starchord.app.ui.components.VinylIcon
import com.starchord.app.ui.components.VinylDialog
import com.starchord.app.ui.theme.VinylColors
import com.starchord.app.viewmodel.MusicUiState
import java.util.Locale

private enum class QualityTarget(val title: String) {
    MOBILE("移动网络播放"), WIFI("Wi-Fi 播放"), OFFLINE("下载")
}

@Composable
internal fun QualitySettingsScreen(
    uiState: MusicUiState,
    onBack: () -> Unit,
    onNetworkQuality: (Boolean, CellularBitratePolicy) -> Unit,
    onOfflineQuality: (CellularBitratePolicy) -> Unit
) {
    var target by rememberSaveable { mutableStateOf<QualityTarget?>(null) }
    fun selected(option: QualityTarget) = when (option) {
        QualityTarget.MOBILE -> uiState.mobileQuality
        QualityTarget.WIFI -> uiState.wifiQuality
        QualityTarget.OFFLINE -> uiState.offlineCacheQuality
    }
    SettingsPage("音质设置", onBack) {
        item {
            SettingsSection("播放与下载") {
                QualityTarget.entries.forEachIndexed { index, option ->
                    if (index > 0) SettingsDivider()
                    SettingsMenuRow(
                        icon = when (option) {
                            QualityTarget.MOBILE -> Icons.Rounded.SignalCellularAlt
                            QualityTarget.WIFI -> Icons.Rounded.Wifi
                            QualityTarget.OFFLINE -> Icons.Outlined.SaveAlt
                        },
                        title = option.title,
                        value = qualityName(selected(option)),
                        onClick = { target = option }
                    )
                }
            }
        }
        item {
            val message = if (uiState.fixedQuality != null) {
                "当前固定为${qualityName(uiState.fixedQuality)}。选择任一网络音质后，播放将恢复自动模式。"
            } else "自动模式会根据当前网络选择音质。"
            SecondaryText("$message 设置适用于支持转码的远程曲库。下载音质仅影响新下载的歌曲。", modifier = Modifier.padding(horizontal = 4.dp))
        }
    }
    target?.let { option ->
        VinylDialog(
            title = option.title, onDismissRequest = { target = null },
            text = {
                Column(Modifier.selectableGroup().verticalScroll(rememberScrollState())) {
                    CellularBitratePolicy.entries.forEach { policy ->
                        RadioOption(qualityName(policy), selected(option) == policy) {
                            target = null
                            if (option == QualityTarget.OFFLINE) onOfflineQuality(policy)
                            else onNetworkQuality(option == QualityTarget.WIFI, policy)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { target = null }) { Text("取消") } }
        )
    }
}

@Composable
internal fun CacheManagementScreen(
    uiState: MusicUiState,
    onBack: () -> Unit,
    onSelectOfflineLimit: (OfflineCacheLimitPolicy) -> Unit,
    onClearCovers: () -> Unit,
    onClearAllCaches: () -> Unit
) {
    var showLimits by rememberSaveable { mutableStateOf(false) }
    val progress = uiState.preCacheProgress
    val stats = uiState.cacheStats
    var confirmClearAll by remember { mutableStateOf(false) }
    var confirmCovers by remember { mutableStateOf(false) }
    if (confirmClearAll || confirmCovers) {
        fun dismiss() { confirmClearAll = false; confirmCovers = false }
        VinylDialog(
            title = if (confirmClearAll) "清空全部缓存？" else "清理封面缓存？", onDismissRequest = ::dismiss,
            text = {
                Text(
                    if (confirmClearAll) "将移除 ${uiState.cachedTrackKeys.size} 首已下载歌曲和封面图片。服务器和本机的原文件会保留。"
                    else "只清理封面图片，保留所有已下载歌曲。",
                    color = VinylColors.SecondaryInk
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !uiState.isClearingCache && (!confirmClearAll || !progress.active),
                    onClick = {
                        if (confirmClearAll) onClearAllCaches() else onClearCovers()
                        dismiss()
                    }
                ) { Text("清理", color = VinylColors.ErrorCrimson) }
            },
            dismissButton = { TextButton(onClick = ::dismiss) { Text("取消") } }
        )
    }

    SettingsPage("缓存管理", onBack) {
        item {
            SettingsSection("音频与下载缓存") {
                SettingsMenuRow(
                    icon = Icons.Outlined.Storage,
                    title = "缓存容量上限",
                    value = uiState.offlineCacheLimit.label,
                    onClick = { showLimits = true }
                )
                SettingsDivider()
                SecondaryText(
                    "已下载 ${uiState.cachedTrackKeys.size} 首 · ${formatBytesMb(stats.audioCacheBytes)}",
                    modifier = Modifier.padding(16.dp)
                )
            }
        }
        item {
            SettingsSection("清理缓存") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("封面缓存", Modifier.weight(1f), color = VinylColors.Ink)
                    Text(formatBytesMb(stats.imageCacheBytes), color = VinylColors.SecondaryInk,
                        style = MaterialTheme.typography.bodyMedium)
                    TextButton(
                        enabled = !uiState.isClearingCache && stats.imageCacheBytes > 0,
                        onClick = { confirmCovers = true }
                    ) { Text("清理") }
                }
                SettingsDivider()
                TextButton(
                    onClick = { confirmClearAll = true },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !uiState.isClearingCache && !progress.active &&
                        (uiState.cachedTrackKeys.isNotEmpty() || stats.audioCacheBytes > 0 || stats.imageCacheBytes > 0)
                ) { Text("清空全部缓存", color = VinylColors.ErrorCrimson) }
            }
        }
    }
    if (showLimits) {
        VinylDialog(
            title = "缓存容量上限", onDismissRequest = { showLimits = false },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                    SecondaryText("设置上限后，新下载的歌曲超出容量时会自动释放较早的缓存文件。选择不限可关闭此项清理。")
                    OfflineCacheLimitPolicy.entries.forEach { limit ->
                        RadioOption(limit.label, uiState.offlineCacheLimit == limit) {
                            showLimits = false
                            onSelectOfflineLimit(limit)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showLimits = false }) { Text("取消") } }
        )
    }
}

@Composable
internal fun OfflineDownloadCard(
    progress: OfflineDownloadProgress,
    onCancelPreCache: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = VinylColors.Panel,
        border = BorderStroke(0.8.dp, VinylColors.Accent.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val determinate = progress.totalBytes > 0L || progress.total > 1
                Text(
                    text = if (determinate) "正在下载 · ${progress.overallPercent}%" else "正在下载",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = VinylColors.Accent
                )
                TextButton(
                    onClick = onCancelPreCache,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                ) {
                    VinylIcon(Icons.Rounded.Close, null, VinylColors.SecondaryInk, 16.dp)
                    Spacer(modifier = Modifier.width(2.dp))
                    Text("取消任务", style = MaterialTheme.typography.labelMedium, color = VinylColors.SecondaryInk)
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SingleLineText(
                    progress.currentTrackTitle.ifBlank { progress.label },
                    MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                )
                if (progress.currentTrackArtist.isNotBlank()) {
                    SingleLineText(
                        progress.currentTrackArtist,
                        MaterialTheme.typography.labelMedium,
                        color = VinylColors.SecondaryInk
                    )
                }
            }

            if (progress.totalBytes > 0L || progress.total > 1) {
                LinearProgressIndicator(
                    progress = { (progress.overallPercent / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(999.dp)),
                    color = VinylColors.Accent,
                    trackColor = VinylColors.SurfaceHighlight
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(999.dp)),
                    color = VinylColors.Accent,
                    trackColor = VinylColors.SurfaceHighlight
                )
            }

            val details = buildList {
                if (progress.total > 1) {
                    add("第 ${(progress.completed + 1).coerceAtMost(progress.total)} / ${progress.total} 首")
                    if (progress.totalBytes > 0L) add("本首 ${progress.currentTrackPercent}%")
                }
                if (progress.totalBytes > 0L) {
                    add("${formatBytesMb(progress.bytesCached)} / ${formatBytesMb(progress.totalBytes)}")
                } else if (progress.bytesCached > 0L) {
                    add("已下载 ${formatBytesMb(progress.bytesCached)}")
                }
            }
            if (details.isNotEmpty()) {
                SecondaryText(details.joinToString(" · "), style = MaterialTheme.typography.labelMedium)
            }

            // Show remaining queued items when batch caching an album/playlist
            if (progress.pendingTracks.size > 1) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(VinylColors.ElevatedCard)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "等待下载 (${progress.pendingTracks.size - 1} 首)",
                        style = MaterialTheme.typography.labelSmall,
                        color = VinylColors.DimText
                    )
                    progress.pendingTracks.asSequence().drop(1).take(4).forEach { queued ->
                        SingleLineText(
                            "· ${queued.title} - ${queued.artist}",
                            MaterialTheme.typography.labelMedium,
                            color = VinylColors.SecondaryInk
                        )
                    }
                    if (progress.pendingTracks.size > 5) {
                        Text(
                            text = "还有 ${progress.pendingTracks.size - 5} 首…",
                            style = MaterialTheme.typography.labelSmall,
                            color = VinylColors.DimText
                        )
                    }
                }
            }
        }
    }
}

private fun formatBytesMb(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return String.format(Locale.US, "%.1f MB", mb)
}
