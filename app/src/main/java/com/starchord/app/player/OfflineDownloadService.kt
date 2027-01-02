package com.starchord.app.player

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.starchord.app.VinylApplication
import com.starchord.app.core.model.CellularBitratePolicy
import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class OfflineDownloadProgress(
    val active: Boolean = false,
    val label: String = "",
    val completed: Int = 0,
    val total: Int = 0,
    val currentTrackTitle: String = "",
    val currentTrackKey: String? = null,
    val currentTrackArtist: String = "",
    val currentTrackPercent: Int = 0,
    val overallPercent: Int = 0,
    val bytesCached: Long = 0L,
    val totalBytes: Long = 0L,
    val trackKeys: Set<String> = emptySet(),
    val pendingTracks: List<Track> = emptyList()
)

sealed interface OfflineDownloadEvent {
    data class TrackCached(val trackKey: String) : OfflineDownloadEvent
    data class BatchFinished(
        val label: String,
        val succeededCount: Int,
        val totalCount: Int,
        val canceled: Boolean,
        val batchId: String,
        val failure: String? = null
    ) : OfflineDownloadEvent
}

internal data class OfflineDownloadRequest(
    val label: String,
    val tracks: List<Track>,
    val servers: List<RemoteServerConfig>,
    val offlineQuality: CellularBitratePolicy
)

/** One batch is either waiting for the service or owned by its writer, never both. */
internal class OfflineBatch(val request: OfflineDownloadRequest) {
    val id = UUID.randomUUID().toString()
    val canceled = AtomicBoolean(false)
    val finished = CompletableDeferred<Unit>()
    private val network = AtomicReference<Call?>(null)
    private val stopWriter = AtomicReference<(() -> Unit)?>(null)

    fun cancel() {
        canceled.set(true)
        stopWriter.get()?.invoke()
        network.get()?.cancel()
    }

    fun bindCall(call: Call) {
        network.set(call)
        if (canceled.get()) call.cancel()
    }

    fun bindWriter(stop: () -> Unit) {
        stopWriter.set(stop)
        if (canceled.get()) stop()
    }

    fun unbind() {
        network.set(null)
        stopWriter.set(null)
    }
}

internal class OfflineBatchQueue {
    private var current: OfflineBatch? = null
    private var claimed = false

    private val draining = mutableSetOf<OfflineBatch>()
    private var latestId: String? = null

    @Synchronized fun enqueue(request: OfflineDownloadRequest, start: (String) -> Boolean = { true }): Boolean {
        if (current != null || request.tracks.isEmpty()) return false
        val batch = OfflineBatch(request)
        try {
            if (!start(batch.id)) return false
        } catch (_: Exception) {
            return false
        }
        latestId = batch.id
        current = batch
        claimed = false
        return true
    }

    @Synchronized fun claim(id: String? = current?.id): OfflineBatch? {
        val batch = current ?: return null
        if (claimed || batch.id != id) return null
        claimed = true
        return batch
    }

    @Synchronized fun cancel(serverId: String? = null, id: String? = null): OfflineBatch? {
        val batch = current ?: return null
        if (id != null && batch.id != id) return null
        if (serverId != null && batch.request.tracks.none { it.remoteServerId == serverId }) return null
        batch.cancel()
        if (!claimed) finish(batch)
        else if (serverId == null) {
            // User retries need not wait for network cancellation. The cache writer mutex serializes
            // the actual writes. Keep every retiring writer reachable until account detach can join it.
            draining.add(batch)
            current = null
        }
        return batch
    }

    @Synchronized fun drainingFor(serverId: String): List<OfflineBatch> =
        draining.filter { batch -> batch.request.tracks.any { it.remoteServerId == serverId } }

    // A canceled writer may still be closing files even after its progress card disappeared.
    @Synchronized fun busyTrackKeys(): Set<String> = buildSet {
        current?.request?.tracks?.mapTo(this) { it.stableKey }
        draining.forEach { batch -> batch.request.tracks.mapTo(this) { it.stableKey } }
    }

