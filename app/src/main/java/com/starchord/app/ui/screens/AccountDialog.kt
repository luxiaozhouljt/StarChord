package com.starchord.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.starchord.app.data.AccountAction
import com.starchord.app.data.AccountHandler
import com.starchord.app.data.AccountInput
import com.starchord.app.ui.components.VinylDialog
import com.starchord.app.ui.theme.VinylColors
import kotlinx.coroutines.delay

private enum class Page(val title: String) {
    MENU("账号管理"), BIND("绑定找回邮箱"), CHANGE("修改密码"), RESET("忘记密码")
}

@Composable
internal fun AccountDialog(
    user: String, library: String, forgot: Boolean, busy: Boolean,
    submit: AccountHandler, close: () -> Unit
) = key(user, library) {
    val first = if (forgot) Page.RESET else Page.MENU
    var page by remember { mutableStateOf(first) }
    key(page) {
        // Do not restore passwords, one-time codes or the email address after recreation.
        var username by remember { mutableStateOf(user) }
        var current by remember { mutableStateOf("") }
        var email by remember { mutableStateOf("") }
        var code by remember { mutableStateOf("") }
        var next by remember { mutableStateOf("") }
        var confirm by remember { mutableStateOf("") }
        var message by remember { mutableStateOf("") }
        var failed by remember { mutableStateOf(false) }
        var finished by remember { mutableStateOf(false) }
        var remaining by remember { mutableIntStateOf(0) }
        val scroll = rememberScrollState()
        val reset = page == Page.RESET
        val binding = page == Page.BIND
        LaunchedEffect(remaining) {
            if (remaining > 0) { delay(1000); remaining-- }
        }
        LaunchedEffect(message) {
            if (message.isNotEmpty()) scroll.animateScrollTo(scroll.maxValue)
        }

        fun back() {
            if (!busy) {
                if (page == first || finished) close() else page = first
            }
        }

        fun send(action: AccountAction) {
            val form = AccountInput(action, library, username.trim(), current, email.trim(), code, next, confirm)
            message = ""
            form.validate()?.let { failed = true; message = it; return }
            submit(form) { ok, detail ->
                failed = !ok
                message = detail
                if (ok) when (action) {
                    AccountAction.BIND_CODE, AccountAction.RESET_CODE -> { code = ""; remaining = 60 }
                    AccountAction.STATUS -> Unit
                    else -> {
                        current = ""; code = ""; next = ""; confirm = ""; email = ""
                        finished = true
                    }
                }
            }
        }

        VinylDialog(
            title = if (finished) "操作完成" else page.title, onDismissRequest = ::back,
            text = {
                Column(Modifier.verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (!finished) {
                        if (reset && forgot) {
                            AccountField("云曲库账号", username, !busy) { username = it }
                        } else {
                            Text("云曲库账号  $user", style = MaterialTheme.typography.titleSmall)
                        }
                        if (page == Page.MENU) {
                            Text("仅限普通曲库账号。管理员请在 Navidrome 网页后台管理密码，无法在此绑定邮箱或重置密码。")
                            listOf(Page.BIND, Page.CHANGE, Page.RESET).forEach { item ->
                                OutlinedButton(onClick = { page = item }, enabled = !busy,
                                    modifier = Modifier.fillMaxWidth()) { Text(item.title) }
                            }
                        } else {
                            if (!reset) AccountField("当前密码", current, !busy, secret = true) { current = it }
                            if (binding) {
                                TextButton(enabled = !busy, onClick = { send(AccountAction.STATUS) }) { Text("查询绑定状态") }
                            }
                            if (binding || reset) {
                                Text(if (reset) "仅限普通账号。请输入之前验证过的邮箱。未绑定或无法收信，请联系曲库管理员。"
                                    else "仅限普通账号绑定。管理员账号不支持邮箱找回。", style = MaterialTheme.typography.bodySmall)
                                AccountField("找回邮箱", email, !busy, keyboard = KeyboardType.Email) {
                                    email = it
                                    code = ""
                                }
                                OutlinedButton(enabled = !busy && remaining == 0, modifier = Modifier.fillMaxWidth(),
                                    onClick = { send(if (reset) AccountAction.RESET_CODE else AccountAction.BIND_CODE) }
                                ) { Text(if (remaining > 0) "$remaining 秒后可重发" else "发送验证码") }
                                AccountField("8 位验证码 · 10 分钟有效", code, !busy, keyboard = KeyboardType.NumberPassword) {
                                    code = it.filter { c -> c in '0'..'9' }.take(8)
                                }
                            }
                            if (!binding) {
                                AccountField("新密码（8–64 位）", next, !busy, secret = true) { next = it }
                                AccountField("确认新密码", confirm, !busy, secret = true) { confirm = it }
                            }
                        }
                    }
                    if (message.isNotBlank()) Text(message,
                        color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                }
            },
            confirmButton = {
                if (finished || page == Page.MENU) {
                    TextButton(onClick = close, enabled = !busy) { Text("关闭") }
                } else {
                    TextButton(enabled = !busy, onClick = {
                        send(if (reset) AccountAction.RESET else if (binding) AccountAction.BIND else AccountAction.CHANGE)
                    }) { Text(when {
                        busy -> "处理中…"
                        reset -> "重置密码"
                        binding -> "验证并绑定"
                        else -> "确认修改"
                    }) }
                }
            },
            dismissButton = {
                if (!finished && page != Page.MENU) TextButton(onClick = ::back, enabled = !busy) { Text("返回") }
            }
        )
    }
}
