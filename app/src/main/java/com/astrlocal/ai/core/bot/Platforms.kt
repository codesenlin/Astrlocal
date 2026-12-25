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
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds

enum class Phase { OFF, STARTING, ONLINE, ERROR }

data class PlatformState(
    val phase: Phase = Phase.OFF,
    val detail: String = ""
)

/** A live connection to one messaging platform. */
interface BotPlatform {
    val config: PlatformConfig
    val state: StateFlow<PlatformState>
    fun start(scope: CoroutineScope)
    fun stop()
    suspend fun send(conversationId: String, text: String): Boolean

    /**
     * 带按钮发消息。
     *
     * 支持真按钮的平台（Telegram 的 inline keyboard）会画出来；不支持的（QQ、OneBot…）
     * 退化成正文 + 一行「回复「刷新」…」的提示。默认实现就是后者，平台自己按需要覆盖。
     */
    suspend fun sendWithButtons(conversationId: String, text: String, buttons: List<String>): Boolean {
        val hint = if (buttons.isEmpty()) "" else "\n\n" + buttons.joinToString("　") { "［$it］" } +
            "\n（直接回复「${buttons.first()}」即可）"
        return send(conversationId, text + hint)
    }

    /**
     * 发送一张图片/表情包（字节来自 StickerStore）。不支持的平台保持 false，
     * 调用方（BotCore）会退回文字。
     */
    suspend fun sendImage(conversationId: String, bytes: ByteArray, mime: String, caption: String = ""): Boolean = false

    /**
     * 把附件引用换成字节。默认只认 http(s) 直链；需要鉴权换地址的平台（Telegram）
     * 自己覆盖。返回 null 表示这张图拿不到（过期、太大、没权限）。
     */
    suspend fun fetchMedia(ref: String): ByteArray? = withContext(Dispatchers.IO) {
        runCatching {
            http.newCall(Request.Builder().url(ref).get().build()).execute().use { r ->
                if (!r.isSuccessful) return@use null
                val body = r.body
                if (body.contentLength() > MAX_MEDIA) return@use null
                body.bytes()
            }
        }.getOrNull()
    }
}

/** 单张图片上限 6 MB：再大既拖慢推理，也容易把内存打满。 */
internal const val MAX_MEDIA = 6 * 1024 * 1024L

/** 平台适配器共用的一个客户端，图片下载不额外新建连接池。 */
internal val http: OkHttpClient by lazy { sharedClient(readSeconds = 30) }

private val JSON = "application/json; charset=utf-8".toMediaType()

internal fun sharedClient(readSeconds: Long = 60): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(20, TimeUnit.SECONDS)
    .readTimeout(readSeconds, TimeUnit.SECONDS)
    .writeTimeout(30, TimeUnit.SECONDS)
    .retryOnConnectionFailure(true)
    .build()

/** ------------------------------------------------------------------ Telegram */

