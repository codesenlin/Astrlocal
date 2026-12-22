package com.astrlocal.ai.ui.screens

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.astrlocal.ai.core.AppContainer
import com.astrlocal.ai.core.gbox.GboxBridge
import com.astrlocal.ai.core.ChatMessage
import com.astrlocal.ai.core.InstalledModel
import com.astrlocal.ai.core.RemoteEndpoint
import com.astrlocal.ai.core.Think
import com.astrlocal.ai.core.agent.AskRequest
import com.astrlocal.ai.core.agent.Automation
import com.astrlocal.ai.core.plugin.Effort
import com.astrlocal.ai.core.plugin.PluginMeta
import com.astrlocal.ai.core.plugin.WhalePersona
import com.astrlocal.ai.core.vision.Files
import com.astrlocal.ai.core.vision.Ocr
import com.astrlocal.ai.core.vision.Vision
import com.astrlocal.ai.ui.components.Dot
import com.astrlocal.ai.ui.components.Pill
import com.astrlocal.ai.ui.theme.Palette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun ChatScreen(
    container: AppContainer,
    onOpenDrawer: () -> Unit,
    onManageModels: () -> Unit = {}
) {
    val sessions by container.chat.sessions.collectAsState()
    val activeId by container.chat.activeId.collectAsState()
    val streaming by container.chats.streaming.collectAsState()
    val sending by container.chats.sending.collectAsState()
    val error by container.chats.error.collectAsState()
    val note by container.chats.note.collectAsState()
    val engine by container.engine.state.collectAsState()
    val settings by container.settings.state.collectAsState()
    val installed by container.models.installed.collectAsState()
    val remotes by container.remotes.endpoints.collectAsState()

    val remote = container.activeRemote
    val ready = engine.loaded || remote != null || container.activeGbox != null

    val session = remember(sessions, activeId) { sessions.firstOrNull { it.id == activeId } }

    var input by rememberSaveable { mutableStateOf("") }
    // 每个会话各留一份草稿：切走再切回来，没发出去的字还在
    val drafts = remember { mutableStateMapOf<String, String>() }
    var lastSid by remember { mutableStateOf(activeId) }
    LaunchedEffect(activeId) {
        if (lastSid != activeId) {
            if (lastSid.isNotBlank()) drafts[lastSid] = input
            input = drafts[activeId].orEmpty()
            lastSid = activeId
        }
    }
    var showPicker by rememberSaveable { mutableStateOf(false) }
    var showAttach by rememberSaveable { mutableStateOf(false) }
    var attachment by remember { mutableStateOf<Attachment?>(null) }
    // 图片的 base64 data URL：只有当前模型自己看得懂图时才用它（否则走端侧识别）
    var attachmentImage by remember { mutableStateOf<String?>(null) }
    // 记住上次的开关：不用每次重开。无障碍只是屏幕操作的前提，沙箱/文件/打包用不到它
    var agentMode by rememberSaveable { mutableStateOf(settings.agentMode) }
    var needAccess by remember { mutableStateOf(false) }
    var pendingAsk by remember { mutableStateOf<PendingAsk?>(null) }
    var confirmAgent by remember { mutableStateOf(false) }
    var pendingRestore by remember { mutableStateOf<Pair<String, Attachment?>?>(null) }
    var errorSeen by remember { mutableStateOf(false) }
    var showDesigner by rememberSaveable { mutableStateOf(false) }
    var showEffort by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val agentSteps by container.agent.steps.collectAsState()
    val agentRunning by container.agent.running.collectAsState()
    val agentStatus by container.agent.status.collectAsState()

    // 选文件 / 选图片
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val r = Files.readText(context, uri)
                attachment = if (r == null) {
                    Attachment("读不出这个文件", "", "file")
                } else {
                    Attachment(r.first, r.second, "file")
                }
            }
        }
    }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch {
                // 一路认字、一路认物品/动物；两条都很快（端侧模型，离线）
                val text = Ocr.imageToText(context, uri)
                val labels = Ocr.labelImage(context, uri)
                val dataUrl = Ocr.dataUrl(context, uri)
                val meta = buildString {
                    if (labels.isNotEmpty()) {
                        append("【识别到的物品/动物】")
                        append(labels.joinToString("、"))
                        append("\n")
                    }
                    append(if (text.isBlank()) "（这张图里没认出文字）" else "【图片文字】\n$text")
                }
                attachment = Attachment("图片", meta, "image")
                attachmentImage = dataUrl
            }
        }
    }

    /** 把附件正文包进代码围栏：内容里的 ``` 会先被替换掉，免得提前闭合围栏破坏提示结构。 */
    fun fenced(raw: String, limit: Int = Int.MAX_VALUE): String {
        val body = if (raw.length > limit) raw.take(limit) + "\n…（已截断）" else raw
        return "```\n" + body.replace("```", "ˋˋˋ") + "\n```"
    }

    fun composeBody(text: String, att: Attachment?): String {
        if (att == null) return text
        val label = att.label.replace('\n', ' ').trim().ifBlank { "附件" }
        return buildString {
            if (text.isNotBlank()) append(text).append("\n\n")
            append("【附件：").append(label).append("】\n")
            append(fenced(att.text))
        }
    }

    fun send() {
        if (agentRunning) return
        val text = input.trim()
        val att = attachment
        if (text.isEmpty() && att == null) return
        val img = attachmentImage
        input = ""
        attachment = null
        attachmentImage = null
        // 记下来：万一发送失败（没载入模型、云端掉线…）把内容还给用户
        pendingRestore = text to att
        // 模型自己看得懂图（多模态云端模型）→ 原图直接发过去，不用本地识别的结果
        val visionModel = container.activeRemote
        val useVision = img != null && visionModel != null &&
            Vision.supports(visionModel.name, visionModel.model, visionModel.baseUrl)
        if (!agentMode) {
            val payload = if (useVision) {
                (text.ifBlank { "看图说说这张图里有什么。" }) + "\n\n（图片已随消息一起发送）"
            } else {
                composeBody(text, att)
            }
            container.chats.send(payload, if (useVision) img else null)
            return
        }
        // 手机操控模式：交给 AgentRunner 一轮轮执行
        val task = if (att == null) text else "$text\n\n参考内容（${att.label}）：\n${fenced(att.text, 4000)}"
        scope.launch {
            val sid = container.chat.active()?.id ?: return@launch
            container.chat.append(sid, ChatMessage(role = "user", content = task))
            container.chat.append(sid, ChatMessage(role = "assistant", content = ""))
            pendingRestore = null
            val answer = container.agent.run(task) { req ->
                val d = kotlinx.coroutines.CompletableDeferred<Boolean>()
                pendingAsk = PendingAsk(req, d)
                d.await()
            }
            val steps = container.agent.steps.value
            val transcript = buildString {
                append(answer)
                if (steps.isNotEmpty()) {
                    append("\n\n—— 操作记录（").append(steps.size).append(" 步）——\n")
                    steps.forEach { s ->
                        append("· ").append(s.tool)
                        if (s.arg.isNotBlank()) append(' ').append(s.arg)
                        append(" → ").append(s.result.take(140)).append('\n')
                    }
                }
            }
            container.chat.updateLast(sid, transcript, "手机操控 · ${steps.size} 步")
        }
    }

    // 发送失败（模型没载入、云端连不上…）就把刚才的内容还回输入框，只还一次。
    LaunchedEffect(error) {
        val err = error
        if (err == null) {
            errorSeen = false
            return@LaunchedEffect
        }
        if (errorSeen) return@LaunchedEffect
        errorSeen = true
        val back = pendingRestore ?: return@LaunchedEffect
        pendingRestore = null
        if (input.isBlank()) {
            input = back.first
            if (attachment == null) attachment = back.second
        }
    }

    // 思考块展开状态（按消息 id 记）
    var expanded by rememberSaveable { mutableStateOf(setOf<String>()) }
    fun toggle(id: String) {
        expanded = if (id in expanded) expanded - id else expanded + id
    }

    // 生成中每秒刷新一次，用来显示「正在思考（N 秒）」
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(sending) {
        while (sending) {
            delay(500)
            tick++
        }
    }
    val thinkStart = remember(sending) { if (sending) System.currentTimeMillis() else 0L }
    val thinkSeconds = remember(tick, thinkStart) {
        if (thinkStart > 0) ((System.currentTimeMillis() - thinkStart) / 1000L).toInt() else 0
    }

    val messages = session?.messages.orEmpty()
    val bubbleCount = messages.size + if (sending) 1 else 0

    // 是否已经贴在底部（决定「回到底部」按钮显示与否）
    val atBottom by remember(bubbleCount) {
        derivedStateOf {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: return@derivedStateOf true
            last >= bubbleCount - 2
        }
    }

    // 只有「已经贴在底部」时才自动跟随；用户往上翻看历史时不抢滚动条。
    LaunchedEffect(bubbleCount, streaming.length) {
        if (bubbleCount <= 0) return@LaunchedEffect
        val info = listState.layoutInfo
        val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: return@LaunchedEffect
        val nearBottom = lastVisible >= bubbleCount - 2
        if (nearBottom) {
            listState.animateScrollToItem((bubbleCount - 1).coerceAtLeast(0))
        }
    }

    Column(Modifier.fillMaxSize()) {
        // ---------------------------------------------------------------- 模型条（点一下可切换）
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 2.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable { showPicker = true }
                .padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Dot(
                when {
                    remote != null -> if (container.remotes.onlineOf(remote.id) == true) Palette.Teal else Palette.Amber
                    engine.loaded -> Palette.Green
                    else -> Palette.Amber
                }
            )
            Spacer(Modifier.width(8.dp))
            Text(
                when {
                    remote != null -> remote.label
                    engine.loaded -> "${engine.modelTitle} · ctx ${engine.nCtx}"
                    else -> "未载入模型 · 点这里选择"
                },
                style = MaterialTheme.typography.labelMedium,
                color = if (ready) Palette.TextDim else Palette.Amber,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (remote != null) {
                Pill("云端", Palette.Teal)
                Spacer(Modifier.width(6.dp))
            }
            // 模型名带 deepseek 时自动切换人格：在标题栏上给个可见的信号，别让它悄悄生效
            if (WhalePersona.applied(container.currentModelName(), remote != null, settings)) {
                Pill("鲸鲸", Palette.VioletSoft)
                Spacer(Modifier.width(6.dp))
            }
            if (remote == null && engine.loaded && engine.tokensPerSec > 0) {
                // 这是「最近一次」生成的速度，不是实时值，标签写清楚免得误解
                Pill("上次 %.1f tok/s".format(engine.tokensPerSec), Palette.Teal)
                Spacer(Modifier.width(6.dp))
            }
            Icon(
                Icons.Rounded.SwapHoriz,
                "切换模型",
                Modifier.size(16.dp),
                tint = Palette.VioletSoft
            )
        }

        // ---------------------------------------------------------------- 开关条
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ToggleChip(
                text = if (settings.thinkingEnabled) "思考 开" else "思考 关",
                icon = Icons.Rounded.Psychology,
                on = settings.thinkingEnabled,
                accent = Palette.VioletSoft
            ) {
                container.settings.update { it.copy(thinkingEnabled = !it.thinkingEnabled) }
            }
            ToggleChip(
                text = if (settings.webSearchEnabled) "联网 开" else "联网 关",
                icon = Icons.Rounded.TravelExplore,
                on = settings.webSearchEnabled,
                accent = Palette.Teal
            ) {
                container.settings.update { it.copy(webSearchEnabled = !it.webSearchEnabled) }
            }
            ToggleChip(
                text = if (agentMode) "操控 开" else "操控 关",
                icon = Icons.Rounded.PhoneAndroid,
                on = agentMode,
                accent = Palette.Amber
            ) {
                if (!agentMode) {
                    // 首次开启先讲清楚它会做什么，再放行；无障碍不再是门槛
                    confirmAgent = true
                } else {
                    agentMode = false
                    container.settings.update { it.copy(agentMode = false) }
                }
            }
            ToggleChip(
                text = "力度 ${Effort.title(settings.effortLevel)}",
                icon = Icons.Rounded.Speed,
                on = settings.effortLevel >= 4,
                accent = Palette.Violet,
            ) { showEffort = true }
            Spacer(Modifier.width(2.dp))
            ToggleChip(
                text = "创作插件",
                icon = Icons.Rounded.AutoAwesome,
                on = false,
                accent = Palette.Teal
            ) { showDesigner = true }
            Spacer(Modifier.weight(1f))
            if (settings.thinkingEnabled) {
                ToggleChip(
                    text = if (settings.showThinking) "展开思考" else "收起思考",
                    icon = if (settings.showThinking) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess,
                    on = settings.showThinking,
                    accent = Palette.TextDim
                ) {
                    container.settings.update { it.copy(showThinking = !it.showThinking) }
                }
            }
        }

        AnimatedVisibility(visible = agentMode && agentRunning) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(12.dp),
                    strokeWidth = 1.5.dp,
                    color = Palette.Amber
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    agentStatus.ifBlank { "操控中…" },
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.Amber,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    "停止",
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.Rose,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { container.agent.stop() }
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
        }

        Box(Modifier.weight(1f)) {
            if (messages.isEmpty() && !sending) {
                EmptyChat(engineLoaded = ready, modelTitle = if (remote != null) remote.label else engine.modelTitle) { input = it }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(messages, key = { it.id }) { m ->
                        MessageBubble(
                            m = m,
                            showThinking = settings.showThinking,
                            expanded = m.id in expanded,
                            onToggle = { toggle(m.id) },
                            onAction = { action ->
                                when (action) {
                                    "刷新" -> container.chats.rerun(m.id)
                                    "复制" -> {
                                        // 复制正文，不带上思考块
                                        clipboard.setText(AnnotatedString(Think.strip(m.content)))
                                        Toast.makeText(context, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        )
                    }
                    if (sending) {
                        item(key = "streaming") {
                            StreamingBubble(
                                raw = streaming,
                                note = note,
                                expanded = settings.showThinking || "stream" in expanded,
                                seconds = thinkSeconds,
                                onToggle = { toggle("stream") }
                            )
                        }
                    }
                }
            }
            // 往上翻历史时不打扰；想回到最新一条，点这个
            if (bubbleCount > 0 && !atBottom) {
                SmallFloatingActionButton(
                    onClick = {
                        scope.launch { listState.animateScrollToItem((bubbleCount - 1).coerceAtLeast(0)) }
                    },
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(16.dp),
                    containerColor = Palette.SurfaceHigh,
                    contentColor = Palette.VioletSoft
                ) {
                    Icon(Icons.Rounded.ArrowDownward, "回到底部", Modifier.size(18.dp))
                }
            }
        }

        AnimatedVisibility(visible = error != null) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Palette.Rose.copy(alpha = 0.12f))
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    error ?: "",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Palette.Rose,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    "关闭",
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.Rose,
                    modifier = Modifier.clickable { container.chats.clearError() }.padding(4.dp)
                )
            }
        }

        InputBar(
            value = input,
            enabled = ready || agentMode,
            sending = sending || agentRunning,
            footnote = when {
                agentMode -> "AI 工具 · 沙箱 / 文件 / 打包，每步先问你（屏幕操作需无障碍）"
                remote != null -> "云端模型 · 请求发往 ${remote.hostLabel}"
                engine.loaded -> "本地推理 · 内容仅保存在本机"
                else -> "未载入模型"
            },
            attachment = attachment,
            onChange = { input = it },
            onAttach = { showAttach = true },
            onDropAttachment = { attachment = null },
            onSend = { send() },
            onStop = {
                container.chats.stop()
                container.agent.stop()
            },
            onClear = { session?.let { container.chat.clear(it.id) } },
            onMenu = onOpenDrawer
        )
    }

    if (showPicker) {
        ModelPickerDialog(
            container = container,
            installed = installed,
            remotes = remotes,
            activeRemoteId = remote?.id,
            onlineOf = { container.remotes.onlineOf(it) },
            engineLoaded = engine.loaded,
            enginePath = engine.modelPath,
            onDismiss = { showPicker = false },
            onPickLocal = { m ->
                showPicker = false
                scope.launch { container.loadModel(m) }
            },
            onPickRemote = { ep ->
                showPicker = false
                container.selectRemote(ep)
            },
            onForget = { container.forgetRemote(it) },
            onManage = {
                showPicker = false
                onManageModels()
            }
        )
    }

    if (showAttach) {
        AlertDialog(
            onDismissRequest = { showAttach = false },
            title = { Text("添加附件") },
            text = {
                Column {
                    AttachOption(Icons.Rounded.CameraAlt, "图片", "先认出图里的文字，再交给模型") {
                        showAttach = false
                        imagePicker.launch("image/*")
                    }
                    Spacer(Modifier.height(6.dp))
                    AttachOption(Icons.Rounded.Description, "文件", "支持 txt / md / json / csv / 代码等文本") {
                        showAttach = false
                        filePicker.launch(arrayOf("*/*"))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showAttach = false }) { Text("取消") }
            },
            containerColor = Palette.SurfaceHigh
        )
    }

    if (needAccess) {
        AlertDialog(
            onDismissRequest = { needAccess = false },
            title = { Text("需要「无障碍」权限") },
            text = {
                Text(
                    "开启后 AI 才能看屏幕、点按钮、输入文字。它只会读取当前界面的文字和控件，" +
                        "不会上传任何内容，也随时可以在系统设置里关掉。\n\n" +
                        "路径：设置 → 无障碍（或辅助功能）→ 已下载的服务 → AstrLocal 手机操控。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Palette.TextDim
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    needAccess = false
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }) { Text("去开启") }
            },
            dismissButton = {
                TextButton(onClick = { needAccess = false }) { Text("稍后") }
            },
            containerColor = Palette.SurfaceHigh
        )
    }

    if (confirmAgent) {
        AlertDialog(
            onDismissRequest = { confirmAgent = false },
            title = { Text("开启 AI 工具模式？") },
            text = {
                Column {
                    Text(
                        "开启后，这一条消息不是「聊天」，而是交给 AI 当任务去执行：它能在内置 Linux 沙箱里跑命令、" +
                            "打包 Gradle 工程、读写工作区文件；开了无障碍它还能点按屏幕。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Palette.TextDim
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "· 每写一个文件、每跑一条沙箱命令、每次打包都会先问你\n" +
                            "· 最多 12 步，随时可以点「停止」\n" +
                            "· 无障碍不是必须的：没开时只有屏幕操作会失败，沙箱/文件/打包照常可用",
                        style = MaterialTheme.typography.labelMedium,
                        color = Palette.TextFaint
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmAgent = false
                    agentMode = true
                    container.settings.update { it.copy(agentMode = true) }
                }) { Text("我知道，开启") }
            },
            dismissButton = {
                Row {
                    if (!Automation.ready) {
                        TextButton(onClick = {
                            confirmAgent = false
                            needAccess = true
                        }) { Text("开无障碍") }
                    }
                    TextButton(onClick = { confirmAgent = false }) { Text("取消") }
                }
            },
            containerColor = Palette.SurfaceHigh
        )
    }

    pendingAsk?.let { ask ->
        val isShell = ask.req.tool == "shell"
        val isPack = ask.req.tool == "pack"
        AlertDialog(
            onDismissRequest = {
                pendingAsk = null
                ask.answer.complete(false)
            },
            title = {
                Text(
                    when {
                        isShell -> "可以在沙箱里执行这条命令吗？"
                        isPack -> "可以开始打包吗？"
                        else -> "可以改这个文件吗？"
                    }
                )
            },
            text = {
                Column {
                    Text(
                        when {
                            isShell -> "AI 想执行：${ask.req.path}"
                            isPack -> "AI 想打包：${ask.req.path}"
                            else -> "AI 想写：${ask.req.path}"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = Palette.Text
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        ask.req.preview.take(400),
                        style = MaterialTheme.typography.labelMedium,
                        color = Palette.TextFaint,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Palette.Bg)
                            .padding(10.dp)
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        when {
                            isShell -> "命令在内置 Alpine 沙箱里运行（/host 是你的工作区），无 root；拒绝后 AI 会换别的办法。"
                            isPack -> "会用内置的 Gradle / JDK 工具链跑 assembleDebug / assembleRelease；没装工具链会先去「开发 → AI 打包」里装。"
                            else -> "选「改原文件」会直接覆盖；选「另存新文件」会存成 名字 (1).扩展名，原文件不动。"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = Palette.TextFaint
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingAsk = null
                    ask.answer.complete(true)
                }) { Text(if (isShell) "执行" else if (isPack) "开始打包" else "改原文件") }
            },
            dismissButton = {
                TextButton(onClick = {
                    pendingAsk = null
                    ask.answer.complete(false)
                }) { Text(if (isShell) "不执行" else if (isPack) "不打包" else "另存新文件") }
            },
            containerColor = Palette.SurfaceHigh
        )
    }

    if (showDesigner) {
        PluginDesignerDialog(
            container = container,
            onDismiss = { showDesigner = false },
            onCreated = { plugin ->
                showDesigner = false
                container.pluginStore.upsert(plugin)
            }
        )
    }

    if (showEffort) {
        EffortDialog(container = container, onDismiss = { showEffort = false })
    }
}

