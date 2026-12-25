package com.astrlocal.ai.core.bot

import android.content.Context
import com.astrlocal.ai.core.Clock
import com.astrlocal.ai.core.RemoteClient
import com.astrlocal.ai.core.agent.Automation
import com.astrlocal.ai.core.gbox.GboxBridge
import com.astrlocal.ai.core.RemoteEndpoint
import com.astrlocal.ai.core.RemoteStore
import com.astrlocal.ai.core.SearchConfig
import com.astrlocal.ai.core.Settings
import com.astrlocal.ai.core.SettingsStore
import com.astrlocal.ai.core.Think
import com.astrlocal.ai.core.WebSearch
import com.astrlocal.ai.core.engine.LlamaEngine
import com.astrlocal.ai.core.plugin.BotPluginBridge
import com.astrlocal.ai.core.plugin.CustomPlugin
import com.astrlocal.ai.core.plugin.Effort
import com.astrlocal.ai.core.plugin.WhalePersona
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import com.astrlocal.ai.core.vision.Vision
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class BotLog(val at: Long, val level: String, val text: String) {
    val time: String
        get() = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(at))
}

data class Turn(val role: String, val content: String)

/**
 * The bot runtime: owns the platform connections, the HTTP ingress for OneBot/Webhook,
 * the command + plugin layer, persona/knowledge prompt assembly, per-conversation memory
 * and the cron scheduler.
 */
