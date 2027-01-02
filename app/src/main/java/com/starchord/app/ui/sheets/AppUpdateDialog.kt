package com.starchord.app.ui.sheets

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.starchord.app.BuildConfig
import com.starchord.app.core.portal.PortalProtocol
import com.starchord.app.ui.components.SecondaryText
import com.starchord.app.ui.components.VinylTitle
import com.starchord.app.ui.theme.VinylColors
import com.starchord.app.viewmodel.AppUpdateUiState
import java.util.Locale

@Composable
fun AppUpdateDialog(
    updateState: AppUpdateUiState,
    onDismiss: () -> Unit,
    onSkipVersion: () -> Unit,
    onStartDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onExit: () -> Unit,
    onInstallApk: () -> Unit
) {
    val release = updateState.availableRelease ?: return
    val formattedNotes = remember(release.notes) {
        PortalProtocol.formatReleaseNotesForDisplay(release.notes)
            .ifBlank { "包含功能升级、问题修复与播放体验优化。" }
    }

    AlertDialog(
        onDismissRequest = {
            if (!updateState.busy && !release.forceUpdate) onDismiss()
        },
        containerColor = VinylColors.ElevatedCard,
        shape = RoundedCornerShape(20.dp),
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                VinylTitle("发现新版本 v${release.versionName}")
                Text(
                    text = "当前版本 v${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.labelMedium,
                    color = VinylColors.DimText
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    SecondaryText(formattedNotes)
                }

                if (updateState.isDownloading) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val fraction = updateState.progressFraction
                        if (fraction != null) {
                            LinearProgressIndicator(
                                progress = { fraction },
                                modifier = Modifier.fillMaxWidth(),
                                color = VinylColors.Accent,
                                trackColor = VinylColors.SurfaceHighlight
                            )
                            SecondaryText(
                                "正在下载 ${formatBytes(updateState.downloadedBytes)} / ${formatBytes(updateState.totalBytes)} (${(fraction * 100).toInt()}%)",
                                style = MaterialTheme.typography.labelMedium
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth(),
                                color = VinylColors.Accent,
                                trackColor = VinylColors.SurfaceHighlight
                            )
                            SecondaryText(
                                "正在下载 ${formatBytes(updateState.downloadedBytes)}…",
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                } else if (updateState.installPending || updateState.isChecking) {
                    Text("正在核对更新信息…", color = VinylColors.SecondaryInk)
                } else if (updateState.apkReady) {
                    Text(
                        text = "安装包已通过校验，点击安装时将再次核对最新版本。",
                        style = MaterialTheme.typography.labelMedium,
                        color = VinylColors.OnlineGreen
                    )
                }

                updateState.errorMessage?.let { err ->
                    Text(
                        text = err,
                        style = MaterialTheme.typography.labelMedium,
                        color = VinylColors.ErrorCrimson
                    )
                }
            }
        },
        confirmButton = {
            when {
                updateState.isDownloading -> {
                    TextButton(onClick = onCancelDownload) {
                        Text("取消下载", color = VinylColors.SecondaryInk)
                    }
                }
                updateState.busy -> Unit
                updateState.apkReady -> {
                    Button(
                        onClick = onInstallApk,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = VinylColors.Accent,
                            contentColor = VinylColors.OnAccent
                        ),
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        Text("立即安装", fontWeight = FontWeight.Bold)
                    }
                }
                else -> {
                    Button(
                        onClick = onStartDownload,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = VinylColors.Accent,
                            contentColor = VinylColors.OnAccent
                        ),
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        Text(if (updateState.errorMessage != null) "重试下载" else "下载更新", fontWeight = FontWeight.Bold)
                    }
                }
            }
        },
        dismissButton = {
            if (!updateState.busy) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (release.forceUpdate) {
                        TextButton(onClick = onExit) {
                            Text("退出应用", color = VinylColors.SecondaryInk)
                        }
                    } else {
                        TextButton(onClick = onSkipVersion) {
                            Text("忽略此版本", color = VinylColors.DimText)
                        }
                        TextButton(onClick = onDismiss) {
                            Text("暂不更新", color = VinylColors.SecondaryInk)
                        }
                    }
                }
            }
        }
    )
}

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    val mb = bytes / (1024.0 * 1024.0)
    return String.format(Locale.US, "%.1f MB", mb)
}
