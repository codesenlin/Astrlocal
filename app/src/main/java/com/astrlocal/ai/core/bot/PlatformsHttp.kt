package com.astrlocal.ai.core.bot

import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * HTTP 回调式消息平台：飞书 / Slack / 钉钉 / 企业微信 / LINE / Mattermost。
 *
 * 和 Telegram、Discord 那种「主动连网」的平台相反，这里**不建立任何长连接**：
 * 外部平台把事件 POST 到手机上的 HTTP 入口，BotCore 取出原始 body 与 headers 交给
 * [HttpInboundPlatform.handle] 解析；解析出的 [BotMessage] 通过 [HttpInboundPlatform.bind]
 * 注册的挂起函数回到核心。回复则走各自的 REST / webhook。
 *
 * 典型接线（BotCore 侧）：
 * ```
 * val rt = LarkPlatform(cfg, http)
 * rt.bind { core.handleInbound(it) }
 * rt.start(scope)
 * // HTTP 入口里拿到 body/headers 后：
 * val reply: String? = rt.handle(body, headers)   // 可能返回 challenge
 * ```
 *
 * 注意：解析与派发是解耦的——[HttpInboundPlatform.handle] 只做解析并立刻返回，
 * 真正会阻塞好几秒的推理（[BotCore.handleInbound]）在后台协程里跑，这样飞书 / Slack
 * 要求的「3 秒内回 200」不会被模型拖死。
 */

// ---------------------------------------------------------------------------- 公共小工具

private val HTTP_JSON = "application/json; charset=utf-8".toMediaType()

/** 一次 HTTP 往返的结果；[ok] 只看状态码。 */
internal class HttpReply(val code: Int, val body: String) {
    val ok: Boolean get() = code in 200..299
    fun json(): JSONObject? = runCatching { JSONObject(body) }.getOrNull()
}

/**
 * 读字符串字段：缺失、JSON null、非字符串一律返回空串。
 * （Android 的 optString 在字段显式为 null 时会返回字面量 "null"，这里统一挡掉。）
 */
private fun JSONObject.optText(key: String): String =
    if (!has(key) || isNull(key)) "" else optString(key).trim()

/** header 名大小写不敏感（NanoHTTPD 会把键统一小写，LINE / Slack 的头是大小写混写）。 */
private fun Map<String, String>.headerOf(name: String): String =
    entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value.orEmpty()

/** 按字符数截断，留一个省略号。 */
private fun clipText(text: String, max: Int): String =
    if (text.length <= max) text else text.take(max - 1) + "…"

/** 按 UTF-8 字节数截断（企业微信 text 上限 2048 字节，中文一个字 3 字节）。 */
private fun clipUtf8(text: String, maxBytes: Int): String {
    if (text.toByteArray(Charsets.UTF_8).size <= maxBytes) return text
    var used = 0
    val out = StringBuilder()
    for (ch in text) {
        val size = when {
            ch.code < 0x80 -> 1
            ch.code < 0x800 -> 2
            else -> 3
        }
        if (used + size > maxBytes - 3) break
        used += size
        out.append(ch)
    }
    return out.append('…').toString()
}

/** 钉钉加签 / Slack 签名 / LINE 签名都用它。 */
private fun hmacSha256(secret: String, data: String): ByteArray? = runCatching {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
    mac.doFinal(data.toByteArray(Charsets.UTF_8))
}.getOrNull()

/** Base64 里的 + / = 在 query 里必须转义（只用于没有 HttpUrl 可用的兜底路径）。 */
private fun pctEncode(value: String): String =
    value.replace("+", "%2B").replace("/", "%2F").replace("=", "%3D")

// ---------------------------------------------------------------------------- 基类

/**
 * 所有 HTTP 回调平台的基础：BotCore 收到请求时调用 [handle]。
 *
 * 生命周期只有两态：start 后 ONLINE（detail = "等待回调"），stop 后 OFF。
 * 真正的「可用」取决于外部平台有没有把回调地址指过来。
 */
