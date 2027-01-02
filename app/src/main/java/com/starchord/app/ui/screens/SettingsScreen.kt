package com.starchord.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.DataUsage
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Feedback
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PrivacyTip
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.SystemUpdateAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.starchord.app.BuildConfig
import com.starchord.app.data.FeedbackCategory
import com.starchord.app.data.FeedbackClient
import com.starchord.app.data.FeedbackSubmitResult
import com.starchord.app.player.StreamingPolicy
import com.starchord.app.ui.components.SecondaryText
import com.starchord.app.ui.components.SingleLineText
import com.starchord.app.ui.components.VinylTitle
import com.starchord.app.ui.components.RoundIconButton
import com.starchord.app.ui.components.VinylDialog
import com.starchord.app.ui.components.VinylSheet
import com.starchord.app.ui.theme.ThemeMode
import com.starchord.app.ui.theme.VinylColors
import com.starchord.app.viewmodel.MusicUiState

@Composable
fun SettingsScreen(
    themeMode: ThemeMode,
    onThemeChange: (ThemeMode) -> Unit,
    uiState: MusicUiState,
    notificationsEnabled: Boolean,
    onBack: () -> Unit,
    onOpenRemoteServers: () -> Unit,
    onScanLocal: () -> Unit,
    onOpenScanFilters: () -> Unit,
    onConfigureNotifications: () -> Unit,
    onOpenPrivacy: () -> Unit,
    streamingPolicy: StreamingPolicy,
    onStreamingPolicy: (StreamingPolicy) -> Unit,
    onSubmitFeedback: (
        category: FeedbackCategory,
        title: String,
        detail: String,
        contact: String,
        includeDeviceContext: Boolean,
        onResult: (FeedbackSubmitResult) -> Unit
    ) -> Unit,
    onCheckUpdate: () -> Unit,
    onOpenQuality: () -> Unit,
    onOpenCache: () -> Unit,
    onOpenAbout: () -> Unit
) {
    var showTheme by rememberSaveable { mutableStateOf(false) }
    var showLocalScan by rememberSaveable { mutableStateOf(false) }
    var showFeedback by retain { mutableStateOf(false) }

    SettingsPage(title = "设置", onBack = onBack) {
        item(key = "sources") {
            SettingsSection("音乐来源") {
                SettingsMenuRow(
                    icon = Icons.Outlined.Dns,
                    title = "远程曲库",
                    value = if (uiState.remoteServers.isEmpty()) "未配置" else "${uiState.remoteServers.size} 台服务器",
                    onClick = onOpenRemoteServers
                )
                SettingsDivider()
                SettingsMenuRow(
                    icon = Icons.Outlined.FolderOpen,
                    title = "本机扫描",
                    value = if (uiState.isScanningLocal) "扫描中…" else "${uiState.localTracks.size} 首",
                    onClick = { showLocalScan = true }
                )
            }
        }
        item(key = "playback_storage") {
            SettingsSection("播放与存储") {
                SettingsMenuRow(
                    icon = Icons.Outlined.GraphicEq,
                    title = "音质",
                    value = qualityName(uiState.fixedQuality),
                    onClick = onOpenQuality
                )
                SettingsDivider()
                val enabled = streamingPolicy == StreamingPolicy.ALLOW
                SettingsRow(
                    icon = Icons.Outlined.DataUsage,
                    title = "使用 3G/4G/5G 网络播放",
                    modifier = Modifier.toggleable(enabled, role = Role.Switch) { checked ->
                        onStreamingPolicy(if (checked) StreamingPolicy.ALLOW else StreamingPolicy.ASK)
                    }
                ) {
                    Switch(
                        checked = enabled,
                        onCheckedChange = null,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = VinylColors.OnAccent,
                            checkedTrackColor = VinylColors.Accent,
                            uncheckedThumbColor = VinylColors.SecondaryInk,
                            uncheckedTrackColor = VinylColors.SurfaceHighlight,
                            uncheckedBorderColor = Color.Transparent
                        )
                    )
                }
                SettingsDivider()
                SettingsMenuRow(
                    icon = Icons.Outlined.Storage,
                    title = "缓存管理",
                    onClick = onOpenCache
                )
            }
        }
        item(key = "appearance_notifications") {
            SettingsSection("外观与权限") {
                SettingsMenuRow(
                    icon = Icons.Outlined.Palette,
                    title = "主题模式",
                    value = themeMode.label,
                    onClick = { showTheme = true }
                )
                SettingsDivider()
                SettingsMenuRow(
                    icon = Icons.Outlined.Notifications,
                    title = "通知管理",
                    value = if (notificationsEnabled) "已开启" else "未开启",
                    onClick = onConfigureNotifications
                )
                SettingsDivider()
                SettingsMenuRow(
                    icon = Icons.Outlined.PrivacyTip,
                    title = "隐私与权限",
                    onClick = onOpenPrivacy
                )
            }
        }
        item(key = "about") {
            SettingsSection("支持与关于") {
                SettingsMenuRow(
                    icon = Icons.Outlined.Feedback,
                    title = "反馈与建议",
                    onClick = { showFeedback = true }
                )
                if (BuildConfig.IN_APP_UPDATES) {
                    SettingsDivider()
                    SettingsMenuRow(
                        icon = Icons.Outlined.SystemUpdateAlt,
                        title = "检查更新",
                        value = when {
                            uiState.appUpdate.isChecking -> "检查中…"
                            uiState.appUpdate.availableRelease != null -> "发现 v${uiState.appUpdate.availableRelease.versionName}"
                            else -> null
                        },
                        onClick = onCheckUpdate
                    )
                }
                SettingsDivider()
                SettingsMenuRow(
                    icon = Icons.Outlined.Album,
                    title = "关于星弦",
                    value = "v${BuildConfig.VERSION_NAME}",
                    onClick = onOpenAbout
                )
            }
        }
    }

    if (showTheme) {
        VinylDialog(
            title = "主题模式", onDismissRequest = { showTheme = false },
            text = {
                Column(Modifier.selectableGroup().verticalScroll(rememberScrollState())) {
                    ThemeMode.entries.forEach { option ->
                        RadioOption(option.label, option == themeMode) {
                            showTheme = false
                            onThemeChange(option)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showTheme = false }) {
                    Text("取消", color = VinylColors.SecondaryInk)
                }
            }
        )
    }

    if (showLocalScan) {
        LocalScanSheet(
            uiState = uiState,
            onDismiss = { showLocalScan = false },
            onScanLocal = onScanLocal,
            onOpenScanFilters = onOpenScanFilters
        )
    }

    if (showFeedback) {
        FeedbackSheet(
            isSubmitting = uiState.isSubmittingFeedback,
            onDismiss = { showFeedback = false },
            onSubmit = { category, title, detail, contact, includeCtx ->
                onSubmitFeedback(category, title, detail, contact, includeCtx) { res ->
                    if (res.ok) showFeedback = false
                }
            }
        )
    }
}

