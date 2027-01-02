package com.starchord.app.core.library

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.core.remote.SubsonicProtocol
import java.io.File
import java.lang.management.ManagementFactory
import java.lang.management.MemoryType
import java.util.Locale
import kotlin.math.ceil

/** Desktop JVM proxy. No media, network, real credentials, Android UI or Media3 controller is used. */
object CatalogBenchmark {
    private val servers = listOf(
        RemoteServerConfig("bench", "Fixture", RemoteServerType.NAVIDROME_SUBSONIC,
            "https://fixture.invalid", "fixture", "temporary-fixture")
    )
    private val pools = ManagementFactory.getMemoryPoolMXBeans().filter { it.type == MemoryType.HEAP }
    private const val WARMUP = 3
    private const val RUNS = 20
    private val columns = listOf("queueWifiMs", "queueCellularMs", "groupMs", "searchMs", "poolPeakSumMiB")

    @JvmStatic
    fun main(args: Array<String>) {
        val output = File(args.single())
        output.parentFile.mkdirs()
        println("JDK ${Runtime.version()} — $WARMUP warmups, $RUNS measured rounds per size")
        output.bufferedWriter().use { out ->
            out.appendLine("tracks,round," + columns.joinToString(","))
            for (size in listOf(500, 5000, 30000)) {
                val tracks = List(size) { i ->
                    Track("track-$i", "Song $i", "Artist ${(i / 10) % 100}", "Album ${i / 10}", "",
                        durationMs = 180_000, sourceType = TrackSourceType.NAVIDROME_SUBSONIC,
                        remoteServerId = "bench", remoteSongId = i.toString(), trackNumber = i % 10 + 1)
                }
                repeat(WARMUP) { measure(tracks) }
                val samples = List(RUNS) { round ->
                    measure(tracks).also { row ->
                        out.appendLine("$size,${round + 1}," + row.joinToString(",") { format(it) })
                    }
                }
                out.flush()
                println("$size tracks (median / p95) " + columns.mapIndexed { i, name ->
                    val sorted = samples.map { it[i] }.sorted()
                    val median = (sorted[RUNS / 2 - 1] + sorted[RUNS / 2]) / 2
                    val p95 = sorted[ceil(RUNS * 0.95).toInt() - 1]
                    "$name=${format(median)}/${format(p95)}"
                }.joinToString(" "))
            }
        }
    }

    private fun format(x: Double) = String.format(Locale.ROOT, "%.3f", x)

    private fun measure(tracks: List<Track>): List<Double> {
        pools.forEach { it.resetPeakUsage() }
        val start = System.nanoTime()
        val wifi = tracks.map { SubsonicProtocol.resolvePlaybackUri(it, servers, isOnWifi = true) }
        val first = System.nanoTime()
        val mobile = tracks.map { SubsonicProtocol.resolvePlaybackUri(it, servers, isOnWifi = false) }
        val second = System.nanoTime()
        val albums = TrackLibraryEngine.groupAlbums(tracks)
        val artists = TrackLibraryEngine.groupArtists(tracks)
        val third = System.nanoTime()
        val matches = TrackLibraryEngine.search(tracks, "Artist 7")
        val fourth = System.nanoTime()

        // These pool maxima are not simultaneous. They are a heap-pressure proxy, not process RSS.
        val heap = pools.sumOf { it.peakUsage.used } / (1024.0 * 1024.0)
        check(wifi.size == tracks.size && mobile.size == tracks.size)
        check(wifi.all { "format=raw" in it } && mobile.all { "format=mp3" in it })
        check(albums.sumOf { it.tracks.size } == tracks.size && artists.sumOf { it.tracks.size } == tracks.size)
        check(matches.isNotEmpty())
        return listOf((first - start) / 1e6, (second - first) / 1e6,
            (third - second) / 1e6, (fourth - third) / 1e6, heap)
    }
}
