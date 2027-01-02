package com.starchord.app.ui.screens

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.starchord.app.ui.components.VinylDialog
import com.starchord.app.ui.theme.VinylColors

@Composable
internal fun PlaybackNetworkPrompt(
    onDismiss: () -> Unit,
    onAllow: () -> Unit
) {
    VinylDialog(
        title = "使用移动流量播放？", onDismissRequest = onDismiss,
        text = {
            Text(
                "当前未连接 Wi-Fi，播放在线音乐可能消耗流量。开启后将继续播放，以后不再提醒。你可以随时在设置中关闭。",
                color = VinylColors.SecondaryInk
            )
        },
        confirmButton = {
            TextButton(onClick = onAllow) {
                Text("开启并播放", color = VinylColors.Accent, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = VinylColors.SecondaryInk)
            }
        }
    )
}