@Composable
internal fun <T> SettingsTabs(
    items: List<T>,
    current: T,
    label: (T) -> String,
    enabled: Boolean = true,
    onSelect: (T) -> Unit
) {
    Row(
        Modifier.fillMaxWidth().selectableGroup().clip(CircleShape)
            .background(VinylColors.ElevatedCard).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        items.forEach { item ->
            val selected = item == current
            Box(
                Modifier.weight(1f).clip(CircleShape)
                    .background(if (selected) VinylColors.Accent else Color.Transparent)
                    .selectable(selected, enabled, role = Role.Tab) { onSelect(item) }
                    .padding(vertical = 9.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    label(item), style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selected) VinylColors.OnAccent else VinylColors.SecondaryInk
                )
            }
        }
    }
}

@Composable
internal fun SettingsPage(
    title: String,
    onBack: () -> Unit,
    action: @Composable () -> Unit = {},
    content: LazyListScope.() -> Unit
) {
    Surface(modifier = Modifier.fillMaxSize(), color = VinylColors.Background) {
        Column(
            modifier = Modifier.statusBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier
                    .widthIn(max = 640.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                RoundIconButton(
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回",
                    onClick = onBack
                )
                Text(
                    title,
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = VinylColors.Ink,
                    modifier = Modifier.weight(1f).semantics { heading() }
                )
                action()
            }
            LazyColumn(
                modifier = Modifier
                    .widthIn(max = 640.dp)
                    .fillMaxWidth()
                    .weight(1f)
                    .navigationBarsPadding(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                content = content
            )
        }
    }
}

@Composable
internal fun SettingsSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SecondaryText(
            title,
            modifier = Modifier.padding(start = 4.dp).semantics { heading() },
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = VinylColors.Panel,
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(0.7.dp, VinylColors.HairlineBorder)
        ) {
            Column(content = content)
        }
    }
}

