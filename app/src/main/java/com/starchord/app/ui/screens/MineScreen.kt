package com.starchord.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.UserPlaylist
import com.starchord.app.data.firstArtworkModelUri
import com.starchord.app.ui.components.SecondaryText
import com.starchord.app.ui.components.SingleLineText
import com.starchord.app.ui.components.VinylIcon
import com.starchord.app.ui.components.VinylTitle
import com.starchord.app.ui.components.CoverArtwork
import com.starchord.app.ui.components.HeadphoneStar
import com.starchord.app.ui.components.RoundIconButton
import com.starchord.app.ui.components.VinylDialog
import com.starchord.app.ui.theme.VinylColors
import com.starchord.app.viewmodel.MusicUiState

@Composable
fun MineScreen(
    uiState: MusicUiState,
    resolvePlaylistTracks: (UserPlaylist) -> List<Track>,
    onOpenLibraryTab: (LibraryViewTab) -> Unit,
    onOpenFavorites: () -> Unit,
    onOpenOfflineCached: () -> Unit,
    onOpenRecents: () -> Unit,
    onOpenRanking: () -> Unit,
    onOpenPlaylist: (UserPlaylist) -> Unit,
    onCreatePlaylist: (String) -> Unit,
    onRenamePlaylist: (String, String) -> Unit,
    onDeletePlaylist: (String) -> Unit,
    onOpenImportDialog: () -> Unit,
    onOpenRemoteServers: () -> Unit,
    onOpenSettings: () -> Unit
) {
    var showCreateDialog by rememberSaveable { mutableStateOf(false) }
    var renameId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
    val library = uiState.allTracks
    val pausedHttpNotice = uiState.pausedHttpNotice()
    val favoriteCount = uiState.favoriteTracks.size
    val recentCount = uiState.recentTracks.size
    val downloadStatus = if (uiState.preCacheProgress.active) {
        "${uiState.preCacheProgress.overallPercent}%"
    } else {
        "${uiState.cachedTrackKeys.size} 首"
    }

    MainTabPage(
        title = "我的",
        action = {
            RoundIconButton(
                icon = Icons.Outlined.Settings,
                contentDescription = "设置",
                onClick = onOpenSettings
            )
        }
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
        ) {
            if (pausedHttpNotice != null) {
                item(key = "paused_http") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(VinylColors.AccentContainer)
                            .clickable(role = Role.Button, onClick = onOpenRemoteServers)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(PAUSED_HTTP_TITLE, style = MaterialTheme.typography.titleSmall, color = VinylColors.Ink)
                        SecondaryText(pausedHttpNotice)
                        Text(REVIEW_LIBRARY_SETTINGS, style = MaterialTheme.typography.labelLarge, color = VinylColors.Accent)
                    }
                    Spacer(Modifier.height(10.dp))
                }
            }
            item(key = "library") {
                val heroShape = RoundedCornerShape(22.dp)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(heroShape)
                        .background(Brush.linearGradient(listOf(VinylColors.HeroStart, VinylColors.HeroEnd)))
                        .border(0.7.dp, VinylColors.HairlineBorder, heroShape)
                        .clickable(role = Role.Button, onClick = { onOpenLibraryTab(LibraryViewTab.SONGS) })
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            SecondaryText("全部曲库", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "${library.size} 首",
                                style = MaterialTheme.typography.headlineMedium,
                                color = VinylColors.Ink
                            )
                        }
                        HeadphoneStar(Modifier.size(96.dp))
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        LibraryQuickPill("歌曲", Modifier.weight(1f)) { onOpenLibraryTab(LibraryViewTab.SONGS) }
                        LibraryQuickPill("专辑 ${uiState.albums.size}", Modifier.weight(1.15f)) { onOpenLibraryTab(LibraryViewTab.ALBUMS) }
                        LibraryQuickPill("歌手 ${uiState.artists.size}", Modifier.weight(1.15f)) { onOpenLibraryTab(LibraryViewTab.ARTISTS) }
                        LibraryQuickPill("目录", Modifier.weight(0.9f)) { onOpenLibraryTab(LibraryViewTab.FOLDERS) }
                    }
                }

                Spacer(Modifier.height(10.dp))

                // 3-Column Personal Asset Row: Favorites · Downloads · Recents
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CollectionCard(
                        modifier = Modifier.weight(1f),
                        icon = Icons.Rounded.Favorite,
                        iconBg = VinylColors.FavoriteContainer,
                        iconTint = VinylColors.Favorite,
                        title = "我喜欢",
                        value = "$favoriteCount 首",
                        onClick = onOpenFavorites
                    )
                    CollectionCard(
                        modifier = Modifier.weight(1f),
                        icon = Icons.Rounded.FileDownload,
                        iconBg = VinylColors.LosslessContainer,
                        iconTint = VinylColors.LosslessEmerald,
                        title = "下载",
                        value = downloadStatus,
                        onClick = onOpenOfflineCached
                    )
                    CollectionCard(
                        modifier = Modifier.weight(1f),
                        icon = Icons.Outlined.History,
                        iconBg = VinylColors.AccentContainer,
                        iconTint = VinylColors.Accent,
                        title = "最近播放",
                        value = "$recentCount 首",
                        onClick = onOpenRecents
                    )
                }
            }

            item(key = "music_header") {
                Column(Modifier.padding(top = 20.dp, bottom = 6.dp)) {
                    VinylTitle("音乐", modifier = Modifier.semantics { heading() })
                    Spacer(Modifier.height(5.dp))
                    Spacer(Modifier.size(34.dp, 3.dp).background(VinylColors.Accent, CircleShape))
                }
            }
            item(key = "listening_ranking") {
                val count = remember(uiState.listenCounts, uiState.catalog) {
                    uiState.listenCounts.keys.count { it in uiState.catalog }
                }
                MusicEntry(
                    icon = Icons.Rounded.Equalizer,
                    title = "听歌排行",
                    subtitle = "累计听歌 $count 首",
                    pinned = true,
                    onClick = onOpenRanking
                )
            }
            items(uiState.playlists, key = { "playlist_${it.id}" }) { playlist ->
                val tracks = remember(playlist, uiState.catalog) { resolvePlaylistTracks(playlist) }
                PlaylistRow(
                    playlist = playlist,
                    tracks = tracks,
                    onOpen = { onOpenPlaylist(playlist) },
                    onRename = { renameId = playlist.id },
                    onDelete = { deleteId = playlist.id }
                )
            }
            item(key = "create_playlist") {
                MusicEntry(Icons.Rounded.Add, "新建歌单", onClick = { showCreateDialog = true })
            }
            item(key = "import_playlist") {
                MusicEntry(
                    Icons.Rounded.FileOpen,
                    "导入外部歌单",
                    subtitle = "支持 M3U、M3U8 和 JSON 格式",
                    onClick = onOpenImportDialog
                )
            }
        }
    }

    if (showCreateDialog) {
        PlaylistNameDialog(
            title = "新建歌单",
            initialName = "",
            confirmLabel = "创建",
            onDismiss = { showCreateDialog = false },
            onConfirm = {
                onCreatePlaylist(it)
                showCreateDialog = false
            }
        )
    }
    uiState.playlists.firstOrNull { it.id == renameId }?.let { target ->
        PlaylistNameDialog(
            title = "重命名歌单",
            initialName = target.name,
            confirmLabel = "保存",
            onDismiss = { renameId = null },
            onConfirm = {
                onRenamePlaylist(target.id, it)
                renameId = null
            }
        )
    }
    uiState.playlists.firstOrNull { it.id == deleteId }?.let { target ->
        VinylDialog(
            title = "删除歌单？", onDismissRequest = { deleteId = null },
            text = { Text("将删除「${target.name}」，原始音乐文件会保留。", color = VinylColors.SecondaryInk) },
            confirmButton = {
                TextButton(onClick = {
                    onDeletePlaylist(target.id)
                    deleteId = null
                }) {
                    Text("删除", color = VinylColors.ErrorCrimson, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteId = null }) {
                    Text("取消", color = VinylColors.SecondaryInk)
                }
            }
        )
    }
}

