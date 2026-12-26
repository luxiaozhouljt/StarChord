package com.starchord.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueuePlayNext
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.starchord.app.core.library.TrackLibraryEngine
import com.starchord.app.core.model.AlbumGroup
import com.starchord.app.core.model.ArtistGroup
import com.starchord.app.core.model.Track
import com.starchord.app.ui.components.CoverArtwork
import com.starchord.app.ui.components.HeadphoneStar
import com.starchord.app.ui.components.QualityBadgePill
import com.starchord.app.ui.components.TrackRowItem
import com.starchord.app.ui.theme.VinylColors
import com.starchord.app.viewmodel.MusicUiState
import java.time.LocalTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val SearchQuickTags = listOf("Hi-Res", "FLAC", "WAV", "320kbps", "MP3", "Navidrome", "WebDAV")

@Composable
fun HomeScreen(
    uiState: MusicUiState,
    allowSearchBackHandler: Boolean = true,
    onQueryChange: (String) -> Unit,
    onSelectTrack: (List<Track>, Int) -> Unit,
    onSelectSearchTrack: (List<Track>, Int) -> Unit = onSelectTrack,
    onEnqueueNext: (Track) -> Unit,
    onToggleFavorite: (Track) -> Unit,
    onAddToPlaylist: (Track) -> Unit,
    onCacheTracksOffline: (String, List<Track>) -> Unit,
    onOpenAlbum: (AlbumGroup) -> Unit,
    onOpenArtist: (String) -> Unit,
    onOpenAllArtists: () -> Unit,
    onRefreshDailyPicks: () -> Unit,
    onOpenCloudAuth: () -> Unit,
    onGoScanLocal: () -> Unit,
    onGoRemoteServers: () -> Unit
) {
    var searchActive by remember { mutableStateOf(false) }
    val showingSearch = searchActive || uiState.searchQuery.isNotBlank()
    val focusManager = LocalFocusManager.current

    fun closeSearch() {
        focusManager.clearFocus()
        searchActive = false
        onQueryChange("")
    }

    BackHandler(enabled = showingSearch && allowSearchBackHandler) { closeSearch() }
    MainTabPage(
        title = "发现",
        action = {
            if (showingSearch) {
                TextButton(onClick = { closeSearch() }) { Text("取消") }
            } else {
                IconButton(onClick = { searchActive = true }, modifier = Modifier.background(VinylColors.Panel, CircleShape)) {
                    Icon(Icons.Rounded.Search, contentDescription = "搜索", tint = VinylColors.Ink)
                }
            }
        }
    ) {
        when {
            showingSearch -> SearchLibrary(
                uiState, onQueryChange, onSelectSearchTrack, onEnqueueNext, onToggleFavorite,
                onAddToPlaylist, onCacheTracksOffline
            )
            uiState.isInitializing -> Box(Modifier.fillMaxSize())
            uiState.allTracks.isEmpty() -> EmptyLibrary(
                scanning = uiState.isScanningLocal,
                syncing = uiState.syncingServerIds.isNotEmpty(),
                hasConfiguredServer = uiState.remoteServers.isNotEmpty(),
                onOpenCloudAuth = onOpenCloudAuth,
                onGoScanLocal = onGoScanLocal,
                onGoRemoteServers = onGoRemoteServers
            )
            else -> DiscoveryFeed(
                uiState = uiState,
                onOpenAlbum = onOpenAlbum,
                onOpenArtist = onOpenArtist,
                onOpenAllArtists = onOpenAllArtists,
                onRefreshDailyPicks = onRefreshDailyPicks,
                onSelectTrack = onSelectTrack,
                onEnqueueNext = onEnqueueNext,
                onToggleFavorite = onToggleFavorite,
                onAddToPlaylist = onAddToPlaylist,
                onCacheTracksOffline = onCacheTracksOffline
            )
        }
    }
}

@Composable
internal fun MainTabPage(
    title: String,
    action: @Composable () -> Unit,
    content: @Composable () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(VinylColors.Background)
            .statusBarsPadding()
            .displayCutoutPadding()
            .wrapContentWidth(Alignment.CenterHorizontally)
            .widthIn(max = 640.dp)
            .fillMaxWidth()
    ) {
        MainTabHeader(title, action)
        content()
    }
}

@Composable
private fun MainTabHeader(title: String, action: @Composable () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            color = VinylColors.Ink,
            modifier = Modifier.weight(1f).padding(start = 4.dp).semantics { heading() }
        )
        action()
    }
}

