package com.astrlocal.ai.ui.screens

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.astrlocal.ai.core.Accents
import com.astrlocal.ai.core.AppContainer
import com.astrlocal.ai.core.Backgrounds
import com.astrlocal.ai.core.KeepAlive
import com.astrlocal.ai.core.agent.Automation
import com.astrlocal.ai.ui.components.AuthorCard
import com.astrlocal.ai.ui.components.DividerLine
import com.astrlocal.ai.ui.components.GhostButton
import com.astrlocal.ai.ui.components.GlassCard
import com.astrlocal.ai.ui.components.Pill
import com.astrlocal.ai.ui.components.SectionHeader
import com.astrlocal.ai.ui.theme.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.milliseconds

/* ------------------------------------------------------------------ 外观 */

@Composable
fun AppearanceCard(container: AppContainer) {
    val settings by container.settings.state.collectAsState()

    SectionHeader("外观", "换一套配色，或者切到浅色")
    Spacer(Modifier.height(10.dp))
    GlassCard(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Accents.all.forEach { p ->
                val on = settings.themeAccent == p.id
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { container.applyTheme(accentId = p.id) }
                        .padding(vertical = 4.dp)
                ) {
                    Box(
                        Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(Brush.linearGradient(listOf(p.accent, p.secondary)))
                            .then(if (on) Modifier.border(2.dp, Palette.Text, CircleShape) else Modifier),
                        contentAlignment = Alignment.Center
                    ) {
                        if (on) {
                            Icon(Icons.Rounded.Check, null, Modifier.size(15.dp), tint = Color.White)
                        }
                    }
                    Spacer(Modifier.height(5.dp))
                    Text(
                        text = p.label.take(2),
                        style = MaterialTheme.typography.labelSmall,
                        fontSize = 9.sp,
                        color = if (on) Palette.Text else Palette.TextFaint
                    )
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        DividerLine()
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("明暗模式", style = MaterialTheme.typography.bodyMedium, color = Palette.Text)
                Text(
                    if (settings.themeDark) "深色 · 夜里看着舒服" else "浅色 · 白天更清楚",
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextFaint
                )
            }
            ModeChip(settings.themeDark, onClick = { container.applyTheme(dark = true) }) {
                Icon(Icons.Rounded.DarkMode, null, Modifier.size(14.dp), tint = Palette.VioletSoft)
                Spacer(Modifier.width(4.dp))
                Text("深色", style = MaterialTheme.typography.labelMedium, color = Palette.Text)
            }
            Spacer(Modifier.width(8.dp))
            ModeChip(!settings.themeDark, onClick = { container.applyTheme(dark = false) }) {
                Icon(Icons.Rounded.LightMode, null, Modifier.size(14.dp), tint = Palette.Amber)
                Spacer(Modifier.width(4.dp))
                Text("浅色", style = MaterialTheme.typography.labelMedium, color = Palette.Text)
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "点色块立刻生效，不用重启模型或接口。",
            style = MaterialTheme.typography.labelMedium,
            color = Palette.TextFaint
        )
    }
    Spacer(Modifier.height(16.dp))
}

@Composable
private fun ModeChip(selected: Boolean, onClick: () -> Unit, content: @Composable () -> Unit) {
    Row(
        Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Palette.Violet.copy(alpha = 0.18f) else Palette.Surface)
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) { content() }
}

/* ------------------------------------------------------------------ 背景 */

