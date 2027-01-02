package com.starchord.app.player

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSourceException
import com.starchord.app.VinylApplication
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import coil3.SingletonImageLoader
import com.starchord.app.BuildConfig
import com.starchord.app.core.model.CellularBitratePolicy
import com.starchord.app.data.limitQuality
import com.starchord.app.core.model.OfflineCacheLimitPolicy
import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.core.remote.SubsonicProtocol
import com.starchord.app.data.RemoteAuthRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.util.TreeSet
import kotlin.math.roundToInt

data class CacheStats(
    val audioCacheBytes: Long = 0L,
    val imageCacheBytes: Long = 0L
) {
    val totalBytes: Long get() = audioCacheBytes + imageCacheBytes
}

data class ResolvedStreamSpec(
    val uri: String,
    val cacheKey: String,
    val isAlreadyCached: Boolean
)

data class OfflineCacheProgressUpdate(
    val completedTracks: Int,
    val totalTracks: Int,
    val currentTrack: Track,
    val bytesCached: Long,
    val totalBytes: Long,
    val currentTrackPercent: Int,
    val overallPercent: Int
)

@OptIn(UnstableApi::class)
object AudioCacheHolder {

    private val cacheEvictor = DynamicLruCacheEvictor(Long.MAX_VALUE)
    private val maintenance = OfflineCacheMaintenance()
    private val unavailable = ResolvedStreamSpec("", "", isAlreadyCached = false)

    @Volatile
    private var simpleCache: SimpleCache? = null

    private val completeIndex = CompleteCacheIndex()
    val cacheIndexVersion = completeIndex.version

    fun configureCacheLimit(policy: OfflineCacheLimitPolicy) {
        cacheEvictor.updateMaxBytes(policy.maxBytes)
    }

    /** O(1) view shared by the UI, queue builder and playback router. */
    fun getCachedCompleteKeyMap(): Map<String, String> = completeIndex.selected

    /** Warms SimpleCache and refreshes the in-memory completed cache key index strictly on IO. */
    suspend fun warmAndRefreshCompleteCacheKeyMap(context: Context): Map<String, String> = withContext(Dispatchers.IO) {
        buildCompleteCacheKeyMap(context)
    }

    val sharedOkHttpClient: OkHttpClient get() = RemoteAuthRegistry.publicClient

    fun getAudioCacheDir(context: Context): File = File(context.cacheDir, "audio_cache")
    fun getImageCacheDir(context: Context): File = File(context.cacheDir, "image_cache")

    fun getSimpleCache(context: Context): SimpleCache {
        simpleCache?.let { return it }
        return synchronized(this) {
            simpleCache ?: run {
                val dir = getAudioCacheDir(context.applicationContext).apply { mkdirs() }
                val dbProvider = StandaloneDatabaseProvider(context.applicationContext)
                SimpleCache(dir, cacheEvictor, dbProvider).also {
                    simpleCache = it
                }
            }
        }
    }

    private fun upstream(client: OkHttpClient, listener: TransferListener? = null) =
        OkHttpDataSource.Factory(client)
            .setUserAgent("StarChord/${BuildConfig.VERSION_NAME} (Android; Media3)")
            .apply { if (listener != null) setTransferListener(listener) }

    /** Only explicit downloads can write. A missing playback span must never use another format's bytes. */
    private fun downloadFactory(context: Context, client: OkHttpClient) = CacheDataSource.Factory()
        .setCache(getSimpleCache(context.applicationContext))
        .setUpstreamDataSourceFactory(upstream(client))

    fun playbackKey(track: Track, cacheKey: String, servers: List<RemoteServerConfig>): String =
        WebDavMediaRoute.playbackKey(track, cacheKey, servers)

    fun cacheKeyFor(track: Track, variant: String = "raw"): String {
        return if (track.sourceType == TrackSourceType.NAVIDROME_SUBSONIC) {
            "${track.stableKey}:$variant"
        } else {
            track.stableKey
        }
    }