    @Synchronized fun isLatest(id: String): Boolean = latestId == id
    @Synchronized fun hasBatch(): Boolean = current != null

    @Synchronized fun finish(batch: OfflineBatch) {
        if (current === batch) current = null
        draining.remove(batch)
        batch.finished.complete(Unit)
    }
}

/** A stale start/cancel intent must not finish a newer Android service start. */
internal class OfflineServiceStarts {
    var lastStartId = 0
        private set
    var owner: OfflineBatch? = null
        private set

    fun started(startId: Int, batch: OfflineBatch?) {
        lastStartId = startId
        if (batch != null) owner = batch
    }

    fun <T : Any> promote(start: () -> T): T? = try {
        start()
    } catch (_: Exception) {
        null
    }

    fun finished(batch: OfflineBatch): Boolean {
        if (owner !== batch) return false
        owner = null
        return true
    }

    fun stopIdIfIdle(hasPending: Boolean): Int? =
        lastStartId.takeIf { owner == null && !hasPending && it > 0 }
}

/**
 * Process-scoped state bridge between [MusicViewModel] and [OfflineDownloadService].
 * Survives Activity / ViewModel destruction so album & playlist offline caching continues
 * cleanly in the background even when no music is playing.
 */
object OfflineDownloadManager {

    private val _progress = MutableStateFlow(OfflineDownloadProgress())
    val progress: StateFlow<OfflineDownloadProgress> = _progress.asStateFlow()

    private val _events = MutableSharedFlow<OfflineDownloadEvent>(
        extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val events: SharedFlow<OfflineDownloadEvent> = _events.asSharedFlow()

    private val queue = OfflineBatchQueue()

    fun enqueue(
        context: Context,
        label: String,
        tracks: List<Track>,
        servers: List<RemoteServerConfig>,
        offlineQuality: CellularBitratePolicy
    ): Boolean {
        if (_progress.value.active) return false
        val remoteOnly = tracks.filter {
            it.isRemoteStream && WebDavMediaRoute.canAccess(it, servers)
        }.distinctBy { it.stableKey }
        if (remoteOnly.isEmpty()) return false

        val request = OfflineDownloadRequest(
            label = label,
            tracks = remoteOnly,
            servers = servers.filter { server -> remoteOnly.any { it.remoteServerId == server.id } },
            offlineQuality = offlineQuality
        )
        val accepted = queue.enqueue(request) { id ->
            val intent = Intent(context.applicationContext, OfflineDownloadService::class.java).apply {
                action = OfflineDownloadService.ACTION_START
                putExtra(OfflineDownloadService.EXTRA_BATCH_ID, id)
            }
            ContextCompat.startForegroundService(context.applicationContext, intent) != null
        }
        if (!accepted) return false

        val first = remoteOnly.first()
        _progress.value = OfflineDownloadProgress(
            active = true,
            label = label,
            completed = 0,
            total = remoteOnly.size,
            currentTrackTitle = first.title,
            currentTrackKey = first.stableKey,
            currentTrackArtist = first.artist,
            currentTrackPercent = 0,
            overallPercent = 0,
            bytesCached = 0L,
            totalBytes = 0L,
            trackKeys = remoteOnly.map { it.stableKey }.toSet(),
            pendingTracks = remoteOnly
        )
        return true
    }

    fun cancel(context: Context, id: String? = null) {
        val batch = queue.cancel(id = id) ?: return
        resetProgress()
        OfflineCacheNotificationHelper.cancel(context.applicationContext)
        if (batch.finished.isCompleted) report(batch, 0, null)
    }

    // Never wait under the repository lock. Include user-canceled writers still unwinding.
    suspend fun detachServer(context: Context, serverId: String) = withContext(Dispatchers.Main.immediate) {
        val active = queue.cancel(serverId)
        if (active != null) {
            resetProgress()
            OfflineCacheNotificationHelper.cancel(context.applicationContext)
        }
        queue.drainingFor(serverId).forEach { it.finished.await() }
        active?.finished?.await()
        Unit
    }

    fun isLatest(event: OfflineDownloadEvent.BatchFinished) = queue.isLatest(event.batchId)
    internal fun busyTrackKeys() = queue.busyTrackKeys()
    internal fun hasBatch() = queue.hasBatch()
    internal fun takePendingRequest(id: String?): OfflineBatch? = queue.claim(id)

    internal fun finish(batch: OfflineBatch, count: Int, failure: String?): Boolean {
        queue.finish(batch)
        if (!queue.isLatest(batch.id)) return false
        resetProgress()
        report(batch, count, failure)
        return true
    }

    private fun report(batch: OfflineBatch, count: Int, failure: String?) {
        val request = batch.request
        emitEvent(OfflineDownloadEvent.BatchFinished(
            request.label, count, request.tracks.size, batch.canceled.get(), batch.id, failure
        ))
    }

    internal fun updateProgress(batch: OfflineBatch, transform: (OfflineDownloadProgress) -> OfflineDownloadProgress) {
        if (!batch.canceled.get() && queue.isLatest(batch.id)) _progress.value = transform(_progress.value)
    }

    private fun resetProgress() {
        _progress.value = OfflineDownloadProgress()
    }

    internal fun emitEvent(event: OfflineDownloadEvent) {
        _events.tryEmit(event)
    }
}

/**
 * Dedicated foreground service (`foregroundServiceType="dataSync"`) executing explicit offline
 * audio downloads so large albums and playlists keep downloading when backgrounded or locked.
 */
class OfflineDownloadService : Service() {