class BotCore(
    private val context: Context,
    val store: BotStore,
    val knowledge: KnowledgeStore,
    private val settings: SettingsStore,
    private val engine: LlamaEngine,
    private val remotes: RemoteStore? = null,
    private val remote: RemoteClient? = null,
    private val web: WebSearch? = null,
    val stickers: StickerStore,
    private val searchConfig: () -> SearchConfig = { SearchConfig() }
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = sharedClient(readSeconds = 90)

    private val runtimes = LinkedHashMap<String, BotPlatform>()
    private val memory = HashMap<String, ArrayDeque<Turn>>()

    /** 自定义插件（用户自己写或 AI 生成）的执行桥；AppContainer 启动时注入。 */
    var plugins: BotPluginBridge? = null

    /** 每个会话上一条命中的插件，用来把「刷新」这类按钮文字当成点击。 */
    private val lastPlugin = HashMap<String, Pair<CustomPlugin, String>>()
    /** 上一次插件回答带的按钮，发送时清掉（一条回答只用一次） */
    private val pendingButtons = HashMap<String, List<String>>()
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _logs = MutableStateFlow<List<BotLog>>(emptyList())
    val logs: StateFlow<List<BotLog>> = _logs.asStateFlow()

    private val _traffic = MutableStateFlow<List<BotLog>>(emptyList())
    val traffic: StateFlow<List<BotLog>> = _traffic.asStateFlow()

    private var httpServer: BotHttpServer? = null
    private var cronJob: kotlinx.coroutines.Job? = null

    val httpPort: Int get() = settings.value.botPort

    companion object {
        private const val MAX_HISTORY = 16
    }

    // ------------------------------------------------------------------ lifecycle

    fun start(): Boolean {
        if (_running.value) return true
        val enabled = store.platforms.value.filter { it.enabled }
        if (enabled.isEmpty()) {
            log("warn", "没有启用的消息平台")
            return false
        }
        settings.update { it.copy(botEnabled = true) }
        for (cfg in enabled) {
            val rt = createPlatform(cfg) ?: continue
            runtimes[cfg.id] = rt
            rt.start(scope)
            log("info", "启动平台 ${cfg.display} · ${cfg.kind.label}")
            // 把平台的状态变化（鉴权失败、网关错误、掉线重连…）都抄进日志，方便用户自查
            scope.launch {
                var last = ""
                rt.state.collect { st ->
                    val line = buildString {
                        append(cfg.display).append(" · ").append(st.phase.name)
                        if (st.detail.isNotBlank()) append(" · ").append(st.detail)
                    }
                    if (line != last) {
                        last = line
                        log(if (st.phase == Phase.ERROR) "error" else "info", line)
                    }
                }
            }
        }
        // shared ingress for OneBot events, callback platforms and the built-in web chat
        val needHttp = enabled.any {
            it.kind == PlatformKind.ONEBOT || it.kind == PlatformKind.WEBHOOK ||
                it.kind.inbound || it.kind.route.isNotBlank()
        }
        if (needHttp) {
            val server = BotHttpServer(settings.value.botPort, this)
            val ok = runCatching { server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false) }.isSuccess
            httpServer = if (ok) server else null
            if (ok) {
                val routes = enabled.mapNotNull { it.kind.route.ifBlank { null }?.let { r -> "/$r" } }
                    .distinct()
                val extra = buildList {
                    if (enabled.any { it.kind == PlatformKind.ONEBOT }) add("/onebot")
                    if (enabled.any { it.kind == PlatformKind.WEBHOOK }) add("/hook")
                }
                log("info", "监听 0.0.0.0:${settings.value.botPort} · ${(routes + extra + "/health").joinToString(" ")}")
            } else {
                log("error", "端口 ${settings.value.botPort} 被占用，机器人 ingress 未启动")
            }
        }
        cronJob = scope.launch(Dispatchers.IO) { cronLoop() }
        _running.value = true
        return true
    }

    /** Builds the runtime for a stored platform config; null when the kind has no adapter. */
    private fun createPlatform(cfg: PlatformConfig): BotPlatform? = when (cfg.kind) {
        PlatformKind.TELEGRAM -> TelegramPlatform(cfg, http) { handleInbound(it) }
        PlatformKind.QQOFFICIAL -> QQOfficialPlatform(cfg, http) { handleInbound(it) }
        PlatformKind.DISCORD -> DiscordPlatform(cfg, http) { handleInbound(it) }
        PlatformKind.ONEBOT -> OneBotPlatform(cfg, http)
        PlatformKind.WEBHOOK -> WebhookPlatform(cfg)
        PlatformKind.WEBCHAT -> WebChatPlatform(cfg)
        PlatformKind.KOOK -> KookPlatform(cfg, http) { handleInbound(it) }
        PlatformKind.SATORI -> SatoriPlatform(cfg, http) { handleInbound(it) }
        PlatformKind.MISSKEY -> MisskeyPlatform(cfg, http) { handleInbound(it) }
        PlatformKind.LARK -> LarkPlatform(cfg, http).also { it.bind { m -> handleInbound(m) } }
        PlatformKind.SLACK -> SlackPlatform(cfg, http).also { it.bind { m -> handleInbound(m) } }
        PlatformKind.DINGTALK -> DingTalkPlatform(cfg, http).also { it.bind { m -> handleInbound(m) } }
        PlatformKind.WECOM -> WeComPlatform(cfg, http).also { it.bind { m -> handleInbound(m) } }
        PlatformKind.LINE -> LinePlatform(cfg, http).also { it.bind { m -> handleInbound(m) } }
        PlatformKind.MATTERMOST -> MattermostPlatform(cfg, http).also { it.bind { m -> handleInbound(m) } }
    }

    /** The callback platform registered for one HTTP route ("lark", "slack", …). */
    fun inboundFor(route: String): HttpInboundPlatform? =
        runtimes.values.filterIsInstance<HttpInboundPlatform>().firstOrNull { it.config.kind.route == route }

    fun webchatRuntime(): WebChatPlatform? =
        runtimes.values.filterIsInstance<WebChatPlatform>().firstOrNull()

    fun stop() {
        runtimes.values.forEach { runCatching { it.stop() } }
        runtimes.clear()
        runCatching { httpServer?.stop() }
        httpServer = null
        cronJob?.cancel()
        cronJob = null
        _running.value = false
        settings.update { it.copy(botEnabled = false) }
        log("info", "机器人已停止")
    }

    fun restart() {
        stop()
        delayQuiet()
        start()
    }

    private fun delayQuiet() {
        runCatching { runBlocking { delay(300) } }
    }

    fun platformRuntime(id: String): BotPlatform? = runtimes[id]

    fun stopOne(id: String) {
        runtimes.remove(id)?.stop()
        store.setPlatformEnabled(id, false)
    }

    fun log(level: String, text: String) {
        _logs.value = (listOf(BotLog(System.currentTimeMillis(), level, text)) + _logs.value).take(200)
    }

    fun clearLogs() {
        _logs.value = emptyList()
        _traffic.value = emptyList()
    }

    // ------------------------------------------------------------------ inbound

    suspend fun handleInbound(msg: BotMessage) {
        val cfg = store.platform(msg.platformId)
        val prefix = cfg?.prefix?.ifBlank { "/" } ?: "/"
        val text = msg.text.trim()
        val images = msg.attachments.filter { it.isImage }
        if (text.isEmpty() && images.isEmpty()) {
            log("warn", "收到空消息，已忽略（${msg.conversationName}）")
            return
        }
        if (msg.isGroup && cfg?.groupReply == false) {
            log("info", "群聊回复开关关闭，已忽略 ${msg.conversationName}")
            return
        }

        _traffic.value = (listOf(
            BotLog(
                System.currentTimeMillis(), "in",
                "${msg.platformName} · ${msg.conversationName}: " + text.ifBlank { "[图片]" } +
                    if (images.isEmpty()) "" else "（${images.size} 张图）"
            )
        ) + _traffic.value).take(80)
        log("info", "收到 ${msg.platformName} 消息 ${msg.conversationName}")

        // 群里别人发的表情包：后台下载 + 识图取名后收藏，不耽误这条消息的回复
        if (msg.isGroup && settings.value.stickerAutoCollect) {
            val incomingStickers = msg.attachments.filter { it.kind == "sticker" }
            if (incomingStickers.isNotEmpty()) {
                val platform = runtimes[msg.platformId]
                scope.launch {
                    for (att in incomingStickers) {
                        runCatching {
                            val bytes = BotVision.download(platform, att) ?: return@runCatching
                            val naming = stickers.suggestName(bytes, att.mime)
                            val saved = stickers.add(bytes, att.mime, naming.name, naming.note, auto = true)
                            if (saved != null) log("info", "收藏表情包「${saved.name}」（${msg.conversationName}）")
                        }.onFailure { log("warn", "收藏表情包失败：${it.message}") }
                    }
                }
            }
        }

        val reply = try {
            resolve(msg, text, prefix)
        } catch (t: Throwable) {
            log("error", "处理失败 ${t.message}")
            "出错了：${t.message ?: "未知错误"}"
        }

        if (reply.isNotBlank()) {
            // 插件回答带的按钮：能画真按钮的平台就画，不能的自动降级成文字提示
            val buttons = pendingButtons.remove(msg.platformId + ":" + msg.conversationId).orEmpty()
            deliverReply(msg, reply, buttons)
            _traffic.value = (listOf(BotLog(System.currentTimeMillis(), "out", "${msg.platformName} → ${msg.conversationName}: ${reply.take(90)}")) +
                _traffic.value).take(80)
        }
    }

    private val stickerTag = Regex("\\[表情包?[:：]\\s*([^\\]\\n]+)]")

    /**
     * 发回复：把 AI 写的 [表情:名字] 换成平台图片消息（Telegram / QQ 官方支持）；
     * 认不出的名字或平台发不了图，退回文字 [表情：名字]。
     */
    private suspend fun deliverReply(msg: BotMessage, reply: String, buttons: List<String>) {
        val platform = runtimes[msg.platformId]
        if (platform == null) {
            send(msg.platformId, msg.conversationId, reply)
            return
        }
        val segments = ArrayList<Pair<String, Sticker?>>()
        var last = 0
        for (m in stickerTag.findAll(reply)) {
            val before = reply.substring(last, m.range.first)
            if (before.isNotBlank()) segments.add(before to null)
            val name = m.groupValues[1].trim()
            val sticker = if (settings.value.stickerEnabled) stickers.findByName(name) else null
            if (sticker != null) {
                segments.add("" to sticker)
            } else {
                segments.add(m.value to null)
            }
            last = m.range.last + 1
        }
        val tail = reply.substring(last)
        if (tail.isNotBlank()) segments.add(tail to null)
        if (segments.isEmpty()) return

        val lastTextIndex = segments.indexOfLast { it.second == null && it.first.isNotBlank() }
        segments.forEachIndexed { i, (text, sticker) ->
            if (sticker == null) {
                if (i == lastTextIndex && buttons.isNotEmpty()) {
                    sendWithButtons(msg.platformId, msg.conversationId, text, buttons)
                } else {
                    send(msg.platformId, msg.conversationId, text)
                }
            } else {
                val bytes = runCatching { stickers.fileOf(sticker).readBytes() }.getOrNull()
                val ok = bytes != null && runCatching {
                    platform.sendImage(msg.conversationId, bytes, sticker.mime)
                }.getOrDefault(false)
                if (!ok) {
                    send(msg.platformId, msg.conversationId, "[表情：${sticker.name}]")
                } else {
                    log("info", "发送表情包「${sticker.name}」")
                }
            }
        }
        // 整条回复只有表情包时，按钮提示单独补一条，避免点不了
        if (lastTextIndex < 0 && buttons.isNotEmpty()) {
            send(msg.platformId, msg.conversationId, "请回复：" + buttons.joinToString("　") { "［$it］" })
        }
    }

    private suspend fun resolve(msg: BotMessage, text: String, prefix: String): String {
        // 0. 自定义插件（/天气 这类由用户/AI 生成的命令）
        val p = plugins
        if (p != null) {
            val key = msg.platformId + ":" + msg.conversationId
            p.match(text)?.let { (plugin, args) ->
                lastPlugin[key] = plugin to args
                val result = p.run(plugin, args)
                pendingButtons[key] = result.buttons
                return p.render(result)
            }
            val last = lastPlugin[key]
            if (last != null && p.buttonOf(text, last) == "刷新") {
                val result = p.run(last.first, last.second)
                pendingButtons[key] = result.buttons
                return p.render(result)
            }
        }
        // 1. commands
        if (text.startsWith(prefix) || text.startsWith("/")) {
            command(msg, text.removePrefix(prefix).removePrefix("/").trim())?.let { return it }
        }
        // 2. phrase triggers from builtin plugins
        phrasePlugin(text)?.let { return it }
        // 3. model answer
        return answer(msg, text)
    }

    // ------------------------------------------------------------------ model

    suspend fun answer(msg: BotMessage, text: String, personaOverride: String? = null, extra: String = ""): String {
        val cfg = store.platform(msg.platformId)
        // 每个机器人可以单独指定模型：一个用 Gemma、一个用 DeepSeek，互不干扰
        val target = activeRemoteFor(cfg)
        val useLocal = localModelAllowed(cfg) && (cfg?.modelRef.isNullOrEmpty() || cfg.modelRef == "local") && target == null
        // GBox：平台指定了 gbox:<id>，或未指定（跟随全局）且全局就是 gbox
        val gboxRef = cfg?.modelRef.orEmpty()
        val globalModel = settings.value.activeModelId
        val gboxId: String? = when {
            gboxRef.startsWith("gbox:") -> gboxRef.removePrefix("gbox:")
            gboxRef.isEmpty() && globalModel.startsWith("gbox:") -> globalModel.removePrefix("gbox:")
            else -> null
        }
        val gboxApp = gboxId?.let { GboxBridge.byId(it) }
        if (gboxId != null && gboxApp == null) {
            return "这个机器人指定的 GBox 应用不存在（$gboxId）。请到「GBox」页确认，或把它的模型改回「跟随全局」。"
        }
        if (!useLocal && target == null && gboxId == null) {
            val hint = cfg?.modelRef.orEmpty()
            return if (hint.startsWith("remote:")) {
                "这个机器人指定的云端模型已经不在列表里了（${hint.removePrefix("remote:")}）。请在「模型」页重新添加，或把它的模型改回「跟随全局」。"
            } else {
                "还没有可用的模型，请在手机上的「模型」页下载并启用一个本机模型，或添加一个云端模型。"
            }
        }

        val persona = personaOverride
            ?: store.persona(cfg?.personaId.orEmpty())?.prompt
            ?: store.defaultPersona()?.prompt
            ?: settings.value.systemPrompt

        val hits = if (store.pluginEnabled("kb_ground", true)) knowledge.search(text, 3) else emptyList()
        val kbBlock = if (hits.isEmpty()) "" else buildString {
            append("\n\n【知识库参考】只在与问题相关时使用，不要编造未出现的细节：\n")
            hits.forEachIndexed { i, h -> append("${i + 1}. (${h.doc}) ${h.text}\n") }
        }

        val key = "${msg.platformId}:${msg.conversationId}"
        val turns = memory.getOrPut(key) { ArrayDeque() }

        val history = ArrayList<com.astrlocal.ai.core.ChatMessage>()
        turns.forEach { history.add(com.astrlocal.ai.core.ChatMessage(role = it.role, content = it.content)) }
        // 图片：多模态模型直接看图；纯文本模型用本机 OCR/标签换成一段说明
        val visionNote = StringBuilder()
        var imageDataUrl: String? = null
        val pics = msg.attachments.filter { it.isImage }.take(2)
        if (pics.isNotEmpty()) {
            if (!settings.value.botVisionEnabled) {
                visionNote.append("\n[图片] 用户发了 ${pics.size} 张图，但「识别图片」开关是关的。")
            } else {
                val rt = runtimes[msg.platformId]
                pics.forEachIndexed { index, att ->
                    val bytes = BotVision.download(rt, att)
                    if (bytes == null) {
                        visionNote.append(
                            if (att.isSticker) "\n[表情包] 没能下载下来（链接过期或平台没给权限）。"
                            else "\n[图片] 没能下载下来（链接过期或平台没给权限）。"
                        )
                    } else {
                        val prepared = BotVision.prepare(context, bytes, att)
                        if (prepared == null) {
                            visionNote.append("\n[图片] 解码失败。")
                        } else {
                            visionNote.append("\n").append(prepared.note)
                            if (index == 0 && prepared.dataUrl != null) imageDataUrl = prepared.dataUrl
                        }
                    }
                }
                log("info", "图片处理完成：${pics.size} 张，${if (imageDataUrl != null) "可直发多模态" else "本机识别"}")
            }
        }

        // 群里全是一个「用户」在说话，模型分不清谁是谁；把发送人名字放在最前面
        val speaker = msg.userName.trim().ifBlank { if (msg.isGroup) "群成员" else "用户" }
        val spoken = text.ifBlank { "（只发了图，没写字）" }
        val labeled = "$speaker: $spoken$visionNote"
        history.add(com.astrlocal.ai.core.ChatMessage(role = "user", content = labeled + extra))

        // 联网搜索（聊天页开关同一个值；机器人这边也照做，命中才拼进提示词）
        var webBlock = ""
        val ws = web
        if (settings.value.webSearchEnabled && ws != null) {
            val hits = runCatching { ws.search(text, searchConfig(), 3) }.getOrDefault(emptyList())
            if (hits.isNotEmpty()) {
                webBlock = "\n\n" + ws.formatForPrompt(text, hits)
                log("info", "联网搜索命中 ${hits.size} 条")
            }
        }

        // 模型没有时钟：把已网络校时的时间写进提示词，否则它会把「今天」说错
        // 鲸鲸人格：模型名里带 deepseek 时自动换语气（本地模型默认不注入，见设置）
        val modelName = target?.let { listOf(it.name, it.model, it.baseUrl).joinToString(" ") }
            ?: engine.state.value.modelTitle
        val personaText = WhalePersona.compose(persona, modelName, target != null, settings.value)
        val stickerNames = if (settings.value.stickerEnabled) stickers.promptList() else ""
        val stickerBlock = if (stickerNames.isNotBlank())
            "\n\n【表情包】合适的时候可以在回复里写 [表情:名字] 发一张表情包，名字必须和下面完全一致；最多发 1 个，不要每句都用，也不要在回复里解释这个格式。可用表情：$stickerNames"
        else ""
        val composed = "当前时间：" + Clock.promptLine() + "。涉及日期、星期、时间的问题都以它为准。\n" +
            personaText + kbBlock + webBlock + stickerBlock
        val tuned = tunedSettings(composed)

        val raw: String
        if (gboxApp != null) {
            // GBox：不调 LLM / 云端，改为用无障碍操作外部应用并读回回答
            if (!GboxBridge.usable(context, gboxApp)) {
                return "GBox 需要先在「GBox」页安装 ${gboxApp.title}（装在 GBox 里也行），且开启无障碍（手机操控）。"
            }
            if (!Automation.ready) {
                return "GBox 需要先开启无障碍（手机操控），到「GBox」页可以查看状态。"
            }
            val got = runCatching { GboxBridge.ask(context, gboxApp.id, spoken + extra) }.getOrNull()
            val answerText = Think.strip(got.orEmpty()).trim()
            if (answerText.isBlank()) {
                return "GBox 没有读到回答：请确认 ${gboxApp.title} 已打开、无障碍已开启，或稍后重试。"
            }
            raw = answerText
            log("info", "GBox ${gboxApp.title} 回复 ${raw.length} 字")
        } else if (target != null && remote != null) {
            raw = remote.chat(
                ep = target,
                systemPrompt = composed,
                messages = history.map { it.role to it.content },
                temperature = tuned.temperature,
                maxTokens = tuned.maxTokens,
                onToken = {},
                imageDataUrl = if (imageDataUrl != null && Vision.supports(target.model, target.name)) imageDataUrl else null
            )
            log("info", "云端模型 ${target.display} 回复 ${raw.length} 字")
        } else if (useLocal) {
            val (r, stats) = engine.generate(history, tuned) { }
            raw = r
            log("info", "回复 ${stats.tokens} tokens · ${String.format(Locale.US, "%.1f", stats.tps)} tok/s")
        } else {
            return "这个机器人固定用的模型当前不可用（本机未载入），请换个模型或把它改成「跟随全局」。"
        }

        // 思考标签只在聊天页渲染；机器人回复里必须剥掉，否则用户会看到标签
        val reply = Think.strip(raw).trim()
        turns.addLast(Turn("user", labeled))
        turns.addLast(Turn("assistant", reply))
        while (turns.size > MAX_HISTORY) turns.removeFirst()

        return reply.ifBlank { "（没想出内容，换个说法试试）" }
    }

    /** 当前选中的云端 / 局域网模型（activeModelId 形如 "remote:<id>"）。 */
    private fun activeRemote(): RemoteEndpoint? {
        val id = settings.value.activeModelId
        if (!id.startsWith("remote:")) return null
        return remotes?.find(id.removePrefix("remote:"))
    }

    /** 某个机器人实际该用哪个云端端点：`modelRef="remote:<id>"` 优先，否则跟随全局。 */
    private fun activeRemoteFor(cfg: PlatformConfig?): RemoteEndpoint? {
        val ref = cfg?.modelRef.orEmpty()
        if (ref.startsWith("remote:")) {
            val id = ref.removePrefix("remote:")
            return remotes?.find(id)
        }
        if (ref == "local") return null
        return activeRemote()
    }

    /** 本机模型是否可用：指定了某个云端端点的机器人不去碰本机。 */
    private fun localModelAllowed(cfg: PlatformConfig?): Boolean {
        if (!engine.state.value.loaded) return false
        return !cfg?.modelRef.orEmpty().startsWith("remote:")
    }

    /**
     * /ping 回答「当前这个机器人真正会用的模型」：优先它绑定的云端端点，其次本机已载入的模型。
     * 原来的实现只看本机引擎，云端机器人永远显示「无模型」。
     */
    private fun pingText(msg: BotMessage): String {
        val cfg = store.platform(msg.platformId)
        val st = engine.state.value
        val remote = activeRemoteFor(cfg)
        return when {
            remote != null -> buildString {
                append("pong · 云端 ").append(remote.model.ifBlank { remote.name })
                append("（").append(remote.hostLabel).append("）")
                if (remote.isLan) append(" · 局域网")
                when (remotes?.onlineOf(remote.id)) {
                    false -> append(" · 离线")
                    true -> append(" · 在线")
                    null -> append(" · 未探测")
                }
            }
            st.loaded -> "pong · 本机 ${st.modelTitle} · 上下文 ${st.nCtx}"
            else -> "pong · 还没有可用模型（本机未载入，也没绑定云端），先用 /models 看看"
        }
    }

    private fun tunedSettings(system: String): Settings {
        val base = settings.value
        val sys = if (!base.thinkingEnabled && system.isNotBlank()) "$system\n\n/no_think" else system
        // 机器人回复按聊天气泡的尺寸收紧，但「推理力度」仍然生效（档位低就更短）
        val scaled = Effort.tune(base, base.effortLevel)
        return scaled.copy(
            systemPrompt = sys,
            maxTokens = scaled.maxTokens.coerceIn(64, 384),
            temperature = if (scaled.temperature <= 0f) 0.7f else scaled.temperature
        )
    }

    // ------------------------------------------------------------------ commands

    private suspend fun command(msg: BotMessage, raw: String): String? {
        if (raw.isEmpty()) return null
        val name = raw.substringBefore(' ').lowercase()
        val arg = raw.substringAfter(' ', "").trim()

        return when (name) {
            "help", "帮助" -> if (pluginOn("cmd_help")) helpText() else null
            // 云端模型的机器人的本机引擎是空的，不能只报本机状态，否则 /ping 永远说「无模型」
            "ping" -> if (pluginOn("cmd_ping")) pingText(msg) else null
            "reset", "清空" -> if (pluginOn("cmd_reset")) {
                memory.remove("${msg.platformId}:${msg.conversationId}")
                "已清空本会话上下文。"
            } else null

            "persona", "人格" -> if (pluginOn("cmd_persona")) {
                if (arg.isBlank()) {
                    "当前人格：${store.persona(store.platform(msg.platformId)?.personaId.orEmpty())?.name ?: store.defaultPersona()?.name ?: "默认"}\n" +
                        "可用：${store.personas.value.joinToString("、") { it.name }}\n发送 /persona 名字 切换（作用范围：本平台）"
                } else {
                    val target = store.personas.value.firstOrNull { it.name.equals(arg, ignoreCase = true) }
                    if (target == null) "没有叫「$arg」的人格"
                    else {
                        val cfg = store.platform(msg.platformId)
                        if (cfg != null) store.upsertPlatform(cfg.copy(personaId = target.id))
                        "已切换到人格：${target.name}"
                    }
                }
            } else null

            "kb", "知识库" -> if (pluginOn("cmd_kb")) {
                if (knowledge.docs.value.isEmpty()) "知识库还是空的，去「知识库」页导入文件吧。"
                else {
                    val hits = knowledge.search(arg, 3)
                    if (arg.isBlank()) "知识库共 ${knowledge.docs.value.size} 篇 / ${knowledge.totalChunks} 段"
                    else if (hits.isEmpty()) "知识库里没找到和「$arg」相关的内容"
                    else hits.joinToString("\n\n") { "《${it.doc}》\n${it.text.take(220)}" }
                }
            } else null

            "stats", "状态" -> if (pluginOn("cmd_stats")) {
                val s = engine.state.value
                "模型：${s.modelTitle.ifBlank { "未载入" }}\n上下文：${s.nCtx} · 词表：${s.nVocab}\n" +
                    "最近速度：${String.format(Locale.US, "%.1f", s.tokensPerSec)} tok/s\n" +
                    "平台：${runtimes.size} 个在线 · 知识库：${knowledge.docs.value.size} 篇\n" +
                    "会话记忆：${memory.size} 个"
            } else null

            "ask", "agent", "子代理" -> if (pluginOn("cmd_agent")) {
                val who = arg.substringBefore(' ').trim()
                val body = arg.substringAfter(' ', "").trim()
                val agent = store.agentByName(who)
                when {
                    agent == null -> "没有叫「$who」的子代理。可发送 /agents 查看列表。"
                    body.isBlank() -> "用法：/ask ${agent.name} 你的问题"
                    else -> answer(msg, body, personaOverride = agent.prompt)
                }
            } else null

            "agents" -> store.agents.value.joinToString("\n") { "· ${it.name}：${it.prompt.take(40)}" }
                .ifBlank { "还没有子代理" }

            "model", "模型" -> modelCommand(msg, arg)

            "time", "时间" -> Clock.stamp() + "\n（" + Clock.human() + "）\n时间来源：" + Clock.state.value.source

            "calc", "算" -> if (pluginOn("cmd_calc")) {
                val v = Calc.eval(arg)
                if (v == null) "算不了：$arg" else "$arg = ${if (v % 1.0 == 0.0) v.toLong().toString() else v}"
            } else null

            "whoami" -> "平台：${msg.platformName}\n会话：${msg.conversationName} (${msg.conversationId})\n用户：${msg.userName} (${msg.userId})\n群聊：${if (msg.isGroup) "是" else "否"}"

            else -> null
        }
    }

    /**
     * /model：不带参数列出软件里加的所有模型（云端 / 局域网 / 本机），
     * 带参数就按「/model 提供商 模型名」或「/model 序号」给当前机器人切换模型。
     */
    private fun modelCommand(msg: BotMessage, arg: String): String {
        val cfg = store.platform(msg.platformId)
        val list = remotes?.endpoints?.value.orEmpty()
        val currentRef = cfg?.modelRef.orEmpty()
        // GBox 外部应用：只列可用的（系统已装，或装了 GBox 容器）
        val gboxApps = GboxBridge.APPS.filter { GboxBridge.usable(context, it) }

        fun providerOf(ep: RemoteEndpoint): String = ep.name.ifBlank { ep.hostLabel }
        fun modelOf(ep: RemoteEndpoint): String = ep.model.ifBlank { "local" }

        fun apply(ref: String, label: String): String {
            if (cfg == null) return "这个平台的配置还没建好，先在 App 的机器人页保存一下再试。"
            store.upsertPlatform(cfg.copy(modelRef = ref))
            return "已切换：$label\n之后的回复会使用这个模型。"
        }

        if (arg.isBlank()) {
            val sb = StringBuilder("可用模型（复制对应指令发送即可切换，或发 /model 序号）：\n")
            if (list.isEmpty()) {
                sb.append("（还没有添加云端 / 局域网模型）\n")
            } else {
                list.forEachIndexed { index, ep ->
                    sb.append(index + 1).append(". ").append(modelOf(ep))
                        .append("  /model ").append(providerOf(ep)).append(' ').append(modelOf(ep))
                    if (currentRef == "remote:${ep.id}") sb.append("  ← 当前")
                    sb.append('\n')
                }
            }
            val st = engine.state.value
            sb.append(list.size + 1).append(". 本机 ").append(st.modelTitle.ifBlank { "未载入" })
                .append("  /model local")
            if (currentRef == "local") sb.append("  ← 当前")
            sb.append('\n')
            gboxApps.forEachIndexed { index, app ->
                sb.append(list.size + 2 + index).append(". GBox ").append(app.title)
                    .append("  /model GBox ").append(app.title)
                if (currentRef == "gbox:${app.id}") sb.append("  ← 当前")
                sb.append('\n')
            }
            if (gboxApps.isEmpty()) {
                sb.append("（GBox：还没有安装 Gemini / ChatGPT，到「GBox」页下载）\n")
            }
            sb.append("/model 跟随全局（当前：")
                .append(if (currentRef.isEmpty()) "跟随全局" else if (currentRef == "local") "本机" else "指定的云端模型")
                .append("）")
            // 能画按钮的平台（Telegram）直接给可点的切换按钮；其余平台看到上面的文字指令
            pendingButtons[msg.platformId + ":" + msg.conversationId] =
                (list.map { "/model ${providerOf(it)} ${modelOf(it)}" } +
                    gboxApps.map { "/model GBox ${it.title}" }).take(10)
            return sb.toString()
        }

        val lower = arg.trim()
        if (lower.equals("local", true) || lower == "本机") {
            return apply("local", "本机 · ${engine.state.value.modelTitle.ifBlank { "未载入" }}")
        }
        if (lower.equals("reset", true) || lower.equals("global", true) ||
            lower == "跟随全局" || lower == "默认"
        ) {
            return apply("", "跟随全局")
        }

        val index = lower.toIntOrNull()
        if (index != null) {
            if (index in 1..list.size) {
                val ep = list[index - 1]
                return apply("remote:${ep.id}", "${providerOf(ep)} · ${modelOf(ep)}")
            }
            if (index == list.size + 1) {
                return apply("local", "本机 · ${engine.state.value.modelTitle.ifBlank { "未载入" }}")
            }
            val gboxBase = list.size + 2
            if (index in gboxBase..(gboxBase + gboxApps.size - 1)) {
                val app = gboxApps[index - gboxBase]
                return apply("gbox:${app.id}", "GBox · ${app.title}")
            }
            return "序号超出范围：1…${gboxBase + gboxApps.size - 1}。发送 /model 查看列表。"
        }

        val tokens = lower.split(Regex("\\s+"))
        val provider = tokens.first()
        val modelArg = tokens.drop(1).joinToString(" ")
        // GBox：/model GBox Gemini 或 /model gbox gemini
        val gboxMatches = gboxApps.filter { app ->
            val pOk = provider.equals("gbox", true) ||
                provider.equals(app.title, true) || provider.equals(app.id, true)
            val mOk = modelArg.isBlank() ||
                modelArg.equals(app.id, true) || modelArg.equals(app.title, true)
            pOk && mOk
        }
        if (gboxMatches.size == 1) {
            val app = gboxMatches.first()
            return apply("gbox:${app.id}", "GBox · ${app.title}")
        }
        if (gboxMatches.size > 1) {
            return "「$arg」匹配到 ${gboxMatches.size} 个 GBox 应用，请写全：\n" +
                gboxMatches.joinToString("\n") { "/model GBox ${it.title}" }
        }
        val matches = list.filter { ep ->
            val pOk = providerOf(ep).equals(provider, true) ||
                ep.hostLabel.equals(provider, true) || ep.id.equals(provider, true)
            val mOk = modelArg.isBlank() || ep.model.equals(modelArg, true) ||
                ep.model.ifBlank { "local" }.equals(modelArg, true) ||
                ep.label.equals(modelArg, true) || ep.id.equals(modelArg, true)
            pOk && mOk
        }
        if (matches.size == 1) {
            val ep = matches.first()
            return apply("remote:${ep.id}", "${providerOf(ep)} · ${modelOf(ep)}")
        }
        if (matches.size > 1) {
            return "「$arg」匹配到 ${matches.size} 个模型，请写全：\n" +
                matches.joinToString("\n") { "/model ${providerOf(it)} ${modelOf(it)}" }
        }
        val byLabel = list.firstOrNull { it.label.equals(lower, true) || it.id.equals(lower, true) }
        if (byLabel != null) return apply("remote:${byLabel.id}", "${providerOf(byLabel)} · ${modelOf(byLabel)}")
        return "没找到模型「$arg」。发送 /model 查看可用列表和对应的切换指令。"
    }

    private fun helpText(): String = buildString {
        append("可用指令：\n")
        append("/help 帮助\n/ping 存活检测\n/reset 清空本会话记忆\n")
        append("/persona [名字] 查看或切换人格\n/kb [关键词] 查询知识库\n")
        append("/ask 子代理名 问题 交给子代理回答\n/agents 子代理列表\n")
        append("/model 模型列表 / 切换（/model 提供商 模型名 或 /model 序号）\n/stats 运行状态\n/time 当前时间\n/calc 表达式 计算\n/whoami 会话信息\n")
        // 自定义插件（含内置的 /天气）——之前这里漏了，用户以为插件没生效
        val customs = plugins?.store?.plugins?.value.orEmpty().filter { it.enabled }
        if (customs.isNotEmpty()) {
            append("\n插件指令：\n")
            customs.forEach { p ->
                append(p.trigger)
                if (p.usage.isNotBlank()) append("  ").append(p.usage.lineSequence().first())
                append("\n")
            }
        }
        append("\n直接说话也可以，我会用当前模型回答。")
    }

    private fun pluginOn(id: String): Boolean =
        store.pluginEnabled(id, BuiltinPlugins.byId(id)?.default ?: true)

    /** Non-command phrases (weather-ish shortcuts, reminders). Kept tiny and predictable. */
    private suspend fun phrasePlugin(text: String): String? {
        if (pluginOn("phrase_time") && Regex("^(几点了|现在几点|what time)").containsMatchIn(text)) {
            return "现在是 " + Clock.human()
        }
        if (pluginOn("phrase_echo") && text.startsWith("重复：")) return text.removePrefix("重复：")
        return null
    }

    // ------------------------------------------------------------------ outbound

    suspend fun send(platformId: String, conversationId: String, text: String): Boolean {
        val rt = runtimes[platformId]
        if (rt == null) {
            log("warn", "平台未运行，消息未发送")
            return false
        }
        val ok = runCatching { rt.send(conversationId, text) }.getOrDefault(false)
        if (!ok) log("warn", "发送失败 ${rt.config.display}")
        return ok
    }

    /** 带按钮的回复：Telegram 画真按钮，其余平台退化成一行可回复的提示。 */
    suspend fun sendWithButtons(
        platformId: String,
        conversationId: String,
        text: String,
        buttons: List<String>
    ): Boolean {
        val rt = runtimes[platformId]
        if (rt == null) {
            log("warn", "平台未运行，消息未发送")
            return false
        }
        val ok = runCatching { rt.sendWithButtons(conversationId, text, buttons) }.getOrDefault(false)
        if (!ok) log("warn", "发送失败 ${rt.config.display}")
        return ok
    }

    // ------------------------------------------------------------------ cron

    private suspend fun cronLoop() {
        while (scope.isActive) {
            runCatching { tickCron() }
            delay(20_000)
        }
    }

    private suspend fun tickCron() {
        val now = Calendar.getInstance()
        val minuteKey = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        for (job in store.crons.value) {
            if (!job.enabled) continue
            val last = Calendar.getInstance().apply { timeInMillis = job.lastRun }
            val lastKey = last.get(Calendar.HOUR_OF_DAY) * 60 + last.get(Calendar.MINUTE)
            val sameDay = last.get(Calendar.DAY_OF_YEAR) == now.get(Calendar.DAY_OF_YEAR)
            if (sameDay && lastKey == minuteKey && job.lastRun > 0) continue
            if (!CronSpec.matches(job.expr, now)) continue
            if (job.platformId.isBlank() || job.conversation.isBlank()) {
                log("warn", "定时任务「${job.name}」缺少目标会话")
                continue
            }
            log("info", "触发定时任务 ${job.name}")
            val msg = BotMessage(
                platformId = job.platformId,
                platformName = store.platform(job.platformId)?.display ?: "定时",
                conversationId = job.conversation,
                conversationName = job.conversation,
                userId = "cron",
                userName = "定时任务",
                text = job.prompt,
                isGroup = job.conversation.startsWith("group:")
            )
            val text = runCatching { answer(msg, job.prompt) }.getOrElse { "定时任务失败：${it.message}" }
            send(job.platformId, job.conversation, text)
            store.markCronRun(job.id)
        }
    }

    // ------------------------------------------------------------------ webhook

    /** Synchronous answer used by the webhook endpoint. */
    fun answerBlocking(msg: BotMessage, text: String): String =
        runCatching { runBlocking { answer(msg.copy(text = text), text) } }
            .getOrElse { "出错：${it.message}" }

    fun ingestOneBot(json: JSONObject) {
        val postType = json.optString("post_type")
        if (postType != "message" && postType != "message_sent") return
        val cfg = store.platforms.value.firstOrNull { it.enabled && it.kind == PlatformKind.ONEBOT } ?: return
        val type = json.optString("message_type").ifBlank { "private" }
        val gid = json.optString("group_id")
        val uid = json.optString("user_id")
        val sender = json.optJSONObject("sender")
        val text = extractOneBotText(json.opt("message"))
        if (text.isBlank()) return
        val convId = if (type == "group") "group:$gid" else "private:$uid"
        val userName = sender?.optString("card").orEmpty()
            .ifBlank { sender?.optString("nickname").orEmpty() }
            .ifBlank { "QQ $uid" }
        val message = BotMessage(
            platformId = cfg.id,
            platformName = cfg.display,
            conversationId = convId,
            conversationName = if (type == "group") "群 $gid" else userName,
            userId = uid,
            userName = userName,
            text = text,
            isGroup = type == "group"
        )
        scope.launch { handleInbound(message) }
    }

    private fun extractOneBotText(message: Any?): String = when (message) {
        is String -> message
        is JSONArray -> buildString {
            for (i in 0 until message.length()) {
                val seg = message.optJSONObject(i) ?: continue
                if (seg.optString("type") == "text") append(seg.optJSONObject("data")?.optString("text").orEmpty())
            }
        }

        else -> ""
    }

    /** Entry point for the built-in web chat page (POST /webchat/send). */
    fun ingestWebChat(conv: String, text: String, user: String = "") {
        val rt = webchatRuntime() ?: return
        val id = conv.trim().ifBlank { "web-default" }
        val body = text.trim()
        if (body.isEmpty()) return
        val message = BotMessage(
            platformId = rt.config.id,
            platformName = rt.config.display,
            conversationId = id,
            conversationName = if (user.isBlank()) "网页访客" else user,
            userId = id,
            userName = user.ifBlank { "网页访客" },
            text = body,
            isGroup = false
        )
        scope.launch { handleInbound(message) }
    }

    fun resolveWebhook(session: fi.iki.elonen.NanoHTTPD.IHTTPSession): String {
        val body = readBody(session)
        val json = runCatching { JSONObject(body) }.getOrElse { JSONObject() }
        val text = json.optString("text").ifBlank { json.optString("message") }.trim()
        if (text.isBlank()) return JSONObject().put("error", "text 不能为空").toString()
        val cfg = store.platforms.value.firstOrNull { it.enabled && it.kind == PlatformKind.WEBHOOK }
        val secret = cfg?.value("secret").orEmpty()
        if (secret.isNotBlank() && json.optString("secret") != secret) {
            return JSONObject().put("error", "secret 不匹配").toString()
        }
        val conv = json.optString("conversation").ifBlank { "web:${json.optString("user", "anonymous")}" }
        val message = BotMessage(
            platformId = cfg?.id.orEmpty(),
            platformName = "Webhook",
            conversationId = conv,
            conversationName = conv,
            userId = json.optString("user"),
            userName = json.optString("name").ifBlank { "访客" },
            text = text,
            isGroup = false
        )
        val reply = answerBlocking(message, text)
        return JSONObject().put("reply", reply).toString()
    }

    private fun readBody(session: fi.iki.elonen.NanoHTTPD.IHTTPSession): String = runCatching {
        val files = HashMap<String, String>()
        session.parseBody(files)
        files["postData"].orEmpty()
    }.getOrDefault("")
}

