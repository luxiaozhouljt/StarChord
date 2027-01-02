package com.starchord.app.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import com.starchord.app.BuildConfig

@Composable
internal fun OperatorPages() {
    val policy = BuildConfig.PRIVACY_POLICY_URL
    val deletion = BuildConfig.ACCOUNT_DELETION_URL
    SettingsSection("服务方页面") {
        if (policy.isNotEmpty()) {
            PageRow("隐私政策", policy, "在浏览器中查看服务方的隐私政策。")
        }
        if (policy.isNotEmpty() && deletion.isNotEmpty()) SettingsDivider()
        if (deletion.isNotEmpty()) {
            PageRow("申请删除云账号", deletion, "前往服务方页面申请删除星弦云账号和相关数据。打开网页不会直接删除账号。")
        }
    }
}

@Composable
private fun PageRow(title: String, url: String, message: String) {
    val handler = LocalUriHandler.current
    var preview by rememberSaveable(url) { mutableStateOf(false) }
    var failed by rememberSaveable(url) { mutableStateOf(false) }
    SettingsMenuRow(
        icon = Icons.AutoMirrored.Outlined.OpenInNew,
        title = title,
        onClick = {
            failed = false
            preview = true
        }
    )
    if (!preview) return
    AlertDialog(
        onDismissRequest = { preview = false },
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(if (failed) "无法打开浏览器。请长按复制网址，稍后重试。" else message)
                Spacer(Modifier.height(12.dp))
                SelectionContainer {
                    Text(url, style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                failed = runCatching { handler.openUri(url) }.isFailure
                preview = failed
            }) { Text(if (failed) "重试" else "打开网页") }
        },
        dismissButton = {
            TextButton(onClick = { preview = false }) { Text("取消") }
        }
    )
}