class TelegramPlatform(
    override val config: PlatformConfig,
    private val http: OkHttpClient,
    private val onMessage: suspend (BotMessage) -> Unit
) : BotPlatform {

    private val _state = MutableStateFlow(PlatformState())
    override val state: StateFlow<PlatformState> = _state.asStateFlow()

    private var job: Job? = null
    @Volatile private var running = false

    private val token: String get() = config.value("token")
    private val base: String get() = "https://api.telegram.org/bot$token"

    /**
     * Telegram 的 file_id 不是 URL：先 getFile 换 file_path，再从 /file/bot<token>/<path> 下载。
     * 文件链接里带 token，所以只能在本进程里拼，不能外传。
     */
    override suspend fun fetchMedia(ref: String): ByteArray? = withContext(Dispatchers.IO) {
        runCatching {
            val fileId = ref.removePrefix("tg:")
            val info = http.newCall(Request.Builder().url("$base/getFile?file_id=$fileId").build())
                .execute().use { r -> if (r.isSuccessful) r.body.string() else null }
            val path = info?.let { JSONObject(it).optJSONObject("result")?.optString("file_path") }.orEmpty()
            if (path.isBlank()) return@runCatching null
            http.newCall(Request.Builder().url("https://api.telegram.org/file/bot$token/$path").build())
                .execute().use { r ->
                    if (!r.isSuccessful) return@use null
                    val b = r.body
                    if (b.contentLength() > MAX_MEDIA) return@use null
                    b.bytes()
                }
        }.getOrNull()
    }

    override fun start(scope: CoroutineScope) {
        if (running) return
        if (token.isBlank()) {
            _state.value = PlatformState(Phase.ERROR, "缺少 Bot Token")
            return
        }
        running = true
        _state.value = PlatformState(Phase.STARTING, "连接中")
        job = scope.launch(Dispatchers.IO) {
            var offset = 0L
            var failures = 0
            while (running && isActive) {
                try {
                    val url = "$base/getUpdates?timeout=25&offset=$offset&allowed_updates=%5B%22message%22,%22callback_query%22%5D"
                    http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                        val body = resp.body.string()
                        if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code} $body")
                        val root = JSONObject(body)
                        if (!root.optBoolean("ok")) throw IllegalStateException(root.optString("description"))
                        val me = root.optJSONObject("result")
                        _state.value = PlatformState(Phase.ONLINE, "长轮询中")
                        failures = 0
                        val arr = root.optJSONArray("result") ?: return@use
                        for (i in 0 until arr.length()) {
                            val upd = arr.optJSONObject(i) ?: continue
                            offset = maxOf(offset, upd.optLong("update_id") + 1)
                            // 点了 inline 按钮：把按钮文字当成用户发的一条消息
                            val cb = upd.optJSONObject("callback_query")
                            if (cb != null) {
                                val data = cb.optString("data").removePrefix("btn:")
                                val cbChat = cb.optJSONObject("message")?.optJSONObject("chat")
                                val cbUser = cb.optJSONObject("from")
                                val cbId = cb.optString("id")
                                val chatId = cbChat?.optLong("id")?.toString().orEmpty()
                                if (data.isNotBlank() && chatId.isNotBlank()) {
                                    runCatching {
                                        http.newCall(
                                            Request.Builder()
                                                .url("$base/answerCallbackQuery?callback_query_id=$cbId")
                                                .post("{}".toRequestBody(JSON))
                                                .build()
                                        ).execute().use { }
                                    }
                                    onMessage(
                                        BotMessage(
                                            platformId = config.id,
                                            platformName = config.display,
                                            conversationId = chatId,
                                            conversationName = cbChat?.optString("title").orEmpty().ifBlank { chatId },
                                            userId = cbUser?.optLong("id")?.toString().orEmpty(),
                                            userName = cbUser?.optString("first_name").orEmpty().ifBlank { "用户" },
                                            text = data,
                                            isGroup = cbChat?.optString("type").let { it == "group" || it == "supergroup" }
                                        )
                                    )
                                }
                                continue
                            }
                            val msg = upd.optJSONObject("message") ?: upd.optJSONObject("edited_message") ?: continue
                            val text = msg.optString("text").ifBlank { msg.optString("caption") }
                            val photos = msg.optJSONArray("photo")
                            val sticker = msg.optJSONObject("sticker")
                            val doc = msg.optJSONObject("document")
                            // 只有文字的消息照旧；带图/表情的即使没文字也要进来，否则机器人「看不见」
                            if (text.isBlank() && photos == null && sticker == null && doc == null) continue
                            val chat = msg.optJSONObject("chat") ?: continue
                            val from = msg.optJSONObject("from")
                            val type = chat.optString("type")
                            val isGroup = type == "group" || type == "supergroup"
                            val convId = chat.optLong("id").toString()
                            val convName = chat.optString("title").ifBlank {
                                chat.optString("username").ifBlank { chat.optString("first_name") }
                            }
                            val atts = ArrayList<BotAttachment>()
                            // photo 是同一张图的多档尺寸，最后一档最大
                            if (photos != null && photos.length() > 0) {
                                val best = photos.optJSONObject(photos.length() - 1)
                                best?.optString("file_id")?.takeIf { it.isNotBlank() }?.let {
                                    atts.add(BotAttachment(url = "tg:$it", mime = "image/jpeg", kind = "image"))
                                }
                            }
                            sticker?.optString("file_id")?.takeIf { it.isNotBlank() }?.let {
                                atts.add(BotAttachment(url = "tg:$it", mime = "image/webp", kind = "sticker"))
                            }
                            val docMime = doc?.optString("mime_type").orEmpty()
                            if (doc != null && docMime.startsWith("image/")) {
                                doc.optString("file_id").takeIf { it.isNotBlank() }?.let {
                                    atts.add(BotAttachment(url = "tg:$it", mime = docMime, kind = "image", name = doc.optString("file_name")))
                                }
                            }
                            onMessage(
                                BotMessage(
                                    platformId = config.id,
                                    platformName = config.display,
                                    conversationId = convId,
                                    conversationName = convName.ifBlank { convId },
                                    userId = from?.optLong("id")?.toString().orEmpty(),
                                    userName = from?.optString("first_name").orEmpty().ifBlank { "用户" },
                                    text = text,
                                    isGroup = isGroup,
                                    attachments = atts
                                )
                            )
                        }
                    }
                } catch (t: Throwable) {
                    if (!running) break
                    failures++
                    _state.value = PlatformState(
                        Phase.ERROR,
                        t.message?.take(120) ?: "连接失败"
                    )
                    delay(minOf(30_000L, 2_000L * failures).milliseconds)
                    if (failures > 6) {
                        _state.value = PlatformState(Phase.ERROR, "多次失败，已暂停")
                        break
                    }
                }
            }
            _state.value = PlatformState(Phase.OFF, if (failures > 0) "已停止" else "")
        }
    }

    override fun stop() {
        running = false
        job?.cancel()
        _state.value = PlatformState(Phase.OFF)
    }

    override suspend fun send(conversationId: String, text: String): Boolean {
        if (token.isBlank()) return false
        val payload = JSONObject().put("chat_id", conversationId).put("text", text.take(4000))
        return post("$base/sendMessage", payload.toString())
    }

    /** Telegram 支持真按钮：一行一个 inline keyboard，点一下就是回一条同名消息。 */
    override suspend fun sendWithButtons(conversationId: String, text: String, buttons: List<String>): Boolean {
        if (token.isBlank()) return false
        val payload = JSONObject()
            .put("chat_id", conversationId)
            .put("text", text.take(4000))
            .put(
                "reply_markup",
                JSONObject().put(
                    "inline_keyboard",
                    JSONArray().apply {
                        buttons.forEach { label ->
                            put(
                                JSONArray().put(
                                    JSONObject().put("text", label).put("callback_data", "btn:$label")
                                )
                            )
                        }
                    }
                )
            )
        return post("$base/sendMessage", payload.toString())
    }

    /**
     * 发图片/表情包：webp 走 sendSticker，gif 走 sendAnimation，其余走 sendPhoto；
     * 主方法失败（太大、格式不认）时退回 sendDocument，聊天里仍能点开看。
     */
    override suspend fun sendImage(conversationId: String, bytes: ByteArray, mime: String, caption: String): Boolean {
        if (token.isBlank() || bytes.isEmpty()) return false
        val ext = when {
            mime.contains("webp") -> "webp"
            mime.contains("gif") -> "gif"
            mime.contains("jpeg") || mime.contains("jpg") -> "jpg"
            else -> "png"
        }
        val mediaType = when (ext) {
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "jpg" -> "image/jpeg"
            else -> "image/png"
        }.toMediaType()
        val upload = bytes.toRequestBody(mediaType)
        val cap = caption.trim().take(1024)

        fun multipart(field: String, filename: String, withCaption: Boolean): MultipartBody {
            val b = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("chat_id", conversationId)
                .addFormDataPart(field, filename, upload)
            if (withCaption && cap.isNotEmpty()) b.addFormDataPart("caption", cap)
            return b.build()
        }

        suspend fun attempt(method: String, field: String, filename: String, withCaption: Boolean): Boolean =
            runCatching {
                http.newCall(
                    Request.Builder().url("$base/$method")
                        .post(multipart(field, filename, withCaption)).build()
                ).execute().use { r ->
                    r.isSuccessful && runCatching {
                        JSONObject(r.body?.string().orEmpty()).optBoolean("ok", false)
                    }.getOrDefault(false)
                }
            }.getOrDefault(false)

        val primary = when (ext) {
            "webp" -> attempt("sendSticker", "sticker", "sticker.webp", false)
            "gif" -> attempt("sendAnimation", "animation", "anim.gif", true)
            else -> attempt("sendPhoto", "photo", "photo.$ext", true)
        }
        if (primary) return true
        return attempt("sendDocument", "document", "sticker.$ext", true)
    }

    private fun post(url: String, body: String): Boolean = runCatching {
        http.newCall(
            Request.Builder().url(url).post(body.toRequestBody(JSON)).build()
        ).execute().use { it.isSuccessful }
    }.getOrDefault(false)
}

