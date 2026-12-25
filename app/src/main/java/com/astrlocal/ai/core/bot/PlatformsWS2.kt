package com.astrlocal.ai.core.bot

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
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
import kotlin.time.Duration.Companion.milliseconds

/**
 * Platform adapters, second wave: KOOK (开黑啦), Satori, Misskey.
 *
 * All three follow the same lifecycle contract as the adapters in Platforms.kt:
 *  - [BotPlatform.start] only validates config and returns immediately; the socket / poll loop
 *    lives in a coroutine on [Dispatchers.IO].
 *  - A dropped connection is retried after 3 s; six consecutive failures park the platform in
 *    [Phase.ERROR] instead of spinning forever.
 *  - [BotPlatform.stop] is idempotent and safe to call twice.
 *  - Exceptions never escape: they are folded into [PlatformState.detail].
 */

private val WS2_JSON = "application/json; charset=utf-8".toMediaType()

private const val RECONNECT_MS = 3_000L
private const val MAX_FAILURES = 6

/**
 * Android's org.json turns a JSON null into the literal string "null" for `optString`;
 * every text field goes through here so that never reaches a BotMessage.
 */
private fun JSONObject.str(key: String): String {
    val v = optString(key)
    return if (v == "null") "" else v.trim()
}

/** Run a suspend inbound handler on the shared scope without letting it kill the reader. */
private fun dispatchSafely(
    scope: CoroutineScope?,
    state: MutableStateFlow<PlatformState>,
    sink: suspend (BotMessage) -> Unit,
    msg: BotMessage
) {
    val host = scope ?: return
    host.launch(Dispatchers.IO) {
        try {
            sink(msg)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            state.value = PlatformState(state.value.phase, "处理消息失败：${t.message?.take(120).orEmpty()}")
        }
    }
}

/** ------------------------------------------------------------------ KOOK */

/**
 * KOOK has a small binary-ish envelope: `s` is the signal (0 hello / 1 event / 3 pong / 5 reconnect /
 * 6 resume), `sn` is the sequence number that the 30 s heartbeat has to echo back.
 */
