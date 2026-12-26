package com.starchord.app.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ParserException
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
import com.starchord.app.core.model.OfflineCacheLimitPolicy
import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.core.remote.SubsonicProtocol
import com.starchord.app.data.RemoteAuthRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.io.File
import java.util.TreeSet
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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

    private val cacheEvictor = DynamicLruCacheEvictor(OfflineCacheLimitPolicy.GB_2.maxBytes)

    @Volatile
    private var simpleCache: SimpleCache? = null

    @Volatile
    private var completeCacheKeyMapSnapshot: Map<String, String> = emptyMap()

    fun configureCacheLimit(policy: OfflineCacheLimitPolicy) {
        cacheEvictor.updateMaxBytes(policy.maxBytes)
    }

    /** O(1) lock-free memory snapshot safe for UI/Main-thread queue building and seeking. */
    fun getCachedCompleteKeyMap(): Map<String, String> = completeCacheKeyMapSnapshot

    /** Warms SimpleCache and refreshes the in-memory completed cache key index strictly on IO. */
    suspend fun warmAndRefreshCompleteCacheKeyMap(context: Context): Map<String, String> = withContext(Dispatchers.IO) {
        buildCompleteCacheKeyMap(context)
    }

    val sharedOkHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(5, 45, TimeUnit.SECONDS))
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .addInterceptor { chain ->
                val original = chain.request()
                val existingAuth = original.header("Authorization")
                val injectedAuth = if (existingAuth == null) {
                    RemoteAuthRegistry.authHeaderForUrl(original.url.toString())
                } else {
                    null
                }
                if (injectedAuth != null) {
                    chain.proceed(original.newBuilder().header("Authorization", injectedAuth).build())
                } else {
                    chain.proceed(original)
                }
            }
            .build()
    }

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

    /**
     * Builds a Media3 [CacheDataSource.Factory].
     * - When [allowCacheWrite] is `false` (playback mode), ExoPlayer reads from explicit offline cache
     *   if available, and otherwise streams directly online WITHOUT silently caching tracks to disk.
     * - When [allowCacheWrite] is `true` (explicit download mode), writes downloaded audio into [SimpleCache].
     */
    fun createHttpCacheDataSourceFactory(
        context: Context,
        networkTransferListener: TransferListener? = null,
        allowCacheWrite: Boolean = false
    ): CacheDataSource.Factory {
        val okHttpFactory = OkHttpDataSource.Factory(sharedOkHttpClient)
            .setUserAgent("StarChord/${BuildConfig.VERSION_NAME} (Android; Media3)")
            .apply {
                if (networkTransferListener != null) setTransferListener(networkTransferListener)
            }

        return CacheDataSource.Factory()
            .setCache(getSimpleCache(context.applicationContext))
            .setUpstreamDataSourceFactory(okHttpFactory)
            .apply {
                if (!allowCacheWrite) {
                    setCacheWriteDataSinkFactory(null)
                }
            }
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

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
        val cachedBytes = cache.getCachedBytes(cacheKey, 0L, contentLength)
        return cachedBytes >= contentLength
    }

    fun findBestCompleteCacheKey(context: Context, track: Track): String? {
        if (!track.isRemoteStream) return null
        val cache = runCatching { getSimpleCache(context) }.getOrNull() ?: return null
        val rawKey = cacheKeyFor(track, "raw")
        if (runCatching { isCacheKeyComplete(cache, rawKey) }.getOrDefault(false)) return rawKey
        if (rawKey != track.stableKey && runCatching { isCacheKeyComplete(cache, track.stableKey) }.getOrDefault(false)) {
            return track.stableKey
        }
        val prefix = "${track.stableKey}:"
        val matchingKeys = runCatching { cache.keys.filter { it.startsWith(prefix) } }.getOrDefault(emptyList())
        return matchingKeys.firstOrNull { key ->
            runCatching { isCacheKeyComplete(cache, key) }.getOrDefault(false)
        }
    }

    fun buildCompleteCacheKeyMap(context: Context): Map<String, String> {
        val cache = runCatching { getSimpleCache(context) }.getOrNull() ?: return emptyMap()
        val allKeys = runCatching { cache.keys.toList() }.getOrDefault(emptyList())
        if (allKeys.isEmpty()) {
            completeCacheKeyMapSnapshot = emptyMap()
            return emptyMap()
        }

        val result = HashMap<String, String>()
        for (key in allKeys) {
            val complete = runCatching { isCacheKeyComplete(cache, key) }.getOrDefault(false)
            if (!complete) continue
            val lastColon = key.lastIndexOf(':')
            val isVariantKey = lastColon > 0 && run {
                val suffix = key.substring(lastColon + 1)
                suffix == "raw" || suffix.startsWith("mp3_")
            }
            val baseKey = if (isVariantKey) key.substring(0, lastColon) else key
            val existing = result[baseKey]
            // Prefer raw lossless cache over transcoded cache if both exist
            if (existing == null || key.endsWith(":raw")) {
                result[baseKey] = key
            }
        }
        completeCacheKeyMapSnapshot = result
        return result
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
        val completedKey = completeCacheKeyMap[track.stableKey]
        if (completedKey != null) {
            val liveUri = SubsonicProtocol.resolvePlaybackUri(track, servers, isOnWifi)
            return ResolvedStreamSpec(uri = liveUri, cacheKey = completedKey, isAlreadyCached = true)
        }
        val variant = if (track.sourceType == TrackSourceType.NAVIDROME_SUBSONIC) {
            val server = servers.firstOrNull { it.id == track.remoteServerId }
            if (server != null) SubsonicProtocol.buildStreamVariantKey(server, isOnWifi) else "raw"
        } else {
            "raw"
        }
        val useServerOffset = timeOffsetSeconds > 0 && variant.startsWith("mp3_")
        val liveUri = SubsonicProtocol.resolvePlaybackUri(
            track = track,
            servers = servers,
            isOnWifi = isOnWifi,
            timeOffsetSeconds = if (useServerOffset) timeOffsetSeconds else 0
        )
        val baseCacheKey = cacheKeyFor(track, variant)
        val finalCacheKey = if (useServerOffset) "$baseCacheKey@t$timeOffsetSeconds" else baseCacheKey
        return ResolvedStreamSpec(
            uri = liveUri,
            cacheKey = finalCacheKey,
            isAlreadyCached = false
        )
    }

    fun resolveStreamSpec(
        context: Context,
        track: Track,
        servers: List<RemoteServerConfig>,
        isOnWifi: Boolean
    ): ResolvedStreamSpec {
        if (!track.isRemoteStream) {
            return ResolvedStreamSpec(uri = track.uri, cacheKey = track.stableKey, isAlreadyCached = true)
        }
        val liveUri = SubsonicProtocol.resolvePlaybackUri(track, servers, isOnWifi)
        val completedKey = findBestCompleteCacheKey(context, track)
        if (completedKey != null) {
            return ResolvedStreamSpec(uri = liveUri, cacheKey = completedKey, isAlreadyCached = true)
        }
        val variant = if (track.sourceType == TrackSourceType.NAVIDROME_SUBSONIC) {
            val server = servers.firstOrNull { it.id == track.remoteServerId }
            if (server != null) SubsonicProtocol.buildStreamVariantKey(server, isOnWifi) else "raw"
        } else {
            "raw"
        }
        return ResolvedStreamSpec(
            uri = liveUri,
            cacheKey = cacheKeyFor(track, variant),
            isAlreadyCached = false
        )
    }

    fun createRoutingDataSourceFactory(
        context: Context,
        networkTransferListener: TransferListener
    ): DataSource.Factory {
        val appContext = context.applicationContext
        // Read-only cache for playback: never auto-caches unrequested songs during normal streaming.
        val cacheFactory = createHttpCacheDataSourceFactory(
            context = appContext,
            networkTransferListener = networkTransferListener,
            allowCacheWrite = false
        )
        val localFactory = DefaultDataSource.Factory(appContext)

        return DataSource.Factory {
            RoutingMediaDataSource(
                httpDataSource = cacheFactory.createDataSource(),
                localDataSource = localFactory.createDataSource()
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

    suspend fun preCacheTracks(
        context: Context,
        tracks: List<Track>,
        servers: List<RemoteServerConfig>,
        offlineQuality: CellularBitratePolicy,
        cancelFlag: AtomicBoolean,
        onProgress: (OfflineCacheProgressUpdate) -> Unit,
        onTrackSucceeded: suspend (Track) -> Unit
    ): Int = withContext(Dispatchers.IO) {
        val remoteTracks = tracks.filter { it.isRemoteStream }
        if (remoteTracks.isEmpty()) return@withContext 0

        val cache = getSimpleCache(context)
        val cacheDataSource = createHttpCacheDataSourceFactory(
            context = context,
            allowCacheWrite = true
        ).createDataSourceForDownloading()

        var succeeded = 0
        val total = remoteTracks.size

        remoteTracks.forEachIndexed { idx, track ->
            if (cancelFlag.get()) return@withContext succeeded

            val streamSpec = resolveOfflineCacheSpec(context, track, servers, offlineQuality)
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
                    val dataSpec = DataSpec.Builder()
                        .setUri(Uri.parse(streamSpec.uri))
                        .setKey(streamSpec.cacheKey)
                        .build()
                    val writer = CacheWriter(cacheDataSource, dataSpec, null, progressListener)
                    writer.cache()
                    !cancelFlag.get() && isCacheKeyComplete(cache, streamSpec.cacheKey)
                }.getOrDefault(false)

                if (!result) {
                    // Clean up any partial bytes if canceled or failed mid-download
                    runCatching { cache.removeResource(streamSpec.cacheKey) }
                } else {
                    // Remove any previously cached quality variants of this track so disk space is never duplicated
                    val prefix = "${track.stableKey}:"
                    runCatching {
                        cache.keys
                            .filter { (it == track.stableKey || it.startsWith(prefix)) && it != streamSpec.cacheKey }
                            .forEach { oldKey -> runCatching { cache.removeResource(oldKey) } }
                    }
                }
                result
            } else {
                false
            }

            if (ok && !cancelFlag.get()) {
                succeeded++
                completeCacheKeyMapSnapshot = completeCacheKeyMapSnapshot + (track.stableKey to streamSpec.cacheKey)
                onTrackSucceeded(track)
            }
            // The next iteration reports its own title and index together, including after failures.
        }
        succeeded
    }

    fun findCachedTrackKeys(
        context: Context,
        tracks: List<Track>,
        explicitOfflineKeys: Set<String>
    ): Set<String> {
        if (explicitOfflineKeys.isEmpty()) return emptySet()
        val cache = runCatching { getSimpleCache(context) }.getOrNull() ?: return emptySet()
        val allKeys = runCatching { cache.keys.toList() }.getOrDefault(emptyList())
        if (allKeys.isEmpty()) return emptySet()

        val completedBaseKeys = HashSet<String>(allKeys.size)
        for (key in allKeys) {
            val complete = runCatching { isCacheKeyComplete(cache, key) }.getOrDefault(false)
            if (complete) {
                completedBaseKeys += key
                val lastColon = key.lastIndexOf(':')
                if (lastColon > 0) {
                    val suffix = key.substring(lastColon + 1)
                    if (suffix == "raw" || suffix.startsWith("mp3_")) {
                        completedBaseKeys += key.substring(0, lastColon)
                    }
                }
            }
        }
        if (completedBaseKeys.isEmpty()) return emptySet()

        val cachedTrackKeys = HashSet<String>()
        tracks.forEach { track ->
            if (track.isRemoteStream &&
                track.stableKey in explicitOfflineKeys &&
                track.stableKey in completedBaseKeys
            ) {
                cachedTrackKeys += track.stableKey
            }
        }
        return cachedTrackKeys
    }

    suspend fun removeCachedTrack(context: Context, track: Track) = withContext(Dispatchers.IO) {
        val cache = runCatching { getSimpleCache(context) }.getOrNull() ?: return@withContext
        val prefix = "${track.stableKey}:"
        val matching = runCatching {
            cache.keys.filter { it == track.stableKey || it.startsWith(prefix) }
        }.getOrDefault(emptyList())
        matching.forEach { key ->
            runCatching { cache.removeResource(key) }
        }
        completeCacheKeyMapSnapshot = completeCacheKeyMapSnapshot - track.stableKey
    }

    /**
     * Purges any leftover auto-cached audio spans from previous versions that were NOT explicitly
     * requested via the Offline Cache button.
     */
    suspend fun purgeUnrequestedAudioCache(
        context: Context,
        explicitOfflineKeys: Set<String>
    ) = withContext(Dispatchers.IO) {
        val cache = runCatching { getSimpleCache(context) }.getOrNull() ?: return@withContext
        val allKeys = runCatching { cache.keys.toList() }.getOrDefault(emptyList())
        for (key in allKeys) {
            val lastColon = key.lastIndexOf(':')
            val baseKey = if (lastColon > 0) {
                val suffix = key.substring(lastColon + 1)
                if (suffix == "raw" || suffix.startsWith("mp3_")) key.substring(0, lastColon) else key
            } else {
                key
            }
            if (baseKey !in explicitOfflineKeys && key !in explicitOfflineKeys) {
                runCatching { cache.removeResource(key) }
            }
        }
        buildCompleteCacheKeyMap(context)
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
        completeCacheKeyMapSnapshot = emptyMap()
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
        private val httpDataSource: DataSource,
        private val localDataSource: DataSource
    ) : DataSource {
        private var active: DataSource? = null

        override fun addTransferListener(transferListener: TransferListener) {
            httpDataSource.addTransferListener(transferListener)
            localDataSource.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val scheme = dataSpec.uri.scheme?.lowercase()
            val chosen = if (scheme == "http" || scheme == "https") httpDataSource else localDataSource
            active = chosen
            val length = chosen.open(dataSpec)
            // Some servers ignore the requested conversion and send the full lossless stream.
            // Stop at the headers, before the decoder starts filling its playback buffer.
            if (chosen === httpDataSource && dataSpec.key?.startsWith("NAVIDROME_SUBSONIC:") == true &&
                dataSpec.uri.getQueryParameter("format") == "mp3" &&
                dataSpec.key?.contains(":mp3_${dataSpec.uri.getQueryParameter("maxBitRate")}") == true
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
            return active?.read(buffer, offset, length) ?: -1
        }

        override fun getUri(): Uri? = active?.uri

        override fun getResponseHeaders(): MutableMap<String, MutableList<String>> {
            return active?.responseHeaders ?: mutableMapOf()
        }

        override fun close() {
            active?.close()
            active = null
        }
    }

    /**
     * Runtime-configurable LRU CacheEvictor supporting 1 GB / 2 GB / 5 GB / Unlimited (`Long.MAX_VALUE`)
     * without recreating or relocking [SimpleCache].
     */
    private class DynamicLruCacheEvictor(initialMaxBytes: Long) : CacheEvictor {
        @Volatile
        private var maxBytes: Long = initialMaxBytes

        private val leastRecentlyUsed = TreeSet<CacheSpan> { a, b ->
            val diff = a.lastTouchTimestamp - b.lastTouchTimestamp
            if (diff == 0L) a.compareTo(b) else if (diff < 0L) -1 else 1
        }
        private var currentSize: Long = 0L

        fun updateMaxBytes(newMaxBytes: Long) {
            maxBytes = newMaxBytes
        }

        override fun requiresCacheSpanTouches(): Boolean = true

        override fun onCacheInitialized() = Unit

        override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
            if (length != C.LENGTH_UNSET.toLong() && length > 0L) {
                evictCache(cache, length)
            }
        }

        override fun onSpanAdded(cache: Cache, span: CacheSpan) {
            leastRecentlyUsed.add(span)
            currentSize += span.length
            evictCache(cache, 0L)
        }

        override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
            if (leastRecentlyUsed.remove(span)) {
                currentSize = (currentSize - span.length).coerceAtLeast(0L)
            }
        }

        override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
            onSpanRemoved(cache, oldSpan)
            onSpanAdded(cache, newSpan)
        }

        private fun evictCache(cache: Cache, requiredSpace: Long) {
            val limit = maxBytes
            if (limit == Long.MAX_VALUE) return
            while (currentSize + requiredSpace > limit && leastRecentlyUsed.isNotEmpty()) {
                val oldest = leastRecentlyUsed.first()
                cache.removeSpan(oldest)
            }
        }
    }
}