@Composable
internal fun SettingsDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 60.dp, end = 16.dp),
        thickness = 0.5.dp,
        color = VinylColors.SubtleDivider
    )
}

@Composable
internal fun SettingsRow(
    icon: ImageVector,
    title: String,
    modifier: Modifier,
    description: String? = null,
    trailing: @Composable () -> Unit
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(VinylColors.AccentContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = VinylColors.Accent, modifier = Modifier.size(18.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = VinylColors.Ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (description != null) {
                SecondaryText(description)
            }
        }
        trailing()
    }
}

@Composable
internal fun SettingsMenuRow(
    icon: ImageVector,
    title: String,
    value: String? = null,
    onClick: () -> Unit
) {
    SettingsRow(
        icon = icon,
        title = title,
        modifier = Modifier.clickable(role = Role.Button, onClick = onClick)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (value != null) {
                SingleLineText(
                    value,
                    MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.widthIn(max = 120.dp),
                    color = VinylColors.SecondaryInk
                )
            }
            Icon(
                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = VinylColors.DimText,
                modifier = Modifier.padding(start = 4.dp).size(18.dp)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LocalScanSheet(
    uiState: MusicUiState,
    onDismiss: () -> Unit,
    onScanLocal: () -> Unit,
    onOpenScanFilters: () -> Unit
) {
    val filters = buildList {
        if (uiState.localMinDurationMs > 0) add("至少 ${uiState.localMinDurationMs / 1000} 秒")
        if (uiState.excludedFolders.isNotEmpty()) add("排除 ${uiState.excludedFolders.size} 个目录")
    }
    VinylSheet(onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 22.dp, end = 22.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            VinylTitle("本机扫描")
            Text(
                if (uiState.hasLocalPermission) "已收录 ${uiState.localTracks.size} 首本机歌曲。"
                else "首次扫描需要允许星弦访问本机音频。",
                style = MaterialTheme.typography.bodyMedium,
                color = VinylColors.SecondaryInk
            )
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = VinylColors.ElevatedCard,
                border = BorderStroke(0.6.dp, VinylColors.HairlineBorder)
            ) {
                SettingsMenuRow(
                    icon = Icons.Outlined.FilterList,
                    title = "扫描过滤",
                    value = filters.joinToString(" · ").ifEmpty { "不过滤" },
                    onClick = {
                        onDismiss()
                        onOpenScanFilters()
                    }
                )
            }
            Button(
                onClick = {
                    onDismiss()
                    onScanLocal()
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = VinylColors.Accent,
                    contentColor = VinylColors.OnAccent
                ),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                shape = RoundedCornerShape(999.dp),
                enabled = !uiState.isScanningLocal
            ) {
                Text(if (uiState.isScanningLocal) "扫描中…" else "扫描本机音乐", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FeedbackSheet(
    isSubmitting: Boolean,
    onDismiss: () -> Unit,
    onSubmit: (
        category: FeedbackCategory,
        title: String,
        detail: String,
        contact: String,
        includeDeviceContext: Boolean
    ) -> Unit
) {
    var category by retain { mutableStateOf(FeedbackCategory.BUG) }
    var bugDetail by retain { mutableStateOf("") }
    var songTitle by retain { mutableStateOf("") }
    var songArtist by retain { mutableStateOf("") }
    var songNote by retain { mutableStateOf("") }
    var contact by retain { mutableStateOf("") }
    var includeContext by retain { mutableStateOf(false) }

    val canSubmit = !isSubmitting && when (category) {
        FeedbackCategory.BUG -> bugDetail.trim().length >= 3
        FeedbackCategory.MISSING_SONG -> songTitle.trim().isNotEmpty()
    }

    VinylSheet(onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 22.dp, end = 22.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                VinylTitle("反馈与建议", modifier = Modifier.weight(1f))
                TextButton(onClick = onDismiss, enabled = !isSubmitting) { Text("取消") }
            }

            SettingsTabs(FeedbackCategory.entries, category, { it.label }) { category = it }

            if (category == FeedbackCategory.BUG) {
                OutlinedTextField(
                    value = bugDetail,
                    onValueChange = { bugDetail = it },
                    label = { Text("遇到的问题或复现步骤") },
                    placeholder = { Text("例如：在播放页切换 192k 音质后无法拖动进度条…") },
                    minLines = 3,
                    maxLines = 6,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = contact,
                    onValueChange = { contact = it },
                    label = { Text("称呼或联系方式（选填）") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .toggleable(includeContext, role = Role.Checkbox) { includeContext = it }
                        .heightIn(min = 48.dp)
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = includeContext, onCheckedChange = null, modifier = Modifier.padding(12.dp))
                    SecondaryText(
                        "附带应用版本、Android 版本和机型",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            } else {
                OutlinedTextField(
                    value = songTitle,
                    onValueChange = { songTitle = it },
                    label = { Text("歌曲名称") },
                    placeholder = { Text("例如：晴天") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = songArtist,
                    onValueChange = { songArtist = it },
                    label = { Text("歌手名（选填）") },
                    placeholder = { Text("例如：周杰伦") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = songNote,
                    onValueChange = { songNote = it },
                    label = { Text("备注：专辑 / Live 版本（选填）") },
                    minLines = 2,
                    maxLines = 4,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            SecondaryText(
                "将提交到 ${FeedbackClient.recipientHost}。服务器会记录来源 IP，反馈保留至管理员删除。请勿填写密码或私有链接。",
                style = MaterialTheme.typography.bodySmall
            )
            Button(
                onClick = {
                    val titleText = when (category) {
                        FeedbackCategory.BUG -> bugDetail.trim().lineSequence().firstOrNull().orEmpty().take(60)
                        FeedbackCategory.MISSING_SONG -> listOf(songTitle.trim(), songArtist.trim())
                            .filter { it.isNotEmpty() }
                            .joinToString(" - ")
                    }
                    val detailText = when (category) {
                        FeedbackCategory.BUG -> bugDetail.trim()
                        FeedbackCategory.MISSING_SONG -> buildString {
                            append("歌名：").append(songTitle.trim())
                            if (songArtist.isNotBlank()) append("\n歌手：").append(songArtist.trim())
                            if (songNote.isNotBlank()) append("\n备注：").append(songNote.trim())
                        }
                    }
                    onSubmit(
                        category,
                        titleText,
                        detailText,
                        if (category == FeedbackCategory.BUG) contact.trim() else "",
                        category == FeedbackCategory.BUG && includeContext
                    )
                },
                enabled = canSubmit,
                colors = ButtonDefaults.buttonColors(
                    containerColor = VinylColors.Accent,
                    contentColor = VinylColors.OnAccent
                ),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                shape = RoundedCornerShape(999.dp)
            ) {
                if (isSubmitting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = VinylColors.OnAccent
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("提交中…")
                } else {
                    Text(if (category == FeedbackCategory.BUG) "提交 Bug 反馈" else "提交缺歌登记", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
