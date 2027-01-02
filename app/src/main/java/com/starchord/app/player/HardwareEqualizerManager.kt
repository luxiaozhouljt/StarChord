package com.starchord.app.player

import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

data class EqBandState(
    val bandIndex: Int,
    val centerFreqHz: Int,
    val label: String,
    val levelMb: Int
)

data class EqualizerUiState(
    val isSupported: Boolean = false,
    val unavailableReason: String? = null,
    val enabled: Boolean = false,
    val minLevelMb: Int = -1500,
    val maxLevelMb: Int = 1500,
    val bands: List<EqBandState> = emptyList(),
    val presets: List<String> = listOf("原声平直", "深沉低频", "人声通透", "暗夜暖声", "古典大厅", "自定义"),
    val selectedPresetIndex: Int = 0,
    val bassBoostSupported: Boolean = false,
    val bassBoostEnabled: Boolean = false,
    val bassBoostStrength: Int = 450 // 0..1000
)

/**
 * Real hardware audio equalizer + BassBoost bound directly to [ExoPlayer.audioSessionId].
 * Safely catches ROM-level AudioFX denials and exposes clean immutable [StateFlow] updates.
 */
object HardwareEqualizerManager {

    private val customPresets: List<Pair<String, FloatArray>> = listOf(
        "原声平直" to floatArrayOf(0f, 0f, 0f, 0f, 0f),
        "深沉低频" to floatArrayOf(0.55f, 0.35f, 0.0f, 0.08f, 0.14f),
        "人声通透" to floatArrayOf(-0.12f, 0.06f, 0.36f, 0.28f, 0.12f),
        "暗夜暖声" to floatArrayOf(0.32f, 0.22f, 0.08f, -0.08f, -0.14f),
        "古典大厅" to floatArrayOf(0.18f, 0.08f, -0.05f, 0.22f, 0.34f),
        "自定义" to floatArrayOf(0f, 0f, 0f, 0f, 0f)
    )

    private val _state = MutableStateFlow(EqualizerUiState())
    val state: StateFlow<EqualizerUiState> = _state.asStateFlow()

    @Volatile
    private var equalizer: Equalizer? = null

    @Volatile
    private var bassBoost: BassBoost? = null

    @Volatile
    private var currentSessionId: Int = 0

    private var desiredEnabled: Boolean = false
    private var desiredPresetIndex: Int = 0
    private var desiredBandLevelsMb: List<Int> = emptyList()
    private var desiredBassBoostEnabled: Boolean = false
    private var desiredBassBoostStrength: Int = 450

    @Synchronized
    fun configureSavedSettings(
        enabled: Boolean,
        presetIndex: Int,
        bandLevelsMb: List<Int>,
        bassBoostEnabled: Boolean = false,
        bassBoostStrength: Int = 450
    ) {
        desiredEnabled = enabled
        desiredPresetIndex = presetIndex.coerceIn(0, customPresets.lastIndex)
        desiredBandLevelsMb = bandLevelsMb
        desiredBassBoostEnabled = bassBoostEnabled
        desiredBassBoostStrength = bassBoostStrength.coerceIn(0, 1000)
        if (equalizer != null) {
            applyDesiredSettingsLocked()
        } else {
            _state.value = _state.value.copy(
                enabled = desiredEnabled,
                selectedPresetIndex = desiredPresetIndex,
                bassBoostEnabled = desiredBassBoostEnabled,
                bassBoostStrength = desiredBassBoostStrength
            )
        }
    }

    @Synchronized
    fun attachToSession(audioSessionId: Int) {
        if (audioSessionId <= 0) return
        if (audioSessionId == currentSessionId && equalizer != null) return

        releaseInternal()
        currentSessionId = audioSessionId

        try {
            val eq = Equalizer(0, audioSessionId)
            equalizer = eq
            bassBoost = runCatching {
                BassBoost(0, audioSessionId).apply {
                    if (strengthSupported) {
                        setStrength(desiredBassBoostStrength.coerceIn(0, 1000).toShort())
                    }
                    enabled = desiredBassBoostEnabled
                }
            }.getOrNull()
            applyDesiredSettingsLocked()
        } catch (t: Throwable) {
            releaseInternal()
            _state.value = EqualizerUiState(
                isSupported = false,
                unavailableReason = "当前设备音频输出通道暂不支持系统硬件均衡器",
                enabled = false,
                presets = customPresets.map { it.first },
                selectedPresetIndex = desiredPresetIndex
            )
        }
    }

    @Synchronized
    fun setEnabled(enabled: Boolean) {
        desiredEnabled = enabled
        val eq = equalizer
        if (eq == null) {
            _state.value = _state.value.copy(enabled = enabled)
            return
        }
        runCatching {
            eq.enabled = enabled
            publishSnapshotLocked(eq)
        }.onFailure {
            _state.value = _state.value.copy(
                isSupported = false,
                unavailableReason = "均衡器切换失败，请检查系统音效占用",
                enabled = false
            )
        }
    }

    @Synchronized
    fun setBassBoostEnabled(enabled: Boolean) {
        desiredBassBoostEnabled = enabled
        val bb = bassBoost
        if (bb != null) {
            runCatching {
                if (bb.strengthSupported) {
                    bb.setStrength(desiredBassBoostStrength.coerceIn(0, 1000).toShort())
                }
                bb.enabled = enabled
            }
        }
        val eq = equalizer
        if (eq != null) {
            publishSnapshotLocked(eq)
        } else {
            _state.value = _state.value.copy(bassBoostEnabled = enabled)
        }
    }