/** HTTP ingress: OneBot v11 event push + generic webhook. */
class BotHttpServer(port: Int, private val core: BotCore) : NanoHTTPD(port) {

    private fun readBody(session: IHTTPSession): String = runCatching {
        val files = HashMap<String, String>()
        session.parseBody(files)
        files["postData"].orEmpty()
    }.getOrDefault("")

    override fun serve(session: IHTTPSession): Response {
        val uri = session.uri.trimEnd('/').ifBlank { "/" }
        val cors = mapOf(
            "Access-Control-Allow-Origin" to "*",
            "Access-Control-Allow-Headers" to "*",
            "Access-Control-Allow-Methods" to "POST, GET, OPTIONS"
        )
        if (session.method == Method.OPTIONS) {
            val r = newFixedLengthResponse(Response.Status.OK, "text/plain", "")
            cors.forEach { (k, v) -> r.addHeader(k, v) }
            return r
        }
        return try {
            when {
                uri == "/onebot" -> {
                    val body = runCatching {
                        val files = HashMap<String, String>()
                        session.parseBody(files)
                        files["postData"].orEmpty()
                    }.getOrDefault("")
                    runCatching { core.ingestOneBot(JSONObject(body)) }
                    newFixedLengthResponse(Response.Status.OK, "application/json", "{\"status\":\"ok\"}")
                }

                uri == "/hook" || uri.startsWith("/hook/") -> {
                    val reply = core.resolveWebhook(session)
                    newFixedLengthResponse(Response.Status.OK, "application/json", reply)
                }

                uri == "/health" -> {
                    val json = JSONObject()
                        .put("ok", true)
                        .put("running", core.running.value)
                        .put("platforms", core.store.platforms.value.count { it.enabled })
                        .put("kbDocs", core.knowledge.docs.value.size)
                    newFixedLengthResponse(Response.Status.OK, "application/json", json.toString())
                }

                uri == "/" || uri == "" || uri == "/webchat" -> {
                    val wc = core.webchatRuntime()
                    if (wc != null) {
                        newFixedLengthResponse(
                            Response.Status.OK, "text/html; charset=utf-8",
                            WebChatPage.html("网页聊天", wc.config.display)
                        )
                    } else {
                        newFixedLengthResponse(
                            Response.Status.OK, "text/plain",
                            "AstrLocal bot ingress\nPOST /onebot  (OneBot v11 事件上报)\nPOST /hook    ({\"text\":\"…\",\"conversation\":\"…\"})\nGET  /health"
                        )
                    }
                }

                uri == "/webchat/send" -> {
                    val json = runCatching { JSONObject(readBody(session)) }.getOrElse { JSONObject() }
                    core.ingestWebChat(
                        json.optString("conv"),
                        json.optString("text"),
                        json.optString("user")
                    )
                    newFixedLengthResponse(Response.Status.OK, "application/json", "{\"ok\":true}")
                }

                uri == "/webchat/poll" -> {
                    val conv = session.parameters["conv"]?.firstOrNull().orEmpty().ifBlank { "web-default" }
                    val arr = JSONArray()
                    core.webchatRuntime()?.poll(conv)?.forEach { arr.put(it) }
                    newFixedLengthResponse(Response.Status.OK, "application/json", arr.toString())
                }

                else -> {
                    // callback platforms: /lark, /slack, /dingtalk, /line, /mattermost, /wecom …
                    val route = uri.removePrefix("/").substringBefore('/')
                    val rt = core.inboundFor(route)
                    if (rt == null) {
                        newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "not found")
                    } else {
                        val body = readBody(session)
                        // NanoHTTPD serves on its own worker threads; a callback platform's
                        // parse step must answer within seconds, so blocking here is fine and
                        // the model work itself is dispatched asynchronously inside handle().
                        val reply = runBlocking {
                            runCatching { rt.handle(body, session.headers) }.getOrNull()
                        }
                        newFixedLengthResponse(
                            Response.Status.OK, "application/json",
                            reply ?: "{\"ok\":true}"
                        )
                    }
                }
            }.also { r -> cors.forEach { (k, v) -> r.addHeader(k, v) } }
        } catch (t: Throwable) {
            newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "text/plain", t.message ?: "error")
        }
    }
}

