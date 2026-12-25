package com.astrlocal.ai.ui.screens

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.astrlocal.ai.core.AppContainer
import com.astrlocal.ai.core.agent.Automation
import com.astrlocal.ai.core.gbox.GboxBridge
import com.astrlocal.ai.ui.components.GhostButton
import com.astrlocal.ai.ui.components.GlassCard
import com.astrlocal.ai.ui.components.Pill
import com.astrlocal.ai.ui.components.PrimaryButton
import com.astrlocal.ai.ui.components.SectionHeader
import com.astrlocal.ai.ui.theme.Palette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

private fun mb(bytes: Long): String = "%.1f".format(bytes / 1048576.0)

/**
 * GBox 页面：把 QQ 消息送进设备上的 Gemini / ChatGPT / Claude / Grok 等外部 AI 应用，再把回答读回来。
 * 上方负责 GBox 容器（gboxlab.com，自带 Google Play 商店）的下载与安装。
 * 不是反向代理，只是自动操作外部 App。
 */
@Composable
fun GboxScreen(container: AppContainer) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val enabled by container.gbox.enabled.collectAsState()
    val settings by container.settings.state.collectAsState()
    var systemInstalled by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    var gboxOk by remember { mutableStateOf(GboxBridge.gboxInstalled(context)) }
    var ready by remember { mutableStateOf(Automation.ready) }
    // 每次进入本页都弹一次警告，允许关闭（离开再进来会重新弹）
    var showWarning by rememberSaveable { mutableStateOf(true) }
    // GBox 下载 / 安装状态
    var gboxPct by remember { mutableStateOf<Int?>(null) }
    var gboxMsg by remember { mutableStateOf("") }
    var gboxFile by remember { mutableStateOf<File?>(null) }
    // 各应用在 GBox 商店里的进度与结果
    val appMsg = remember { mutableStateMapOf<String, String>() }
    val appBusy = remember { mutableStateMapOf<String, Boolean>() }

    fun refresh() {
        ready = Automation.ready
        gboxOk = GboxBridge.gboxInstalled(context)
        systemInstalled = GboxBridge.APPS.associate { it.id to GboxBridge.installed(context, it.pkg) }
        container.gbox.refresh(context)
    }

    fun startDownload() {
        if (gboxPct != null) return
        gboxMsg = ""
        gboxPct = -1
        scope.launch {
            val file = GboxBridge.downloadGbox(context) { pct, done, total ->
                scope.launch {
                    if (pct >= 0) gboxPct = pct
                    gboxMsg = if (total > 0) {
                        "正在下载 GBox… ${pct}% · ${mb(done)} / ${mb(total)} MB"
                    } else {
                        "正在下载 GBox… ${mb(done)} MB"
                    }
                }
            }
            gboxPct = null
            if (file != null) {
                gboxFile = file
                gboxMsg = "下载完成（${mb(file.length())} MB），点「安装 GBox」"
            } else {
                gboxMsg = "GBox 下载失败：检查网络后重试，或到 gboxlab.com 手动下载"
            }
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            refresh()
            delay(2000L)
        }
    }

    if (showWarning) {
        AlertDialog(
            onDismissRequest = { showWarning = false },
            title = { Text("GBox 警告", fontWeight = FontWeight.SemiBold) },
            text = {
                Text(
                    "此功能并非反代，被封号我们概不负责！\n\n" +
                        "GBox 通过无障碍把 QQ 机器人收到的消息送进 Gemini / ChatGPT / Claude / Grok 等外部应用，" +
                        "再读回它们的回答，作为模型列表里的一种「模型」。\n\n" +
                        "GBox 容器（gboxlab.com）自带 Google Play 商店：装了它之后，AI 可以在 GBox 里自动打开商店并点安装。" +
                        "也可以不装 GBox —— 直接装在系统里的应用同样能用。\n\n" +
                        "使用前提：\n" +
                        "· 已至少有一个可用模型（本机 / 云端 / 局域网均可）\n" +
                        "· 已开启无障碍（手机操控）\n" +
                        "· 网络环境可正常访问对应 AI 服务\n" +
                        "· 已安装对应应用（可在本页通过 GBox 或系统商店下载）",
                    color = Palette.TextDim
                )
            },
            confirmButton = {
                TextButton(onClick = { showWarning = false }) { Text("我知道了") }
            }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            SectionHeader(
                "GBox 外部 AI 应用",
                "用无障碍把消息转给 Gemini / ChatGPT / Claude / Grok 等外部 AI 应用，再读回回答"
            )
        }

        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Rounded.SmartToy,
                        null,
                        modifier = Modifier.size(22.dp),
                        tint = if (ready) Palette.Green else Palette.Amber
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "无障碍（手机操控）",
                            color = Palette.Text,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            if (ready) "已开启，GBox 可以自动操作外部应用"
                            else "未开启。GBox 依赖无障碍自动点按与输入，必须开启。",
                            color = Palette.TextDim,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Pill(
                        if (ready) "已开启" else "未开启",
                        if (ready) Palette.Green else Palette.Amber,
                        filled = true
                    )
                }
                if (!ready) {
                    Spacer(Modifier.height(10.dp))
                    PrimaryButton("去开启无障碍", Modifier.fillMaxWidth()) {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                GhostButton("刷新状态", Modifier.fillMaxWidth(), Icons.Rounded.Refresh) { refresh() }
            }
        }

        // ---------------- GBox 容器（gboxlab.com，自带 Google Play 商店） ----------------
        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Rounded.Apps,
                        null,
                        modifier = Modifier.size(22.dp),
                        tint = Palette.VioletSoft
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "GBox（Google 盒子）",
                                color = Palette.Text,
                                fontWeight = FontWeight.SemiBold,
                                style = MaterialTheme.typography.titleMedium
                            )
                            Spacer(Modifier.width(8.dp))
                            Pill("可选", Palette.Violet, filled = true)
                        }
                        Text(
                            if (gboxOk) "已安装 · 自带 Google Play 商店"
                            else "未安装 · 自带 Google Play 商店（约 122 MB）",
                            color = if (gboxOk) Palette.Green else Palette.Amber,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "GBox 是 gboxlab.com 的 Google 服务盒子，里面自带 Google Play 商店。" +
                        "Gemini / ChatGPT / Claude / Grok 等应用可以装在 GBox 里，然后由 AI 自动在 GBox 的商店里下载。" +
                        "不装 GBox 也不影响本机模型和云端模型。",
                    color = Palette.TextDim,
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.height(10.dp))
                if (!gboxOk) {
                    val pct = gboxPct
                    if (pct != null) {
                        LinearProgressIndicator(
                            progress = { (pct.coerceAtLeast(0)) / 100f },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                    val file = gboxFile
                    if (file != null) {
                        PrimaryButton(
                            "安装 GBox",
                            Modifier.fillMaxWidth(),
                            Icons.Rounded.Download
                        ) { gboxMsg = GboxBridge.installApk(context, file) }
                    } else if (pct == null) {
                        PrimaryButton(
                            "下载 GBox（约 122 MB）",
                            Modifier.fillMaxWidth(),
                            Icons.Rounded.Download
                        ) { startDownload() }
                    }
                    Spacer(Modifier.height(6.dp))
                    GhostButton("打开 gboxlab.com 官网", Modifier.fillMaxWidth()) {
                        GboxBridge.openSite(context)
                    }
                } else {
                    PrimaryButton(
                        "打开 GBox",
                        Modifier.fillMaxWidth(),
                        Icons.Rounded.PlayArrow
                    ) { GboxBridge.launch(context, GboxBridge.GBOX_PKG) }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "下一步：在 GBox 里登录 Google 账号，然后在下面的应用卡片点「GBox 商店下载」，" +
                            "AI 会在 GBox 的商店里自动点安装。",
                        color = Palette.TextFaint,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                if (gboxMsg.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        gboxMsg,
                        color = Palette.TextFaint,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        items(GboxBridge.APPS, key = { it.id }) { app ->
            val sysHere = systemInstalled[app.id] == true
            val canUse = sysHere || gboxOk
            val on = app.id in enabled
            val isActive = settings.activeModelId == "gbox:${app.id}"
            val busyNow = appBusy[app.id] == true
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Rounded.Apps,
                        null,
                        modifier = Modifier.size(22.dp),
                        tint = Palette.VioletSoft
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                app.title,
                                color = Palette.Text,
                                fontWeight = FontWeight.SemiBold,
                                style = MaterialTheme.typography.titleMedium
                            )
                            Spacer(Modifier.width(8.dp))
                            Pill("GBox", Palette.Violet, filled = true)
                        }
                        Text(
                            app.pkg,
                            color = Palette.TextFaint,
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            when {
                                sysHere -> "系统里已安装"
                                gboxOk -> "未在系统里检测到 · 装进 GBox 也可以，直接打开开关使用"
                                else -> "未安装 · 先装 GBox，或点「系统商店」"
                            },
                            color = if (canUse) Palette.Green else Palette.Amber,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    when {
                        sysHere -> GhostButton(
                            "打开",
                            Modifier.weight(1f),
                            Icons.Rounded.PlayArrow
                        ) { GboxBridge.launch(context, app.pkg) }

                        gboxOk -> PrimaryButton(
                            if (busyNow) "正在处理…" else "GBox 商店下载",
                            Modifier.weight(1f),
                            Icons.Rounded.Download,
                            enabled = !busyNow
                        ) {
                            if (!busyNow) {
                                appBusy[app.id] = true
                                appMsg[app.id] = "正在打开 GBox 商店…"
                                scope.launch {
                                    val result = runCatching {
                                        GboxBridge.installViaGboxStore(context, app) { step ->
                                            appMsg[app.id] = step
                                        }
                                    }.getOrElse { "自动操作出错：${it.message ?: "未知"}" }
                                    appMsg[app.id] = result
                                    appBusy[app.id] = false
                                }
                            }
                        }

                        else -> PrimaryButton(
                            "系统商店",
                            Modifier.weight(1f),
                            Icons.Rounded.Download
                        ) { GboxBridge.install(context, app.pkg) }
                    }
                    Switch(
                        checked = on,
                        onCheckedChange = { container.gbox.setEnabled(app.id, it) },
                        enabled = canUse
                    )
                }
                appMsg[app.id]?.let { m ->
                    Spacer(Modifier.height(6.dp))
                    Text(
                        m,
                        color = Palette.TextFaint,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    when {
                        !canUse -> "先下载并安装，安装完成后再打开「加入模型列表」"
                        isActive -> "已加入模型列表，并且当前正在使用"
                        on -> "已加入模型列表，可在「模型」页或聊天页的模型选择器里选中它"
                        else -> "打开右侧开关，把它加入模型列表"
                    },
                    color = Palette.TextFaint,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Text(
                    "说明",
                    color = Palette.Text,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "· GBox 不是反向代理，也不修改任何 App：它只是通过无障碍把消息输入到 Gemini / ChatGPT / Claude / Grok 等外部应用，再读取屏幕上的回答。\n" +
                        "· 此功能并非反代，被封号我们概不负责！请自行评估使用风险。\n" +
                        "· GBox 容器里的 Google Play 商店需要先登录 Google 账号；「GBox 商店下载」会自动打开商店、点安装，登录和付款这类步骤仍要你手动完成。\n" +
                        "· 需要网络环境能正常访问对应的 AI 服务，且应用本身已登录可用。\n" +
                        "· 下载完成后，在应用行打开「加入模型列表」，它就会出现在「模型」页和聊天页的模型选择器里。",
                    color = Palette.TextDim,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
    }
}