    @Synchronized
    fun setBassBoostStrength(strength: Int) {
        val clamped = strength.coerceIn(0, 1000)
        desiredBassBoostStrength = clamped
        runCatching {
            bassBoost?.let { bb ->
                if (bb.strengthSupported) bb.setStrength(clamped.toShort())
            }
        }
        val eq = equalizer
        if (eq != null) {
            publishSnapshotLocked(eq)
        } else {
            _state.value = _state.value.copy(bassBoostStrength = clamped)
        }
    }

    @Synchronized
    fun selectPreset(presetIndex: Int) {
        val safeIdx = presetIndex.coerceIn(0, customPresets.lastIndex)
        desiredPresetIndex = safeIdx
        val eq = equalizer ?: run {
            _state.value = _state.value.copy(selectedPresetIndex = safeIdx)
            return
        }
        if (safeIdx == customPresets.lastIndex) {
            publishSnapshotLocked(eq)
            return
        }
        runCatching {
            val range = eq.bandLevelRange
            val minMb = range[0].toInt()
            val maxMb = range[1].toInt()
            val numBands = eq.numberOfBands.toInt()
            val curve = customPresets[safeIdx].second
            val appliedLevels = mutableListOf<Int>()
            for (band in 0 until numBands) {
                val ratio = if (numBands <= 1) 0f else band.toFloat() / (numBands - 1).toFloat()
                val curveIdx = (ratio * (curve.lastIndex)).roundToInt().coerceIn(0, curve.lastIndex)
                val factor = curve[curveIdx]
                val targetMb = if (factor >= 0f) {
                    (factor * maxMb).roundToInt()
                } else {
                    (-factor * minMb).roundToInt()
                }.coerceIn(minMb, maxMb)
                eq.setBandLevel(band.toShort(), targetMb.toShort())
                appliedLevels += targetMb
            }
            desiredBandLevelsMb = appliedLevels
            publishSnapshotLocked(eq)
        }
    }

    @Synchronized
    fun setBandLevel(bandIndex: Int, levelMb: Int) {
        val eq = equalizer ?: return
        runCatching {
            val range = eq.bandLevelRange
            val clamped = levelMb.coerceIn(range[0].toInt(), range[1].toInt())
            eq.setBandLevel(bandIndex.toShort(), clamped.toShort())
            desiredPresetIndex = customPresets.lastIndex // Custom
            desiredBandLevelsMb = (0 until eq.numberOfBands.toInt()).map { idx ->
                eq.getBandLevel(idx.toShort()).toInt()
            }
            publishSnapshotLocked(eq)
        }
    }

    @Synchronized
    fun release() {
        releaseInternal()
        currentSessionId = 0
    }

    private fun applyDesiredSettingsLocked() {
        val eq = equalizer ?: return
        runCatching {
            val range = eq.bandLevelRange
            val minMb = range[0].toInt()
            val maxMb = range[1].toInt()
            val numBands = eq.numberOfBands.toInt()
            if (desiredBandLevelsMb.size == numBands) {
                for (band in 0 until numBands) {
                    val clamped = desiredBandLevelsMb[band].coerceIn(minMb, maxMb)
                    eq.setBandLevel(band.toShort(), clamped.toShort())
                }
            } else if (desiredPresetIndex in 0 until customPresets.lastIndex) {
                selectPreset(desiredPresetIndex)
            }
            eq.enabled = desiredEnabled
            runCatching {
                bassBoost?.let { bb ->
                    if (bb.strengthSupported) {
                        bb.setStrength(desiredBassBoostStrength.coerceIn(0, 1000).toShort())
                    }
                    bb.enabled = desiredBassBoostEnabled
                }
            }
            publishSnapshotLocked(eq)
        }.onFailure {
            _state.value = _state.value.copy(
                isSupported = false,
                unavailableReason = "硬件均衡器初始化受限"
            )
        }
    }

    private fun publishSnapshotLocked(eq: Equalizer) {
        val range = eq.bandLevelRange
        val numBands = eq.numberOfBands.toInt()
        val bands = (0 until numBands).map { idx ->
            val freqHz = eq.getCenterFreq(idx.toShort()) / 1000
            val levelMb = eq.getBandLevel(idx.toShort()).toInt()
            EqBandState(
                bandIndex = idx,
                centerFreqHz = freqHz,
                label = if (freqHz >= 1000) "${freqHz / 1000}kHz" else "${freqHz}Hz",
                levelMb = levelMb
            )
        }
        val bb = bassBoost
        _state.value = EqualizerUiState(
            isSupported = true,
            unavailableReason = null,
            enabled = eq.enabled,
            minLevelMb = range[0].toInt(),
            maxLevelMb = range[1].toInt(),
            bands = bands,
            presets = customPresets.map { it.first },
            selectedPresetIndex = desiredPresetIndex,
            bassBoostSupported = bb != null,
            bassBoostEnabled = runCatching { bb?.enabled == true }.getOrDefault(desiredBassBoostEnabled),
            bassBoostStrength = desiredBassBoostStrength
        )
    }

    private fun releaseInternal() {
        runCatching { equalizer?.release() }
        runCatching { bassBoost?.release() }
        equalizer = null
        bassBoost = null
    }
}
