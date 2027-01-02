package com.starchord.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.starchord.app.core.model.AudioQualityResolver
import com.starchord.app.core.model.CellularBitratePolicy
import com.starchord.app.core.model.Track
import com.starchord.app.data.limitQuality
import com.starchord.app.player.OriginalQualityOffer
import com.starchord.app.ui.components.SecondaryText
import com.starchord.app.ui.components.VinylSheet
import com.starchord.app.ui.theme.VinylColors
import com.starchord.app.viewmodel.MusicUiState
import java.util.Locale

@Composable
internal fun OriginalQualityDialog(
    track: Track,
    offer: OriginalQualityOffer,
    onConfirmOnce: (OriginalQualityOffer) -> Unit,
    onConfirmAlways: (OriginalQualityOffer) -> Unit,
    onDismiss: (OriginalQualityOffer) -> Unit,
    onUnmeteredWifi: Boolean = false
) {
    val original = track.qualityInfo
    val size = track.originalSizeMb
    val requestedSize = track.durationMs.toDouble() * offer.requestedKbps / 8_000_000.0
    val dataUsage = when {
        onUnmeteredWifi -> null
        size == null -> "原始音质可能消耗更多流量，建议连接 Wi-Fi 后播放。"
        size < 0.1 -> "播放整首预计消耗不到 0.1 MB 流量。"
        else -> {
            val estimate = String.format(Locale.ROOT, "%.1f MB", size)
            val warning = if (requestedSize > 0 && size > requestedSize) "原始音质文件更大，" else ""
            "${warning}播放整首约需 $estimate 流量。"
        }
    }
    val alwaysLabel = if (onUnmeteredWifi) "Wi-Fi 始终用原始音质" else "移动网络始终用原始音质"
    AlertDialog(
        onDismissRequest = { onDismiss(offer) },
        containerColor = VinylColors.ElevatedCard,
        shape = RoundedCornerShape(20.dp),
        title = { Text("改用原始音质？", fontWeight = FontWeight.Bold, color = VinylColors.Ink) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("《${track.title}》暂时无法以 ${offer.requestedKbps} kbps 播放（服务端可能未启用转码）。", color = VinylColors.Ink)
                if (original.formatLabel != "AUDIO") {
                    Text(original.detailLabel, fontWeight = FontWeight.SemiBold, color = VinylColors.Accent)
                }
                dataUsage?.let { Text(it, color = VinylColors.Ink) }
                Text("可仅切换本首，或将该网络设为始终使用原始音质以避免反复提示。", color = VinylColors.SecondaryInk)
                TextButton(
                    onClick = { onConfirmAlways(offer) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(alwaysLabel, fontWeight = FontWeight.SemiBold, color = VinylColors.Accent)
                }
            }
        },
        confirmButton = { Button(onClick = { onConfirmOnce(offer) }) { Text("仅本首用原始音质") } },
        dismissButton = { TextButton(onClick = { onDismiss(offer) }) { Text("暂不播放") } }
    )
}

internal data class PlaybackAudioSpec(val summary: String, val detail: String)

/** Don't report the original file's FLAC bit depth or bitrate for a transcoded MP3. */
internal fun audioSpec(track: Track, state: MusicUiState, canChooseQuality: Boolean): PlaybackAudioSpec {
    val live = state.liveDecodedMeta
    val requestedRate = if (canChooseQuality) {
        state.effectiveQuality(track).bitrateKbps
    } else 0
    val liveFormat = AudioQualityResolver.resolve(live.mimeType, uri = "").formatLabel
    val sourceFormat = track.qualityInfo.formatLabel
    if (liveFormat == "AUDIO" && requestedRate > 0) {
        val target = "最高 $requestedRate kbps"
        return PlaybackAudioSpec(target, target)
    }
    val format = if (liveFormat == "AUDIO") sourceFormat else liveFormat
    val sameSource = format == sourceFormat && requestedRate == 0
    val sampleRate = live.sampleRateHz.takeIf { it > 0 } ?: if (sameSource) track.sampleRateHz else 0
    val bitrate = live.bitrateKbps.takeIf { it > 0 } ?: if (sameSource) track.bitrateKbps else 0
    val isLossless = format == "FLAC" || format == "WAV"
    val detail = AudioQualityResolver.resolve(
        mimeType = null,
        uri = "",
        explicitSuffix = format,
        sampleRateHz = sampleRate,
        bitDepth = if (sameSource) track.bitDepth else 0,
        bitrateKbps = bitrate
    ).detailLabel
    val summary = when {
        !isLossless && bitrate > 0 -> "$format · $bitrate kbps"
        isLossless && sampleRate > 0 && bitrate > 0 -> detail.substringBeforeLast(" · ")
        else -> detail
    }
    if (detail == "AUDIO") return PlaybackAudioSpec("", "暂无音频格式信息")
    return PlaybackAudioSpec(summary, detail)
}

internal fun qualityName(policy: CellularBitratePolicy?): String = when (policy) {
    null -> "自动"
    CellularBitratePolicy.RAW_LOSSLESS -> "原始音质"
    else -> policy.label
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AudioSpecBottomSheet(
    track: Track,
    uiState: MusicUiState,
    spec: PlaybackAudioSpec,
    canChooseQuality: Boolean,
    isCached: Boolean,
    onQualityChange: (CellularBitratePolicy?) -> Unit,
    onOpenQualitySettings: () -> Unit,
    onDismiss: () -> Unit
) {
    VinylSheet(onDismiss, VinylColors.Ink) {
        Column(
            Modifier.verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp).padding(bottom = 20.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (canChooseQuality) "播放音质" else "音频信息",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge
                )
                TextButton(onClick = {
                    onDismiss()
                    onOpenQualitySettings()
                }) { Text("设置不同网络音质") }
            }
            val source = when {
                isCached -> "已下载"
                track.isRemoteStream -> "在线播放"
                else -> track.sourceLabel
            }
            SecondaryText("$source · ${spec.detail}")
            if (canChooseQuality) {
                val requested = uiState.fixedQuality ?: if (uiState.isOnWifi) uiState.wifiQuality else uiState.mobileQuality
                val hint = when {
                    uiState.usingOriginalOnce -> "本首临时使用原始音质"
                    track.limitQuality(requested) != requested -> "本首音源为 ${track.bitrateKbps} kbps，按原始音质播放"
                    else -> "适用于所有支持转码的在线歌曲，音源较低时按实际音质播放"
                }
                Text(hint, style = MaterialTheme.typography.bodyMedium, color = VinylColors.SecondaryInk,
                    modifier = Modifier.padding(vertical = 8.dp))
                Column(Modifier.selectableGroup()) {
                    val automatic = if (uiState.isOnWifi) "Wi-Fi · ${qualityName(uiState.wifiQuality)}"
                        else "移动网络 · ${qualityName(uiState.mobileQuality)}"
                    RadioOption("自动", uiState.fixedQuality == null, automatic) {
                        onQualityChange(null)
                        onDismiss()
                    }
                    CellularBitratePolicy.entries.forEach { policy ->
                        RadioOption(qualityName(policy), uiState.fixedQuality == policy) {
                            onQualityChange(policy)
                            onDismiss()
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun RadioOption(title: String, selected: Boolean, detail: String? = null, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 52.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(
            title,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
            color = if (selected) VinylColors.Accent else VinylColors.Ink,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
        )
        if (detail != null) SecondaryText(detail)
    }
}
