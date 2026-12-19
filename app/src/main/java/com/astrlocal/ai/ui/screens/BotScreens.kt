package com.astrlocal.ai.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.astrlocal.ai.core.AppContainer
import com.astrlocal.ai.core.Net
import com.astrlocal.ai.core.bot.BotLog
import com.astrlocal.ai.core.bot.BuiltinPlugins
import com.astrlocal.ai.core.bot.CronJob
import com.astrlocal.ai.core.bot.CronSpec
import com.astrlocal.ai.core.bot.KbDoc
import com.astrlocal.ai.core.bot.Persona
import com.astrlocal.ai.core.bot.PlatformConfig
import com.astrlocal.ai.core.bot.PlatformKind
import com.astrlocal.ai.core.bot.PlatformState
import com.astrlocal.ai.core.bot.Phase
import com.astrlocal.ai.core.bot.SubAgent
import com.astrlocal.ai.ui.components.DividerLine
import com.astrlocal.ai.ui.components.Dot
import com.astrlocal.ai.ui.components.GhostButton
import com.astrlocal.ai.ui.components.GlassCard
import com.astrlocal.ai.ui.components.Pill
import com.astrlocal.ai.ui.components.PrimaryButton
import com.astrlocal.ai.ui.components.SectionHeader
import com.astrlocal.ai.ui.components.StatChip
import com.astrlocal.ai.ui.theme.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val ScreenPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 28.dp)