abstract class HttpInboundPlatform(
    override val config: PlatformConfig,
    protected val http: OkHttpClient
) : BotPlatform {

    private val _state = MutableStateFlow(PlatformState())
    override val state: StateFlow<PlatformState> = _state.asStateFlow()

    /** 收到消息时由 BotCore 绑定的处理器（通常是 core.handleInbound）。 */
    protected var notify: (suspend (BotMessage) -> Unit)? = null
        private set

    /** start() 之前 / 宿主 scope 被取消时的兜底 scope，保证回调不丢。 */
    private val ownScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var hostScope: CoroutineScope? = null

    /** 事件去重表（飞书、Slack 都会对超时的事件重推）。 */
    private val seenKeys = ConcurrentHashMap<String, Long>()

    /** 平台默认显示名：PlatformKind 里暂时没有这些平台，label 为空时用它兜底。 */
    protected open val defaultPlatformName: String get() = config.display

    /** BotCore 在 start() 前后调用：rt.bind { core.handleInbound(it) }。 */
    fun bind(onMessage: suspend (BotMessage) -> Unit) {
        notify = onMessage
    }

    /**
     * 解析一次 HTTP 回调。
     * @return 需要直接回给平台的内容（challenge 之类），没有就返回 null。
     */
    abstract suspend fun handle(body: String, headers: Map<String, String>): String?

    override fun start(scope: CoroutineScope) {
        hostScope = scope
        _state.value = PlatformState(Phase.ONLINE, "等待回调")
    }

    override fun stop() {
        _state.value = PlatformState(Phase.OFF)
    }

    /**
     * 把解析出的消息交给 bind 的处理器。
     * 异步执行：飞书、Slack 都要求回调 3 秒内返回，模型推理不能挡在 HTTP 线程上。
     */
    protected fun dispatch(vararg messages: BotMessage) {
        if (messages.isEmpty()) return
        val target = notify ?: return
        val scope = hostScope ?: ownScope
        for (msg in messages) {
            scope.launch(Dispatchers.IO) {
                runCatching { target(msg) }
            }
        }
    }

    protected fun newMessage(
        conversationId: String,
        conversationName: String,
        userId: String,
        userName: String,
        text: String,
        isGroup: Boolean
    ): BotMessage = BotMessage(
        platformId = config.id,
        platformName = config.label.ifBlank { defaultPlatformName },
        conversationId = conversationId,
        conversationName = conversationName.ifBlank { conversationId },
        userId = userId,
        userName = userName.ifBlank { "用户" },
        text = text,
        isGroup = isGroup
    )

    /** 同一个事件被平台重推时返回 false。 */
    protected fun firstSeen(key: String): Boolean {
        if (key.isBlank()) return true
        val now = System.currentTimeMillis()
        if (seenKeys.putIfAbsent(key, now) != null) return false
        if (seenKeys.size > 400) {
            val cutoff = now - TimeUnit.MINUTES.toMillis(10)
            for (k in seenKeys.keys.toList()) {
                if ((seenKeys[k] ?: 0L) < cutoff) seenKeys.remove(k)
            }
        }
        return true
    }

    /** 所有出站请求走这里：IO 调度 + 统一异常吞掉。 */
    internal suspend fun postJson(
        url: String,
        payload: String,
        headers: Map<String, String> = emptyMap()
    ): HttpReply? = withContext(Dispatchers.IO) {
        runCatching {
            val builder = Request.Builder().url(url).post(payload.toRequestBody(HTTP_JSON))
            for ([k, v] in headers) builder.header(k, v)
            http.newCall(builder.build()).execute().use { resp ->
                HttpReply(resp.code, resp.body.string())
            }
        }.getOrNull()
    }
}

// ---------------------------------------------------------------------------- 飞书

/**
 * 飞书自建应用（事件订阅 v2）。
 *
 * 能收：im.message.receive_v1 的文本消息（需要明文回调；配了 Encrypt Key 的加密回调不实现）。
 * 能发：im/v1/messages，tenant_access_token 缓存到过期前 60 秒。
 */