/* ------------------------------------------------------------------ 模型选择 */

@Composable
private fun ModelPickerDialog(
    container: AppContainer,
    installed: List<InstalledModel>,
    remotes: List<RemoteEndpoint>,
    activeRemoteId: String?,
    onlineOf: (String) -> Boolean?,
    engineLoaded: Boolean,
    enginePath: String,
    onDismiss: () -> Unit,
    onPickLocal: (InstalledModel) -> Unit,
    onPickRemote: (RemoteEndpoint) -> Unit,
    onForget: (String) -> Unit,
    onManage: () -> Unit
) {
    LaunchedEffect(Unit) { container.probeRemotes() }
    val gboxEnabled by container.gbox.enabled.collectAsState()

    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(Palette.BgElevated)
                .border(1.dp, Palette.Stroke, RoundedCornerShape(22.dp))
                .padding(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "选择模型",
                    style = MaterialTheme.typography.titleMedium,
                    color = Palette.Text,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, "关闭", tint = Palette.TextDim, modifier = Modifier.size(18.dp))
                }
            }

            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                item { GroupLabel("本机模型") }
                if (installed.isEmpty()) {
                    item {
                        Hint("还没有下载模型。去「模型」页挑一个和你手机匹配的。")
                    }
                }
                items(installed, key = { "l_${it.entryId}" }) { m ->
                    val current = engineLoaded && enginePath == m.file.absolutePath
                    PickerRow(
                        title = m.title,
                        subtitle = "${m.sizeMb} MB",
                        badge = if (current) "使用中" else null,
                        badgeColor = Palette.Green,
                        selected = current,
                        online = null
                    ) { if (!current) onPickLocal(m) }
                }

                val gboxApps = GboxBridge.APPS.filter { it.id in gboxEnabled }
                if (gboxApps.isNotEmpty()) {
                    item { GroupLabel("GBox 外部 AI 应用") }
                    items(gboxApps, key = { "gbox_${it.id}" }) { app ->
                        PickerRow(
                            title = "GBox ${app.title}",
                            subtitle = "用无障碍操作外部应用（不是反代）",
                            badge = "GBox",
                            badgeColor = Palette.Violet,
                            selected = container.settings.value.activeModelId == "gbox:${app.id}",
                            online = null
                        ) {
                            container.settings.update { it.copy(activeModelId = "gbox:${app.id}") }
                            onDismiss()
                        }
                    }
                }

                item { GroupLabel("云端 / 局域网模型") }
                if (remotes.isEmpty()) {
                    item { Hint("在「模型」页添加云端模型，或用配对码把局域网里另一台手机的模型加进来。") }
                }
                // 同一个地址是一个提供商，下面挂它的多个模型
                remotes.groupBy { "${it.source}|${it.baseUrl}" }.forEach { (_, eps) ->
                    val first = eps.first()
                    item(key = "g_${first.source}_${first.baseUrl}") {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(start = 4.dp, top = 10.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Dot(if (onlineOf(first.id) == true) Palette.Green else Palette.TextFaint)
                            Spacer(Modifier.width(6.dp))
                            Text(
                                first.name.ifBlank { RemoteEndpoint.hostOf(first.baseUrl) },
                                style = MaterialTheme.typography.labelMedium,
                                color = Palette.TextDim,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                (if (first.isLan) "局域网" else "云端") + " · ${eps.size} 个模型",
                                style = MaterialTheme.typography.labelSmall,
                                color = Palette.TextFaint
                            )
                        }
                    }
                    items(eps, key = { "r_${it.id}" }) { ep ->
                        val modelName = if (ep.model.isBlank() || ep.model == "local") "自动（服务端决定）" else ep.model
                        PickerRow(
                            title = modelName,
                            subtitle = ep.baseUrl,
                            badge = if (ep.isLan) "局域网" else "云端",
                            badgeColor = if (ep.isLan) Palette.VioletSoft else Palette.Teal,
                            selected = activeRemoteId == ep.id,
                            online = onlineOf(ep.id),
                            onDelete = { onForget(ep.id) }
                        ) { onPickRemote(ep) }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "云端模型适合只需要 24 小时在线机器人的用户",
                    style = MaterialTheme.typography.labelSmall,
                    color = Palette.TextFaint,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onManage) {
                    Text("管理模型", color = Palette.VioletSoft, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun GroupLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = Palette.TextFaint,
        modifier = Modifier.padding(start = 4.dp, top = 12.dp, bottom = 6.dp)
    )
}

@Composable
private fun Hint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = Palette.TextFaint,
        modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 8.dp)
    )
}

