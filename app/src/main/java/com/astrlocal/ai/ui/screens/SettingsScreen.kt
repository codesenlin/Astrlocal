package com.astrlocal.ai.ui.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.astrlocal.ai.core.AppContainer
import com.astrlocal.ai.core.Net
import com.astrlocal.ai.core.Settings
import com.astrlocal.ai.core.WebProviders
import com.astrlocal.ai.ui.components.GhostButton
import com.astrlocal.ai.ui.components.GlassCard
import com.astrlocal.ai.ui.components.Pill
import com.astrlocal.ai.ui.components.PrimaryButton
import com.astrlocal.ai.ui.components.SectionHeader
import com.astrlocal.ai.ui.theme.Palette
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(container: AppContainer) {
    val settings by container.settings.state.collectAsState()
    val engine by container.engine.state.collectAsState()
    var prompt by remember(settings.systemPrompt) { mutableStateOf(settings.systemPrompt) }

    fun set(transform: (Settings) -> Settings) = container.settings.update(transform)

    // 隐藏入口：连点版本号 8 次 → 弹出密码框 → 输入 admin 解锁开发者模式
    var devTaps by remember { mutableStateOf(0) }
    var devDialog by remember { mutableStateOf(false) }
    var devPwd by remember { mutableStateOf("") }
    var devErr by remember { mutableStateOf(false) }
    val ctx = LocalContext.current

    LazyColumn(
        Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 28.dp)
    ) {
        item {
            AppearanceCard(container)
        }
        item {
            BackgroundCard(container)
        }
        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("上下文长度", style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                    Spacer(Modifier.weight(1f))
                    Pill("${settings.ctxSize}", Palette.VioletSoft, filled = true)
                }
                Text(
                    "越大越能记住长对话，但占用更多内存。修改后需重新载入模型。",
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextFaint
                )
                Slider(
                    value = settings.ctxSize.toFloat(),
                    onValueChange = { v -> set { it.copy(ctxSize = v.toInt()) } },
                    valueRange = 512f..8192f,
                    steps = 14,
                    colors = SliderDefaults.colors(
                        thumbColor = Palette.Violet,
                        activeTrackColor = Palette.Violet,
                        inactiveTrackColor = Color.White.copy(alpha = 0.1f)
                    )
                )

                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("线程数", style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                    Spacer(Modifier.weight(1f))
                    Pill("${settings.threads} / ${container.device.cores}", Palette.Teal, filled = true)
                }
                Text(
                    "建议等于大核数量（本机 ${container.device.bigCores} 个大核），过多反而变慢。",
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextFaint
                )
                Slider(
                    value = settings.threads.toFloat(),
                    onValueChange = { v -> set { it.copy(threads = v.toInt().coerceAtLeast(1)) } },
                    valueRange = 1f..container.device.cores.toFloat().coerceAtLeast(2f),
                    steps = (container.device.cores - 2).coerceAtLeast(0),
                    colors = SliderDefaults.colors(
                        thumbColor = Palette.Teal,
                        activeTrackColor = Palette.Teal,
                        inactiveTrackColor = Color.White.copy(alpha = 0.1f)
                    )
                )

                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("最大输出", style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                    Spacer(Modifier.weight(1f))
                    Pill("${settings.maxTokens} tokens", Palette.Amber, filled = true)
                }
                Slider(
                    value = settings.maxTokens.toFloat(),
                    onValueChange = { v -> set { it.copy(maxTokens = v.toInt()) } },
                    valueRange = 64f..2048f,
                    steps = 30,
                    colors = SliderDefaults.colors(
                        thumbColor = Palette.Amber,
                        activeTrackColor = Palette.Amber,
                        inactiveTrackColor = Color.White.copy(alpha = 0.1f)
                    )
                )
            }
            Spacer(Modifier.height(16.dp))
        }

        item {
            SectionHeader("采样参数", "影响回答的随机性与重复度")
            Spacer(Modifier.height(10.dp))
            GlassCard(Modifier.fillMaxWidth()) {
                SliderRow(
                    "温度 temperature",
                    "%.2f".format(settings.temperature),
                    "越低越严谨，越高越发散"
                ) {
                    Slider(
                        value = settings.temperature,
                        onValueChange = { v -> set { it.copy(temperature = v) } },
                        valueRange = 0f..1.5f,
                        colors = SliderDefaults.colors(
                            thumbColor = Palette.Violet,
                            activeTrackColor = Palette.Violet,
                            inactiveTrackColor = Color.White.copy(alpha = 0.1f)
                        )
                    )
                }
                SliderRow("top_p", "%.2f".format(settings.topP), "核采样阈值") {
                    Slider(
                        value = settings.topP,
                        onValueChange = { v -> set { it.copy(topP = v) } },
                        valueRange = 0.1f..1f,
                        colors = SliderDefaults.colors(
                            thumbColor = Palette.Violet,
                            activeTrackColor = Palette.Violet,
                            inactiveTrackColor = Color.White.copy(alpha = 0.1f)
                        )
                    )
                }
                SliderRow("top_k", "${settings.topK}", "每步候选词数量") {
                    Slider(
                        value = settings.topK.toFloat(),
                        onValueChange = { v -> set { it.copy(topK = v.toInt()) } },
                        valueRange = 1f..100f,
                        colors = SliderDefaults.colors(
                            thumbColor = Palette.Violet,
                            activeTrackColor = Palette.Violet,
                            inactiveTrackColor = Color.White.copy(alpha = 0.1f)
                        )
                    )
                }
                SliderRow("重复惩罚", "%.2f".format(settings.repeatPenalty), "高于 1 可抑制复读") {
                    Slider(
                        value = settings.repeatPenalty,
                        onValueChange = { v -> set { it.copy(repeatPenalty = v) } },
                        valueRange = 1f..1.5f,
                        colors = SliderDefaults.colors(
                            thumbColor = Palette.Violet,
                            activeTrackColor = Palette.Violet,
                            inactiveTrackColor = Color.White.copy(alpha = 0.1f)
                        )
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        item {
            SectionHeader("本机接口", "外网 / 局域网访问地址与 API Key")
            Spacer(Modifier.height(10.dp))
            AccessSummary(container)
            Spacer(Modifier.height(16.dp))
        }

        item {
            AgentCard(container)
        }

        item {
            KeepAliveCard(container)
        }

        item {
            SectionHeader("机器人", "消息平台的 HTTP 接入端口")
            Spacer(Modifier.height(10.dp))
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("OneBot / Webhook 端口", style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                        Text(
                            "http://${Net.localIpv4() ?: "127.0.0.1"}:${settings.botPort}/onebot",
                            style = MaterialTheme.typography.labelMedium,
                            color = Palette.Teal,
                            maxLines = 1
                        )
                    }
                    Pill(
                        if (container.bot.running.value) "运行中" else "未运行",
                        if (container.bot.running.value) Palette.Green else Palette.TextFaint
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = settings.botPort.toString(),
                        onValueChange = { text ->
                            text.filter { it.isDigit() }.take(5).toIntOrNull()?.let { v ->
                                if (v in 1024..65535) set { s -> s.copy(botPort = v) }
                            }
                        },
                        modifier = Modifier.width(120.dp),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        textStyle = MaterialTheme.typography.bodyMedium,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = Palette.Surface,
                            unfocusedContainerColor = Palette.Surface.copy(alpha = 0.7f),
                            focusedBorderColor = Palette.Violet.copy(alpha = 0.6f),
                            unfocusedBorderColor = Palette.Stroke,
                            cursorColor = Palette.VioletSoft,
                            focusedTextColor = Palette.Text,
                            unfocusedTextColor = Palette.Text
                        )
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "改完重启机器人生效",
                        style = MaterialTheme.typography.labelMedium,
                        color = Palette.TextFaint
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        item {
            SectionHeader("联网搜索", "让模型在回答前先查一次网页")
            Spacer(Modifier.height(10.dp))
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "启用联网搜索",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Palette.Text,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = settings.webSearchEnabled,
                        onCheckedChange = { on ->
                            container.settings.update { it.copy(webSearchEnabled = on) }
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color(0xFF04120F),
                            checkedTrackColor = Palette.Teal,
                            uncheckedThumbColor = Palette.TextFaint,
                            uncheckedTrackColor = Palette.SurfaceHigh
                        )
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "聊天页顶部也有开关，随时可以临时开/关。搜索只在提问的那一次发生，结果会拼进提示词，不会上传对话历史。",
                    style = MaterialTheme.typography.labelSmall,
                    color = Palette.TextFaint,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(Modifier.height(12.dp))
                Text("搜索提供方", style = MaterialTheme.typography.titleSmall, color = Palette.Text)
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    WebProviders.all.forEach { entry ->
                        ProviderChip(
                            label = entry.second.substringBefore("（"),
                            selected = settings.searchProvider == entry.first,
                            onClick = {
                                container.settings.update { it.copy(searchProvider = entry.first) }
                            }
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    WebProviders.keyHint(settings.searchProvider),
                    style = MaterialTheme.typography.labelSmall,
                    color = Palette.TextFaint
                )

                if (settings.searchProvider != "duckduckgo") {
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = settings.searchKey,
                        onValueChange = { text ->
                            container.settings.update { it.copy(searchKey = text) }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("API Key", style = MaterialTheme.typography.labelMedium) },
                        placeholder = {
                            Text("粘贴服务商给的 Key", style = MaterialTheme.typography.labelMedium)
                        },
                        visualTransformation = PasswordVisualTransformation(),
                        shape = RoundedCornerShape(12.dp),
                        textStyle = MaterialTheme.typography.bodyMedium,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = Palette.Surface,
                            unfocusedContainerColor = Palette.Surface.copy(alpha = 0.7f),
                            focusedBorderColor = Palette.Teal.copy(alpha = 0.6f),
                            unfocusedBorderColor = Palette.Stroke,
                            cursorColor = Palette.Teal,
                            focusedTextColor = Palette.Text,
                            unfocusedTextColor = Palette.Text
                        )
                    )
                }

                if (settings.searchProvider.contains("searx")) {
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = settings.searchInstance,
                        onValueChange = { text ->
                            container.settings.update { it.copy(searchInstance = text) }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("实例地址", style = MaterialTheme.typography.labelMedium) },
                        placeholder = {
                            Text("https://searx.be", style = MaterialTheme.typography.labelMedium)
                        },
                        shape = RoundedCornerShape(12.dp),
                        textStyle = MaterialTheme.typography.bodyMedium,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = Palette.Surface,
                            unfocusedContainerColor = Palette.Surface.copy(alpha = 0.7f),
                            focusedBorderColor = Palette.Teal.copy(alpha = 0.6f),
                            unfocusedBorderColor = Palette.Stroke,
                            cursorColor = Palette.Teal,
                            focusedTextColor = Palette.Text,
                            unfocusedTextColor = Palette.Text
                        )
                    )
                }

                Spacer(Modifier.height(10.dp))
                Text(
                    "免费方案建议：\n" +
                        "· DuckDuckGo（默认）：免注册、免 Key，够日常用\n" +
                        "· Tavily：每月 1000 次免费，注册送 Key，效果最好\n" +
                        "· Brave Search：每月 2000 次免费，需要信用卡验证\n" +
                        "· SearXNG：自己找公共实例，完全免费但偶尔限流",
                    style = MaterialTheme.typography.labelSmall,
                    color = Palette.TextFaint
                )
            }
            Spacer(Modifier.height(16.dp))
        }

        item {
            SectionHeader("系统提示词", "每次新对话都会作为 system 消息发送")
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = prompt,
                onValueChange = {
                    prompt = it
                    set { s -> s.copy(systemPrompt = it) }
                },
                modifier = Modifier.fillMaxWidth(),
                minLines = 3,
                maxLines = 6,
                shape = RoundedCornerShape(16.dp),
                textStyle = MaterialTheme.typography.bodyMedium,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = Palette.Surface,
                    unfocusedContainerColor = Palette.Surface.copy(alpha = 0.7f),
                    focusedBorderColor = Palette.Violet.copy(alpha = 0.6f),
                    unfocusedBorderColor = Palette.Stroke,
                    cursorColor = Palette.VioletSoft,
                    focusedTextColor = Palette.Text,
                    unfocusedTextColor = Palette.Text
                )
            )
            Spacer(Modifier.height(16.dp))
        }

        item {
            PrimaryButton(
                "保存并重新载入模型",
                icon = Icons.Rounded.Refresh,
                modifier = Modifier.fillMaxWidth(),
                enabled = engine.modelPath.isNotBlank() && !engine.busy
            ) {
                container.scope.launch {
                    container.engine.load(
                        engine.modelPath,
                        engine.modelId,
                        engine.modelTitle,
                        container.settings.value
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "上下文与线程数只在载入时生效；采样参数立即生效。",
                style = MaterialTheme.typography.labelMedium,
                color = Palette.TextFaint
            )
            Spacer(Modifier.height(16.dp))
        }

        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("恢复默认参数", style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                        Text(
                            "保留已下载模型与 API Key",
                            style = MaterialTheme.typography.labelMedium,
                            color = Palette.TextFaint
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                GhostButton("恢复默认", Modifier.fillMaxWidth(), Icons.Rounded.RestartAlt) {
                    set {
                        it.copy(
                            ctxSize = 2048,
                            threads = container.device.threads,
                            batch = 256,
                            temperature = 0.70f,
                            topP = 0.90f,
                            topK = 40,
                            repeatPenalty = 1.10f,
                            maxTokens = 512
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().clickable {
                        if (settings.devUnlocked) {
                            Toast.makeText(ctx, "开发者模式已解锁", Toast.LENGTH_SHORT).show()
                        } else {
                            devTaps += 1
                            if (devTaps >= 8) {
                                devTaps = 0
                                devPwd = ""
                                devErr = false
                                devDialog = true
                            }
                        }
                    }.padding(vertical = 3.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("应用", style = MaterialTheme.typography.labelMedium, color = Palette.TextFaint)
                    Text(
                        "AstrLocal 1.0",
                        style = MaterialTheme.typography.labelMedium,
                        color = Palette.TextDim,
                        modifier = Modifier.padding(start = 12.dp)
                    )
                }
                InfoLine("内核", com.astrlocal.ai.core.engine.LlamaEngine.version)
                InfoLine("设备", container.device.deviceName)
                InfoLine("模型目录", container.models.modelsDir.absolutePath)
                InfoLine("可用存储", container.device.storageLabel)
                Spacer(Modifier.height(8.dp))
                Text(
                    "推理完全在本机 CPU 上完成，不联网、不上传对话内容。模型文件版权归各自发布者所有。",
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextFaint
                )
            }
            Spacer(Modifier.height(12.dp))
        }

        item {
            AboutSection()
        }
    }

    if (devDialog) {
        AlertDialog(
            onDismissRequest = { devDialog = false },
            title = { Text("开发者模式", fontWeight = FontWeight.SemiBold) },
            text = {
                Column {
                    Text(
                        "请输入密码",
                        style = MaterialTheme.typography.labelMedium,
                        color = Palette.TextFaint
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = devPwd,
                        onValueChange = { devPwd = it; devErr = false },
                        singleLine = true,
                        isError = devErr,
                        visualTransformation = PasswordVisualTransformation(),
                        label = { Text("密码") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (devErr) {
                        Spacer(Modifier.height(6.dp))
                        Text("密码错误", style = MaterialTheme.typography.labelMedium, color = Palette.Amber)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (devPwd.trim() == "admin") {
                        container.settings.update { it.copy(devUnlocked = true) }
                        devDialog = false
                        Toast.makeText(ctx, "开发者模式已解锁", Toast.LENGTH_SHORT).show()
                    } else {
                        devErr = true
                    }
                }) { Text("确定") }
            },
            dismissButton = {
                TextButton(onClick = { devDialog = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun AccessSummary(container: AppContainer) {
    val settings by container.settings.state.collectAsState()
    val clip = LocalClipboardManager.current
    var publicIp by remember { mutableStateOf<String?>(null) }
    var copied by remember { mutableStateOf("") }
    var showAllKeys by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { publicIp = Net.publicIpv4() }

    val lanUrl = container.api?.lanUrl
        ?: "http://${Net.localIpv4() ?: "127.0.0.1"}:${settings.serverPort}"
    val localUrl = "http://127.0.0.1:${settings.serverPort}"
    val wanUrl = publicIp?.let { "http://$it:${settings.serverPort}" }

    fun copy(value: String, tag: String) {
        clip.setText(AnnotatedString(value))
        copied = tag
    }

    GlassCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (container.api != null) "服务运行中 · 端口 ${settings.serverPort}"
                    else "服务未启动 · 端口 ${settings.serverPort}",
                    style = MaterialTheme.typography.titleMedium,
                    color = Palette.Text
                )
                Text(
                    "任何 OpenAI 兼容客户端都能直接接入",
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextFaint
                )
            }
            Switch(
                checked = container.api != null,
                onCheckedChange = { on -> if (on) container.startApi() else container.stopApi() },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color(0xFF04120F),
                    checkedTrackColor = Palette.Teal,
                    uncheckedThumbColor = Palette.TextFaint,
                    uncheckedTrackColor = Palette.SurfaceHigh
                )
            )
        }
        Spacer(Modifier.height(12.dp))
        AccessLine("局域网", lanUrl, copied == "lan") { copy(lanUrl, "lan") }
        Spacer(Modifier.height(6.dp))
        AccessLine(
            "公网",
            wanUrl ?: "未检测到（需公网 IP 或内网穿透）",
            copied == "wan"
        ) { wanUrl?.let { copy(it, "wan") } }
        Spacer(Modifier.height(6.dp))
        AccessLine("本机", localUrl, copied == "local") { copy(localUrl, "local") }

        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "API Key · ${settings.apiKeys.size} 个",
                style = MaterialTheme.typography.labelMedium,
                color = Palette.TextFaint,
                modifier = Modifier.weight(1f)
            )
            if (settings.apiKeys.size > 2) {
                Text(
                    if (showAllKeys) "收起" else "展开全部",
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.VioletSoft,
                    modifier = Modifier.clickable { showAllKeys = !showAllKeys }
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        val keys = if (showAllKeys) settings.apiKeys else settings.apiKeys.take(2)
        keys.forEach { key ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.White.copy(alpha = 0.035f))
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    key,
                    style = MaterialTheme.typography.labelLarge.copy(fontFamily = FontFamily.Monospace),
                    color = Palette.Teal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    Icons.Rounded.ContentCopy, "复制",
                    Modifier.size(15.dp).clickable { copy(key, key) },
                    tint = if (copied == key) Palette.Green else Palette.TextFaint
                )
            }
        }
        if (settings.apiKeys.isEmpty()) {
            Text(
                "还没有 Key，生成一个就能给其他设备用",
                style = MaterialTheme.typography.labelMedium,
                color = Palette.TextFaint
            )
        }
        Spacer(Modifier.height(10.dp))
        GhostButton(
            if (settings.apiKeys.isEmpty()) "生成 API Key" else "新增 API Key",
            Modifier.fillMaxWidth()
        ) { container.settings.addKey() }
    }
}

@Composable
private fun AccessLine(label: String, value: String, copied: Boolean, onCopy: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = 0.03f))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = Palette.TextFaint,
            modifier = Modifier.width(52.dp)
        )
        Text(
            value,
            style = MaterialTheme.typography.labelLarge.copy(fontFamily = FontFamily.Monospace),
            color = Palette.Text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Icon(
            Icons.Rounded.ContentCopy, "复制",
            Modifier.size(15.dp).clickable { onCopy() },
            tint = if (copied) Palette.Green else Palette.TextFaint
        )
    }
}

@Composable
private fun SliderRow(
    title: String,
    value: String,
    hint: String,
    content: @Composable () -> Unit
) {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                Text(hint, style = MaterialTheme.typography.labelMedium, color = Palette.TextFaint)
            }
            Text(
                value,
                style = MaterialTheme.typography.bodyMedium,
                color = Palette.VioletSoft,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Palette.Violet.copy(alpha = 0.12f))
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
        content()
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun InfoLine(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = Palette.TextFaint)
        Text(
            value,
            style = MaterialTheme.typography.labelMedium,
            color = Palette.TextDim,
            modifier = Modifier.padding(start = 12.dp)
        )
    }
}

@Composable
private fun ProviderChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(
                if (selected) Palette.Teal.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.04f)
            )
            .border(
                width = 1.dp,
                color = if (selected) Palette.Teal else Color.Transparent,
                shape = RoundedCornerShape(10.dp)
            )
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) Palette.Teal else Palette.TextFaint,
            maxLines = 1
        )
    }
}
