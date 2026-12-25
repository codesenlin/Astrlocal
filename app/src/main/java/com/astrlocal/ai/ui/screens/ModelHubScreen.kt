package com.astrlocal.ai.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.WifiFind
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.astrlocal.ai.core.AppContainer
import com.astrlocal.ai.core.gbox.GboxBridge
import com.astrlocal.ai.core.DlState
import com.astrlocal.ai.core.Fit
import com.astrlocal.ai.core.InstalledModel
import com.astrlocal.ai.core.LanPeer
import com.astrlocal.ai.core.ModelCatalog
import com.astrlocal.ai.core.ModelEntry
import com.astrlocal.ai.core.PairClient
import com.astrlocal.ai.core.RemoteEndpoint
import com.astrlocal.ai.core.RemoteDiscovery
import com.astrlocal.ai.ui.components.DividerLine
import com.astrlocal.ai.ui.components.Dot
import com.astrlocal.ai.ui.components.FitBadge
import com.astrlocal.ai.ui.components.GhostButton
import com.astrlocal.ai.ui.components.GlassCard
import com.astrlocal.ai.ui.components.Pill
import com.astrlocal.ai.ui.components.PrimaryButton
import com.astrlocal.ai.ui.components.SectionHeader
import com.astrlocal.ai.ui.components.StatChip
import com.astrlocal.ai.ui.theme.Palette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** 配对专用客户端：对方服务半死不活时也要让对话框自己收场，所以给整次调用封顶。 */
private val pairHttp: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .callTimeout(12, TimeUnit.SECONDS)
        .build()
}