    fun isCacheKeyComplete(cache: SimpleCache, cacheKey: String): Boolean {
        val contentLength = ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
        if (contentLength <= 0L) return false
        if (!cache.isCached(cacheKey, 0L, contentLength)) return false
        // The OS may have reclaimed a file before SimpleCache has received an eviction callback.
        return cache.getCachedSpans(cacheKey).all { span ->
            span.file?.length() == span.length && span.length > 0L
        }
    }

    private fun readable(cache: SimpleCache, cacheKey: String): Boolean = synchronized(cache) {
        completeIndex.isReadable(cacheKey) {
            runCatching { isCacheKeyComplete(cache, cacheKey) }.getOrDefault(false)
        }
    }

    fun buildCompleteCacheKeyMap(context: Context): Map<String, String> {
        val cache = runCatching { getSimpleCache(context) }.getOrNull() ?: return emptyMap()
        repeat(2) {
            val refreshed = runCatching {
                completeIndex.refresh {
                    cache.keys.filter { key ->
                        offlineBaseKey(key) != null && runCatching { isCacheKeyComplete(cache, key) }.getOrDefault(false)
                    }
                }
            }.getOrDefault(false)
            if (refreshed) return completeIndex.selected
        }
        return completeIndex.selected
    }

    fun resolveStreamSpecFast(
        track: Track,
        servers: List<RemoteServerConfig>,
        isOnWifi: Boolean,
        completeCacheKeyMap: Map<String, String>,
        timeOffsetSeconds: Int = 0
    ): ResolvedStreamSpec {
        if (!track.isRemoteStream) {
            return ResolvedStreamSpec(uri = track.uri, cacheKey = track.stableKey, isAlreadyCached = true)
        }
        if (!WebDavMediaRoute.canAccess(track, servers)) return unavailable
        val completedKey = completeCacheKeyMap[track.stableKey]?.takeIf { key ->
            offlineBaseKey(key) == track.stableKey
        }
        val server = servers.firstOrNull { it.id == track.remoteServerId }
        val policy = track.limitQuality(server?.streamPolicy(isOnWifi) ?: CellularBitratePolicy.RAW_LOSSLESS)
        val variant = SubsonicProtocol.buildVariantKeyForPolicy(policy)
        val useServerOffset = completedKey == null && timeOffsetSeconds > 0 && variant.startsWith("mp3_")
        val liveUri = SubsonicProtocol.resolveUriForPolicy(
            track, servers, policy, timeOffsetSeconds = if (useServerOffset) timeOffsetSeconds else 0
        )
        if (completedKey != null) {
            return ResolvedStreamSpec(uri = liveUri, cacheKey = completedKey, isAlreadyCached = true)
        }
        val baseCacheKey = cacheKeyFor(track, variant)
        val finalCacheKey = if (useServerOffset) "$baseCacheKey@t$timeOffsetSeconds" else baseCacheKey
        return ResolvedStreamSpec(
            uri = liveUri,
            cacheKey = finalCacheKey,
            isAlreadyCached = false
        )
    }

    fun createRoutingDataSourceFactory(
        context: Context,
        networkTransferListener: TransferListener
    ): DataSource.Factory {
        val appContext = context.applicationContext
        val cache = getSimpleCache(appContext)
        val cacheOnly = CacheDataSource.Factory().setCache(cache).setCacheWriteDataSinkFactory(null)
        val localFactory = DefaultDataSource.Factory(appContext)
        val httpFactory = upstream(sharedOkHttpClient, networkTransferListener)
        val network = (appContext as VinylApplication).playbackNetwork
        return DataSource.Factory {
            RoutingMediaDataSource(
                httpFactory = httpFactory,
                network = network,
                localFactory = localFactory,
                cacheFactory = cacheOnly,
                canReadCache = { key -> readable(cache, key) },
                accountSource = { client -> upstream(client, networkTransferListener).createDataSource() }
            )
        }
    }