@Composable
fun BackgroundCard(container: AppContainer) {
    val settings by container.settings.state.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) { Backgrounds.save(context, uri) }
                if (ok) {
                    container.settings.update { it.copy(bgImage = true) }
                    Toast.makeText(context, "背景已更换", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, "这张图读不出来，换一张试试", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val preview by produceState<android.graphics.Bitmap?>(null, settings.bgImage) {
        value = if (settings.bgImage && Backgrounds.exists(context)) {
            withContext(Dispatchers.IO) {
                runCatching { BitmapFactory.decodeFile(Backgrounds.file(context).absolutePath) }.getOrNull()
            }
        } else null
    }

    SectionHeader("背景", "用自己的图片做整个应用的壁纸")
    Spacer(Modifier.height(10.dp))
    GlassCard(Modifier.fillMaxWidth()) {
        val bmp = preview
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "背景预览",
                modifier = Modifier
                    .fillMaxWidth()
                    .height(150.dp)
                    .clip(RoundedCornerShape(14.dp)),
                contentScale = ContentScale.Crop
            )
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("压暗程度", style = MaterialTheme.typography.bodyMedium, color = Palette.Text)
                Spacer(Modifier.weight(1f))
                Text(
                    "${(settings.bgDim * 100).toInt()}%",
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextFaint
                )
            }
            Slider(
                value = settings.bgDim,
                onValueChange = { v -> container.settings.update { it.copy(bgDim = v) } },
                valueRange = 0f..0.8f,
                colors = SliderDefaults.colors(
                    thumbColor = Palette.Violet,
                    activeTrackColor = Palette.Violet,
                    inactiveTrackColor = Color.White.copy(alpha = 0.1f)
                )
            )
        } else {
            Text(
                "现在用的是默认光斑背景。",
                style = MaterialTheme.typography.bodyMedium,
                color = Palette.TextDim
            )
            Spacer(Modifier.height(10.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GhostButton("从相册选择") { picker.launch("image/*") }
            if (settings.bgImage) {
                GhostButton("清除背景") {
                    Backgrounds.clear(context)
                    container.settings.update { it.copy(bgImage = false) }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            "想用 N0VA 人工桌面（n0va.mihoyo.com）里的壁纸：在那边下好图或截好图，" +
                "回到这里点「从相册选择」就能设成背景。官方 App 的壁纸没有公开下载接口，没法直接打包进来。",
            style = MaterialTheme.typography.labelMedium,
            color = Palette.TextFaint
        )
        Spacer(Modifier.height(8.dp))
        GhostButton("打开 N0VA 官网") {
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://n0va.mihoyo.com")))
            }.onFailure {
                Toast.makeText(context, "没有可用的浏览器", Toast.LENGTH_SHORT).show()
            }
        }
    }
    Spacer(Modifier.height(16.dp))
}

/* ------------------------------------------------------------------ AI 操控 */

@Composable
fun AgentCard(container: AppContainer) {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1200.milliseconds)
            tick++
        }
    }
    val ready = remember(tick) { Automation.ready }
    var folderLabel by remember(tick) { mutableStateOf(container.workspace.displayPath) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            container.workspace.setFolder(uri)
            folderLabel = container.workspace.displayPath
        }
    }

    SectionHeader("AI 操控手机", "给了无障碍权限，它才能自己点按钮")
    Spacer(Modifier.height(10.dp))
    GlassCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.PhoneAndroid, null, Modifier.size(20.dp), tint = Palette.Amber)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("无障碍服务", style = MaterialTheme.typography.bodyMedium, color = Palette.Text)
                Text(
                    if (ready) "已开启，聊天页的「操控」开关能用了" else "未开启，需要去系统设置里打开",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (ready) Palette.Green else Palette.TextFaint
                )
            }
            Pill(if (ready) "已开启" else "未开启", if (ready) Palette.Green else Palette.Amber)
        }
        Spacer(Modifier.height(10.dp))
        GhostButton(
            text = if (ready) "打开系统设置" else "去开启",
            modifier = Modifier.fillMaxWidth()
        ) {
            try {
                context.startActivity(
                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Throwable) {
                // 某些 ROM 没有这个设置页，打不开就算了
            }
        }
        Spacer(Modifier.height(14.dp))
        DividerLine()
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.FolderOpen, null, Modifier.size(18.dp), tint = Palette.Teal)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("工作区目录", style = MaterialTheme.typography.bodyMedium, color = Palette.Text)
                Text(
                    folderLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextFaint
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GhostButton("选择文件夹", Modifier.weight(1f), Icons.Rounded.FolderOpen) {
                picker.launch(null)
            }
            GhostButton("用应用目录", Modifier.weight(1f)) {
                container.workspace.clearFolder()
                folderLabel = container.workspace.displayPath
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "AI 只会往这个目录里写文件。它想改已有文件时会先问你：同意就覆盖，不同意会自动存成「名字 (1).扩展名」，原文件不动。",
            style = MaterialTheme.typography.labelMedium,
            color = Palette.TextFaint
        )
    }
    Spacer(Modifier.height(16.dp))
}

