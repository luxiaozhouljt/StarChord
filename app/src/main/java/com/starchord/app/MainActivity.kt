package com.starchord.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.animation.ValueAnimator
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.ViewModelProvider
import com.starchord.app.core.model.CellularBitratePolicy
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.data.LocalMusicScanner
import com.starchord.app.data.StorageStatus
import com.starchord.app.player.PlaybackServiceBridge
import com.starchord.app.ui.components.VinylIcon
import com.starchord.app.ui.components.LaunchSplashOverlay
import com.starchord.app.ui.components.MiniPlayerBar
import com.starchord.app.ui.components.TrackActions
import com.starchord.app.ui.components.VinylDialog
import com.starchord.app.ui.screens.AboutScreen
import com.starchord.app.ui.screens.AlbumDetailScreen
import com.starchord.app.ui.screens.CacheManagementScreen
import com.starchord.app.ui.screens.CloudAccountSheet
import com.starchord.app.ui.screens.CloudAuthTab
import com.starchord.app.ui.screens.HomeScreen
import com.starchord.app.ui.screens.LibraryScreen
import com.starchord.app.ui.screens.LibraryViewTab
import com.starchord.app.ui.screens.MineScreen
import com.starchord.app.ui.screens.NowPlayingScreen
import com.starchord.app.ui.screens.OriginalQualityDialog
import com.starchord.app.ui.screens.PlaybackNetworkPrompt
import com.starchord.app.ui.screens.PrivacyScreen
import com.starchord.app.ui.screens.QualitySettingsScreen
import com.starchord.app.ui.screens.RemoteServersScreen
import com.starchord.app.ui.screens.SettingsScreen
import com.starchord.app.ui.screens.TrackCollectionScreen
import com.starchord.app.ui.sheets.AddToPlaylistSheet
import com.starchord.app.ui.sheets.AppUpdateDialog
import com.starchord.app.ui.sheets.EqualizerBottomSheet
import com.starchord.app.ui.sheets.ImportPlaylistDialog
import com.starchord.app.ui.sheets.LocalScanFilterDialog
import com.starchord.app.ui.sheets.PlaybackSpeedBottomSheet
import com.starchord.app.ui.sheets.QueueBottomSheet
import com.starchord.app.ui.sheets.SleepTimerBottomSheet
import com.starchord.app.ui.theme.StarChordTheme
import com.starchord.app.ui.theme.ThemeMode
import com.starchord.app.ui.theme.VinylColors
import com.starchord.app.viewmodel.MusicUiState
import com.starchord.app.viewmodel.MusicViewModel
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)

        // Load the verified snapshot while Compose prepares its first frame.
        val musicViewModel = ViewModelProvider(this)[MusicViewModel::class.java]
        if (!ValueAnimator.areAnimatorsEnabled() && musicViewModel.uiState.value.showLaunchSplash) {
            musicViewModel.dismissLaunchSplash()
        }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )

        setContent {
            val prefs = remember { getSharedPreferences("appearance", MODE_PRIVATE) }
            var mode by remember { mutableStateOf(ThemeMode.restore(prefs.getString("theme", null))) }
            val dark = mode.isDark(isSystemInDarkTheme())
            LaunchedEffect(dark) {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            StarChordTheme(dark) {
                StarChordApp(
                    viewModel = musicViewModel,
                    themeMode = mode,
                    onThemeChange = { selected ->
                        prefs.edit { putString("theme", selected.name) }
                        mode = selected
                    },
                    onExit = ::finish
                )
            }
        }
    }
}

private enum class RootTab(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    DISCOVER("发现", Icons.Rounded.Album, Icons.Outlined.Album),
    MINE("我的", Icons.Rounded.Person, Icons.Outlined.PersonOutline)
}

private enum class SettingsDetail { QUALITY, CACHE, PRIVACY }

private enum class SubPage {
    NONE,
    LIBRARY,
    FAVORITES,
    RECENTS,
    LISTENING_RANKING,
    OFFLINE_CACHED,
    PLAYLIST_DETAIL,
    SETTINGS,
    REMOTE_SERVERS,
    ABOUT
}

@Composable
private fun StarChordApp(
    themeMode: ThemeMode,
    onThemeChange: (ThemeMode) -> Unit,
    viewModel: MusicViewModel,
    onExit: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    uiState.storageFailure?.let { failure ->
        StorageRecoveryScreen(uiState, failure, onRetry = viewModel::retryStorage, onExit = onExit)
        return
    }
    Box(Modifier.fillMaxSize().background(VinylColors.Background)) {
        // A timeout or tap can dismiss the splash while storage is still being verified.
        if (!uiState.isInitializing) {
            StarChordContent(viewModel, uiState, themeMode, onThemeChange, onExit)
        } else if (!uiState.showLaunchSplash) {
            CircularProgressIndicator(Modifier.align(Alignment.Center))
        }
        AnimatedVisibility(
            visible = uiState.showLaunchSplash,
            enter = fadeIn(tween(0)),
            exit = fadeOut(tween(340)) + scaleOut(targetScale = 1.03f, animationSpec = tween(340))
        ) {
            LaunchSplashOverlay(
                isInitializing = uiState.isInitializing,
                onFinished = viewModel::dismissLaunchSplash
            )
        }
    }
}