class LarkPlatform(config: PlatformConfig, http: OkHttpClient) : HttpInboundPlatform(config, http) {

    override val defaultPlatformName: String get() = "飞书"

    private val appId: String get() = config.value("appId")
    private val appSecret: String get() = config.value("appSecret")
    private val verificationToken: String get() = config.value("verificationToken")

    @Volatile private var cachedToken: String = ""
    @Volatile private var cachedUntil: Long = 0L

    override suspend fun handle(body: String, headers: Map<String, String>): String? {
        return try {
            val root = JSONObject(body)

            // 开了 Encrypt Key 的平台发来的是 {"encrypt":"..."}，本实现不解密。
            if (root.has("encrypt")) return null

            if (root.optText("type") == "url_verification") {
                if (verificationToken.isNotBlank() && root.optText("token") != verificationToken) return null
                val challenge = root.optText("challenge")
                return if (challenge.isBlank()) null
                else JSONObject().put("challenge", challenge).toString()
            }

            val head = root.optJSONObject("header") ?: return null
            if (head.optText("event_type") != "im.message.receive_v1") return null
            if (verificationToken.isNotBlank() && head.optText("token") != verificationToken) return null

            val event = root.optJSONObject("event") ?: return null
            val sender = event.optJSONObject("sender")
            // 机器人自己发的消息也会回流，直接丢掉，避免自问自答。
            if (sender?.optText("sender_type") == "app") return null

            val msg = event.optJSONObject("message") ?: return null
            if (msg.optText("message_type") != "text") return null

            val text = cleanText(msg.optText("content"))
            if (text.isBlank()) return null
            if (!firstSeen(head.optText("event_id"))) return null

            val chatId = msg.optText("chat_id")
            if (chatId.isBlank()) return null
            val chatType = msg.optText("chat_type")
            val openId = sender?.optJSONObject("sender_id")?.optText("open_id").orEmpty()

            dispatch(
                newMessage(
                    conversationId = "lark:$chatId",
                    conversationName = if (chatType == "p2p") "飞书私聊" else "飞书群聊 $chatId",
                    userId = openId,
                    userName = openId,
                    text = text,
                    isGroup = chatType != "p2p"
                )
            )
            null
        } catch (t: Throwable) {
            null
        }
    }

    override suspend fun send(conversationId: String, text: String): Boolean {
        return try {
            val chatId = conversationId.removePrefix("lark:").ifBlank { conversationId }
            if (chatId.isBlank() || text.isBlank()) return false
            val token = tenantToken() ?: return false
            val content = JSONObject().put("text", clipText(text, 4000)).toString()
            val payload = JSONObject()
                .put("receive_id", chatId)
                .put("msg_type", "text")
                .put("content", content)
            val reply = postJson(
                SEND_URL,
                payload.toString(),
                mapOf("Authorization" to "Bearer $token")
            ) ?: return false
            val json = reply.json()
            reply.ok && (json == null || json.optInt("code", 0) == 0)
        } catch (t: Throwable) {
            false
        }
    }

    /** event.message.content 是字符串化的 JSON：{"text":"@_user_1 你好"}。 */
    private fun cleanText(content: String): String {
        val raw = runCatching { JSONObject(content).optText("text") }.getOrNull().orEmpty()
        return raw.replace(MENTION, " ").replace("@_all", " ").trim()
    }

    private suspend fun tenantToken(): String? {
        val now = System.currentTimeMillis()
        val cached = cachedToken
        if (cached.isNotBlank() && now < cachedUntil) return cached
        if (appId.isBlank() || appSecret.isBlank()) return null

        val payload = JSONObject().put("app_id", appId).put("app_secret", appSecret).toString()
        val reply = postJson(TOKEN_URL, payload) ?: return null
        if (!reply.ok) return null
        val json = reply.json() ?: return null
        if (json.optInt("code", -1) != 0) return null

        val token = json.optText("tenant_access_token")
        if (token.isBlank()) return null
        val ttl = json.optLong("expire", 7200L).coerceAtLeast(120L)
        cachedToken = token
        // 提前 60 秒过期，避免临界点用到失效 token。
        cachedUntil = System.currentTimeMillis() + (ttl - 60L) * 1000L
        return token
    }