class KookPlatform(
    override val config: PlatformConfig,
    private val http: OkHttpClient,
    private val onMessage: suspend (BotMessage) -> Unit
) : BotPlatform {

    private val _state = MutableStateFlow(PlatformState())
    override val state: StateFlow<PlatformState> = _state.asStateFlow()

    private var job: Job? = null
    private var heartbeat: Job? = null
    private var scopeRef: CoroutineScope? = null

    @Volatile private var running = false
    @Volatile private var generation = 0
    @Volatile private var socket: WebSocket? = null
    @Volatile private var lastSn = 0L

    /** 本次连接握手是否成功 / 是否真的跑起来过，用来区分「连不上」和「连上后掉线」。 */
    @Volatile private var sessionOpened = false
    @Volatile private var sessionAlive = false

    private val token: String get() = config.value("token")

    private val apiBase: String
        get() {
            val raw = config.value("apiBase").ifBlank { "https://www.kookapp.cn" }
            return raw.trimEnd('/').removeSuffix("/api/v3").trimEnd('/')
        }

    override fun start(scope: CoroutineScope) {
        if (running) return
        if (token.isBlank()) {
            _state.value = PlatformState(Phase.ERROR, "缺少 token")
            return
        }
        running = true
        scopeRef = scope
        val gen = ++generation
        _state.value = PlatformState(Phase.STARTING, "获取网关")
        job?.cancel()
        job = scope.launch(Dispatchers.IO) {
            var failures = 0
            try {
                while (running && isActive) {
                    var reachedOnline = false
                    try {
                        reachedOnline = session()
                    } catch (c: CancellationException) {
                        throw c
                    } catch (t: Throwable) {
                        if (!running || gen != generation) break
                        _state.value = PlatformState(Phase.ERROR, t.message?.take(120) ?: "连接失败")
                    }
                    if (!running || !isActive || gen != generation) break

                    if (reachedOnline) failures = 0 else failures++
                    if (failures >= MAX_FAILURES) {
                        _state.value = PlatformState(Phase.ERROR, "连续失败 $failures 次，已停止")
                        running = false
                        break
                    }

                    delay(RECONNECT_MS.milliseconds)
                    if (!running || !isActive || gen != generation) break
                    _state.value = PlatformState(Phase.STARTING, "重连中")
                }
            } finally {
                if (gen == generation && running) {
                    running = false
                    _state.value = PlatformState(Phase.OFF)
                }
            }
        }
    }

    /**
     * One gateway lookup + one WebSocket lifetime. Returns `true` when the connection was healthy
     * (handshake went through and either carried traffic or lived at least five seconds), so a
     * long working session that later drops does not count towards [MAX_FAILURES].
     */
    private suspend fun session(): Boolean {
        lastSn = 0L
        val startedAt = System.currentTimeMillis()
        sessionOpened = false
        sessionAlive = false
        val url = gatewayUrl()
        val closed = CompletableDeferred<Unit>()

        val listener = object : WebSocketListener() {

            override fun onOpen(webSocket: WebSocket, response: Response) {
                sessionOpened = true
                _state.value = PlatformState(Phase.STARTING, "等待 HELLO")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                sessionAlive = true
                try {
                    handleFrame(webSocket, text)
                } catch (t: Throwable) {
                    _state.value = PlatformState(Phase.ERROR, "解析失败：${t.message?.take(80).orEmpty()}")
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (running) {
                    _state.value = PlatformState(Phase.ERROR, t.message?.take(120) ?: "连接断开")
                }
                closed.complete(Unit)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                closed.complete(Unit)
            }
        }

        val ws = http.newWebSocket(Request.Builder().url(url).build(), listener)
        socket = ws

        heartbeat = scopeRef?.launch(Dispatchers.IO) {
            while (isActive) {
                delay(30_000.milliseconds)
                if (socket !== ws) break
                val ok = ws.send(JSONObject().put("s", 2).put("sn", lastSn).toString())
                if (!ok) break
            }
        }

        try {
            closed.await()
        } finally {
            heartbeat?.cancel()
            heartbeat = null
            if (socket === ws) socket = null
        }
        return sessionOpened && (sessionAlive || System.currentTimeMillis() - startedAt >= 5_000L)
    }

    private suspend fun gatewayUrl(): String = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("$apiBase/api/v3/gateway/index?compress=0")
            .header("Authorization", "Bot $token")
            .get()
            .build()
        http.newCall(req).execute().use { resp ->
            val body = resp.body.string()
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            val root = JSONObject(body)
            if (root.optInt("code", 0) != 0) {
                throw IllegalStateException(root.str("message").ifBlank { "获取网关失败" })
            }
            val url = root.optJSONObject("data")?.str("url").orEmpty()
            if (url.isBlank()) throw IllegalStateException("网关地址为空")
            url
        }
    }

    private fun handleFrame(webSocket: WebSocket, text: String) {
        val root = JSONObject(text)
        when (val signal = root.optInt("s", -1)) {
            0 -> {
                lastSn = root.optLong("sn", 0L)
                _state.value = PlatformState(Phase.ONLINE, "已连接")
            }

            1 -> {
                lastSn = root.optLong("sn", lastSn)
                root.optJSONObject("d")?.let { handleEvent(it) }
            }

            3 -> lastSn = root.optLong("d", lastSn)

            5, 6 -> {
                _state.value = PlatformState(Phase.STARTING, if (signal == 5) "服务端要求重连" else "恢复会话")
                webSocket.close(4001, "reconnect")
            }

            else -> Unit
        }
    }

    private fun handleEvent(d: JSONObject) {
        // 1 = text message, 255 = system event, everything else is noise for a chat bot.
        if (d.optInt("type", -1) != 1) return

        val extra = d.optJSONObject("extra")
        val author = d.optJSONObject("author") ?: extra?.optJSONObject("author")
        if (author?.optBoolean("bot") == true) return

        val content = d.str("content")
        if (content.isBlank()) return

        val authorId = d.str("author_id").ifBlank { author?.str("id").orEmpty() }
        if (authorId.isBlank()) return

        val isGroup = d.optInt("channel_type", 0) == 2
        val channel = d.str("target_id").ifBlank { extra?.str("chat_code").orEmpty() }
        if (isGroup && channel.isBlank()) return

        val conversationId = if (isGroup) "kook:channel:$channel" else "kook:dm:$authorId"
        val conversationName = "KOOK " + (if (isGroup) channel else authorId)
        val userName = author?.str("username").orEmpty().ifBlank { authorId }

        dispatchSafely(
            scopeRef, _state, onMessage,
            BotMessage(
                platformId = config.id,
                platformName = config.display,
                conversationId = conversationId,
                conversationName = conversationName,
                userId = authorId,
                userName = userName,
                text = content,
                isGroup = isGroup
            )
        )
    }

    override fun stop() {
        running = false
        heartbeat?.cancel()
        heartbeat = null
        job?.cancel()
        job = null
        runCatching { socket?.close(1000, "bye") }
        socket = null
        _state.value = PlatformState(Phase.OFF)
    }

    override suspend fun send(conversationId: String, text: String): Boolean {
        return token.isNotBlank() && try {
            val raw = conversationId.trim()
            val direct = raw.startsWith("kook:dm:")
            val target = when {
                raw.startsWith("kook:channel:") -> raw.removePrefix("kook:channel:")
                raw.startsWith("kook:dm:") -> raw.removePrefix("kook:dm:")
                else -> raw
            }.trim()
            if (target.isBlank()) {
                false
            } else {
                val payload = JSONObject()
                    .put("target_id", target)
                    .put("content", text.take(4000))
                    .put("type", 9)
                val path = if (direct) "/api/v3/direct-message/create" else "/api/v3/message/create"
                withContext(Dispatchers.IO) {
                    val req = Request.Builder()
                        .url(apiBase + path)
                        .header("Authorization", "Bot $token")
                        .post(payload.toString().toRequestBody(WS2_JSON))
                        .build()
                    http.newCall(req).execute().use { resp ->
                        val body = resp.body.string()
                        resp.isSuccessful && runCatching { JSONObject(body).optInt("code", 0) == 0 }.getOrDefault(false)
                    }
                }
            }
        } catch (t: Throwable) {
            _state.value = PlatformState(_state.value.phase, "发送失败：${t.message?.take(100).orEmpty()}")
            false
        }
    }
}

