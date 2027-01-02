package com.starchord.app.viewmodel

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.starchord.app.BuildConfig
import com.starchord.app.VinylApplication
import com.starchord.app.core.library.LatestTaskRunner
import com.starchord.app.core.library.RequestSequenceGuard
import com.starchord.app.core.library.TrackCatalog
import com.starchord.app.core.library.TrackLibraryEngine
import com.starchord.app.core.lyrics.LrcParser
import com.starchord.app.core.model.CellularBitratePolicy
import com.starchord.app.core.model.OfflineCacheLimitPolicy
import com.starchord.app.core.model.ParsedLyrics
import com.starchord.app.core.model.PlaybackMode
import com.starchord.app.core.model.QueueState
import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.core.model.UserPlaylist
import com.starchord.app.core.playlist.PlaylistParser
import com.starchord.app.core.portal.AppReleaseInfo
import com.starchord.app.core.portal.CloudPortalConfig
import com.starchord.app.core.portal.PortalProtocol
import com.starchord.app.core.queue.PlaybackQueueEngine
import com.starchord.app.core.remote.SubsonicProtocol
import com.starchord.app.core.remote.LibraryTransport
import com.starchord.app.core.remote.WebDavScope
import com.starchord.app.core.text.MojibakeRepair
import com.starchord.app.data.AccountChange
import com.starchord.app.data.AccountInput
import com.starchord.app.data.CloudAccounts
import com.starchord.app.data.AccountIsolation
import com.starchord.app.data.InputLimitExceeded
import com.starchord.app.data.MAX_LYRICS_BYTES
import com.starchord.app.data.MAX_PLAYLIST_BYTES
import com.starchord.app.data.readImportBytes
import com.starchord.app.data.LibraryWork
import com.starchord.app.data.CatalogHttpException
import com.starchord.app.data.CatalogResult
import com.starchord.app.data.FavoriteDelivery
import com.starchord.app.data.ScanLocalResult
import com.starchord.app.data.ackFavorite
import com.starchord.app.data.editFavorite
import com.starchord.app.data.mergeFavorites
import com.starchord.app.data.CatalogTicket
import com.starchord.app.data.checkScanWindow
import com.starchord.app.data.FeedbackCategory
import com.starchord.app.data.FeedbackClient
import com.starchord.app.data.FeedbackSubmitResult
import com.starchord.app.data.LocalMusicScanner
import com.starchord.app.data.NetworkQualityDetector
import com.starchord.app.data.PlaybackQuality
import com.starchord.app.data.limitQuality
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.starchord.app.data.PersistedAppState
import com.starchord.app.data.PlaybackWrites
import com.starchord.app.data.PortalClient
import com.starchord.app.data.RegistrationState
import com.starchord.app.data.registrationState
import com.starchord.app.data.ReleaseChanged
import com.starchord.app.data.RemoteAuthRegistry
import com.starchord.app.data.RemoteLibraryClient
import com.starchord.app.data.ServerConnectionTestResult
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import com.starchord.app.data.StorageStatus
import com.starchord.app.data.UpdateError
import com.starchord.app.data.artworkModelUri
import com.starchord.app.data.rankedListenCounts
import com.starchord.app.data.seedDefaultPlaylist
import com.starchord.app.data.withoutPlaylistTrack
import com.starchord.app.player.AudioCacheHolder
import com.starchord.app.player.WebDavMediaRoute
import com.starchord.app.player.downloadRemovalMessage
import com.starchord.app.player.removableDownloads
import com.starchord.app.player.CacheStats
import com.starchord.app.player.EqualizerUiState
import com.starchord.app.player.HardwareEqualizerManager
import com.starchord.app.player.LiveDecodedAudioMeta
import com.starchord.app.player.ONLINE_TRANSCODE
import com.starchord.app.player.StreamPrompt
import com.starchord.app.player.LinkType
import com.starchord.app.player.OfflineDownloadEvent
import com.starchord.app.player.OfflineDownloadManager
import com.starchord.app.player.OfflineDownloadProgress
import com.starchord.app.player.OriginalQualityOffer
import com.starchord.app.player.PlaybackServiceBridge
import com.starchord.app.player.SleepTimerMode
import com.starchord.app.player.SleepTimerState
import com.starchord.app.player.StreamRecoveryState
import com.starchord.app.player.VinylPlaybackService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

typealias OfflinePreCacheProgress = OfflineDownloadProgress

data class PlaybackProgressState(
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val networkBytesPerSec: Long = 0L,
    val bufferedMs: Long = 0L
)

data class AppUpdateUiState(
    val isChecking: Boolean = false,
    val availableRelease: AppReleaseInfo? = null,
    val showPrompt: Boolean = false,
    val isDownloading: Boolean = false,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val apkReady: Boolean = false,
    val installPending: Boolean = false,
    val errorMessage: String? = null
) {
    val busy: Boolean get() = isChecking || isDownloading || installPending
    internal fun canCheck(manual: Boolean) = !busy && (manual || !showPrompt)
    internal fun downloadReady() = copy(isDownloading = false, apkReady = true, installPending = false)
    internal fun installationBlocked(permission: Boolean) = copy(
        installPending = false,
        errorMessage = if (permission) "请在系统设置中允许安装，返回后再点「立即安装」"
            else "无法打开系统安装器，请检查系统设置后重试"
    )
    val progressFraction: Float?
        get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else null
}

data class MusicUiState(
    val isInitializing: Boolean = true,
    val showLaunchSplash: Boolean = true,
    val storageFailure: StorageStatus? = null,
    val localTracks: List<Track> = emptyList(),
    val remoteTracks: List<Track> = emptyList(),
    val importedTracks: List<Track> = emptyList(),
    val catalog: TrackCatalog = TrackCatalog(emptyList()),
    val listenCounts: Map<String, Int> = emptyMap(),
    val recentTrackKeys: List<String> = emptyList(),
    val favoriteTracks: List<Track> = emptyList(),
    val recentTracks: List<Track> = emptyList(),
    val dailyPicks: List<Track> = emptyList(),
    val allDiscoveredFolders: List<String> = emptyList(),

    val hasLocalPermission: Boolean = false,
    val isScanningLocal: Boolean = false,
    val localMinDurationMs: Long = 15_000L,
    val excludedFolders: Set<String> = emptySet(),

    val remoteServers: List<RemoteServerConfig> = emptyList(),
    val serverStatuses: Map<String, ServerConnectionTestResult> = emptyMap(),
    val checkingServerIds: Set<String> = emptySet(),
    val connectionGeneration: Long = 0L,
    val syncingServerIds: Set<String> = emptySet(),
    val isOnWifi: Boolean = true,

    val queueState: QueueState = QueueState(),
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val playbackSpeed: Float = 1.0f,
    val playbackError: PlaybackErrorUi? = null,
    val recovery: StreamRecoveryState = StreamRecoveryState(),
    val liveDecodedMeta: LiveDecodedAudioMeta = LiveDecodedAudioMeta(),

    val currentLyrics: ParsedLyrics = ParsedLyrics(),
    val isLoadingLyrics: Boolean = false,
    val lyricError: String? = null,

    val favoriteKeys: Set<String> = emptySet(),
    val playlists: List<UserPlaylist> = emptyList(),

    val searchQuery: String = "",
    val searchResults: List<Track> = emptyList(),
    val isSearching: Boolean = false,

    val equalizer: EqualizerUiState = EqualizerUiState(),
    val stereoBalance: Float = 0f,
    val sleepTimer: SleepTimerState = SleepTimerState(),
    val cacheStats: CacheStats = CacheStats(),
    val cachedTrackKeys: Set<String> = emptySet(),
    val playbackQuality: PlaybackQuality? = null,
    val offlineCacheQuality: CellularBitratePolicy = CellularBitratePolicy.RAW_LOSSLESS,
    val offlineCacheLimit: OfflineCacheLimitPolicy = OfflineCacheLimitPolicy.GB_2,
    val preCacheProgress: OfflinePreCacheProgress = OfflinePreCacheProgress(),
    val isClearingCache: Boolean = false,
    val isSubmittingFeedback: Boolean = false,
    val cloudPortalConfig: CloudPortalConfig = CloudPortalConfig(),
    val isLoadingCloudConfig: Boolean = false,
    val hasFreshCloudConfig: Boolean = false,
    val isAuthenticatingCloud: Boolean = false,
    val accountChanging: Boolean = false,
    val appUpdate: AppUpdateUiState = AppUpdateUiState(),
    val automaticUpdateChecks: Boolean = false,
    val savingUpdatePreference: Boolean = false,

    val bannerMessage: String? = null
) {
    val allTracks get() = catalog.tracks
    val albums get() = catalog.albums
    val artists get() = catalog.artists
    val currentTrack: Track? get() = queueState.currentTrack
    val managedCloudServer: RemoteServerConfig?
        get() = remoteServers.firstOrNull { it.isManagedCloud || it.id == PortalProtocol.BUILTIN_CLOUD_SERVER_ID }
    internal val playbackServers: List<RemoteServerConfig>
        get() = playbackQuality?.let { remoteServers.map(it::applyTo) } ?: remoteServers
    private val currentServer: RemoteServerConfig?
        get() = remoteServers.firstOrNull { it.id == currentTrack?.remoteServerId }
    private val qualityServer: RemoteServerConfig?
        get() = currentServer?.takeIf { it.type == RemoteServerType.NAVIDROME_SUBSONIC }
            ?: remoteServers.firstOrNull { it.type == RemoteServerType.NAVIDROME_SUBSONIC && it.enabled }
    val fixedQuality: CellularBitratePolicy?
        get() = if (playbackQuality == null) qualityServer?.playbackOverride else playbackQuality.fixed
    val wifiQuality get() = playbackQuality?.wifi ?: qualityServer?.wifiPolicy ?: CellularBitratePolicy.RAW_LOSSLESS
    val mobileQuality get() = playbackQuality?.mobile ?: qualityServer?.cellularPolicy ?: CellularBitratePolicy.BALANCED_192
    fun effectiveQuality(track: Track) = track.limitQuality(
        if (usingOriginalOnce) CellularBitratePolicy.RAW_LOSSLESS
        else fixedQuality ?: if (isOnWifi) wifiQuality else mobileQuality
    )
    val usingOriginalOnce: Boolean
        get() = recovery.playingOriginalKey != null && recovery.playingOriginalKey == currentTrack?.stableKey
    val playbackQualityKbps: Int? get() = if (usingOriginalOnce) 0 else fixedQuality?.bitrateKbps
    internal val registrationState get() = cloudPortalConfig.registrationState(isLoadingCloudConfig, hasFreshCloudConfig)
    val originalOffer: OriginalQualityOffer? get() = recovery.offer?.takeIf {
        it.trackKey == currentTrack?.stableKey && it.trackKey !in cachedTrackKeys && currentServer != null
    }
    val wifiQualityKbps: Int get() = wifiQuality.bitrateKbps
    val cellularQualityKbps: Int get() = mobileQuality.bitrateKbps
}

class MusicViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as VinylApplication
    internal val playbackNetwork = app.playbackNetwork
    private val stateRepo = app.stateRepository
    private val queueEngine = PlaybackQueueEngine()

    private val libraryWork = LibraryWork(viewModelScope)
    private val accountRequests = RequestSequenceGuard()
    private var credentialJob: Job? = null
    private val searchRunner = LatestTaskRunner<List<Track>>(viewModelScope)
    private val scanGuard = RequestSequenceGuard()
    private val lyricGuard = RequestSequenceGuard()
    private val remoteSyncGuards = ConcurrentHashMap<String, RequestSequenceGuard>()

    private var scanJob: Job? = null
    private var lyricJob: Job? = null
    // Main-thread only. Never write fetched lyrics to the user import store.
    private val recentLyrics = linkedMapOf<String, ParsedLyrics>()
    private var progressJob: Job? = null
    private var foregroundSyncJob: Job? = null
    private var eqSaveJob: Job? = null
    private var updateDownloadJob: Job? = null
    private var automaticCheckJob: Job? = null
    private var dailyPickDaySeed: Long = 0L
    private var dailyBatchOffset: Int = 0
    private var dailyPickKeys: List<String> = emptyList()

    private val controllerIntent = ControllerIntent()
    private var connectingController = false
    private var queuePreparation: Job? = null
    private var mediaController: MediaController? = null
    private var isInternalMediaSync = false
    private var lastSavedPosMs = 0L
    private var transcodeSeekOffsetMs = 0L
    private var lastForegroundProbeAtMs = 0L
    private var lastStarredPollAtMs = 0L
    private var lastWebDavPollAtMs = 0L
    private var lastLocalFavoriteEditAtMs = 0L
    private var isAppInForeground = false
    private var consecutiveProbeFailures = 0
    private var dismissedUpdateVersionCodeInSession = 0
    private val catalogPoll = CatalogPoll()
    private val favoriteDelivery = FavoriteDelivery()
    private var favoriteRevision = 0L
    private val activeSyncServerIds = ConcurrentHashMap.newKeySet<String>()
    private val fullSyncRequests = mutableSetOf<String>()
    private var queueOnWifi: Boolean? = null
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private val probeSlots = Semaphore(3)
    private val probeJobs = mutableMapOf<String, Job>()

    private fun invalidateConnections() {
        probeJobs.values.toList().forEach { it.cancel() }
        probeJobs.clear()
        _uiState.update {
            it.copy(serverStatuses = emptyMap(), checkingServerIds = emptySet(), connectionGeneration = it.connectionGeneration + 1)
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            libraryWork.launch {
                invalidateConnections()
                refreshQueuedQuality()
                playbackNetwork.refresh()
                if (_uiState.value.lyricError == LYRICS_FAILED && _uiState.value.currentTrack?.isRemoteStream == true) {
                    retryLyrics()
                }
                if (isAppInForeground && storageReady &&
                    (System.currentTimeMillis() - lastForegroundProbeAtMs) >= NETWORK_RECOVER_PROBE_COOLDOWN_MS
                ) {
                    consecutiveProbeFailures = 0
                    pollRemoteServersLightweight(forceStarred = false)
                }
            }
        }

        override fun onLost(network: Network) {
            viewModelScope.launch {
                if (connectivity?.activeNetwork == null) invalidateConnections()
                refreshQueuedQuality()
            }
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            viewModelScope.launch {
                if (connectivity?.activeNetwork == network) refreshQueuedQuality()
            }
        }
    }

    private val _uiState = MutableStateFlow(MusicUiState())
    private val libraryUpdates = LibraryUpdates(_uiState)
    val uiState: StateFlow<MusicUiState> = _uiState.asStateFlow()

    private val _playbackProgress = MutableStateFlow(PlaybackProgressState())
    val playbackProgress: StateFlow<PlaybackProgressState> = _playbackProgress.asStateFlow()

    private val storageReady: Boolean
        get() = !_uiState.value.accountChanging && !_uiState.value.isInitializing && _uiState.value.storageFailure == null && stateRepo.isWritable

    init {
        runCatching { connectivity?.registerDefaultNetworkCallback(networkCallback) }
        initializeAppAndPlayer()
    }

    // Queue URLs are generated in advance. Don't keep using Wi-Fi URLs when the phone
    // switches to mobile data, or disturb local playback and a user-approved original.
    private fun refreshQueuedQuality() {
        val controller = mediaController ?: return
        val wifi = NetworkQualityDetector.isOnUnmeteredWifi(app)
        val oldWifi = queueOnWifi ?: return
        if (wifi == oldWifi) return
        queueOnWifi = wifi
        _uiState.update { it.copy(isOnWifi = wifi) }
        val state = _uiState.value
        val track = state.currentTrack ?: return
        val changed = state.playbackServers.filter { it.streamPolicy(oldWifi) != it.streamPolicy(wifi) }
            .map { it.id }.toSet()
        if (changed.isEmpty()) return
        fun needsUpdate(t: Track) = t.sourceType == TrackSourceType.NAVIDROME_SUBSONIC &&
            t.remoteServerId in changed && t.stableKey !in state.cachedTrackKeys
        if (!state.usingOriginalOnce && state.playbackError == null && state.originalOffer == null &&
            controller.playbackState != Player.STATE_ENDED && needsUpdate(track)
        ) {
            syncQueueToController(state.queueState, currentEffectivePositionMs(), controller.playWhenReady)
        } else if (state.queueState.tracks.any { it.stableKey != track.stableKey && needsUpdate(it) }) {
            updateControllerQueuePreservingCurrent(state.queueState, refreshUrls = true)
        }
    }

    private fun <T> observe(source: StateFlow<T>, reduce: MusicUiState.(T) -> MusicUiState) {
        viewModelScope.launch {
            source.collect { value -> _uiState.update { state -> state.reduce(value) } }
        }
    }

    private fun observeServiceBridges() {
        viewModelScope.launch {
            stateRepo.listenCounts.collect { counts ->
                val ranked = withContext(Dispatchers.Default) { rankedListenCounts(counts) }
                _uiState.update { it.copy(listenCounts = ranked) }
            }
        }
        viewModelScope.launch {
            playbackNetwork.access.collect { access ->
                val state = _uiState.value
                val key = state.currentTrack?.stableKey
                if ((state.lyricError == LYRICS_WAITING_FOR_NETWORK || state.lyricError == LYRICS_OFFLINE) &&
                    key != null && access.permitsStreaming
                ) {
                    retryLyrics()
                }
            }
        }
        observe(PlaybackServiceBridge.streamRecovery.state) { copy(recovery = it) }
        observe(HardwareEqualizerManager.state) { copy(equalizer = it) }
        observe(PlaybackServiceBridge.sleepTimer) { copy(sleepTimer = it) }
        observe(PlaybackServiceBridge.liveDecodedMeta) { copy(liveDecodedMeta = it) }
        observe(PlaybackServiceBridge.stereoBalance) { copy(stereoBalance = it) }
        observe(OfflineDownloadManager.progress) { copy(preCacheProgress = it) }
        viewModelScope.launch {
            AudioCacheHolder.cacheIndexVersion.collect {
                if (!storageReady) return@collect
                libraryUpdates.publish({ storageReady }) { latest ->
                    val keys = withContext(Dispatchers.Default) {
                        val complete = AudioCacheHolder.getCachedCompleteKeyMap()
                        stateRepo.committedLight.explicitOfflineTrackKeys.filterTo(hashSetOf()) { key ->
                            key in latest.catalog && key in complete
                        }
                    }
                    if (keys != latest.cachedTrackKeys) _uiState.update { it.copy(cachedTrackKeys = keys) }
                }
            }
        }
        viewModelScope.launch {
            OfflineDownloadManager.events.collect { event ->
                if (!storageReady || event !is OfflineDownloadEvent.BatchFinished) return@collect
                val revision = libraryWork.revision
                val stats = AudioCacheHolder.computeCacheStats(app)
                if (revision != libraryWork.revision || !storageReady || !OfflineDownloadManager.isLatest(event)) return@collect
                val msg = event.failure ?: if (event.canceled) {
                    "已取消下载"
                } else {
                    "下载结束「${event.label}」：${event.succeededCount} / ${event.totalCount} 首"
                }
                _uiState.update { it.copy(cacheStats = stats, bannerMessage = msg) }
            }
        }
    }

    // Stop all work belonging to this snapshot, including delayed writes, before a retry can load another.
    private fun enterReadOnly(status: StorageStatus, playlists: List<UserPlaylist>) {
        accountRequests.invalidate()
        controllerIntent.clear()
        viewModelScope.coroutineContext.cancelChildren()
        if (OfflineDownloadManager.progress.value.active) OfflineDownloadManager.cancel(app)
        mediaController?.removeListener(controllerListener)
        mediaController?.pause()
        mediaController?.release()
        mediaController = null
        RemoteAuthRegistry.updateServers(emptyList())
        activeSyncServerIds.clear()
        fullSyncRequests.clear()
        catalogPoll.clear()
        _uiState.value = MusicUiState(
            isInitializing = false,
            showLaunchSplash = false,
            storageFailure = status,
            playlists = playlists
        )
    }

    fun retryStorage() {
        val current = _uiState.value
        if (current.storageFailure == null || current.isInitializing) return
        _uiState.value = current.copy(isInitializing = true)
        val previous = viewModelScope.coroutineContext.job.children.toList()
        viewModelScope.launch {
            previous.joinAll()
            initializeAppAndPlayer()
        }
    }

    private class VisibleLibrary(val catalog: TrackCatalog, val imported: List<Track>, val playlists: List<UserPlaylist>)

    private fun visibleLibrary(
        local: List<Track>, remote: List<Track>, playlists: List<UserPlaylist>,
        servers: List<RemoteServerConfig>, repairImported: Boolean = false
    ): VisibleLibrary {
        val imported = playlists.asSequence().flatMap { it.importedTracks }.filterNot { it.isLibraryTrack() }
            .map { if (repairImported) repairTrackMetadata(it) else it }.toList()
        val combined = ArrayList<Track>(local.size + remote.size + imported.size)
        combined.addAll(local)
        remote.filterTo(combined) { AccountIsolation.isAvailable(it, servers) }
        combined.addAll(imported)
        val tracks = TrackLibraryEngine.deduplicate(combined)
        return VisibleLibrary(TrackCatalog(tracks), imported, AccountIsolation.reconcile(playlists, tracks))
    }

    private class Startup(
        val saved: PersistedAppState, val changed: Boolean, val library: VisibleLibrary,
        val initialQueue: QueueState, val favorites: List<Track>, val dailyPicks: List<Track>
    )

    private fun prepareStartup(original: PersistedAppState): Startup {
        val saved = AccountIsolation.sanitize(original).seedDefaultPlaylist(System.currentTimeMillis())
        val servers = saved.remoteServers.map { if (canUseLibrary(it)) it else it.copy(enabled = false) }
        val repaired = saved.remoteTracksCache.map(::repairTrackMetadata)
        val remote = if (repaired == original.remoteTracksCache) original.remoteTracksCache else repaired
        val library = visibleLibrary(emptyList(), remote, saved.playlists, servers, repairImported = true)
        val catalog = library.catalog
        val migrator = TrackLibraryEngine.LegacyTrackKeyMigrator(catalog.tracks)
        val migrated = saved.copy(
            remoteServers = servers,
            remoteTracksCache = remote,
            favoriteKeys = saved.favoriteKeys.mapTo(linkedSetOf(), migrator::migrate),
            recentTrackKeys = saved.recentTrackKeys.map(migrator::migrate).distinct(),
            explicitOfflineTrackKeys = saved.explicitOfflineTrackKeys.mapTo(linkedSetOf(), migrator::migrate),
            playlists = library.playlists.map { list ->
                list.copy(trackKeys = list.trackKeys.map { if (it in list.unavailableTitles) it else migrator.migrate(it) })
            },
            customLyricsByTrackKey = saved.customLyricsByTrackKey.mapKeys { migrator.migrate(it.key) },
            currentTrackKey = saved.currentTrackKey?.let(migrator::migrate)
        )
        val fallback = saved.queueTracks.filter { AccountIsolation.isAvailable(it, servers) }
        val tracks = if (saved.queueTrackKeys.isEmpty()) fallback else {
            val missing by lazy(LazyThreadSafetyMode.NONE) { fallback.associateBy { it.stableKey } }
            saved.queueTrackKeys.mapNotNull { raw ->
                val key = migrator.migrate(raw)
                catalog[key] ?: missing[key]
            }
        }
        val start = tracks.indexOfFirst { it.stableKey == migrated.currentTrackKey }.coerceAtLeast(0)
        val queue = if (tracks.isEmpty()) QueueState(mode = saved.playbackMode)
            else queueEngine.setQueue(tracks, start, saved.playbackMode)
        val picks = resolveOrBuildDailyPicks(
            catalog, migrated.recentTrackKeys, migrated.favoriteKeys, migrated.playlists, forceRefresh = false
        )
        return Startup(migrated, migrated != original, library, queue, catalog.tracksForKeys(migrated.favoriteKeys), picks)
    }

    private fun initializeAppAndPlayer() {
        viewModelScope.launch {
            try {
                val loaded = stateRepo.loadWithMeta()
                if (loaded.status.readOnly) {
                    enterReadOnly(loaded.status, loaded.state.playlists)
                    return@launch
                }
                val prepared = withContext(Dispatchers.Default) { prepareStartup(loaded.state) }
                val saved = prepared.saved
                // Only repair the snapshot we loaded. A concurrent offline edit must win.
                if (prepared.changed) {
                    val committed = stateRepo.repairOnStartup(
                        expected = loaded.state, repairedLight = saved,
                        repairedCatalog = saved.remoteTracksCache.takeUnless { it === loaded.state.remoteTracksCache }
                    )
                    if (!committed) {
                        val failure = stateRepo.failure.value
                        if (failure != null) enterReadOnly(failure, loaded.state.playlists)
                        else initializeAppAndPlayer() // A background download updated the offline keys.
                        return@launch
                    }
                }
                stateRepo.failure.value?.let {
                    enterReadOnly(it, loaded.state.playlists)
                    return@launch
                }
                AudioCacheHolder.configureCacheLimit(saved.offlineCacheLimit)
                RemoteAuthRegistry.updateServers(saved.remoteServers)

                HardwareEqualizerManager.configureSavedSettings(
                    enabled = saved.eqEnabled,
                    presetIndex = saved.eqPresetIndex,
                    bandLevelsMb = saved.eqBandLevelsMb,
                    bassBoostEnabled = saved.bassBoostEnabled,
                    bassBoostStrength = saved.bassBoostStrength
                )
                PlaybackServiceBridge.setStereoBalance(saved.stereoBalance)

                val initialPos = saved.lastPositionMs.coerceAtLeast(0L)
                val initialDuration = prepared.initialQueue.currentTrack?.durationMs ?: 0L

                _playbackProgress.value = PlaybackProgressState(
                    positionMs = initialPos,
                    durationMs = initialDuration,
                    networkBytesPerSec = 0L
                )

                // Publish restored library immediately so LaunchSplash fades out smoothly into the populated Discovery feed
                _uiState.update {
                    it.copy(
                        isInitializing = false,
                        storageFailure = null,
                        hasLocalPermission = LocalMusicScanner.hasAudioPermission(app),
                        remoteServers = saved.remoteServers,
                        remoteTracks = saved.remoteTracksCache,
                        importedTracks = prepared.library.imported,
                        catalog = prepared.library.catalog,
                        searchResults = prepared.library.catalog.tracks,
                        recentTrackKeys = saved.recentTrackKeys,
                        favoriteTracks = prepared.favorites,
                        recentTracks = saved.recentTrackKeys.mapNotNull(prepared.library.catalog::get),
                        dailyPicks = prepared.dailyPicks,
                        queueState = prepared.initialQueue,
                        playbackSpeed = saved.playbackSpeed.coerceIn(0.5f, 2.0f),
                        favoriteKeys = saved.favoriteKeys,
                        playlists = saved.playlists,
                        localMinDurationMs = saved.localMinDurationMs,
                        excludedFolders = saved.excludedFolders,
                        cachedTrackKeys = emptySet(),
                        playbackQuality = saved.playbackQuality,
                        offlineCacheQuality = saved.offlineCacheQuality,
                        offlineCacheLimit = saved.offlineCacheLimit,
                        cloudPortalConfig = saved.cloudPortalConfig,
                        automaticUpdateChecks = BuildConfig.IN_APP_UPDATES && saved.automaticUpdateChecks,
                        stereoBalance = saved.stereoBalance.coerceIn(-1f, 1f),
                        isOnWifi = NetworkQualityDetector.isOnUnmeteredWifi(app)
                    )
                }

                observeServiceBridges()
                checkForAppUpdate(manual = false)
                launch {
                    val failure = stateRepo.failure.filterNotNull().first()
                    enterReadOnly(failure, stateRepo.committedLight.playlists)
                }

                prepared.initialQueue.currentTrack?.let { loadLyricsFor(it) }

                // Warm SimpleCache & in-memory cache key snapshot on IO BEFORE binding VinylPlaybackService
                // so Service.onCreate() and syncQueueToController() never contend or block on the main thread.
                launch {
                    AudioCacheHolder.warmAndRefreshCompleteCacheKeyMap(app)
                    connectMediaController()
                }

                // Account validation has finished. Network reads need not wait for disk cleanup.
                syncRestoredServers()
                // Keep local storage scans off the first frame.
                launch startupTasks@{
                    delay(1_250L)
                    if (!storageReady) return@startupTasks
                    if (BuildConfig.IN_APP_UPDATES) app.updates.clearStale()
                    stateRepo.withVerifiedOfflineKeys { keys ->
                        if (keys.isNotEmpty() && !OfflineDownloadManager.progress.value.active) {
                            val archived = stateRepo.committedLight.detachedLibraries.flatMap { it.explicitOfflineTrackKeys }
                            AudioCacheHolder.purgeUnrequestedAudioCache(app, keys + archived)
                        }
                    }
                    if (!storageReady) return@startupTasks
                    refreshCacheStats()

                    if (LocalMusicScanner.hasAudioPermission(app)) {
                        scanLocalLibrary(showFeedback = false)
                    }
                    if (_uiState.value.managedCloudServer?.enabled == true) {
                        refreshCloudPortalConfig(silent = true)
                    }
                }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                enterReadOnly(StorageStatus.UNAVAILABLE, stateRepo.committedLight.playlists)
            }
        }
    }

    private fun connectMediaController() {
        if (connectingController || mediaController != null || !storageReady) return
        connectingController = true
        viewModelScope.launch {
            try {
                attachMediaController()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mediaController?.release()
                mediaController = null
                _uiState.update { it.copy(isBuffering = false, bannerMessage = "播放器连接失败，请点播放重试") }
            } finally {
                connectingController = false
            }
        }
    }

    private suspend fun attachMediaController() {
        val token = SessionToken(app, ComponentName(app, VinylPlaybackService::class.java))
        val controller = MediaController.Builder(app, token)
            .setListener(object : MediaController.Listener {
                override fun onDisconnected(controller: MediaController) {
                    if (controller !== mediaController) return
                    mediaController = null
                    progressJob?.cancel()
                    _uiState.update { it.copy(isPlaying = false, isBuffering = false) }
                }
            }).buildAsync().await()
        if (!storageReady) {
            controller.release()
            return
        }
        mediaController = controller
        controller.addListener(controllerListener)

        val liveQueue = _uiState.value.queueState
        if (libraryWork.revision != 0L &&
            !queueEngine.containsTimeline(liveQueue, controller.mediaItemCount) { controller.getMediaItemAt(it).mediaId }
        ) {
            controller.pause()
            controller.stop()
            controller.clearMediaItems()
        }
        val intent = controllerIntent.take(liveQueue.currentTrack?.stableKey)
        val resumeExisting = intent?.resumeOnly == true && controller.currentMediaItem?.mediaId == intent.key
        if (!liveQueue.isEmpty && (controller.mediaItemCount == 0 || intent != null && !resumeExisting)) {
            syncQueueToController(liveQueue, _playbackProgress.value.positionMs, intent?.play == true)
            controller.setPlaybackParameters(PlaybackParameters(_uiState.value.playbackSpeed))
        } else if (controller.mediaItemCount > 0) {
            queueOnWifi = NetworkQualityDetector.isOnUnmeteredWifi(app)
            syncStateFromRunningController(controller)
            controller.playerError?.let(controllerListener::onPlayerError)
            if (intent != null) {
                if (!intent.play) controller.pause()
                else _uiState.value.currentTrack?.let(::resumeIfCurrent)
            }
        }
        startProgressTicker(controller)
    }

    private fun syncStateFromRunningController(controller: MediaController) {
        val mediaId = controller.currentMediaItem?.mediaId
        val queue = _uiState.value.queueState
        val matchedIndex = if (mediaId != null) {
            queue.tracks.indexOfFirst { it.stableKey == mediaId }
        } else {
            -1
        }
        val matched = if (matchedIndex >= 0) queueEngine.playAt(queue, matchedIndex) else queue
        val updatedQueue = controllerOrder(matched, controller)
        val offsetMs = extractMediaItemTimeOffsetMs(controller.currentMediaItem)
        transcodeSeekOffsetMs = offsetMs
        val trackDur = updatedQueue.currentTrack?.durationMs ?: 0L
        val dur = playbackDurationMs(offsetMs, trackDur) { controller.duration }
        val pos = playbackPositionMs(offsetMs, controller.currentPosition, dur)

        _playbackProgress.update {
            it.copy(positionMs = pos, durationMs = dur)
        }
        _uiState.update {
            it.copy(
                queueState = updatedQueue,
                isPlaying = controller.isPlaying,
                isBuffering = controller.playbackState == Player.STATE_BUFFERING,
                playbackSpeed = controller.playbackParameters.speed.coerceIn(0.5f, 2.0f),
                playbackError = null
            )
        }
        updatedQueue.currentTrack?.let { loadLyricsFor(it) }
    }

    private fun startProgressTicker(controller: Player) {
        if (controller !== mediaController) return
        val paused = !controller.isPlaying && controller.playbackState == Player.STATE_READY
        if (paused) progressJob?.cancel() else if (progressJob?.isActive == true) return
        progressJob = viewModelScope.launch {
            // A pause can expose an estimated position until the service replies.
            if (paused) delay(250L)
            val speed = BufferingSpeed()
            while (isActive && controller === mediaController) {
                val track = _uiState.value.currentTrack
                val offset = transcodeSeekOffsetMs
                val raw = controller.currentPosition
                val duration = playbackDurationMs(offset, track?.durationMs ?: 0L) { controller.duration }
                val pos = playbackPositionMs(offset, raw, duration)
                val buffering = controller.playbackState == Player.STATE_BUFFERING
                val bps = speed.sample(android.os.SystemClock.elapsedRealtime(),
                    if (buffering) PlaybackServiceBridge.networkBytes else null)
                val ahead = if (buffering) (controller.bufferedPosition - raw).coerceAtLeast(0L) else 0L
                _playbackProgress.update {
                    if (it.positionMs == pos && it.durationMs == duration && it.networkBytesPerSec == bps &&
                        it.bufferedMs == ahead
                    ) it else PlaybackProgressState(pos, duration, bps, ahead)
                }
                if (_uiState.value.isBuffering != buffering) _uiState.update { it.copy(isBuffering = buffering) }
                if (!controller.isPlaying && !buffering) {
                    // Save the final sample, including a notification seek while the player is paused.
                    if (!isInternalMediaSync && controller.playbackState == Player.STATE_READY &&
                        track != null && controller.currentMediaItem?.mediaId == track.stableKey
                    ) persistPlaybackContextAsync()
                    break
                }
                if (controller.isPlaying && kotlin.math.abs(pos - lastSavedPosMs) >= 5_000L) {
                    lastSavedPosMs = pos
                    persistPlaybackContextAsync(progressOnly = true)
                }
                delay(250L)
            }
        }
    }

    // ==================== Remote Servers (Navidrome / Subsonic & WebDAV) ====================

    private fun canUseLibrary(server: RemoteServerConfig): Boolean =
        if (server.type == RemoteServerType.WEBDAV) runCatching { WebDavScope(server) }.isSuccess
        else LibraryTransport.allowed(server)

    private fun trackAvailable(track: Track) = storageReady &&
        AccountIsolation.isAvailable(track, _uiState.value.remoteServers)

    private fun Track.isLibraryTrack() =
        sourceType == TrackSourceType.NAVIDROME_SUBSONIC || sourceType == TrackSourceType.WEBDAV

    fun saveRemoteServer(
        config: RemoteServerConfig,
        autoSync: Boolean = true,
        customBannerMessage: String? = null,
        onSaved: () -> Unit = {}
    ) {
        if (!storageReady || (config.enabled && !canUseLibrary(config))) return
        val previous = _uiState.value.remoteServers.singleOrNull { it.id == config.id }
        val token = accountRequests.nextToken()
        credentialJob?.cancel()
        credentialJob = viewModelScope.launch {
            val verified = if (config.enabled) RemoteLibraryClient.testConnection(config, editorProbe = true) else null
            if (!accountRequests.isCurrent(token)) return@launch
            if (verified != null && !verified.ok) {
                _uiState.update { it.copy(bannerMessage = "验证失败，原曲库未变更：${verified.detail}") }
                return@launch
            }
            val updated = changeLibrary(
                AccountChange(previous, config, verified = config.enabled),
                customBannerMessage ?: "已保存服务器「${config.name}」"
            ) ?: return@launch
            onSaved()
            if (autoSync && verified != null) startSync(updated, verified = verified)
        }
    }

    fun dismissLaunchSplash() {
        _uiState.update { if (it.showLaunchSplash) it.copy(showLaunchSplash = false) else it }
        checkForAppUpdate(manual = false)
    }

    fun deleteRemoteServer(serverId: String) {
        if (!storageReady) return
        val previous = _uiState.value.remoteServers.singleOrNull { it.id == serverId } ?: return
        accountRequests.invalidate()
        credentialJob?.cancel()
        viewModelScope.launch {
            changeLibrary(AccountChange(previous, null, verified = false), "已移除曲库，原账号的下载文件已隔离保留")
        }
    }

    /** Drain work that captured the old library before the single durable account + catalog commit. */
    private suspend fun changeLibrary(change: AccountChange, message: String): RemoteServerConfig? {
        if (!storageReady) return null
        val before = _uiState.value
        val old = change.previous
        if (old != null && old !in before.remoteServers) return null
        val restart = activeSyncServerIds.filterNot { it == old?.id }
        val restartFull = fullSyncRequests.toSet()
        val affected = old != null && before.queueState.tracks.any { AccountIsolation.belongsTo(it, old.id) }
        val wasCurrent = old != null && before.currentTrack?.let { AccountIsolation.belongsTo(it, old.id) } == true
        val position = currentEffectivePositionMs()
        val wasPlaying = mediaController?.playWhenReady == true
        _uiState.update { it.copy(accountChanging = true) }
        try {
            if (credentialJob != currentCoroutineContext().job) {
                accountRequests.invalidate()
                credentialJob?.cancel()
            }
            controllerIntent.clear()
            queuePreparation?.cancel()
            remoteSyncGuards.values.forEach { it.invalidate() }
            lyricGuard.invalidate()
            recentLyrics.clear()
            playbackNetwork.select(null)
            searchRunner.cancel { }
            if (affected) {
                isInternalMediaSync = true
                val controller = mediaController
                if (controller != null && wasCurrent) {
                    controller.pause()
                    controller.stop()
                    controller.clearMediaItems()
                } else if (controller != null) {
                    val retired = before.queueState.tracks.filter { AccountIsolation.belongsTo(it, old.id) }
                        .mapTo(hashSetOf()) { it.stableKey }
                    for (i in controller.mediaItemCount - 1 downTo 0) {
                        if (controller.getMediaItemAt(i).mediaId in retired) controller.removeMediaItem(i)
                    }
                }
            }
            libraryWork.stop()
            activeSyncServerIds.clear()
            fullSyncRequests.clear()
            if (old != null) {
                catalogPoll.remove(old.id)
                RemoteAuthRegistry.updateServers(before.remoteServers.filterNot { it.id == old.id })
                OfflineDownloadManager.detachServer(app, old.id)
            }
            val saved = stateRepo.changeAccount(change)
            if (saved == null) {
                if (stateRepo.failure.value == null) {
                    RemoteAuthRegistry.updateServers(before.remoteServers)
                    if (affected) syncQueueToController(before.queueState, position, wasPlaying)
                    _uiState.update { it.copy(bannerMessage = "曲库状态已变化，请重新核对后再试") }
                }
                return null
            }

            RemoteAuthRegistry.updateServers(saved.remoteServers)
            val restored = if (change.candidate == null) null
                else saved.remoteServers.firstOrNull { it.id == old?.id } ?: saved.remoteServers.first()
            val queue = if (!affected) before.queueState else {
                val catalog = saved.remoteTracksCache.associateBy { it.stableKey }
                val survivors = before.queueState.tracks.mapNotNull { track ->
                    when {
                        !AccountIsolation.isAvailable(track, saved.remoteServers) -> null
                        track.remoteServerId == old.id -> catalog[track.stableKey]
                        else -> track
                    }
                }
                val current = before.currentTrack?.stableKey
                val index = survivors.indexOfFirst { it.stableKey == current }.takeIf { it >= 0 }
                    ?: survivors.indexOfFirst { it.stableKey == saved.currentTrackKey }.coerceAtLeast(0)
                queueEngine.setQueue(survivors, index, before.queueState.mode)
            }
            val keptCurrent = queue.currentTrack?.stableKey == before.currentTrack?.stableKey
            val newPosition = if (keptCurrent) position else 0L
            dailyPickKeys = emptyList()
            if (wasCurrent) {
                lastSavedPosMs = newPosition
                transcodeSeekOffsetMs = 0L
                _playbackProgress.value = PlaybackProgressState(positionMs = newPosition,
                    durationMs = queue.currentTrack?.durationMs ?: 0L)
            }
            _uiState.update {
                it.copy(
                    queueState = queue, remoteServers = saved.remoteServers, recentTrackKeys = saved.recentTrackKeys,
                    serverStatuses = if (old == null) it.serverStatuses else it.serverStatuses - old.id,
                    syncingServerIds = emptySet(), checkingServerIds = emptySet(), isSearching = false, searchQuery = "",
                    playbackError = if (wasCurrent) null else it.playbackError,
                    isPlaying = if (wasCurrent) false else it.isPlaying,
                    currentLyrics = if (wasCurrent) ParsedLyrics() else it.currentLyrics,
                    isLoadingLyrics = false
                )
            }
            libraryUpdates.publish { latest ->
                rebuildCombinedLibrary(
                    latest, newRemoteTracks = saved.remoteTracksCache, newPlaylists = saved.playlists,
                    newFavoriteKeys = saved.favoriteKeys, message = message
                )
            }
            if (affected && !queue.isEmpty) {
                if (wasCurrent) syncQueueToController(queue, newPosition, keptCurrent && wasPlaying)
                else updateControllerQueuePreservingCurrent(queue, refreshUrls = true)
            }
            return restored
        } finally {
            isInternalMediaSync = false
            libraryWork.resume()
            _uiState.update { it.copy(accountChanging = false) }
            if (storageReady) {
                connectMediaController()
                if (before.isScanningLocal) scanLocalLibrary(showFeedback = false)
                if (isAppInForeground) onAppForegroundChanged(true, probeOnResume = false)
                if (wasCurrent || before.isLoadingLyrics) _uiState.value.currentTrack?.let { loadLyricsFor(it) }
                restart.forEach { syncRemoteServer(it, silent = it !in before.syncingServerIds, forceFull = it in restartFull) }
                if (affected) persistPlaybackContextAsync()
            }
        }
    }

    // The editor tests unsaved values separately. A list probe can only use a current saved account.
    fun checkServer(id: String, manual: Boolean) {
        val state = _uiState.value
        val server = state.remoteServers.singleOrNull { it.id == id } ?: return
        if (!storageReady || libraryWork.paused || !canUseLibrary(server) || id in activeSyncServerIds ||
            !shouldCheckServer(server, state.serverStatuses[id], id in state.checkingServerIds, manual)
        ) return
        val generation = state.connectionGeneration
        val revision = libraryWork.revision
        _uiState.update { it.copy(checkingServerIds = it.checkingServerIds + id) }
        val job = libraryWork.launch {
            try {
                val result = probeSlots.withPermit {
                    if (id in activeSyncServerIds) return@launch
                    withTimeoutOrNull(if (manual) 20_000L else 8_000L) {
                        RemoteLibraryClient.testConnection(server, lightweight = !manual)
                    } ?: ServerConnectionTestResult(false, 0L, "连接超时", "请检查网络后重试")
                }
                if (storageReady && libraryWork.revision == revision && id !in activeSyncServerIds) {
                    _uiState.update { latest ->
                        if (generation == latest.connectionGeneration && server in latest.remoteServers) {
                            latest.copy(serverStatuses = latest.serverStatuses + (id to result))
                        } else latest
                    }
                }
            } finally {
                if (generation == _uiState.value.connectionGeneration) {
                    probeJobs.remove(id)
                    if (id !in activeSyncServerIds) {
                        _uiState.update { it.copy(checkingServerIds = it.checkingServerIds - id) }
                    }
                }
            }
        }
        if (job.isActive) probeJobs[id] = job
    }

    fun testRemoteServer(config: RemoteServerConfig, onResult: (ServerConnectionTestResult) -> Unit) {
        libraryWork.launch {
            val unsaved = _uiState.value.remoteServers.none { it == config }
            val res = RemoteLibraryClient.testConnection(config, editorProbe = unsaved)
            if (!unsaved && config in _uiState.value.remoteServers) {
                _uiState.update { it.copy(serverStatuses = it.serverStatuses + (config.id to res)) }
            }
            onResult(res)
        }
    }

    fun syncAllRemoteServers() {
        val enabledServers = _uiState.value.remoteServers.filter { it.enabled }
        if (enabledServers.isEmpty()) {
            _uiState.update { it.copy(bannerMessage = "尚未配置远程曲库服务器") }
            return
        }
        enabledServers.forEach { syncRemoteServer(it.id) }
    }

    private fun syncRestoredServers() {
        val enabledServers = _uiState.value.remoteServers.filter { it.enabled }
        if (enabledServers.isEmpty()) return
        val now = System.currentTimeMillis()
        lastForegroundProbeAtMs = now
        lastStarredPollAtMs = now
        if (enabledServers.any { it.type == RemoteServerType.WEBDAV }) {
            lastWebDavPollAtMs = now
        }
        enabledServers.forEach { syncRemoteServer(it.id, silent = true) }
    }

    /**
     * Event-driven, completely silent foreground change detector:
     * - Probes `getScanStatus.view` (~150 bytes) on foreground resume (>= 30s cooldown) and network recovery.
     * - Idles at 3 minutes while in foreground, automatically speeding up to 10s only while Navidrome reports
     *   `scanning == true`, and backing off exponentially (6m -> 10m) on consecutive network errors.
     * - Cancels immediately when backgrounded (zero background battery/network drain) and never shows toasts.
     */
    fun onAppForegroundChanged(inForeground: Boolean, probeOnResume: Boolean = true) {
        isAppInForeground = inForeground
        if (!inForeground || !storageReady) {
            foregroundSyncJob?.cancel()
            foregroundSyncJob = null
            return
        }

        checkForAppUpdate(manual = false)

        foregroundSyncJob?.cancel()
        foregroundSyncJob = libraryWork.launch {
            var anyScanning = false
            if (probeOnResume && !_uiState.value.showLaunchSplash &&
                (System.currentTimeMillis() - lastForegroundProbeAtMs) >= FOREGROUND_RESUME_PROBE_COOLDOWN_MS
            ) {
                anyScanning = pollRemoteServersLightweight(forceStarred = true)
            }
            while (isActive) {
                val delayMs = SubsonicProtocol.nextForegroundPollDelayMs(anyScanning, consecutiveProbeFailures)
                delay(delayMs)
                if (storageReady) {
                    anyScanning = pollRemoteServersLightweight(forceStarred = false)
                }
            }
        }
    }

    private suspend fun pollRemoteServersLightweight(forceStarred: Boolean): Boolean {
        val state = _uiState.value
        val enabledServers = state.remoteServers.filter { it.enabled }
        if (enabledServers.isEmpty()) return false

        val now = System.currentTimeMillis()
        lastForegroundProbeAtMs = now

        val starredDue = forceStarred || (now - lastStarredPollAtMs) >= STARRED_POLL_INTERVAL_MS
        val webDavDue = (now - lastWebDavPollAtMs) >= WEBDAV_FOREGROUND_POLL_MS
        var polledStarred = false
        var polledWebDav = false
        var anyScanning = false
        var navidromeAttempted = false
        var navidromeSucceeded = false

        for (server in enabledServers) {
            if (server.id in activeSyncServerIds) continue
            when (server.type) {
                RemoteServerType.NAVIDROME_SUBSONIC -> {
                    navidromeAttempted = true
                    // A full sync started after this probe takes precedence, even if it already finished.
                    val probeGuard = remoteSyncGuards.getOrPut(server.id) { RequestSequenceGuard() }
                    val probe = probeGuard.nextToken()
                    val scanStatus = try {
                        RemoteLibraryClient.fetchNavidromeScanStatus(server)
                    } catch (_: CatalogHttpException) {
                        continue
                    }
                    if (!probeGuard.isCurrent(probe)) continue
                    if (scanStatus != null) {
                        navidromeSucceeded = true
                        if (scanStatus.scanning) {
                            anyScanning = true
                            continue
                        }
                    }
                    if (catalogPoll.shouldSync(server.id, scanStatus?.catalogVersionKey, android.os.SystemClock.elapsedRealtime())) {
                        syncRemoteServer(server.id, silent = true)
                        continue
                    }
                    flushFavorites(server)

                    val withinFavoriteGrace = (System.currentTimeMillis() - lastLocalFavoriteEditAtMs) < LOCAL_FAVORITE_GRACE_MS
                    if (starredDue && !withinFavoriteGrace) {
                        val edit = favoriteRevision
                        polledStarred = true
                        val starredIds = RemoteLibraryClient.fetchNavidromeStarredIds(server)
                        if (starredIds != null) {
                            libraryUpdates.publish({
                                storageReady && probeGuard.isCurrent(probe) && edit == favoriteRevision
                            }) {
                                mutateAndSaveLightState { state ->
                                    state.mergeFavorites(server.id, starredIds)
                                }
                                if (edit == favoriteRevision) publishServerFavorites()
                            }
                        }
                    }
                }

                RemoteServerType.WEBDAV -> {
                    if (webDavDue) {
                        polledWebDav = true
                        syncRemoteServer(server.id, silent = true)
                    }
                }
            }
        }

        if (navidromeAttempted) {
            consecutiveProbeFailures = if (navidromeSucceeded) 0 else (consecutiveProbeFailures + 1).coerceAtMost(8)
        }
        if (polledStarred) lastStarredPollAtMs = now
        if (polledWebDav) lastWebDavPollAtMs = now
        return anyScanning
    }

    fun syncRemoteServer(serverId: String, silent: Boolean = false, forceFull: Boolean = false) {
        val server = _uiState.value.remoteServers.singleOrNull { it.id == serverId } ?: return
        startSync(server, silent, forceFull)
    }

    // A verified result is passed only by the account change that just committed this exact server.
    private fun startSync(
        server: RemoteServerConfig, silent: Boolean = false, forceFull: Boolean = false,
        verified: ServerConnectionTestResult? = null
    ) {
        val serverId = server.id
        if (!storageReady || !server.enabled || !canUseLibrary(server) ||
            (verified != null && server !in _uiState.value.remoteServers)
        ) return
        // A manual tap during an automatic scan makes its outcome visible without racing a second scan.
        if (!silent) _uiState.update { it.copy(syncingServerIds = it.syncingServerIds + serverId) }
        if (forceFull) fullSyncRequests.add(serverId)
        if (!activeSyncServerIds.add(serverId)) return
        val started = android.os.SystemClock.elapsedRealtime()
        probeJobs[serverId]?.cancel()
        _uiState.update { it.copy(checkingServerIds = it.checkingServerIds + serverId) }
        val guard = remoteSyncGuards.getOrPut(serverId) { RequestSequenceGuard() }
        val token = guard.nextToken()
        val revision = libraryWork.revision
        fun current() = guard.isCurrent(token) && storageReady && libraryWork.revision == revision
        fun incomplete(reason: String) {
            if (!current()) return
            val detail = "$reason，已保留原曲库"
            catalogPoll.failed(serverId, android.os.SystemClock.elapsedRealtime())
            _uiState.update { state ->
                state.copy(
                    serverStatuses = state.serverStatuses + (serverId to ServerConnectionTestResult(
                        false, 0L, "同步未完成 · $reason", detail
                    )),
                    bannerMessage = if (serverId in state.syncingServerIds) "「${server.name}」$detail" else state.bannerMessage
                )
            }
        }

        libraryWork.launch {
            var pending: CatalogTicket? = null
            var reused = false
            try {
                val ticket = stateRepo.beginCatalogSync(server)
                    ?: return@launch incomplete("连接已变化，请重试")
                pending = ticket
                if (!current()) return@launch
                val onWifi = NetworkQualityDetector.isOnUnmeteredWifi(app)
                _uiState.update { it.copy(isOnWifi = onWifi) }
                val navidrome = server.type == RemoteServerType.NAVIDROME_SUBSONIC
                val connection = async(Dispatchers.IO) { verified ?: RemoteLibraryClient.testConnection(server) }
                // A busy first frame should not delay the next read. Never start it after a failed login.
                val scan = if (navidrome) async(Dispatchers.IO) {
                    if (connection.await().ok) runCatching { RemoteLibraryClient.fetchNavidromeScanStatus(server) } else null
                } else null
                val test = connection.await()
                if (!current()) return@launch
                // Show the verified connection immediately, even during a long paginated sync.
                _uiState.update { it.copy(
                    serverStatuses = it.serverStatuses + (serverId to test),
                    checkingServerIds = it.checkingServerIds - serverId
                ) }
                if (!test.ok) {
                    incomplete(test.summary)
                    return@launch
                }

                val before = scan?.await()?.getOrThrow()
                if (before?.scanning == true) {
                    incomplete("服务器正在扫描，请稍后重试")
                    return@launch
                }
                if (before?.scanFailed == true) {
                    incomplete("服务器上次扫描失败，请检查曲库")
                    return@launch
                }
                if (!current()) return@launch
                val cached = if (before != null && serverId !in fullSyncRequests) {
                    stateRepo.reusableCatalog(ticket, before)
                } else null
                if (!current()) return@launch
                reused = cached != null && serverId !in fullSyncRequests
                val fetched = if (reused) requireNotNull(cached) else RemoteLibraryClient.syncServerTracks(
                    server, expectedTrackCount = before?.count
                )
                if (!current()) return@launch
                val after = when {
                    reused -> before
                    fetched is CatalogResult.Complete && navidrome -> RemoteLibraryClient.fetchNavidromeScanStatus(server)
                    else -> null
                }
                val checked = if (reused) fetched else fetched.checkScanWindow(before, after)
                when (checked) {
                    is CatalogResult.Failed -> return@launch incomplete(checked.reason)
                    is CatalogResult.Partial -> return@launch incomplete(checked.reason)
                    is CatalogResult.Complete -> Unit
                }
                if (navidrome) flushFavorites(server)
                val favoriteEdit = favoriteRevision
                val stars = if (navidrome && System.currentTimeMillis() - lastLocalFavoriteEditAtMs >= LOCAL_FAVORITE_GRACE_MS) {
                    RemoteLibraryClient.fetchNavidromeStarredIds(server)
                } else null

                // Fetches run concurrently. Commit only this server, then publish against the latest
                // local scan and playlists before another completed snapshot can enter this section.
                libraryUpdates.publish(::current) { latest ->
                    val manual = serverId in latest.syncingServerIds
                    val acceptedStars = stars?.takeIf { favoriteEdit == favoriteRevision }
                    val saved = stateRepo.commitCatalog(ticket, checked, acceptedStars)
                    pending = null
                    if (!current()) return@publish
                    if (saved == null) {
                        incomplete("连接或曲目归属已变化，请重试")
                        return@publish
                    }
                    if (acceptedStars != null && favoriteEdit == favoriteRevision) {
                        lastStarredPollAtMs = System.currentTimeMillis()
                        publishServerFavorites()
                    }
                    if (saved.remoteTracksCache !== latest.remoteTracks) {
                        rebuildCombinedLibrary(latest, newRemoteTracks = saved.remoteTracksCache)
                        val refreshed = _uiState.value
                        if (refreshed.currentTrack?.remoteServerId == serverId && refreshed.currentLyrics.isEmpty) {
                            retryLyrics()
                        }
                    }
                    if (!current()) return@publish
                    catalogPoll.committed(serverId, after?.catalogVersionKey)
                    if (after != null) {
                        consecutiveProbeFailures = 0
                    }
                    val message = if (manual && !(reused && serverId in fullSyncRequests)) {
                        val hearts = acceptedStars?.takeIf { it.isNotEmpty() }?.let { " · ${it.size} 首红心" }.orEmpty()
                        val action = if (reused) "曲库未变化" else "已同步「${server.name}」"
                        val seconds = (android.os.SystemClock.elapsedRealtime() - started) / 1000.0
                        "$action · ${checked.tracks.size} 首$hearts · ${"%.1f".format(seconds)} 秒"
                    } else null
                    _uiState.update { state ->
                        state.copy(
                            serverStatuses = state.serverStatuses + (serverId to test),
                            bannerMessage = message ?: state.bannerMessage
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: CatalogHttpException) {
                incomplete("曲库网关不可用（HTTP ${error.code}）")
            } catch (_: Exception) {
                incomplete("请检查网络或服务器响应后重试")
            } finally {
                pending?.let { stateRepo.finishCatalogSync(it) }
                if (guard.isCurrent(token)) {
                    activeSyncServerIds.remove(serverId)
                    // A full request may arrive while an automatic cache hit is refreshing favorites.
                    val rerun = fullSyncRequests.remove(serverId) && reused && current()
                    _uiState.update { it.copy(
                        syncingServerIds = it.syncingServerIds - serverId,
                        checkingServerIds = it.checkingServerIds - serverId
                    ) }
                    if (rerun) syncRemoteServer(serverId, forceFull = true)
                }
            }
        }
    }

    private suspend fun flushFavorites(server: RemoteServerConfig): Boolean = favoriteDelivery.flush(
        server, { stateRepo.committedLight }, RemoteLibraryClient::syncFavoriteToServer
    ) { key, added ->
        libraryUpdates.publish({ storageReady }) {
            favoriteRevision++
            mutateAndSaveLightState { it.ackFavorite(key, added) }
        }
    }

    private fun publishServerFavorites() {
        val keys = stateRepo.committedLight.favoriteKeys
        _uiState.update { state ->
            if (keys == state.favoriteKeys) state
            else state.copy(favoriteKeys = keys, favoriteTracks = state.catalog.tracksForKeys(keys))
        }
    }

    fun preCacheTracksOffline(label: String, tracks: List<Track>) {
        if (!storageReady) return
        if (_uiState.value.isClearingCache) {
            _uiState.update { it.copy(bannerMessage = "正在清理缓存，请稍后再下载") }
            return
        }
        if (_uiState.value.preCacheProgress.active) {
            _uiState.update { it.copy(bannerMessage = "可在「我的 → 下载」查看进度或取消任务") }
            return
        }
        val remoteOnly = tracks.filter { it.isRemoteStream && trackAvailable(it) }.distinctBy { it.stableKey }
        if (remoteOnly.isEmpty()) {
            _uiState.update { it.copy(bannerMessage = "当前曲目为本地文件，无需下载") }
            return
        }
        val state = _uiState.value
        val started = OfflineDownloadManager.enqueue(
            context = app,
            label = label,
            tracks = remoteOnly,
            servers = state.remoteServers,
            offlineQuality = state.offlineCacheQuality
        )
        if (!started) {
            val message = if (OfflineDownloadManager.progress.value.active) "已有任务正在进行" else "下载服务未启动，请稍后重试"
            _uiState.update { it.copy(bannerMessage = message) }
            return
        }
        val onWifi = NetworkQualityDetector.isOnUnmeteredWifi(app)
        _uiState.update {
            it.copy(
                isOnWifi = onWifi,
                bannerMessage = "已加入下载队列「$label」（${remoteOnly.size} 首）"
            )
        }
    }

    fun cancelPreCache() {
        if (!_uiState.value.preCacheProgress.active) return
        OfflineDownloadManager.cancel(app)
    }

    fun setOfflineCacheQuality(policy: CellularBitratePolicy) {
        if (_uiState.value.offlineCacheQuality == policy) return
        val label = if (policy == CellularBitratePolicy.RAW_LOSSLESS) "原始音质" else "${policy.bitrateKbps} kbps"
        viewModelScope.launch {
            mutateAndSaveLightState { it.copy(offlineCacheQuality = policy) }
            _uiState.update {
                it.copy(offlineCacheQuality = policy, bannerMessage = "下载音质已设为：$label")
            }
        }
    }

    fun setOfflineCacheLimit(policy: OfflineCacheLimitPolicy) {
        if (_uiState.value.offlineCacheLimit == policy) return
        viewModelScope.launch {
            mutateAndSaveLightState { it.copy(offlineCacheLimit = policy) }
            AudioCacheHolder.configureCacheLimit(policy)
            _uiState.update {
                it.copy(offlineCacheLimit = policy, bannerMessage = "缓存容量上限已设为：${policy.label}")
            }
        }
    }

    fun refreshDailyPicks() = refreshPicks(force = true)

    fun ensureDailyPicksForToday() = refreshPicks(force = false)

    private fun refreshPicks(force: Boolean) {
        if (!storageReady) return
        libraryWork.launch {
            libraryUpdates.publish({ storageReady }) { latest ->
                if (latest.allTracks.isEmpty()) return@publish
                if (!force && dailyPickDaySeed == LocalDate.now().toEpochDay() && latest.dailyPicks.isNotEmpty()) {
                    return@publish
                }
                val picks = withContext(Dispatchers.Default) {
                    resolveOrBuildDailyPicks(
                        catalog = latest.catalog,
                        recentKeys = latest.recentTrackKeys, favoriteKeys = latest.favoriteKeys,
                        playlists = latest.playlists, forceRefresh = force
                    )
                }
                _uiState.update { it.copy(dailyPicks = picks) }
            }
        }
    }

    fun removeOfflineCacheTrack(track: Track) = removeDownloadedTracks(setOf(track.stableKey))

    fun removeDownloadedTracks(trackKeys: Set<String>) {
        if (!storageReady || trackKeys.isEmpty()) return
        val requested = trackKeys.toSet()
        libraryWork.launch {
            libraryUpdates.publish({ storageReady }) { state ->
                if (state.isClearingCache) {
                    _uiState.update { it.copy(bannerMessage = "正在清理缓存，请稍后再试") }
                    return@publish
                }
                // Block new downloads through preCacheTracksOffline until files and state agree.
                _uiState.update { it.copy(isClearingCache = true) }
                try {
                    val protected = OfflineDownloadManager.busyTrackKeys().toMutableSet()
                    mediaController?.takeIf { it.playWhenReady || it.isPlaying }
                        ?.currentMediaItem?.mediaId?.let(protected::add)
                    if (state.isPlaying || state.isBuffering) state.currentTrack?.stableKey?.let(protected::add)
                    var selected = emptySet<String>()
                    mutateAndSaveLightState { latest ->
                        selected = removableDownloads(
                            requested, state.cachedTrackKeys, latest.explicitOfflineTrackKeys,
                            AudioCacheHolder.getCachedCompleteKeyMap().keys, protected, state.catalog::get
                        ) { WebDavMediaRoute.canAccess(it, latest.remoteServers) }
                        if (selected.isEmpty()) latest
                        else latest.copy(explicitOfflineTrackKeys = latest.explicitOfflineTrackKeys - selected)
                    }
                    if (selected.isEmpty()) {
                        _uiState.update { it.copy(bannerMessage = downloadRemovalMessage(requested.size, 0, 0)) }
                        return@publish
                    }

                    // Only touch files after a durable commit. Keep failed, still playable copies visible.
                    val skipped = mutableSetOf<String>()
                    val failed = AudioCacheHolder.removeCachedTracks(app, selected) { key ->
                        // Playback may advance while a large selection is being deleted on IO.
                        val live = _uiState.value
                        val busy = (live.isPlaying || live.isBuffering) && live.currentTrack?.stableKey == key
                        if (busy) skipped.add(key)
                        busy || key in skipped
                    }
                    if (failed.isNotEmpty() || skipped.isNotEmpty()) {
                        val retained = (failed + skipped).intersect(AudioCacheHolder.getCachedCompleteKeyMap().keys)
                        if (retained.isNotEmpty()) mutateAndSaveLightState { latest ->
                            latest.copy(explicitOfflineTrackKeys = latest.explicitOfflineTrackKeys + retained)
                        }
                    }
                    val stats = AudioCacheHolder.computeCacheStats(app)
                    val cached = withContext(Dispatchers.IO) {
                        AudioCacheHolder.findCachedTrackKeys(app, state.allTracks, stateRepo.committedLight.explicitOfflineTrackKeys)
                    }
                    val message = downloadRemovalMessage(
                        requested.size, selected.size - skipped.size, (failed - skipped).size
                    )
                    _uiState.update { it.copy(cachedTrackKeys = cached, cacheStats = stats, bannerMessage = message) }
                } finally {
                    _uiState.update { it.copy(isClearingCache = false) }
                }
            }
        }
    }

    // ==================== Playback Controls ====================

    /** A song row can be a shortcut to the current session, even from another list. */
    fun resumeIfCurrent(track: Track): Boolean {
        val state = _uiState.value
        if (state.currentTrack?.stableKey != track.stableKey) return false
        if (state.lyricError == LYRICS_FAILED) retryLyrics()
        val controller = mediaController ?: run {
            if (storageReady) {
                controllerIntent.select(track.stableKey, play = true, resumeOnly = true)
                connectMediaController()
            }
            return true
        }
        if (state.originalOffer != null || controller.isPlaying) return true
        when {
            state.playbackError != null -> retryCurrentTrack()
            controller.playbackState == Player.STATE_ENDED -> {
                if (transcodeSeekOffsetMs > 0L) {
                    seekTo(0L)
                } else {
                    controller.seekTo(0L)
                    controller.play()
                }
            }
            !controller.playWhenReady -> togglePlayPause()
            // A stream being prepared, buffered or waiting for audio focus will resume on its own.
        }
        return true
    }

    fun playTracks(tracks: List<Track>, startIndex: Int = 0) {
        if (tracks.isEmpty() || tracks.any { !trackAvailable(it) }) return
        val newQueue = queueEngine.setQueue(
            tracks = tracks,
            startIndex = startIndex,
            mode = _uiState.value.queueState.mode
        )
        applyQueueChange(newQueue, startPositionMs = 0L, playWhenReady = true)
    }

    fun startShuffleRadio(pool: List<Track>) {
        if (pool.any { !trackAvailable(it) }) return
        if (pool.isEmpty()) {
            _uiState.update { it.copy(bannerMessage = "暂无曲目，请先扫描本地或添加远程曲库") }
            return
        }
        val startIdx = kotlin.random.Random.nextInt(pool.size)
        val newQueue = queueEngine.setQueue(
            tracks = pool,
            startIndex = startIdx,
            mode = PlaybackMode.SHUFFLE
        )
        applyQueueChange(newQueue, startPositionMs = 0L, playWhenReady = true)
    }

    fun playQueueIndex(index: Int) {
        val current = _uiState.value.queueState
        if (index !in current.tracks.indices) return
        if (index == current.currentIndex && resumeIfCurrent(current.tracks[index])) return
        val updated = queueEngine.playAt(current, index)
        applyQueueChange(updated, startPositionMs = 0L, playWhenReady = true)
    }

    fun togglePlayPause() {
        val controller = mediaController ?: run {
            val key = _uiState.value.currentTrack?.stableKey ?: return
            if (storageReady) {
                controllerIntent.toggle(key)
                connectMediaController()
            }
            return
        }
        if (_uiState.value.playbackError != null) {
            retryCurrentTrack()
            return
        }
        if (controller.isPlaying) {
            controller.pause()
        } else {
            if (controller.mediaItemCount == 0 && !_uiState.value.queueState.isEmpty) {
                syncQueueToController(
                    queue = _uiState.value.queueState,
                    startPositionMs = _playbackProgress.value.positionMs,
                    playWhenReady = true
                )
            } else {
                if (controller.playbackState == Player.STATE_IDLE || controller.playbackState == Player.STATE_ENDED) {
                    if (controller.playbackState == Player.STATE_ENDED && transcodeSeekOffsetMs > 0L) {
                        seekTo(0L)
                        PlaybackServiceBridge.requestNotificationRefresh()
                        return
                    }
                    controller.prepare()
                    if (controller.playbackState == Player.STATE_ENDED) {
                        controller.seekTo(0L)
                    }
                }
                controller.play()
                PlaybackServiceBridge.requestNotificationRefresh()
            }
        }
    }

    fun seekTo(positionMs: Long) {
        val state = _uiState.value
        val track = state.currentTrack
        val dur = _playbackProgress.value.durationMs.coerceAtLeast(track?.durationMs ?: 0L)
        val clamped = positionMs.coerceAtLeast(0L).let { if (dur > 0L) it.coerceAtMost(dur) else it }
        val controller = mediaController

        if (controller != null && track != null && controller.mediaItemCount > 0 &&
            isUncachedNavidromeTranscode(track, state) &&
            (!controller.isCurrentMediaItemSeekable || transcodeSeekOffsetMs > 0L)
        ) {
            val targetSec = (clamped / 1000L).toInt().coerceAtLeast(0)
            val newOffsetMs = targetSec * 1000L
            val onWifi = NetworkQualityDetector.isOnUnmeteredWifi(app)
            val completeCacheMap = AudioCacheHolder.getCachedCompleteKeyMap()
            val offsetItem = buildMediaItem(
                track = track,
                servers = state.playbackServers,
                isOnWifi = onWifi,
                completeCacheMap = completeCacheMap,
                timeOffsetSeconds = targetSec
            )
            val curIdx = controller.currentMediaItemIndex
            val shouldPlay = controller.playWhenReady || controller.isPlaying || controller.playbackState == Player.STATE_ENDED
            isInternalMediaSync = true
            try {
                transcodeSeekOffsetMs = newOffsetMs
                controller.replaceMediaItem(curIdx, offsetItem)
                controller.seekTo(curIdx, 0L)
                controller.playWhenReady = shouldPlay
                controller.prepare()
            } finally {
                isInternalMediaSync = false
            }
            _playbackProgress.update { it.copy(positionMs = newOffsetMs, durationMs = dur) }
            lastSavedPosMs = newOffsetMs
            persistPlaybackContextAsync()
            return
        }

        transcodeSeekOffsetMs = 0L
        if (controller == null && track != null) controllerIntent.seek(track.stableKey)
        controller?.seekTo(clamped)
        _playbackProgress.update { it.copy(positionMs = clamped) }
        lastSavedPosMs = clamped
        persistPlaybackContextAsync()
    }

    fun skipNext() {
        val queue = _uiState.value.queueState
        val player = mediaController
        if (queue.mode == PlaybackMode.SHUFFLE && player != null && player.mediaItemCount == queue.tracks.size && player.mediaItemCount > 1 &&
            player.currentMediaItemIndex == player.mediaItemCount - 1 &&
            player.currentMediaItem?.mediaId == queue.currentTrack?.stableKey && player.hasNextMediaItem()
        ) {
            player.seekToNextMediaItem()
            player.play()
            return
        }
        val res = queueEngine.next(queue, userInitiated = true)
        if (res.reachedEnd) {
            mediaController?.pause()
            return
        }
        applyQueueChange(res.state, startPositionMs = 0L, playWhenReady = true)
    }

    fun skipPrevious() {
        val pos = currentEffectivePositionMs()
        val res = queueEngine.previous(_uiState.value.queueState, currentPositionMs = pos)
        if (res.shouldRestartCurrent) {
            seekTo(0L)
            mediaController?.play()
        } else {
            applyQueueChange(res.state, startPositionMs = 0L, playWhenReady = true)
        }
    }

    fun cyclePlaybackMode() {
        val updated = queueEngine.cycleMode(_uiState.value.queueState)
        val modeLabel = when (updated.mode) {
            PlaybackMode.SEQUENTIAL -> "顺序播放"
            PlaybackMode.REPEAT_ALL -> "列表循环"
            PlaybackMode.REPEAT_ONE -> "单曲循环"
            PlaybackMode.SHUFFLE -> "随机播放"
        }
        _uiState.update { it.copy(queueState = updated, bannerMessage = modeLabel) }
        updateControllerQueuePreservingCurrent(updated)
        persistPlaybackContextAsync()
    }

    fun enqueueNext(track: Track) {
        if (!trackAvailable(track)) return
        val current = _uiState.value.queueState
        val updated = queueEngine.enqueueNext(current, track)
        _uiState.update { it.copy(queueState = updated, bannerMessage = "已添加到下一首播放：${track.title}") }
        if (current.isEmpty) {
            syncQueueToController(updated, startPositionMs = 0L, playWhenReady = true)
        } else {
            updateControllerQueuePreservingCurrent(updated)
        }
        persistPlaybackContextAsync()
    }

    fun moveQueueTrack(fromIndex: Int, toIndex: Int) {
        val current = _uiState.value.queueState
        val updated = queueEngine.moveTrack(current, fromIndex, toIndex)
        if (updated == current) return
        _uiState.update { it.copy(queueState = updated) }
        updateControllerQueuePreservingCurrent(updated)
        persistPlaybackContextAsync()
    }

    fun removeQueueTrackAt(index: Int) {
        val current = _uiState.value.queueState
        val removingCurrent = index == current.currentIndex
        val updated = queueEngine.removeAt(current, index)
        val controller = mediaController
        val wasPlaying = controller?.isPlaying == true

        _playbackProgress.update {
            it.copy(
                positionMs = if (updated.isEmpty || removingCurrent) 0L else it.positionMs,
                durationMs = updated.currentTrack?.durationMs ?: 0L
            )
        }
        _uiState.update {
            it.copy(
                queueState = updated,
                playbackError = null
            )
        }
        if (updated.isEmpty) {
            queuePreparation?.cancel()
            transcodeSeekOffsetMs = 0L
            isInternalMediaSync = true
            controller?.stop()
            controller?.clearMediaItems()
            isInternalMediaSync = false
            _uiState.update { it.copy(isPlaying = false, isBuffering = false, currentLyrics = ParsedLyrics()) }
        } else if (removingCurrent) {
            transcodeSeekOffsetMs = 0L
            syncQueueToController(updated, startPositionMs = 0L, playWhenReady = wasPlaying)
            updated.currentTrack?.let { loadLyricsFor(it) }
        } else {
            updateControllerQueuePreservingCurrent(updated)
        }
        persistPlaybackContextAsync()
    }

    internal fun allowMobilePlayback(request: StreamPrompt) {
        val state = _uiState.value
        if (!storageReady || state.accountChanging || state.currentTrack?.stableKey != request.key ||
            mediaController?.currentMediaItem?.mediaId != request.key ||
            !playbackNetwork.confirm(request)
        ) return
        _uiState.update { it.copy(playbackError = null) }
        syncQueueToController(state.queueState, currentEffectivePositionMs(), playWhenReady = true)
    }

    fun retryCurrentTrack() {
        val queue = _uiState.value.queueState
        if (queue.isEmpty) return
        _uiState.update { it.copy(playbackError = null) }
        syncQueueToController(queue, startPositionMs = _playbackProgress.value.positionMs, playWhenReady = true)
    }

    fun dismissOriginal(offer: OriginalQualityOffer) {
        PlaybackServiceBridge.streamRecovery.dismiss(offer)
    }

    fun playOriginalOnce(offer: OriginalQualityOffer) {
        if (_uiState.value.originalOffer !== offer) return
        if (PlaybackServiceBridge.streamRecovery.accept(offer)) {
            transcodeSeekOffsetMs = 0L
            _uiState.update { it.copy(playbackError = null) }
        }
    }

    fun useOriginalQualityAlways(offer: OriginalQualityOffer) {
        if (_uiState.value.originalOffer !== offer) return
        val wifi = NetworkQualityDetector.isOnUnmeteredWifi(app)
        updatePlaybackQuality(offer) { it.forNetwork(wifi, CellularBitratePolicy.RAW_LOSSLESS) }
    }

    fun setPlaybackQuality(policy: CellularBitratePolicy?) {
        updatePlaybackQuality { it.copy(fixed = policy) }
    }

    fun setNetworkQuality(wifi: Boolean, policy: CellularBitratePolicy) {
        updatePlaybackQuality { it.forNetwork(wifi, policy) }
    }

    private val qualityWrites = Mutex()

    private fun updatePlaybackQuality(
        offer: OriginalQualityOffer? = null,
        change: (PlaybackQuality) -> PlaybackQuality
    ) {
        viewModelScope.launch {
            qualityWrites.withLock {
                if (!storageReady || _uiState.value.accountChanging) return@withLock
                if (offer != null && _uiState.value.originalOffer !== offer) return@withLock
                val next = change(_uiState.value.playbackQuality ?: PlaybackQuality())
                mutateAndSaveLightState { it.copy(playbackQuality = next) }
                val before = _uiState.value
                val wifi = NetworkQualityDetector.isOnUnmeteredWifi(app)
                val retry = offer != null && before.originalOffer === offer
                if (retry) PlaybackServiceBridge.streamRecovery.dismiss(offer)
                _uiState.update { it.copy(playbackQuality = next, isOnWifi = wifi) }
                val after = _uiState.value
                val track = after.currentTrack ?: return@withLock
                val controller = mediaController ?: return@withLock
                if (after.accountChanging || controller.currentMediaItem?.mediaId != track.stableKey) return@withLock
                val streaming = track.sourceType == TrackSourceType.NAVIDROME_SUBSONIC &&
                    track.stableKey !in after.cachedTrackKeys
                if (streaming && (retry || before.usingOriginalOnce || before.playbackError != null ||
                        before.effectiveQuality(track) != after.effectiveQuality(track))) {
                    _uiState.update { it.copy(playbackError = null) }
                    syncQueueToController(after.queueState, currentEffectivePositionMs(), controller.playWhenReady || retry)
                } else if (before.playbackQuality != next && after.queueState.tracks.size > 1) {
                    // Prebuilt URLs for later songs may change even during a local or cached song.
                    updateControllerQueuePreservingCurrent(after.queueState, refreshUrls = true)
                }
            }
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.0f)
        mediaController?.setPlaybackParameters(PlaybackParameters(clamped))
        _uiState.update { it.copy(playbackSpeed = clamped) }
        persistPlaybackContextAsync()
    }

    // ==================== Favorites & Playlists (Persist-First) ====================

    fun toggleFavorite(track: Track) {
        if (!trackAvailable(track)) return
        lastLocalFavoriteEditAtMs = System.currentTimeMillis()
        val revision = ++favoriteRevision
        var added = false
        _uiState.update { cur ->
            val key = track.stableKey
            added = key !in cur.favoriteKeys
            cur.copy(
                favoriteKeys = if (added) cur.favoriteKeys + key else cur.favoriteKeys - key,
                favoriteTracks = cur.catalog.changeFavorite(cur.favoriteTracks, key, added),
                bannerMessage = if (added) "已收藏：${track.title}" else "已取消收藏"
            )
        }
        libraryWork.launch {
            libraryUpdates.publish({ storageReady }) {
                mutateAndSaveLightState { latest -> latest.editFavorite(track, added) }
            }
            if (track.sourceType == TrackSourceType.NAVIDROME_SUBSONIC) {
                val server = _uiState.value.remoteServers.singleOrNull { it.id == track.remoteServerId } ?: return@launch
                if (!flushFavorites(server) && revision == favoriteRevision) {
                    _uiState.update { it.copy(bannerMessage = "收藏变更已保存在本机，联网同步时重试") }
                }
            }
        }
    }

    // Publish only the committed list. Reconcile placeholders against the last published
    // catalog, while editing the newest durable playlists under the repository lock.
    private suspend fun savePlaylists(
        latest: MusicUiState,
        transform: (List<UserPlaylist>) -> List<UserPlaylist>
    ): List<UserPlaylist> {
        if (!storageReady) throw CancellationException("Storage unavailable")
        val saved = stateRepo.editPlaylists { transform(AccountIsolation.reconcile(it, latest.allTracks)) }
        if (!storageReady) throw CancellationException("State was not saved")
        return saved
    }

    private fun editPlaylist(
        message: String,
        rebuild: Boolean = false,
        change: (List<UserPlaylist>) -> List<UserPlaylist>
    ) {
        libraryWork.launch {
            libraryUpdates.publish({ storageReady }) { latest ->
                val playlists = savePlaylists(latest, change)
                if (rebuild) rebuildCombinedLibrary(latest, newPlaylists = playlists, message = message)
                else _uiState.update { it.copy(playlists = playlists, bannerMessage = message) }
            }
        }
    }

    fun createPlaylist(rawName: String) = createPlaylistEntry(rawName, null)

    fun createPlaylistWithTrack(rawName: String, initialTrack: Track) {
        if (trackAvailable(initialTrack)) createPlaylistEntry(rawName, initialTrack)
    }

    private fun createPlaylistEntry(rawName: String, initial: Track?) {
        val name = rawName.trim()
        if (name.isEmpty()) return
        val now = System.currentTimeMillis()
        val playlist = UserPlaylist(
            id = "pl_${UUID.randomUUID().toString().take(8)}", name = name,
            trackKeys = listOfNotNull(initial?.stableKey), importedTracks = listOfNotNull(initial),
            createdAtMs = now, updatedAtMs = now
        )
        val message = if (initial == null) "已创建歌单：$name" else "已创建「$name」并加入曲目"
        editPlaylist(message) { listOf(playlist) + it }
    }

    fun renamePlaylist(playlistId: String, rawNewName: String) {
        val name = rawNewName.trim()
        if (name.isEmpty()) return
        editPlaylist("歌单已重命名为：$name") { current ->
            current.map { if (it.id == playlistId) it.copy(name = name, updatedAtMs = System.currentTimeMillis()) else it }
        }
    }

    fun deletePlaylist(playlistId: String) {
        editPlaylist("已删除歌单", rebuild = true) { current -> current.filterNot { it.id == playlistId } }
    }

    fun addTrackToPlaylist(playlistId: String, track: Track) {
        if (!trackAvailable(track)) return
        editPlaylist("已加入歌单") { current ->
            current.map { pl ->
                if (pl.id != playlistId) pl else pl.copy(
                    trackKeys = if (track.stableKey in pl.trackKeys) pl.trackKeys else pl.trackKeys + track.stableKey,
                    importedTracks = if (pl.importedTracks.any { it.stableKey == track.stableKey }) {
                        pl.importedTracks
                    } else pl.importedTracks + track,
                    updatedAtMs = System.currentTimeMillis()
                )
            }
        }
    }

    fun removeTrackFromPlaylist(playlistId: String, trackKey: String) {
        editPlaylist("已从歌单移除", rebuild = true) { current ->
            current.withoutPlaylistTrack(playlistId, trackKey, System.currentTimeMillis())
        }
    }

    fun importPlaylistFromText(rawContent: String, fallbackName: String = "外部导入歌单") {
        libraryWork.launch {
            val parsed = withContext(Dispatchers.Default) {
                if (rawContent.length > MAX_PLAYLIST_BYTES || rawContent.encodeToByteArray().size > MAX_PLAYLIST_BYTES) null
                else PlaylistParser.parseAuto(rawContent, fallbackName.ifBlank { "外部导入歌单" })
            }
            if (parsed == null || parsed.tracks.size > 30_000) {
                _uiState.update { it.copy(bannerMessage = "单次导入最多 8 MiB、30,000 首，请拆分歌单") }
                return@launch
            }
            if (parsed.tracks.isEmpty()) {
                _uiState.update { it.copy(bannerMessage = "未解析到有效音频地址，请检查 M3U/JSON 或直链格式") }
                return@launch
            }
            val now = System.currentTimeMillis()
            val newPl = UserPlaylist(
                id = "imp_${UUID.randomUUID().toString().take(8)}",
                name = parsed.name,
                trackKeys = parsed.tracks.map { it.stableKey },
                importedTracks = parsed.tracks,
                sourceFormat = parsed.format,
                createdAtMs = now,
                updatedAtMs = now
            )
            libraryUpdates.publish({ storageReady }) { latest ->
                val updatedList = savePlaylists(latest) { listOf(newPl) + it }
                rebuildCombinedLibrary(
                    latest, newPlaylists = updatedList,
                    message = "已导入「${parsed.name}」（${parsed.tracks.size} 首）"
                )
            }
        }
    }

    private suspend fun readImport(uri: Uri, limit: Int): String? = try {
        withContext(Dispatchers.IO) {
            val stream = app.contentResolver.openInputStream(uri) ?: throw java.io.IOException()
            stream.use { LrcParser.decodeBytes(it.readImportBytes(limit)) }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: InputLimitExceeded) {
        _uiState.update { it.copy(bannerMessage = "文件超过 ${limit / 1024 / 1024} MiB，未导入") }
        null
    } catch (_: Exception) {
        _uiState.update { it.copy(bannerMessage = "无法读取文件，请检查访问权限") }
        null
    }

    fun importPlaylistFromUri(uri: Uri) {
        libraryWork.launch {
            val content = readImport(uri, MAX_PLAYLIST_BYTES) ?: return@launch
            val displayName = uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.')
                ?.ifBlank { "文件歌单" } ?: "文件歌单"
            importPlaylistFromText(content, displayName)
        }
    }

    fun resolvePlaylistTracks(playlist: UserPlaylist): List<Track> {
        val state = _uiState.value
        val current = state.playlists.singleOrNull { it.id == playlist.id } ?: return emptyList()
        val imported = current.importedTracks.filterNot { it.isLibraryTrack() }
        if (current.trackKeys.isEmpty()) return imported
        val fallback = imported.associateBy { it.stableKey }
        return current.trackKeys.mapNotNull { key ->
            if (key in current.unavailableTitles) null else state.catalog[key] ?: fallback[key]
        }
    }

    fun resolvePlaylistArtwork(playlist: UserPlaylist): String? =
        resolvePlaylistTracks(playlist).firstNotNullOfOrNull { it.artworkModelUri()?.takeIf(String::isNotBlank) }

    // ==================== Local Library Scan & Filters ====================

    fun refreshAudioPermission() {
        val granted = LocalMusicScanner.hasAudioPermission(app)
        if (granted == _uiState.value.hasLocalPermission) return
        _uiState.update { it.copy(hasLocalPermission = granted) }
        if (granted) {
            if (!_uiState.value.isScanningLocal) scanLocalLibrary()
        } else {
            scanGuard.invalidate()
            scanJob?.cancel()
            _uiState.update { it.copy(isScanningLocal = false) }
            libraryWork.launch {
                libraryUpdates.publish({ storageReady && !_uiState.value.hasLocalPermission }) { latest ->
                    rebuildCombinedLibrary(latest, newLocalTracks = emptyList(), newDiscoveredFolders = emptyList())
                }
            }
        }
    }

    fun scanLocalLibrary(showFeedback: Boolean = true) {
        scanJob?.cancel()
        val token = scanGuard.nextToken()
        val hasPerm = LocalMusicScanner.hasAudioPermission(app)
        _uiState.update { it.copy(hasLocalPermission = hasPerm, isScanningLocal = true) }

        scanJob = libraryWork.launch {
            try {
                val state = _uiState.value
                val result = LocalMusicScanner.scanLocalAudio(
                    context = app,
                    minDurationMs = state.localMinDurationMs,
                    excludedFolders = state.excludedFolders
                )
                if (!scanGuard.isCurrent(token)) return@launch

                if (result !is ScanLocalResult.Complete) {
                    val missing = result == ScanLocalResult.PermissionMissing
                    _uiState.update { state ->
                        state.copy(
                            hasLocalPermission = !missing,
                            bannerMessage = when {
                                !showFeedback -> state.bannerMessage
                                missing -> "请先授予本地音频访问权限"
                                else -> "本地扫描未完成，已保留上次结果，请重试"
                            }
                        )
                    }
                    return@launch
                }
                libraryUpdates.publish({ storageReady && scanGuard.isCurrent(token) && LocalMusicScanner.hasAudioPermission(app) }) { latest ->
                    rebuildCombinedLibrary(
                        latest, newLocalTracks = result.tracks, newDiscoveredFolders = result.allDiscoveredFolders,
                        message = if (showFeedback) "扫描完成：共发现 ${result.tracks.size} 首本地曲目" else null
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (scanGuard.isCurrent(token) && showFeedback) {
                    _uiState.update { it.copy(bannerMessage = "本地扫描遇到异常，请稍后重试") }
                }
            } finally {
                if (scanGuard.isCurrent(token)) {
                    _uiState.update { it.copy(isScanningLocal = false) }
                }
            }
        }
    }

    fun updateLocalMinDuration(minDurationMs: Long) {
        viewModelScope.launch {
            val safeMs = minDurationMs.coerceAtLeast(0L)
            mutateAndSaveLightState { it.copy(localMinDurationMs = safeMs) }
            _uiState.update { it.copy(localMinDurationMs = safeMs) }
            scanLocalLibrary(showFeedback = false)
        }
    }

    fun toggleExcludedFolder(folderName: String) {
        libraryWork.launch {
            libraryUpdates.publish({ storageReady }) {
                mutateAndSaveLightState { latest ->
                    val folders = latest.excludedFolders
                    latest.copy(excludedFolders = if (folderName in folders) folders - folderName else folders + folderName)
                }
                _uiState.update { it.copy(excludedFolders = stateRepo.committedLight.excludedFolders) }
                scanLocalLibrary(showFeedback = false)
            }
        }
    }

    // ==================== Multi-Field Search ====================

    fun updateSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        val snapshot = _uiState.value.allTracks
        searchRunner.submit(
            onLoadingChanged = { loading -> _uiState.update { it.copy(isSearching = loading) } },
            block = {
                withContext(Dispatchers.Default) {
                    if (snapshot.size > 1_000 && query.isNotBlank()) delay(16L)
                    TrackLibraryEngine.search(snapshot, query)
                }
            },
            onSuccess = { results ->
                _uiState.update { if (it.allTracks === snapshot) it.copy(searchResults = results) else it }
            },
            onError = { _uiState.update { if (it.allTracks === snapshot) it.copy(searchResults = snapshot) else it } }
        )
    }

    // ==================== Lyrics (Custom -> Local/Embedded -> Navidrome/WebDAV) ====================

    fun retryLyrics() {
        if (!storageReady || lyricJob?.isActive == true) return
        _uiState.value.currentTrack?.let { loadLyricsFor(it) }
    }

    private fun loadLyricsFor(track: Track) {
        val key = track.stableKey
        val token = lyricGuard.nextToken()
        lyricJob?.cancel()
        fun current() = lyricGuard.isCurrent(token) && _uiState.value.currentTrack?.stableKey == key
        _uiState.update { it.copy(isLoadingLyrics = true, lyricError = null, currentLyrics = ParsedLyrics()) }
        lyricJob = libraryWork.launch {
            try {
                var parsed = LocalMusicScanner.loadLyricsForTrack(
                    context = app,
                    track = track,
                    customLyricsByTrackKey = stateRepo.committedLight.customLyricsByTrackKey
                )
                if (!current()) return@launch
                if (parsed.isEmpty && track.isRemoteStream) {
                    val access = playbackNetwork.access.value
                    if (key !in recentLyrics && !access.permitsStreaming &&
                        (track.remoteSongId != null || !track.sidecarLyricUri.isNullOrBlank())
                    ) {
                        val reason = if (access.type == LinkType.OFFLINE) LYRICS_OFFLINE else LYRICS_WAITING_FOR_NETWORK
                        _uiState.update { it.copy(lyricError = reason) }
                        return@launch
                    }
                    parsed = recentLyrics[key] ?: RemoteLibraryClient.fetchRemoteLyrics(track, _uiState.value.remoteServers)
                    if (!current()) return@launch
                    if (!parsed.isEmpty && parsed.lines.size <= 2000) {
                        recentLyrics[key] = parsed
                        if (recentLyrics.size > 6) recentLyrics.remove(recentLyrics.keys.first())
                    }
                }
                _uiState.update { it.copy(currentLyrics = parsed) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: InputLimitExceeded) {
                if (current()) _uiState.update { it.copy(lyricError = "歌词文件过大，已停止读取") }
            } catch (_: Exception) {
                if (current()) _uiState.update { it.copy(lyricError = LYRICS_FAILED) }
            } finally {
                if (current()) _uiState.update { it.copy(isLoadingLyrics = false) }
            }
        }
    }

    fun importLyricsFileForCurrentTrack(uri: Uri) {
        val current = _uiState.value.currentTrack ?: return
        lyricJob?.cancel()
        val token = lyricGuard.nextToken()
        fun isTarget() = lyricGuard.isCurrent(token) && _uiState.value.currentTrack?.stableKey == current.stableKey
        _uiState.update { it.copy(isLoadingLyrics = false) }
        lyricJob = libraryWork.launch {
            val decoded = readImport(uri, MAX_LYRICS_BYTES) ?: return@launch
            val parsed = withContext(Dispatchers.Default) { LrcParser.parse(decoded) }
            if (!isTarget()) return@launch
            if (parsed.isEmpty) {
                _uiState.update { it.copy(bannerMessage = "未检测到有效时间轴 LRC 歌词") }
                return@launch
            }
            mutateAndSaveLightState {
                it.copy(customLyricsByTrackKey = it.customLyricsByTrackKey + (current.stableKey to decoded))
            }
            if (!isTarget()) return@launch
            _uiState.update { it.copy(currentLyrics = parsed, lyricError = null, bannerMessage = "已绑定歌词（共 ${parsed.lines.size} 句）") }
        }
    }

    // ==================== Equalizer, BassBoost, Stereo Balance, Sleep Timer & Cache ====================

    fun setEqualizerEnabled(enabled: Boolean) {
        HardwareEqualizerManager.setEnabled(enabled)
        persistAudioFxState(debounced = false)
    }

    fun selectEqualizerPreset(presetIndex: Int) {
        HardwareEqualizerManager.selectPreset(presetIndex)
        persistAudioFxState(debounced = false)
    }

    fun setEqualizerBandLevel(bandIndex: Int, levelMb: Int) {
        HardwareEqualizerManager.setBandLevel(bandIndex, levelMb)
        persistAudioFxState(debounced = true)
    }

    fun setBassBoostEnabled(enabled: Boolean) {
        HardwareEqualizerManager.setBassBoostEnabled(enabled)
        persistAudioFxState(debounced = false)
    }

    fun setBassBoostStrength(strength: Int) {
        HardwareEqualizerManager.setBassBoostStrength(strength)
        persistAudioFxState(debounced = true)
    }

    fun setStereoBalance(balance: Float) {
        PlaybackServiceBridge.setStereoBalance(balance)
        persistAudioFxState(debounced = true)
    }

    private fun persistAudioFxState(debounced: Boolean) {
        eqSaveJob?.cancel()
        eqSaveJob = viewModelScope.launch {
            if (debounced) delay(280L)
            val eq = HardwareEqualizerManager.state.value
            val balance = PlaybackServiceBridge.stereoBalanceValue
            mutateAndSaveLightState {
                it.copy(
                    eqEnabled = eq.enabled,
                    eqPresetIndex = eq.selectedPresetIndex,
                    eqBandLevelsMb = eq.bands.map { b -> b.levelMb },
                    bassBoostEnabled = eq.bassBoostEnabled,
                    bassBoostStrength = eq.bassBoostStrength,
                    stereoBalance = balance
                )
            }
        }
    }

    fun setSleepTimer(mode: SleepTimerMode, minutes: Int = 0) {
        PlaybackServiceBridge.requestSleepTimer(mode, minutes)
        val msg = when (mode) {
            SleepTimerMode.OFF -> "已关闭睡眠定时"
            SleepTimerMode.STOP_AFTER_TRACK -> "已设定：播完当前曲目后停止"
            SleepTimerMode.COUNTDOWN -> "已设定：${minutes} 分钟后停止播放"
        }
        _uiState.update { it.copy(bannerMessage = msg) }
    }

    fun refreshCacheStats() {
        if (!storageReady) return
        libraryWork.launch {
            libraryUpdates.publish({ storageReady }) { state ->
                val stats = AudioCacheHolder.computeCacheStats(app)
                val cachedKeys = withContext(Dispatchers.IO) {
                    AudioCacheHolder.findCachedTrackKeys(app, state.allTracks, stateRepo.committedLight.explicitOfflineTrackKeys)
                }
                _uiState.update { it.copy(cacheStats = stats, cachedTrackKeys = cachedKeys) }
            }
        }
    }

    fun clearCoverCache() {
        if (!storageReady) return
        if (_uiState.value.isClearingCache) return
        viewModelScope.launch {
            _uiState.update { it.copy(isClearingCache = true) }
            try {
                val stats = AudioCacheHolder.clearCoverCache(app)
                _uiState.update { it.copy(cacheStats = stats, bannerMessage = "已清理封面缓存，已下载歌曲已保留") }
            } finally {
                _uiState.update { it.copy(isClearingCache = false) }
            }
        }
    }

    fun clearAllCaches() {
        if (!storageReady) return
        if (_uiState.value.isClearingCache || _uiState.value.preCacheProgress.active) return
        viewModelScope.launch {
            _uiState.update { it.copy(isClearingCache = true) }
            try {
                mutateAndSaveLightState { it.copy(explicitOfflineTrackKeys = emptySet()) }
                val updatedStats = AudioCacheHolder.clearAllCaches(app)
                _uiState.update {
                    it.copy(
                        cacheStats = updatedStats,
                        cachedTrackKeys = emptySet(),
                        bannerMessage = "已清理音频与封面缓存"
                    )
                }
            } finally {
                _uiState.update { it.copy(isClearingCache = false) }
            }
        }
    }

    fun consumeBannerMessage() {
        _uiState.update { it.copy(bannerMessage = null) }
    }

    fun submitFeedback(
        category: FeedbackCategory,
        title: String,
        detail: String,
        contact: String,
        includeDeviceContext: Boolean,
        onResult: (FeedbackSubmitResult) -> Unit
    ) {
        if (_uiState.value.isSubmittingFeedback) return
        viewModelScope.launch {
            _uiState.update { it.copy(isSubmittingFeedback = true) }
            try {
                val result = FeedbackClient.submit(
                    category = category,
                    title = title,
                    detail = detail,
                    contact = contact,
                    includeDeviceContext = includeDeviceContext
                )
                _uiState.update { it.copy(bannerMessage = result.message) }
                onResult(result)
            } finally {
                _uiState.update { it.copy(isSubmittingFeedback = false) }
            }
        }
    }

    // ==================== Built-in Cloud Library & Self-Registration ====================

    fun refreshCloudPortalConfig(silent: Boolean = true) {
        if (!storageReady) return
        if (_uiState.value.isLoadingCloudConfig) return
        val revision = libraryWork.revision
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingCloudConfig = true, hasFreshCloudConfig = false) }
            try {
                val fetched = PortalClient.fetchClientConfig()
                val cfg = fetched.config
                if (fetched.ok && cfg != null) {
                    val (proposed, migrated) = PortalProtocol.applyManagedCloudUrl(
                        servers = _uiState.value.remoteServers,
                        config = cfg
                    )
                    if (stateRepo.committedLight.cloudPortalConfig != cfg) {
                        mutateAndSaveLightState { it.copy(cloudPortalConfig = cfg) }
                    }
                    _uiState.update { it.copy(cloudPortalConfig = cfg, hasFreshCloudConfig = true) }
                    val old = _uiState.value.managedCloudServer
                    val target = proposed.singleOrNull { it.id == old?.id }
                    if (migrated && old != null && target != null && old.enabled &&
                        old.baseUrl != target.baseUrl && old.username == target.username &&
                        old.username.isNotBlank() && !_uiState.value.isAuthenticatingCloud &&
                        libraryWork.revision == revision && storageReady
                    ) {
                        // Only the existing origin is eligible for automatic moves. A new origin
                        // requires explicit sign-in in the account sheet.
                        var verified: ServerConnectionTestResult? = null
                        libraryWork.launch {
                            verified = RemoteLibraryClient.testConnection(target, editorProbe = true)
                        }.join()
                        if (verified?.ok == true && libraryWork.revision == revision && _uiState.value.managedCloudServer == old &&
                            !_uiState.value.isAuthenticatingCloud && _uiState.value.cloudPortalConfig == cfg
                        ) {
                            val server = changeLibrary(AccountChange(old, target, true), "已验证原账号并更新曲库地址")
                            if (server != null) startSync(server, verified = verified)
                        } else if (verified?.ok != true && !silent && libraryWork.revision == revision) {
                            _uiState.update { it.copy(bannerMessage = "新地址验证失败，已保留原曲库") }
                        }
                    }
                } else if (!silent && fetched.message.isNotBlank()) {
                    _uiState.update { it.copy(bannerMessage = fetched.message) }
                }
            } finally {
                _uiState.update { it.copy(isLoadingCloudConfig = false) }
            }
        }
    }

    internal fun manageCloudAccount(input: AccountInput, done: (Boolean, String) -> Unit) {
        val state = _uiState.value
        val old = state.managedCloudServer
        if (!storageReady || state.isAuthenticatingCloud) return done(false, "请等待当前操作完成")
        if (state.cloudPortalConfig.libraryBaseUrl != input.library ||
            (!input.action.reset && (old == null || old.baseUrl != input.library || old.username != input.username))
        ) return done(false, "当前曲库或账号已变化，请刷新后重试")
        cloudRequest { token ->
            val (ok, message) = CloudAccounts.submit(input)
            if (!ok || !input.action.changesPassword || old == null ||
                old.username != input.username || old.baseUrl != input.library
            ) {
                done(ok, message)
                return@cloudRequest
            }
            // The server has already committed. Never detach an account or overwrite
            // newer credentials in response to a stale or unverified completion.
            val replacement = old.copy(password = input.password)
            val saved = try {
                if (old.enabled && accountRequests.isCurrent(token) &&
                    RemoteLibraryClient.testConnection(replacement).ok &&
                    accountRequests.isCurrent(token) && _uiState.value.managedCloudServer == old &&
                    _uiState.value.cloudPortalConfig.libraryBaseUrl == input.library
                ) changeLibrary(AccountChange(old, replacement, verified = true), "已更新本机登录信息")
                else null
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            done(true, if (saved != null) "密码已更新，本机已同步。其他设备请重新登录。"
                else "密码已更新，本机未能完成同步，请用新密码重新登录原账号。")
        }
    }

    private fun cloudRequest(block: suspend (Long) -> Unit) {
        if (!storageReady || _uiState.value.isAuthenticatingCloud) return
        val token = accountRequests.nextToken()
        credentialJob?.cancel()
        credentialJob = viewModelScope.launch {
            _uiState.update { it.copy(isAuthenticatingCloud = true) }
            try {
                block(token)
            } finally {
                _uiState.update { it.copy(isAuthenticatingCloud = false) }
            }
        }
    }

    fun loginBuiltInCloud(
        confirmedUrl: String, rawUsername: String, password: String,
        onResult: (ok: Boolean, message: String) -> Unit
    ) {
        val username = rawUsername.trim()
        if (username.isEmpty() || password.isEmpty()) return onResult(false, "请输入用户名和密码")
        cloudRequest { token ->
            val cfg = _uiState.value.cloudPortalConfig
            if (!cfg.hasLibraryEndpoint || cfg.libraryBaseUrl != confirmedUrl) {
                return@cloudRequest onResult(false, "请刷新并确认当前 HTTPS 曲库地址")
            }
            connectCloud(token, confirmedUrl, cfg.libraryName, username, password, onResult)
        }
    }

    fun registerBuiltInCloud(
        confirmedUrl: String, rawUsername: String, password: String, confirmPassword: String,
        rawInviteCode: String, onResult: (ok: Boolean, message: String) -> Unit
    ) {
        val state = _uiState.value
        val cfg = state.cloudPortalConfig
        if (state.registrationState != RegistrationState.OPEN || confirmedUrl != cfg.libraryBaseUrl) {
            return onResult(false, "注册暂不可用，请重新核对门户配置或使用已有账号登录")
        }
        PortalProtocol.validateRegistrationInput(
            rawUsername, password, confirmPassword, rawInviteCode, cfg.inviteCodeRequired
        )?.let { return onResult(false, it) }
        cloudRequest { token ->
            val reg = PortalClient.registerAccount(rawUsername.trim(), password, rawInviteCode.trim())
            if (!accountRequests.isCurrent(token)) return@cloudRequest
            if (!reg.ok) return@cloudRequest onResult(false, reg.message)
            val url = PortalProtocol.normalizePortalBaseUrl(reg.libraryBaseUrl.ifBlank { confirmedUrl })
            if (url.isBlank() || url != confirmedUrl || url != _uiState.value.cloudPortalConfig.libraryBaseUrl) {
                refreshCloudPortalConfig()
                val notice = "账号已创建，请确认 HTTPS 曲库地址后重新登录"
                _uiState.update { it.copy(bannerMessage = notice) }
                return@cloudRequest onResult(true, notice)
            }
            connectCloud(token, url, reg.libraryName.ifBlank { cfg.libraryName }, reg.username, password, onResult, reg.message)
        }
    }

    private suspend fun connectCloud(
        token: Long, url: String, name: String, username: String, password: String,
        done: (Boolean, String) -> Unit, registrationMessage: String? = null
    ) {
        val registered = registrationMessage != null
        val old = _uiState.value.managedCloudServer
        val server = (old ?: RemoteServerConfig(
            PortalProtocol.BUILTIN_CLOUD_SERVER_ID, name, RemoteServerType.NAVIDROME_SUBSONIC, url
        )).copy(name = name, type = RemoteServerType.NAVIDROME_SUBSONIC, baseUrl = url,
            username = username, password = password, enabled = true, isManagedCloud = true)
        val test = RemoteLibraryClient.testConnection(server)
        if (!accountRequests.isCurrent(token)) return
        val current = _uiState.value
        val moved = current.cloudPortalConfig.libraryBaseUrl != url
        if (registered && (!test.ok || moved || old != current.managedCloudServer)) {
            return done(true, "账号已创建，原曲库已保留。请核对地址后重新登录")
        }
        if (old != current.managedCloudServer) return
        if (!test.ok) return done(false, test.detail)
        if (moved) return done(false, "登录期间曲库地址发生变化，请核对地址后重试")
        val updated = changeLibrary(
            AccountChange(old, server, verified = true, registration = registered),
            if (registered) "注册成功，正在同步$name" else "已登录$name，正在同步曲库"
        ) ?: return done(registered, if (registered) "账号已创建，请重新登录" else "未能保存账号，请核对当前曲库后重试")
        _uiState.update { it.copy(serverStatuses = it.serverStatuses + (updated.id to test)) }
        done(true, registrationMessage ?: "登录成功，正在同步曲库")
        startSync(updated, verified = test)
    }

    // ==================== In-App Update Push & Verified Self-Upgrade ====================

    fun setAutomaticUpdateChecks(enabled: Boolean) {
        if (!BuildConfig.IN_APP_UPDATES || !storageReady || _uiState.value.savingUpdatePreference) return
        _uiState.update { it.copy(savingUpdatePreference = true) }
        if (!enabled) automaticCheckJob?.cancel()
        viewModelScope.launch {
            try {
                mutateAndSaveLightState { it.copy(automaticUpdateChecks = enabled) }
            } finally {
                _uiState.update {
                    it.copy(
                        automaticUpdateChecks = stateRepo.committedLight.automaticUpdateChecks,
                        savingUpdatePreference = false
                    )
                }
            }
            if (enabled) checkForAppUpdate(manual = false)
        }
    }

    private fun checkForAppUpdate(manual: Boolean, retry: AppReleaseInfo? = null) {
        if (!BuildConfig.IN_APP_UPDATES || !storageReady) return
        if (!_uiState.value.appUpdate.canCheck(manual)) return
        val now = System.currentTimeMillis()
        if (!manual) {
            val saved = stateRepo.committedLight
            if (!isAppInForeground || _uiState.value.showLaunchSplash || _uiState.value.savingUpdatePreference ||
                !PortalProtocol.shouldRunAutoUpdateCheck(saved.automaticUpdateChecks, saved.lastUpdateCheckMs, now)
            ) return
        }
        val job = viewModelScope.launch {
            _uiState.update { it.copy(appUpdate = it.appUpdate.copy(isChecking = true, errorMessage = null)) }
            try {
                val release = try {
                    app.updates.latest()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!manual) mutateAndSaveLightState { it.copy(lastUpdateCheckMs = now) }
                    _uiState.update {
                        val message = (e as? UpdateError)?.message ?: "检查更新失败，请检查网络后重试"
                        it.copy(
                            appUpdate = if (it.appUpdate.showPrompt) {
                                it.appUpdate.copy(apkReady = false, errorMessage = message)
                            } else AppUpdateUiState(),
                            bannerMessage = if (manual) message else it.bannerMessage
                        )
                    }
                    return@launch
                }
                mutateAndSaveLightState { it.copy(lastUpdateCheckMs = now) }
                if (!PortalProtocol.isUpdateAvailable(release, BuildConfig.VERSION_CODE)) {
                    _uiState.update {
                        it.copy(
                            appUpdate = AppUpdateUiState(),
                            bannerMessage = if (manual) "当前已是最新版本（v${BuildConfig.VERSION_NAME}）" else it.bannerMessage
                        )
                    }
                    return@launch
                }

                if (BuildConfig.DEBUG) {
                    _uiState.update {
                        it.copy(
                            appUpdate = AppUpdateUiState(availableRelease = release),
                            bannerMessage = "正式版已更新至 v${release.versionName}，需与测试版分开安装"
                        )
                    }
                    return@launch
                }
                val shouldShow = PortalProtocol.shouldPromptUpdate(
                    release = release,
                    currentVersionCode = BuildConfig.VERSION_CODE,
                    skippedVersionCode = stateRepo.committedLight.skippedUpdateVersionCode,
                    manualCheck = manual,
                    dismissedInSessionVersionCode = dismissedUpdateVersionCodeInSession
                )
                _uiState.update {
                    it.copy(
                        appUpdate = AppUpdateUiState(
                            availableRelease = release,
                            showPrompt = shouldShow || it.appUpdate.showPrompt,
                            apkReady = it.appUpdate.apkReady && release == it.appUpdate.availableRelease
                        )
                    )
                }
                // A corrected or withdrawn release must not retry the old download.
                if (retry == release) startUpdateDownload()
            } finally {
                _uiState.update { it.copy(appUpdate = it.appUpdate.copy(isChecking = false)) }
            }
        }
        if (!manual) automaticCheckJob = job
    }

    fun openUpdatePrompt() {
        checkForAppUpdate(manual = true)
    }

    fun requestUpdateInstall() {
        if (!BuildConfig.IN_APP_UPDATES || BuildConfig.DEBUG) return
        _uiState.update {
            val state = it.appUpdate
            if (state.busy || !state.showPrompt || !state.apkReady) it
            else it.copy(appUpdate = state.copy(installPending = true, errorMessage = null))
        }
    }

    suspend fun installPendingUpdate(launch: (Intent) -> Unit) {
        if (!BuildConfig.IN_APP_UPDATES || BuildConfig.DEBUG) return
        val state = _uiState.value.appUpdate
        val release = state.availableRelease ?: return
        if (!state.installPending || !state.apkReady || !state.showPrompt) return
        try {
            val intent = app.updates.installIntent(release)
            if (_uiState.value.appUpdate != state) return
            val permission = intent.action == android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES
            try {
                launch(intent)
                if (permission) _uiState.update { it.copy(appUpdate = state.installationBlocked(true)) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keep the verified file. Retrying still checks the release and signer again.
                _uiState.update { it.copy(appUpdate = state.installationBlocked(false)) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: ReleaseChanged) {
            _uiState.update { it.copy(appUpdate = AppUpdateUiState(), bannerMessage = "版本信息已变更，正在重新检查") }
            checkForAppUpdate(manual = true)
        } catch (e: Exception) {
            _uiState.update {
                it.copy(appUpdate = it.appUpdate.copy(
                    apkReady = false,
                    errorMessage = when (e) {
                        is UpdateError -> e.message
                        is java.io.IOException -> "无法复核最新版本，请检查网络后重试"
                        else -> "无法打开系统安装器，请稍后重试"
                    }
                ))
            }
        } finally {
            _uiState.update { it.copy(appUpdate = it.appUpdate.copy(installPending = false)) }
        }
    }

    fun dismissUpdatePrompt() {
        val state = _uiState.value.appUpdate
        if (state.busy || state.availableRelease?.forceUpdate == true) return
        val versionCode = state.availableRelease?.versionCode ?: 0
        if (versionCode > dismissedUpdateVersionCodeInSession) {
            dismissedUpdateVersionCodeInSession = versionCode
        }
        _uiState.update { it.copy(appUpdate = it.appUpdate.copy(showPrompt = false, errorMessage = null)) }
    }

    fun skipAvailableUpdate() {
        val state = _uiState.value.appUpdate
        val rel = state.availableRelease ?: return
        if (state.busy || rel.forceUpdate) return
        dismissUpdatePrompt()
        viewModelScope.launch {
            mutateAndSaveLightState { it.copy(skippedUpdateVersionCode = rel.versionCode) }
        }
    }

    fun startUpdateDownload() {
        if (!BuildConfig.IN_APP_UPDATES || BuildConfig.DEBUG) return
        val state = _uiState.value.appUpdate
        val release = state.availableRelease ?: return
        if (state.busy || !state.showPrompt) return
        if (state.errorMessage != null) {
            checkForAppUpdate(manual = true, retry = release)
            return
        }
        updateDownloadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(appUpdate = state.copy(
                    isDownloading = true, downloadedBytes = 0L, totalBytes = 0L,
                    apkReady = false, errorMessage = null
                ))
            }
            try {
                app.updates.download(release) { downloaded, total ->
                    _uiState.update {
                        it.copy(appUpdate = it.appUpdate.copy(downloadedBytes = downloaded, totalBytes = total))
                    }
                }
                _uiState.update {
                    it.copy(appUpdate = it.appUpdate.downloadReady())
                }
            } catch (e: CancellationException) {
                _uiState.update {
                    it.copy(appUpdate = it.appUpdate.copy(isDownloading = false, downloadedBytes = 0L, totalBytes = 0L))
                }
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(appUpdate = it.appUpdate.copy(
                        isDownloading = false, errorMessage = (e as? UpdateError)?.message ?: "下载失败，请检查网络和存储空间后重试"
                    ))
                }
            }
        }
    }

    fun cancelUpdateDownload() {
        updateDownloadJob?.cancel()
        updateDownloadJob = null
    }

    // ==================== Internal Helpers ====================

    private fun repairTrackMetadata(track: Track): Track {
        val fixedTitle = MojibakeRepair.fixGbkMojibake(track.title)
        val fixedArtist = MojibakeRepair.fixGbkMojibake(track.artist)
        val fixedAlbum = MojibakeRepair.fixGbkMojibake(track.album)
        val fixedGenre = MojibakeRepair.fixGbkMojibake(track.genre)
        return if (fixedTitle == track.title && fixedArtist == track.artist &&
            fixedAlbum == track.album && fixedGenre == track.genre
        ) {
            track
        } else {
            track.copy(title = fixedTitle, artist = fixedArtist, album = fixedAlbum, genre = fixedGenre)
        }
    }

    private fun extractMediaItemTimeOffsetMs(item: MediaItem?): Long {
        val sec = item?.localConfiguration?.uri?.getQueryParameter("timeOffset")?.toLongOrNull() ?: 0L
        return (sec * 1000L).coerceAtLeast(0L)
    }

    private fun currentEffectivePositionMs(): Long {
        val controller = mediaController
        val fromController = if (controller != null && controller.mediaItemCount > 0) {
            transcodeSeekOffsetMs + controller.currentPosition.coerceAtLeast(0L)
        } else {
            0L
        }
        return fromController.takeIf { it > 0L } ?: _playbackProgress.value.positionMs.coerceAtLeast(0L)
    }

    private fun isUncachedNavidromeTranscode(track: Track, state: MusicUiState): Boolean {
        if (track.sourceType != TrackSourceType.NAVIDROME_SUBSONIC) return false
        if (track.stableKey in state.cachedTrackKeys) return false
        if (state.usingOriginalOnce) return false
        val server = state.playbackServers.firstOrNull { it.id == track.remoteServerId } ?: return false
        val onWifi = NetworkQualityDetector.isOnUnmeteredWifi(app)
        return track.limitQuality(server.streamPolicy(onWifi)) != CellularBitratePolicy.RAW_LOSSLESS
    }

    private suspend fun mutateAndSaveLightState(transform: (PersistedAppState) -> PersistedAppState) {
        // Cancel this operation before publishing a success message, starting sync or deleting audio.
        if (!storageReady) throw CancellationException("Storage unavailable")
        stateRepo.updateLightState(transform)
        if (!storageReady) throw CancellationException("State was not saved")
    }

    private fun resolveOrBuildDailyPicks(
        catalog: TrackCatalog,
        recentKeys: List<String>,
        favoriteKeys: Set<String>,
        playlists: List<UserPlaylist>,
        forceRefresh: Boolean
    ): List<Track> {
        val merged = catalog.tracks
        if (merged.isEmpty()) {
            dailyPickKeys = emptyList()
            return emptyList()
        }
        val today = LocalDate.now().toEpochDay()
        val expectedCount = merged.size.coerceAtMost(3)
        if (!forceRefresh && dailyPickDaySeed == today && dailyPickKeys.isNotEmpty()) {
            val frozen = dailyPickKeys.mapNotNull(catalog::get)
            if (frozen.size >= expectedCount) {
                return frozen.take(expectedCount)
            }
        }
        val previousKeys = if (forceRefresh) dailyPickKeys.toSet() else emptySet()
        if (dailyPickDaySeed != today) {
            dailyPickDaySeed = today
            dailyBatchOffset = 0
        } else if (forceRefresh) {
            dailyBatchOffset++
        }
        val playlistTrackKeys = playlists.flatMapTo(HashSet()) { it.trackKeys }
        val picks = TrackLibraryEngine.dailyRecommendations(
            library = merged,
            recentKeys = recentKeys,
            daySeed = today,
            batchOffset = dailyBatchOffset,
            limit = 3,
            favoriteKeys = favoriteKeys,
            playlistTrackKeys = playlistTrackKeys,
            excludeKeys = previousKeys
        )
        dailyPickKeys = picks.map { it.stableKey }
        return picks
    }

    private suspend fun rebuildCombinedLibrary(
        latest: MusicUiState,
        newLocalTracks: List<Track> = latest.localTracks,
        newRemoteTracks: List<Track> = latest.remoteTracks,
        newPlaylists: List<UserPlaylist> = latest.playlists,
        newFavoriteKeys: Set<String>? = null,
        newDiscoveredFolders: List<String> = latest.allDiscoveredFolders,
        message: String? = null
    ) {
        val library = withContext(Dispatchers.Default) {
            visibleLibrary(newLocalTracks, newRemoteTracks, newPlaylists, latest.remoteServers)
        }
        val catalog = library.catalog
        val merged = catalog.tracks
        val cachedKeys = withContext(Dispatchers.IO) {
            AudioCacheHolder.findCachedTrackKeys(app, merged, stateRepo.committedLight.explicitOfflineTrackKeys)
        }
        val effectiveFavorites = newFavoriteKeys ?: _uiState.value.favoriteKeys
        val activeQuery = _uiState.value.searchQuery
        val (updatedDailyPicks, precomputedSearch) = withContext(Dispatchers.Default) {
            val picks = resolveOrBuildDailyPicks(
                catalog = catalog,
                recentKeys = _uiState.value.recentTrackKeys,
                favoriteKeys = effectiveFavorites,
                playlists = library.playlists,
                forceRefresh = false
            )
            val search = if (activeQuery.isBlank()) merged else TrackLibraryEngine.search(merged, activeQuery)
            picks to search
        }
        _uiState.update { cur ->
            val favKeys = newFavoriteKeys ?: cur.favoriteKeys
            val refreshedSearch = when {
                cur.searchQuery == activeQuery -> precomputedSearch
                cur.searchQuery.isBlank() -> merged
                else -> emptyList()
            }
            cur.copy(
                localTracks = newLocalTracks,
                remoteTracks = newRemoteTracks,
                importedTracks = library.imported,
                catalog = catalog,
                favoriteKeys = favKeys,
                favoriteTracks = catalog.tracksForKeys(favKeys),
                recentTracks = cur.recentTrackKeys.mapNotNull(catalog::get),
                dailyPicks = updatedDailyPicks,
                playlists = library.playlists,
                queueState = TrackLibraryEngine.refreshQueueMetadata(cur.queueState, catalog::get),
                allDiscoveredFolders = newDiscoveredFolders,
                searchResults = refreshedSearch,
                cachedTrackKeys = cachedKeys,
                bannerMessage = message ?: cur.bannerMessage
            )
        }
        if (_uiState.value.searchQuery != activeQuery && _uiState.value.searchQuery.isNotBlank()) {
            updateSearchQuery(_uiState.value.searchQuery)
        }
    }

    private fun recordRecentTrack(track: Track) {
        _uiState.update { cur ->
            val updatedKeys = (listOf(track.stableKey) + cur.recentTrackKeys.filterNot { it == track.stableKey })
                .take(30)
            val updatedRecents = updatedKeys.mapNotNull { key ->
                cur.catalog[key] ?: if (key == track.stableKey) track else null
            }
            cur.copy(recentTrackKeys = updatedKeys, recentTracks = updatedRecents)
        }
    }

    private fun applyQueueChange(newQueue: QueueState, startPositionMs: Long, playWhenReady: Boolean) {
        val previousKey = _uiState.value.currentTrack?.stableKey
        newQueue.currentTrack?.let { recordRecentTrack(it) }
        _playbackProgress.update {
            it.copy(
                positionMs = startPositionMs,
                durationMs = newQueue.currentTrack?.durationMs ?: 0L
            )
        }
        _uiState.update {
            it.copy(
                queueState = newQueue,
                playbackError = null
            )
        }
        syncQueueToController(newQueue, startPositionMs, playWhenReady)
        val nextTrack = newQueue.currentTrack
        if (nextTrack != null && (nextTrack.stableKey != previousKey || _uiState.value.lyricError != null)) {
            loadLyricsFor(nextTrack)
        }
        persistPlaybackContextAsync()
    }

    private fun computeOrderedQueue(queue: QueueState): Pair<List<Track>, Int> {
        return if (queue.mode == PlaybackMode.SHUFFLE && queue.shuffleOrder.size == queue.tracks.size) {
            val ordered = object : AbstractList<Track>() {
                override val size get() = queue.tracks.size
                override fun get(index: Int) = queue.tracks[queue.shuffleOrder[index]]
            }
            ordered to queue.shufflePosition.coerceIn(0, ordered.lastIndex)
        } else {
            queue.tracks to queue.currentIndex.coerceIn(0, queue.tracks.lastIndex)
        }
    }

    private fun buildMediaItem(
        track: Track,
        servers: List<RemoteServerConfig>,
        isOnWifi: Boolean,
        completeCacheMap: Map<String, String>,
        timeOffsetSeconds: Int = 0
    ): MediaItem {
        val spec = AudioCacheHolder.resolveStreamSpecFast(
            track = track,
            servers = servers,
            isOnWifi = isOnWifi,
            completeCacheKeyMap = completeCacheMap,
            timeOffsetSeconds = timeOffsetSeconds
        )
        val metadata = MediaMetadata.Builder()
            .setTitle(track.title)
            .setDisplayTitle(track.title)
            .setArtist(track.artist)
            .setSubtitle(track.artist)
            .setAlbumTitle(track.album)
            .setIsPlayable(true)
            .apply {
                if (!spec.isAlreadyCached && track.sourceType == TrackSourceType.NAVIDROME_SUBSONIC &&
                    spec.cacheKey.startsWith("${track.stableKey}:mp3_")
                ) {
                    setExtras(Bundle().apply { putBoolean(ONLINE_TRANSCODE, true) })
                }
                track.artworkModelUri()?.let { setArtworkUri(it.toUri()) }
            }
            .build()

        return MediaItem.Builder()
            .setMediaId(track.stableKey)
            .setUri(spec.uri.toUri())
            .setCustomCacheKey(AudioCacheHolder.playbackKey(track, spec.cacheKey, servers))
            .setMediaMetadata(metadata)
            .build()
    }

    private fun playerRepeatModeFor(mode: PlaybackMode): Int = when (mode) {
        PlaybackMode.SEQUENTIAL -> Player.REPEAT_MODE_OFF
        PlaybackMode.REPEAT_ALL, PlaybackMode.SHUFFLE -> Player.REPEAT_MODE_ALL
        PlaybackMode.REPEAT_ONE -> Player.REPEAT_MODE_ONE
    }

    private fun extendQueue(
        plan: QueuePreparation,
        controller: MediaController,
        mode: PlaybackMode,
        initialIds: List<String>,
        build: (Int) -> MediaItem
    ) {
        if (!plan.deferred) return
        val revision = libraryWork.revision
        queuePreparation = viewModelScope.launch {
            val (before, after) = try {
                plan.remaining(build)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _uiState.update { it.copy(bannerMessage = "队列加载未完成，请重试播放") }
                return@launch
            }
            if (controller !== mediaController || revision != libraryWork.revision ||
                initialIds.size != controller.mediaItemCount ||
                initialIds.indices.any { controller.getMediaItemAt(it).mediaId != initialIds[it] }
            ) return@launch
            isInternalMediaSync = true
            try {
                if (after.isNotEmpty()) controller.addMediaItems(after)
                if (before.isNotEmpty()) controller.addMediaItems(0, before)
                PlaybackServiceBridge.shuffleEnabled = mode == PlaybackMode.SHUFFLE
            } finally {
                isInternalMediaSync = false
            }
        }
    }

    /**
     * Updates queue order & repeat mode around the currently playing item WITHOUT calling
     * setMediaItems()/prepare(), preserving 100% glitch-free gapless playback.
     */
    private fun updateControllerQueuePreservingCurrent(queue: QueueState, refreshUrls: Boolean = false) {
        val controller = mediaController ?: return
        if (queue.isEmpty) return

        val currentKey = queue.currentTrack?.stableKey
        val activeMediaId = controller.currentMediaItem?.mediaId
        if (controller.mediaItemCount == 0 || currentKey == null || activeMediaId != currentKey) {
            val wasPlaying = controller.isPlaying
            val curPos = controller.currentPosition.coerceAtLeast(0L)
            syncQueueToController(queue, startPositionMs = curPos, playWhenReady = wasPlaying)
            return
        }

        val (orderedTracks, targetIndex) = computeOrderedQueue(queue)
        val targetRepeat = playerRepeatModeFor(queue.mode)
        val plan = QueuePreparation(orderedTracks.size, targetIndex)
        queuePreparation?.cancel()

        // Fast path: if track order is identical (e.g. SEQUENTIAL <-> REPEAT_ALL <-> REPEAT_ONE), just flip repeatMode
        val orderMatches = !plan.deferred && controller.mediaItemCount == orderedTracks.size &&
            (0 until orderedTracks.size).all { i ->
                controller.getMediaItemAt(i).mediaId == orderedTracks[i].stableKey
            }

        isInternalMediaSync = true
        try {
            PlaybackServiceBridge.shuffleEnabled = !plan.deferred && queue.mode == PlaybackMode.SHUFFLE
            controller.shuffleModeEnabled = false
            controller.repeatMode = targetRepeat

            if (!orderMatches || refreshUrls) {
                val onWifi = NetworkQualityDetector.isOnUnmeteredWifi(app)
                _uiState.update { it.copy(isOnWifi = onWifi) }
                val servers = _uiState.value.playbackServers
                val completeCacheMap = AudioCacheHolder.getCachedCompleteKeyMap()

                fun item(index: Int) = buildMediaItem(orderedTracks[index], servers, onWifi, completeCacheMap)
                val beforeItems = (plan.start until targetIndex).map(::item)
                val afterItems = (targetIndex + 1 until plan.end).map(::item)

                val curControllerIdx = controller.currentMediaItemIndex
                val total = controller.mediaItemCount
                if (curControllerIdx + 1 < total) {
                    controller.removeMediaItems(curControllerIdx + 1, total)
                }
                if (curControllerIdx > 0) {
                    controller.removeMediaItems(0, curControllerIdx)
                }
                if (beforeItems.isNotEmpty()) {
                    controller.addMediaItems(0, beforeItems)
                }
                if (afterItems.isNotEmpty()) {
                    controller.addMediaItems(afterItems)
                }
                extendQueue(plan, controller, queue.mode, plan.initial.map { orderedTracks[it].stableKey }, ::item)
            }
        } finally {
            isInternalMediaSync = false
        }
    }

    private fun syncQueueToController(
        queue: QueueState,
        startPositionMs: Long,
        playWhenReady: Boolean
    ) {
        if (queue.isEmpty) return
        val controller = mediaController ?: run {
            if (storageReady) {
                queue.currentTrack?.let { controllerIntent.select(it.stableKey, playWhenReady) }
                connectMediaController()
            }
            return
        }

        val onWifi = NetworkQualityDetector.isOnUnmeteredWifi(app)
        queueOnWifi = onWifi
        _uiState.update { it.copy(isOnWifi = onWifi) }

        val (orderedTracks, targetIndex) = computeOrderedQueue(queue)
        val servers = _uiState.value.playbackServers
        val completeCacheMap = AudioCacheHolder.getCachedCompleteKeyMap()
        val safeStartMs = startPositionMs.coerceAtLeast(0L)
        val activeTrack = orderedTracks[targetIndex]
        val activeIsUncachedTranscode = activeTrack.sourceType == TrackSourceType.NAVIDROME_SUBSONIC &&
            activeTrack.stableKey !in completeCacheMap &&
            servers.firstOrNull { it.id == activeTrack.remoteServerId }?.let {
                activeTrack.limitQuality(it.streamPolicy(onWifi)) != CellularBitratePolicy.RAW_LOSSLESS
            } == true

        val useServerTimeOffset = activeIsUncachedTranscode && safeStartMs >= 1_000L
        val offsetSec = if (useServerTimeOffset) (safeStartMs / 1000L).toInt() else 0
        val playerStartMs = if (useServerTimeOffset) 0L else safeStartMs

        queuePreparation?.cancel()
        val plan = QueuePreparation(orderedTracks.size, targetIndex)
        val mediaItems = plan.initial.map { idx ->
            buildMediaItem(
                track = orderedTracks[idx],
                servers = servers,
                isOnWifi = onWifi,
                completeCacheMap = completeCacheMap,
                timeOffsetSeconds = if (idx == targetIndex) offsetSec else 0
            )
        }

        isInternalMediaSync = true
        try {
            transcodeSeekOffsetMs = if (useServerTimeOffset) offsetSec * 1000L else 0L
            PlaybackServiceBridge.shuffleEnabled = !plan.deferred && queue.mode == PlaybackMode.SHUFFLE
            controller.shuffleModeEnabled = false
            controller.repeatMode = playerRepeatModeFor(queue.mode)
            controller.setMediaItems(mediaItems, plan.activeSlot, playerStartMs)
            controller.playWhenReady = playWhenReady
            if (playWhenReady) {
                // Restoring a paused queue must not download audio or raise a quality prompt.
                controller.prepare()
                PlaybackServiceBridge.requestNotificationRefresh()
            }
        } finally {
            isInternalMediaSync = false
        }
        extendQueue(plan, controller, queue.mode, mediaItems.map { it.mediaId }) { index ->
            buildMediaItem(orderedTracks[index], servers, onWifi, completeCacheMap)
        }
    }

    private val playbackWrites = PlaybackWrites()

    private fun persistPlaybackContextAsync(progressOnly: Boolean = false) {
        if (!storageReady) return
        val state = _uiState.value
        val change = playbackWrites.capture(
            state.queueState, _playbackProgress.value.positionMs, state.playbackSpeed, state.recentTrackKeys,
            progressOnly = progressOnly
        )
        libraryWork.launch { mutateAndSaveLightState(change) }
    }

    private fun controllerOrder(queue: QueueState, player: Player): QueueState {
        if (queue.mode != PlaybackMode.SHUFFLE || player.mediaItemCount != queue.tracks.size) return queue
        return queueEngine.syncControllerOrder(
            queue, List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId }, player.currentMediaItemIndex
        )
    }

    private val controllerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (!storageReady || player !== mediaController) return
            if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED,
                    Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_TIMELINE_CHANGED)
            ) startProgressTicker(player)
            if (isInternalMediaSync || !events.contains(Player.EVENT_TIMELINE_CHANGED)) return
            val queue = _uiState.value.queueState
            if (player.currentMediaItem?.mediaId != queue.currentTrack?.stableKey) return
            val synced = controllerOrder(queue, player)
            if (synced !== queue) _uiState.update { it.copy(queueState = synced) }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _uiState.update { it.copy(isPlaying = isPlaying) }
            if (!isPlaying) persistPlaybackContextAsync()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val buffering = playbackState == Player.STATE_BUFFERING
            if (!buffering) {
                _playbackProgress.update { it.copy(networkBytesPerSec = 0L, bufferedMs = 0L) }
            }
            _uiState.update {
                it.copy(
                    isBuffering = buffering,
                    playbackError = if (playbackState == Player.STATE_READY) null else it.playbackError
                )
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (!storageReady || isInternalMediaSync || mediaItem == null) return
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                transcodeSeekOffsetMs = 0L
                _playbackProgress.update { it.copy(positionMs = 0L) }
            } else transcodeSeekOffsetMs = extractMediaItemTimeOffsetMs(mediaItem)
            val targetKey = mediaItem.mediaId
            val current = _uiState.value.queueState
            val slot = mediaController?.currentMediaItemIndex ?: -1
            val candidate = when {
                mediaController?.mediaItemCount != current.tracks.size -> null
                current.mode == PlaybackMode.SHUFFLE -> current.shuffleOrder.getOrNull(slot)
                else -> slot
            }
            val queueIdx = candidate?.takeIf { current.tracks.getOrNull(it)?.stableKey == targetKey }
                ?: current.tracks.indexOfFirst { it.stableKey == targetKey }
            if (queueIdx >= 0 && queueIdx != current.currentIndex) {
                val updated = queueEngine.playAt(current, queueIdx)
                updated.currentTrack?.let { recordRecentTrack(it) }
                _playbackProgress.update {
                    it.copy(positionMs = 0L, durationMs = updated.currentTrack?.durationMs ?: 0L)
                }
                _uiState.update {
                    it.copy(
                        queueState = updated,
                        playbackError = null
                    )
                }
                updated.currentTrack?.let { loadLyricsFor(it) }
                persistPlaybackContextAsync()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (error.errorCode == PlaybackException.ERROR_CODE_IO_NO_PERMISSION &&
                _uiState.value.currentTrack?.isRemoteStream == true &&
                !playbackNetwork.access.value.permitsStreaming
            ) {
                _uiState.update { it.copy(isPlaying = false, isBuffering = false, playbackError = null) }
                return
            }
            val key = mediaController?.currentMediaItem?.mediaId ?: _uiState.value.currentTrack?.stableKey
            if (key != _uiState.value.currentTrack?.stableKey) return
            val status = PlaybackServiceBridge.streamRecovery.httpStatus(error, key)
            val offline = playbackNetwork.access.value.type == LinkType.OFFLINE
            _playbackProgress.update { it.copy(networkBytesPerSec = 0L, bufferedMs = 0L) }
            _uiState.update {
                it.copy(
                    isPlaying = false,
                    isBuffering = false,
                    playbackError = it.playbackFailure(error.errorCode, status, offline)
                )
            }
        }
    }

    override fun onCleared() {
        runCatching { connectivity?.unregisterNetworkCallback(networkCallback) }
        // Offline downloads run inside foreground OfflineDownloadService and intentionally outlive the UI.
        persistPlaybackContextAsync()
        eqSaveJob?.cancel()
        progressJob?.cancel()
        foregroundSyncJob?.cancel()
        scanJob?.cancel()
        lyricJob?.cancel()
        updateDownloadJob?.cancel()
        mediaController?.removeListener(controllerListener)
        mediaController?.release()
        mediaController = null
    }

    companion object {
        private const val LYRICS_WAITING_FOR_NETWORK = "当前网络设置已暂停在线歌词"
        private const val LYRICS_OFFLINE = "网络未连接，请联网后重试"
        private const val LYRICS_FAILED = "歌词加载失败，请稍后重试"
        private const val FOREGROUND_RESUME_PROBE_COOLDOWN_MS = 30_000L
        private const val NETWORK_RECOVER_PROBE_COOLDOWN_MS = 15_000L
        private const val STARRED_POLL_INTERVAL_MS = 120_000L
        private const val LOCAL_FAVORITE_GRACE_MS = 8_000L
        private const val WEBDAV_FOREGROUND_POLL_MS = 300_000L
    }
}