/** ------------------------------------------------------------------ Discord */

class DiscordPlatform(
    override val config: PlatformConfig,
    private val http: OkHttpClient,
    private val onMessage: suspend (BotMessage) -> Unit
) : BotPlatform {

    private val _state = MutableStateFlow(PlatformState())
    override val state: StateFlow<PlatformState> = _state.asStateFlow()

    private var socket: WebSocket? = null
    private var heartbeat: Job? = null
    private var scopeRef: CoroutineScope? = null
    @Volatile private var running = false

    private val token: String get() = config.value("token")

    override fun start(scope: CoroutineScope) {
        if (running) return
        if (token.isBlank()) {
            _state.value = PlatformState(Phase.ERROR, "缺少 Bot Token")
            return
        }
        running = true
        scopeRef = scope
        connect(scope)
    }

    private fun connect(scope: CoroutineScope) {
        _state.value = PlatformState(Phase.STARTING, "握手")
        val req = Request.Builder().url("wss://gateway.discord.gg/?v=10&encoding=json").build()
        socket = http.newWebSocket(req, object : WebSocketListener() {

            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching {
                    val root = JSONObject(text)
                    when (root.optInt("op")) {
                        10 -> {
                            val interval = root.optJSONObject("d")?.optLong("heartbeat_interval") ?: 41_250L
                            heartbeat?.cancel()
                            heartbeat = scope.launch(Dispatchers.IO) {
                                while (running) {
                                    delay(interval.milliseconds)
                                    webSocket.send(JSONObject().put("op", 1).put("d", System.currentTimeMillis()).toString())
                                }
                            }
                            val identify = JSONObject().apply {
                                put("op", 2)
                                put(
                                    "d", JSONObject()
                                        .put("token", token)
                                        .put(
                                            "intents", 1 or 512 or 4096 or 32768
                                        )
                                        .put(
                                            "properties", JSONObject()
                                                .put("os", "android").put("browser", "AstrLocal")
                                                .put("device", "AstrLocal")
                                        )
                                )
                            }
                            webSocket.send(identify.toString())
                        }

                        0 -> {
                            val t = root.optString("t")
                            if (t == "READY") {
                                val user = root.optJSONObject("d")?.optJSONObject("user")
                                _state.value = PlatformState(Phase.ONLINE, "@${user?.optString("username").orEmpty()}")
                            }
                            if (t == "MESSAGE_CREATE") {
                                val d = root.optJSONObject("d") ?: return@runCatching
                                val author = d.optJSONObject("author") ?: return@runCatching
                                if (author.optBoolean("bot")) return@runCatching
                                val content = d.optString("content").trim()
                                if (content.isBlank()) return@runCatching
                                val channel = d.optString("channel_id")
                                val isGroup = !d.isNull("guild_id") && d.optString("guild_id").isNotBlank()
                                scope.launch(Dispatchers.IO) {
                                    onMessage(
                                        BotMessage(
                                            platformId = config.id,
                                            platformName = config.display,
                                            conversationId = channel,
                                            conversationName = if (isGroup) "频道 $channel" else "私信 $channel",
                                            userId = author.optString("id"),
                                            userName = author.optString("username"),
                                            text = content,
                                            isGroup = isGroup
                                        )
                                    )
                                }
                            }
                        }

                        7 -> {
                            _state.value = PlatformState(Phase.STARTING, "重连")
                            webSocket.close(4000, "reconnect")
                            if (running) scope.launch { delay(3000.milliseconds); connect(scope) }
                        }

                        9 -> {
                            _state.value = PlatformState(Phase.ERROR, "会话失效，稍后重连")
                            if (running) scope.launch { delay(6000.milliseconds); connect(scope) }
                        }
                    }
                }.onFailure { _state.value = PlatformState(Phase.ERROR, it.message?.take(100) ?: "解析失败") }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!running) return
                _state.value = PlatformState(Phase.ERROR, t.message?.take(100) ?: "连接断开")
                scope.launch { delay(5000.milliseconds); if (running) connect(scope) }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (running) _state.value = PlatformState(Phase.OFF, "已断开 ($code)")
            }
        })
    }

    override fun stop() {
        running = false
        heartbeat?.cancel()
        runCatching { socket?.close(1000, "bye") }
        socket = null
        _state.value = PlatformState(Phase.OFF)
    }

    override suspend fun send(conversationId: String, text: String): Boolean {
        if (token.isBlank()) return false
        val payload = JSONObject().put("content", text.take(1900))
        val req = Request.Builder()
            .url("https://discord.com/api/v10/channels/$conversationId/messages")
            .header("Authorization", "Bot $token")
            .post(payload.toString().toRequestBody(JSON))
            .build()
        return runCatching { http.newCall(req).execute().use { it.isSuccessful } }.getOrDefault(false)
    }
}