@Composable
private fun StorageRecoveryScreen(
    state: MusicUiState,
    failure: StorageStatus,
    onRetry: () -> Unit,
    onExit: () -> Unit
) {
    val guidance = when (failure) {
        StorageStatus.CREDENTIALS_LOCKED ->
            "无法解锁本机保存的登录信息。请先解锁设备再重试。若密钥已失效，请保留本机数据，在可正常登录的设备上重新登录。"
        StorageStatus.CORRUPT ->
            "本机数据不完整或版本不兼容。请确认应用版本后重试。如仍无法读取，请保留原文件并联系支持。"
        else -> "暂时无法读写本机数据。请确认设备已解锁且存储空间充足，然后重新读取。"
    }
    Box(Modifier.fillMaxSize().background(VinylColors.Background), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier.statusBarsPadding().navigationBarsPadding().widthIn(max = 600.dp)
                .fillMaxWidth().padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Text(
                    "数据保护模式",
                    modifier = Modifier.padding(top = 32.dp),
                    style = MaterialTheme.typography.headlineMedium,
                    color = VinylColors.Ink
                )
            }
            item { Text(guidance, color = VinylColors.Ink) }
            item {
                Text(
                    "已暂停保存、同步和自动清理。请勿卸载应用或清除应用数据。",
                    color = VinylColors.Accent
                )
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = onRetry, enabled = !state.isInitializing) {
                        Text(if (state.isInitializing) "正在读取…" else "重新读取")
                    }
                    TextButton(onClick = onExit) { Text("退出") }
                }
            }
            if (state.playlists.isNotEmpty()) {
                item { Text("可读取的歌单 · 只读", color = VinylColors.SecondaryInk) }
                items(state.playlists) { playlist ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(playlist.name, modifier = Modifier.weight(1f), color = VinylColors.Ink)
                        val count = playlist.trackKeys.size.takeIf { it > 0 } ?: playlist.importedTracks.size
                        Text("$count 首", color = VinylColors.SecondaryInk)
                    }
                }
            }
        }
    }
}