@Composable
private fun PickerRow(
    title: String,
    subtitle: String,
    badge: String?,
    badgeColor: Color,
    selected: Boolean,
    online: Boolean?,
    onDelete: (() -> Unit)? = null,
    onClick: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) Palette.Violet.copy(alpha = 0.10f) else Color.Transparent)
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (online != null) {
            Dot(if (online) Palette.Green else Palette.TextFaint)
            Spacer(Modifier.width(8.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                color = Palette.Text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = Palette.TextFaint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (badge != null) {
            Spacer(Modifier.width(6.dp))
            Pill(badge, badgeColor)
        }
        if (selected) {
            Spacer(Modifier.width(6.dp))
            Icon(Icons.Rounded.Check, null, Modifier.size(16.dp), tint = Palette.Green)
        }
        if (onDelete != null) {
            IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Rounded.Close, "删除", Modifier.size(14.dp), tint = Palette.TextFaint)
            }
        }
    }
}

/* ------------------------------------------------------------------ 开关胶囊 */

@Composable
private fun ToggleChip(
    text: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    on: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    Row(
        Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (on) accent.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.04f))
            .border(
                1.dp,
                if (on) accent.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.07f),
                RoundedCornerShape(10.dp)
            )
            .clickable { onClick() }
            .padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, Modifier.size(13.dp), tint = if (on) accent else Palette.TextFaint)
        Spacer(Modifier.width(5.dp))
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = if (on) Palette.Text else Palette.TextFaint
        )
    }
}

