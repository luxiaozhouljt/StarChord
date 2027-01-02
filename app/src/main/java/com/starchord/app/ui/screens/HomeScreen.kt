package com.starchord.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import com.starchord.app.data.firstArtworkModelUri
import com.starchord.app.ui.components.SecondaryText
import com.starchord.app.ui.components.SingleLineText
import com.starchord.app.ui.components.VinylIcon
import com.starchord.app.ui.components.CoverArtwork
import com.starchord.app.ui.components.HeadphoneStar
import com.starchord.app.ui.components.RoundIconButton
import com.starchord.app.ui.components.StarEmptyState
import com.starchord.app.ui.components.StarOrbit
import com.starchord.app.ui.components.TrackActions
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
    actions: TrackActions,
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
                TextButton(onClick = { closeSearch() }) {
                    Text("取消", color = VinylColors.SecondaryInk)
                }
            } else {
                RoundIconButton(
                    icon = Icons.Rounded.Search,
                    contentDescription = "搜索",
                    onClick = { searchActive = true }
                )
            }
        }
    ) {
        when {
            showingSearch -> SearchLibrary(uiState, onQueryChange, actions)
            uiState.isInitializing -> Box(Modifier.fillMaxSize())
            uiState.allTracks.isEmpty() -> EmptyLibrary(
                hasAudioAccess = uiState.hasLocalPermission,
                scanning = uiState.isScanningLocal,
                syncing = uiState.syncingServerIds.isNotEmpty(),
                hasConfiguredServer = uiState.remoteServers.isNotEmpty(),
                pausedHttpNotice = uiState.pausedHttpNotice(),
                onOpenCloudAuth = onOpenCloudAuth,
                onGoScanLocal = onGoScanLocal,
                onGoRemoteServers = onGoRemoteServers
            )
            else -> DiscoveryFeed(
                uiState = uiState,
                onOpenArtist = onOpenArtist,
                onOpenAllArtists = onOpenAllArtists,
                onRefreshDailyPicks = onRefreshDailyPicks,
                actions = actions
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
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            color = VinylColors.Ink,
            modifier = Modifier
                .weight(1f)
                .padding(start = 2.dp)
                .semantics { heading() }
        )
        action()
    }
}

@Composable
private fun SearchLibrary(
    uiState: MusicUiState,
    onQueryChange: (String) -> Unit,
    actions: TrackActions,
) {
    val requester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { requester.requestFocus() }

    OutlinedTextField(
        value = uiState.searchQuery,
        onValueChange = onQueryChange,
        singleLine = true,
        shape = RoundedCornerShape(999.dp),
        placeholder = {
            Text(
                "搜索歌曲、歌手、专辑或格式",
                color = VinylColors.DimText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        leadingIcon = {
            Icon(Icons.Rounded.Search, contentDescription = null, tint = VinylColors.SecondaryInk)
        },
        trailingIcon = {
            if (uiState.searchQuery.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(Icons.Rounded.Close, contentDescription = "清除搜索", tint = VinylColors.SecondaryInk)
                }
            }
        },
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = VinylColors.Panel,
            unfocusedContainerColor = VinylColors.Panel,
            focusedBorderColor = VinylColors.Accent,
            unfocusedBorderColor = VinylColors.HairlineBorder,
            focusedTextColor = VinylColors.Ink,
            unfocusedTextColor = VinylColors.Ink
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .focusRequester(requester)
    )
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(SearchQuickTags, key = { it }) { tag ->
            val selected = uiState.searchQuery.equals(tag, ignoreCase = true)
            FilterChip(
                selected = selected,
                onClick = { onQueryChange(if (selected) "" else tag) },
                shape = CircleShape,
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = VinylColors.Panel,
                    labelColor = VinylColors.SecondaryInk,
                    selectedContainerColor = VinylColors.AccentContainer,
                    selectedLabelColor = VinylColors.DeepAccent
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = selected,
                    borderColor = VinylColors.HairlineBorder,
                    selectedBorderColor = VinylColors.Accent.copy(alpha = 0.45f)
                ),
                label = { Text(tag, style = MaterialTheme.typography.labelMedium) }
            )
        }
    }
    val hasQuery = uiState.searchQuery.isNotBlank()
    if (!hasQuery) {
        StarEmptyState(
            icon = Icons.Rounded.Search,
            title = if (uiState.allTracks.isEmpty()) "曲库里还没有音乐" else "搜索曲库",
            subtitle = if (uiState.allTracks.isEmpty()) "请先连接远程曲库或扫描本机音乐"
            else "输入歌曲、歌手、专辑，或点击上方标签筛选"
        )
        return
    }
    val results = uiState.searchResults
    if (uiState.isSearching) {
        LinearProgressIndicator(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            color = VinylColors.Accent,
            trackColor = VinylColors.SurfaceHighlight
        )
    }
    if (results.isEmpty() && !uiState.isSearching) {
        StarEmptyState(
            icon = Icons.Rounded.SearchOff,
            title = "未找到匹配曲目",
            subtitle = "尝试更换关键词或清除筛选条件"
        )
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
                    actions.select(results, index, openPlayer = true)
                },
                actions = actions,
                showDivider = index < results.lastIndex
            )
        }
    }
}

