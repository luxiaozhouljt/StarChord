package com.starchord.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.portal.CloudPortalConfig
import com.starchord.app.core.portal.PortalProtocol
import com.starchord.app.data.ServerConnectionTestResult
import com.starchord.app.ui.theme.VinylColors
import com.starchord.app.viewmodel.MusicUiState
import java.util.UUID

internal enum class CloudAuthTab(val label: String) {
    LOGIN("登录账号"),
    REGISTER("注册新账号")
}

@Composable
fun RemoteServersScreen(
    uiState: MusicUiState,
    onBack: () -> Unit,
    onRefreshCloudConfig: () -> Unit,
    onLoginBuiltInCloud: (username: String, password: String, onResult: (Boolean, String) -> Unit) -> Unit,
    onRegisterBuiltInCloud: (
        username: String,
        password: String,
        confirmPassword: String,
        inviteCode: String,
        onResult: (Boolean, String) -> Unit
    ) -> Unit,
    onSaveServer: (RemoteServerConfig, Boolean) -> Unit,
    onDeleteServer: (String) -> Unit,
    onSyncServer: (String) -> Unit,
    onTestServer: (RemoteServerConfig, (ServerConnectionTestResult) -> Unit) -> Unit
) {
    var editingServer by remember { mutableStateOf<RemoteServerConfig?>(null) }
    var pendingDeleteServer by remember { mutableStateOf<RemoteServerConfig?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }
    var cloudSheetTab by remember { mutableStateOf<CloudAuthTab?>(null) }

    LaunchedEffect(Unit) {
        onRefreshCloudConfig()
    }

    val hasManagedCloud = uiState.managedCloudServer != null

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(VinylColors.Background)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            )
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.background(VinylColors.Panel, CircleShape)
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = VinylColors.Ink)
            }
            Text(
                "远程曲库",
                style = MaterialTheme.typography.headlineMedium,
                fontFamily = FontFamily.Serif,
                color = VinylColors.Ink,
                modifier = Modifier.weight(1f)
            )
            if (uiState.remoteServers.isNotEmpty()) {
                IconButton(
                    onClick = { showAddDialog = true },
                    modifier = Modifier.background(VinylColors.Panel, CircleShape)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = "添加自定义服务器", tint = VinylColors.Accent)
                }
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize().navigationBarsPadding(),
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!hasManagedCloud) {
                item(key = "builtin_cloud_card") {
                    BuiltInCloudConnectCard(
                        config = uiState.cloudPortalConfig,
                        onLoginClick = { cloudSheetTab = CloudAuthTab.LOGIN },
                        onRegisterClick = { cloudSheetTab = CloudAuthTab.REGISTER }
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
                            Text(
                                "添加自定义服务器（Navidrome / WebDAV）",
                                color = VinylColors.SecondaryInk,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
            } else {
                items(items = uiState.remoteServers, key = { it.id }) { srv ->
                    val status = uiState.serverStatuses[srv.id]
                    val isSyncing = srv.id in uiState.syncingServerIds
                    val trackCount = uiState.remoteTracks.count { it.remoteServerId == srv.id }
                    val isManaged = srv.isManagedCloud || srv.id == PortalProtocol.BUILTIN_CLOUD_SERVER_ID

                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = VinylColors.Panel,
                        border = BorderStroke(
                            0.8.dp,
                            if (isManaged) VinylColors.Accent.copy(alpha = 0.35f) else VinylColors.HairlineBorder
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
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
                                Text(
                                    text = srv.name,
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = VinylColors.Ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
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
                                    "账号：${srv.username.ifBlank { "未登录" }} · 地址自动同步"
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
                                    if (status != null) append(" · ${status.summary}")
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = if (status?.ok == false) VinylColors.ErrorCrimson else VinylColors.DimText
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Button(
                                    onClick = { onSyncServer(srv.id) },
                                    enabled = !isSyncing,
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

                                TextButton(onClick = { onTestServer(srv) {} }) {
                                    Icon(Icons.Rounded.NetworkCheck, contentDescription = null, tint = VinylColors.SecondaryInk, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("测速", color = VinylColors.SecondaryInk)
                                }

                                Spacer(modifier = Modifier.weight(1f))

                                if (isManaged) {
                                    TextButton(
                                        onClick = { cloudSheetTab = CloudAuthTab.LOGIN },
                                        contentPadding = PaddingValues(horizontal = 8.dp)
                                    ) {
                                        Text("切换账号", color = VinylColors.SecondaryInk, style = MaterialTheme.typography.labelMedium)
                                    }
                                } else {
                                    IconButton(onClick = { editingServer = srv }, modifier = Modifier.size(34.dp)) {
                                        Icon(Icons.Rounded.Edit, contentDescription = "编辑", tint = VinylColors.SecondaryInk, modifier = Modifier.size(18.dp))
                                    }
                                }
                                IconButton(onClick = { pendingDeleteServer = srv }, modifier = Modifier.size(34.dp)) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "移除", tint = VinylColors.DimText, modifier = Modifier.size(19.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    cloudSheetTab?.let { initialTab ->
        CloudAccountSheet(
            initialTab = initialTab,
            config = uiState.cloudPortalConfig,
            initialUsername = uiState.managedCloudServer?.username.orEmpty(),
            isSubmitting = uiState.isAuthenticatingCloud,
            onDismiss = { cloudSheetTab = null },
            onLogin = { user, pass, onDone ->
                onLoginBuiltInCloud(user, pass) { ok, msg ->
                    if (ok) cloudSheetTab = null
                    onDone(ok, msg)
                }
            },
            onRegister = { user, pass, confirm, invite, onDone ->
                onRegisterBuiltInCloud(user, pass, confirm, invite) { ok, msg ->
                    if (ok) cloudSheetTab = null
                    onDone(ok, msg)
                }
            }
        )
    }

    if (showAddDialog) {
        AddEditServerDialog(
            initial = null,
            onDismiss = { showAddDialog = false },
            onTest = onTestServer,
            onSave = { cfg ->
                onSaveServer(cfg, true)
                showAddDialog = false
            }
        )
    }

    editingServer?.let { srv ->
        AddEditServerDialog(
            initial = srv,
            onDismiss = { editingServer = null },
            onTest = onTestServer,
            onSave = { cfg ->
                onSaveServer(cfg, true)
                editingServer = null
            }
        )
    }

    pendingDeleteServer?.let { srv ->
        val isManaged = srv.isManagedCloud || srv.id == PortalProtocol.BUILTIN_CLOUD_SERVER_ID
        AlertDialog(
            onDismissRequest = { pendingDeleteServer = null },
            containerColor = VinylColors.ElevatedCard,
            shape = RoundedCornerShape(20.dp),
            title = {
                Text(
                    text = if (isManaged) "退出${srv.name}" else "移除「${srv.name}」",
                    color = VinylColors.Ink
                )
            },
            text = {
                Text(
                    text = if (isManaged) {
                        "退出后将清除该账号已同步的远程曲库缓存，可随时重新登录。"
                    } else {
                        "移除后将清除该服务器已同步的远程曲库缓存。"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = VinylColors.SecondaryInk
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteServer(srv.id)
                        pendingDeleteServer = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VinylColors.ErrorCrimson,
                        contentColor = VinylColors.Ink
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
    var showPassword by remember { mutableStateOf(false) }

    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<ServerConnectionTestResult?>(null) }

    fun buildConfig(): RemoteServerConfig = (initial ?: RemoteServerConfig(stableId, "", serverType, "")).copy(
        id = stableId,
        name = name.trim().ifEmpty { if (serverType == RemoteServerType.NAVIDROME_SUBSONIC) "Navidrome" else "WebDAV" },
        type = serverType,
        baseUrl = baseUrl.trim(),
        username = username.trim(),
        password = password,
        rootPath = rootPath.trim().ifEmpty { "/" },
        enabled = initial?.enabled ?: true
    )

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = VinylColors.Accent,
        unfocusedBorderColor = VinylColors.HairlineBorder,
        focusedTextColor = VinylColors.Ink,
        unfocusedTextColor = VinylColors.Ink
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = VinylColors.ElevatedCard,
        title = { Text(if (initial == null) "添加服务器" else "编辑服务器", color = VinylColors.Ink) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = serverType == RemoteServerType.NAVIDROME_SUBSONIC,
                        onClick = { serverType = RemoteServerType.NAVIDROME_SUBSONIC },
                        label = { Text("Navidrome") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = VinylColors.AccentContainer,
                            selectedLabelColor = VinylColors.DeepAccent
                        ),
                        border = null
                    )
                    FilterChip(
                        selected = serverType == RemoteServerType.WEBDAV,
                        onClick = { serverType = RemoteServerType.WEBDAV },
                        label = { Text("WebDAV") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = VinylColors.AccentContainer,
                            selectedLabelColor = VinylColors.DeepAccent
                        ),
                        border = null
                    )
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("名称") },
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    singleLine = true,
                    label = { Text("服务器地址") },
                    placeholder = { Text("https://music.example.com", color = VinylColors.DimText) },
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    singleLine = true,
                    label = { Text("账号") },
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    singleLine = true,
                    label = { Text("密码") },
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = null,
                                tint = VinylColors.SecondaryInk
                            )
                        }
                    },
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )

                if (serverType == RemoteServerType.WEBDAV) {
                    OutlinedTextField(
                        value = rootPath,
                        onValueChange = { rootPath = it },
                        singleLine = true,
                        label = { Text("音乐目录") },
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                TextButton(
                    onClick = {
                        testing = true
                        testResult = null
                        onTest(buildConfig()) { res ->
                            testing = false
                            testResult = res
                        }
                    },
                    enabled = baseUrl.isNotBlank() && !testing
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
                        Icon(
                            if (res.ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = if (res.ok) VinylColors.OnlineGreen else VinylColors.ErrorCrimson,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = res.summary,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (res.ok) VinylColors.OnlineGreen else VinylColors.ErrorCrimson
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(buildConfig()) },
                enabled = baseUrl.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = VinylColors.Accent, contentColor = VinylColors.OnAccent)
            ) {
                Text("保存", fontWeight = FontWeight.Bold)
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
                    Icon(
                        imageVector = Icons.Rounded.CloudQueue,
                        contentDescription = null,
                        tint = VinylColors.Accent,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = config.libraryName,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = VinylColors.Ink
                    )
                    Text(
                        text = "内置曲库地址，登录或注册账号即可自动同步",
                        style = MaterialTheme.typography.bodySmall,
                        color = VinylColors.SecondaryInk
                    )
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
    initialTab: CloudAuthTab,
    config: CloudPortalConfig,
    initialUsername: String,
    isSubmitting: Boolean,
    onDismiss: () -> Unit,
    onLogin: (username: String, password: String, onDone: (Boolean, String) -> Unit) -> Unit,
    onRegister: (
        username: String,
        password: String,
        confirmPassword: String,
        inviteCode: String,
        onDone: (Boolean, String) -> Unit
    ) -> Unit
) {
    var tab by rememberSaveable(initialTab) { mutableStateOf(initialTab) }
    var username by rememberSaveable(initialUsername) { mutableStateOf(initialUsername) }
    var password by rememberSaveable { mutableStateOf("") }
    var confirmPassword by rememberSaveable { mutableStateOf("") }
    var inviteCode by rememberSaveable { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var showConfirmPassword by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val canSubmit = !isSubmitting && when (tab) {
        CloudAuthTab.LOGIN -> username.isNotBlank() && password.isNotEmpty()
        CloudAuthTab.REGISTER -> username.isNotBlank() && password.length >= 6 &&
            confirmPassword.isNotEmpty() && (!config.inviteCodeRequired || inviteCode.isNotBlank())
    }

    ModalBottomSheet(
        onDismissRequest = { if (!isSubmitting) onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = VinylColors.Panel
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 22.dp, end = 22.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = config.libraryName,
                fontFamily = FontFamily.Serif,
                style = MaterialTheme.typography.titleLarge,
                color = VinylColors.Ink
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(CircleShape)
                    .background(VinylColors.ElevatedCard)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                CloudAuthTab.entries.forEach { item ->
                    val selected = item == tab
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(CircleShape)
                            .background(if (selected) VinylColors.Accent else Color.Transparent)
                            .clickable(role = Role.Tab) {
                                tab = item
                                errorMessage = null
                            }
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = item.label,
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                            ),
                            color = if (selected) VinylColors.OnAccent else VinylColors.SecondaryInk
                        )
                    }
                }
            }

            if (tab == CloudAuthTab.REGISTER && config.hasLibraryEndpoint && !config.registrationEnabled) {
                Text(
                    text = "当前暂未开放自助注册，请联系服主获取账号后直接登录。",
                    style = MaterialTheme.typography.bodySmall,
                    color = VinylColors.SecondaryInk
                )
            }

            OutlinedTextField(
                value = username,
                onValueChange = {
                    username = it
                    errorMessage = null
                },
                label = { Text("用户名") },
                placeholder = { Text(if (tab == CloudAuthTab.REGISTER) "3–32 位字母、数字或下划线" else "输入账号") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = password,
                onValueChange = {
                    password = it
                    errorMessage = null
                },
                label = { Text("密码") },
                placeholder = { Text(if (tab == CloudAuthTab.REGISTER) "至少 6 位" else "输入密码") },
                singleLine = true,
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showPassword = !showPassword }) {
                        Icon(
                            if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = null,
                            tint = VinylColors.SecondaryInk
                        )
                    }
                },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )

            if (tab == CloudAuthTab.REGISTER) {
                OutlinedTextField(
                    value = confirmPassword,
                    onValueChange = {
                        confirmPassword = it
                        errorMessage = null
                    },
                    label = { Text("确认密码") },
                    singleLine = true,
                    visualTransformation = if (showConfirmPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showConfirmPassword = !showConfirmPassword }) {
                            Icon(
                                if (showConfirmPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = if (showConfirmPassword) "隐藏确认密码" else "显示确认密码",
                                tint = VinylColors.SecondaryInk
                            )
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                if (config.inviteCodeRequired) {
                    OutlinedTextField(
                        value = inviteCode,
                        onValueChange = {
                            inviteCode = it
                            errorMessage = null
                        },
                        label = { Text("邀请码") },
                        placeholder = { Text("向服主获取邀请码") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            errorMessage?.let { msg ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = VinylColors.Rose,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = VinylColors.Rose
                    )
                }
            }

            Button(
                onClick = {
                    errorMessage = null
                    when (tab) {
                        CloudAuthTab.LOGIN -> onLogin(username, password) { ok, msg ->
                            if (!ok) errorMessage = msg
                        }
                        CloudAuthTab.REGISTER -> onRegister(username, password, confirmPassword, inviteCode) { ok, msg ->
                            if (!ok) errorMessage = msg
                        }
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
                        if (tab == CloudAuthTab.LOGIN) "登录并同步曲库" else "注册并登录",
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}
