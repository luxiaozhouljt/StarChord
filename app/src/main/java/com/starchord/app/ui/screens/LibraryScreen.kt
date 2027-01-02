package com.starchord.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.starchord.app.data.AccountIsolation
import com.starchord.app.core.library.TrackLibraryEngine
import com.starchord.app.core.model.Track
import com.starchord.app.ui.components.SecondaryText
import com.starchord.app.ui.components.SingleLineText
import com.starchord.app.ui.components.VinylIcon
import com.starchord.app.ui.components.ArtistCircleCard
import com.starchord.app.ui.components.RoundIconButton
import com.starchord.app.ui.components.StarEmptyState
import com.starchord.app.ui.components.TrackActions
import com.starchord.app.ui.components.TrackRowItem
import com.starchord.app.ui.components.VinylAlbumSleeveCard
import com.starchord.app.ui.theme.VinylColors
import com.starchord.app.viewmodel.MusicUiState

private enum class SourceFilter(val label: String) {
    ALL("全部"),
    LOCAL("本地"),
    REMOTE("远程")
}

enum class LibraryViewTab(val label: String, val headline: String) {
    SONGS("歌曲", "探索歌曲"),
    ALBUMS("专辑", "探索专辑"),
    ARTISTS("歌手", "探索歌手"),
    FOLDERS("目录", "目录浏览")
}