@Composable
private fun SearchLibrary(
    uiState: MusicUiState,
    onQueryChange: (String) -> Unit,
    onSelectTrack: (List<Track>, Int) -> Unit,
    onEnqueueNext: (Track) -> Unit,
    onToggleFavorite: (Track) -> Unit,
    onAddToPlaylist: (Track) -> Unit,
    onCacheTracksOffline: (String, List<Track>) -> Unit
) {
    val requester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { requester.requestFocus() }

    OutlinedTextField(
        value = uiState.searchQuery,
        onValueChange = onQueryChange,
        singleLine = true,
        shape = RoundedCornerShape(22.dp),
        placeholder = {
            Text("搜索歌曲、歌手、专辑或格式", maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
        trailingIcon = {
            if (uiState.searchQuery.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(Icons.Rounded.Close, contentDescription = "清除搜索")
                }
            }
        },
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .focusRequester(requester)
    )
    LazyRow(
        contentPadding = PaddingValues(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(SearchQuickTags, key = { it }) { tag ->
            val selected = uiState.searchQuery.equals(tag, ignoreCase = true)
            FilterChip(
                selected = selected,
                onClick = { onQueryChange(if (selected) "" else tag) },
                shape = CircleShape,
                label = { Text(tag) }
            )
        }
    }
    val hasQuery = uiState.searchQuery.isNotBlank()
    if (!hasQuery) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 32.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = VinylColors.DimText.copy(alpha = 0.65f),
                    modifier = Modifier.size(34.dp)
                )
                Text(
                    text = if (uiState.allTracks.isEmpty()) "曲库里还没有音乐" else "输入歌曲、歌手、专辑，或点上方标签筛选",
                    style = MaterialTheme.typography.bodyMedium,
                    color = VinylColors.SecondaryInk,
                    textAlign = TextAlign.Center
                )
            }
        }
        return
    }
    val results = uiState.searchResults
    if (uiState.isSearching) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (results.isEmpty() && !uiState.isSearching) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = "未找到匹配曲目",
                color = VinylColors.SecondaryInk
            )
        }
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)
    ) {
        itemsIndexed(results, key = { index, track -> "search_${track.stableKey}_$index" }) { index, track ->
            TrackRowItem(
                track = track,
                isCurrentTrack = uiState.currentTrack?.stableKey == track.stableKey,
                isPlaying = uiState.isPlaying,
                isFavorite = track.stableKey in uiState.favoriteKeys,
                isCachedOffline = track.stableKey in uiState.cachedTrackKeys,
                onClick = {
                    focusManager.clearFocus()
                    keyboardController?.hide()
                    onSelectTrack(results, index)
                },
                onEnqueueNext = { onEnqueueNext(track) },
                onToggleFavorite = { onToggleFavorite(track) },
                onAddToPlaylist = { onAddToPlaylist(track) },
                onCacheOffline = { onCacheTracksOffline(track.title, listOf(track)) }
            )
        }
    }
}

@Composable
private fun EmptyLibrary(
    scanning: Boolean,
    syncing: Boolean,
    hasConfiguredServer: Boolean,
    onOpenCloudAuth: () -> Unit,
    onGoScanLocal: () -> Unit,
    onGoRemoteServers: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        HeadphoneStar(Modifier.size(124.dp).rotate(-9f))
        Spacer(Modifier.height(16.dp))
        Text(
            text = when {
                scanning -> "正在扫描本机音乐"
                syncing -> "正在同步远程曲库"
                else -> "曲库里还没有音乐"
            },
            style = MaterialTheme.typography.titleLarge,
            fontFamily = FontFamily.Serif,
            color = VinylColors.Ink
        )

        if (scanning || syncing) {
            Spacer(Modifier.height(16.dp))
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                strokeWidth = 2.dp,
                color = VinylColors.Accent
            )
        } else if (!hasConfiguredServer) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "登录内置云曲库，或导入本机音乐",
                style = MaterialTheme.typography.bodyMedium,
                color = VinylColors.SecondaryInk,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(22.dp))
            Button(
                onClick = onOpenCloudAuth,
                colors = ButtonDefaults.buttonColors(
                    containerColor = VinylColors.Accent,
                    contentColor = VinylColors.OnAccent
                ),
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier.widthIn(min = 228.dp).heightIn(min = 46.dp)
            ) {
                Text("登录 / 注册云曲库", fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = onGoScanLocal,
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Text("扫描本机")
                }
                OutlinedButton(
                    onClick = onGoRemoteServers,
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Text("自定义服务器")
                }
            }
        } else {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "可前往远程曲库同步，或扫描本机音乐",
                style = MaterialTheme.typography.bodyMedium,
                color = VinylColors.SecondaryInk,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = onGoRemoteServers,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VinylColors.Accent,
                        contentColor = VinylColors.OnAccent
                    ),
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Text("管理远程曲库", fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = onGoScanLocal,
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Text("扫描本机")
                }
            }
        }
    }
}