/** ------------------------------------------------------------------ Satori */

/**
 * Satori is a thin JSON event stream. One shape (`{type, body:{channel,user,message}}`) is sent by
 * most implementations; some wrap it in `{op:0, body:{...}}`, so both are accepted.
 */
class SatoriPlatform(
    override val config: PlatformConfig,
    private val http: OkHttpClient,
    private val onMessage: suspend (BotMessage) -> Unit
) : BotPlatform {

    private val _state = MutableStateFlow(PlatformState())
    override val state: StateFlow<PlatformState> = _state.asStateFlow()

    private var job: Job? = null
    private var heartbeat: Job? = null
    private var scopeRef: CoroutineScope? = null

    @Volatile private var running = false
    @Volatile private var generation = 0
    @Volatile private var socket: WebSocket? = null
    @Volatile private var lastEventAt = 0L

    /** 本次连接握手是否成功 / 是否真的跑起来过，用来区分「连不上」和「连上后掉线」。 */
    @Volatile private var sessionOpened = false
    @Volatile private var sessionAlive = false

    private val token: String get() = config.value("token")

    private fun apiBase(): String = config.value("apiBase").trim().trimEnd('/')

    override fun start(scope: CoroutineScope) {
        if (running) return
        if (apiBase().isBlank()) {
            _state.value = PlatformState(Phase.ERROR, "缺少 apiBase")
            return
        }
        running = true
        scopeRef = scope
        val gen = ++generation
        _state.value = PlatformState(Phase.STARTING, "连接中")
        job?.cancel()
        job = scope.launch(Dispatchers.IO) {
            var failures = 0
            try {
                while (running && isActive) {
                    var reachedOnline = false
                    try {
                        reachedOnline = session()
                    } catch (c: CancellationException) {
                        throw c
                    } catch (t: Throwable) {
                        if (!running || gen != generation) break
                        _state.value = PlatformState(Phase.ERROR, t.message?.take(120) ?: "连接失败")
                    }
                    if (!running || !isActive || gen != generation) break

                    if (reachedOnline) failures = 0 else failures++
                    if (failures >= MAX_FAILURES) {
                        _state.value = PlatformState(Phase.ERROR, "连续失败 $failures 次，已停止")
                        running = false
                        break
                    }

                    delay(RECONNECT_MS.milliseconds)
                    if (!running || !isActive || gen != generation) break
                    _state.value = PlatformState(Phase.STARTING, "重连中")
                }
            } finally {
                if (gen == generation && running) {
                    running = false
                    _state.value = PlatformState(Phase.OFF)
                }
            }
        }
    }

    private suspend fun session(): Boolean {
        val startedAt = System.currentTimeMillis()
        sessionOpened = false
        sessionAlive = false
        val url = wsUrl()
        val closed = CompletableDeferred<Unit>()
        lastEventAt = System.currentTimeMillis()

        val builder = Request.Builder().url(url)
        if (token.isNotBlank()) builder.header("Authorization", "Bearer $token")

        val listener = object : WebSocketListener() {

            override fun onOpen(webSocket: WebSocket, response: Response) {
                sessionOpened = true
                _state.value = PlatformState(Phase.STARTING, "已连接，等待事件")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                sessionAlive = true
                lastEventAt = System.currentTimeMillis()
                try {
                    handleFrame(webSocket, text)
                } catch (t: Throwable) {
                    _state.value = PlatformState(Phase.ERROR, "解析失败：${t.message?.take(80).orEmpty()}")
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (running) {
                    _state.value = PlatformState(Phase.ERROR, t.message?.take(120) ?: "连接断开")
                }
                closed.complete(Unit)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                closed.complete(Unit)
            }
        }

        val ws = http.newWebSocket(builder.build(), listener)
        socket = ws

        heartbeat = scopeRef?.launch(Dispatchers.IO) {
            while (isActive) {
                delay(10_000.milliseconds)
                if (socket !== ws) break
                ws.send("{\"op\":1}")
                if (System.currentTimeMillis() - lastEventAt > 60_000L) {
                    _state.value = PlatformState(Phase.ERROR, "60 秒无事件，重连")
                    ws.close(4002, "timeout")
                    break
                }
            }
        }

        try {
            closed.await()
        } finally {
            heartbeat?.cancel()
            heartbeat = null
            if (socket === ws) socket = null
        }
        return sessionOpened && (sessionAlive || System.currentTimeMillis() - startedAt >= 5_000L)
    }

    private fun wsUrl(): String {
        val base = apiBase()
        val ws = when {
            base.startsWith("wss://") -> base
            base.startsWith("ws://") -> base
            base.startsWith("https://") -> "wss://" + base.removePrefix("https://")
            base.startsWith("http://") -> "ws://" + base.removePrefix("http://")
            else -> "ws://$base"
        }.trimEnd('/')
        return if (ws.endsWith("/v1/events")) ws else "$ws/v1/events"
    }

    private fun handleFrame(webSocket: WebSocket, text: String) {
        if (_state.value.phase != Phase.ONLINE) {
            _state.value = PlatformState(Phase.ONLINE, "已连接")
        }
        val root = JSONObject(text)

        if (root.has("op")) {
            when (root.optInt("op", 0)) {
                1 -> {
                    webSocket.send("{\"op\":2}")
                    return
                }

                2 -> return
            }
        }

        val event = unwrapEvent(root) ?: return
        if (event.str("type") != "message-created") return

        val body = event.optJSONObject("body") ?: return
        val channel = body.optJSONObject("channel") ?: return
        val user = body.optJSONObject("user")
        val message = body.optJSONObject("message")

        val channelId = channel.str("id")
        if (channelId.isBlank()) return

        val content = messageText(message)
        if (content.isBlank()) return

        val isGroup = channel.optInt("type", 0) != 1
        val userId = user?.str("id").orEmpty()
        val userName = user?.str("name").orEmpty()
            .ifBlank { user?.str("nick").orEmpty() }
            .ifBlank { userId }
            .ifBlank { "用户" }

        dispatchSafely(
            scopeRef, _state, onMessage,
            BotMessage(
                platformId = config.id,
                platformName = config.display,
                conversationId = "satori:$channelId",
                conversationName = channelId,
                userId = userId,
                userName = userName,
                text = content,
                isGroup = isGroup
            )
        )
    }

    /** `{type, body}` at the top level, or `{op:0, body:{type, body}}` for spec-following servers. */
    private fun unwrapEvent(root: JSONObject): JSONObject? {
        if (root.str("type").isNotBlank() && root.optJSONObject("body") != null) return root
        val envelope = root.optJSONObject("body") ?: return null
        return if (envelope.str("type").isNotBlank()) envelope else null
    }

    private fun messageText(message: JSONObject?): String {
        if (message == null) return ""
        val direct = message.str("content")
        if (direct.isNotBlank()) return direct
        val elements = message.optJSONArray("elements") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until elements.length()) {
            val element = elements.optJSONObject(i) ?: continue
            if (element.str("type") != "text") continue
            val attrs = element.optJSONObject("attrs")
            sb.append(attrs?.str("text") ?: "")
        }
        return sb.toString().trim()
    }

    override fun stop() {
        running = false
        heartbeat?.cancel()
        heartbeat = null
        job?.cancel()
        job = null
        runCatching { socket?.close(1000, "bye") }
        socket = null
        _state.value = PlatformState(Phase.OFF)
    }

    override suspend fun send(conversationId: String, text: String): Boolean {
        return apiBase().isNotBlank() && try {
            val channel = conversationId.trim().removePrefix("satori:").trim()
            if (channel.isBlank()) {
                false
            } else {
                val payload = JSONObject().put("channel_id", channel).put("content", text.take(4000))
                withContext(Dispatchers.IO) {
                    val req = Request.Builder()
                        .url(apiBase() + "/v1/message.create")
                        .apply { if (token.isNotBlank()) header("Authorization", "Bearer $token") }
                        .post(payload.toString().toRequestBody(WS2_JSON))
                        .build()
                    http.newCall(req).execute().use { resp -> resp.isSuccessful }
                }
            }
        } catch (t: Throwable) {
            _state.value = PlatformState(_state.value.phase, "发送失败：${t.message?.take(100).orEmpty()}")
            false
        }
    }
}