    companion object {
        private const val TOKEN_URL =
            "https://open.feishu.cn/open-apis/auth/v3/tenant_access_token/internal"
        private const val SEND_URL =
            "https://open.feishu.cn/open-apis/im/v1/messages?receive_id_type=chat_id"
        private val MENTION = Regex("@_user_\\d+")
    }
}

// ---------------------------------------------------------------------------- Slack

/**
 * Slack Events API。
 *
 * 能收：message 事件（过滤 bot_id / subtype，避免机器人自己的消息成环）。
 * 能发：chat.postMessage。
 */
class SlackPlatform(config: PlatformConfig, http: OkHttpClient) : HttpInboundPlatform(config, http) {

    override val defaultPlatformName: String get() = "Slack"

    private val botToken: String get() = config.value("botToken")
    private val signingSecret: String get() = config.value("signingSecret")

    override suspend fun handle(body: String, headers: Map<String, String>): String? {
        return try {
            val root = JSONObject(body)
            if (root.optText("type") == "url_verification") {
                val challenge = root.optText("challenge")
                return challenge.ifBlank { null }
            }
            if (!verifySignature(body, headers)) return null

            val event = root.optJSONObject("event") ?: return null
            if (event.optText("type") != "message") return null
            if (event.optText("bot_id").isNotBlank()) return null
            if (event.optText("subtype").isNotBlank()) return null

            val text = event.optText("text")
            if (text.isBlank()) return null
            val channel = event.optText("channel")
            if (channel.isBlank()) return null
            if (!firstSeen(event.optText("client_msg_id").ifBlank { event.optText("ts") })) return null

            dispatch(
                newMessage(
                    conversationId = "slack:$channel",
                    conversationName = "#$channel",
                    userId = event.optText("user"),
                    userName = event.optText("user"),
                    text = text,
                    isGroup = true
                )
            )
            null
        } catch (t: Throwable) {
            null
        }
    }

    override suspend fun send(conversationId: String, text: String): Boolean {
        return try {
            if (botToken.isBlank() || text.isBlank()) return false
            val channel = conversationId.removePrefix("slack:").ifBlank { conversationId }
            val payload = JSONObject().put("channel", channel).put("text", clipText(text, 39_000))
            val reply = postJson(
                POST_URL,
                payload.toString(),
                mapOf("Authorization" to "Bearer $botToken")
            ) ?: return false
            val json = reply.json()
            // Slack 出错也回 200，只能看 ok 字段。
            reply.ok && (json == null || json.optBoolean("ok"))
        } catch (t: Throwable) {
            false
        }
    }

    /**
     * Slack 用 v0 签名：v0 = HMAC_SHA256(signingSecret, "v0:{ts}:{body}")。
     * 没配 secret、或调用方没把签名头传进来时放行（否则一旦接线漏传头就全丢消息）。
     */
    private fun verifySignature(body: String, headers: Map<String, String>): Boolean {
        val secret = signingSecret
        if (secret.isBlank()) return true
        val stamp = headers.headerOf("X-Slack-Request-Timestamp")
        val signature = headers.headerOf("X-Slack-Signature")
        if (stamp.isBlank() || signature.isBlank()) return true

        val ts = stamp.toLongOrNull() ?: return false
        val now = System.currentTimeMillis() / 1000L
        val skew = if (now > ts) now - ts else ts - now
        if (skew > 300L) return false

        val raw = hmacSha256(secret, "v0:$ts:$body") ?: return false
        val expected = "v0=" + Base64.encodeToString(raw, Base64.NO_WRAP)
        return expected == signature
    }

    companion object {
        private const val POST_URL = "https://slack.com/api/chat.postMessage"
    }
}

// ---------------------------------------------------------------------------- 钉钉

