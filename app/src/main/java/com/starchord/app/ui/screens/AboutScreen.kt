package com.starchord.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.starchord.app.BuildConfig
import com.starchord.app.R
import com.starchord.app.ui.theme.VinylColors
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val credits = listOf(
    "AndroidX Media3 · ExoPlayer",
    "Jetpack Compose · Material 3",
    "Kotlin · Coroutines · Serialization",
    "Coil · OkHttp",
    "Navidrome · OpenSubsonic"
)

@Composable
fun AboutScreen(onBack: () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = expanded) { expanded = false }
    SettingsPage(title = "关于星弦", onBack = onBack) {
        item(key = "brand") {
            AboutCard { AppIdentity() }
        }
        item(key = "license") {
            AboutCard {
                CardTitle("简介与开源许可")
                Text(
                    "星弦是一款免费、无广告的 Android 音乐播放器。你可以播放本机音乐，" +
                        "连接 Navidrome、OpenSubsonic 或 WebDAV 曲库，也可以将歌曲和专辑缓存到手机，离线收听。",
                    style = MaterialTheme.typography.bodyLarge,
                    lineHeight = 24.sp,
                    color = VinylColors.SecondaryInk
                )
                val accent = VinylColors.Accent
                Text(
                    buildAnnotatedString {
                        append("星弦采用 ")
                        withStyle(SpanStyle(color = accent, fontWeight = FontWeight.Medium)) {
                            append("MIT 许可")
                        }
                        append(" 开源，第三方组件遵循各自的开源许可。")
                    },
                    modifier = Modifier.fillMaxWidth().clickable(
                        role = Role.Button,
                        onClickLabel = if (expanded) "收起许可原文" else "展开 MIT 许可和第三方声明"
                    ) { expanded = !expanded },
                    style = MaterialTheme.typography.bodyLarge,
                    lineHeight = 24.sp,
                    color = VinylColors.SecondaryInk
                )
                if (expanded) LicenseDetails(onCollapse = { expanded = false })
            }
        }
        item(key = "credits") {
            AboutCard {
                CardTitle("上游项目致谢")
                credits.forEach { project ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.size(5.dp).background(VinylColors.Accent, CircleShape))
                        Text(
                            project,
                            style = MaterialTheme.typography.bodyMedium,
                            fontSize = 14.sp,
                            lineHeight = 22.sp,
                            color = VinylColors.SecondaryInk
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AboutCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        border = BorderStroke(1.dp, VinylColors.HairlineBorder),
        color = VinylColors.Panel
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(19.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp),
            content = content
        )
    }
}

@Composable
private fun AppIdentity() {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Use the two launcher layers directly so vendor icon masks do not change the logo.
        Box(Modifier.size(76.dp).clip(RoundedCornerShape(20.dp))) {
            Image(painterResource(R.drawable.ic_launcher_background), null, Modifier.matchParentSize())
            Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.matchParentSize().scale(108f / 94f))
        }
        Text(
            text = stringResource(R.string.app_name),
            style = MaterialTheme.typography.headlineMedium,
            color = VinylColors.Ink
        )
        Surface(
            color = VinylColors.AccentContainer,
            border = BorderStroke(1.dp, VinylColors.Accent.copy(alpha = 0.45f)),
            shape = RoundedCornerShape(9.dp)
        ) {
            Text(
                text = "v${BuildConfig.VERSION_NAME}",
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = VinylColors.DeepAccent
            )
        }
    }
}

@Composable
private fun CardTitle(text: String) {
    Text(
        text,
        modifier = Modifier.semantics { heading() },
        style = MaterialTheme.typography.titleLarge,
        fontSize = 18.sp,
        color = VinylColors.Ink
    )
}

@Composable
private fun LicenseDetails(onCollapse: () -> Unit) {
    val resources = LocalResources.current
    val sections by produceState<List<String>>(emptyList(), resources) {
        value = withContext(Dispatchers.IO) {
            try {
                val mit = resources.openRawResource(R.raw.starchord_license).bufferedReader().use { it.readText() }
                val notices = resources.assets.open("third_party/NOTICE.txt").bufferedReader().use { it.readText() }
                (mit.trim() + "\n\n" + notices.trim()).split(Regex("\n{2,}"))
            } catch (_: IOException) {
                listOf("未能读取许可文件，请收起后重试。")
            }
        }
    }
    LazyColumn(
        modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp)
            .background(VinylColors.Background, RoundedCornerShape(12.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (sections.isEmpty()) item { Text("正在读取许可文件…", color = VinylColors.SecondaryInk) }
        items(sections) { paragraph ->
            SelectionContainer {
                Text(
                    text = paragraph,
                    style = MaterialTheme.typography.bodyMedium,
                    lineHeight = 20.sp,
                    color = VinylColors.Ink
                )
            }
        }
    }
    TextButton(onClick = onCollapse, modifier = Modifier.fillMaxWidth()) {
        Text("收起许可原文", color = VinylColors.Accent)
    }
}