@Composable
private fun EmptyHint(text: String) {
    GlassCard {
        Text(text, color = Palette.TextFaint, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun FieldInput(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String = "",
    mono: Boolean = false,
    numeric: Boolean = false,
    maxLines: Int = 1
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        placeholder = { Text(placeholder, color = Palette.TextFaint, fontSize = 13.sp) },
        textStyle = MaterialTheme.typography.bodyMedium.copy(
            color = Palette.Text,
            fontSize = if (mono) 13.sp else 14.sp
        ),
        singleLine = maxLines == 1,
        maxLines = maxLines,
        shape = RoundedCornerShape(12.dp),
        keyboardOptions = if (numeric) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default
    )
}

@Composable
private fun EditDialog(
    title: String,
    confirmText: String = "保存",
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    content: @Composable () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Palette.SurfaceHigh,
        titleContentColor = Palette.Text,
        title = { Text(title, style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) { content() }
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirmText, color = Palette.VioletSoft) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消", color = Palette.TextDim) } }
    )
}

private fun phaseColor(p: Phase): Color = when (p) {
    Phase.ONLINE -> Palette.Green
    Phase.STARTING -> Palette.Amber
    Phase.ERROR -> Palette.Rose
    Phase.OFF -> Palette.TextFaint
}

/* ==================================================================== 消息平台 */

@Composable
fun PlatformsScreen(container: AppContainer) {
    val store = container.botStore
    val platforms by store.platforms.collectAsState()
    val running by container.bot.running.collectAsState()
    val traffic by container.bot.traffic.collectAsState()
    val settings by container.settings.state.collectAsState()
    val lan = remember { Net.localIpv4() ?: "127.0.0.1" }
    val remotes by container.remotes.endpoints.collectAsState()
    val engineLoaded = container.engine.state.value.loaded
    // 平台编辑框里的模型候选：本机（已载入才有）+ 每个云端/局域网端点
    val modelChoices = buildList {
        if (engineLoaded) add("local" to "本机模型")
        remotes.forEach { ep ->
            add("remote:${ep.id}" to (if (ep.isLan) "局域网 · ${ep.label}" else "云端 · ${ep.label}"))
        }
    }

    var editing by remember { mutableStateOf<PlatformConfig?>(null) }
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<PlatformConfig?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var adminFor by remember { mutableStateOf<PlatformConfig?>(null) }
    var traceFor by remember { mutableStateOf<PlatformConfig?>(null) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = ScreenPadding,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            GlassCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("机器人运行时", style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                        Text(
                            if (running) "常驻前台服务 · ${platforms.count { it.enabled }} 个平台在线"
                            else "未运行 · 开启后可在后台接收消息",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Palette.TextFaint
                        )
                    }
                    Switch(
                        checked = running,
                        onCheckedChange = { on ->
                            error = if (on) {
                                if (container.startBot()) null else "没有启用的平台，先添加一个"
                            } else {
                                container.stopBot(); null
                            }
                        }
                    )
                }
                if (error != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(error.orEmpty(), color = Palette.Rose, style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        item {
            GlassCard {
                Text("HTTP 接入地址", style = MaterialTheme.typography.titleSmall, color = Palette.Text)
                Spacer(Modifier.height(6.dp))
                Text(
                    "OneBot 上报：http://$lan:${settings.botPort}/onebot",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Palette.Teal
                )
                Text(
                    "Webhook：http://$lan:${settings.botPort}/hook",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Palette.Teal
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "手机和机器人框架要在同一局域网。端口可在「设置 · 机器人」修改。",
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextFaint
                )
            }
        }

        item { SectionHeader("消息平台", "接入后，平台消息会交给本机模型回答") }

        if (platforms.isEmpty()) {
            item { EmptyHint("还没有平台。点下面的「添加平台」，Telegram 最省事：只要一个 token。") }
        }

        items(platforms, key = { it.id }) { cfg ->
            val rt = container.bot.platformRuntime(cfg.id)
            val st = if (rt != null) rt.state.collectAsState().value else PlatformState()
            GlassCard(onClick = { editing = cfg }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Dot(if (cfg.enabled && running) phaseColor(st.phase) else Palette.TextFaint)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            cfg.display,
                            style = MaterialTheme.typography.titleMedium,
                            color = Palette.Text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            when {
                                !cfg.enabled -> cfg.kind.label + " · 已停用"
                                !running -> cfg.kind.label + " · 等待启动"
                                st.detail.isNotBlank() -> st.detail
                                else -> cfg.kind.label + " · 在线"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = if (st.phase == Phase.ERROR) Palette.Rose else Palette.TextFaint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Pill(cfg.kind.label, Palette.VioletSoft)
                    if (cfg.kind == PlatformKind.QQOFFICIAL) {
                        IconButton(onClick = { traceFor = cfg }) {
                            Icon(Icons.Rounded.ReceiptLong, "事件追踪", Modifier.size(18.dp), tint = Palette.Teal)
                        }
                        IconButton(onClick = { adminFor = cfg }) {
                            Icon(Icons.Rounded.Groups, "群管理", Modifier.size(18.dp), tint = Palette.VioletSoft)
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                    Switch(
                        checked = cfg.enabled,
                        onCheckedChange = { on ->
                            store.setPlatformEnabled(cfg.id, on)
                            if (running) {
                                container.bot.stop()
                                container.startBot()
                            }
                        }
                    )
                    IconButton(onClick = { deleting = cfg }) {
                        Icon(Icons.Rounded.DeleteOutline, "删除", Modifier.size(18.dp), tint = Palette.TextFaint)
                    }
                }
            }
        }

        item {
            GhostButton("添加平台", icon = Icons.Rounded.Add, modifier = Modifier.fillMaxWidth()) {
                creating = true
            }
        }

        if (traffic.isNotEmpty()) {
            item { SectionHeader("实时消息", "最近收发的消息（含定时任务）") }
            items(traffic, key = { "${it.at}-${it.text.hashCode()}" }) { line ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Text(line.time, style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        (if (line.level == "in") "← " else "→ ") + line.text,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (line.level == "in") Palette.TextDim else Palette.Teal,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }

    val editTarget = editing
    if (editTarget != null) {
        PlatformEditDialog(
            initial = editTarget,
            personas = store.personas.collectAsState().value,
            callbackBase = "http://${Net.localIpv4() ?: "127.0.0.1"}:${settings.botPort}",
            modelChoices = modelChoices,
            onDismiss = { editing = null },
            onSave = { updated ->
                store.upsertPlatform(updated)
                editing = null
                if (running) {
                    container.bot.stop()
                    container.startBot()
                }
            }
        )
    }

    if (creating) {
        EditDialog(
            title = "选择平台类型",
            confirmText = "关闭",
            onDismiss = { creating = false },
            onConfirm = { creating = false }
        ) {
            PlatformKind.entries.forEach { kind ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            creating = false
                            editing = PlatformConfig(kind = kind, label = kind.label)
                        }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(kind.label, color = Palette.Text, style = MaterialTheme.typography.titleSmall)
                        Text(kind.summary, color = Palette.TextFaint, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }

    val del = deleting
    if (del != null) {
        AlertDialog(
            onDismissRequest = { deleting = null },
            containerColor = Palette.SurfaceHigh,
            title = { Text("删除平台", color = Palette.Text) },
            text = { Text("确定删除「${del.display}」？配置会一起移除。", color = Palette.TextDim) },
            confirmButton = {
                TextButton(onClick = {
                    store.removePlatform(del.id)
                    deleting = null
                    if (running) {
                        container.bot.stop()
                        container.startBot()
                    }
                }) { Text("删除", color = Palette.Rose) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消", color = Palette.TextDim) } }
        )
    }

    val admin = adminFor
    if (admin != null) {
        QqGroupPanel(container = container, cfg = admin, onDismiss = { adminFor = null })
    }

    val traced = traceFor
    if (traced != null) {
        QqTraceDialog(container = container, cfg = traced, onDismiss = { traceFor = null })
    }
}

@Composable
private fun PlatformEditDialog(
    initial: PlatformConfig,
    personas: List<Persona>,
    callbackBase: String,
    modelChoices: List<Pair<String, String>>,
    onDismiss: () -> Unit,
    onSave: (PlatformConfig) -> Unit
) {
    var label by remember { mutableStateOf(initial.label.ifBlank { initial.kind.label }) }
    var prefix by remember { mutableStateOf(initial.prefix) }
    var groupReply by remember { mutableStateOf(initial.groupReply) }
    var personaId by remember { mutableStateOf(initial.personaId) }
    var modelRef by remember { mutableStateOf(initial.modelRef) }
    var values by remember { mutableStateOf(initial.values) }

    EditDialog(
        title = initial.kind.label,
        onDismiss = onDismiss,
        onConfirm = {
            onSave(
                initial.copy(
                    label = label,
                    prefix = prefix,
                    groupReply = groupReply,
                    personaId = personaId,
                    modelRef = modelRef,
                    values = values
                )
            )
        }
    ) {
        Text(initial.kind.doc, color = Palette.TextFaint, style = MaterialTheme.typography.labelMedium)
        if (initial.kind.route.isNotBlank()) {
            Text("回调地址（填到平台后台）", color = Palette.TextDim, style = MaterialTheme.typography.labelMedium)
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF060A11))
                    .padding(10.dp)
            ) {
                Text(
                    "$callbackBase/${initial.kind.route}",
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp
                    ),
                    color = Palette.Teal
                )
            }
        }
        FieldInput(label, { label = it }, placeholder = "备注名")
        initial.kind.fields.forEach { f ->
            Text(f.label, color = Palette.TextDim, style = MaterialTheme.typography.labelMedium)
            FieldInput(
                value = values[f.key].orEmpty(),
                onChange = { values = values + (f.key to it) },
                placeholder = f.hint,
                mono = true
            )
        }
        if (initial.kind == PlatformKind.ONEBOT || initial.kind == PlatformKind.WEBHOOK) {
            Text("指令前缀", color = Palette.TextDim, style = MaterialTheme.typography.labelMedium)
            FieldInput(prefix, { prefix = it }, placeholder = "/")
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("群聊里也回复", color = Palette.TextDim, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Switch(checked = groupReply, onCheckedChange = { groupReply = it })
        }
        Text("绑定人格", color = Palette.TextDim, style = MaterialTheme.typography.labelMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            Pill("默认", if (personaId.isBlank()) Palette.Violet else Palette.TextFaint)
            personas.take(3).forEach { p ->
                Box(Modifier.clickable { personaId = if (personaId == p.id) "" else p.id }) {
                    Pill(p.name, if (personaId == p.id) Palette.Violet else Palette.TextFaint)
                }
            }
        }
        // 每个机器人可以单独指定模型：一个用 Gemma、一个用 DeepSeek，互不干扰
        Text("这个机器人用哪个模型", color = Palette.TextDim, style = MaterialTheme.typography.labelMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            val choices = listOf("" to "跟随全局") + modelChoices
            choices.forEach { (ref, name) ->
                Box(Modifier.clickable { modelRef = ref }) {
                    Pill(name, if (modelRef == ref) Palette.Violet else Palette.TextFaint)
                }
            }
        }
        Text(
            if (modelRef.isBlank()) "跟随全局：用「模型」页当前选中的那个"
            else if (modelRef == "local") "固定用本机已载入的模型"
            else "固定用云端 / 局域网端点，本机模型不会被占用",
            color = Palette.TextFaint,
            style = MaterialTheme.typography.labelSmall
        )
    }
}

/* ==================================================================== 插件 */

@Composable
fun PluginsScreen(container: AppContainer) {
    val store = container.botStore
    val flags by store.plugins.collectAsState()

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = ScreenPadding,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item { BuiltinPluginsSection(container) }
        item {
            GlassCard {
                Text("机器人插件", style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                Spacer(Modifier.height(4.dp))
                Text(
                    "插件决定机器人能做什么：指令、知识库注入、快捷问句。关掉的插件不会响应。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Palette.TextFaint
                )
            }
        }
        items(BuiltinPlugins.all, key = { it.id }) { p ->
            val on = flags[p.id] ?: p.default
            GlassCard(padding = 12.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(p.name, style = MaterialTheme.typography.titleSmall, color = Palette.Text)
                        Text(p.desc, style = MaterialTheme.typography.labelMedium, color = Palette.TextFaint)
                    }
                    Switch(checked = on, onCheckedChange = { store.setPlugin(p.id, it) })
                }
            }
        }
        item {
            GlassCard {
                Text("扩展方式", style = MaterialTheme.typography.titleSmall, color = Palette.Text)
                Spacer(Modifier.height(4.dp))
                Text(
                    "APK 里跑不了 Python 插件。要加新能力，用下面的「自定义插件」写一条指令，或者把外部服务接到 /hook 上。",
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextFaint
                )
            }
        }
        item { CustomPluginSection(container) }
    }
}

/* ==================================================================== 人格 */

@Composable
fun PersonaScreen(container: AppContainer) {
    val store = container.botStore
    val personas by store.personas.collectAsState()
    var editing by remember { mutableStateOf<Persona?>(null) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = ScreenPadding,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            GlassCard {
                Text("人格 = 系统提示词", style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                Spacer(Modifier.height(4.dp))
                Text(
                    "机器人回复时以当前人格开口。可以在每个平台的设置里单独绑定人格。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Palette.TextFaint
                )
            }
        }
        // 鲸鲸是内置人格（不在列表里，也不可删）：模型名带 deepseek 时自动换上
        item { WhalePersonaCard(container) }
        items(personas, key = { it.id }) { p ->
            GlassCard(onClick = { editing = p }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(p.name, style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                            if (p.isDefault) {
                                Spacer(Modifier.width(8.dp))
                                Pill("默认", Palette.Violet, filled = true)
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            p.prompt,
                            style = MaterialTheme.typography.labelMedium,
                            color = Palette.TextFaint,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = { store.removePersona(p.id) }) {
                        Icon(Icons.Rounded.DeleteOutline, "删除", Modifier.size(18.dp), tint = Palette.TextFaint)
                    }
                }
            }
        }
        item {
            GhostButton("新建人格", icon = Icons.Rounded.Add, modifier = Modifier.fillMaxWidth()) {
                editing = Persona(name = "新人格", prompt = "")
            }
        }
    }

    val target = editing
    if (target != null) {
        var name by remember(target.id) { mutableStateOf(target.name) }
        var prompt by remember(target.id) { mutableStateOf(target.prompt) }
        var makeDefault by remember(target.id) { mutableStateOf(target.isDefault) }
        EditDialog(
            title = if (personas.any { it.id == target.id }) "编辑人格" else "新建人格",
            onDismiss = { editing = null },
            onConfirm = {
                store.upsertPersona(target.copy(name = name.ifBlank { "人格" }, prompt = prompt, isDefault = makeDefault))
                editing = null
            }
        ) {
            Text("名称", color = Palette.TextDim, style = MaterialTheme.typography.labelMedium)
            FieldInput(name, { name = it }, placeholder = "例如 嘴很毒的室友")
            Text("系统提示词", color = Palette.TextDim, style = MaterialTheme.typography.labelMedium)
            FieldInput(prompt, { prompt = it }, placeholder = "你是一个…", maxLines = 6)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("设为默认人格", color = Palette.TextDim, modifier = Modifier.weight(1f))
                Switch(checked = makeDefault, onCheckedChange = { makeDefault = it })
            }
        }
    }
}

/* ==================================================================== 知识库 */

@Composable
fun KnowledgeScreen(container: AppContainer) {
    val kb = container.knowledge
    val docs by kb.docs.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var pasting by remember { mutableStateOf(false) }
    var pasteText by remember { mutableStateOf("") }
    var pasteName by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf(listOf<com.astrlocal.ai.core.bot.KbHit>()) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                }.getOrNull()
            }
            if (text != null) kb.addDocument(uri.lastPathSegment ?: "文档", text)
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = ScreenPadding,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            GlassCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("本地知识库", style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                        Text(
                            "${docs.size} 篇 · ${kb.totalChunks} 段 · ${kb.totalChars} 字",
                            style = MaterialTheme.typography.labelMedium,
                            color = Palette.TextFaint
                        )
                    }
                    StatChip("分段", kb.totalChunks.toString(), accent = Palette.Teal)
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    "导入 txt / md / json 文本；提问时自动检索最相关的几段，作为参考喂给模型（可在插件页关闭）。",
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextFaint
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton("导入文件", modifier = Modifier.weight(1f), icon = Icons.Rounded.UploadFile) {
                        picker.launch(arrayOf("text/*", "application/json", "application/octet-stream"))
                    }
                    GhostButton("粘贴文本", modifier = Modifier.weight(1f)) { pasting = true }
                }
            }
        }

        item {
            GlassCard {
                Text("检索测试", style = MaterialTheme.typography.titleSmall, color = Palette.Text)
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        FieldInput(query, { query = it }, placeholder = "输入关键词或一句话")
                    }
                    Spacer(Modifier.width(8.dp))
                    IconButton(onClick = { hits = kb.search(query, 3) }) {
                        Icon(Icons.Rounded.Search, "搜索", tint = Palette.Teal)
                    }
                }
                hits.forEach { h ->
                    DividerLine()
                    Text("《${h.doc}》", style = MaterialTheme.typography.labelMedium, color = Palette.VioletSoft)
                    Text(
                        h.text.take(180),
                        style = MaterialTheme.typography.bodySmall,
                        color = Palette.TextDim
                    )
                }
            }
        }

        item { SectionHeader("已导入", "长文档会被切成约 420 字的段落") }

        if (docs.isEmpty()) item { EmptyHint("知识库是空的。导入一份给自己看的笔记，机器人回答时就会引用它。") }

        items(docs, key = { it.id }) { d: KbDoc ->
            GlassCard(padding = 12.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(d.title, style = MaterialTheme.typography.titleSmall, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${d.chars} 字 · ${d.chunks} 段", style = MaterialTheme.typography.labelMedium, color = Palette.TextFaint)
                    }
                    IconButton(onClick = { kb.remove(d.id) }) {
                        Icon(Icons.Rounded.DeleteOutline, "删除", Modifier.size(18.dp), tint = Palette.TextFaint)
                    }
                }
            }
        }
    }

    if (pasting) {
        EditDialog(
            title = "粘贴文本",
            onDismiss = { pasting = false },
            onConfirm = {
                if (pasteText.trim().length > 20) {
                    kb.addDocument(pasteName.ifBlank { "粘贴的文本" }, pasteText)
                    pasteText = ""
                    pasteName = ""
                    pasting = false
                }
            }
        ) {
            Text("标题", color = Palette.TextDim, style = MaterialTheme.typography.labelMedium)
            FieldInput(pasteName, { pasteName = it }, placeholder = "例如 产品手册")
            Text("正文（至少 20 字）", color = Palette.TextDim, style = MaterialTheme.typography.labelMedium)
            FieldInput(pasteText, { pasteText = it }, placeholder = "把资料贴在这里…", maxLines = 10)
        }
    }
}