/** ------------------------------------------------------------------ Misskey */

/**
 * Misskey has a WebSocket streaming API, but its shape changes between versions. Polling
 * `notes/mentions` every 15 s is boring and stable, so that is what this adapter does; note ids are
 * remembered so a note is answered exactly once.
 */
class MisskeyPlatform(
    override val config: PlatformConfig,
    private val http: OkHttpClient,
    private val onMessage: suspend (BotMessage) -> Unit
) : BotPlatform {

    private val _state = MutableStateFlow(PlatformState())
    override val state: StateFlow<PlatformState> = _state.asStateFlow()

    private var job: Job? = null
    private var scopeRef: CoroutineScope? = null

    @Volatile private var running = false
    @Volatile private var generation = 0
    @Volatile private var selfId = ""
    @Volatile private var lastPrune = 0L

    private val seen = ConcurrentHashMap<String, Long>()

    private val token: String get() = config.value("token")

    private fun hostBase(): String {
        var host = config.value("host").trim().trimEnd('/')
        if (host.isBlank()) return ""
        if (!host.startsWith("http://") && !host.startsWith("https://")) host = "https://$host"
        return host
    }

    override fun start(scope: CoroutineScope) {
        if (running) return
        if (hostBase().isBlank()) {
            _state.value = PlatformState(Phase.ERROR, "缺少 host")
            return
        }
        if (token.isBlank()) {
            _state.value = PlatformState(Phase.ERROR, "缺少 token")
            return
        }
        running = true
        scopeRef = scope
        val gen = ++generation
        _state.value = PlatformState(Phase.STARTING, "轮询中")
        job?.cancel()
        job = scope.launch(Dispatchers.IO) {
            var failures = 0
            var firstPoll = true
            try {
                while (running && isActive) {
                    try {
                        if (firstPoll) {
                            firstPoll = false
                            selfId = fetchSelfId()
                        }
                        val notes = pollMentions()
                        if (gen != generation) break
                        failures = 0
                        _state.value = PlatformState(Phase.ONLINE, "轮询 mentions · ${notes.size} 条")
                        notes.forEach { note -> handleNote(note) }
                    } catch (c: CancellationException) {
                        throw c
                    } catch (t: Throwable) {
                        if (!running || gen != generation) break
                        failures++
                        _state.value = PlatformState(Phase.ERROR, t.message?.take(120) ?: "轮询失败")
                        if (failures >= MAX_FAILURES) {
                            running = false
                            break
                        }
                        delay(RECONNECT_MS.milliseconds)
                        continue
                    }
                    if (!running || !isActive || gen != generation) break
                    delay(15_000.milliseconds)
                }
            } finally {
                if (gen == generation && running) {
                    running = false
                    _state.value = PlatformState(Phase.OFF)
                }
            }
        }
    }

    private suspend fun fetchSelfId(): String = withContext(Dispatchers.IO) {
        var id = ""
        try {
            val payload = JSONObject().put("i", token)
            val req = Request.Builder()
                .url(hostBase() + "/api/i")
                .post(payload.toString().toRequestBody(WS2_JSON))
                .build()
            http.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body.string()
                    id = runCatching { JSONObject(body).str("id") }.getOrDefault("")
                }
            }
        } catch (t: Throwable) {
            id = ""
        }
        id
    }

    private suspend fun pollMentions(): List<JSONObject> = withContext(Dispatchers.IO) {
        val payload = JSONObject().put("i", token).put("limit", 10)
        val req = Request.Builder()
            .url(hostBase() + "/api/notes/mentions")
            .post(payload.toString().toRequestBody(WS2_JSON))
            .build()
        http.newCall(req).execute().use { resp ->
            val body = resp.body.string()
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            if (body.trimStart().startsWith("{")) {
                val message = runCatching {
                    JSONObject(body).optJSONObject("error")?.str("message").orEmpty()
                }.getOrDefault("")
                throw IllegalStateException(message.ifBlank { "接口返回错误" })
            }
            val arr = JSONArray(body)
            val out = ArrayList<JSONObject>(arr.length())
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { out.add(it) }
            }
            out
        }
    }

    private fun markSeen(id: String): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastPrune > 60_000L) {
            lastPrune = now
            val stale = ArrayList<String>()
            for ([key, at] in seen) {
                if (now - at > 600_000L) stale.add(key)
            }
            if (stale.isNotEmpty()) seen.keys.removeAll(stale.toSet())
        }
        return seen.putIfAbsent(id, now) == null
    }

    private suspend fun handleNote(note: JSONObject) {
        val id = note.str("id")
        if (id.isBlank()) return

        val user = note.optJSONObject("user")
        val userId = user?.str("id").orEmpty()
        if (selfId.isNotBlank() && userId == selfId) return
        if (!markSeen(id)) return

        val text = note.str("text")
        if (text.isBlank()) return

        val userName = user?.str("username").orEmpty()
            .ifBlank { user?.str("name").orEmpty() }
            .ifBlank { userId }
            .ifBlank { "用户" }

        try {
            onMessage(
                BotMessage(
                    platformId = config.id,
                    platformName = config.display,
                    conversationId = "misskey:$id",
                    conversationName = userName,
                    userId = userId,
                    userName = userName,
                    text = text,
                    isGroup = false
                )
            )
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            _state.value = PlatformState(_state.value.phase, "处理消息失败：${t.message?.take(120).orEmpty()}")
        }
    }

    override fun stop() {
        running = false
        job?.cancel()
        job = null
        _state.value = PlatformState(Phase.OFF)
    }

    override suspend fun send(conversationId: String, text: String): Boolean {
        return !(hostBase().isBlank() || token.isBlank()) && try {
            val raw = conversationId.trim()
            val noteId = if (raw.startsWith("misskey:")) raw.removePrefix("misskey:") else raw
            val payload = JSONObject().put("i", token).put("text", text.take(3000))
            if (noteId.isNotBlank()) payload.put("replyId", noteId)
            withContext(Dispatchers.IO) {
                val req = Request.Builder()
                    .url(hostBase() + "/api/notes/create")
                    .post(payload.toString().toRequestBody(WS2_JSON))
                    .build()
                http.newCall(req).execute().use { resp ->
                    val body = resp.body.string()
                    if (!resp.isSuccessful) {
                        false
                    } else {
                        val obj = runCatching { JSONObject(body) }.getOrNull()
                        obj?.has("error") != true
                    }
                }
            }
        } catch (t: Throwable) {
            _state.value = PlatformState(_state.value.phase, "发送失败：${t.message?.take(100).orEmpty()}")
            false
        }
    }
}