    fun resolveOfflineCacheSpec(
        context: Context,
        track: Track,
        servers: List<RemoteServerConfig>,
        offlineQuality: CellularBitratePolicy
    ): ResolvedStreamSpec {
        if (!track.isRemoteStream) {
            return ResolvedStreamSpec(uri = track.uri, cacheKey = track.stableKey, isAlreadyCached = true)
        }
        if (!WebDavMediaRoute.canAccess(track, servers)) return unavailable
        val uri = SubsonicProtocol.resolveUriForPolicy(track, servers, offlineQuality)
        val variant = if (track.sourceType == TrackSourceType.NAVIDROME_SUBSONIC) {
            SubsonicProtocol.buildVariantKeyForPolicy(offlineQuality)
        } else {
            "raw"
        }
        val targetKey = cacheKeyFor(track, variant)
        val cache = runCatching { getSimpleCache(context) }.getOrNull()
        val alreadyDone = cache != null && runCatching { isCacheKeyComplete(cache, targetKey) }.getOrDefault(false)
        return ResolvedStreamSpec(
            uri = uri,
            cacheKey = targetKey,
            isAlreadyCached = alreadyDone
        )
    }

    internal suspend fun preCacheTracks(
        context: Context,
        tracks: List<Track>,
        servers: List<RemoteServerConfig>,
        offlineQuality: CellularBitratePolicy,
        batch: OfflineBatch,
        onProgress: (OfflineCacheProgressUpdate) -> Unit,
        commitTrack: suspend (Track) -> Boolean,
        onCommitted: (Track) -> Unit = {}
    ): Int = maintenance.download {
        try {
            downloadTracks(context, tracks, servers, offlineQuality, batch, onProgress, commitTrack, onCommitted)
        } finally {
            buildCompleteCacheKeyMap(context)
        }
    }