@Composable
private fun LibraryQuickPill(
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(VinylColors.PillSurface)
            .border(0.5.dp, VinylColors.SubtleDivider, CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = VinylColors.Ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun CollectionCard(
    modifier: Modifier,
    icon: ImageVector,
    iconBg: Color,
    iconTint: Color,
    title: String,
    value: String,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier
            .clip(shape)
            .background(VinylColors.Panel)
            .border(0.7.dp, VinylColors.HairlineBorder, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(iconBg),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(24.dp))
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            SingleLineText(title, MaterialTheme.typography.labelMedium, color = VinylColors.SecondaryInk)
            Text(
                value,
                color = VinylColors.Ink,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun MusicEntry(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    pinned: Boolean = false,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 64.dp).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier.size(44.dp).background(
                if (pinned) VinylColors.AccentContainer else VinylColors.SurfaceHighlight,
                RoundedCornerShape(11.dp)
            ),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp),
                tint = if (pinned) VinylColors.Accent else VinylColors.SecondaryInk)
        }
        Column(
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = VinylColors.Ink)
            if (subtitle != null) SecondaryText(subtitle)
        }
        if (pinned) {
            Icon(Icons.Rounded.PushPin, contentDescription = "已置顶", tint = VinylColors.DimText,
                modifier = Modifier.padding(horizontal = 15.dp).size(18.dp))
        }
    }
}