@Composable
private fun EmptyLibrary(
    hasAudioAccess: Boolean,
    scanning: Boolean,
    syncing: Boolean,
    hasConfiguredServer: Boolean,
    pausedHttpNotice: String?,
    onOpenCloudAuth: () -> Unit,
    onGoScanLocal: () -> Unit,
    onGoRemoteServers: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        HeadphoneStar(Modifier.size(134.dp).rotate(-8f))
        Spacer(Modifier.height(16.dp))
        Text(
            text = when {
                scanning -> "正在扫描本机音乐"
                syncing -> "正在同步远程曲库"
                pausedHttpNotice != null -> PAUSED_HTTP_TITLE
                else -> "曲库里还没有音乐"
            },
            style = MaterialTheme.typography.titleLarge,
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
                text = if (hasAudioAccess) "把歌曲放到手机的 Music 文件夹后重新扫描，或到设置里调整扫描过滤。"
                    else "扫描手机里的歌曲即可播放，无需登录。",
                style = MaterialTheme.typography.bodyMedium,
                color = VinylColors.SecondaryInk,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(22.dp))
            Button(
                onClick = onGoScanLocal,
                colors = ButtonDefaults.buttonColors(
                    containerColor = VinylColors.Accent,
                    contentColor = VinylColors.OnAccent
                ),
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier.widthIn(min = 228.dp).heightIn(min = 48.dp)
            ) {
                Text("扫描本机", fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(12.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    onClick = onOpenCloudAuth,
                    border = BorderStroke(0.8.dp, VinylColors.HairlineBorder),
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Text("登录 / 注册云曲库", color = VinylColors.Ink)
                }
                OutlinedButton(
                    onClick = onGoRemoteServers,
                    border = BorderStroke(0.8.dp, VinylColors.HairlineBorder),
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Text("自定义服务器", color = VinylColors.Ink)
                }
            }
        } else {
            Spacer(Modifier.height(6.dp))
            Text(
                text = pausedHttpNotice ?: "可前往远程曲库同步，或扫描本机音乐",
                style = MaterialTheme.typography.bodyMedium,
                color = VinylColors.SecondaryInk,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(20.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Button(
                    onClick = onGoRemoteServers,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VinylColors.Accent,
                        contentColor = VinylColors.OnAccent
                    ),
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Text(if (pausedHttpNotice != null) REVIEW_LIBRARY_SETTINGS else "管理远程曲库",
                        fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = onGoScanLocal,
                    border = BorderStroke(0.8.dp, VinylColors.HairlineBorder),
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Text("扫描本机", color = VinylColors.Ink)
                }
            }
        }
    }
}