/* ==================================================================== 定时任务 */

@Composable
fun CronScreen(container: AppContainer) {
    val store = container.botStore
    val jobs by store.crons.collectAsState()
    val platforms by store.platforms.collectAsState()
    var editing by remember { mutableStateOf<CronJob?>(null) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = ScreenPadding,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            GlassCard {
                Text("定时任务", style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                Spacer(Modifier.height(4.dp))
                Text(
                    "到点让模型生成一条内容，发到指定会话。5 段 cron：分 时 日 月 周，例如 0 9 * * * 是每天 9:00。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Palette.TextFaint
                )
            }
        }
        items(jobs, key = { it.id }) { job ->
            GlassCard(onClick = { editing = job }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(job.name, style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                            Spacer(Modifier.width(8.dp))
                            Pill(CronSpec.describe(job.expr), Palette.Amber)
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "${job.expr} · ${job.target}",
                            style = MaterialTheme.typography.labelMedium,
                            color = Palette.TextFaint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Switch(
                        checked = job.enabled,
                        onCheckedChange = { store.upsertCron(job.copy(enabled = it)) }
                    )
                    IconButton(onClick = { store.removeCron(job.id) }) {
                        Icon(Icons.Rounded.DeleteOutline, "删除", Modifier.size(18.dp), tint = Palette.TextFaint)
                    }
                }
            }
        }
        item {
            GhostButton("新建定时任务", icon = Icons.Rounded.Add, modifier = Modifier.fillMaxWidth()) {
                editing = CronJob(
                    platformId = platforms.firstOrNull { it.enabled }?.id.orEmpty(),
                    expr = "0 9 * * *",
                    prompt = "写一句早安，简短温暖，不要提问。"
                )
            }
        }
    }

    val target = editing
    if (target != null) {
        var name by remember(target.id) { mutableStateOf(target.name) }
        var expr by remember(target.id) { mutableStateOf(target.expr) }
        var conv by remember(target.id) { mutableStateOf(target.conversation) }
        var prompt by remember(target.id) { mutableStateOf(target.prompt) }
        var platformId by remember(target.id) { mutableStateOf(target.platformId) }
        EditDialog(
            title = "定时任务",
            onDismiss = { editing = null },
            onConfirm = {
                store.upsertCron(
                    target.copy(
                        name = name.ifBlank { "定时任务" },
                        expr = expr.trim(),
                        conversation = conv.trim(),
                        prompt = prompt,
                        platformId = platformId
                    )
                )
                editing = null
            }
        ) {
            Text("名称", color = Palette.TextDim, style = MaterialTheme.typography.labelMedium)
            FieldInput(name, { name = it }, placeholder = "每日早安")
            Text("cron 表达式", color = Palette.TextDim, style = MaterialTheme.typography.labelMedium)
            FieldInput(expr, { expr = it }, placeholder = "0 9 * * *", mono = true)
            Text(CronSpec.describe(expr), color = Palette.Amber, style = MaterialTheme.typography.labelMedium)
            Text("目标会话", color = Palette.TextDim, style = MaterialTheme.typography.labelMedium)
            FieldInput(conv, { conv = it }, placeholder = "Telegram chat_id / group:123456 / private:10086", mono = true)
            Text("平台", color = Palette.TextDim, style = MaterialTheme.typography.labelMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                platforms.forEach { p ->
                    Box(Modifier.clickable { platformId = p.id }) {
                        Pill(p.display, if (platformId == p.id) Palette.Violet else Palette.TextFaint)
                    }
                }
            }
            Text("要生成的内容（提示词）", color = Palette.TextDim, style = MaterialTheme.typography.labelMedium)
            FieldInput(prompt, { prompt = it }, placeholder = "让模型写点什么…", maxLines = 4)
        }
    }
}