@Composable
fun ModelHubScreen(container: AppContainer, onGoChat: () -> Unit) {
    val device = container.device
    val installed by container.models.installed.collectAsState()
    val resolved by container.models.resolved.collectAsState()
    val download by container.models.download.collectAsState()
    val engine by container.engine.state.collectAsState()
    val settings by container.settings.state.collectAsState()
    val remotes by container.remotes.endpoints.collectAsState()
    val scope = rememberCoroutineScope()

    var pendingDelete by remember { mutableStateOf<InstalledModel?>(null) }

    // ---- 云端 / 局域网模型：对话框、扫描、配对
    var showCloud by remember { mutableStateOf(false) }
    var showPair by remember { mutableStateOf(false) }
    var showLan by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    var peers by remember { mutableStateOf<List<LanPeer>>(emptyList()) }
    var pairError by remember { mutableStateOf("") }
    // onlineOf() 是普通 map 而不是 State：探活结束后靠这个计数重算一次左侧小圆点
    var probeEpoch by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) { container.models.resolveAll(device) }

    LaunchedEffect(Unit) {
        container.probeRemotes()
        probeEpoch++
    }

    // A finished download is auto-loaded exactly once. Re-running this for a stale
    // `DlState.Done` used to fire a second native load every time the models page was
    // opened — that reload blocks on the running generation and looked like a crash.
    var handledDone by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(download) {
        val done = download as? DlState.Done ?: return@LaunchedEffect
        val stamp = done.entryId + "@" + done.path
        if (handledDone == stamp) return@LaunchedEffect
        handledDone = stamp
        val model = container.models.installed.value.firstOrNull { it.entryId == done.entryId }
            ?: container.models.scan().firstOrNull { it.entryId == done.entryId }
            ?: return@LaunchedEffect
        if (container.engine.state.value.loaded &&
            container.engine.state.value.modelPath == model.file.absolutePath
        ) {
            onGoChat()
            return@LaunchedEffect
        }
        val ok = runCatching { container.loadModel(model) }
            .onFailure { container.engine.log("自动载入失败：${it.message}") }
            .getOrDefault(false)
        if (ok) onGoChat()
    }

    val best = remember(device) {
        ModelCatalog.entries
            .filter { device.fit(it.approxMb) != Fit.UNSUPPORTED }
            .minByOrNull { device.fit(it.approxMb).rank }
    }

    // mDNS 先跑一轮，再用 /24 网段兜底 —— 有的路由器不放行组播，只靠 mDNS 会一直空手。
    val scan: () -> Unit = {
        if (!scanning) {
            scope.launch {
                scanning = true
                showLan = true
                peers = emptyList()
                val found = mutableListOf<LanPeer>()
                found += container.lan.browse(5000)
                found += container.lan.scanSubnet(settings.serverPort, 4000)
                peers = found.distinctBy { "${it.host}:${it.port}" }
                scanning = false
            }
        }
    }

    val claimPair: (String, String) -> Unit = { host, code ->
        pairError = ""
        scope.launch {
            val r = PairClient.claim(pairHttp, host, code)
            val ep = r.getOrNull()
            if (ep != null) {
                container.remotes.upsert(ep)
                container.selectRemote(ep)
                showPair = false
                probeEpoch++
            } else {
                pairError = r.exceptionOrNull()?.message ?: "配对失败"
            }
        }
    }

    val pickPeer: (LanPeer) -> Unit = { peer ->
        val ep = RemoteEndpoint(
            id = RemoteEndpoint.guessId(peer.baseUrl),
            name = peer.name,
            baseUrl = RemoteEndpoint.sanitizeBase(peer.baseUrl),
            apiKey = "",
            model = peer.info.ifBlank { "local" },
            source = "lan"
        )
        container.remotes.upsert(ep)
        container.selectRemote(ep)
        showLan = false
        probeEpoch++
    }

    LazyColumn(
        Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 28.dp)
    ) {
        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            device.deviceName,
                            style = MaterialTheme.typography.titleMedium,
                            color = Palette.Text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "${device.soc} · ${device.androidRelease}",
                            style = MaterialTheme.typography.labelMedium,
                            color = Palette.TextFaint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Pill(device.abi, Palette.VioletSoft)
                }
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    StatChip("内存", device.ramLabel, Modifier.weight(1f))
                    StatChip("可用存储", device.storageLabel, Modifier.weight(1f))
                    StatChip("建议线程", "${device.threads}", Modifier.weight(1f))
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    "模型上限约 ${device.budgetMb} MB，${device.comfortMb} MB 以内可流畅运行。",
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextFaint
                )
            }
            Spacer(Modifier.height(14.dp))
        }

        if (best != null) {
            item {
                GlassCard(
                    Modifier.fillMaxWidth(),
                    borderColor = Palette.Teal.copy(alpha = 0.35f)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(11.dp))
                                .background(Palette.Teal.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.Bolt, null, Modifier.size(19.dp), tint = Palette.Teal)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("为你的机型自动推荐", style = MaterialTheme.typography.labelMedium, color = Palette.Teal)
                            Text(best.shortName, style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                        }
                        FitBadge(device.fit(best.approxMb))
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        best.blurb,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Palette.TextDim
                    )
                    Spacer(Modifier.height(12.dp))
                    val entryInstalled = installed.any { it.entryId == best.id }
                    if (!entryInstalled) {
                        PrimaryButton(
                            text = "一键下载推荐模型",
                            icon = Icons.Rounded.Download,
                            modifier = Modifier.fillMaxWidth(),
                            enabled = download !is DlState.Downloading,
                            onClick = {
                                scope.launch {
                                    val file = container.models.resolveOne(best, device)
                                    if (file == null) {
                                        container.engine.log("无法解析 ${best.repo} 的文件列表")
                                    } else {
                                        container.models.startDownload(best, file)
                                    }
                                }
                            }
                        )
                    } else {
                        GhostButton(
                            text = if (settings.activeModelId == best.id) "已启用" else "启用该模型",
                            icon = Icons.Rounded.PlayArrow,
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !engine.busy
                        ) {
                            val m = installed.first { it.entryId == best.id }
                            scope.launch { container.loadModel(m) }
                        }
                    }
                }
                Spacer(Modifier.height(18.dp))
            }
        }

        if (installed.isNotEmpty()) {
            item {
                SectionHeader("已安装", "${installed.size} 个模型 · 共 ${installed.sumOf { it.sizeMb }} MB")
                Spacer(Modifier.height(10.dp))
            }
            items(installed, key = { "inst-" + it.entryId }) { m ->
                InstalledRow(
                    model = m,
                    isActive = settings.activeModelId == m.entryId,
                    engineTitle = engine.modelTitle,
                    loaded = engine.loaded,
                    busy = engine.busy,
                    onLoad = { scope.launch { container.loadModel(m) } },
                    onChat = onGoChat,
                    onDelete = { pendingDelete = m }
                )
                Spacer(Modifier.height(10.dp))
            }
            item { Spacer(Modifier.height(8.dp)) }
        }

        item {
            SectionHeader("云端 / 局域网", "把别的机器上的模型加进来用")
            Spacer(Modifier.height(10.dp))
            GlassCard(Modifier.fillMaxWidth()) {
                Text(
                    "云端模型适合只需要 24 小时在线机器人的用户；局域网模型是你另一台手机/电脑上跑着的 AstrLocal。",
                    style = MaterialTheme.typography.labelSmall,
                    color = Palette.TextFaint
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton(
                        text = "添加云端模型",
                        modifier = Modifier.weight(1f),
                        icon = Icons.Rounded.Cloud,
                        onClick = { showCloud = true }
                    )
                    GhostButton(
                        text = "配对码添加",
                        modifier = Modifier.weight(1f),
                        icon = Icons.Rounded.QrCode2,
                        onClick = {
                            pairError = ""
                            showPair = true
                        }
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    GhostButton(
                        text = if (scanning) "正在搜索…" else "搜索局域网模型",
                        modifier = Modifier.weight(1f),
                        icon = Icons.Rounded.WifiFind,
                        enabled = !scanning,
                        onClick = { scan() }
                    )
                    if (scanning) {
                        CircularProgressIndicator(
                            Modifier.size(14.dp),
                            strokeWidth = 1.5.dp,
                            color = Palette.Teal
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                if (remotes.isEmpty()) {
                    Text(
                        "还没有添加云端或局域网模型",
                        style = MaterialTheme.typography.labelSmall,
                        color = Palette.TextFaint
                    )
                } else {
                    // onlineOf() 不是 State：探活跑完（probeEpoch 变化）才把整张在线表重算一遍
                    val online = remember(remotes, probeEpoch) {
                        remotes.associate { it.id to container.remotes.onlineOf(it.id) }
                    }
                    // 同一个地址算同一个提供商：一个提供商下面挂多个模型，展开才能选
                    var collapsed by remember { mutableStateOf(setOf<String>()) }
                    remotes.groupBy { "${it.source}|${it.baseUrl}" }.forEach { (key, eps) ->
                        val first = eps.first()
                        val open = key !in collapsed
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { collapsed = if (open) collapsed + key else collapsed - key }
                                .padding(vertical = 6.dp, horizontal = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Dot(if (eps.any { online[it.id] == true }) Palette.Green else Palette.TextFaint)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    first.name.ifBlank { RemoteEndpoint.hostOf(first.baseUrl) },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Palette.Text,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    "${eps.size} 个模型 · ${first.baseUrl}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Palette.TextFaint,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            Pill(if (first.isLan) "局域网" else "云端", if (first.isLan) Palette.VioletSoft else Palette.Teal)
                            Icon(
                                if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = if (open) "收起" else "展开",
                                tint = Palette.TextDim,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        if (open) {
                            eps.forEach { ep ->
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(start = 22.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable { container.selectRemote(ep) }
                                        .padding(vertical = 5.dp, horizontal = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        if (ep.model.isBlank() || ep.model == "local") "自动（服务端决定）" else ep.model,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Palette.Text,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (settings.activeModelId == "remote:${ep.id}") {
                                        Pill("使用中", Palette.Green, filled = true)
                                        Spacer(Modifier.width(4.dp))
                                    }
                                    IconButton(
                                        onClick = {
                                            container.forgetRemote(ep.id)
                                            probeEpoch++
                                        },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(
                                            Icons.Rounded.Close,
                                            contentDescription = "移除",
                                            tint = Palette.TextFaint,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
        }

        item {
            SectionHeader("GBox 外部 AI 应用（实验）", "用无障碍把消息转给 Gemini / ChatGPT / Claude / Grok 等外部 AI 应用")
            Spacer(Modifier.height(10.dp))
        }

        items(GboxBridge.APPS, key = { "gbox_${it.id}" }) { app ->
            val isInstalled = GboxBridge.usable(container.appContext, app)
            val enabled = app.id in container.gbox.enabled.value
            val active = settings.activeModelId == "gbox:${app.id}"
            GlassCard(
                Modifier.fillMaxWidth(),
                onClick = if (isInstalled && enabled) {
                    { container.settings.update { it.copy(activeModelId = "gbox:${app.id}") } }
                } else null
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                app.title,
                                color = Palette.Text,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(Modifier.width(8.dp))
                            Pill("GBox", Palette.Violet, filled = true)
                        }
                        Text(
                            when {
                                !isInstalled -> "未安装 · 到「GBox」页下载"
                                !enabled -> "未加入模型列表 · 到「GBox」页打开「加入模型列表」"
                                active -> "使用中"
                                else -> "点击选中，用无障碍操作外部应用"
                            },
                            color = Palette.TextFaint,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (active) Pill("使用中", Palette.Green, filled = true)
                }
            }
        }
        item { Spacer(Modifier.height(18.dp)) }

        item {
            SectionHeader("模型库", "来自 ModelScope · 点击下载，支持断点续传")
            Spacer(Modifier.height(10.dp))
        }

        items(ModelCatalog.entries, key = { it.id }) { entry ->
            ModelRow(
                entry = entry,
                fit = device.fit(resolved[entry.id]?.sizeMb ?: entry.approxMb),
                sizeMb = resolved[entry.id]?.sizeMb ?: entry.approxMb,
                installedModel = installed.firstOrNull { it.entryId == entry.id },
                download = download,
                activeModelId = settings.activeModelId,
                onDownload = {
                    scope.launch {
                        val file = container.models.resolveOne(entry, device)
                        if (file == null) container.engine.log("无法解析 ${entry.repo} 的文件列表")
                        else container.models.startDownload(entry, file)
                    }
                },
                onCancel = { container.models.cancelDownload(entry.id) },
                onLoad = {
                    installed.firstOrNull { it.entryId == entry.id }?.let { m ->
                        scope.launch { container.loadModel(m) }
                    }
                }
            )
            Spacer(Modifier.height(10.dp))
        }

        item {
            Spacer(Modifier.height(6.dp))
            Text(
                "模型均来自 ModelScope 公开仓库，下载速度为你的网络实际速度。若长时间无进度，可在控制台查看日志。",
                style = MaterialTheme.typography.labelMedium,
                color = Palette.TextFaint
            )
        }
    }

    pendingDelete?.let { model ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = Palette.SurfaceHigh,
            title = { Text("删除模型", color = Palette.Text) },
            text = {
                Text(
                    "将从本机删除 ${model.title}（${model.sizeMb} MB），此操作不可撤销。",
                    color = Palette.TextDim
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (settings.activeModelId == model.entryId) {
                        container.engine.release()
                        container.settings.update { it.copy(activeModelId = "") }
                    }
                    container.models.delete(model)
                    pendingDelete = null
                }) { Text("删除", color = Palette.Rose) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消", color = Palette.TextDim) }
            }
        )
    }

    if (showCloud) {
        CloudModelDialog(
            onDismiss = { showCloud = false },
            onAdd = { name, baseUrl, apiKey, models ->
                val base = RemoteEndpoint.sanitizeBase(baseUrl)
                val key = apiKey.trim()
                // 一个模型一条记录：同一 baseUrl 靠 guessId(base, model) 区分开，
                // 聊天页的模型下拉里就变成了 N 个可切换的条目。
                // 一个都没选 / 都没填时退回老语义：model = "local"，让服务端决定用哪个。
                val wanted = models
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .distinct()
                    .ifEmpty { listOf("local") }
                // 没填显示名就用主机名，比事后显示 id 好认；多条记录共用同一个名字，靠 label 里的模型名区分
                val label = name.trim().ifBlank { RemoteEndpoint.hostOf(base) }
                val eps = wanted.map { m ->
                    RemoteEndpoint(
                        id = RemoteEndpoint.guessId(base, m),
                        name = label,
                        baseUrl = base,
                        apiKey = key,
                        model = m,
                        source = "cloud"
                    )
                }
                container.remotes.upsertMany(eps)
                showCloud = false
                scope.launch {
                    // 同一个地址的探活结论必然一样，只探第一条，省掉 N-1 次往返
                    val ok = container.remote.probe(eps.first())
                    eps.forEach { container.remotes.setOnline(it.id, ok) }
                    probeEpoch++
                }
            }
        )
    }

    if (showPair) {
        PairDialog(
            error = pairError,
            onDismiss = {
                showPair = false
                pairError = ""
            },
            onClaim = claimPair
        )
    }

    if (showLan) {
        LanScanDialog(
            peers = peers,
            scanning = scanning,
            onDismiss = { showLan = false },
            onRescan = { scan() },
            onPick = pickPeer
        )
    }
}

@Composable
private fun InstalledRow(
    model: InstalledModel,
    isActive: Boolean,
    engineTitle: String,
    loaded: Boolean,
    busy: Boolean,
    onLoad: () -> Unit,
    onChat: () -> Unit,
    onDelete: () -> Unit
) {
    val running = loaded && engineTitle == model.title
    GlassCard(
        Modifier.fillMaxWidth(),
        borderColor = if (running) Palette.Green.copy(alpha = 0.4f) else Palette.Stroke
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Dot(if (running) Palette.Green else if (isActive) Palette.Teal else Palette.TextFaint)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(model.title, style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                Text(
                    "${model.sizeMb} MB · ${model.file.name}",
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextFaint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (running) Pill("运行中", Palette.Green, filled = true)
            else if (isActive) Pill("默认", Palette.Teal)
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (running) {
                GhostButton("去对话", Modifier.weight(1f), Icons.Rounded.PlayArrow) { onChat() }
            } else {
                GhostButton("载入", Modifier.weight(1f), Icons.Rounded.Memory, enabled = !busy) { onLoad() }
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Rounded.DeleteOutline, "删除", tint = Palette.TextFaint, modifier = Modifier.size(20.dp))
            }
        }
    }
}

@Composable
private fun ModelRow(
    entry: ModelEntry,
    fit: Fit,
    sizeMb: Int,
    installedModel: InstalledModel?,
    download: DlState,
    activeModelId: String,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onLoad: () -> Unit
) {
    val downloading = (download as? DlState.Downloading)?.takeIf { it.entryId == entry.id }
    val failed = (download as? DlState.Failed)?.entryId == entry.id
    val verifying = (download as? DlState.Verifying)?.entryId == entry.id

    GlassCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(entry.title, style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        entry.params,
                        style = MaterialTheme.typography.labelMedium,
                        color = Palette.VioletSoft
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    entry.blurb,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Palette.TextFaint,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(10.dp))
            FitBadge(fit)
        }

        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Pill("$sizeMb MB", Palette.TextDim)
            Spacer(Modifier.width(6.dp))
            Pill("ctx ${entry.nativeCtx / 1024}K", Palette.TextDim)
            Spacer(Modifier.width(6.dp))
            entry.tags.take(2).forEach {
                Pill(it, Palette.TextFaint)
                Spacer(Modifier.width(6.dp))
            }
        }

        if (downloading != null) {
            Spacer(Modifier.height(12.dp))
            LinearProgressIndicator(
                progress = { downloading.progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(CircleShape),
                color = Palette.Violet,
                trackColor = Color.White.copy(alpha = 0.08f)
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    buildString {
                        append("${(downloading.progress * 100).toInt()}%  ·  ")
                        append("${downloading.doneBytes / 1048576} / ${downloading.totalBytes / 1048576} MB")
                        if (downloading.speedBps > 0) append("  ·  ${"%.1f".format(downloading.speedBps / 1048576.0)} MB/s")
                        if (downloading.etaSeconds >= 0) append("  ·  剩余 ${downloading.etaSeconds}s")
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextDim,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onCancel) { Text("取消", color = Palette.Rose) }
            }
        } else if (verifying) {
            Spacer(Modifier.height(12.dp))
            Text("校验文件完整性…", style = MaterialTheme.typography.labelMedium, color = Palette.Teal)
        } else if (failed) {
            Spacer(Modifier.height(12.dp))
            val msg = download.message
            Text("下载失败：$msg", style = MaterialTheme.typography.labelMedium, color = Palette.Rose)
            Spacer(Modifier.height(8.dp))
            GhostButton("重试", Modifier.fillMaxWidth(), Icons.Rounded.Refresh, onClick = onDownload)
        } else if (installedModel != null) {
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Check, null, Modifier.size(16.dp), tint = Palette.Green)
                Spacer(Modifier.width(6.dp))
                Text(
                    if (activeModelId == entry.id) "已安装 · 当前默认" else "已安装",
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.Green
                )
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onLoad) { Text("载入", color = Palette.VioletSoft) }
            }
        } else {
            Spacer(Modifier.height(12.dp))
            GhostButton(
                "下载",
                Modifier.fillMaxWidth(),
                Icons.Rounded.Download,
                enabled = download !is DlState.Downloading,
                onClick = onDownload
            )
        }
    }
}

/* ------------------------------------------------------------ 云端 / 局域网 */

@Composable
private fun RemoteRow(
    ep: RemoteEndpoint,
    online: Boolean?,
    active: Boolean,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(vertical = 5.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Dot(if (online == true) Palette.Green else Palette.TextFaint)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                ep.label,
                style = MaterialTheme.typography.bodyMedium,
                color = Palette.Text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                ep.baseUrl,
                style = MaterialTheme.typography.labelSmall,
                color = Palette.TextFaint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(6.dp))
        if (active) {
            Pill("使用中", Palette.Green, filled = true)
            Spacer(Modifier.width(6.dp))
        }
        Pill(if (ep.isLan) "局域网" else "云端", if (ep.isLan) Palette.VioletSoft else Palette.Teal)
        IconButton(onClick = onDelete) {
            Icon(
                Icons.Rounded.Close,
                contentDescription = "移除",
                tint = Palette.TextFaint,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

/** 对话框外壳：圆角深色卡片 + 关闭按钮，内部可滚动。 */
@Composable
private fun HubDialogShell(
    title: String,
    onDismiss: () -> Unit,
    subtitle: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(Palette.BgElevated)
                .border(1.dp, Palette.Stroke, RoundedCornerShape(22.dp))
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    color = Palette.Text,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onDismiss) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = "关闭",
                        tint = Palette.TextDim,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint)
                Spacer(Modifier.height(12.dp))
            }
            content()
        }
    }
}

@Composable
private fun HubField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String = "",
    hint: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    password: Boolean = false
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
        Spacer(Modifier.height(4.dp))
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth(),
            placeholder = {
                if (placeholder.isNotEmpty()) {
                    Text(placeholder, style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint)
                }
            },
            textStyle = MaterialTheme.typography.bodyMedium,
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
            visualTransformation =
                if (password) PasswordVisualTransformation() else VisualTransformation.None,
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
        if (hint != null) {
            Spacer(Modifier.height(3.dp))
            Text(hint, style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint)
        }
    }
}

@Composable
private fun CloudModelDialog(
    onDismiss: () -> Unit,
    onAdd: (name: String, baseUrl: String, apiKey: String, models: List<String>) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var baseUrl by remember { mutableStateOf("") }
    var apiKey by remember { mutableStateOf("") }
    var model by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    // ---- 「拉取可用模型」的结果：服务端返回的 id 列表 + 用户勾中的那几条
    var models by remember { mutableStateOf<List<String>>(emptyList()) }
    var picked by remember { mutableStateOf<Set<String>>(emptySet()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    val toggle: (String) -> Unit = { id ->
        picked = if (id in picked) picked - id else picked + id
    }

    HubDialogShell(
        title = "添加云端模型",
        subtitle = "任何 OpenAI 兼容接口：官方 API、中转站、自建服务都行。",
        onDismiss = onDismiss
    ) {
        HubField("提供商名称", name, { name = it }, placeholder = "DeepSeek", hint = "一个提供商下面可以挂多个模型，拉取列表后勾选多个即可")
        HubField(
            "接口地址",
            baseUrl,
            { baseUrl = it },
            placeholder = "https://api.openai.com/v1",
            hint = "填到 /v1 为止，不要带 /chat/completions",
            keyboardType = KeyboardType.Uri
        )
        HubField("API Key", apiKey, { apiKey = it }, placeholder = "sk-…", password = true)

        // 地址 + 密钥填好就能问服务端「你有哪些模型」，省得手抄模型名
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            GhostButton(
                text = if (loading) "正在拉取…" else "拉取可用模型",
                modifier = Modifier.weight(1f),
                icon = Icons.Rounded.Refresh,
                enabled = baseUrl.isNotBlank() && !loading
            ) {
                error = ""
                loading = true
                models = emptyList()
                picked = emptySet()
                scope.launch {
                    try {
                        val ids = RemoteDiscovery.discoverModels(baseUrl, apiKey)
                        models = ids
                        if (ids.isEmpty()) {
                            error = "服务没返回模型列表，可以在下面手填模型名"
                        }
                    } catch (c: CancellationException) {
                        throw c
                    } catch (t: Throwable) {
                        // 失败原因原样给用户看：401 是密钥、404 是地址，两种改法完全不同
                        error = t.message ?: "拉取失败"
                    } finally {
                        loading = false
                    }
                }
            }
        }

        if (models.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "已选 ${picked.size} / ${models.size} 个",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (picked.isEmpty()) Palette.TextFaint else Palette.Teal,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    "全选",
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.VioletSoft,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { picked = models.toSet() }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
                Text(
                    "全不选",
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextDim,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { picked = emptySet() }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
            Spacer(Modifier.height(4.dp))
            // 固定高度的滚动框：对话框外壳本身是 verticalScroll，内层必须有个有界高度
            LazyColumn(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 190.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White.copy(alpha = 0.03f))
                    .padding(vertical = 2.dp)
            ) {
                items(models, key = { it }) { id ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { toggle(id) }
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = id in picked,
                            onCheckedChange = { toggle(id) },
                            colors = CheckboxDefaults.colors(
                                checkedColor = Palette.Violet,
                                checkmarkColor = Color(0xFF04120F),
                                uncheckedColor = Palette.TextFaint
                            )
                        )
                        Text(
                            id,
                            style = MaterialTheme.typography.labelMedium,
                            color = Palette.Text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "勾中的每个模型都会单独加进列表，聊天页里可以分开切换。",
                style = MaterialTheme.typography.labelSmall,
                color = Palette.TextFaint
            )
        }

        if (error.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(error, style = MaterialTheme.typography.labelSmall, color = Palette.Rose)
        }

        Spacer(Modifier.height(10.dp))
        HubField(
            "模型名",
            model,
            { model = it },
            placeholder = "gpt-4o-mini",
            hint = "拉不到列表时手填；留空 = 不指定模型（记为 local，交给服务端决定）"
        )

        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GhostButton("取消", Modifier.weight(1f)) { onDismiss() }
            PrimaryButton(
                if (picked.isEmpty()) "添加" else "添加 ${picked.size} 个模型",
                Modifier.weight(1f),
                enabled = baseUrl.isNotBlank()
            ) {
                // 按列表顺序回传，写盘顺序跟着 UI 显示顺序走
                val chosen = if (picked.isNotEmpty()) models.filter { it in picked } else listOf(model)
                onAdd(name, baseUrl, apiKey, chosen)
            }
        }
    }
}

@Composable
private fun PairDialog(
    error: String,
    onDismiss: () -> Unit,
    onClaim: (host: String, code: String) -> Unit
) {
    var host by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }

    HubDialogShell(
        title = "配对码添加",
        subtitle = "让对方在「模型」页点『生成配对码』，把 6 位数字告诉你；填上对方的 IP 和配对码即可。",
        onDismiss = onDismiss
    ) {
        HubField(
            "对方 IP",
            host,
            { host = it },
            placeholder = "192.168.1.5",
            hint = "可以带 http:// 和端口，默认 8100",
            keyboardType = KeyboardType.Uri
        )
        HubField(
            "6 位配对码",
            code,
            { code = it.filter { c -> c.isDigit() }.take(6) },
            placeholder = "000000",
            keyboardType = KeyboardType.NumberPassword
        )
        if (error.isNotBlank()) {
            Text(error, style = MaterialTheme.typography.labelSmall, color = Palette.Rose)
            Spacer(Modifier.height(8.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GhostButton("取消", Modifier.weight(1f)) { onDismiss() }
            PrimaryButton(
                "配对",
                Modifier.weight(1f),
                enabled = host.isNotBlank() && code.length == 6
            ) { onClaim(host, code) }
        }
    }
}

@Composable
private fun LanScanDialog(
    peers: List<LanPeer>,
    scanning: Boolean,
    onDismiss: () -> Unit,
    onRescan: () -> Unit,
    onPick: (LanPeer) -> Unit
) {
    HubDialogShell(
        title = "局域网里的模型",
        subtitle = "两台设备要在同一个 Wi-Fi 下，对方的接口服务要开着。",
        onDismiss = onDismiss
    ) {
        if (scanning) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(
                    Modifier.size(14.dp),
                    strokeWidth = 1.5.dp,
                    color = Palette.Teal
                )
                Spacer(Modifier.width(8.dp))
                Text("正在搜索…", style = MaterialTheme.typography.labelSmall, color = Palette.TextDim)
            }
            Spacer(Modifier.height(8.dp))
        }
        peers.forEach { peer ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onPick(peer) }
                    .padding(vertical = 8.dp, horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        peer.name,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Palette.Text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        peer.info.ifBlank { peer.baseUrl },
                        style = MaterialTheme.typography.labelSmall,
                        color = Palette.TextFaint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Pill("在线", Palette.Green)
            }
        }
        if (peers.isEmpty() && !scanning) {
            Text(
                "没找到。确认两台设备在同一个 Wi-Fi，且对方的接口服务已开启（设置页有开关）。",
                style = MaterialTheme.typography.labelSmall,
                color = Palette.TextFaint
            )
        }
        if (peers.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(
                "对方开了 API Key 时这里连不上：让对方在「模型」的对接说明里复制 Key，再用「添加云端模型」手工填一遍。",
                style = MaterialTheme.typography.labelSmall,
                color = Palette.TextFaint
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GhostButton(
                "重新搜索",
                Modifier.weight(1f),
                Icons.Rounded.Refresh,
                enabled = !scanning
            ) { onRescan() }
            GhostButton("关闭", Modifier.weight(1f)) { onDismiss() }
        }
    }
}