@Composable
private fun DiscoveryFeed(
    uiState: MusicUiState,
    onOpenArtist: (String) -> Unit,
    onOpenAllArtists: () -> Unit,
    onRefreshDailyPicks: () -> Unit,
    actions: TrackActions,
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

    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 18.dp, top = 2.dp, bottom = 6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = "$greeting，今天",
            style = MaterialTheme.typography.titleMedium,
            color = VinylColors.SecondaryInk,
            maxLines = 1
        )
        Text(
            text = "想听什么？",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = VinylColors.DeepAccent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .clip(RoundedCornerShape(9.dp))
                .background(VinylColors.AccentContainer)
                .padding(horizontal = 8.dp, vertical = 2.dp)
        )
    }

    // 先按实测高度给卡片和推荐排版，剩余空间用于间距。
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxWidth()
                // 即使滚动范围为零，也要识别拖动，避免松手时误触歌曲。
                .verticalScroll(rememberScrollState(), overscrollEffect = null)
                .heightIn(min = maxHeight)
                .padding(horizontal = 16.dp)
        ) {
            Spacer(Modifier.weight(1f, fill = false).height(8.dp))
            DiscoveryCards(albums, actions.openAlbum) {
                if (launchingMix) return@DiscoveryCards
                launchingMix = true
                scope.launch {
                    try {
                        val mix = withContext(Dispatchers.Default) {
                            TrackLibraryEngine.discoveryMix(library, recentKeys)
                        }
                        if (mix.isNotEmpty()) actions.select(mix, 0)
                    } finally {
                        launchingMix = false
                    }
                }
            }
            Spacer(Modifier.weight(1f, fill = false).height(14.dp))

            if (featuredArtists.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 36.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "常听歌手",
                        style = MaterialTheme.typography.titleLarge.copy(fontSize = 17.sp),
                        color = VinylColors.Ink
                    )
                    TextButton(
                        onClick = onOpenAllArtists,
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                    ) {
                        SecondaryText("全部")
                        VinylIcon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, VinylColors.DimText, 16.dp)
                    }
                }
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(vertical = 4.dp)
                ) {
                    itemsIndexed(featuredArtists, key = { _, artist -> "home_art_${artist.key}" }) { index, artist ->
                        FeaturedArtistBubble(artist, rose = index % 2 != 0, onClick = { onOpenArtist(artist.name) })
                    }
                }
                Spacer(Modifier.weight(1f, fill = false).height(12.dp))
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 36.dp)
                    .padding(bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "今日推荐",
                    style = MaterialTheme.typography.titleLarge.copy(fontSize = 17.sp),
                    color = VinylColors.Ink
                )
                if (library.size > 3) {
                    TextButton(
                        onClick = onRefreshDailyPicks,
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                    ) {
                        VinylIcon(Icons.Rounded.Refresh, null, VinylColors.Accent, 15.dp)
                        Spacer(Modifier.width(3.dp))
                        Text("换一批", style = MaterialTheme.typography.bodyMedium, color = VinylColors.Accent)
                    }
                }
            }

            dailyPicks.forEachIndexed { index, track ->
                key(track.stableKey) {
                    TrackRowItem(
                        track = track,
                        isCurrentTrack = track.stableKey == uiState.currentTrack?.stableKey,
                        isPlaying = uiState.isPlaying,
                        isFavorite = track.stableKey in uiState.favoriteKeys,
                        isCachedOffline = track.stableKey in uiState.cachedTrackKeys,
                        onClick = { actions.select(dailyPicks, index) },
                        actions = actions,
                        showDivider = index < dailyPicks.lastIndex,
                        titleWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
private fun FeaturedArtistBubble(
    artist: ArtistGroup,
    rose: Boolean,
    onClick: () -> Unit
) {
    val palette = VinylColors
    val container = if (rose) {
        if (palette.isDark) Color(0xFF2C2036) else Color(0xFFF9E3EF)
    } else {
        if (palette.isDark) Color(0xFF2B223F) else Color(0xFFEEE0FA)
    }
    val iconTint = when {
        rose && palette.isDark -> Color(0xFFECB0D0)
        rose -> palette.Favorite
        palette.isDark -> Color(0xFFC6A3F1)
        else -> palette.Accent
    }
    Column(
        modifier = Modifier
            .width(58.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(
            modifier = Modifier
                .size(50.dp)
                .clip(CircleShape)
                .background(container)
                .border(0.8.dp, palette.HairlineBorder, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            VinylIcon(Icons.Rounded.Person, null, iconTint, 22.dp)
            artist.tracks.firstArtworkModelUri()?.let { artwork ->
                AsyncImage(
                    model = artwork,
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
                MixCard(Modifier.fillMaxWidth().height(174.dp), onMix)
                if (albums.isNotEmpty()) {
                    AlbumPages(albums, Modifier.fillMaxWidth().height(190.dp * fontScale), onOpen)
                }
            }
        } else {
            Row(
                Modifier
                    .fillMaxWidth()
                    .height((maxWidth * 0.48f).coerceIn(160.dp, 176.dp) * fontScale.coerceAtLeast(1f)),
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
    val palette = VinylColors
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier
            .clip(shape)
            .background(Brush.linearGradient(listOf(palette.MixStart, palette.MixEnd)))
            .border(0.7.dp, Color(0x66F6E6FF), shape)
            .clickable(role = Role.Button, onClickLabel = "随机播放", onClick = onMix)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                "随心听",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Color(0xFF2D1946)
            )
            Text(
                "漫游",
                style = MaterialTheme.typography.labelSmall,
                color = if (palette.isDark) Color(0xFF2D1946) else Color(0xFF49366A)
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            StarOrbit(Modifier.size(128.dp, 84.dp), Color(0xFFFDF0FF))
            HeadphoneStar(Modifier.size(88.dp))
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally)
        ) {
            SoundBars()
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF332044)),
                contentAlignment = Alignment.Center
            ) {
                VinylIcon(Icons.Rounded.PlayArrow, null, Color(0xFFFFF0FF), 20.dp)
            }
            SoundBars()
        }
    }
}

@Composable
private fun SoundBars() {
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        for (h in listOf(4, 9, 14, 9, 4)) {
            Spacer(
                Modifier
                    .size(2.2.dp, h.dp)
                    .background(Color(0xFF62458E), CircleShape)
            )
        }
    }
}

@Composable
private fun AlbumPages(albums: List<AlbumGroup>, modifier: Modifier, onOpen: (AlbumGroup) -> Unit) {
    val pages = remember(albums) { albums.chunked(2) }
    val pager = rememberPagerState(pageCount = { pages.size })
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().padding(start = 2.dp, end = 2.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                "精选专辑",
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                color = VinylColors.SecondaryInk,
                maxLines = 1,
                modifier = Modifier.weight(1f)
            )
            if (pages.size > 1) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    repeat(pages.size) { i ->
                        val selected = i == pager.currentPage
                        Spacer(
                            Modifier
                                .size(if (selected) 11.dp else 4.dp, 3.5.dp)
                                .background(
                                    if (selected) VinylColors.Accent else VinylColors.SurfaceHighlight,
                                    CircleShape
                                )
                        )
                    }
                }
            }
        }
        HorizontalPager(
            state = pager,
            pageSpacing = 8.dp,
            key = { pages[it].first().key },
            modifier = Modifier.fillMaxWidth().weight(1f)
        ) { page ->
            val group = pages[page]
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                group.forEachIndexed { index, album ->
                    val single = group.size == 1
                    val palette = VinylColors
                    val rose = index != 0
                    val cardColor = if (rose) {
                        if (palette.isDark) Color(0xFFF2AECE) else Color(0xFFFAD4E5)
                    } else {
                        if (palette.isDark) Color(0xFFACCDF7) else Color(0xFFD4E5FF)
                    }
                    val titleColor = if (rose) Color(0xFF462043) else Color(0xFF1E2955)
                    val artistColor = if (rose) Color(0xFF6C3E62) else Color(0xFF3A4875)
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = cardColor,
                        contentColor = titleColor,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .clip(RoundedCornerShape(16.dp))
                            .clickable(role = Role.Button, onClickLabel = "查看专辑") { onOpen(album) }
                    ) {
                        if (single) {
                            Column(
                                modifier = Modifier.fillMaxSize().padding(12.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                CoverArtwork(
                                    artworkUri = album.tracks.firstArtworkModelUri(),
                                    contentDescription = null,
                                    size = 64.dp,
                                    cornerRadius = 12.dp,
                                    placeholderBackground = Color.White.copy(alpha = 0.22f),
                                    placeholderTint = titleColor
                                )
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    album.name,
                                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 13.5.sp),
                                    color = titleColor,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                SingleLineText(album.artist, MaterialTheme.typography.labelMedium, color = artistColor)
                            }
                        } else {
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        album.name,
                                        style = MaterialTheme.typography.titleMedium.copy(
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold
                                        ),
                                        color = titleColor,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    SingleLineText(album.artist, MaterialTheme.typography.labelMedium, color = artistColor)
                                }
                                CoverArtwork(
                                    artworkUri = album.tracks.firstArtworkModelUri(),
                                    contentDescription = null,
                                    size = 46.dp,
                                    cornerRadius = 10.dp,
                                    placeholderBackground = Color.White.copy(alpha = 0.22f),
                                    placeholderTint = titleColor
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