/** ------------------------------------------------------------------ plugin registry */

data class BuiltinPlugin(
    val id: String,
    val name: String,
    val desc: String,
    val default: Boolean = true
)

object BuiltinPlugins {
    val all = listOf(
        BuiltinPlugin("cmd_help", "指令帮助", "响应 /help，列出全部可用指令"),
        BuiltinPlugin("cmd_ping", "存活检测", "/ping 返回模型与在线状态"),
        BuiltinPlugin("cmd_reset", "记忆清除", "/reset 清空当前会话上下文"),
        BuiltinPlugin("cmd_persona", "人格切换", "/persona 查看与切换人格"),
        BuiltinPlugin("cmd_kb", "知识库检索", "/kb 关键词 直接查知识库"),
        BuiltinPlugin("cmd_stats", "运行统计", "/stats 查看引擎与平台状态"),
        BuiltinPlugin("cmd_agent", "子代理调用", "/ask 子代理 问题，交给子代理回答"),
        BuiltinPlugin("cmd_calc", "表达式计算", "/calc 1+2*3 安全算术求值"),
        BuiltinPlugin("kb_ground", "知识库注入", "回答前自动检索知识库并注入参考资料"),
        BuiltinPlugin("phrase_time", "时间问句", "「几点了」直接回答时间，不占用模型"),
        BuiltinPlugin("phrase_echo", "复读", "「重复：xxx」原样返回，用于联通性测试")
    )