/* ------------------------------------------------------------------ 关于 */

@Composable
fun AboutSection() {
    SectionHeader("关于", "这个 App 是谁做的")
    Spacer(Modifier.height(10.dp))
    AuthorCard()
    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        Text(
            "AstrLocal · 本地推理 · v1.4.0",
            style = MaterialTheme.typography.labelMedium,
            color = Palette.TextFaint
        )
    }
    Spacer(Modifier.height(20.dp))
}
/**
 * 后台保活。
 *
 * 安卓上没有「一个开关就永远活着」这回事，这三件事才是真正决定机器人能不能在息屏后回消息的：
 * 前台服务（已随机器人启动）+ 电池优化白名单 + 厂商自启动开关。前两个能由 App 引导，
 * 最后一个只能带用户去系统页面。
 */
@Composable
fun KeepAliveCard(container: AppContainer) {
    val context = LocalContext.current
    var ignoring by remember { mutableStateOf(KeepAlive.isIgnoringBattery(context)) }

    // 用户去系统设置改完回来，状态要跟着变，所以每隔 1.5 秒重新探一次
    LaunchedEffect(Unit) {
        while (true) {
            ignoring = KeepAlive.isIgnoringBattery(context)
            delay(1500.milliseconds)
        }
    }

    GlassCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("后台保活", style = MaterialTheme.typography.titleMedium, color = Palette.Text)
            Spacer(Modifier.width(8.dp))
            Pill(if (ignoring) "已白名单" else "受限", if (ignoring) Palette.Green else Palette.Amber)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            KeepAlive.statusText(context),
            style = MaterialTheme.typography.bodySmall,
            color = Palette.TextFaint
        )

        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GhostButton(
                text = if (ignoring) "已在白名单" else "加入白名单",
                enabled = !ignoring,
                onClick = { KeepAlive.requestIgnoreBattery(context) }
            )
            GhostButton(
                text = "应用设置",
                onClick = { KeepAlive.openAppSettings(context) }
            )
        }

        Spacer(Modifier.height(12.dp))
        DividerLine()
        Spacer(Modifier.height(10.dp))
        KeepAliveLine("1", "前台服务 + 常驻通知", "机器人启动时自动挂上，通知栏能看到「机器人运行中」就说明它在跑。")
        KeepAliveLine("2", "电池优化白名单", "不加的话，息屏十几分钟后长轮询会被 Doze 冻住，表现就是「消息不回」。")
        KeepAliveLine("3", "厂商自启动", "小米/OPPO/vivo 等还要在系统设置里允许自启动与后台运行，这个没有 API，只能手动给。")

        Spacer(Modifier.height(10.dp))
        Text(
            "另外：机器人运行时会持有一个 CPU 唤醒锁和一个 WiFi 高性能锁（不亮屏，随服务释放），" +
                "这样息屏后心跳才不掉。长期挂着会比平时多耗一点电，这是常驻的代价。",
            style = MaterialTheme.typography.labelSmall,
            color = Palette.TextFaint
        )
    }
}

@Composable
private fun KeepAliveLine(index: String, title: String, desc: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Text(
            index,
            style = MaterialTheme.typography.labelMedium,
            color = Palette.Teal,
            modifier = Modifier.width(18.dp)
        )
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = Palette.Text)
            Text(desc, style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint)
        }
    }
}
