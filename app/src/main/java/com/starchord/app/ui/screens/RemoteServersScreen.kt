package com.starchord.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.portal.CloudPortalConfig
import com.starchord.app.core.portal.PortalProtocol
import com.starchord.app.core.remote.LibraryTransport
import com.starchord.app.core.remote.SubsonicProtocol
import com.starchord.app.core.remote.WebDavScope
import com.starchord.app.data.AccountHandler
import com.starchord.app.data.FormProbe
import com.starchord.app.data.RegistrationState
import com.starchord.app.data.ServerConnectionTestResult
import com.starchord.app.ui.components.SecondaryText
import com.starchord.app.ui.components.SingleLineText
import com.starchord.app.ui.components.VinylIcon
import com.starchord.app.ui.components.VinylTitle
import com.starchord.app.ui.components.RoundIconButton
import com.starchord.app.ui.components.VinylDialog
import com.starchord.app.ui.components.VinylSheet
import com.starchord.app.ui.theme.VinylColors
import com.starchord.app.viewmodel.MusicUiState
import java.util.UUID

private const val DETACH_NOTICE =
    "原曲库的播放和下载会停止。原账号的专属记录和离线文件将留在本机隔离保存，歌单保留曲名和顺序，并标注不可用。"

internal enum class CloudAuthTab(val label: String) {
    LOGIN("登录账号"),
    REGISTER("注册新账号")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RemoteServersScreen(
    onAccount: AccountHandler,
    uiState: MusicUiState,
    onBack: () -> Unit,
    onCloudAuth: (CloudAuthTab) -> Unit,
    onSaveServer: (RemoteServerConfig) -> Unit,
    onDeleteServer: (String) -> Unit,
    onSyncServer: (serverId: String, forceFull: Boolean) -> Unit,
    onCheckServer: (String, Boolean) -> Unit,
    onTestServer: (RemoteServerConfig, (ServerConnectionTestResult) -> Unit) -> Unit
) {
    var editingServer by remember(uiState.remoteServers) { mutableStateOf<RemoteServerConfig?>(null) }
    var pendingDeleteServer by remember(uiState.remoteServers) { mutableStateOf<RemoteServerConfig?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }
    var manage by remember { mutableStateOf(false) }
    val trackCounts = remember(uiState.remoteTracks) {
        uiState.remoteTracks.groupingBy { it.remoteServerId }.eachCount()
    }

    LaunchedEffect(uiState.remoteServers, uiState.connectionGeneration, uiState.accountChanging, uiState.isInitializing) {
        if (!uiState.isInitializing && !uiState.accountChanging) {
            uiState.remoteServers.forEach { onCheckServer(it.id, false) }
        }
    }

    val hasManagedCloud = uiState.managedCloudServer != null

    SettingsPage("远程曲库", onBack, action = {
        if (uiState.remoteServers.isNotEmpty()) {
            RoundIconButton(
                icon = Icons.Rounded.Add,
                contentDescription = "添加自定义服务器",
                onClick = { showAddDialog = true },
                tint = VinylColors.Accent
            )
        }
    }) {
        if (!hasManagedCloud) {
            item(key = "builtin_cloud_card") {
                BuiltInCloudConnectCard(
                    config = uiState.cloudPortalConfig,
                    onLoginClick = { onCloudAuth(CloudAuthTab.LOGIN) },
                    onRegisterClick = { onCloudAuth(CloudAuthTab.REGISTER) }
                )
            }
        }

        if (uiState.remoteServers.isEmpty()) {
            item(key = "manual_add_hint") {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    TextButton(onClick = { showAddDialog = true }) {
                        SecondaryText("添加自定义服务器（Navidrome / WebDAV）")
                    }
                }
            }
        } else {
            items(items = uiState.remoteServers, key = { it.id }) { srv ->
                val canConnect = srv.enabled && LibraryTransport.allowed(srv)
                val status = uiState.serverStatuses[srv.id].takeIf { canConnect }
                val isSyncing = srv.id in uiState.syncingServerIds
                val canSync = canConnect && !isSyncing && !uiState.accountChanging
                val checking = canConnect && (srv.id in uiState.checkingServerIds || (isSyncing && status == null))
                val trackCount = trackCounts[srv.id] ?: 0
                val isManaged = srv.isManagedCloud || srv.id == PortalProtocol.BUILTIN_CLOUD_SERVER_ID

                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = VinylColors.Panel,
                    border = BorderStroke(
                        0.7.dp,
                        if (isManaged) VinylColors.Accent.copy(alpha = 0.35f) else VinylColors.HairlineBorder
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (checking) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(12.dp), strokeWidth = 2.dp, color = VinylColors.Accent
                                )
                            } else Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(
                                        when {
                                            status == null -> VinylColors.DimText
                                            status.ok -> VinylColors.OnlineGreen
                                            else -> VinylColors.ErrorCrimson
                                        }
                                    )
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            SingleLineText(
                                srv.name,
                                MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = when {
                                    isManaged -> "内置云曲库"
                                    srv.type == RemoteServerType.NAVIDROME_SUBSONIC -> "Navidrome"
                                    else -> "WebDAV"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = VinylColors.Accent
                            )
                        }

                        Text(
                            text = if (isManaged) {
                                "账号：${srv.username.ifBlank { "未登录" }} · ${srv.baseUrl}"
                            } else {
                                srv.baseUrl + if (srv.type == RemoteServerType.WEBDAV) srv.rootPath else ""
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = VinylColors.SecondaryInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )

                        Text(
                            text = buildString {
                                append("$trackCount 首")
                                if (!srv.enabled) append(" · 已停用")
                                else if (!canConnect) append(" · 请检查连接设置")
                                else if (checking) append(" · 正在检测…")
                                else if (status == null) append(" · 待检测")
                                else append(" · ${status.summary}")
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = if (!checking && status?.ok == false) VinylColors.ErrorCrimson else VinylColors.DimText
                        )

                        if (srv.needsLocalHttpConsent) {
                            Text(
                                "尚未允许明文 HTTP。请点「编辑」核对地址，仅在可信内网中允许连接。",
                                style = MaterialTheme.typography.bodySmall, color = VinylColors.SecondaryInk
                            )
                        }
                        if (isManaged && !checking && status?.ok == false) {
                            Text(
                                "连接暂不可用。已保留原账号和歌单，可继续播放本地和已下载的歌曲。",
                                style = MaterialTheme.typography.bodySmall, color = VinylColors.SecondaryInk
                            )
                        }
                        if (isManaged) {
                            OutlinedButton(
                                onClick = { manage = true },
                                enabled = !uiState.isAuthenticatingCloud && !uiState.accountChanging,
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("账号管理 · 邮箱与密码") }
                        }
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Button(
                                onClick = { onSyncServer(srv.id, false) },
                                enabled = canSync,
                                colors = ButtonDefaults.buttonColors(containerColor = VinylColors.Accent, contentColor = VinylColors.OnAccent),
                                shape = RoundedCornerShape(999.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                            ) {
                                if (isSyncing) {
                                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = VinylColors.OnAccent)
                                } else {
                                    Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(15.dp))
                                }
                                Spacer(modifier = Modifier.width(5.dp))
                                Text(if (isSyncing) "同步中" else "同步", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            }

                            if (srv.type == RemoteServerType.NAVIDROME_SUBSONIC) {
                                TextButton(
                                    onClick = { onSyncServer(srv.id, true) },
                                    enabled = canSync,
                                    colors = ButtonDefaults.textButtonColors(contentColor = VinylColors.Accent)
                                ) {
                                    Text("完整同步", style = MaterialTheme.typography.labelMedium)
                                }
                            }

                            TextButton(enabled = canSync && !checking,
                                onClick = { onCheckServer(srv.id, true) }) {
                                Icon(Icons.Rounded.NetworkCheck, contentDescription = null, tint = VinylColors.SecondaryInk, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("测延迟", color = VinylColors.SecondaryInk)
                            }

                            Spacer(modifier = Modifier.weight(1f))

                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (isManaged) {
                                    TextButton(
                                        onClick = { onCloudAuth(CloudAuthTab.LOGIN) },
                                        contentPadding = PaddingValues(horizontal = 8.dp)
                                    ) {
                                        Text(if (srv.baseUrl != uiState.cloudPortalConfig.libraryBaseUrl) "确认新地址" else "切换账号", color = VinylColors.SecondaryInk, style = MaterialTheme.typography.labelMedium)
                                    }
                                } else if (srv.needsLocalHttpConsent) {
                                    TextButton(onClick = { editingServer = srv }) { Text("编辑", color = VinylColors.Accent) }
                                } else {
                                    IconButton(onClick = { editingServer = srv }) {
                                        Icon(Icons.Rounded.Edit, contentDescription = "编辑", tint = VinylColors.SecondaryInk, modifier = Modifier.size(18.dp))
                                    }
                                }
                                IconButton(onClick = { pendingDeleteServer = srv }) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "移除", tint = VinylColors.DimText, modifier = Modifier.size(19.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (manage) uiState.managedCloudServer?.let { owner ->
        AccountDialog(owner.username, uiState.cloudPortalConfig.libraryBaseUrl, false,
            uiState.isAuthenticatingCloud, onAccount) { manage = false }
    }

    if (showAddDialog || editingServer != null) {
        fun dismiss() {
            editingServer = null
            showAddDialog = false
        }
        AddEditServerDialog(editingServer, onDismiss = ::dismiss, onTest = onTestServer) { config ->
            onSaveServer(config)
            dismiss()
        }
    }

    pendingDeleteServer?.let { srv ->
        val isManaged = srv.isManagedCloud || srv.id == PortalProtocol.BUILTIN_CLOUD_SERVER_ID
        VinylDialog(
            title = if (isManaged) "退出${srv.name}" else "移除「${srv.name}」", onDismissRequest = { pendingDeleteServer = null },
            text = {
                SecondaryText(DETACH_NOTICE)
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteServer(srv.id)
                        pendingDeleteServer = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VinylColors.ErrorCrimson,
                        contentColor = VinylColors.OnAccent
                    )
                ) {
                    Text(if (isManaged) "退出账号" else "移除", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteServer = null }) {
                    Text("取消", color = VinylColors.SecondaryInk)
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddEditServerDialog(
    initial: RemoteServerConfig?,
    onDismiss: () -> Unit,
    onTest: (RemoteServerConfig, (ServerConnectionTestResult) -> Unit) -> Unit,
    onSave: (RemoteServerConfig) -> Unit
) {
    val stableId = remember(initial) { initial?.id ?: "srv_${UUID.randomUUID().toString().take(8)}" }
    var serverType by remember(initial) { mutableStateOf(initial?.type ?: RemoteServerType.NAVIDROME_SUBSONIC) }
    var name by remember(initial) { mutableStateOf(initial?.name ?: "") }
    var baseUrl by remember(initial) { mutableStateOf(initial?.baseUrl ?: "") }
    var username by remember(initial) { mutableStateOf(initial?.username ?: "") }
    var password by remember(initial) { mutableStateOf(initial?.password ?: "") }
    var rootPath by remember(initial) { mutableStateOf(initial?.rootPath ?: "/") }
    var connectionEdited by remember(initial) { mutableStateOf(false) }

    fun clearPriorPassword() {
        connectionEdited = true
        password = ""
    }

    DisposableEffect(initial) {
        onDispose { password = "" }
    }

    val target = SubsonicProtocol.normalizeBaseUrl(baseUrl)
    val localHttp = LibraryTransport.isLocalHttp(target)
    var allowHttp by remember(target) { mutableStateOf(initial?.allowLocalHttp == true && target == initial.baseUrl) }
    val transportAllowed = LibraryTransport.isHttps(target) || (localHttp && allowHttp)
    val revoking = localHttp && !allowHttp && initial?.allowLocalHttp == true && target == initial.baseUrl

    fun buildConfig(): RemoteServerConfig = (initial ?: RemoteServerConfig(stableId, "", serverType, "")).copy(
        id = stableId,
        name = name.trim().ifEmpty { if (serverType == RemoteServerType.NAVIDROME_SUBSONIC) "Navidrome" else "WebDAV" },
        type = serverType,
        baseUrl = target,
        allowLocalHttp = localHttp && allowHttp,
        username = username.trim(),
        password = password,
        rootPath = rootPath.trim().ifEmpty { "/" },
        enabled = transportAllowed
    )

    val validRoot = remember(serverType, target, transportAllowed, rootPath) {
        !transportAllowed || serverType != RemoteServerType.WEBDAV ||
            runCatching { WebDavScope(buildConfig()) }.isSuccess
    }
    val addressChanged = initial != null && target != SubsonicProtocol.normalizeBaseUrl(initial.baseUrl)
    val sameUser = initial != null && initial.type == serverType && initial.username == username.trim()
    val moving = addressChanged && sameUser && serverType == RemoteServerType.NAVIDROME_SUBSONIC &&
        username.isNotBlank()
    val differentAccount = initial != null && !moving && (!sameUser || addressChanged ||
        (serverType == RemoteServerType.WEBDAV && rootPath.trim().ifEmpty { "/" } != initial.rootPath))
    val needsPassword = connectionEdited && !initial?.password.isNullOrEmpty() && password.isEmpty() &&
        !(serverType == RemoteServerType.WEBDAV && username.isBlank())
    var confirmMove by remember(target, username, serverType) { mutableStateOf(false) }
    val canConnect = transportAllowed && validRoot && !needsPassword

    // A delayed test result must never validate a different address or credentials.
    val probe = remember(serverType, target, username, password, rootPath, allowHttp) { FormProbe() }
    DisposableEffect(probe) { onDispose { probe.discard() } }
    var testing by remember(probe) { mutableStateOf(false) }
    var testResult by remember(probe) {
        mutableStateOf<ServerConnectionTestResult?>(null)
    }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = VinylColors.Accent,
        unfocusedBorderColor = VinylColors.HairlineBorder,
        focusedTextColor = VinylColors.Ink,
        unfocusedTextColor = VinylColors.Ink
    )

    VinylDialog(
        title = if (initial == null) "添加服务器" else "编辑服务器", onDismissRequest = onDismiss,
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RemoteServerType.entries.forEach { type ->
                        FilterChip(
                            selected = serverType == type,
                            onClick = {
                                if (serverType != type) {
                                    serverType = type
                                    clearPriorPassword()
                                }
                            },
                            label = { Text(if (type == RemoteServerType.WEBDAV) "WebDAV" else "Navidrome") },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = VinylColors.AccentContainer, selectedLabelColor = VinylColors.DeepAccent
                            ),
                            border = null
                        )
                    }
                }
                AccountField("名称", name, colors = fieldColors) { name = it }
                AccountField("服务器地址", baseUrl, colors = fieldColors,
                    hint = { Text("https://music.example.com", color = VinylColors.DimText) }) {
                    baseUrl = it
                    clearPriorPassword()
                    testResult = null
                }
                if (initial == null && serverType == RemoteServerType.NAVIDROME_SUBSONIC && baseUrl.isBlank()) {
                    Text("可填域名或 IP 加端口，默认使用 HTTPS。请填写曲库根地址，省略网页的 /app/。",
                        style = MaterialTheme.typography.bodySmall, color = VinylColors.SecondaryInk)
                }
                if (localHttp) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = allowHttp, onCheckedChange = { allowHttp = it })
                        Text("允许此内网地址使用明文 HTTP，账号和数据可能被读取")
                    }
                } else if (baseUrl.isNotBlank() && !transportAllowed) {
                    Text("请填写有效的 HTTPS 地址，明文 HTTP 仅限可信内网 IP", color = VinylColors.ErrorCrimson)
                } else if (baseUrl.isNotBlank() && !baseUrl.trim().contains("://")) {
                    SecondaryText("未填写协议，将使用 HTTPS。内网明文服务需写明 http://。")
                }
                AccountField("账号", username, colors = fieldColors) {
                    username = it
                    clearPriorPassword()
                }
                key(serverType, baseUrl, username) {
                    AccountField("密码", password, secret = true, colors = fieldColors) { password = it }
                }
                if (serverType == RemoteServerType.WEBDAV) {
                    AccountField("音乐目录", rootPath, colors = fieldColors, error = !validRoot) {
                        rootPath = it
                        testResult = null
                    }
                    if (!validRoot) {
                        Text("请检查 WebDAV 地址和音乐目录，使用实际目录路径", color = VinylColors.ErrorCrimson)
                    }
                }

                if (differentAccount || moving) {
                    Text(
                        if (moving) "将重新验证同一账号。验证通过后才会迁移曲库地址。"
                        else "更换账号、协议或 WebDAV 地址及目录会建立独立连接。$DETACH_NOTICE",
                        style = MaterialTheme.typography.bodySmall,
                        color = VinylColors.SecondaryInk
                    )
                }
                if (moving) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = confirmMove, onCheckedChange = { confirmMove = it })
                        Text("确认这是原曲库的新地址，保留原收藏与离线记录。不同曲库请另行添加。")
                    }
                }
                if (needsPassword) {
                    Text("请重新输入密码", style = MaterialTheme.typography.bodySmall, color = VinylColors.Accent)
                }

                TextButton(
                    onClick = {
                        testing = true
                        testResult = null
                        val request = probe.start()
                        onTest(buildConfig()) { res ->
                            if (probe.accept(request)) {
                                testing = false
                                testResult = res
                            }
                        }
                    },
                    enabled = canConnect && !testing
                ) {
                    if (testing) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = VinylColors.Accent)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("测试中…", color = VinylColors.DeepAccent)
                    } else {
                        Text("测试连接", color = VinylColors.Accent)
                    }
                }

                testResult?.let { res ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        VinylIcon(
                            if (res.ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                            null,
                            if (res.ok) VinylColors.OnlineGreen else VinylColors.ErrorCrimson,
                            16.dp
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (res.ok) res.summary else res.detail,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (res.ok) VinylColors.OnlineGreen else VinylColors.ErrorCrimson
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    // Revocation cannot silently save other unverified edits or a cleared password.
                    if (revoking) onSave(initial.copy(enabled = false, allowLocalHttp = false))
                    else onSave(buildConfig())
                },
                enabled = (canConnect && (!moving || confirmMove)) || revoking,
                colors = ButtonDefaults.buttonColors(containerColor = VinylColors.Accent, contentColor = VinylColors.OnAccent)
            ) {
                Text(if (revoking) "停用 HTTP" else if (moving) "验证并迁移" else "保存", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = VinylColors.SecondaryInk)
            }
        }
    )
}

