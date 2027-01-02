package com.starchord.app.data

import com.starchord.app.core.model.CellularBitratePolicy
import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import kotlinx.serialization.Serializable

// Null preferences in an older installation retain the original per-library configuration.
// Once selected, the fixed rate applies across libraries. Unedited network defaults are inherited.
@Serializable
data class PlaybackQuality(
    val fixed: CellularBitratePolicy? = null,
    val wifi: CellularBitratePolicy? = null,
    val mobile: CellularBitratePolicy? = null
) {
    fun forNetwork(onWifi: Boolean, rate: CellularBitratePolicy) =
        if (onWifi) copy(fixed = null, wifi = rate) else copy(fixed = null, mobile = rate)

    fun applyTo(server: RemoteServerConfig): RemoteServerConfig {
        if (server.type != RemoteServerType.NAVIDROME_SUBSONIC) return server
        val wireless = wifi ?: server.wifiPolicy
        return server.copy(
            playbackOverride = fixed,
            wifiPolicy = wireless,
            wifiRawLossless = wireless == CellularBitratePolicy.RAW_LOSSLESS,
            cellularPolicy = mobile ?: server.cellularPolicy
        )
    }
}

// A lower-rate source needs no MP3 re-encode. Unknown bitrates keep the requested cap.
internal fun Track.limitQuality(requested: CellularBitratePolicy): CellularBitratePolicy {
    if (sourceType != TrackSourceType.NAVIDROME_SUBSONIC) return CellularBitratePolicy.RAW_LOSSLESS
    if (bitrateKbps !in 1..requested.bitrateKbps) return requested
    return when (qualityInfo.formatLabel) {
        "MP3", "AAC", "OGG", "OPUS" -> CellularBitratePolicy.RAW_LOSSLESS
        else -> requested
    }
}