@Composable
fun LibraryScreen(
    uiState: MusicUiState,
    initialTab: LibraryViewTab = LibraryViewTab.SONGS,
    initialArtistDrill: String? = null,
    onBack: () -> Unit,
    actions: TrackActions,
    onScanLocal: () -> Unit,
    onSyncRemote: () -> Unit,
    onGoRemoteServers: () -> Unit
) {
    var sourceFilter by rememberSaveable { mutableStateOf(SourceFilter.ALL) }
    var viewTab by rememberSaveable(initialTab) { mutableStateOf(initialTab) }
    var drillTitle by rememberSaveable(initialArtistDrill) { mutableStateOf(initialArtistDrill) }
    var drillKind by rememberSaveable(initialArtistDrill) { mutableStateOf(if (initialArtistDrill != null) "ARTIST" else null) }
    val isSyncing = uiState.isScanningLocal || uiState.syncingServerIds.isNotEmpty()

    val scopedTracks = remember(uiState.allTracks, uiState.localTracks, uiState.remoteTracks, uiState.remoteServers, sourceFilter) {
        when (sourceFilter) {
            SourceFilter.ALL -> uiState.allTracks
            SourceFilter.LOCAL -> uiState.localTracks
            SourceFilter.REMOTE -> uiState.remoteTracks.filter {
                AccountIsolation.isAvailable(it, uiState.remoteServers)
            }
        }
    }

    val scopedAlbums = if (sourceFilter == SourceFilter.ALL) uiState.albums
        else remember(scopedTracks) { TrackLibraryEngine.groupAlbums(scopedTracks) }
    val scopedArtists = if (sourceFilter == SourceFilter.ALL) uiState.artists
        else remember(scopedTracks) { TrackLibraryEngine.groupArtists(scopedTracks) }
    val scopedFolders = remember(scopedTracks) { TrackLibraryEngine.groupFolders(scopedTracks) }
    val selectedFolder = remember(scopedFolders, drillKind, drillTitle) {
        if (drillKind == "FOLDER") drillTitle?.let { TrackLibraryEngine.findFolder(scopedFolders, it) } else null
    }

    val displayedTracks = remember(scopedTracks, drillKind, drillTitle, selectedFolder) {
        when {
            drillTitle == null -> scopedTracks
            drillKind == "ARTIST" -> TrackLibraryEngine.filterByArtist(scopedTracks, drillTitle!!)
            drillKind == "FOLDER" -> selectedFolder?.tracks.orEmpty()
            else -> scopedTracks
        }
    }

    BackHandler(enabled = drillTitle != null && initialArtistDrill == null) {
        drillTitle = null
        drillKind = null
    }

    fun triggerRefresh() {
        val hasRemote = uiState.remoteServers.any { it.enabled }
        if (sourceFilter != SourceFilter.LOCAL && hasRemote) onSyncRemote()
        when (sourceFilter) {
            SourceFilter.LOCAL -> onScanLocal()
            SourceFilter.REMOTE -> if (!hasRemote) onGoRemoteServers()
            SourceFilter.ALL -> if (uiState.hasLocalPermission || !hasRemote) onScanLocal()
        }
    }

    Surface(Modifier.fillMaxSize(), color = VinylColors.Background) {
        Column(Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                RoundIconButton(
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回",
                    onClick = {
                        if (drillTitle != null && initialArtistDrill == null) {
                            drillTitle = null
                            drillKind = null
                        } else onBack()
                    }
                )
                Column(modifier = Modifier.weight(1f)) {
                    SingleLineText(selectedFolder?.name ?: drillTitle ?: "全部曲库", MaterialTheme.typography.titleLarge)
                    Text(
                        text = if (drillTitle != null) "${displayedTracks.size} 首曲目"
                            else "${scopedTracks.size} 首歌曲 · ${scopedAlbums.size} 张专辑 · ${scopedArtists.size} 位歌手",
                        style = MaterialTheme.typography.labelMedium,
                        color = VinylColors.SecondaryInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (isSyncing) VinylColors.AccentContainer else VinylColors.Accent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(enabled = !isSyncing, onClick = ::triggerRefresh)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        if (isSyncing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = VinylColors.Accent
                            )
                        } else {
                            VinylIcon(Icons.Rounded.Sync, null, VinylColors.OnAccent, 16.dp)
                        }
                        Text(
                            text = if (isSyncing) "同步中" else "同步",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = if (isSyncing) VinylColors.Accent else VinylColors.OnAccent
                        )
                    }
                }
            }

            if (isSyncing) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                    color = VinylColors.Accent,
                    trackColor = Color.Transparent
                )
            }

            if (drillTitle == null) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(LibraryViewTab.entries, key = { "vt_${it.name}" }) { vt ->
                        val active = vt == viewTab
                        val count = when (vt) {
                            LibraryViewTab.SONGS -> scopedTracks.size
                            LibraryViewTab.ALBUMS -> scopedAlbums.size
                            LibraryViewTab.ARTISTS -> scopedArtists.size
                            LibraryViewTab.FOLDERS -> scopedFolders.size
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (active) VinylColors.Accent else VinylColors.Panel,
                            border = if (active) null else BorderStroke(0.8.dp, VinylColors.HairlineBorder),
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .clickable { viewTab = vt }
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 14.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = vt.label,
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontSize = 12.5.sp,
                                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                                    ),
                                    color = if (active) VinylColors.OnAccent else VinylColors.Ink
                                )
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(if (active) VinylColors.OnAccent else VinylColors.ElevatedCard)
                                        .padding(horizontal = 7.dp, vertical = 2.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "$count",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (active) VinylColors.Accent else VinylColors.SecondaryInk
                                    )
                                }
                            }
                        }
                    }
                }

                // Compact Source Scope Toggle (全部 / 本地 / 远程)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp)
                        .padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SourceFilter.entries.forEach { sf ->
                        val active = sf == sourceFilter
                        Text(
                            text = sf.label,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontSize = 12.5.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal
                            ),
                            color = if (active) VinylColors.Accent else VinylColors.DimText,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { sourceFilter = sf }
                                .padding(vertical = 2.dp, horizontal = 2.dp)
                        )
                    }
                }
            } else {
                Spacer(modifier = Modifier.height(10.dp))
            }

            val pausedHttpNotice = if (scopedTracks.isEmpty() && sourceFilter != SourceFilter.LOCAL) {
                uiState.pausedHttpNotice()
            } else null
            when {
                drillTitle != null -> LibraryTrackList(displayedTracks, "drill_${drillKind}_$drillTitle", uiState, actions)

                sourceFilter == SourceFilter.LOCAL && !uiState.hasLocalPermission -> {
                    SimpleEmptyAction(
                        message = "需要访问本机音频权限",
                        actionLabel = "授权并扫描",
                        onAction = onScanLocal
                    )
                }

                pausedHttpNotice != null -> {
                    StarEmptyState(
                        icon = Icons.Rounded.LibraryMusic,
                        title = PAUSED_HTTP_TITLE,
                        subtitle = pausedHttpNotice,
                        actionLabel = REVIEW_LIBRARY_SETTINGS,
                        onAction = onGoRemoteServers
                    )
                }

                sourceFilter == SourceFilter.REMOTE && scopedTracks.isEmpty() -> {
                    SimpleEmptyAction(
                        message = "暂无远程曲目",
                        actionLabel = "配置远程曲库",
                        onAction = onGoRemoteServers
                    )
                }

                scopedTracks.isEmpty() -> {
                    SimpleEmptyAction(
                        message = "暂无曲目",
                        actionLabel = if (uiState.hasLocalPermission) "扫描本地" else "授权扫描",
                        onAction = onScanLocal
                    )
                }

                viewTab == LibraryViewTab.SONGS -> LibraryTrackList(
                    scopedTracks, "lib_songs_${sourceFilter.name}", uiState, actions
                )

                viewTab == LibraryViewTab.ALBUMS -> LibraryGrid(scopedAlbums, { "lib_alb_${it.key}" }) { album, modifier ->
                    VinylAlbumSleeveCard(album, { actions.openAlbum(album) }, modifier) { actions.playAll(album.tracks) }
                }

                viewTab == LibraryViewTab.ARTISTS -> LibraryGrid(scopedArtists, { "lib_art_${it.key}" }) { artist, modifier ->
                    ArtistCircleCard(artist, onClick = {
                        drillKind = "ARTIST"
                        drillTitle = artist.name
                    }, modifier = modifier)
                }

                viewTab == LibraryViewTab.FOLDERS -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(items = scopedFolders, key = { "fld_${it.key}" }) { folder ->
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = VinylColors.Panel,
                                border = BorderStroke(0.7.dp, VinylColors.HairlineBorder),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .clickable {
                                        drillKind = "FOLDER"
                                        drillTitle = folder.name
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(38.dp)
                                            .clip(RoundedCornerShape(11.dp))
                                            .background(VinylColors.AccentContainer),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        VinylIcon(Icons.Rounded.Folder, null, VinylColors.Accent, 20.dp)
                                    }
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            folder.name,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Medium,
                                            color = VinylColors.Ink,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        SecondaryText("${folder.tracks.size} 首")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun <T> LibraryGrid(
    entries: List<T>, key: (T) -> String, card: @Composable (T, Modifier) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items((entries.size + 1) / 2, key = { key(entries[it * 2]) }) { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val first = row * 2
                card(entries[first], Modifier.weight(1f))
                if (first + 1 < entries.size) card(entries[first + 1], Modifier.weight(1f))
                else Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun LibraryTrackList(
    tracks: List<Track>,
    keyPrefix: String,
    uiState: MusicUiState,
    actions: TrackActions,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp)
    ) {
        if (tracks.isNotEmpty()) {
            item(key = "${keyPrefix}_play") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = VinylColors.Accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable { actions.playAll(tracks) }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = VinylColors.OnAccent, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("播放全部", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), color = VinylColors.OnAccent)
                        }
                    }
                }
            }
        }
        itemsIndexed(
            items = tracks,
            key = { index, track -> "${keyPrefix}_${track.stableKey}_$index" }
        ) { index, track ->
            TrackRowItem(
                track = track,
                isCurrentTrack = uiState.currentTrack?.stableKey == track.stableKey,
                isPlaying = uiState.isPlaying,
                isFavorite = track.stableKey in uiState.favoriteKeys,
                isCachedOffline = track.stableKey in uiState.cachedTrackKeys,
                onClick = { actions.select(tracks, index) },
                actions = actions,
                showDivider = index < tracks.lastIndex
            )
        }
    }
}

@Composable
private fun SimpleEmptyAction(
    message: String,
    actionLabel: String,
    onAction: () -> Unit
) {
    StarEmptyState(
        icon = Icons.Rounded.LibraryMusic,
        title = message,
        actionLabel = actionLabel,
        onAction = onAction
    )
}
