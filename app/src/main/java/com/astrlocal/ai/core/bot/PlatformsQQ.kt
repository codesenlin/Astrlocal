package com.astrlocal.ai.core.bot

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.time.Duration.Companion.milliseconds

/**
 * QQ 开放平台官方机器人（QQ 群 / C2C 私聊），QQ Bot API v2。
 *
 * 流程：取 access token → 取网关 → WebSocket 收 hello(op10) → 心跳(op1) + 鉴权(op2) →
 * 收 dispatch(op0) 事件。发消息走 REST /v2/{users|groups}/.../messages。
 */
class QQOfficialPlatform(
    override val config: PlatformConfig,
    private val http: OkHttpClient,
    private val onMessage: suspend (BotMessage) -> Unit
) : BotPlatform {

    private val _state = MutableStateFlow(PlatformState())
    override val state: StateFlow<PlatformState> = _state.asStateFlow()

    // 配置
    private val appId: String get() = config.value("appId")
    private val appSecret: String get() = config.value("appSecret")
    private val sandbox: Boolean
        get() = config.value("sandbox").let { it == "true" || it == "1" || it == "on" || it == "是" }

    /**
     * 实际可用的 API 根。
     *
     * 沙箱与正式是两套互相独立的主机：开了沙箱却仍打正式根，会被判「机器人不存在 / 无权限」；
     * 反过来也很常见 —— 沙箱主机在某些账号或网络下根本不可达。之前这里只有一句 if/else，
     * 一旦沙箱主机连不上，整个机器人就彻底不能用，而且界面上只看到「未连接」。
     *
     * 现在改成「实测链」：先沙箱、连不上再正式（也允许反过来），哪个先探通就认哪个，
     * 并把最终落点写进诊断信息，这样「开了沙箱就全废」这种死法不会再出现。
     */
    @Volatile private var resolvedBase: String = ""
    private val apiBase: String get() = resolvedBase.ifBlank { if (sandbox) SANDBOX_BASE else PROD_BASE }

    /**
     * 被动回复所需的引用：QQ 官方要求用收到消息的 `id` 作为 `msg_id`，并在 60 分钟内、
     * 每条最多回 5 次；否则会被当成「主动消息」拒绝（表现就是「发出去没反应」）。
     * 部分事件（入群、添加机器人）只给最外层 `id`，要用 `event_id` 回复，所以两个都记。
     */
    private class PassiveRef(val msgId: String, val eventId: String, val at: Long) {
        val seq = AtomicInteger(0)
    }

    private val passive = ConcurrentHashMap<String, PassiveRef>()

    /** 最近的事件流水，界面上能直接看到「群里到底有没有事件过来」。 */
    private val _trace = MutableStateFlow<List<String>>(emptyList())
    val trace: StateFlow<List<String>> = _trace.asStateFlow()

    private fun trace(line: String) {
        val at = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        _trace.value = (listOf("$at $line") + _trace.value).take(200)
    }

    /** 各类事件到达次数：群聊收不到时，看这里就知道是「没推过来」还是「推过来但发不出去」。 */
    private val counters = ConcurrentHashMap<String, Int>()
    @Volatile private var lastSendError: String = ""

    fun bumpCounter(type: String) {
        counters[type] = (counters[type] ?: 0) + 1
    }

    /** 一段可直接复制的诊断信息（发给开发者看的那种）。 */
    fun report(): String = buildString {
        appendLine("平台：QQ 官方机器人（${if (sandbox) "沙箱" else "正式"}）")
        appendLine("API 根：${resolvedBase.ifBlank { if (sandbox) "$SANDBOX_BASE（尚未探通，启动时会回退正式）" else PROD_BASE }}")
        appendLine("AppID：${appId.take(6)}…（${appId.length} 位）")
        appendLine("凭证主机：${TOKEN_HOSTS.joinToString(" / ") { it.substringAfter("//").substringBefore("/") }}")
        appendLine("网关：${if (running) "已连接" else "未连接"} · 状态 ${_state.value.phase} · ${_state.value.detail}")
        appendLine("Token：${if (accessToken.isNotEmpty() && System.currentTimeMillis() < tokenExpireAt) "有效，剩余 ${(tokenExpireAt - System.currentTimeMillis()) / 1000}s" else "无 / 已过期"}")
        appendLine("最近一次发送错误：${lastSendError.ifBlank { "无" }}")
        appendLine("被动回复缓存：${passive.size} 条")
        appendLine("事件计数：")
        if (counters.isEmpty()) {
            appendLine("  （还没有收到任何事件）")
        } else {
            counters.entries.sortedByDescending { it.value }.forEach { [k, v] -> appendLine("  $k × $v") }
        }
        append("提示：在群里 @ 机器人发一句，然后点「刷新诊断」。")
        append("如果 GROUP_AT_MESSAGE_CREATE 计数为 0，说明平台根本没推消息过来，")
        append("要去 q.qq.com 后台确认机器人已加入该群、且开了「群聊@机器人」权限。")
    }

    // 运行期
    private var scopeRef: CoroutineScope? = null
    private var connectJob: Job? = null
    private var heartbeatJob: Job? = null
    private var socket: WebSocket? = null
    @Volatile private var running = false
    @Volatile private var lastSeq: Int? = null
    @Volatile private var suppressClose = false // 主动重连时抑制 onFailure/onClosed 的二次触发

    // token 缓存
    private val tokenLock = Any()
    @Volatile private var accessToken: String = ""
    @Volatile private var tokenExpireAt: Long = 0L

    // 连续失败计数
    @Volatile private var failCount = 0

    // ------------------------------------------------------------------ 生命周期

    override fun start(scope: CoroutineScope) {
        if (running) return
        if (appId.isBlank() || appSecret.isBlank()) {
            _state.value = PlatformState(Phase.ERROR, "缺少 AppID / AppSecret")
            return
        }
        running = true
        scopeRef = scope
        failCount = 0
        lastSeq = null
        suppressClose = false
        _state.value = PlatformState(Phase.STARTING, "连接中…")
        // 不能阻塞调用线程
        connectJob = scope.launch(Dispatchers.IO) { openConnection() }
    }

    override fun stop() {
        running = false
        suppressClose = true
        heartbeatJob?.cancel(); heartbeatJob = null
        connectJob?.cancel(); connectJob = null
        val ws = socket
        socket = null
        runCatching { ws?.close(1000, "bye") }
        runCatching { ws?.cancel() }
        _state.value = PlatformState(Phase.OFF)
    }

    // ------------------------------------------------------------------ 建立连接

    private fun openConnection() {
        if (!running) return
        try {
            val token = ensureToken()
            val gateway = fetchGateway(token)
            if (!running) return
            _state.value = PlatformState(Phase.STARTING, "连接网关…")
            val ws = http.newWebSocket(
                Request.Builder().url(gateway).build(),
                buildListener(token)
            )
            socket = ws
        } catch (t: Throwable) {
            requestReconnect("连接失败：${t.message ?: t.toString()}", retryAuth = false)
        }
    }

    /**
     * 关闭当前连接并稍后重连。
     *
     * 旧实现连续失败 6 次就 running=false 永久停在 ERROR，只能靠用户手动重启；
     * 现在改成指数退避一直重试（1s → 2s → 4s … 上限 60s），状态里写「重连中」。
     */
    private fun requestReconnect(reason: String, retryAuth: Boolean) {
        if (!running || suppressClose) return
        suppressClose = true
        heartbeatJob?.cancel(); heartbeatJob = null
        val ws = socket
        socket = null
        runCatching { ws?.cancel() }
        if (retryAuth) invalidateToken()

        failCount++
        // 1s, 2s, 4s, 8s, 16s, 32s, 60s…（指数退避，封顶 60 秒）
        val backoffMs = minOf(60_000L, 1_000L shl (failCount - 1).coerceIn(0, 6))
        val secs = backoffMs / 1000
        _state.value = PlatformState(
            Phase.STARTING,
            "重连中（${secs}s，第 $failCount 次失败）：$reason"
        )
        trace("重连中（${secs}s）：$reason")
        val s = scopeRef ?: return
        // 挂到 connectJob 上：stop() 时能一起取消，不留孤儿重连协程
        connectJob = s.launch(Dispatchers.IO) {
            delay(backoffMs.milliseconds)
            suppressClose = false
            if (running) openConnection()
        }
    }

    // ------------------------------------------------------------------ WebSocket 回调

    private fun buildListener(token: String): WebSocketListener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            suppressClose = false
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            runCatching {
                val json = JSONObject(text)
                when (json.optInt("op", -1)) {
                    OP_HELLO -> {
                        val interval = json.optJSONObject("d")
                            ?.optLong("heartbeat_interval", 30_000L) ?: 30_000L
                        startHeartbeat(webSocket, interval)
                        sendAuth(webSocket, token)
                    }

                    OP_HEARTBEAT_ACK -> { /* 忽略 */ }

                    OP_DISPATCH -> handleDispatch(json)

                    OP_RECONNECT -> requestReconnect("服务端要求重连 (op=7)", retryAuth = false)

                    OP_INVALID_SESSION -> requestReconnect("鉴权失败/非法 session (op=9)", retryAuth = true)
                }
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            requestReconnect("WebSocket 断开：${t.message ?: t.toString()}", retryAuth = false)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            requestReconnect("连接关闭：$code $reason", retryAuth = false)
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            runCatching { webSocket.close(1000, null) }
        }
    }

    /** hello 后启动心跳：每 interval 发 op=1，携带最新序号。 */
    private fun startHeartbeat(ws: WebSocket, intervalMs: Long) {
        heartbeatJob?.cancel()
        val s = scopeRef ?: return
        heartbeatJob = s.launch(Dispatchers.IO) {
            while (isActive && running) {
                delay(intervalMs.milliseconds)
                val ok = runCatching {
                    val seq = lastSeq
                    val d: Any = seq ?: JSONObject.NULL
                    ws.send(JSONObject().put("op", OP_HEARTBEAT).put("d", d).toString())
                }.getOrDefault(false)
                if (!ok) break
            }
        }
    }

    /** hello 后发送鉴权 op=2。 */
    private fun sendAuth(ws: WebSocket, token: String) {
        runCatching {
            val d = JSONObject().apply {
                put("token", "QQBot $token")
                put("intents", INTENTS)
                put("properties", JSONObject())
                put("shard", JSONArray().put(0).put(1))
            }
            ws.send(JSONObject().put("op", OP_IDENTIFY).put("d", d).toString())
        }
    }

    /** 处理 op=0 dispatch 事件。 */
    private fun handleDispatch(json: JSONObject) {
        val s = json.optInt("s", -1)
        if (s >= 0) lastSeq = s
        val type = json.optString("t")
        if (type.isNotBlank()) bumpCounter(type)
        val eventId = json.optString("id")
        val d = json.optJSONObject("d") ?: JSONObject()
        when (type) {
            "READY" -> {
                failCount = 0
                _state.value = PlatformState(Phase.ONLINE, "已连接")
                trace("READY 上线成功")
            }

            "RESUMED" -> trace("RESUMED 会话已恢复")

            "C2C_MESSAGE_CREATE" -> {
                val openid = d.optJSONObject("author")?.optString("user_openid").orEmpty()
                val content = d.optString("content").trim()
                val atts = attachmentsOf(d)
                val convId = "qq:c2c:$openid"
                remember(convId, d.optString("id"), eventId)
                trace("私聊消息 ← ${openid.take(12)}…: ${content.take(40)}${if (atts.isEmpty()) "" else " +${atts.size}附件"}")
                dispatch(
                    BotMessage(
                        platformId = config.id,
                        platformName = config.display,
                        conversationId = convId,
                        conversationName = "私聊",
                        userId = openid,
                        userName = "用户",
                        text = cleanup(content),
                        isGroup = false,
                        attachments = atts
                    )
                )
            }

            // @机器人 的群消息；GROUP_MESSAGE_CREATE 是「接收全部群消息」权限下的普通群消息
            "GROUP_AT_MESSAGE_CREATE", "GROUP_MESSAGE_CREATE" -> {
                val groupOpenid = d.optString("group_openid")
                val memberOpenid = d.optJSONObject("author")?.optString("member_openid").orEmpty()
                val content = d.optString("content")
                val atts = attachmentsOf(d)
                val convId = "qq:group:$groupOpenid"
                remember(convId, d.optString("id"), eventId)
                trace("群消息[$type] ← 群 ${groupOpenid.take(12)}… / 成员 ${memberOpenid.take(8)}…: ${content.take(40)}${if (atts.isEmpty()) "" else " +${atts.size}附件"}")
                dispatch(
                    BotMessage(
                        platformId = config.id,
                        platformName = config.display,
                        conversationId = convId,
                        conversationName = "群 " + groupOpenid.take(8),
                        userId = memberOpenid,
                        userName = "成员",
                        text = cleanup(content),
                        isGroup = true,
                        attachments = atts
                    )
                )
            }

            // 平台判定这条群消息不给机器人：最常见的「群里 @ 了但没反应」就是它
            "GROUP_MSG_REJECT" -> {
                val gid = d.optString("group_openid")
                trace("GROUP_MSG_REJECT 群消息被平台拒绝 · 群 $gid")
                updateDetail("群消息被平台拒绝：该群可能没开启机器人消息权限，或消息不满足 @ 规则")
                trace("GROUP_MSG_REJECT 被拒详情：${json.toString().take(240)}")            }

            // 「接收全部群消息」事件：不同账号拿到的字段名略有差异，能取到内容就当普通群消息
            "GROUP_MSG_RECEIVE" -> {
                val groupOpenid = d.optString("group_openid")
                val content = d.optString("content")
                val atts = attachmentsOf(d)
                val convId = "qq:group:$groupOpenid"
                val memberOpenid = d.optJSONObject("author")?.optString("member_openid").orEmpty()
                trace("GROUP_MSG_RECEIVE 群 $groupOpenid：${content.take(30)}${if (atts.isEmpty()) "" else " +${atts.size}附件"}")
                if (content.isNotBlank() || atts.isNotEmpty()) {
                    remember(convId, d.optString("id"), eventId)
                    dispatch(
                        BotMessage(
                            platformId = config.id,
                            platformName = config.display,
                            conversationId = convId,
                            conversationName = "群 " + groupOpenid.take(8),
                            userId = memberOpenid,
                            userName = "成员",
                            text = cleanup(content),
                            isGroup = true,
                            attachments = atts
                        )
                    )
                }
            }

            "GROUP_ADD_ROBOT" -> {
                val gid = d.optString("group_openid")
                trace("GROUP_ADD_ROBOT 被拉进群 $gid")
                trace("GROUP_ADD_ROBOT 机器人被添加到群 $gid")            }

            "GROUP_DEL_ROBOT" -> {
                trace("GROUP_DEL_ROBOT 被移出群 ${d.optString("group_openid")}")
            }

            "GROUP_MEMBER_ADD", "GROUP_MEMBER_REMOVE" -> {
                trace("$type 群 ${d.optString("group_openid").take(8)}…")
            }

            "C2C_MSG_REJECT" -> {
                trace("C2C_MSG_REJECT 私聊消息被拒")
            }

            "AT_MESSAGE_CREATE", "MESSAGE_CREATE" -> {
                // 频道（guild）消息：内容和群聊共用一套发送接口太绕，这里只记录，便于排查
                _state.value = _state.value.copy(detail = "收到频道消息（暂不支持回复）")
                trace("$type 频道消息（暂不支持）")
            }

            // 未知事件也留原文，排查「群里到底推了什么过来」时全靠它
            else -> if (type.isNotBlank()) trace("事件 $type ${json.toString().take(220)}")
        }
    }

    /** 记下这次收到的消息 id，供被动回复使用（同一会话只保留最近一条）。 */
    private fun remember(conversationId: String, msgId: String, eventId: String) {
        if (msgId.isBlank() && eventId.isBlank()) return
        passive[conversationId] = PassiveRef(msgId, eventId, System.currentTimeMillis())
        // 顺手清理过期条目，避免长期运行攒一堆
        val now = System.currentTimeMillis()
        passive.entries.removeIf { now - it.value.at > 10 * 60_000L }
    }

    /**
     * 去掉 @ 机器人的残留标记与首尾空白。
     * QQ 的 openid 是十六进制串（不是纯数字），标记有两种形态：
     * `<@!OPENID>` 和 `<qqbot-at-user id="OPENID" />`。
     */
    /**
     * 事件里的图片/表情。QQ 官方把附件放在 `d.attachments`：
     * `{content_type:"image/png", url:"https://…", filename:"…", size:…}`。
     * 表情包通常 `content_type` 是 `image/gif` 或者干脆是空的，靠扩展名兜底。
     */
    private fun attachmentsOf(d: JSONObject): List<BotAttachment> {
        val arr = d.optJSONArray("attachments") ?: return emptyList()
        val out = ArrayList<BotAttachment>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val url = o.optString("url").ifBlank { o.optString("proxy_url") }
            if (url.isBlank()) continue
            val ct = o.optString("content_type").lowercase()
            val name = o.optString("filename")
            val lower = url.lowercase()
            val kind = when {
                ct.contains("gif") || lower.contains(".gif") -> "sticker"
                ct.startsWith("image/") || lower.matches(Regex(".*\\.(png|jpe?g|webp|bmp)(\\?.*)?")) -> "image"
                else -> "file"
            }
            val mime = ct.ifBlank { if (kind == "file") "" else "image/jpeg" }
            out.add(BotAttachment(url = url, mime = mime, name = name, kind = kind))
        }
        return out
    }

    private fun cleanup(raw: String): String =
        raw.replace(Regex("<qqbot-at-user[^>]*/>"), " ")
            .replace(Regex("<@!?[A-Za-z0-9_\\-]+>"), " ")
            .replace(Regex("<faceType=\\d+[^>]*>"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    /** 交回上层处理，不阻塞 WS 读线程。 */
    private fun dispatch(msg: BotMessage) {
        val s = scopeRef ?: run {
            trace("丢弃一条消息：作用域未就绪")
            return
        }
        s.launch {
            runCatching { onMessage(msg) }.onFailure { t ->
                trace("处理消息失败：${t::class.java.simpleName}: ${t.message}")
            }
        }
    }

    // ------------------------------------------------------------------ 发送

    override suspend fun send(conversationId: String, text: String): Boolean =
        withContext(Dispatchers.IO) {
            val target = parseTarget(conversationId)
            if (target == null) {
                updateDetail("发送失败：无法解析会话 $conversationId")
                return@withContext false
            }
            val [kind, id] = target
            val isGroup = kind == "groups"
            val content = text.trim().take(1500)
            if (content.isEmpty()) {
                updateDetail("发送失败：内容为空")
                return@withContext false
            }
            var round = 0
            var stripUrls = false
            while (round < 4) {
                round++
                val token = try {
                    if (round == 1) ensureToken() else ensureToken()
                } catch (t: Throwable) {
                    updateDetail("取 token 失败：${t.message ?: t::class.java.simpleName}")
                    return@withContext false
                }
                val ref = passive[conversationId]
                val passiveFresh = ref != null && System.currentTimeMillis() - ref.at < 4 * 60_000L
                // 第 1 轮用被动回复；之后的重试一律转主动消息（被动额度可能已用完）
                val usePassive = round == 1 && passiveFresh && ref.msgId.isNotBlank()
                val body = JSONObject().apply {
                    val bodyText = if (stripUrls) stripUrls(content) else content
                    // QQ 群文本消息对结尾换行更宽容（官方 SDK 失败重试时也会补 \n）
                    put("content", if (isGroup && !bodyText.endsWith("\n")) bodyText + "\n" else bodyText)
                    put("msg_type", 0)
                    if (usePassive) {
                        put("msg_id", ref.msgId)
                        put("msg_seq", ref.seq.incrementAndGet())
                    } else {
                        put("msg_seq", (System.currentTimeMillis() % 100_000L).toInt() + 1)
                    }
                }
                val path = if (isGroup) "/v2/groups/$id/messages" else "/v2/users/$id/messages"
                val req = Request.Builder()
                    .url(apiBase + path)
                    .header("Authorization", "QQBot $token")
                    .header("X-Union-Appid", appId)
                    .post(body.toString().toRequestBody(JSON_MEDIA))
                    .build()
                try {
                    http.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            updateDetail(if (usePassive) "已发送（被动回复）" else "已发送（主动消息）")
                            trace("发送成功 $kind/${id.take(8)}… ${if (usePassive) "被动" else "主动"}")
                            return@withContext true
                        }
                        val raw = resp.body.string()
                        val code = runCatching { JSONObject(raw).optInt("code", 0) }.getOrDefault(0)
                        trace("发送失败 HTTP ${resp.code} code=$code $kind/${id.take(8)}…")
                        when {
                            // URL 不允许：去掉链接再试
                            code == 40054010 || raw.contains("40054010") -> {
                                stripUrls = true
                                updateDetail("内容含链接被拒，已去掉链接重试")
                            }
                            // token 过期
                            resp.code == 401 || resp.code == 403 -> {
                                invalidateToken()
                                updateDetail("token 失效，正在重试…")
                            }
                            // 被动额度用完 / msg_id 过期 → 下一轮改主动消息
                            code in setOf(40034128, 304103, 40034005, 40054005) -> {
                                updateDetail("被动回复额度已用尽，改为主动消息重试…")
                            }
                            resp.code == 400 && code == 0 -> {
                                updateDetail("发送失败 HTTP 400：${raw.take(160)}")
                                return@withContext false
                            }
                            else -> {
                                updateDetail("发送失败 HTTP ${resp.code}: ${raw.take(160)}")
                                return@withContext false
                            }
                        }
                    }
                } catch (t: Throwable) {
                    updateDetail("发送异常：${t.message ?: t::class.java.simpleName}")
                    return@withContext false
                }
            }
            updateDetail("发送失败：重试 ${round - 1} 次仍未成功（群里机器人可能没有主动消息权限）")
            false
        }

    /**
     * 发图片/表情包：QQ 官方要先上传富媒体拿 file_uuid（file_type=1），
     * 再发 msg_type=7 的富媒体消息。群聊私聊都走同一套，被动回复逻辑与 send() 一致。
     */
    override suspend fun sendImage(conversationId: String, bytes: ByteArray, mime: String, caption: String): Boolean =
        withContext(Dispatchers.IO) {
            val target = parseTarget(conversationId)
            if (target == null || bytes.isEmpty()) {
                updateDetail("发送图片失败：无法解析会话或内容为空")
                return@withContext false
            }
            val (kind, id) = target

            // 1) 上传图片换 file_uuid
            val token = try {
                ensureToken()
            } catch (t: Throwable) {
                updateDetail("取 token 失败：${t.message ?: t::class.java.simpleName}")
                return@withContext false
            }
            val base64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
            // file_data 有「裸 base64」和「base64:// 前缀」两种流传格式，先试裸的，失败再带前缀重试
            var fileUuid: String? = null
            for (prefix in listOf("", "base64://")) {
                val uploadBody = JSONObject()
                    .put("file_type", 1)
                    .put("file_data", prefix + base64)
                    .put("srv_send_msg", false)
                val got = runCatching {
                    val req = Request.Builder()
                        .url(apiBase + "/v2/$kind/$id/files")
                        .header("Authorization", "QQBot $token")
                        .header("X-Union-Appid", appId)
                        .post(uploadBody.toString().toRequestBody(JSON_MEDIA))
                        .build()
                    http.newCall(req).execute().use { resp ->
                        val raw = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) {
                            trace("图片上传失败 HTTP ${resp.code}（${if (prefix.isEmpty()) "裸 base64" else prefix}）: ${raw.take(120)}")
                            null
                        } else {
                            val o = JSONObject(raw)
                            o.optString("file_uuid").ifBlank { o.optString("file_info") }.ifBlank { null }
                        }
                    }
                }.getOrNull()
                fileUuid = got
                if (!fileUuid.isNullOrBlank()) break
            }
            if (fileUuid.isNullOrBlank()) {
                updateDetail("图片上传失败（图片可能太大，或机器人没有发图权限）")
                return@withContext false
            }

            // 2) 发富媒体消息：第 1 轮被动回复，额度用完/失败转主动消息
            var round = 0
            while (round < 3) {
                round++
                val fresh = try {
                    ensureToken()
                } catch (t: Throwable) {
                    updateDetail("取 token 失败：${t.message ?: t::class.java.simpleName}")
                    return@withContext false
                }
                val ref = passive[conversationId]
                val passiveFresh = ref != null && System.currentTimeMillis() - ref.at < 4 * 60_000L
                val usePassive = round == 1 && passiveFresh && ref!!.msgId.isNotBlank()
                val body = JSONObject().apply {
                    put("msg_type", 7)
                    put("content", "")
                    put("media", JSONObject().put("file_uuid", fileUuid))
                    if (usePassive) {
                        put("msg_id", ref!!.msgId)
                        put("msg_seq", ref.seq.incrementAndGet())
                    } else {
                        put("msg_seq", (System.currentTimeMillis() % 100_000L).toInt() + 1)
                    }
                }
                val path = if (kind == "groups") "/v2/groups/$id/messages" else "/v2/users/$id/messages"
                val req = Request.Builder()
                    .url(apiBase + path)
                    .header("Authorization", "QQBot $fresh")
                    .header("X-Union-Appid", appId)
                    .post(body.toString().toRequestBody(JSON_MEDIA))
                    .build()
                try {
                    http.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            updateDetail(if (usePassive) "已发送图片（被动回复）" else "已发送图片（主动消息）")
                            trace("图片发送成功 $kind/${id.take(8)}…")
                            return@withContext true
                        }
                        val raw = resp.body?.string().orEmpty()
                        val code = runCatching { JSONObject(raw).optInt("code", 0) }.getOrDefault(0)
                        trace("图片发送失败 HTTP ${resp.code} code=$code $kind/${id.take(8)}…")
                        when {
                            resp.code == 401 || resp.code == 403 -> {
                                invalidateToken()
                                updateDetail("token 失效，正在重试…")
                            }
                            code in setOf(40034128, 304103, 40034005, 40054005) -> {
                                updateDetail("被动回复额度已用尽，改为主动消息重试…")
                            }
                            else -> {
                                updateDetail("图片发送失败 HTTP ${resp.code}: ${raw.take(160)}")
                                return@withContext false
                            }
                        }
                    }
                } catch (t: Throwable) {
                    updateDetail("图片发送异常：${t.message ?: t::class.java.simpleName}")
                    return@withContext false
                }
            }
            updateDetail("图片发送失败：重试 ${round - 1} 次仍未成功（群里机器人可能没有主动消息权限）")
            false
        }

    /** 群里不允许发链接：把 http(s) 地址整体换成「（链接）」占位。 */
    private fun stripUrls(text: String): String =
        text.replace(Regex("https?://\\S+"), "（链接）")
            .replace(Regex("www\\.\\S+"), "（链接）")

    // ------------------------------------------------------------------ 群管理

    /** 群管理接口需要的 (token, apiBase, appId)。 */
    private suspend fun adminAuth(): Triple<String, String, String>? = withContext(Dispatchers.IO) {
        runCatching { Triple(ensureToken(), apiBase, appId) }.getOrNull()
    }

    suspend fun groupInfo(group: String): QqGroupAdmin.AdminResult =
        withContext(Dispatchers.IO) {
            val a = adminAuth() ?: return@withContext QqGroupAdmin.AdminResult(false, "还没连接成功，先点「测试连接」")
            QqGroupAdmin.groupInfo(http, a.second, a.first, a.third, group).also { trace("群信息 ${group.take(8)}… ${if (it.ok) "OK" else it.message.take(60)}") }
        }

    suspend fun groupMembers(group: String, cursor: String = ""): QqGroupAdmin.AdminResult =
        withContext(Dispatchers.IO) {
            val a = adminAuth() ?: return@withContext QqGroupAdmin.AdminResult(false, "还没连接成功，先点「测试连接」")
            QqGroupAdmin.members(http, a.second, a.first, a.third, group, cursor)
        }

    suspend fun kickMembers(group: String, openIds: List<String>): QqGroupAdmin.AdminResult =
        withContext(Dispatchers.IO) {
            val a = adminAuth() ?: return@withContext QqGroupAdmin.AdminResult(false, "还没连接成功，先点「测试连接」")
            QqGroupAdmin.kick(http, a.second, a.first, a.third, group, openIds).also {
                trace("踢人 ${openIds.size} 个：${if (it.ok) "OK" else it.message.take(60)}")
                logResult("踢人", it)
            }
        }

    suspend fun muteMember(group: String, openId: String, seconds: Long): QqGroupAdmin.AdminResult =
        withContext(Dispatchers.IO) {
            val a = adminAuth() ?: return@withContext QqGroupAdmin.AdminResult(false, "还没连接成功，先点「测试连接」")
            QqGroupAdmin.mute(http, a.second, a.first, a.third, group, openId, seconds).also {
                trace("禁言 ${openId.take(8)}… ${seconds}s：${if (it.ok) "OK" else it.message.take(60)}")
                logResult("禁言", it)
            }
        }

    suspend fun unmuteMember(group: String, openId: String): QqGroupAdmin.AdminResult =
        withContext(Dispatchers.IO) {
            val a = adminAuth() ?: return@withContext QqGroupAdmin.AdminResult(false, "还没连接成功，先点「测试连接」")
            QqGroupAdmin.unmute(http, a.second, a.first, a.third, group, openId).also { logResult("解除禁言", it) }
        }

    suspend fun recallMessage(group: String, messageId: String): QqGroupAdmin.AdminResult =
        withContext(Dispatchers.IO) {
            val a = adminAuth() ?: return@withContext QqGroupAdmin.AdminResult(false, "还没连接成功，先点「测试连接」")
            QqGroupAdmin.recall(http, a.second, a.first, a.third, group, messageId).also { logResult("撤回", it) }
        }

    suspend fun setBlacklist(group: String, openId: String, add: Boolean): QqGroupAdmin.AdminResult =
        withContext(Dispatchers.IO) {
            val a = adminAuth() ?: return@withContext QqGroupAdmin.AdminResult(false, "还没连接成功，先点「测试连接」")
            QqGroupAdmin.blacklist(http, a.second, a.first, a.third, group, openId, add).also {
                logResult(if (add) "拉黑" else "解除拉黑", it)
            }
        }

    private fun logResult(action: String, r: QqGroupAdmin.AdminResult) {
        updateDetail("$action：${if (r.ok) "成功" else r.message.take(80)}")
        trace("$action → ${if (r.ok) "成功" else r.message.take(60)}")
    }

    /**
     * 供界面上的「测试连接」按钮调用：校验 AppID/Secret 能不能换到 token，以及网关能不能取到。
     * 不依赖平台是否已启动。
     */
    suspend fun verify(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        try {
            val token = ensureToken()
            val gateway = fetchGateway(token)
            val host = gateway.substringAfter("://").substringBefore("/")
            _state.value = _state.value.copy(detail = "鉴权通过 · 网关 $host")
            true to "鉴权通过，网关：$gateway"
        } catch (t: Throwable) {
            val msg = t.message ?: t.toString()
            _state.value = _state.value.copy(detail = msg)
            false to msg
        }
    }

    /** "qq:c2c:{openid}" → users, "qq:group:{gid}" → groups。 */
    private fun parseTarget(conversationId: String): Pair<String, String>? = when {
        conversationId.startsWith("qq:c2c:") -> "users" to conversationId.removePrefix("qq:c2c:")
        conversationId.startsWith("qq:group:") -> "groups" to conversationId.removePrefix("qq:group:")
        else -> null
    }

    // ------------------------------------------------------------------ token / 网关

    /** 取（并缓存）access token，过期前 60 秒刷新。 */
    private fun ensureToken(): String {
        val now = System.currentTimeMillis()
        synchronized(tokenLock) {
            if (accessToken.isNotEmpty() && now < tokenExpireAt - 60_000L) return accessToken
        }
        val body = JSONObject()
            .put("appId", appId)
            .put("clientSecret", appSecret)
        val errors = StringBuilder()
        for (host in TOKEN_HOSTS) {
            val got = runCatching {
                val req = Request.Builder()
                    .url(host)
                    .post(body.toString().toRequestBody(JSON_MEDIA))
                    .build()
                http.newCall(req).execute().use { resp ->
                    val text = resp.body.string()
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("HTTP ${resp.code}: ${text.take(200)}")
                    }
                    val json = JSONObject(text)
                    val code = json.optInt("code", 0)
                    val token = json.optString("access_token")
                    if (code != 0 || token.isEmpty()) {
                        throw IllegalStateException(
                            "code=$code ${json.optString("message")} ${if (token.isEmpty()) "（无 access_token）" else ""}".trim()
                        )
                    }
                    val expiresIn = json.optString("expires_in", "7200").toLongOrNull() ?: 7200L
                    synchronized(tokenLock) {
                        accessToken = token
                        tokenExpireAt = System.currentTimeMillis() + expiresIn * 1000L
                    }
                    token
                }
            }.getOrElse { t ->
                errors.append("${host.substringAfter("//").substringBefore("/")} → ${t.message}；")
                ""
            }
            if (got.isNotEmpty()) return got
        }
        throw IllegalStateException("获取 token 失败（${if (sandbox) "沙箱" else "正式"}）：$errors")
    }

    private fun invalidateToken() {
        synchronized(tokenLock) {
            accessToken = ""
            tokenExpireAt = 0L
        }
        resolvedBase = ""
    }

    /** 候选 API 根：开沙箱时先沙箱后正式；不开时只正式。 */
    private fun candidateBases(): List<String> =
        if (sandbox) listOf(SANDBOX_BASE, PROD_BASE) else listOf(PROD_BASE)

    /**
     * 实测并锁定 API 根：哪个候选能取到 WebSocket 网关地址就认哪个，
     * 并记下「沙箱连不上，已回退正式」这种事实，诊断面板里能直接看到。
     */
    private fun resolveBase(token: String): String {
        val cached = resolvedBase
        if (cached.isNotEmpty()) return cached
        val errors = StringBuilder()
        for (base in candidateBases()) {
            val gateway = runCatching { gatewayAt(base, token) }.getOrElse { t ->
                errors.append("$base → ${t.message}；")
                ""
            }
            if (gateway.isBlank()) continue
            resolvedBase = base
            if (sandbox && base != SANDBOX_BASE) {
                updateDetail("沙箱主机连不上，已回退正式环境（$base）")
            }
            return base
        }
        throw IllegalStateException("网关不可达：$errors")
    }

    /** 取 WebSocket 网关地址。 */
    private fun fetchGateway(token: String): String = gatewayAt(resolveBase(token), token)

    private fun gatewayAt(base: String, token: String): String {
        val req = Request.Builder()
            .url("$base/gateway")
            .header("Authorization", "QQBot $token")
            .header("X-Union-Appid", appId)
            .get()
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body.string()
            if (!resp.isSuccessful) {
                throw IllegalStateException("获取网关失败 HTTP ${resp.code}: ${text.take(200)}")
            }
            val url = JSONObject(text).optString("url")
            if (url.isEmpty()) throw IllegalStateException("获取网关失败：响应无 url")
            return url
        }
    }

    private fun updateDetail(detail: String) {
        // 失败信息单独留一份，诊断面板里要能看到「上一次到底为什么没发出去」
        if (detail.contains("失败") || detail.contains("异常") || detail.contains("拒绝")) {
            lastSendError = detail.take(200)
        }
        _state.value = _state.value.copy(detail = detail)
    }

    /**
     * 手动发一条测试消息：原样返回 HTTP 状态与响应体，方便判断是「没权限」还是「参数不对」。
     * conversationId 形如 `qq:group:<group_openid>` 或 `qq:c2c:<openid>`。
     */
    suspend fun testSend(conversationId: String, text: String): String = withContext(Dispatchers.IO) {
        val target = parseTarget(conversationId.trim())
            ?: return@withContext "会话 ID 格式不对，应该是 qq:group:xxx 或 qq:c2c:xxx"
        val [kind, id] = target
        try {
            val token = ensureToken()
            val ref = passive[conversationId.trim()]
            val body = JSONObject().apply {
                put("content", text)
                put("msg_type", 0)
                if (ref != null && ref.msgId.isNotBlank()) {
                    put("msg_id", ref.msgId)
                    put("msg_seq", ref.seq.incrementAndGet())
                } else {
                    put("msg_seq", (System.currentTimeMillis() % 100_000L).toInt() + 1)
                }
            }
            val req = Request.Builder()
                .url("$apiBase/v2/$kind/$id/messages")
                .header("Authorization", "QQBot $token")
                .header("X-Union-Appid", appId)
                .post(body.toString().toRequestBody(JSON_MEDIA))
                .build()
            http.newCall(req).execute().use { resp ->
                val raw = resp.body.string()
                val passiveNote = if (ref != null) "（带 msg_id 的被动回复）" else "（不含 msg_id，属主动消息）"
                "HTTP ${resp.code} $passiveNote\n$raw".trim()
            }
        } catch (t: Throwable) {
            "请求异常：${t::class.java.simpleName}: ${t.message}"
        }
    }

    private companion object {
        const val PROD_BASE = "https://api.sgroup.qq.com"
        const val SANDBOX_BASE = "https://sandbox.api.sgroup.qq.com"
        /** 取凭证的候选主站：老域名与新文档域名，谁先给出 token 就认谁。 */
        val TOKEN_HOSTS = listOf(
            "https://bots.qq.com/app/getAppAccessToken",
            "https://api.bot.qq.com/app/getAppAccessToken"
        )
        const val INTENTS = 33554432 // 群与 C2C 消息事件
        const val OP_DISPATCH = 0
        const val OP_HEARTBEAT = 1
        const val OP_IDENTIFY = 2
        const val OP_RECONNECT = 7
        const val OP_INVALID_SESSION = 9
        const val OP_HELLO = 10
        const val OP_HEARTBEAT_ACK = 11
        val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
