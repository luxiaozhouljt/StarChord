package com.starchord.app.ui.screens

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.SystemUpdateAlt
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.starchord.app.BuildConfig
import com.starchord.app.data.FeedbackClient
import com.starchord.app.ui.components.SecondaryText
import com.starchord.app.viewmodel.MusicUiState

@Composable
internal fun PrivacyScreen(
    uiState: MusicUiState,
    notificationsEnabled: Boolean,
    onBack: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onConfigureNotifications: () -> Unit,
    onAutomaticChecks: (Boolean) -> Unit
) {
    SettingsPage(title = "隐私与权限", onBack = onBack) {
        item(key = "permissions") {
            SettingsSection("系统权限") {
                SettingsMenuRow(
                    icon = Icons.Outlined.FolderOpen,
                    title = "音频访问",
                    value = if (uiState.hasLocalPermission) "已允许" else "未允许",
                    onClick = onOpenAppSettings
                )
                SettingsDivider()
                SettingsMenuRow(
                    icon = Icons.Outlined.Notifications,
                    title = "通知管理",
                    value = if (notificationsEnabled) "已开启" else "未开启",
                    onClick = onConfigureNotifications
                )
                PrivacyNote("扫描本机音乐时需要读取音频。关闭通知不影响听歌，可能看不到下载进度。")
            }
        }
        if (BuildConfig.IN_APP_UPDATES) {
            item(key = "updates") {
                SettingsSection("版本更新") {
                    val checked = uiState.automaticUpdateChecks
                    SettingsRow(
                        icon = Icons.Outlined.SystemUpdateAlt,
                        title = "自动检查更新",
                        modifier = Modifier.toggleable(
                            checked, enabled = !uiState.savingUpdatePreference,
                            role = Role.Switch, onValueChange = onAutomaticChecks
                        ),
                        description = "开启后，应用在前台时每 12 小时最多尝试一次。"
                    ) {
                        Switch(checked = checked, enabled = !uiState.savingUpdatePreference, onCheckedChange = null)
                    }
                    val installation = if (BuildConfig.DEBUG) "测试版只检查版本，不下载或安装更新。"
                        else "下载和安装都需要你确认。"
                    PrivacyNote("检查时会连接 ${BuildConfig.PORTAL_BASE_URL}。关闭后仍可手动检查。$installation")
                }
            }
        }
        item(key = "libraries") {
            SettingsSection("音乐与账号") {
                PrivacyNote(
                    "本机扫描、播放记录和本机歌单保存在这台设备上。只听本机音乐无需登录。\n\n" +
                        "启用远程曲库后，星弦会连接你选择的服务器，同步曲目并请求音频、封面或歌词。部分曲库还会同步收藏。\n\n" +
                        "使用星弦云曲库时，应用会从 ${BuildConfig.PORTAL_BASE_URL} 获取配置。登录前请核对曲库地址。"
                )
            }
        }
        item(key = "feedback") {
            SettingsSection("反馈与建议") {
                PrivacyNote(
                    "提交后，${FeedbackClient.recipientHost} 的管理员会收到你填写的内容。附带版本和机型需另行勾选，正在播放的曲目不会随反馈发送。\n\n" +
                        "服务器可看到来源 IP。反馈由管理员保管，如需删除，请联系该服务的管理员。"
                )
            }
        }
        item(key = "data") {
            SettingsSection("管理数据") {
                PrivacyNote(
                    "在「缓存管理」清理下载和封面。在「远程曲库」移除连接后，本机会保留部分歌单和收藏记录，方便重连。\n\n" +
                        "清除应用数据或卸载会删除本机歌单、设置和下载，不会删除手机原有音频或服务器账号。"
                )
            }
        }
        if (BuildConfig.PRIVACY_POLICY_URL.isNotEmpty() || BuildConfig.ACCOUNT_DELETION_URL.isNotEmpty()) {
            item(key = "operator") { OperatorPages() }
        }
    }
}

@Composable
private fun PrivacyNote(text: String) {
    SecondaryText(text, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp))
}
