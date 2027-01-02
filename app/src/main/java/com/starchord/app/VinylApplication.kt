package com.starchord.app

import android.app.Application
import android.content.ContentUris
import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import androidx.core.net.toUri
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.Uri as CoilUri
import coil3.asImage
import coil3.decode.DataSource
import coil3.disk.DiskCache
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.Options
import coil3.request.crossfade
import com.starchord.app.data.AndroidAppUpdates
import com.starchord.app.data.AppStateRepository
import com.starchord.app.data.WebDavArtwork
import com.starchord.app.player.AudioCacheHolder
import com.starchord.app.player.PlaybackNetwork
import okio.Path.Companion.toOkioPath

class VinylApplication : Application(), SingletonImageLoader.Factory {

    internal val playbackNetwork by lazy { PlaybackNetwork(this) }
    internal val updates by lazy {
        check(BuildConfig.IN_APP_UPDATES)
        AndroidAppUpdates(this)
    }

    lateinit var stateRepository: AppStateRepository
        private set

    override fun onCreate() {
        super.onCreate()
        stateRepository = AppStateRepository(this)
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        val imageCacheDir = AudioCacheHolder.getImageCacheDir(this).apply { mkdirs() }
        return ImageLoader.Builder(context)
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, 0.22)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(imageCacheDir.toOkioPath())
                    .maxSizeBytes(96L * 1024L * 1024L)
                    .build()
            }
            .components {
                add(LocalAudioArtFetcher.Factory(applicationContext))
                add(WebDavArtwork.memoryKeyer)
                add(WebDavArtwork)
                add(
                    OkHttpNetworkFetcherFactory(
                        callFactory = { AudioCacheHolder.sharedOkHttpClient }
                    )
                )
            }
            .crossfade(true)
            .build()
    }
}

/**
 * Coil 3 custom fetcher for `local-audio-art://<mediaId>/<albumId>` URIs.
 * Resolves embedded local audio cover art reliably on Android 10-15 Scoped Storage via:
 * 1. ContentResolver.loadThumbnail (API 29+)
 * 2. MediaMetadataRetriever.embeddedPicture fallback
 * 3. Legacy MediaStore albumart URI fallback (API < 29 or ROM-indexed)
 */
private class LocalAudioArtFetcher(
    private val context: Context,
    private val mediaId: Long,
    private val albumId: Long
) : Fetcher {

    override suspend fun fetch(): FetchResult? {
        val audioUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, mediaId)

        val bitmap = run {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching {
                    context.contentResolver.loadThumbnail(audioUri, Size(512, 512), null)
                }.getOrNull()?.let { return@run it }
            }

            runCatching {
                val mmr = MediaMetadataRetriever()
                try {
                    mmr.setDataSource(context, audioUri)
                    val raw = mmr.embeddedPicture
                    if (raw != null && raw.isNotEmpty()) {
                        BitmapFactory.decodeByteArray(raw, 0, raw.size)
                    } else {
                        null
                    }
                } finally {
                    runCatching { mmr.release() }
                }
            }.getOrNull()?.let { return@run it }

            if (albumId > 0L) {
                runCatching {
                    val albumUri = ContentUris.withAppendedId(
                        "content://media/external/audio/albumart".toUri(),
                        albumId
                    )
                    context.contentResolver.openInputStream(albumUri)?.use { stream ->
                        BitmapFactory.decodeStream(stream)
                    }
                }.getOrNull()
            } else {
                null
            }
        } ?: return null

        return ImageFetchResult(
            image = bitmap.asImage(),
            isSampled = true,
            dataSource = DataSource.DISK
        )
    }

    class Factory(private val appContext: Context) : Fetcher.Factory<CoilUri> {
        override fun create(data: CoilUri, options: Options, imageLoader: ImageLoader): Fetcher? {
            if (data.scheme != "local-audio-art") return null
            val mediaId = data.authority?.toLongOrNull() ?: return null
            val albumId = data.path?.trim('/')?.toLongOrNull() ?: 0L
            return LocalAudioArtFetcher(appContext, mediaId, albumId)
        }
    }
}