/* ------------------------------------------------------------------ 空态 */

@Composable
private fun EmptyChat(engineLoaded: Boolean, modelTitle: String, onPick: (String) -> Unit) {
    val suggestions = listOf(
        "用三句话解释什么是大语言模型",
        "帮我写一段周报，本周做了接口联调和压测",
        "把这句话翻译成英文：今天天气很好",
        "推荐三本适合入门的推理小说"
    )

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            Modifier
                .size(64.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(Brush.linearGradient(listOf(Palette.Violet.copy(alpha = 0.9f), Palette.Teal.copy(alpha = 0.75f)))),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(30.dp), tint = Color(0xFF0A0E16))
        }
        Spacer(Modifier.height(18.dp))
        Text(
            if (engineLoaded) "有什么可以帮你？" else "先选一个模型",
            style = MaterialTheme.typography.headlineMedium,
            color = Palette.Text
        )
        Spacer(Modifier.height(8.dp))
        Text(
            if (engineLoaded) "$modelTitle 已就绪，点顶部模型名可以随时切换。"
            else "点顶部「未载入模型」选择本机模型，或添加一个云端模型。",
            style = MaterialTheme.typography.bodyMedium,
            color = Palette.TextFaint,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
        Spacer(Modifier.height(26.dp))
        suggestions.forEach { s ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White.copy(alpha = 0.035f))
                    .border(1.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(14.dp))
                    .clickable { onPick(s) }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    s,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Palette.TextDim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text("↗", color = Palette.TextFaint)
            }
        }
    }
}

