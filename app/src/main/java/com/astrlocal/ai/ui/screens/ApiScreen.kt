package com.astrlocal.ai.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.astrlocal.ai.core.AppContainer
import com.astrlocal.ai.core.Net
import com.astrlocal.ai.ui.components.DividerLine
import com.astrlocal.ai.ui.components.Dot
import com.astrlocal.ai.ui.components.GhostButton
import com.astrlocal.ai.ui.components.GlassCard
import com.astrlocal.ai.ui.components.Pill
import com.astrlocal.ai.ui.components.PrimaryButton
import com.astrlocal.ai.ui.components.SectionHeader
import com.astrlocal.ai.ui.rememberClipText
import com.astrlocal.ai.ui.theme.Palette
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds

@Composable
fun ApiScreen(container: AppContainer) {
    val settings by container.settings.state.collectAsState()
    val engine by container.engine.state.collectAsState()
    val scope = rememberCoroutineScope()
    val clipText = rememberClipText()

    var portText by remember(settings.serverPort) { mutableStateOf(settings.serverPort.toString()) }
    var publicIp by remember { mutableStateOf<String?>(null) }
    var copied by remember { mutableStateOf("") }

    LaunchedEffect(Unit) { publicIp = Net.publicIpv4() }

    val api = container.api
    val running = api != null
    val lanUrl = api?.lanUrl ?: "http://${Net.localIpv4() ?: "127.0.0.1"}:${settings.serverPort}"
    val localUrl = "http://127.0.0.1:${settings.serverPort}"
    val firstKey = settings.apiKeys.firstOrNull() ?: ""

    fun copy(text: String, tag: String) {
        clipText(text)
        copied = tag
    }

    LazyColumn(
        Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 28.dp)
    ) {
        item {
            GlassCard(
                Modifier.fillMaxWidth(),
                borderColor = if (running) Palette.Teal.copy(alpha = 0.4f) else Palette.Stroke
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Dot(if (running) Palette.Teal else Palette.TextFaint)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (running) "HTTP 服务运行中" else "HTTP 服务已停止",
                            style = MaterialTheme.typography.titleMedium,
                            color = Palette.Text
                        )
                        Text(
                            if (running) "端口 ${settings.serverPort} · 已处理 ${api.requests} 个请求"
                            else "开启后可用任意 OpenAI 客户端接入",
                            style = MaterialTheme.typography.labelMedium,
                            color = Palette.TextFaint
                        )
                    }
                    Switch(
                        checked = running,
                        onCheckedChange = { on ->
                            if (on) container.startApi() else container.stopApi()
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color(0xFF04120F),
                            checkedTrackColor = Palette.Teal,
                            uncheckedThumbColor = Palette.TextFaint,
                            uncheckedTrackColor = Palette.SurfaceHigh
                        )
                    )
                }
                Spacer(Modifier.height(14.dp))
                DividerLine()
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("端口", style = MaterialTheme.typography.labelMedium, color = Palette.TextFaint)
                        Spacer(Modifier.height(4.dp))
                        OutlinedTextField(
                            value = portText,
                            onValueChange = { portText = it.filter(Char::isDigit).take(5) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            textStyle = MaterialTheme.typography.bodyLarge,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = Palette.Surface,
                                unfocusedContainerColor = Palette.Surface,
                                focusedBorderColor = Palette.Violet.copy(alpha = 0.6f),
                                unfocusedBorderColor = Palette.Stroke,
                                cursorColor = Palette.VioletSoft,
                                focusedTextColor = Palette.Text,
                                unfocusedTextColor = Palette.Text
                            )
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    GhostButton(
                        "应用",
                        Modifier.padding(top = 18.dp),
                        Icons.Rounded.Refresh
                    ) {
                        val p = portText.toIntOrNull() ?: return@GhostButton
                        if (p in 1024..65535) {
                            container.settings.update { it.copy(serverPort = p) }
                            if (settings.serverEnabled) container.startApi()
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        item {
            SectionHeader("访问地址", "同一 Wi-Fi 下的设备可直接调用")
            Spacer(Modifier.height(10.dp))
        }

        item {
            AddressRow(
                icon = Icons.Rounded.Lan,
                label = "局域网地址",
                value = lanUrl,
                tint = Palette.Teal,
                copied = copied == "lan"
            ) { copy(lanUrl, "lan") }
            Spacer(Modifier.height(10.dp))
            AddressRow(
                icon = Icons.Rounded.Public,
                label = "公网地址",
                value = if (publicIp != null) "http://$publicIp:${settings.serverPort}"
                else "未检测到（需公网 IP 或内网穿透）",
                tint = if (publicIp != null) Palette.Amber else Palette.TextFaint,
                copied = copied == "wan"
            ) { if (publicIp != null) copy("http://$publicIp:${settings.serverPort}", "wan") }
            Spacer(Modifier.height(10.dp))
            AddressRow(
                icon = Icons.Rounded.Lan,
                label = "本机地址",
                value = localUrl,
                tint = Palette.VioletSoft,
                copied = copied == "local"
            ) { copy(localUrl, "local") }
            Spacer(Modifier.height(16.dp))
        }

        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("API Key 鉴权", style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                        Text(
                            "关闭后任何设备都能直接调用该端口",
                            style = MaterialTheme.typography.labelMedium,
                            color = Palette.TextFaint
                        )
                    }
                    Switch(
                        checked = settings.requireKey,
                        onCheckedChange = { on ->
                            container.settings.update { it.copy(requireKey = on) }
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color(0xFF04120F),
                            checkedTrackColor = Palette.Teal,
                            uncheckedThumbColor = Palette.TextFaint,
                            uncheckedTrackColor = Palette.SurfaceHigh
                        )
                    )
                }
                Spacer(Modifier.height(12.dp))
                if (settings.apiKeys.isEmpty()) {
                    GhostButton("生成 API Key", Modifier.fillMaxWidth()) {
                        container.settings.addKey()
                    }
                } else {
                    settings.apiKeys.forEach { key ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.White.copy(alpha = 0.035f))
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                key,
                                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                                color = Palette.Teal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                Icons.Rounded.ContentCopy, "复制",
                                Modifier
                                    .size(16.dp)
                                    .clickable { copy(key, key) },
                                tint = if (copied == key) Palette.Green else Palette.TextFaint
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                "删除",
                                style = MaterialTheme.typography.labelMedium,
                                color = Palette.Rose.copy(alpha = 0.8f),
                                modifier = Modifier.clickable {
                                    container.settings.removeKey(key)
                                }
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    GhostButton("新增一个 Key", Modifier.fillMaxWidth()) {
                        container.settings.addKey()
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        item {
            SectionHeader("配对码", "让另一台手机把这台设备的模型加进列表")
            Spacer(Modifier.height(10.dp))
            PairCard(container)
            Spacer(Modifier.height(18.dp))
        }

        item {
            SectionHeader("公网访问", "内置 Cloudflare Tunnel，不用碰路由器")
            Spacer(Modifier.height(10.dp))
            TunnelCard(container)
            Spacer(Modifier.height(18.dp))
        }

        item {
            SectionHeader("调用示例", "与 OpenAI 接口完全一致")
            Spacer(Modifier.height(10.dp))
            GlassCard(Modifier.fillMaxWidth(), padding = 0.dp) {
                Column(Modifier.padding(14.dp)) {
                    Text(
                        "curl 测试",
                        style = MaterialTheme.typography.labelMedium,
                        color = Palette.TextFaint
                    )
                    Spacer(Modifier.height(8.dp))
                    val snippet = """
                        curl $localUrl/v1/chat/completions \
                          -H "Content-Type: application/json" \
                          -H "Authorization: Bearer ${firstKey.ifBlank { "sk-astr-xxxx" }}" \
                          -d '{"model":"${engine.modelId.ifBlank { "local" }}",
                               "messages":[{"role":"user","content":"你好"}],
                               "stream":false}'
                    """.trimIndent()
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF060A11))
                            .padding(12.dp)
                    ) {
                        Text(
                            snippet,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.5.sp
                            ),
                            color = Palette.TextDim
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Pill("POST /v1/chat/completions", Palette.VioletSoft)
                        Pill("GET /v1/models", Palette.VioletSoft)
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "提示：把上面的地址填进任意支持 OpenAI 的应用（如 ChatBox、NextChat）即可使用本机模型；想让外网直接访问，用上面的 Cloudflare Tunnel 生成公网地址。",
                style = MaterialTheme.typography.labelMedium,
                color = Palette.TextFaint
            )
        }
    }
}

@Composable
private fun TunnelCard(container: AppContainer) {
    val settings by container.settings.state.collectAsState()
    val tstate by container.tunnel.state.collectAsState()
    val clipText = rememberClipText()
    var token by remember { mutableStateOf(settings.tunnelToken) }
    var host by remember { mutableStateOf(settings.tunnelHost) }
    var showLog by remember { mutableStateOf(false) }
    var copiedUrl by remember { mutableStateOf(false) }

    val activeUrl = tstate.url.ifBlank { if (tstate.host.isNotBlank()) "https://${tstate.host}" else "" }
    val color = when {
        tstate.running -> Palette.Teal
        tstate.starting -> Palette.Amber
        !container.tunnel.supported -> Palette.Rose
        else -> Palette.TextFaint
    }

    GlassCard(Modifier.fillMaxWidth(), borderColor = color.copy(alpha = 0.35f)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Dot(color)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    when {
                        tstate.running -> "公网隧道运行中"
                        tstate.starting -> "正在连接 Cloudflare…"
                        !container.tunnel.supported -> "未内置 cloudflared"
                        else -> "公网隧道未开启"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    color = Palette.Text
                )
                Text(
                    tstate.message,
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextFaint
                )
            }
            Pill(
                when (tstate.mode) {
                    com.astrlocal.ai.core.TunnelManager.Mode.QUICK -> "临时"
                    com.astrlocal.ai.core.TunnelManager.Mode.TOKEN -> "域名"
                    else -> "关"
                },
                color,
                filled = tstate.running
            )
        }

        if (activeUrl.isNotBlank()) {
            Spacer(Modifier.height(12.dp))
            AddressRow(
                icon = Icons.Rounded.Public,
                label = "公网地址（已转发到本机 ${settings.serverPort} 端口）",
                value = activeUrl,
                tint = Palette.Teal,
                copied = copiedUrl
            ) {
                clipText(activeUrl)
                copiedUrl = true
            }
        }

        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (tstate.running || tstate.starting) {
                GhostButton("停止隧道", Modifier.weight(1f)) {
                    container.tunnel.stop()
                }
            } else {
                PrimaryButton("一键开启临时地址", Modifier.weight(1f), Icons.Rounded.Public) {
                    container.tunnel.startQuick()
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "临时地址不需要任何账号，几十秒就能拿到一个 https://xxx.trycloudflare.com，关掉应用即失效。",
            style = MaterialTheme.typography.labelMedium,
            color = Palette.TextFaint
        )

        Spacer(Modifier.height(16.dp))
        DividerLine()
        Spacer(Modifier.height(14.dp))
        Text("用自己的域名", style = MaterialTheme.typography.titleSmall, color = Palette.Text)
        Text(
            "在 Cloudflare Zero Trust → Networks → Tunnels 建一个隧道，复制 token 粘到下面，公网主机名填你在 DNS 里绑好的域名。\n" +
                "关键一步：在这个隧道的 Public Hostname 里把 Service 指向 http://127.0.0.1:${settings.serverPort}，" +
                "公网域名就会自动落到本机的这个端口上。",
            style = MaterialTheme.typography.labelMedium,
            color = Palette.TextFaint
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = token,
            onValueChange = { token = it.trim() },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("Tunnel token", style = MaterialTheme.typography.labelMedium) },
            shape = RoundedCornerShape(12.dp),
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = Palette.Surface,
                unfocusedContainerColor = Palette.Surface,
                focusedBorderColor = Palette.Violet.copy(alpha = 0.6f),
                unfocusedBorderColor = Palette.Stroke,
                cursorColor = Palette.VioletSoft,
                focusedTextColor = Palette.Text,
                unfocusedTextColor = Palette.Text
            )
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = host,
            onValueChange = { host = it.trim() },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("公网主机名", style = MaterialTheme.typography.labelMedium) },
            placeholder = { Text("ai.example.com", style = MaterialTheme.typography.labelMedium, color = Palette.TextFaint) },
            shape = RoundedCornerShape(12.dp),
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = Palette.Surface,
                unfocusedContainerColor = Palette.Surface,
                focusedBorderColor = Palette.Violet.copy(alpha = 0.6f),
                unfocusedBorderColor = Palette.Stroke,
                cursorColor = Palette.VioletSoft,
                focusedTextColor = Palette.Text,
                unfocusedTextColor = Palette.Text
            )
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GhostButton("保存并用它连接", Modifier.weight(1f), Icons.Rounded.Refresh) {
                container.settings.update {
                    it.copy(tunnelToken = token, tunnelHost = host, tunnelMode = "token")
                }
                container.tunnel.startToken(token, host)
            }
        }

        if (tstate.lines.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Text(
                if (showLog) "收起日志" else "查看日志",
                style = MaterialTheme.typography.labelMedium,
                color = Palette.VioletSoft,
                modifier = Modifier.clickable { showLog = !showLog }
            )
            if (showLog) {
                Spacer(Modifier.height(8.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF060A11))
                        .padding(10.dp)
                ) {
                    Text(
                        tstate.lines.takeLast(14).joinToString("\n"),
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp
                        ),
                        color = Palette.TextDim
                    )
                }
            }
        }
    }
}