@Composable
private fun BuiltInCloudConnectCard(
    config: CloudPortalConfig,
    onLoginClick: () -> Unit,
    onRegisterClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = VinylColors.Panel,
        border = BorderStroke(1.dp, VinylColors.Accent.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(VinylColors.AccentContainer),
                    contentAlignment = Alignment.Center
                ) {
                    VinylIcon(Icons.Rounded.CloudQueue, null, VinylColors.Accent, 22.dp)
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = config.libraryName,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = VinylColors.Ink
                    )
                    SecondaryText("内置曲库地址，登录或注册账号即可自动同步", style = MaterialTheme.typography.bodySmall)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onLoginClick,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VinylColors.Accent,
                        contentColor = VinylColors.OnAccent
                    ),
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier.weight(1f).heightIn(min = 44.dp)
                ) {
                    Text("登录账号", fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = onRegisterClick,
                    border = BorderStroke(1.dp, VinylColors.HairlineBorder),
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier.weight(1f).heightIn(min = 44.dp)
                ) {
                    Text("注册账号", color = VinylColors.Ink, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CloudAccountSheet(
    onAccount: AccountHandler,
    initialTab: CloudAuthTab,
    config: CloudPortalConfig,
    registration: RegistrationState,
    refresh: () -> Unit,
    initialUsername: String,
    connectedUrl: String?,
    isSubmitting: Boolean,
    onDismiss: () -> Unit,
    onLogin: (confirmedUrl: String, username: String, password: String, onDone: (Boolean, String) -> Unit) -> Unit,
    onRegister: (
        confirmedUrl: String,
        username: String,
        password: String,
        confirmPassword: String,
        inviteCode: String,
        onDone: (Boolean, String) -> Unit
    ) -> Unit
) {
    var forgot by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { refresh() }
    var tab by rememberSaveable(initialTab) { mutableStateOf(initialTab) }
    var username by remember(initialUsername) { mutableStateOf(initialUsername) }
    var password by remember(config.libraryBaseUrl, tab) { mutableStateOf("") }
    var confirmPassword by remember(config.libraryBaseUrl, tab) { mutableStateOf("") }
    var inviteCode by remember(config.libraryBaseUrl, tab, config.inviteCodeRequired) { mutableStateOf("") }
    var errorMessage by remember(config.libraryBaseUrl, tab) { mutableStateOf<String?>(null) }

    DisposableEffect(config.libraryBaseUrl, tab) {
        onDispose {
            password = ""
            confirmPassword = ""
        }
    }
    DisposableEffect(config.libraryBaseUrl, tab, config.inviteCodeRequired) {
        onDispose { inviteCode = "" }
    }

    val moving = tab == CloudAuthTab.LOGIN && connectedUrl != null && connectedUrl != config.libraryBaseUrl &&
        config.hasLibraryEndpoint && username.trim() == initialUsername && initialUsername.isNotBlank()
    var confirmMove by remember(connectedUrl, config.libraryBaseUrl, tab, username) { mutableStateOf(false) }
    val canSubmit = !isSubmitting && (!moving || confirmMove) && when (tab) {
        CloudAuthTab.LOGIN -> config.hasLibraryEndpoint && username.isNotBlank() && password.isNotEmpty()
        CloudAuthTab.REGISTER -> registration == RegistrationState.OPEN && username.isNotBlank() && password.length >= 6 &&
            confirmPassword.isNotEmpty() && (!config.inviteCodeRequired || inviteCode.isNotBlank())
    }

    VinylSheet({ if (!isSubmitting) onDismiss() }) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 22.dp, end = 22.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            VinylTitle(config.libraryName)

            SettingsTabs(CloudAuthTab.entries, tab, { it.label }, enabled = !isSubmitting) {
                tab = it
                errorMessage = null
            }

            SecondaryText(
                if (config.hasLibraryEndpoint) "请核对登录地址\n${config.libraryBaseUrl}" else "等待门户提供 HTTPS 曲库地址",
                style = MaterialTheme.typography.bodySmall
            )
            if (tab == CloudAuthTab.LOGIN && !config.hasLibraryEndpoint && registration == RegistrationState.UNAVAILABLE) {
                TextButton(onClick = refresh) { Text("重新获取配置") }
            }
            if (connectedUrl != null) {
                val switching = tab == CloudAuthTab.REGISTER ||
                    (username.isNotBlank() && username.trim() != initialUsername)
                if (switching || (config.hasLibraryEndpoint && connectedUrl != config.libraryBaseUrl)) {
                    Text(
                        if (switching) "切换成功后，$DETACH_NOTICE"
                        else "曲库地址已变更。请确认新地址并重新登录，验证通过后才会迁移此账号。",
                        style = MaterialTheme.typography.bodySmall,
                        color = VinylColors.SecondaryInk
                    )
                }
            }
            if (moving) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = confirmMove, onCheckedChange = { confirmMove = it }, enabled = !isSubmitting)
                    Text("确认是同一曲库迁址，保留原收藏与离线记录。不同曲库请先退出原账号。")
                }
            }
            if (tab == CloudAuthTab.REGISTER && registration != RegistrationState.OPEN) {
                Text(
                    text = when (registration) {
                        RegistrationState.LOADING -> "正在核对注册状态…"
                        RegistrationState.CLOSED -> "当前未开放自助注册，可使用已有账号登录。"
                        else -> "暂时无法获取注册配置，请检查网络后重试。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = VinylColors.SecondaryInk
                )
                if (registration == RegistrationState.UNAVAILABLE) {
                    TextButton(onClick = refresh) { Text("重新获取配置") }
                }
                TextButton(enabled = !isSubmitting, onClick = { tab = CloudAuthTab.LOGIN }) { Text("已有账号，去登录") }
                return@Column
            }

            val registering = tab == CloudAuthTab.REGISTER
            val shape = RoundedCornerShape(14.dp)
            AccountField("用户名", username, !isSubmitting, shape = shape,
                hint = { Text(if (registering) "3–32 位字母、数字或下划线" else "输入账号") }) {
                username = it
                password = ""
                confirmPassword = ""
                errorMessage = null
            }
            key(config.libraryBaseUrl, tab, username) {
                AccountField("密码", password, !isSubmitting, secret = true, shape = shape,
                    hint = { Text(if (registering) "至少 6 位" else "输入密码") }) {
                    password = it
                    errorMessage = null
                }
            }
            if (tab == CloudAuthTab.LOGIN) {
                TextButton(
                    onClick = { password = ""; errorMessage = null; forgot = true },
                    enabled = !isSubmitting,
                    modifier = Modifier.align(Alignment.End)
                ) { Text("忘记密码？") }
                if (forgot) AccountDialog(username.trim(), config.libraryBaseUrl, true,
                    isSubmitting, onAccount) { forgot = false }
            }
            if (registering) {
                key(config.libraryBaseUrl, username) {
                    AccountField("确认密码", confirmPassword, !isSubmitting, secret = true, shape = shape) {
                        confirmPassword = it
                        errorMessage = null
                    }
                }
                if (config.inviteCodeRequired) {
                    AccountField("邀请码", inviteCode, !isSubmitting, keyboard = KeyboardType.Password,
                        shape = shape, hint = { Text("向服主获取邀请码") }) {
                        inviteCode = it
                        errorMessage = null
                    }
                }
            }

            errorMessage?.let { msg ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    VinylIcon(Icons.Rounded.ErrorOutline, null, VinylColors.ErrorCrimson, 16.dp)
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = VinylColors.ErrorCrimson
                    )
                }
            }

            Button(
                onClick = {
                    errorMessage = null
                    val done: (Boolean, String) -> Unit = { ok, message ->
                        if (ok) onDismiss() else errorMessage = message
                    }
                    when (tab) {
                        CloudAuthTab.LOGIN -> onLogin(config.libraryBaseUrl, username, password, done)
                        CloudAuthTab.REGISTER -> onRegister(
                            config.libraryBaseUrl, username, password, confirmPassword, inviteCode, done
                        )
                    }
                },
                enabled = canSubmit,
                colors = ButtonDefaults.buttonColors(
                    containerColor = VinylColors.Accent,
                    contentColor = VinylColors.OnAccent
                ),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                shape = RoundedCornerShape(14.dp)
            ) {
                if (isSubmitting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = VinylColors.OnAccent
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(if (tab == CloudAuthTab.LOGIN) "登录中…" else "注册中…")
                } else {
                    Text(
                        if (moving) "验证并迁移" else if (tab == CloudAuthTab.LOGIN) "登录并同步曲库" else "注册并登录",
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
internal fun AccountField(
    label: String,
    value: String,
    enabled: Boolean = true,
    secret: Boolean = false,
    keyboard: KeyboardType = if (secret) KeyboardType.Password else KeyboardType.Text,
    error: Boolean = false,
    colors: TextFieldColors = OutlinedTextFieldDefaults.colors(),
    shape: Shape = OutlinedTextFieldDefaults.shape,
    hint: (@Composable () -> Unit)? = null,
    change: (String) -> Unit
) {
    var visible by remember(label) { mutableStateOf(false) }
    OutlinedTextField(
        value, change, modifier = Modifier.fillMaxWidth(), enabled = enabled, singleLine = true,
        label = { Text(label) }, placeholder = hint, colors = colors, shape = shape, isError = error,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        visualTransformation = if (secret && !visible) PasswordVisualTransformation() else VisualTransformation.None,
        trailingIcon = if (secret) ({ PasswordToggle(visible, label) { visible = !visible } }) else null
    )
}

@Composable
private fun PasswordToggle(visible: Boolean, field: String, toggle: () -> Unit) {
    IconButton(onClick = toggle) {
        Icon(
            if (visible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
            contentDescription = if (visible) "隐藏$field" else "显示$field",
            tint = VinylColors.SecondaryInk
        )
    }
}
