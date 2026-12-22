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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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

/**
 * GBox 页面：用无障碍把 QQ 消息送进设备上的 Gemini / ChatGPT，再把回答读回来。
 * 不是反向代理，只是自动操作外部 App。
 */
@Composable
fun GboxScreen(container: AppContainer) {
    val context = LocalContext.current
    val enabled by container.gbox.enabled.collectAsState()
    val settings by container.settings.state.collectAsState()
    var installed by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    var ready by remember { mutableStateOf(Automation.ready) }
    // 每次进入本页都弹一次警告，允许关闭（离开再进来会重新弹）
    var showWarning by rememberSaveable { mutableStateOf(true) }

    fun refresh() {
        ready = Automation.ready
        installed = GboxBridge.APPS.associate { it.id to GboxBridge.installed(context, it.pkg) }
        container.gbox.refresh(context)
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
                        "GBox 通过无障碍把 QQ 机器人收到的消息送进 Gemini / ChatGPT 等外部应用，" +
                        "再读回它们的回答，作为模型列表里的一种「模型」。\n\n" +
                        "使用前提：\n" +
                        "· 已至少有一个可用模型（本机 / 云端 / 局域网均可）\n" +
                        "· 已开启无障碍（手机操控）\n" +
                        "· 网络环境可正常访问对应 AI 服务\n" +
                        "· 已在设备上安装对应应用（可在本页下载）",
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
                "用无障碍把消息转给 Gemini / ChatGPT 等外部 AI 应用，再读回回答"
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

        items(GboxBridge.APPS, key = { it.id }) { app ->
            val isInstalled = installed[app.id] == true
            val on = app.id in enabled
            val isActive = settings.activeModelId == "gbox:${app.id}"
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
                            if (isInstalled) "已安装" else "未安装 · 点击下方「下载」去应用商店",
                            color = if (isInstalled) Palette.Green else Palette.Amber,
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
                    if (isInstalled) {
                        GhostButton(
                            "打开",
                            Modifier.weight(1f),
                            Icons.Rounded.PlayArrow
                        ) { GboxBridge.launch(context, app.pkg) }
                    } else {
                        PrimaryButton(
                            "下载 / 去商店",
                            Modifier.weight(1f),
                            Icons.Rounded.Download
                        ) { GboxBridge.install(context, app.pkg) }
                    }
                    Switch(
                        checked = on,
                        onCheckedChange = { container.gbox.setEnabled(app.id, it) },
                        enabled = isInstalled
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    when {
                        !isInstalled -> "先下载并安装，安装完成后再打开「加入模型列表」"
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
                    "· GBox 不是反向代理，也不修改任何 App：它只是通过无障碍把消息输入到 Gemini / ChatGPT 等外部应用，再读取屏幕上的回答。\n" +
                        "· 此功能并非反代，被封号我们概不负责！请自行评估使用风险。\n" +
                        "· 需要网络环境能正常访问对应的 AI 服务，且应用本身已登录可用。\n" +
                        "· 下载完成后，在应用行打开「加入模型列表」，它就会出现在「模型」页和聊天页的模型选择器里。",
                    color = Palette.TextDim,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
    }
}