@Composable
private fun DiscoveryFeed(
    uiState: MusicUiState,
    onOpenAlbum: (AlbumGroup) -> Unit,
    onOpenArtist: (String) -> Unit,
    onOpenAllArtists: () -> Unit,
    onRefreshDailyPicks: () -> Unit,
    onSelectTrack: (List<Track>, Int) -> Unit,
    onEnqueueNext: (Track) -> Unit,
    onToggleFavorite: (Track) -> Unit,
    onAddToPlaylist: (Track) -> Unit,
    onCacheTracksOffline: (String, List<Track>) -> Unit
) {
    val library = uiState.allTracks
    val albums = remember(uiState.albums) { uiState.albums.take(12) }
    val featuredArtists = remember(uiState.artists) { uiState.artists.take(10) }
    val scope = rememberCoroutineScope()
    var launchingMix by remember { mutableStateOf(false) }
    val recentKeys = uiState.recentTrackKeys
    val dailyPicks = uiState.dailyPicks
    val greeting = remember {
        when (LocalTime.now().hour) {
            in 5..10 -> "早上好"
            in 11..13 -> "中午好"
            in 14..17 -> "下午好"
            else -> "晚上好"
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp)
    ) {
        item(key = "featured") {
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
            ) {
                Text(
                    "$greeting，今天",
                    style = MaterialTheme.typography.titleLarge.copy(fontSize = 17.sp),
                    maxLines = 1,
                    color = VinylColors.Ink
                )
                Text(
                    "想听什么？",
                    style = MaterialTheme.typography.titleLarge.copy(fontSize = 16.sp),
                    color = VinylColors.TileInk,
                    modifier = Modifier.rotate(-2.5f)
                        .background(Brush.horizontalGradient(listOf(Color(0xFFFFBD75), VinylColors.Rose)), RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
            DiscoveryCards(albums, onOpenAlbum) {
                if (launchingMix) return@DiscoveryCards
                launchingMix = true
                scope.launch {
                    try {
                        val mix = withContext(Dispatchers.Default) {
                            TrackLibraryEngine.discoveryMix(library, recentKeys)
                        }
                        if (mix.isNotEmpty()) onSelectTrack(mix, 0)
                    } finally {
                        launchingMix = false
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        if (featuredArtists.isNotEmpty()) {
            item(key = "artists_section") {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 34.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "常听歌手",
                        style = MaterialTheme.typography.titleLarge.copy(fontSize = 17.sp),
                        fontFamily = FontFamily.Serif,
                        color = VinylColors.Ink
                    )
                    TextButton(
                        onClick = onOpenAllArtists,
                        contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp)
                    ) {
                        Text("全部", style = MaterialTheme.typography.bodyMedium, color = VinylColors.SecondaryInk)
                        Icon(
                            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = VinylColors.SecondaryInk,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(vertical = 2.dp)
                ) {
                    items(featuredArtists, key = { "home_art_${it.key}" }) { artist ->
                        FeaturedArtistBubble(artist = artist, onClick = { onOpenArtist(artist.name) })
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }

        item(key = "daily_header") {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 34.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "今日推荐",
                    style = MaterialTheme.typography.titleLarge.copy(fontSize = 17.sp),
                    fontFamily = FontFamily.Serif,
                    color = VinylColors.Ink
                )
                if (library.size > 3) {
                    TextButton(
                        onClick = onRefreshDailyPicks,
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Refresh,
                            contentDescription = null,
                            tint = VinylColors.Accent,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(3.dp))
                        Text("换一批", style = MaterialTheme.typography.bodyMedium, color = VinylColors.Accent)
                    }
                }
            }
        }

        itemsIndexed(dailyPicks, key = { index, track -> "daily_${index}_${track.stableKey}" }) { index, track ->
            DailyPickTrack(
                track = track,
                isCurrent = track.stableKey == uiState.currentTrack?.stableKey,
                isFavorite = track.stableKey in uiState.favoriteKeys,
                isCachedOffline = track.stableKey in uiState.cachedTrackKeys,
                onPlay = { onSelectTrack(dailyPicks, index) },
                onEnqueueNext = { onEnqueueNext(track) },
                onToggleFavorite = { onToggleFavorite(track) },
                onAddToPlaylist = { onAddToPlaylist(track) },
                onCacheOffline = { onCacheTracksOffline(track.title, listOf(track)) }
            )
        }
    }
}

@Composable
private fun FeaturedArtistBubble(
    artist: ArtistGroup,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .width(56.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 1.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(VinylColors.ElevatedCard)
                .border(0.8.dp, VinylColors.HairlineBorder, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Person,
                contentDescription = null,
                tint = VinylColors.Accent.copy(alpha = 0.42f),
                modifier = Modifier.size(22.dp)
            )
            if (!artist.artworkUri.isNullOrBlank()) {
                AsyncImage(
                    model = artist.artworkUri,
                    contentDescription = artist.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        Text(
            text = artist.name,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, fontWeight = FontWeight.Medium),
            color = VinylColors.Ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun DiscoveryCards(albums: List<AlbumGroup>, onOpen: (AlbumGroup) -> Unit, onMix: () -> Unit) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < 280.dp || fontScale > 1.25f
        if (compact || albums.isEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                MixCard(Modifier.fillMaxWidth().height(166.dp), onMix)
                if (albums.isNotEmpty()) {
                    AlbumPages(albums, Modifier.fillMaxWidth().height(190.dp * fontScale), onOpen)
                }
            }
        } else {
            Row(
                Modifier.fillMaxWidth().height((maxWidth * 0.46f).coerceIn(154.dp, 168.dp) * fontScale.coerceAtLeast(1f)),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                MixCard(Modifier.weight(0.44f).fillMaxHeight(), onMix)
                AlbumPages(albums, Modifier.weight(0.56f).fillMaxHeight(), onOpen)
            }
        }
    }
}

@Composable
private fun MixCard(modifier: Modifier, onMix: () -> Unit) {
    Column(
        modifier.clip(RoundedCornerShape(22.dp))
            .background(Brush.verticalGradient(listOf(Color(0xFFE6CAFF), Color(0xFFC38FF0), VinylColors.Purple)))
            .clickable(role = Role.Button, onClickLabel = "随机播放", onClick = onMix)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            "随心听",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            fontFamily = FontFamily.Serif,
            color = VinylColors.TileInk
        )
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            HeadphoneStar(Modifier.size(72.dp).rotate(-10f))
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SoundBars()
            Box(Modifier.size(36.dp).background(VinylColors.Background, CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(22.dp), tint = Color.White)
            }
            SoundBars()
        }
    }
}

@Composable
private fun SoundBars() {
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        for (h in listOf(5, 10, 16, 9, 5)) {
            Spacer(Modifier.size(2.dp, h.dp).background(Color.White.copy(alpha = 0.78f), CircleShape))
        }
    }
}

@Composable
private fun AlbumPages(albums: List<AlbumGroup>, modifier: Modifier, onOpen: (AlbumGroup) -> Unit) {
    val pages = remember(albums) { albums.chunked(2) }
    val pager = rememberPagerState(pageCount = { pages.size })
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                "精选专辑",
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.5.sp, fontWeight = FontWeight.Medium),
                color = VinylColors.Ink,
                maxLines = 1,
                modifier = Modifier.weight(1f)
            )
            if (pages.size > 1) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    repeat(pages.size) { i ->
                        val selected = i == pager.currentPage
                        Spacer(Modifier.size(if (selected) 10.dp else 4.dp, 3.5.dp)
                            .background(if (selected) VinylColors.Accent else VinylColors.SurfaceHighlight, CircleShape))
                    }
                }
            }
        }
        HorizontalPager(
            state = pager, pageSpacing = 8.dp, key = { pages[it].first().key },
            modifier = Modifier.fillMaxWidth().weight(1f)
        ) { page ->
            val group = pages[page]
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                group.forEachIndexed { i, album ->
                    val colors = if (i == 0) listOf(Color(0xFFD1EAFF), Color(0xFF89BCFF))
                    else listOf(Color(0xFFFFD8E8), VinylColors.Rose)
                    BoxWithConstraints(
                        Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(18.dp))
                            .background(Brush.linearGradient(colors))
                            .clickable(role = Role.Button, onClickLabel = "查看专辑") { onOpen(album) }
                    ) {
                        val single = group.size == 1
                        val edge = if (single) minOf(maxWidth * 0.56f, maxHeight * 0.54f)
                        else minOf(maxWidth * 0.30f, maxHeight * 0.76f)
                        CoverArtwork(
                            album.artworkUri, null, edge, cornerRadius = 10.dp,
                            modifier = Modifier.align(if (single) Alignment.TopCenter else Alignment.CenterEnd)
                                .offset(x = if (single) 0.dp else 4.dp, y = if (single) 10.dp else 1.dp)
                                .rotate(if (i == 0) 7f else -7f)
                                .background(Color.White, RoundedCornerShape(12.dp)).padding(2.dp)
                        )
                        Column(
                            Modifier.align(if (single) Alignment.BottomCenter else Alignment.CenterStart)
                                .padding(start = 10.dp, end = if (single) 10.dp else edge + 8.dp, bottom = if (single) 10.dp else 0.dp),
                            horizontalAlignment = if (single) Alignment.CenterHorizontally else Alignment.Start
                        ) {
                            Text(
                                album.name,
                                style = MaterialTheme.typography.titleMedium.copy(fontSize = 13.sp),
                                color = VinylColors.TileInk,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                album.artist,
                                style = MaterialTheme.typography.labelMedium,
                                color = VinylColors.TileInk.copy(alpha = 0.85f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DailyPickTrack(
    track: Track,
    isCurrent: Boolean,
    isFavorite: Boolean,
    isCachedOffline: Boolean,
    onPlay: () -> Unit,
    onEnqueueNext: () -> Unit,
    onToggleFavorite: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onCacheOffline: () -> Unit
) {
    var menuExpanded by remember(track.stableKey) { mutableStateOf(false) }

    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(if (isCurrent) Color(0xFFF3E8FF) else VinylColors.Tile)
            .clickable(role = Role.Button, onClick = onPlay).heightIn(min = 56.dp)
            .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CoverArtwork(track.artworkUri, contentDescription = null, size = 40.dp, cornerRadius = 12.dp)
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            Text(
                text = track.title,
                color = if (isCurrent) VinylColors.TileAccent else VinylColors.TileInk,
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp),
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                QualityBadgePill(quality = track.qualityInfo, onLightSurface = true)
                Text(
                    text = "${track.artist} · ${track.album}",
                    style = MaterialTheme.typography.labelMedium,
                    color = VinylColors.TileSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
            }
        }
        if (isCurrent) {
            Text(
                "当前歌曲",
                style = MaterialTheme.typography.labelMedium,
                color = VinylColors.TileAccent,
                modifier = Modifier
                    .background(Color(0xFFE7D1FF), CircleShape)
                    .padding(horizontal = 9.dp, vertical = 4.dp)
            )
        }
        Box {
            IconButton(
                onClick = { menuExpanded = true },
                modifier = Modifier.size(36.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = "更多操作",
                    tint = VinylColors.TileSecondary,
                    modifier = Modifier.size(19.dp)
                )
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                containerColor = VinylColors.ElevatedCard
            ) {
                DropdownMenuItem(
                    text = { Text("下一首播放", color = VinylColors.Ink) },
                    leadingIcon = { Icon(Icons.Rounded.QueuePlayNext, contentDescription = null, tint = VinylColors.Accent) },
                    onClick = {
                        menuExpanded = false
                        onEnqueueNext()
                    }
                )
                DropdownMenuItem(
                    text = { Text(if (isFavorite) "取消喜欢" else "我喜欢", color = VinylColors.Ink) },
                    leadingIcon = {
                        Icon(
                            if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            contentDescription = null,
                            tint = if (isFavorite) VinylColors.Rose else VinylColors.SecondaryInk
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onToggleFavorite()
                    }
                )
                DropdownMenuItem(
                    text = { Text("加入歌单", color = VinylColors.Ink) },
                    leadingIcon = { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = null, tint = VinylColors.SecondaryInk) },
                    onClick = {
                        menuExpanded = false
                        onAddToPlaylist()
                    }
                )
                if (track.isRemoteStream) {
                    DropdownMenuItem(
                        text = { Text(if (isCachedOffline) "重新离线缓存" else "离线缓存", color = VinylColors.Ink) },
                        leadingIcon = { Icon(Icons.Rounded.CloudDownload, contentDescription = null, tint = VinylColors.LosslessEmerald) },
                        onClick = {
                            menuExpanded = false
                            onCacheOffline()
                        }
                    )
                }
            }
        }
    }
}