    private suspend fun downloadTracks(
        context: Context,
        tracks: List<Track>,
        servers: List<RemoteServerConfig>,
        offlineQuality: CellularBitratePolicy,
        batch: OfflineBatch,
        onProgress: (OfflineCacheProgressUpdate) -> Unit,
        commitTrack: suspend (Track) -> Boolean,
        onCommitted: (Track) -> Unit
    ): Int {
        val cancelFlag = batch.canceled
        val remoteTracks = tracks.filter { it.isRemoteStream }
        if (remoteTracks.isEmpty()) return 0

        val cache = getSimpleCache(context)
        var succeeded = 0
        val total = remoteTracks.size

        remoteTracks.forEachIndexed { idx, track ->
            if (cancelFlag.get()) return succeeded

            val effectiveQuality = track.limitQuality(offlineQuality)
            val streamSpec = resolveOfflineCacheSpec(context, track, servers, effectiveQuality)
            onProgress(
                OfflineCacheProgressUpdate(
                    completedTracks = idx,
                    totalTracks = total,
                    currentTrack = track,
                    bytesCached = 0L,
                    totalBytes = 0L,
                    currentTrackPercent = if (streamSpec.isAlreadyCached) 100 else 0,
                    overallPercent = ((idx * 100f) / total).roundToInt().coerceIn(0, 100)
                )
            )

            val ok = if (streamSpec.isAlreadyCached) {
                true
            } else if (streamSpec.uri.startsWith("http://", true) || streamSpec.uri.startsWith("https://", true)) {
                val client = WebDavMediaRoute.downloadClient(track, servers) ?: return@forEachIndexed
                var lastEmitNs = 0L
                val progressListener = CacheWriter.ProgressListener { requestLength, bytesCached, _ ->
                    if (cancelFlag.get()) throw java.io.InterruptedIOException("Offline cache canceled")
                    val now = System.nanoTime()
                    val pct = if (requestLength > 0L) {
                        ((bytesCached * 100.0) / requestLength).roundToInt().coerceIn(0, 100)
                    } else {
                        0
                    }
                    if (now - lastEmitNs >= 180_000_000L || pct == 100) {
                        lastEmitNs = now
                        val overall = (((idx + pct / 100f) / total) * 100f).roundToInt().coerceIn(0, 100)
                        onProgress(
                            OfflineCacheProgressUpdate(
                                completedTracks = idx,
                                totalTracks = total,
                                currentTrack = track,
                                bytesCached = bytesCached,
                                totalBytes = requestLength.coerceAtLeast(0L),
                                currentTrackPercent = pct,
                                overallPercent = overall
                            )
                        )
                    }
                }
                val result = runCatching {
                    val expectsMp3 = effectiveQuality != CellularBitratePolicy.RAW_LOSSLESS
                    val cancellable = client.newBuilder().addInterceptor { chain ->
                        batch.bindCall(chain.call())
                        val response = chain.proceed(chain.request())
                        if (expectsMp3) requireOfflineMp3(response) else response
                    }.build()
                    val cacheDataSource = downloadFactory(context, cancellable)
                        .createDataSourceForDownloading()
                    val dataSpec = DataSpec.Builder()
                        .setUri(streamSpec.uri.toUri())
                        .setKey(streamSpec.cacheKey)
                        .build()
                    val writer = CacheWriter(cacheDataSource, dataSpec, null, progressListener)
                    batch.bindWriter(writer::cancel)
                    try {
                        // The single writer must not evict the previous variant while validating its replacement.
                        cacheEvictor.replacing = streamSpec.cacheKey
                        writer.cache()
                        !cancelFlag.get() && isCacheKeyComplete(cache, streamSpec.cacheKey)
                    } finally {
                        cacheEvictor.replacing = null
                        batch.unbind()
                    }
                }.getOrDefault(false)

                if (!result && !cancelFlag.get() && WebDavMediaRoute.canAccess(track, servers)) {
                    runCatching { cache.removeResource(streamSpec.cacheKey) }
                }
                result
            } else {
                false
            }

            if (ok && !cancelFlag.get()) {
                // Do not remove a previous quality variant until the offline key is durable.
                if (!commitTrack(track)) {
                    cancelFlag.set(true)
                    return succeeded
                }
                // Never republish a download evicted or canceled during the durable state write.
                val indexed = synchronized(cache) {
                    if (cancelFlag.get() || !isCacheKeyComplete(cache, streamSpec.cacheKey)) false else {
                        completeIndex.add(streamSpec.cacheKey)
                        true
                    }
                }
                if (!indexed || cancelFlag.get()) return@forEachIndexed
                succeeded++
                onCommitted(track)
                if (!streamSpec.isAlreadyCached && !cancelFlag.get()) {
                    // Inspect this track's known variants, not the full disk index after every song.
                    for (oldKey in completeIndex.replaceable(track.stableKey, streamSpec.cacheKey)) {
                        synchronized(cache) {
                            if (!cancelFlag.get() && WebDavMediaRoute.canAccess(track, servers) &&
                                runCatching {
                                    isCacheKeyComplete(cache, streamSpec.cacheKey) && isCacheKeyComplete(cache, oldKey)
                                }.getOrDefault(false)
                            ) {
                                runCatching { cache.removeResource(oldKey) }
                            }
                        }
                    }
                }
            }
            // The next iteration reports its own title and index together, including after failures.
        }
        return succeeded
    }

    fun findCachedTrackKeys(
        context: Context,
        tracks: List<Track>,
        explicitOfflineKeys: Set<String>
    ): Set<String> {
        if (explicitOfflineKeys.isEmpty()) return emptySet()
        val complete = completeIndex.selected
        return tracks.asSequence().filter { track ->
            track.isRemoteStream && track.stableKey in explicitOfflineKeys &&
                track.stableKey in complete && WebDavMediaRoute.canAccess(track)
        }.mapTo(hashSetOf()) { it.stableKey }
    }

    /** Returns the song keys for which at least one variant could not be removed. */
    internal suspend fun removeCachedTracks(
        context: Context,
        keys: Set<String>,
        skip: (String) -> Boolean
    ): Set<String> = withContext(Dispatchers.IO) {
            val cache = runCatching { getSimpleCache(context) }.getOrNull() ?: return@withContext keys
            val resources = runCatching { cache.keys.toList() }.getOrNull() ?: return@withContext keys
            removeDownloadFiles(keys, resources, skip) { resource ->
                runCatching {
                    cache.removeResource(resource)
                    cache.getCachedSpans(resource).isEmpty()
                }.getOrDefault(false)
            }
        }

