package com.starchord.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.UserPlaylist
import com.starchord.app.ui.components.SecondaryText
import com.starchord.app.ui.components.SingleLineText
import com.starchord.app.ui.components.VinylIcon
import com.starchord.app.ui.components.RoundIconButton
import com.starchord.app.ui.components.StarEmptyState
import com.starchord.app.ui.components.TrackActions
import com.starchord.app.ui.components.TrackRowItem
import com.starchord.app.ui.components.VinylDialog
import com.starchord.app.ui.theme.VinylColors
import com.starchord.app.viewmodel.MusicUiState

@Composable
fun TrackCollectionScreen(
    title: String,
    tracks: List<Track>,
    uiState: MusicUiState,
    onBack: () -> Unit,
    actions: TrackActions,
    onRemoveCachedTrack: ((Track) -> Unit)? = null,
    onCancelPreCache: (() -> Unit)? = null,
    playlist: UserPlaylist? = null,
    onRemoveFromPlaylist: ((String) -> Unit)? = null,
    onRemoveSelectedTracks: ((Set<String>) -> Unit)? = null,
    ranking: Boolean = false
) {
    val enableMultiSelectDelete = onRemoveSelectedTracks != null
    val haptic = LocalHapticFeedback.current
    val playlistRows = remember(playlist, tracks) {
        playlist?.takeIf { it.unavailableTitles.isNotEmpty() }?.let { PlaylistRows(it, tracks) }
    }
    val playable = playlistRows?.tracks ?: tracks
    val rowCount = playlistRows?.entries?.size ?: tracks.size
    val unavailableCount = rowCount - playable.size

    val selectableKeys = remember(playable, enableMultiSelectDelete) {
        if (enableMultiSelectDelete) playable.mapTo(LinkedHashSet()) { it.stableKey } else emptySet()
    }
    var selectionMode by remember { mutableStateOf(false) }
    var selectedKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showConfirmBatchDelete by remember { mutableStateOf(false) }

    // Reconcile selection against dynamic list changes (downloads completing/removed or list emptying)
    LaunchedEffect(selectableKeys) {
        if (selectionMode) {
            if (selectableKeys.isEmpty()) {
                selectionMode = false
                selectedKeys = emptySet()
                showConfirmBatchDelete = false
            } else {
                val pruned = selectedKeys.intersect(selectableKeys)
                if (pruned.size != selectedKeys.size) {
                    selectedKeys = pruned
                    showConfirmBatchDelete = false
                }
            }
        }
    }

    fun exitSelectionMode() {
        selectionMode = false
        selectedKeys = emptySet()
        showConfirmBatchDelete = false
    }

    fun toggleSelection(stableKey: String) {
        selectedKeys = if (stableKey in selectedKeys) selectedKeys - stableKey else selectedKeys + stableKey
    }

    val allSelected = selectableKeys.isNotEmpty() && selectedKeys.size == selectableKeys.size

    // Back key exits multi-select mode before navigating away from the page
    BackHandler(enabled = selectionMode) { exitSelectionMode() }

    Surface(Modifier.fillMaxSize(), color = VinylColors.Background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
        ) {
            if (selectionMode) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RoundIconButton(
                        icon = Icons.Rounded.Close,
                        contentDescription = "退出多选",
                        onClick = ::exitSelectionMode,
                        size = 40.dp
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    SingleLineText(
                        "已选择 ${selectedKeys.size} 首",
                        MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                        modifier = Modifier.weight(1f)
                    )
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = VinylColors.AccentContainer,
                        border = BorderStroke(0.6.dp, VinylColors.HairlineBorder),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable {
                                selectedKeys = if (allSelected) emptySet() else selectableKeys.toSet()
                            }
                    ) {
                        Text(
                            text = if (allSelected) "取消全选" else "全选",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = VinylColors.DeepAccent,
                            modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp)
                        )
                    }
                }
                HorizontalDivider(thickness = 0.5.dp, color = VinylColors.SubtleDivider)
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RoundIconButton(
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "返回",
                        onClick = onBack,
                        size = 40.dp
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        SingleLineText(
                            title,
                            MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold)
                        )
                        Text(
                            text = when {
                                unavailableCount > 0 -> "$rowCount 首 · $unavailableCount 首不可用"
                                ranking -> "本机累计听歌 $rowCount 首 · 播放满 5 秒计一次"
                                enableMultiSelectDelete -> "$rowCount 首已下载"
                                else -> "$rowCount 首"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = VinylColors.SecondaryInk
                        )
                    }
                    if (enableMultiSelectDelete && playable.isNotEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = VinylColors.Panel,
                            border = BorderStroke(0.7.dp, VinylColors.HairlineBorder),
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .clickable {
                                    selectionMode = true
                                    selectedKeys = emptySet()
                                }
                        ) {
                            Text(
                                text = "管理",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                                color = VinylColors.Ink,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                            )
                        }
                    }
                }
            }

            val progress = uiState.preCacheProgress
            val showDownload = onCancelPreCache != null && progress.active
            if (rowCount == 0 && !showDownload) {
                StarEmptyState(
                    icon = if (enableMultiSelectDelete) Icons.Rounded.FileDownload else Icons.Rounded.MusicNote,
                    title = when {
                        ranking -> "还没有听歌记录"
                        enableMultiSelectDelete -> "暂无已下载歌曲"
                        else -> "暂无曲目"
                    },
                    subtitle = when {
                        ranking -> "在本机播放歌曲满 5 秒，就会出现在这里"
                        enableMultiSelectDelete -> "在歌曲菜单或播放页点击「下载」，即可离线收听"
                        playlist != null -> "在歌曲菜单中选择「加入歌单」，添加喜欢的歌曲"
                        else -> null
                    }
                )
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    if (onCancelPreCache != null && progress.active) {
                        item(key = "offline_active_task") {
                            OfflineDownloadCard(progress, onCancelPreCache)
                        }
                    }
                    if (playable.isNotEmpty() && !selectionMode) item(key = "col_${title}_play_all") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = VinylColors.Accent,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable { actions.playAll(playable) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    VinylIcon(Icons.Rounded.PlayArrow, null, VinylColors.OnAccent, 16.dp)
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        if (unavailableCount == 0) "播放全部" else "播放可用曲目",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = VinylColors.OnAccent
                                    )
                                }
                            }
                            if (enableMultiSelectDelete) {
                                Text(
                                    text = "长按歌曲可多选",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = VinylColors.DimText
                                )
                            }
                        }
                    }

                    items(
                        count = rowCount,
                        key = { row ->
                            val key = playlistRows?.entries?.get(row)?.key ?: tracks[row].stableKey
                            "col_${title}_${key}_$row"
                        }
                    ) { row ->
                        val entry = playlistRows?.entries?.get(row)
                        if (entry?.unavailableTitle != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    SingleLineText(
                                        entry.unavailableTitle,
                                        MaterialTheme.typography.bodyLarge,
                                        color = VinylColors.SecondaryInk
                                    )
                                    Text(
                                        "暂不可用 · 等待原账号同步",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = VinylColors.DimText
                                    )
                                }
                                if (onRemoveFromPlaylist != null) {
                                    TextButton(onClick = { onRemoveFromPlaylist(entry.key) }) { Text("移除") }
                                }
                            }
                            return@items
                        }
                        val idx = entry?.playIndex ?: row
                        val track = playable[idx]
                        val isSelected = track.stableKey in selectedKeys
                        TrackRowItem(
                            track = track,
                            isCurrentTrack = uiState.currentTrack?.stableKey == track.stableKey,
                            isPlaying = uiState.isPlaying,
                            isFavorite = track.stableKey in uiState.favoriteKeys,
                            isCachedOffline = track.stableKey in uiState.cachedTrackKeys,
                            onClick = {
                                if (selectionMode) {
                                    toggleSelection(track.stableKey)
                                } else {
                                    actions.select(playable, idx)
                                }
                            },
                            onLongClick = if (enableMultiSelectDelete) {
                                {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    if (!selectionMode) {
                                        selectionMode = true
                                        selectedKeys = setOf(track.stableKey)
                                    } else {
                                        toggleSelection(track.stableKey)
                                    }
                                }
                            } else null,
                            actions = actions,
                            allowDownload = onRemoveCachedTrack == null,
                            extraMenuActionLabel = when {
                                onRemoveFromPlaylist != null -> "从歌单移除"
                                onRemoveCachedTrack != null -> "删除下载"
                                else -> null
                            },
                            onExtraMenuAction = onRemoveFromPlaylist?.let { cb -> { cb(track.stableKey) } }
                                ?: onRemoveCachedTrack?.let { cb -> { cb(track) } },
                            selectionMode = selectionMode,
                            isSelected = isSelected,
                            rank = if (ranking) row + 1 else null,
                            listenCount = if (ranking) uiState.listenCounts[track.stableKey] else null,
                            showDivider = row < rowCount - 1
                        )
                    }
                }
            }

            AnimatedVisibility(
                visible = selectionMode,
                enter = fadeIn() + slideInVertically(initialOffsetY = { it / 2 }),
                exit = fadeOut() + slideOutVertically(targetOffsetY = { it / 2 })
            ) {
                Surface(
                    color = VinylColors.Panel,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        HorizontalDivider(thickness = 0.6.dp, color = VinylColors.SubtleDivider)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = if (selectedKeys.isEmpty()) "请选择要删除的歌曲" else "已选 ${selectedKeys.size} 首",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = VinylColors.Ink
                                )
                                SecondaryText("仅移除本机下载文件", style = MaterialTheme.typography.labelSmall)
                            }

                            val hasSelection = selectedKeys.isNotEmpty()
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = if (hasSelection) VinylColors.ErrorContainer else VinylColors.ElevatedCard,
                                border = BorderStroke(
                                    0.8.dp,
                                    if (hasSelection) VinylColors.ErrorCrimson.copy(alpha = 0.7f) else VinylColors.HairlineBorder
                                ),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable(enabled = hasSelection) { showConfirmBatchDelete = true }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    VinylIcon(
                                        Icons.Rounded.DeleteOutline,
                                        null,
                                        if (hasSelection) VinylColors.ErrorCrimson else VinylColors.DimText,
                                        17.dp
                                    )
                                    Text(
                                        text = if (hasSelection) "删除所选 (${selectedKeys.size})" else "删除",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = if (hasSelection) VinylColors.ErrorCrimson else VinylColors.DimText
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showConfirmBatchDelete && selectedKeys.isNotEmpty() && onRemoveSelectedTracks != null) {
        val count = selectedKeys.size
        VinylDialog(
            title = "删除 $count 首已下载歌曲？", onDismissRequest = { showConfirmBatchDelete = false },
            text = {
                SecondaryText("将从本机移除所选 $count 首歌曲的下载文件。曲库原曲和远程服务器文件会保留。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val snapshot = selectedKeys.toSet()
                        exitSelectionMode()
                        onRemoveSelectedTracks(snapshot)
                    }
                ) {
                    Text("确认删除", color = VinylColors.ErrorCrimson, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmBatchDelete = false }) {
                    Text("取消", color = VinylColors.SecondaryInk)
                }
            }
        )
    }
}