/* ------------------------------------------------------------------ 气泡 */

/** 发送时塞进正文的附件块（【附件：名字】+ 代码围栏，或操控任务的「参考内容（名字）」）。 */
private val ATTACH_BLOCK = Regex(
    "\\n*(?:【附件：([^\\n]+)】|参考内容（([^\\n]+)）：)\\n```\\n[\\s\\S]*?\\n```\\s*$"
)

/** 把附件全文从气泡里剥掉，只留文件名和用户真正打的字。 */
private fun splitAttachments(content: String): Pair<String, List<String>> {
    var body = content
    val files = ArrayDeque<String>()
    while (true) {
        val match = ATTACH_BLOCK.find(body) ?: break
        val name = match.groupValues[1].takeIf { it.isNotBlank() } ?: match.groupValues[2]
        files.addFirst(name.trim())
        body = body.substring(0, match.range.first)
    }
    return body.trimEnd() to files.toList()
}

@Composable
private fun MessageBubble(
    m: ChatMessage,
    showThinking: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
    onAction: (String) -> Unit = {}
) {
    if (m.isUser) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Column(
                Modifier
                    .bubbleWidth()
                    .clip(RoundedCornerShape(18.dp, 18.dp, 6.dp, 18.dp))
                    .background(Brush.linearGradient(listOf(Palette.Violet.copy(alpha = 0.9f), Color(0xFF5D4DE0))))
                    .padding(horizontal = 14.dp, vertical = 11.dp)
            ) {
                val (body, files) = remember(m.content) { splitAttachments(m.content) }
                files.forEachIndexed { index, name ->
                    Row(
                        Modifier.padding(bottom = if (index == files.lastIndex && body.isBlank()) 0.dp else 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Rounded.Description,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.92f),
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            name,
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White.copy(alpha = 0.95f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (body.isNotBlank()) {
                    if (files.isNotEmpty()) Spacer(Modifier.height(4.dp))
                    Text(body, style = MaterialTheme.typography.bodyLarge, color = Color.White)
                }
            }
        }
        return
    }

    val parts = remember(m.content) { Think.split(m.content) }
    Row(Modifier.fillMaxWidth()) {
        AvatarMark()
        Spacer(Modifier.width(10.dp))
        Column(
            Modifier
                .bubbleWidth()
                .clip(RoundedCornerShape(6.dp, 18.dp, 18.dp, 18.dp))
                .background(Palette.Surface.copy(alpha = 0.9f))
                .border(1.dp, Palette.Stroke.copy(alpha = 0.7f), RoundedCornerShape(6.dp, 18.dp, 18.dp, 18.dp))
                .padding(horizontal = 14.dp, vertical = 11.dp)
        ) {
            if (parts.hasThinking) {
                ThinkingSection(
                    thinking = parts.thinking,
                    meta = m.meta,
                    expanded = expanded,
                    live = false,
                    seconds = 0,
                    onToggle = onToggle
                )
                Spacer(Modifier.height(6.dp))
            }
            val body = if (parts.hasThinking) parts.answer else m.content
            if (body.isBlank()) {
                Text("…", color = Palette.TextFaint)
            } else {
                Text(body, style = MaterialTheme.typography.bodyLarge, color = Palette.Text)
            }
            val plugin = PluginMeta.decode(m.meta)
            if (plugin != null && plugin.second.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    plugin.second.forEach { label ->
                        Row(
                            Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(Palette.SurfaceHigh)
                                .border(1.dp, Palette.Stroke, RoundedCornerShape(10.dp))
                                .clickable { onAction(label) }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                if (label == "刷新") Icons.Rounded.Refresh else Icons.Rounded.ContentCopy,
                                label,
                                Modifier.size(13.dp),
                                tint = Palette.Teal
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(label, style = MaterialTheme.typography.labelMedium, color = Palette.Text)
                        }
                    }
                }
                val note = PluginMeta.strip(m.meta)
                if (note.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(note, style = MaterialTheme.typography.labelMedium, color = Palette.TextFaint)
                }
            } else if (m.meta.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(m.meta, style = MaterialTheme.typography.labelMedium, color = Palette.TextFaint)
            }
        }
    }
}