@Composable
private fun StarChordContent(
    viewModel: MusicViewModel,
    uiState: MusicUiState,
    themeMode: ThemeMode,
    onThemeChange: (ThemeMode) -> Unit,
    onExit: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    // An ID change detaches the old account. A verified move can retain its ID at a different URL.
    val libraries = remember(uiState.remoteServers) {
        uiState.remoteServers.map { Triple(it.id, it.baseUrl, it.enabled) }
    }
    var activeToastText by remember(libraries) { mutableStateOf<String?>(null) }
    var toastSeq by remember { mutableIntStateOf(0) }

    val access by viewModel.playbackNetwork.access.collectAsStateWithLifecycle()
    var notificationsEnabled by remember { mutableStateOf(hasNotificationPermission(context)) }
    val permissionRequests = remember(context) {
        context.getSharedPreferences("permission_requests", Context.MODE_PRIVATE)
    }
    var showAudioHelp by rememberSaveable { mutableStateOf(false) }

    var activeTab by rememberSaveable { mutableStateOf(RootTab.DISCOVER) }
    var subPage by rememberSaveable { mutableStateOf(SubPage.NONE) }
    var parentSubPage by rememberSaveable { mutableStateOf(SubPage.NONE) }
    var libraryInitialTab by rememberSaveable { mutableStateOf(LibraryViewTab.SONGS) }
    var libraryInitialArtist by rememberSaveable(libraries) { mutableStateOf<String?>(null) }

    var activePlaylistId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedAlbumKey by rememberSaveable(libraries) { mutableStateOf<String?>(null) }

    fun openSubPage(target: SubPage, returnTo: SubPage = SubPage.NONE) {
        parentSubPage = returnTo
        subPage = target
    }

    fun navigateBackSubPage() {
        if (subPage == SubPage.LIBRARY) {
            libraryInitialArtist = null
        }
        subPage = parentSubPage
        parentSubPage = SubPage.NONE
    }

    var settingsDetail by rememberSaveable { mutableStateOf<SettingsDetail?>(null) }
    var showNowPlaying by rememberSaveable(libraries) { mutableStateOf(false) }
    var showQueueSheet by remember(libraries) { mutableStateOf(false) }
    var showEqualizerSheet by remember { mutableStateOf(false) }
    var showSleepTimerSheet by remember { mutableStateOf(false) }
    var cloudAuthTab by remember(libraries) { mutableStateOf<CloudAuthTab?>(null) }
    var showPlaybackSpeedSheet by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var showScanFilterDialog by remember { mutableStateOf(false) }
    var trackToAddToPlaylist by remember(libraries) { mutableStateOf<Track?>(null) }

    fun selectTrack(tracks: List<Track>, index: Int, openPlayer: Boolean = false) {
        val target = tracks.getOrNull(index) ?: return
        if (viewModel.resumeIfCurrent(target)) {
            showNowPlaying = true
        } else {
            viewModel.playTracks(tracks, index)
            if (openPlayer) {
                showNowPlaying = true
            }
        }
    }

    val selectedAlbum = remember(uiState.albums, selectedAlbumKey) {
        uiState.albums.firstOrNull { it.key == selectedAlbumKey }
    }
    val activePlaylist = remember(uiState.playlists, activePlaylistId) {
        uiState.playlists.firstOrNull { it.id == activePlaylistId }
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshAudioPermission()
        showAudioHelp = !granted
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        notificationsEnabled = hasNotificationPermission(context)
        if (notificationsEnabled) {
            PlaybackServiceBridge.requestNotificationRefresh()
        } else if (!granted) {
            Toast.makeText(context, "未开启通知，再次点「通知管理」可前往系统设置", Toast.LENGTH_SHORT).show()
        }
    }

    fun scanOrRequestAccess() {
        if (LocalMusicScanner.hasAudioPermission(context)) {
            viewModel.scanLocalLibrary()
        } else {
            audioPermissionLauncher.launch(LocalMusicScanner.requiredAudioPermission())
        }
    }

    fun openAppSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
        runCatching { context.startActivity(intent) }.onFailure {
            Toast.makeText(context, "请在系统设置中打开星弦的应用权限", Toast.LENGTH_LONG).show()
        }
    }

    if (showAudioHelp && !uiState.hasLocalPermission) {
        AlertDialog(
            onDismissRequest = { showAudioHelp = false },
            title = { Text("未开启音频访问") },
            text = { Text("扫描手机里的歌曲需要读取音频。已有歌单会保留，你仍可以使用远程曲库。也可以稍后在「隐私与权限」里开启。") },
            confirmButton = {
                TextButton(onClick = {
                    showAudioHelp = false
                    openAppSettings()
                }) { Text("去系统设置") }
            },
            dismissButton = {
                TextButton(onClick = { showAudioHelp = false }) { Text("暂不开启") }
            }
        )
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    viewModel.refreshAudioPermission()
                    if (LocalMusicScanner.hasAudioPermission(context)) showAudioHelp = false
                    val nowEnabled = hasNotificationPermission(context)
                    notificationsEnabled = nowEnabled
                    if (nowEnabled) {
                        PlaybackServiceBridge.requestNotificationRefresh()
                    }
                    viewModel.ensureDailyPicksForToday()
                    viewModel.onAppForegroundChanged(true)
                }
                Lifecycle.Event.ON_PAUSE -> {
                    viewModel.onAppForegroundChanged(false)
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            viewModel.onAppForegroundChanged(false)
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    fun configureNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !permissionRequests.getBoolean("notifications", false)
        ) {
            permissionRequests.edit { putBoolean("notifications", true) }
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            runCatching { context.startActivity(intent) }.onFailure { openAppSettings() }
        }
    }

    val playlistFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importPlaylistFromUri(uri)
    }

    var confirmOriginals by remember(libraries, uiState.offlineCacheQuality) {
        mutableStateOf<Pair<String, List<Track>>?>(null)
    }
    val downloadQuality = uiState.offlineCacheQuality
    fun requestOffline(label: String, tracks: List<Track>) {
        val remote = tracks.filter { it.isRemoteStream }.distinctBy { it.stableKey }
        if (downloadQuality != CellularBitratePolicy.RAW_LOSSLESS &&
            remote.any { it.sourceType != TrackSourceType.NAVIDROME_SUBSONIC }
        ) confirmOriginals = label to remote
        else viewModel.preCacheTracksOffline(label, tracks)
    }
    val trackActions = remember(viewModel, libraries, downloadQuality) {
        TrackActions(
            selectTrack = ::selectTrack,
            playAll = { viewModel.playTracks(it) },
            enqueueNext = viewModel::enqueueNext,
            toggleFavorite = viewModel::toggleFavorite,
            addToPlaylist = { trackToAddToPlaylist = it },
            download = ::requestOffline,
            openAlbum = { selectedAlbumKey = it.key }
        )
    }
    confirmOriginals?.let { (label, tracks) ->
        val originals = tracks.count { it.sourceType != TrackSourceType.NAVIDROME_SUBSONIC }
        VinylDialog(
            title = "确认下载原文件", onDismissRequest = { confirmOriginals = null },
            text = {
                Text(
                    "共 ${tracks.size} 首，其中 $originals 首来自 WebDAV 或外链，将下载原文件。所选码率仅适用于 Navidrome，原文件可能占用更多流量和空间。",
                    color = VinylColors.SecondaryInk
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmOriginals = null
                    viewModel.preCacheTracksOffline(label, tracks)
                }) { Text("继续下载", color = VinylColors.Accent, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = {
                TextButton(onClick = { confirmOriginals = null }) {
                    Text("取消", color = VinylColors.SecondaryInk)
                }
            }
        )
    }

    var lyricsTarget by remember(libraries) { mutableStateOf<String?>(null) }
    val lyricsFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        val key = lyricsTarget
        lyricsTarget = null
        if (uri != null && key != null && !uiState.accountChanging && key == uiState.currentTrack?.stableKey) {
            viewModel.importLyricsFileForCurrentTrack(uri)
        }
    }

    // Remove all interactive children, including open dialogs, while the old library is detached.
    if (uiState.accountChanging) {
        BackHandler { }
        Box(Modifier.fillMaxSize().background(VinylColors.Background), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(color = VinylColors.Accent)
                Text("正在更新曲库连接…", color = VinylColors.SecondaryInk)
            }
        }
        return
    }

    LaunchedEffect(uiState.bannerMessage) {
        val msg = uiState.bannerMessage
        if (!msg.isNullOrBlank()) {
            activeToastText = msg
            toastSeq++
            viewModel.consumeBannerMessage()
        }
    }

    LaunchedEffect(toastSeq) {
        if (toastSeq > 0 && activeToastText != null) {
            delay(1_800L)
            activeToastText = null
        }
    }

    LaunchedEffect(uiState.currentTrack == null) {
        if (uiState.currentTrack == null && showNowPlaying) {
            showNowPlaying = false
        }
    }

    BackHandler(enabled = subPage != SubPage.NONE) { navigateBackSubPage() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(VinylColors.Background)
    ) {
        Scaffold(
            containerColor = VinylColors.Background,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            bottomBar = dock@{
                if (subPage == SubPage.SETTINGS || subPage == SubPage.ABOUT || subPage == SubPage.REMOTE_SERVERS) {
                    Box(Modifier.fillMaxWidth().navigationBarsPadding())
                    return@dock
                }
                Column(modifier = Modifier.background(VinylColors.Background)) {
                    uiState.currentTrack?.let { currentTrack ->
                        MiniPlayerSlot(
                            track = currentTrack,
                            isPlaying = uiState.isPlaying,
                            isBuffering = uiState.isBuffering,
                            playbackProgress = viewModel.playbackProgress,
                            onExpand = { showNowPlaying = true },
                            onTogglePlayPause = viewModel::togglePlayPause,
                            onSkipNext = viewModel::skipNext,
                            onSkipPrevious = viewModel::skipPrevious
                        )
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(VinylColors.Panel)
                            .navigationBarsPadding()
                    ) {
                        HorizontalDivider(color = VinylColors.SubtleDivider, thickness = 0.5.dp)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp, bottom = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RootTab.entries.forEach { tab ->
                                val selected = activeTab == tab
                                val ink = if (selected) VinylColors.Accent else VinylColors.DimText
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .selectable(
                                            selected = selected,
                                            role = Role.Tab,
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null
                                        ) {
                                            if (tab != activeTab && uiState.searchQuery.isNotEmpty()) {
                                                viewModel.updateSearchQuery("")
                                            }
                                            activeTab = tab
                                            subPage = SubPage.NONE
                                            parentSubPage = SubPage.NONE
                                            libraryInitialArtist = null
                                            selectedAlbumKey = null
                                        }
                                        .heightIn(min = 48.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(if (selected) VinylColors.AccentContainer else androidx.compose.ui.graphics.Color.Transparent)
                                            .padding(horizontal = 18.dp, vertical = 4.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        VinylIcon(
                                            if (selected) tab.selectedIcon else tab.unselectedIcon,
                                            null,
                                            ink,
                                            20.dp
                                        )
                                    }
                                    Text(
                                        text = tab.label,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontSize = 11.sp,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                                        ),
                                        color = ink
                                    )
                                }
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = innerPadding.calculateBottomPadding())
            ) {
                when (activeTab) {
                    RootTab.DISCOVER -> HomeScreen(
                        uiState = uiState,
                        allowSearchBackHandler = !showNowPlaying && subPage == SubPage.NONE && selectedAlbum == null,
                        onQueryChange = viewModel::updateSearchQuery,
                        actions = trackActions,
                        onOpenArtist = { artistName ->
                            libraryInitialTab = LibraryViewTab.ARTISTS
                            libraryInitialArtist = artistName
                            openSubPage(SubPage.LIBRARY)
                        },
                        onOpenAllArtists = {
                            libraryInitialTab = LibraryViewTab.ARTISTS
                            libraryInitialArtist = null
                            openSubPage(SubPage.LIBRARY)
                        },
                        onRefreshDailyPicks = viewModel::refreshDailyPicks,
                        onOpenCloudAuth = { cloudAuthTab = CloudAuthTab.LOGIN },
                        onGoScanLocal = ::scanOrRequestAccess,
                        onGoRemoteServers = { openSubPage(SubPage.REMOTE_SERVERS) }
                    )

                    RootTab.MINE -> MineScreen(
                        uiState = uiState,
                        resolvePlaylistTracks = viewModel::resolvePlaylistTracks,
                        onOpenLibraryTab = { tab ->
                            libraryInitialTab = tab
                            libraryInitialArtist = null
                            openSubPage(SubPage.LIBRARY)
                        },
                        onOpenFavorites = { openSubPage(SubPage.FAVORITES) },
                        onOpenOfflineCached = {
                            viewModel.refreshCacheStats()
                            openSubPage(SubPage.OFFLINE_CACHED)
                        },
                        onOpenRecents = { openSubPage(SubPage.RECENTS) },
                        onOpenRanking = { openSubPage(SubPage.LISTENING_RANKING) },
                        onOpenPlaylist = { pl ->
                            activePlaylistId = pl.id
                            openSubPage(SubPage.PLAYLIST_DETAIL)
                        },
                        onCreatePlaylist = viewModel::createPlaylist,
                        onRenamePlaylist = viewModel::renamePlaylist,
                        onDeletePlaylist = viewModel::deletePlaylist,
                        onOpenImportDialog = { showImportDialog = true },
                        onOpenRemoteServers = { openSubPage(SubPage.REMOTE_SERVERS) },
                        onOpenSettings = {
                            notificationsEnabled = hasNotificationPermission(context)
                            openSubPage(SubPage.SETTINGS)
                        }
                    )
                }

                // Sub-pages rendered inside Scaffold so mini-player & bottom tabs stay accessible
                AnimatedVisibility(
                    visible = subPage != SubPage.NONE,
                    enter = fadeIn() + slideInVertically(initialOffsetY = { it / 12 }),
                    exit = fadeOut() + slideOutVertically(targetOffsetY = { it / 12 })
                ) {
                    when (val page = subPage) {
                        SubPage.LIBRARY -> LibraryScreen(
                            uiState = uiState,
                            initialTab = libraryInitialTab,
                            initialArtistDrill = libraryInitialArtist,
                            onBack = ::navigateBackSubPage,
                            actions = trackActions,
                            onScanLocal = ::scanOrRequestAccess,
                            onSyncRemote = viewModel::syncAllRemoteServers,
                            onGoRemoteServers = { openSubPage(SubPage.REMOTE_SERVERS, returnTo = SubPage.LIBRARY) }
                        )

                        SubPage.FAVORITES, SubPage.RECENTS, SubPage.LISTENING_RANKING -> {
                            val (title, tracks) = when (page) {
                                SubPage.FAVORITES -> "我喜欢的" to uiState.favoriteTracks
                                SubPage.RECENTS -> "最近播放" to uiState.recentTracks
                                else -> "听歌排行" to remember(uiState.listenCounts, uiState.catalog) {
                                    uiState.listenCounts.keys.mapNotNull(uiState.catalog::get)
                                }
                            }
                            TrackCollectionScreen(
                                title, tracks, uiState, ::navigateBackSubPage, trackActions,
                                ranking = page == SubPage.LISTENING_RANKING
                            )
                        }

                        SubPage.OFFLINE_CACHED -> TrackCollectionScreen(
                            title = "下载",
                            tracks = remember(uiState.catalog, uiState.cachedTrackKeys) {
                                uiState.catalog.tracksForKeys(uiState.cachedTrackKeys)
                            },
                            uiState = uiState,
                            onBack = ::navigateBackSubPage,
                            actions = trackActions,
                            onCancelPreCache = viewModel::cancelPreCache,
                            onRemoveCachedTrack = viewModel::removeOfflineCacheTrack,
                            onRemoveSelectedTracks = viewModel::removeDownloadedTracks
                        )

                        SubPage.PLAYLIST_DETAIL -> {
                            val pl = activePlaylist
                            if (pl != null) {
                                val resolved = remember(pl, uiState.catalog) { viewModel.resolvePlaylistTracks(pl) }
                                TrackCollectionScreen(
                                    title = pl.name,
                                    tracks = resolved,
                                    uiState = uiState,
                                    onBack = ::navigateBackSubPage,
                                    actions = trackActions,
                                    playlist = pl,
                                    onRemoveFromPlaylist = { key -> viewModel.removeTrackFromPlaylist(pl.id, key) }
                                )
                            } else {
                                LaunchedEffect(Unit) { navigateBackSubPage() }
                            }
                        }

                        SubPage.SETTINGS -> SettingsScreen(
                            themeMode = themeMode,
                            onThemeChange = onThemeChange,
                            streamingPolicy = access.policy,
                            onStreamingPolicy = viewModel.playbackNetwork::change,
                            uiState = uiState,
                            notificationsEnabled = notificationsEnabled,
                            onBack = ::navigateBackSubPage,
                            onOpenRemoteServers = { openSubPage(SubPage.REMOTE_SERVERS, returnTo = SubPage.SETTINGS) },
                            onScanLocal = ::scanOrRequestAccess,
                            onOpenScanFilters = { showScanFilterDialog = true },
                            onConfigureNotifications = ::configureNotifications,
                            onOpenPrivacy = { settingsDetail = SettingsDetail.PRIVACY },
                            onSubmitFeedback = viewModel::submitFeedback,
                            onCheckUpdate = viewModel::openUpdatePrompt,
                            onOpenQuality = { settingsDetail = SettingsDetail.QUALITY },
                            onOpenCache = {
                                viewModel.refreshCacheStats()
                                settingsDetail = SettingsDetail.CACHE
                            },
                            onOpenAbout = { openSubPage(SubPage.ABOUT, returnTo = SubPage.SETTINGS) }
                        )

                        SubPage.REMOTE_SERVERS -> RemoteServersScreen(
                            onAccount = viewModel::manageCloudAccount,
                            uiState = uiState,
                            onBack = ::navigateBackSubPage,
                            onCloudAuth = { cloudAuthTab = it },
                            onSaveServer = { viewModel.saveRemoteServer(it) },
                            onDeleteServer = viewModel::deleteRemoteServer,
                            onSyncServer = { serverId, full -> viewModel.syncRemoteServer(serverId, forceFull = full) },
                            onCheckServer = viewModel::checkServer,
                            onTestServer = viewModel::testRemoteServer
                        )

                        SubPage.ABOUT -> AboutScreen(onBack = ::navigateBackSubPage)

                        SubPage.NONE -> Unit
                    }
                }

                // Full-Bleed Blurred Album Detail Overlay (keeps mini-player accessible below)
                AnimatedVisibility(
                    visible = selectedAlbum != null,
                    enter = fadeIn() + slideInVertically(initialOffsetY = { it / 10 }),
                    exit = fadeOut() + slideOutVertically(targetOffsetY = { it / 10 })
                ) {
                    selectedAlbum?.let { album ->
                        AlbumDetailScreen(
                            album = album,
                            uiState = uiState,
                            onBack = { selectedAlbumKey = null },
                            actions = trackActions,
                        )
                    }
                }
            }
        }

        BackHandler(enabled = showNowPlaying || selectedAlbum != null) {
            if (showNowPlaying) showNowPlaying = false else selectedAlbumKey = null
        }
        // Full-Screen Now Playing Overlay
        AnimatedVisibility(
            visible = showNowPlaying && uiState.currentTrack != null,
            enter = slideInVertically(initialOffsetY = { it }),
            exit = slideOutVertically(targetOffsetY = { it })
        ) {
            NowPlayingScreen(
                uiState = uiState,
                playbackProgress = viewModel.playbackProgress,
                onCollapse = { showNowPlaying = false },
                onTogglePlayPause = viewModel::togglePlayPause,
                onSkipNext = viewModel::skipNext,
                onSkipPrevious = viewModel::skipPrevious,
                onSeekTo = viewModel::seekTo,
                onCycleMode = viewModel::cyclePlaybackMode,
                onToggleFavorite = viewModel::toggleFavorite,
                onAddToPlaylist = { trackToAddToPlaylist = it },
                onOpenQueue = { showQueueSheet = true },
                onQualityChange = viewModel::setPlaybackQuality,
                onOpenQualitySettings = { settingsDetail = SettingsDetail.QUALITY },
                onOpenEqualizer = { showEqualizerSheet = true },
                onOpenSleepTimer = { showSleepTimerSheet = true },
                onOpenPlaybackSpeed = { showPlaybackSpeedSheet = true },
                onRetryLyrics = viewModel::retryLyrics,
                onImportLyrics = {
                    lyricsTarget = uiState.currentTrack?.stableKey
                    lyricsFileLauncher.launch(arrayOf("text/*", "application/octet-stream", "*/*"))
                },
                onCacheCurrentTrack = { t -> requestOffline(t.title, listOf(t)) },
                onRetryError = viewModel::retryCurrentTrack
            )
        }

        // Keep the caller mounted, including its scroll position and the expanded player.
        val closeSettingsDetail: () -> Unit = { settingsDetail = null }
        when (settingsDetail) {
            SettingsDetail.PRIVACY -> PrivacyScreen(
                uiState = uiState,
                notificationsEnabled = notificationsEnabled,
                onBack = closeSettingsDetail,
                onOpenAppSettings = ::openAppSettings,
                onConfigureNotifications = ::configureNotifications,
                onAutomaticChecks = viewModel::setAutomaticUpdateChecks
            )
            SettingsDetail.QUALITY -> QualitySettingsScreen(
                uiState = uiState,
                onBack = closeSettingsDetail,
                onNetworkQuality = viewModel::setNetworkQuality,
                onOfflineQuality = viewModel::setOfflineCacheQuality
            )
            SettingsDetail.CACHE -> CacheManagementScreen(
                uiState = uiState,
                onBack = closeSettingsDetail,
                onSelectOfflineLimit = viewModel::setOfflineCacheLimit,
                onClearCovers = viewModel::clearCoverCache,
                onClearAllCaches = viewModel::clearAllCaches
            )
            null -> Unit
        }
        BackHandler(enabled = settingsDetail != null, onBack = closeSettingsDetail)

        // Floating Glass Pill Toast — sits cleanly above mini-player on main pages (never blocking headers),
        // and beneath the top chevron when Now Playing is expanded. Auto-dismisses after 1.8s.
        val isNowPlayingVisible = settingsDetail == null && showNowPlaying && uiState.currentTrack != null
        val isDockHidden = settingsDetail != null || subPage == SubPage.SETTINGS || subPage == SubPage.ABOUT || subPage == SubPage.REMOTE_SERVERS
        val toastModifier = if (isNowPlayingVisible) {
            Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 56.dp, start = 24.dp, end = 24.dp)
        } else {
            val bottomOffset = when {
                isDockHidden -> 24.dp
                uiState.currentTrack != null -> 132.dp
                else -> 64.dp
            }
            Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = bottomOffset, start = 24.dp, end = 24.dp)
        }
        AnimatedVisibility(
            visible = activeToastText != null,
            enter = fadeIn() + slideInVertically(initialOffsetY = { if (isNowPlayingVisible) -it / 2 else it / 2 }),
            exit = fadeOut() + slideOutVertically(targetOffsetY = { if (isNowPlayingVisible) -it / 2 else it / 2 }),
            modifier = toastModifier
        ) {
            activeToastText?.let { msg ->
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = VinylColors.ElevatedCard,
                    border = BorderStroke(0.7.dp, VinylColors.HairlineBorder),
                    shadowElevation = 10.dp,
                    modifier = Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { activeToastText = null }
                ) {
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = VinylColors.Ink,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 9.dp)
                    )
                }
            }
        }
    }

    if (showQueueSheet) {
        QueueBottomSheet(
            uiState = uiState,
            onDismiss = { showQueueSheet = false },
            onPlayIndex = { index ->
                if (index == uiState.queueState.currentIndex) {
                    uiState.currentTrack?.let { viewModel.resumeIfCurrent(it) }
                    showQueueSheet = false
                } else {
                    viewModel.playQueueIndex(index)
                }
            },
            onMoveTrack = viewModel::moveQueueTrack,
            onRemoveAt = viewModel::removeQueueTrackAt
        )
    }

    if (showEqualizerSheet) {
        EqualizerBottomSheet(
            uiState = uiState,
            onDismiss = { showEqualizerSheet = false },
            onSetEqEnabled = viewModel::setEqualizerEnabled,
            onSelectEqPreset = viewModel::selectEqualizerPreset,
            onSetEqBandLevel = viewModel::setEqualizerBandLevel,
            onSetBassBoostEnabled = viewModel::setBassBoostEnabled,
            onSetBassBoostStrength = viewModel::setBassBoostStrength,
            onSetStereoBalance = viewModel::setStereoBalance
        )
    }

    if (showSleepTimerSheet) {
        SleepTimerBottomSheet(
            uiState = uiState,
            onDismiss = { showSleepTimerSheet = false },
            onSetSleepTimer = viewModel::setSleepTimer
        )
    }

    if (showPlaybackSpeedSheet) {
        PlaybackSpeedBottomSheet(
            uiState = uiState,
            onDismiss = { showPlaybackSpeedSheet = false },
            onSetSpeed = viewModel::setPlaybackSpeed
        )
    }

    if (showImportDialog) {
        ImportPlaylistDialog(
            onDismiss = { showImportDialog = false },
            onPickFile = {
                playlistFileLauncher.launch(arrayOf("audio/x-mpegurl", "application/json", "text/*", "*/*"))
            },
            onImportText = viewModel::importPlaylistFromText
        )
    }

    trackToAddToPlaylist?.let { target ->
        AddToPlaylistSheet(
            track = target,
            playlists = uiState.playlists,
            resolvePlaylistArtwork = viewModel::resolvePlaylistArtwork,
            onDismiss = { trackToAddToPlaylist = null },
            onSelectPlaylist = { plId -> viewModel.addTrackToPlaylist(plId, target) },
            onCreateAndAdd = { name -> viewModel.createPlaylistWithTrack(name, target) }
        )
    }

    if (showScanFilterDialog) {
        LocalScanFilterDialog(
            minDurationMs = uiState.localMinDurationMs,
            discoveredFolders = uiState.allDiscoveredFolders,
            excludedFolders = uiState.excludedFolders,
            onDismiss = { showScanFilterDialog = false },
            onSelectMinDuration = viewModel::updateLocalMinDuration,
            onToggleFolder = viewModel::toggleExcludedFolder
        )
    }

    access.prompt?.takeIf { !uiState.accountChanging && it.key == uiState.currentTrack?.stableKey }?.let { request ->
        PlaybackNetworkPrompt(
            onDismiss = { viewModel.playbackNetwork.cancel(request) },
            onAllow = { viewModel.allowMobilePlayback(request) }
        )
    }

    // Also handle failures that occur after collapsing the player or advancing in the queue.
    uiState.originalOffer?.let { offer ->
        uiState.currentTrack?.let { track ->
            OriginalQualityDialog(
                track = track,
                offer = offer,
                onConfirmOnce = viewModel::playOriginalOnce,
                onConfirmAlways = viewModel::useOriginalQualityAlways,
                onDismiss = viewModel::dismissOriginal,
                onUnmeteredWifi = uiState.isOnWifi
            )
        }
    }

    cloudAuthTab?.let { initialTab ->
        CloudAccountSheet(
            onAccount = viewModel::manageCloudAccount,
            initialTab = initialTab,
            config = uiState.cloudPortalConfig,
            registration = uiState.registrationState,
            refresh = { viewModel.refreshCloudPortalConfig() },
            initialUsername = uiState.managedCloudServer?.username.orEmpty(),
            connectedUrl = uiState.managedCloudServer?.baseUrl,
            isSubmitting = uiState.isAuthenticatingCloud,
            onDismiss = { cloudAuthTab = null },
            onLogin = viewModel::loginBuiltInCloud,
            onRegister = viewModel::registerBuiltInCloud
        )
    }

    if (BuildConfig.IN_APP_UPDATES && !uiState.showLaunchSplash && uiState.appUpdate.showPrompt &&
        uiState.appUpdate.availableRelease != null) {
        LaunchedEffect(uiState.appUpdate.installPending) {
            if (uiState.appUpdate.installPending) {
                viewModel.installPendingUpdate { intent ->
                    if (lifecycleOwner.lifecycle.currentState == Lifecycle.State.RESUMED) {
                        if (intent.action == Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES) {
                            Toast.makeText(context, "请允许星弦安装应用，授权后返回点击立即安装", Toast.LENGTH_LONG).show()
                        }
                        context.startActivity(intent)
                    }
                }
            }
        }
        AppUpdateDialog(
            updateState = uiState.appUpdate,
            onDismiss = viewModel::dismissUpdatePrompt,
            onSkipVersion = viewModel::skipAvailableUpdate,
            onStartDownload = viewModel::startUpdateDownload,
            onCancelDownload = viewModel::cancelUpdateDownload,
            onExit = onExit,
            onInstallApk = viewModel::requestUpdateInstall
        )
    }
}