/**
 * 钉钉群机器人：outgoing 回调进（解析），sessionWebhook / 群机器人 webhook 出。
 *
 * 能收：outgoing 机器人的文本消息（回调本身必须回 200；回复走 sessionWebhook 异步发）。
 * 能发：优先用消息里带的 sessionWebhook，过期/没有就退回配置的 webhook（支持加签）。
 */
class DingTalkPlatform(config: PlatformConfig, http: OkHttpClient) :
    HttpInboundPlatform(config, http) {

    override val defaultPlatformName: String get() = "钉钉"

    private data class Hook(val url: String, val expireAt: Long)

    /** conversationId -> sessionWebhook（每条消息都会带一个新的，有效期约 1.5 小时）。 */
    private val hooks = ConcurrentHashMap<String, Hook>()

    private val webhook: String get() = config.value("webhook")
    private val secret: String get() = config.value("secret")

    override suspend fun handle(body: String, headers: Map<String, String>): String? {
        return try {
            val root = JSONObject(body)
            val text = root.optJSONObject("text")?.optText("content").orEmpty().trim()
            if (text.isBlank()) return null

            val rawConv = root.optText("conversationId")
            val staff = root.optText("senderStaffId")
            val key = rawConv.ifBlank { staff }
            if (key.isBlank()) return null
            val conversationId = "dingtalk:$key"

            val hookUrl = root.optText("sessionWebhook")
            if (hookUrl.isNotBlank()) {
                val expiredAt = root.optLong("sessionWebhookExpiredTime", 0L)
                val expireAt = if (expiredAt > System.currentTimeMillis()) expiredAt
                else System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(90)
                hooks[conversationId] = Hook(hookUrl, expireAt)
                pruneHooks()
            }

            dispatch(
                newMessage(
                    conversationId = conversationId,
                    conversationName = root.optText("conversationTitle")
                        .ifBlank { root.optText("senderNick").ifBlank { conversationId } },
                    userId = staff,
                    userName = root.optText("senderNick").ifBlank { "钉钉用户" },
                    text = text,
                    isGroup = root.optText("conversationType") == "2"
                )
            )
            // 返回 null：DingTalk 侧只当作 200，真正的回复稍后走 sessionWebhook。
            null
        } catch (t: Throwable) {
            null
        }
    }

    override suspend fun send(conversationId: String, text: String): Boolean {
        return try {
            if (text.isBlank()) return false
            val payload = JSONObject()
                .put("msgtype", "text")
                .put("text", JSONObject().put("content", clipText(text, 4000)))
                .toString()

            val hook = hooks[conversationId]
            if (hook != null && System.currentTimeMillis() < hook.expireAt) {
                val reply = postJson(hook.url, payload)
                if (reply != null && reply.ok) return true
                hooks.remove(conversationId)
            }

            val base = webhook
            if (base.isBlank()) return false
            val reply = postJson(signedUrl(base), payload) ?: return false
            val json = reply.json()
            reply.ok && (json == null || json.optInt("errcode", 0) == 0)
        } catch (t: Throwable) {
            false
        }
    }

    /** 加签：sign = Base64(HMAC_SHA256(secret, "{timestamp}\n{secret}"))，拼到 url 上。 */
    private fun signedUrl(base: String): String {
        val key = secret
        if (key.isBlank()) return base
        val stamp = System.currentTimeMillis().toString()
        val raw = hmacSha256(key, "$stamp\n$key") ?: return base
        val sign = Base64.encodeToString(raw, Base64.NO_WRAP)

        val parsed = base.toHttpUrlOrNull()
        if (parsed != null) {
            return parsed.newBuilder()
                .addQueryParameter("timestamp", stamp)
                .addQueryParameter("sign", sign)
                .build()
                .toString()
        }
        val glue = if (base.contains('?')) "&" else "?"
        return "$base$glue" + "timestamp=" + stamp + "&sign=" + pctEncode(sign)
    }

    private fun pruneHooks() {
        if (hooks.size <= 64) return
        val now = System.currentTimeMillis()
        for (k in hooks.keys.toList()) {
            val hook = hooks[k]
            if (hook == null || hook.expireAt < now) hooks.remove(k)
        }
    }
}