/**
 * 思考过程块。
 * - [live] = true 表示还在生成：折叠时只显示「正在思考（N 秒）」
 * - 生成结束（live=false）：折叠时显示「思考过程 · 已收起」，展开显示完整内容
 */
@Composable
private fun ThinkingSection(
    thinking: String,
    meta: String,
    expanded: Boolean,
    live: Boolean,
    seconds: Int,
    onToggle: () -> Unit
) {
    val label = when {
        live -> "正在思考（${seconds} 秒）"
        expanded -> "思考过程"
        else -> "思考过程 · 已收起"
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Palette.Violet.copy(alpha = 0.07f))
            .border(1.dp, Palette.Violet.copy(alpha = 0.18f), RoundedCornerShape(12.dp))
            .clickable { onToggle() }
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Psychology, null, Modifier.size(13.dp), tint = Palette.VioletSoft)
            Spacer(Modifier.width(6.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = Palette.VioletSoft,
                modifier = Modifier.weight(1f)
            )
            Icon(
                if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                null,
                Modifier.size(15.dp),
                tint = Palette.VioletSoft.copy(alpha = 0.8f)
            )
        }
        if (expanded && thinking.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                thinking,
                style = MaterialTheme.typography.bodySmall,
                color = Palette.TextDim,
                fontSize = 12.5.sp
            )
        }
    }
}