    fun byId(id: String): BuiltinPlugin? = all.firstOrNull { it.id == id }
}

/** ------------------------------------------------------------------ cron parsing */

object CronSpec {

    /** Standard 5-field cron: minute hour day-of-month month day-of-week. */
    fun matches(expr: String, cal: Calendar): Boolean {
        val parts = expr.trim().split(Regex("\\s+"))
        if (parts.size != 5) return false
        val minute = cal.get(Calendar.MINUTE)
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val dom = cal.get(Calendar.DAY_OF_MONTH)
        val month = cal.get(Calendar.MONTH) + 1
        val dow = cal.get(Calendar.DAY_OF_WEEK) - 1 // 0 = Sunday
        return field(parts[0], minute, 0, 59) &&
            field(parts[1], hour, 0, 23) &&
            field(parts[2], dom, 1, 31) &&
            field(parts[3], month, 1, 12) &&
            field(parts[4], dow, 0, 6)
    }

    private fun field(spec: String, value: Int, min: Int, max: Int): Boolean {
        if (spec == "*" || spec.equals("?", ignoreCase = true)) return true
        return spec.split(',').any { raw ->
            run {
                val step = if (raw.contains('/')) raw.substringAfter('/').toIntOrNull() else null
                val range = raw.substringBefore('/')
                if (range == "*" || range.isEmpty()) {
                    step != null && step > 0 && (value - min) % step == 0
                } else if (range.contains('-')) {
                    val a = range.substringBefore('-').toIntOrNull() ?: return@run false
                    val b = range.substringAfter('-').toIntOrNull() ?: return@run false
                    if (value !in a..b) return@run false
                    step == null || (step > 0 && (value - a) % step == 0)
                } else {
                    val v = range.toIntOrNull() ?: return@run false
                    v == value
                }
            }
        }
    }