/* ==================================================================== 子代理 */

@Composable
fun SubAgentScreen(container: AppContainer) {
    val store = container.botStore
    val agents by store.agents.collectAsState()
    var editing by remember { mutableStateOf<SubAgent?>(null) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = ScreenPadding,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            GlassCard {
                Text("子代理", style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                Spacer(Modifier.height(4.dp))
                Text(
                    "一套提示词就是一个专职角色。对话里发送 /ask 名字 问题，主 bot 会交给它回答；手机上也能直接试跑。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Palette.TextFaint
                )
            }
        }
        items(agents, key = { it.id }) { a ->
            GlassCard(onClick = { editing = a }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(a.name, style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                        Text(
                            a.prompt,
                            style = MaterialTheme.typography.labelMedium,
                            color = Palette.TextFaint,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = { store.removeAgent(a.id) }) {
                        Icon(Icons.Rounded.DeleteOutline, "删除", Modifier.size(18.dp), tint = Palette.TextFaint)
                    }
                }
            }
        }
        item {
            GhostButton("新建子代理", icon = Icons.Rounded.Add, modifier = Modifier.fillMaxWidth()) {
                editing = SubAgent(name = "新子代理", prompt = "")
            }
        }
        item {
            GlassCard {
                Text("例子", style = MaterialTheme.typography.titleSmall, color = Palette.Text)
                Spacer(Modifier.height(4.dp))
                Text(
                    "· 翻译官：把用户的话翻成地道的英文，只输出译文。\n" +
                        "· 标题党：给一段内容起 5 个标题，风格克制。\n" +
                        "· 报错大夫：只在给出定位与修法时回答。",
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextFaint
                )
            }
        }
    }

    val target = editing
    if (target != null) {
        var name by remember(target.id) { mutableStateOf(target.name) }
        var prompt by remember(target.id) { mutableStateOf(target.prompt) }
        EditDialog(
            title = "子代理",
            onDismiss = { editing = null },
            onConfirm = {
                store.upsertAgent(target.copy(name = name.ifBlank { "子代理" }, prompt = prompt))
                editing = null
            }
        ) {
            Text("名字（/ask 后跟的名字）", color = Palette.TextDim, style = MaterialTheme.typography.labelMedium)
            FieldInput(name, { name = it }, placeholder = "翻译官")
            Text("角色提示词", color = Palette.TextDim, style = MaterialTheme.typography.labelMedium)
            FieldInput(prompt, { prompt = it }, placeholder = "你只做一件事：…", maxLines = 6)
        }
    }
}