    /** Called only while the repository holds the verified offline-key snapshot. */
    suspend fun purgeUnrequestedAudioCache(
        context: Context,
        explicitOfflineKeys: Set<String>
    ) = withContext(Dispatchers.IO) {
        maintenance.cleanIfIdle(explicitOfflineKeys) {
            val cache = runCatching { getSimpleCache(context) }.getOrNull() ?: return@cleanIfIdle
            val keys = runCatching { cache.keys.toList() }.getOrNull() ?: return@cleanIfIdle
            for (key in keys) {
                runCatching {
                    val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
                    if (length <= 0L) return@runCatching
                    val cached = cache.getCachedBytes(key, 0L, length)
                    if (maintenance.canPrune(key, explicitOfflineKeys, length, cached)) {
                        cache.removeResource(key)
                    }
                }
            }
        }
    }

    suspend fun computeCacheStats(context: Context): CacheStats = withContext(Dispatchers.IO) {
        val audioBytes = directorySizeBytes(getAudioCacheDir(context))
        val imageBytes = directorySizeBytes(getImageCacheDir(context))
        CacheStats(audioCacheBytes = audioBytes, imageCacheBytes = imageBytes)
    }

    suspend fun clearAllCaches(context: Context): CacheStats = withContext(Dispatchers.IO) {
        runCatching {
            val cache = getSimpleCache(context)
            cache.keys.toList().forEach { key ->
                runCatching { cache.removeResource(key) }
            }
        }
        buildCompleteCacheKeyMap(context)
        clearCoverCache(context)
    }

    suspend fun clearCoverCache(context: Context): CacheStats = withContext(Dispatchers.IO) {
        runCatching {
            val loader = SingletonImageLoader.get(context)
            loader.memoryCache?.clear()
            loader.diskCache?.clear()
        }
        computeCacheStats(context)
    }