    companion object {
        const val ACTION_START = "com.starchord.app.action.OFFLINE_DOWNLOAD_START"
        const val ACTION_CANCEL = "com.starchord.app.action.OFFLINE_DOWNLOAD_CANCEL"
        internal const val EXTRA_BATCH_ID = "batchId"
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val starts = OfflineServiceStarts()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getStringExtra(EXTRA_BATCH_ID)
        val batch = if (intent?.action == ACTION_START) OfflineDownloadManager.takePendingRequest(id) else null
        starts.started(startId, batch)
        when {
            batch != null -> startBatch(batch)
            intent?.action == ACTION_CANCEL && id != null -> OfflineDownloadManager.cancel(this, id)
        }
        if (batch == null) stopIfIdle()
        return START_NOT_STICKY
    }

    private fun enterForeground(request: OfflineDownloadRequest, id: String): PendingIntent {
        val intent = Intent(this, OfflineDownloadService::class.java).apply {
            action = ACTION_CANCEL
            data = "starchord:offline/$id".toUri()
            putExtra(EXTRA_BATCH_ID, id)
        }
        val cancelPendingIntent = PendingIntent.getService(
            this, 0, intent, PendingIntent.FLAG_IMMUTABLE
        )
        val first = request.tracks.first()
        val initialNotification = OfflineCacheNotificationHelper.buildProgressNotification(
            context = this,
            currentTrackTitle = first.title,
            completedTracks = 0,
            totalTracks = request.tracks.size,
            currentTrackPercent = 0,
            overallPercent = 0,
            bytesCached = 0L,
            totalBytes = 0L,
            cancelPendingIntent = cancelPendingIntent
        )
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else 0
        ServiceCompat.startForeground(this, OfflineCacheNotificationHelper.NOTIFICATION_ID, initialNotification, type)
        return cancelPendingIntent
    }