    fun describe(expr: String): String {
        val p = expr.trim().split(Regex("\\s+"))
        if (p.size != 5) return "格式错误"
        val (m, h, dom, mon, dow) = p
        return when {
            mon == "*" && dom == "*" && dow == "*" && m.matches(Regex("\\d+")) && h.matches(Regex("\\d+")) ->
                "每天 %02d:%02d".format(h.toInt(), m.toInt())

            dow != "*" && dom == "*" -> "每周 $dow 的 %02s:%02s".format(h.padStart(2, '0'), m.padStart(2, '0'))
            m.startsWith("*/") -> "每 ${m.removePrefix("*/")} 分钟"
            else -> "自定义"
        }
    }
}

/** ------------------------------------------------------------------ safe arithmetic */

object Calc {
    fun eval(expr: String): Double? = runCatching { Parser(expr).parse() }.getOrNull()

    private class Parser(private val s: String) {
        private var i = 0

        fun parse(): Double {
            val v = expr()
            skip()
            if (i < s.length) error("trailing")
            return v
        }

        private fun expr(): Double {
            var v = term()
            while (true) {
                skip()
                when {
                    peek('+') -> { i++; v += term() }
                    peek('-') -> { i++; v -= term() }
                    else -> return v
                }
            }
        }

        private fun term(): Double {
            var v = factor()
            while (true) {
                skip()
                when {
                    peek('*') -> { i++; v *= factor() }
                    peek('/') -> { i++; v /= factor() }
                    peek('%') -> { i++; v %= factor() }
                    else -> return v
                }
            }
        }

        private fun factor(): Double {
            skip()
            if (peek('-')) { i++; return -factor() }
            if (peek('(')) {
                i++
                val v = expr()
                skip()
                if (!peek(')')) error("paren")
                i++
                return v
            }
            val start = i
            while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
            if (start == i) error("num")
            return s.substring(start, i).toDouble()
        }

        private fun skip() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        private fun peek(c: Char) = i < s.length && s[i] == c
    }
}
