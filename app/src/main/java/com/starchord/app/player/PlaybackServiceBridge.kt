package com.starchord.app.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

enum class SleepTimerMode {
    OFF,
    COUNTDOWN,
    STOP_AFTER_TRACK
}

data class SleepTimerState(
    val mode: SleepTimerMode = SleepTimerMode.OFF,
    val remainingSeconds: Int = 0
) {
    val isActive: Boolean get() = mode != SleepTimerMode.OFF
}

data class LiveDecodedAudioMeta(
    val sampleRateHz: Int = 0,
    val bitrateKbps: Int = 0,
    val mimeType: String? = null
)

@OptIn(UnstableApi::class)
object PlaybackServiceBridge {
    internal val streamRecovery = StreamRecovery()

    // Shuffle is represented by an explicitly ordered timeline, not Media3 native shuffle.
    @Volatile
    internal var shuffleEnabled: Boolean = false

    private val received = AtomicLong()
    val networkBytes get() = received.get()

    private val _sleepTimer = MutableStateFlow(SleepTimerState())
    val sleepTimer: StateFlow<SleepTimerState> = _sleepTimer.asStateFlow()

    private val _liveDecodedMeta = MutableStateFlow(LiveDecodedAudioMeta())
    val liveDecodedMeta: StateFlow<LiveDecodedAudioMeta> = _liveDecodedMeta.asStateFlow()

    private val _stereoBalance = MutableStateFlow(0f)
    val stereoBalance: StateFlow<Float> = _stereoBalance.asStateFlow()

    @Volatile
    var stereoBalanceValue: Float = 0f
        private set

    fun setStereoBalance(balance: Float) {
        val clamped = balance.coerceIn(-1f, 1f)
        stereoBalanceValue = clamped
        _stereoBalance.value = clamped
    }

    @Volatile
    var onSleepTimerCommand: ((SleepTimerMode, Int) -> Unit)? = null

    @Volatile
    var onRefreshNotification: (() -> Unit)? = null

    val transferListener: TransferListener = object : TransferListener {
        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
        override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
            if (isNetwork && bytesTransferred > 0) received.addAndGet(bytesTransferred.toLong())
        }
    }

    fun updateSleepTimer(state: SleepTimerState) {
        _sleepTimer.value = state
    }

    fun updateLiveDecodedMeta(meta: LiveDecodedAudioMeta) {
        _liveDecodedMeta.value = meta
    }

    fun requestNotificationRefresh() {
        onRefreshNotification?.invoke()
    }

    fun requestSleepTimer(mode: SleepTimerMode, minutes: Int = 0) {
        onSleepTimerCommand?.invoke(mode, minutes) ?: run {
            _sleepTimer.value = when (mode) {
                SleepTimerMode.OFF -> SleepTimerState()
                SleepTimerMode.COUNTDOWN -> SleepTimerState(SleepTimerMode.COUNTDOWN, minutes * 60)
                SleepTimerMode.STOP_AFTER_TRACK -> SleepTimerState(SleepTimerMode.STOP_AFTER_TRACK, 0)
            }
        }
    }
}