@Composable
private fun PlaylistRow(
    playlist: UserPlaylist,
    tracks: List<Track>,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    var menuOpen by remember(playlist.id) { mutableStateOf(false) }
    val artwork = tracks.firstArtworkModelUri()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onOpen)
            .heightIn(min = 64.dp)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CoverArtwork(artwork, contentDescription = null, size = 44.dp, cornerRadius = 11.dp)
        Column(
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            SingleLineText(playlist.name, MaterialTheme.typography.titleMedium)
            Text(
                text = if (playlist.unavailableTitles.isEmpty()) "${tracks.size} 首"
                else "${playlist.trackKeys.size} 首 · 含不可用曲目",
                style = MaterialTheme.typography.bodyMedium,
                color = VinylColors.SecondaryInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Box {
            IconButton(onClick = { menuOpen = true }) {
                VinylIcon(Icons.Rounded.MoreVert, "管理歌单「${playlist.name}」", VinylColors.DimText, 19.dp)
            }
            DropdownMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
                containerColor = VinylColors.ElevatedCard,
                shape = RoundedCornerShape(14.dp)
            ) {
                DropdownMenuItem(
                    text = { Text("重命名", color = VinylColors.Ink) },
                    leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null, tint = VinylColors.SecondaryInk) },
                    onClick = {
                        menuOpen = false
                        onRename()
                    }
                )
                DropdownMenuItem(
                    text = { Text("删除", color = VinylColors.ErrorCrimson) },
                    leadingIcon = {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = VinylColors.ErrorCrimson)
                    },
                    onClick = {
                        menuOpen = false
                        onDelete()
                    }
                )
            }
        }
    }
}

@Composable
private fun PlaylistNameDialog(
    title: String,
    initialName: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var text by rememberSaveable(initialName) { mutableStateOf(initialName) }
    VinylDialog(
        title = title, onDismissRequest = onDismiss,
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                placeholder = { Text("输入歌单名称", color = VinylColors.DimText) },
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(text.trim()) },
                enabled = text.isNotBlank(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = VinylColors.Accent,
                    contentColor = VinylColors.OnAccent
                ),
                shape = RoundedCornerShape(999.dp)
            ) {
                Text(confirmLabel, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = VinylColors.SecondaryInk)
            }
        }
    )
}