@Composable
private fun StreamingBubble(
    raw: String,
    note: String,
    expanded: Boolean,
    seconds: Int,
    onToggle: () -> Unit
) {
    val transition = rememberInfiniteTransition(label = "blink")
    val alpha by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.25f,
        animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
        label = "cursor"
    )
    val parts = Think.split(raw)

    Row(Modifier.fillMaxWidth()) {
        AvatarMark()
        Spacer(Modifier.width(10.dp))
        Column(
            Modifier
                .bubbleWidth()
                .clip(RoundedCornerShape(6.dp, 18.dp, 18.dp, 18.dp))
                .background(Palette.Surface.copy(alpha = 0.9f))
                .border(1.dp, Palette.Violet.copy(alpha = 0.3f), RoundedCornerShape(6.dp, 18.dp, 18.dp, 18.dp))
                .padding(horizontal = 14.dp, vertical = 11.dp)
        ) {
            if (note.isNotBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        Modifier.size(11.dp),
                        color = Palette.Teal,
                        strokeWidth = 1.5.dp
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(note, style = MaterialTheme.typography.labelSmall, color = Palette.Teal)
                }
                Spacer(Modifier.height(6.dp))
            }

            when {
                parts.inThinking -> {
                    ThinkingSection(
                        thinking = parts.thinking,
                        meta = "",
                        expanded = expanded,
                        live = true,
                        seconds = seconds,
                        onToggle = onToggle
                    )
                    if (parts.thinking.isBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text("…", color = Palette.TextFaint)
                    }
                }

                parts.hasThinking -> {
                    ThinkingSection(
                        thinking = parts.thinking,
                        meta = "",
                        expanded = expanded,
                        live = false,
                        seconds = seconds,
                        onToggle = onToggle
                    )
                    Spacer(Modifier.height(6.dp))
                    Row {
                        Text(
                            parts.answer.ifBlank { "…" },
                            style = MaterialTheme.typography.bodyLarge,
                            color = Palette.Text
                        )
                        Text("▍", color = Palette.VioletSoft, modifier = Modifier.alpha(alpha))
                    }
                }

                else -> {
                    Row {
                        Text(
                            raw.ifBlank { "…" },
                            style = MaterialTheme.typography.bodyLarge,
                            color = Palette.Text
                        )
                        Text("▍", color = Palette.VioletSoft, modifier = Modifier.alpha(alpha))
                    }
                }
            }
        }
    }
}