/** ------------------------------------------------------------------ OneBot / QQ (push only)
 *  Incoming events arrive through the shared HTTP endpoint owned by BotCore; this class is the
 *  outbound side plus the health probe.
 */
class OneBotPlatform(
    override val config: PlatformConfig,
    private val http: OkHttpClient
) : BotPlatform {

    private val _state = MutableStateFlow(PlatformState())
    override val state: StateFlow<PlatformState> = _state.asStateFlow()

    private val apiBase: String get() = config.value("apiBase").trimEnd('/')
    private val token: String get() = config.value("token")

    override fun start(scope: CoroutineScope) {
        if (apiBase.isBlank()) {
            _state.value = PlatformState(Phase.ERROR, "缺少 HTTP API 地址")
            return
        }
        _state.value = PlatformState(Phase.STARTING, "探测")
        scope.launch(Dispatchers.IO) {
            val ok = runCatching {
                val req = Request.Builder().url("$apiBase/get_login_info")
                    .apply { if (token.isNotBlank()) header("Authorization", "Bearer $token") }
                    .build()
                http.newCall(req).execute().use { it.isSuccessful }
            }.getOrDefault(false)
            _state.value = if (ok) PlatformState(Phase.ONLINE, "已连接 $apiBase")
            else PlatformState(Phase.ERROR, "无法访问 $apiBase（上报地址仍可用）")
        }
    }

    override fun stop() {
        _state.value = PlatformState(Phase.OFF)
    }

    override suspend fun send(conversationId: String, text: String): Boolean {
        if (apiBase.isBlank()) return false
        val [type, id] = conversationId.split(':', limit = 2).let {
            (it.getOrNull(0) ?: "private") to (it.getOrNull(1) ?: conversationId)
        }
        val params = JSONObject().put("message", text.take(3000))
        if (type == "group") params.put("group_id", id.toLongOrNull() ?: id)
        else params.put("user_id", id.toLongOrNull() ?: id)
        params.put("message_type", type)
        val payload = JSONObject().put("action", "send_msg").put("params", params)
        val req = Request.Builder().url("$apiBase/send_msg")
            .apply { if (token.isNotBlank()) header("Authorization", "Bearer $token") }
            .post(payload.toString().toRequestBody(JSON))
            .build()
        return runCatching { http.newCall(req).execute().use { it.isSuccessful } }.getOrDefault(false)
    }
}

/** ------------------------------------------------------------------ Webhook (request/response) */

class WebhookPlatform(override val config: PlatformConfig) : BotPlatform {

    private val _state = MutableStateFlow(PlatformState())
    override val state: StateFlow<PlatformState> = _state.asStateFlow()

    override fun start(scope: CoroutineScope) {
        _state.value = PlatformState(Phase.ONLINE, "等待 HTTP 请求")
    }

    override fun stop() {
        _state.value = PlatformState(Phase.OFF)
    }

    override suspend fun send(conversationId: String, text: String): Boolean = true
}