// ---------------------------------------------------------------------------- 企业微信

/**
 * 企业微信群机器人（只做发送）。
 *
 * 能收：否——企业微信应用消息的回调是 XML，且需要 AES 解密，这里不实现。
 * 能发：群机器人 webhook，text 消息（内容按 2048 字节截断）。
 */
class WeComPlatform(config: PlatformConfig, http: OkHttpClient) : HttpInboundPlatform(config, http) {

    override val defaultPlatformName: String get() = "企业微信"

    private val webhook: String get() = config.value("webhook")

    override suspend fun handle(body: String, headers: Map<String, String>): String? = null

    override suspend fun send(conversationId: String, text: String): Boolean {
        return try {
            val url = webhook
            if (url.isBlank() || text.isBlank()) return false
            val payload = JSONObject()
                .put("msgtype", "text")
                .put("text", JSONObject().put("content", clipUtf8(text, 2000)))
                .toString()
            val reply = postJson(url, payload) ?: return false
            val json = reply.json()
            reply.ok && (json == null || json.optInt("errcode", 0) == 0)
        } catch (t: Throwable) {
            false
        }
    }
}

// ---------------------------------------------------------------------------- LINE

/**
 * LINE Messaging API。
 *
 * 能收：message 事件里的文本（webhook 需要 X-Line-Signature 校验，配了 channelSecret 才校验）。
 * 能发：优先 replyToken（两分钟内、且只能用一次），失败或没有就退回 push API。
 */
class LinePlatform(config: PlatformConfig, http: OkHttpClient) : HttpInboundPlatform(config, http) {

    override val defaultPlatformName: String get() = "LINE"

    private data class ReplyToken(val value: String, val at: Long)

    /** conversationId -> replyToken（只保留两分钟内的）。 */
    private val replyTokens = ConcurrentHashMap<String, ReplyToken>()

    private val channelToken: String get() = config.value("channelAccessToken")
    private val channelSecret: String get() = config.value("channelSecret")

    override suspend fun handle(body: String, headers: Map<String, String>): String? {
        return try {
            if (!verifySignature(body, headers)) return null
            val root = JSONObject(body)
            val events = root.optJSONArray("events") ?: return null

            val incoming = ArrayList<BotMessage>(events.length())
            for (i in 0 until events.length()) {
                val ev = events.optJSONObject(i) ?: continue
                if (ev.optText("type") != "message") continue
                val msg = ev.optJSONObject("message") ?: continue
                if (msg.optText("type") != "text") continue

                val text = msg.optText("text")
                if (text.isBlank()) continue

                val source = ev.optJSONObject("source") ?: continue
                val group = source.optText("groupId").ifBlank { source.optText("roomId") }
                val user = source.optText("userId")
                val owner = group.ifBlank { user }
                if (owner.isBlank()) continue
                val conversationId = "line:$owner"

                val replyToken = ev.optText("replyToken")
                if (replyToken.isNotBlank()) {
                    replyTokens[conversationId] = ReplyToken(replyToken, System.currentTimeMillis())
                }

                incoming.add(
                    newMessage(
                        conversationId = conversationId,
                        conversationName = if (group.isNotBlank()) "LINE 群 $group" else "LINE $user",
                        userId = user,
                        userName = user,
                        text = text,
                        isGroup = group.isNotBlank()
                    )
                )
            }

            if (incoming.isNotEmpty()) dispatch(*incoming.toTypedArray())
            pruneTokens()
            null
        } catch (t: Throwable) {
            null
        }
    }