@Composable
private fun AvatarMark() {
    Box(
        Modifier
            .size(30.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Brush.linearGradient(listOf(Palette.Violet, Palette.Teal))),
        contentAlignment = Alignment.Center
    ) {
        Text("A", color = Color(0xFF080B12), fontWeight = FontWeight.Bold, fontSize = 14.sp)
    }
}

/* ------------------------------------------------------------------ 输入栏 */

@Composable
private fun InputBar(
    value: String,
    enabled: Boolean,
    sending: Boolean,
    footnote: String,
    attachment: Attachment?,
    onChange: (String) -> Unit,
    onAttach: () -> Unit,
    onDropAttachment: () -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onClear: () -> Unit,
    onMenu: () -> Unit
) {
    Column(
        Modifier
            .fillMaxWidth()
            .imePadding()
            .navigationBarsPadding()
            .padding(start = 12.dp, end = 12.dp, bottom = 10.dp, top = 4.dp)
    ) {
        AnimatedVisibility(visible = attachment != null) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Palette.Surface)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    if (attachment?.kind == "image") Icons.Rounded.CameraAlt else Icons.Rounded.Description,
                    null,
                    Modifier.size(16.dp),
                    tint = Palette.VioletSoft
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    attachment?.label.orEmpty(),
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextDim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    Icons.Rounded.Close,
                    "移除",
                    Modifier
                        .size(16.dp)
                        .clickable { onDropAttachment() },
                    tint = Palette.TextFaint
                )
            }
        }
        Row(verticalAlignment = Alignment.Bottom) {
            IconButton(onClick = onMenu) {
                Icon(Icons.Rounded.Menu, "侧栏", tint = Palette.TextDim, modifier = Modifier.size(20.dp))
            }
            IconButton(onClick = onAttach, enabled = enabled && !sending) {
                Icon(
                    Icons.Rounded.AttachFile,
                    "添加附件",
                    tint = if (enabled && !sending) Palette.VioletSoft else Palette.TextFaint,
                    modifier = Modifier.size(20.dp)
                )
            }
            OutlinedTextField(
                value = value,
                onValueChange = onChange,
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(16.dp)),
                placeholder = {
                    Text(
                        if (enabled) "输入消息…" else "请先载入模型",
                        color = Palette.TextFaint,
                        style = MaterialTheme.typography.bodyMedium
                    )
                },
                maxLines = 5,
                shape = RoundedCornerShape(16.dp),
                textStyle = MaterialTheme.typography.bodyLarge,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(
                    onSend = {
                        if (!sending && enabled && (value.isNotBlank() || attachment != null)) onSend()
                    }
                ),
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
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(
                        if (sending) Palette.SurfaceHigh
                        else if (enabled && (value.isNotBlank() || attachment != null)) Palette.Violet
                        else Color.White.copy(alpha = 0.06f)
                    )
                    .clickable(enabled = sending || (enabled && (value.isNotBlank() || attachment != null))) {
                        if (sending) onStop() else onSend()
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (sending) Icons.Rounded.Stop else Icons.Rounded.ArrowUpward,
                    if (sending) "停止" else "发送",
                    Modifier.size(20.dp),
                    tint = if (sending) Palette.Rose
                    else if (enabled && (value.isNotBlank() || attachment != null)) Color.White
                    else Palette.TextFaint
                )
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                footnote,
                style = MaterialTheme.typography.labelMedium,
                color = Palette.TextFaint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Row(
                Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onClear() }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Rounded.DeleteSweep, null, Modifier.size(14.dp), tint = Palette.TextFaint)
                Spacer(Modifier.width(4.dp))
                Text("清空", style = MaterialTheme.typography.labelMedium, color = Palette.TextFaint)
            }
        }
    }
}

private fun Modifier.bubbleWidth(): Modifier = this.then(Modifier.fillMaxWidth(0.86f))

/* ------------------------------------------------------------------ 附件 */

private data class Attachment(val label: String, val text: String, val kind: String)

private data class PendingAsk(
    val req: AskRequest,
    val answer: kotlinx.coroutines.CompletableDeferred<Boolean>
)

@Composable
private fun AttachOption(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    desc: String,
    onClick: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Palette.Surface)
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = Palette.VioletSoft)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = Palette.Text)
            Text(desc, style = MaterialTheme.typography.labelMedium, color = Palette.TextFaint)
        }
    }
}

@Suppress("unused")
private fun pct(v: Float): String = String.format(Locale.US, "%.0f%%", v * 100)