    private fun startBatch(batch: OfflineBatch) {
        val request = batch.request
        val cancelFlag = batch.canceled
        val appRepo = (application as? VinylApplication)?.stateRepository
        serviceScope.launch {
            var okCount = 0
            var failure: String? = null
            try {
                val cancelPendingIntent = starts.promote { enterForeground(request, batch.id) }
                if (cancelPendingIntent == null) {
                    failure = "无法开启前台下载，请返回应用后重试"
                    return@launch
                }
                if (appRepo == null || !appRepo.isWritable) {
                    failure = "本机存储不可用，下载已停止"
                    return@launch
                }
                okCount = AudioCacheHolder.preCacheTracks(
                    context = applicationContext,
                    tracks = request.tracks,
                    servers = request.servers,
                    offlineQuality = request.offlineQuality,
                    batch = batch,
                    onProgress = { upd ->
                        if (!appRepo.isWritable) cancelFlag.set(true)
                        serviceScope.launch progress@{
                            if (starts.owner !== batch || cancelFlag.get()) return@progress
                            OfflineDownloadManager.updateProgress(batch) { cur ->
                                cur.copy(
                                    active = true,
                                    completed = upd.completedTracks,
                                    total = upd.totalTracks,
                                    currentTrackTitle = upd.currentTrack.title,
                                    currentTrackKey = upd.currentTrack.stableKey,
                                    pendingTracks = request.tracks.subList(upd.completedTracks, request.tracks.size),
                                    currentTrackArtist = upd.currentTrack.artist,
                                    currentTrackPercent = upd.currentTrackPercent,
                                    overallPercent = upd.overallPercent,
                                    bytesCached = upd.bytesCached,
                                    totalBytes = upd.totalBytes
                                )
                            }
                            OfflineCacheNotificationHelper.showProgress(
                                context = applicationContext,
                                currentTrackTitle = upd.currentTrack.title,
                                completedTracks = upd.completedTracks,
                                totalTracks = upd.totalTracks,
                                currentTrackPercent = upd.currentTrackPercent,
                                overallPercent = upd.overallPercent,
                                bytesCached = upd.bytesCached,
                                totalBytes = upd.totalBytes,
                                cancelPendingIntent = cancelPendingIntent
                            )
                        }
                    },
                    commitTrack = { finishedTrack ->
                        val key = finishedTrack.stableKey
                        val saved = appRepo.updateLightState { state ->
                            if (cancelFlag.get() || !WebDavMediaRoute.canAccess(finishedTrack, state.remoteServers)) state
                            else state.copy(explicitOfflineTrackKeys = state.explicitOfflineTrackKeys + key)
                        }
                        val committed = !cancelFlag.get() && appRepo.isWritable &&
                            WebDavMediaRoute.canAccess(finishedTrack, saved.remoteServers) &&
                            key in saved.explicitOfflineTrackKeys
                        if (!committed && !cancelFlag.get()) failure = "未能保存下载记录，已停止下载"
                        committed
                    },
                    onCommitted = { track ->
                        if (!cancelFlag.get()) OfflineDownloadManager.emitEvent(OfflineDownloadEvent.TrackCached(track.stableKey))
                    }
                )
            } catch (canceled: CancellationException) {
                batch.cancel()
                throw canceled
            } catch (_: Exception) {
                failure = "下载中断，请检查网络和存储空间后重试"
            } finally {
                val ownedStart = starts.finished(batch)
                val latest = OfflineDownloadManager.finish(batch, okCount, failure)
                if (ownedStart) stopIfIdle()
                if (latest && !cancelFlag.get() && failure == null) {
                    OfflineCacheNotificationHelper.showCompleted(
                        context = applicationContext,
                        label = request.label,
                        succeededCount = okCount,
                        totalCount = request.tracks.size
                    )
                }
            }
        }
    }

    private fun stopIfIdle() {
        val startId = starts.stopIdIfIdle(OfflineDownloadManager.hasBatch()) ?: return
        if (!stopSelfResult(startId)) return
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        OfflineCacheNotificationHelper.cancel(applicationContext)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        if (startId != starts.lastStartId) return
        starts.owner?.let { OfflineDownloadManager.cancel(this, it.id) }
        stopSelfResult(startId)
    }

    override fun onDestroy() {
        starts.owner?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }
}