    override suspend fun send(conversationId: String, text: String): Boolean {
        return try {
            if (channelToken.isBlank() || text.isBlank()) return false
            val messages = JSONArray().put(
                JSONObject().put("type", "text").put("text", clipText(text, 4900))
            )

            val pending = replyTokens.remove(conversationId)
            if (pending != null && System.currentTimeMillis() - pending.at < 100_000L) {
                val body = JSONObject()
                    .put("replyToken", pending.value)
                    .put("messages", messages)
                    .toString()
                if (postApi(REPLY_URL, body)) return true
            }

            val to = conversationId.removePrefix("line:").ifBlank { conversationId }
            val body = JSONObject().put("to", to).put("messages", messages).toString()
            postApi(PUSH_URL, body)
        } catch (t: Throwable) {
            false
        }
    }

    private suspend fun postApi(url: String, body: String): Boolean {
        val reply = postJson(url, body, mapOf("Authorization" to "Bearer $channelToken")) ?: return false
        return reply.ok
    }

    /** X-Line-Signature = Base64(HMAC_SHA256(channelSecret, body))。 */
    private fun verifySignature(body: String, headers: Map<String, String>): Boolean {
        val secret = channelSecret
        if (secret.isBlank()) return true
        val signature = headers.headerOf("X-Line-Signature")
        if (signature.isBlank()) return true
        val raw = hmacSha256(secret, body) ?: return false
        return Base64.encodeToString(raw, Base64.NO_WRAP) == signature
    }

    private fun pruneTokens() {
        if (replyTokens.size <= 32) return
        val cutoff = System.currentTimeMillis() - TimeUnit.MINUTES.toMillis(2)
        for (k in replyTokens.keys.toList()) {
            val token = replyTokens[k]
            if (token == null || token.at < cutoff) replyTokens.remove(k)
        }
    }

    companion object {
        private const val REPLY_URL = "https://api.line.me/v2/bot/message/reply"
        private const val PUSH_URL = "https://api.line.me/v2/bot/message/push"
    }
}

// ---------------------------------------------------------------------------- Mattermost

/**
 * Mattermost outgoing webhook。
 *
 * 能收：event == "posted" 的帖子，post 字段是字符串化的 JSON。
 * 能发：/api/v4/posts（bot access token）。
 */
class MattermostPlatform(config: PlatformConfig, http: OkHttpClient) :
    HttpInboundPlatform(config, http) {

    override val defaultPlatformName: String get() = "Mattermost"

    private val baseUrl: String get() = config.value("baseUrl").trimEnd('/')
    private val token: String get() = config.value("token")
    private val defaultChannel: String get() = config.value("channelId")

    override suspend fun handle(body: String, headers: Map<String, String>): String? {
        return try {
            val root = JSONObject(body)
            if (root.optText("event") != "posted") return null

            val data = root.optJSONObject("data") ?: return null
            val post = runCatching { JSONObject(data.optText("post")) }.getOrNull() ?: return null

            // 其它集成（webhook / bot）的帖子也会触发，跳过免得成环。
            val props = post.optJSONObject("props")
            if (props != null && (props.has("from_bot") || props.has("from_webhook"))) return null

            val text = post.optText("message").trim()
            if (text.isBlank()) return null
            val channel = post.optText("channel_id").ifBlank { defaultChannel }
            if (channel.isBlank()) return null
            val userId = post.optText("user_id")

            dispatch(
                newMessage(
                    conversationId = "mattermost:$channel",
                    conversationName = data.optText("channel_name").ifBlank { "#$channel" },
                    userId = userId,
                    userName = userId.ifBlank { "Mattermost" },
                    text = text,
                    isGroup = true
                )
            )
            null
        } catch (t: Throwable) {
            null
        }
    }

    override suspend fun send(conversationId: String, text: String): Boolean {
        return try {
            val base = baseUrl
            if (base.isBlank() || token.isBlank() || text.isBlank()) return false
            val channel = conversationId.removePrefix("mattermost:").ifBlank { defaultChannel }
            if (channel.isBlank()) return false
            val payload = JSONObject()
                .put("channel_id", channel)
                .put("message", clipText(text, 16_000))
            val reply = postJson(
                "$base/api/v4/posts",
                payload.toString(),
                mapOf("Authorization" to "Bearer $token")
            ) ?: return false
            reply.ok
        } catch (t: Throwable) {
            false
        }
    }
}