    private fun directorySizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        var total = 0L
        dir.walkTopDown().forEach { file ->
            if (file.isFile) total += file.length()
        }
        return total
    }

    private class RoutingMediaDataSource(
        private val httpFactory: DataSource.Factory,
        private val network: PlaybackNetwork,
        private val localFactory: DataSource.Factory,
        private val cacheFactory: DataSource.Factory,
        private val canReadCache: (String) -> Boolean,
        private val accountSource: (OkHttpClient) -> DataSource
    ) : DataSource {
        private var active: DataSource? = null
        private var streaming = false

        private fun checkAccess() {
            val access = network.access.value
            if (streaming && !access.permitsStreaming) {
                val code = if (access.type == LinkType.OFFLINE) PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
                    else PlaybackException.ERROR_CODE_IO_NO_PERMISSION
                throw DataSourceException("Audio network policy", code)
            }
        }
        private var account: WebDavMediaRoute? = null
        private val listeners = mutableSetOf<TransferListener>()

        override fun addTransferListener(transferListener: TransferListener) {
            if (listeners.add(transferListener)) active?.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val scheme = dataSpec.uri.scheme?.lowercase()
            val isHttp = scheme == "http" || scheme == "https"
            val route = WebDavMediaRoute.forPlayback(dataSpec.key, dataSpec.uri.toString())
            route?.requireCurrent()
            account = route
            val cacheKey = route?.cacheKey ?: dataSpec.key
            val useCache = isHttp && cacheKey != null && canReadCache(cacheKey)
            // Enforce at the actual upstream boundary, including next-item preloading,
            // cache eviction between queue construction and open, and notification controls.
            streaming = !useCache && (isHttp || route != null)
            if (streaming) {
                network.refresh()
                checkAccess()
            }
            val chosen = when {
                useCache -> cacheFactory.createDataSource()
                route != null -> accountSource(route.client ?: throw java.io.IOException("曲库连接失效"))
                isHttp -> httpFactory.createDataSource()
                else -> localFactory.createDataSource()
            }
            listeners.forEach(chosen::addTransferListener)
            active = chosen
            val length = chosen.open(
                if (route == null) dataSpec else dataSpec.buildUpon().setKey(route.cacheKey).build()
            )
            route?.requireCurrent()
            // Some servers ignore the requested conversion and send the full lossless stream.
            // Stop at the headers, before the decoder starts filling its playback buffer.
            if (isHttp && !useCache && route?.cacheKey?.startsWith("NAVIDROME_SUBSONIC:") == true &&
                dataSpec.uri.getQueryParameter("format") == "mp3"
            ) {
                val type = chosen.responseHeaders.entries.firstOrNull {
                    it.key.equals("Content-Type", ignoreCase = true)
                }?.value?.firstOrNull()?.substringBefore(';')?.trim()?.lowercase()
                if (type in setOf("audio/flac", "audio/x-flac", "audio/wav", "audio/x-wav", "audio/vnd.wave") ||
                    (length == 0L && dataSpec.position == 0L)
                ) {
                    throw ParserException.createForUnsupportedContainerFeature("Requested MP3 stream unavailable")
                }
            }
            return length
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            account?.requireCurrent()
            if (streaming) checkAccess()
            val count = active?.read(buffer, offset, length) ?: -1
            account?.requireCurrent()
            return count
        }

        override fun getUri(): Uri? = active?.uri

        override fun getResponseHeaders(): MutableMap<String, MutableList<String>> {
            return active?.responseHeaders ?: mutableMapOf()
        }

        override fun close() {
            active?.close()
            active = null
            streaming = false
            account = null
        }
    }

    /**
     * Runtime-configurable LRU CacheEvictor supporting 1 GB / 2 GB / 5 GB / Unlimited (`Long.MAX_VALUE`)
     * without recreating or relocking [SimpleCache].
     */
    private class DynamicLruCacheEvictor(initialMaxBytes: Long) : CacheEvictor {
        @Volatile
        private var maxBytes: Long = initialMaxBytes
        @Volatile
        var replacing: String? = null

        private val leastRecentlyUsed = TreeSet<CacheSpan> { a, b ->
            val diff = a.lastTouchTimestamp - b.lastTouchTimestamp
            if (diff == 0L) a.compareTo(b) else if (diff < 0L) -1 else 1
        }
        private var currentSize: Long = 0L

        fun updateMaxBytes(newMaxBytes: Long) {
            maxBytes = newMaxBytes
        }

        override fun requiresCacheSpanTouches(): Boolean = true

        // Opening the existing directory must never evict audio. Apply the configured limit on writes.
        private var initialized = false

        override fun onCacheInitialized() {
            initialized = true
        }

        override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
            if (length != C.LENGTH_UNSET.toLong() && length > 0L) {
                evictCache(cache, length)
            }
        }

        override fun onSpanAdded(cache: Cache, span: CacheSpan) {
            leastRecentlyUsed.add(span)
            currentSize += span.length
            if (initialized) evictCache(cache, 0L)
        }

        override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
            completeIndex.removed(span.key)
            if (leastRecentlyUsed.remove(span)) {
                currentSize = (currentSize - span.length).coerceAtLeast(0L)
            }
        }

        override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
            if (leastRecentlyUsed.remove(oldSpan)) leastRecentlyUsed.add(newSpan)
        }

        private fun evictCache(cache: Cache, requiredSpace: Long) {
            val limit = maxBytes
            if (limit == Long.MAX_VALUE) return
            while (currentSize + requiredSpace > limit && leastRecentlyUsed.isNotEmpty()) {
                val replacement = replacing
                val oldest = if (replacement == null) leastRecentlyUsed.first() else {
                    val base = offlineBaseKey(replacement)
                    leastRecentlyUsed.firstOrNull { it.key == replacement || offlineBaseKey(it.key) != base } ?: break
                }
                cache.removeSpan(oldest)
            }
        }
    }
}