@Composable
private fun AddressRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    value: String,
    tint: Color,
    copied: Boolean,
    onCopy: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White.copy(alpha = 0.035f))
            .border(1.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(tint.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, Modifier.size(17.dp), tint = tint)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = Palette.TextFaint)
            Text(
                value,
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                color = Palette.Text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Icon(
            Icons.Rounded.ContentCopy, "复制",
            Modifier
                .size(17.dp)
                .clickable { onCopy() },
            tint = if (copied) Palette.Green else Palette.TextFaint
        )
    }
}

/**
 * 配对码：把本机的接口临时授权给另一台手机。
 * 对方在「模型」页填 IP + 这 6 位码，就会拿到一把一次性的 API Key 并加进模型列表。
 */
@Composable
private fun PairCard(container: AppContainer) {
    val settings by container.settings.state.collectAsState()
    val clipText = rememberClipText()
    var ticket by remember { mutableStateOf(container.pairing.current()) }
    var secs by remember { mutableLongStateOf(ticket?.secondsLeft ?: 0L) }

    LaunchedEffect(ticket?.code) {
        while (true) {
            val cur = container.pairing.current()
            ticket = cur
            secs = cur?.secondsLeft ?: 0L
            if (cur == null) break
            delay(1000.milliseconds)
        }
    }

    val host = Net.localIpv4() ?: "127.0.0.1"
    val addr = "http://$host:${settings.serverPort}"

    GlassCard(Modifier.fillMaxWidth(), borderColor = Palette.Teal.copy(alpha = 0.28f)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Dot(if (settings.serverEnabled) Palette.Green else Palette.Amber)
            Spacer(Modifier.width(8.dp))
            Text("6 位配对码", style = MaterialTheme.typography.titleMedium, color = Palette.Text)
            Spacer(Modifier.weight(1f))
            Pill(
                if (settings.serverEnabled) "接口已开启" else "接口未开启",
                if (settings.serverEnabled) Palette.Green else Palette.Amber
            )
        }
        Spacer(Modifier.height(10.dp))

        val t = ticket
        if (t != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    t.code,
                    style = MaterialTheme.typography.headlineMedium.copy(fontFamily = FontFamily.Monospace),
                    color = Palette.Teal,
                    letterSpacing = 6.sp,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    "剩 ${secs}s",
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextFaint
                )
            }
        } else {
            Text(
                "点下面的按钮生成，10 分钟内有效，只能用一次",
                style = MaterialTheme.typography.bodyMedium,
                color = Palette.TextDim
            )
        }

        Spacer(Modifier.height(10.dp))
        Text(
            "对方打开「模型」页 → 配对码添加，地址填 $addr，再填上面这 6 位数字。" +
                "配对成功后对方会拿到一把独立的 Key，可以在这里的 Key 列表里随时删掉。",
            style = MaterialTheme.typography.labelSmall,
            color = Palette.TextFaint
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton(
                text = if (t == null) "生成配对码" else "重新生成",
                modifier = Modifier.weight(1f)
            ) {
                ticket = container.pairing.issue(10)
            }
            if (t != null) {
                GhostButton("复制", Modifier.width(84.dp)) {
                    clipText(t.code)
                }
                GhostButton("作废", Modifier.width(84.dp)) {
                    container.pairing.revoke()
                    ticket = null
                }
            }
        }
    }
}
