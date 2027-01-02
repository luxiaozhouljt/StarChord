package com.starchord.app.player

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class StreamingPolicy {
    ASK, ALLOW;

    companion object {
        // Legacy WIFI_ONLY, ASK and unknown values all require explicit consent.
        fun restore(name: String?) = if (name == ALLOW.name) ALLOW else ASK
    }
}

internal enum class LinkType { OFFLINE, WIFI, OTHER }

internal fun playbackLink(connected: Boolean, wifi: Boolean, cellular: Boolean): LinkType = when {
    !connected -> LinkType.OFFLINE
    wifi && !cellular -> LinkType.WIFI
    else -> LinkType.OTHER
}

internal class StreamPrompt(val key: String, val link: Long)

internal data class PlaybackAccess(
    val policy: StreamingPolicy,
    val link: Long = 0,
    val type: LinkType = LinkType.OFFLINE,
    val prompt: StreamPrompt? = null
) {
    val permitsStreaming: Boolean
        get() = type == LinkType.WIFI || (type == LinkType.OTHER && policy == StreamingPolicy.ALLOW)

    fun shouldPause(online: Boolean, complete: Boolean): Boolean =
        online && !complete && type != LinkType.OFFLINE && !permitsStreaming

    fun connected(id: Long, kind: LinkType) =
        if (id == link && kind == type) this else PlaybackAccess(policy, id, kind)

    fun select(key: String?): PlaybackAccess = copy(prompt = prompt?.takeIf { it.key == key })

    fun dismiss(request: StreamPrompt) = if (prompt === request) copy(prompt = null) else this

    fun block(key: String): PlaybackAccess =
        if (permitsStreaming || type == LinkType.OFFLINE || prompt?.key == key) this
        else copy(prompt = StreamPrompt(key, link))

    fun confirm(request: StreamPrompt): PlaybackAccess {
        if (prompt !== request || request.link != link || type != LinkType.OTHER) return this
        return copy(policy = StreamingPolicy.ALLOW, prompt = null)
    }
}

// The switch is device-wide. A pending confirmation belongs to one song and connection.
internal class PlaybackNetwork(context: Context) {
    private val prefs = context.getSharedPreferences("audio_network", Context.MODE_PRIVATE)
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private val state = MutableStateFlow(PlaybackAccess(StreamingPolicy.restore(prefs.getString("stream", null))))
    val access = state.asStateFlow()

    init {
        manager?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = refresh()
            override fun onLost(network: Network) = refresh()
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = refresh()
        })
        refresh()
    }

    @Synchronized fun refresh() {
        val network = manager?.activeNetwork
        val caps = network?.let { manager?.getNetworkCapabilities(it) }
        val type = playbackLink(
            network != null,
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true,
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        )
        state.update { it.connected(network?.networkHandle ?: 0L, type) }
    }

    @Synchronized fun change(policy: StreamingPolicy) {
        if (policy == state.value.policy) return
        prefs.edit { putString("stream", policy.name) }
        state.update { PlaybackAccess(policy, it.link, it.type) }
    }

    fun select(key: String?) = state.update { it.select(key) }
    fun block(key: String) = state.update { it.block(key) }
    fun cancel(request: StreamPrompt) = state.update { it.dismiss(request) }

    @Synchronized fun confirm(request: StreamPrompt): Boolean {
        refresh()
        val old = state.value
        val approved = old.confirm(request)
        if (approved === old || !state.compareAndSet(old, approved)) return false
        prefs.edit { putString("stream", approved.policy.name) }
        return true
    }
}