/** Isolates 250ms playback progress collection so the root Scaffold never recomposes during playback. */
@Composable
private fun MiniPlayerSlot(
    track: Track,
    isPlaying: Boolean,
    isBuffering: Boolean,
    playbackProgress: kotlinx.coroutines.flow.StateFlow<com.starchord.app.viewmodel.PlaybackProgressState>,
    onExpand: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit
) {
    val progress by playbackProgress.collectAsStateWithLifecycle()
    MiniPlayerBar(
        track = track,
        isPlaying = isPlaying,
        isBuffering = isBuffering,
        positionMs = progress.positionMs,
        durationMs = progress.durationMs.coerceAtLeast(track.durationMs),
        onExpand = onExpand,
        onTogglePlayPause = onTogglePlayPause,
        onSkipNext = onSkipNext,
        onSkipPrevious = onSkipPrevious
    )
}

private fun hasNotificationPermission(context: Context): Boolean {
    val systemEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
    if (!systemEnabled) return false
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return false
        }
    }
    val nm = context.getSystemService(android.app.NotificationManager::class.java)
    val ch = nm?.getNotificationChannel(com.starchord.app.player.VinylPlaybackService.PLAYBACK_CHANNEL_ID)
    return ch?.importance != android.app.NotificationManager.IMPORTANCE_NONE
}
