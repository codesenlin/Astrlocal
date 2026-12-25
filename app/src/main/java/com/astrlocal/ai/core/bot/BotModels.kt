package com.astrlocal.ai.core.bot

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** ------------------------------------------------------------------ platforms */

data class PField(
    val key: String,
    val label: String,
    val hint: String = "",
    val secret: Boolean = false
)

enum class PlatformKind(
    val label: String,
    val summary: String,
    val fields: List<PField>,
    val doc: String,
    /** HTTP 回调路径（{botPort}/{route}），为空表示不需要入口 */
    val route: String = "",
    /** 是否靠外部 POST 进来（而不是自己去连平台） */
    val inbound: Boolean = false
) {
    TELEGRAM(
        "Telegram",
        "官方 Bot API · 长轮询",
        listOf(PField("token", "Bot Token", "123456789:AA…", secret = true)),
        "在 @BotFather 处 /newbot 创建机器人，把返回的 token 填进来。手机能上网即可，无需公网 IP。"
    ),
    QQOFFICIAL(
        "QQ 官方机器人",
        "QQ 开放平台 · WebSocket 收消息",
        listOf(
            PField("appId", "AppID", "102xxxxx"),
            PField("appSecret", "AppSecret", "", secret = true),
            PField("sandbox", "沙箱环境（填 true 启用）", "false")
        ),
        "在 QQ 开放平台（q.qq.com）创建机器人应用 → 开发设置里拿 AppID / AppSecret → " +
            "在「沙箱配置」把机器人加入测试群或加为好友。群聊需要 @ 机器人，私聊直接发消息即可。" +
            "开放平台的消息权限（群聊 / 单聊）要在「功能配置」里申请后才生效。"
    ),
    DISCORD(
        "Discord",
        "Bot Gateway · 需要 Message Content Intent",
        listOf(PField("token", "Bot Token", "MTIz…", secret = true)),
        "在 Discord Developer Portal 建应用 → Bot → 复制 token，并打开 Message Content Intent。"
    ),
    ONEBOT(
        "QQ / OneBot v11",
        "Lagrange、LLOneBot 等 OneBot v11 实现",
        listOf(
            PField("apiBase", "HTTP API 地址", "http://192.168.1.10:3000"),
            PField("token", "Access Token（可空）", "", secret = true)
        ),
        "把本机地址填到 OneBot 实现的「HTTP 上报」里：http://<手机IP>:<端口>/onebot，" +
            "再把它的 HTTP API 地址填在上面。适用于 Lagrange.OneBot、LLOneBot 这类自建实现。"
    ),
    WEBCHAT(
        "内置网页聊天",
        "手机开网页就能对话，零配置",
        emptyList(),
        "启动机器人后用同一 Wi-Fi 下任意浏览器打开 http://<手机IP>:<端口>/webchat —— " +
            "页面离线内置，不需要任何参数，适合拿平板/电脑当第二块屏。"
    ),
    KOOK(
        "KOOK",
        "开黑啦 Bot · WebSocket",
        listOf(
            PField("token", "Bot Token", "1/xxx==", secret = true),
            PField("apiBase", "API 地址", "https://www.kookapp.cn")
        ),
        "KOOK 开发者后台 → 创建机器人 → 复制 token；在「机器人 → 权限」里给自己需要的频道授权。"
    ),
    LARK(
        "飞书",
        "自建应用 · 事件回调",
        listOf(
            PField("appId", "App ID", "cli_xxx"),
            PField("appSecret", "App Secret", "", secret = true),
            PField("verificationToken", "Verification Token（可空）", "", secret = true)
        ),
        "飞书开放平台建自建应用 → 开启「接收消息」事件 → 请求地址填 " +
            "http://<公网地址>/lark（可用内置 Cloudflare 隧道），填好 AppID / AppSecret 即可。"
    ),
    SLACK(
        "Slack",
        "Events API · 事件回调",
        listOf(
            PField("botToken", "Bot Token", "xoxb-…", secret = true),
            PField("signingSecret", "Signing Secret（可空）", "", secret = true)
        ),
        "Slack App → OAuth & Permissions 拿 Bot Token（需要 chat:write、channels:history 权限）→ " +
            "Event Subscriptions 的 Request URL 填 http://<公网地址>/slack，订阅 message.channels。"
    ),
    DINGTALK(
        "钉钉",
        "机器人回调 · 支持加签",
        listOf(
            PField("webhook", "群机器人 Webhook（可空）", "https://oapi.dingtalk.com/robot/send?access_token=…"),
            PField("secret", "加签密钥（可空）", "", secret = true)
        ),
        "钉钉群 → 智能群助手 → 添加自定义机器人，复制 Webhook；要在群里对话就同时配好回调 " +
            "http://<公网地址>/dingtalk。"
    ),
    WECOM(
        "企业微信",
        "群机器人 Webhook（只发不收）",
        listOf(PField("webhook", "群机器人 Webhook", "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=…")),
        "企业微信群 → 群机器人 → 添加 → 复制 Webhook。适合让定时任务把模型生成的内容推到群里。"
    ),
    LINE(
        "LINE",
        "Messaging API · Webhook",
        listOf(
            PField("channelAccessToken", "Channel Access Token", "", secret = true),
            PField("channelSecret", "Channel Secret（可空）", "", secret = true)
        ),
        "LINE Developers → Messaging API channel → 复制 Channel access token → " +
            "Webhook URL 填 http://<公网地址>/line 并启用 Use webhook。"
    ),
    MATTERMOST(
        "Mattermost",
        "自建团队聊天 · Outgoing Webhook",
        listOf(
            PField("baseUrl", "服务器地址", "https://mm.example.com"),
            PField("token", "Bot Access Token", "", secret = true),
            PField("channelId", "默认频道 ID（可空）", "")
        ),
        "Mattermost → 集成 → 机器人账户建 token；Outgoing Webhook 回调地址填 http://<公网地址>/mattermost。"
    ),
    SATORI(
        "Satori",
        "Satori 协议 · WebSocket",
        listOf(
            PField("apiBase", "Satori 地址", "http://192.168.1.10:5140"),
            PField("token", "Token（可空）", "", secret = true)
        ),
        "对接实现了 Satori 协议的机器人框架：填它的 HTTP 地址与 token 即可，事件走 WebSocket。"
    ),
    MISSKEY(
        "Misskey",
        "ActivityPub 实例 · 轮询提及",
        listOf(
            PField("host", "实例地址", "https://misskey.io"),
            PField("token", "API Token", "", secret = true)
        ),
        "Misskey 设置 → API → 生成访问令牌（需要 读/写 笔记权限），填实例地址与 token，机器人会回复 @ 它的帖子。"
    ),
    WEBHOOK(
        "通用 Webhook",
        "任意 HTTP 服务对接",
        listOf(
            PField("path", "路由路径", "hook"),
            PField("secret", "校验密钥（可空）", "", secret = true)
        ),
        "POST /<路径> {\"text\":\"你好\",\"conversation\":\"任意ID\"}，返回 {\"reply\":\"…\"}，" +
            "可以直接接微信公众号、自建服务或 curl。",
        route = "hook",
        inbound = true
    );

    companion object {
        fun byName(name: String): PlatformKind = entries.firstOrNull { it.name == name } ?: TELEGRAM
    }
}

data class PlatformConfig(
    val id: String = UUID.randomUUID().toString().take(8),
    val kind: PlatformKind = PlatformKind.TELEGRAM,
    val label: String = "",
    val enabled: Boolean = false,
    val values: Map<String, String> = emptyMap(),
    val personaId: String = "",
    val groupReply: Boolean = true,
    val prefix: String = "",
    /**
     * 这个机器人用哪个模型。
     * `""` 跟随全局；`local` 用本机已载入的模型；`remote:<id>` 固定用某个云端/局域网端点。
     * 这样可以让一个机器人用 Gemma、另一个用 DeepSeek，互不干扰。
     */
    val modelRef: String = ""
) {
    val display: String get() = label.ifBlank { kind.label }
    fun value(key: String): String = values[key]?.trim().orEmpty()
}

/** What a platform hands to the bot core. */
data class BotMessage(
    val platformId: String,
    val platformName: String,
    val conversationId: String,
    val conversationName: String,
    val userId: String,
    val userName: String,
    val text: String,
    val isGroup: Boolean,
    /** 图片、表情包、文件。以前只取正文，图片一律被丢掉，所以机器人「看不见图」。 */
    val attachments: List<BotAttachment> = emptyList()
)

/**
 * 一条附件。
 *
 * `url` 不一定是 http 直链：Telegram 的文件得先 `getFile` 换 file_path，所以那边存成
 * `tg:<file_id>`，由平台自己实现 `fetchMedia` 去解析。QQ 官方机器人给的是 CDN 直链。
 */
data class BotAttachment(
    val url: String,
    val mime: String = "",
    val name: String = "",
    val kind: String = "image"      // image | sticker | file | voice
) {
    val isImage: Boolean
        get() = kind == "image" || kind == "sticker" || mime.startsWith("image/")
    val isSticker: Boolean get() = kind == "sticker"
}

/** ------------------------------------------------------------------ personas & agents */

data class Persona(
    val id: String = UUID.randomUUID().toString().take(8),
    val name: String = "新人格",
    val prompt: String = "",
    val isDefault: Boolean = false
)

data class SubAgent(
    val id: String = UUID.randomUUID().toString().take(8),
    val name: String = "子代理",
    val prompt: String = "",
    val keywords: String = ""
)

/** ------------------------------------------------------------------ cron */

data class CronJob(
    val id: String = UUID.randomUUID().toString().take(8),
    val name: String = "定时任务",
    val expr: String = "0 9 * * *",
    val platformId: String = "",
    val conversation: String = "",
    val prompt: String = "",
    val enabled: Boolean = true,
    val lastRun: Long = 0L
) {
    val target: String
        get() = conversation.ifBlank { "未指定会话" }
}

/** ------------------------------------------------------------------ storage */

/**
 * Central bot configuration: platforms, personas, sub-agents, cron jobs and plugin switches.
 * Kept in one JSON file so the whole "robot" is a single portable document.
 */
class BotStore(context: Context) {

    private val file = File(context.filesDir, "bot.json")

    private val _platforms = MutableStateFlow<List<PlatformConfig>>(emptyList())
    val platforms: StateFlow<List<PlatformConfig>> = _platforms.asStateFlow()

    private val _personas = MutableStateFlow<List<Persona>>(emptyList())
    val personas: StateFlow<List<Persona>> = _personas.asStateFlow()

    private val _agents = MutableStateFlow<List<SubAgent>>(emptyList())
    val agents: StateFlow<List<SubAgent>> = _agents.asStateFlow()

    private val _crons = MutableStateFlow<List<CronJob>>(emptyList())
    val crons: StateFlow<List<CronJob>> = _crons.asStateFlow()

    private val _plugins = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val plugins: StateFlow<Map<String, Boolean>> = _plugins.asStateFlow()

    init {
        load()
        if (_personas.value.isEmpty()) {
            _personas.value = listOf(
                Persona(
                    id = "default",
                    name = "通用助手",
                    prompt = "你是一个运行在用户手机上的本地 AI 助手。回答简洁、准确、口语化，必要时用短列表。",
                    isDefault = true
                ),
                Persona(
                    id = "coder",
                    name = "代码搭子",
                    prompt = "你是一个务实的程序员。优先给可运行的代码，简明解释思路，指出潜在坑，不要说客套话。"
                ),
                Persona(
                    id = "writer",
                    name = "文字编辑",
                    prompt = "你是一位中文编辑。文字干净有节奏，删掉废话与套话，保持作者原意。"
                ),
                Persona(
                    id = "teacher",
                    name = "耐心老师",
                    prompt = "你是一位耐心的老师。先讲结论，再用生活化的比喻解释原理，最后给一个小练习。"
                )
            )
            save()
        }
    }

    // ---------------------------------------------------------------- platforms

    fun upsertPlatform(cfg: PlatformConfig) {
        val list = _platforms.value.toMutableList()
        val idx = list.indexOfFirst { it.id == cfg.id }
        if (idx >= 0) list[idx] = cfg else list.add(cfg)
        _platforms.value = list
        save()
    }

    fun removePlatform(id: String) {
        _platforms.value = _platforms.value.filterNot { it.id == id }
        save()
    }

    fun setPlatformEnabled(id: String, enabled: Boolean) {
        val cfg = _platforms.value.firstOrNull { it.id == id } ?: return
        upsertPlatform(cfg.copy(enabled = enabled))
    }

    fun platform(id: String): PlatformConfig? = _platforms.value.firstOrNull { it.id == id }

    // ---------------------------------------------------------------- personas

    fun upsertPersona(p: Persona) {
        val list = _personas.value.toMutableList()
        if (p.isDefault) {
            for (i in list.indices) list[i] = list[i].copy(isDefault = false)
        }
        val idx = list.indexOfFirst { it.id == p.id }
        if (idx >= 0) list[idx] = p else list.add(p)
        _personas.value = list
        save()
    }

    fun removePersona(id: String) {
        _personas.value = _personas.value.filterNot { it.id == id }
        save()
    }

    fun persona(id: String): Persona? = _personas.value.firstOrNull { it.id == id }

    fun defaultPersona(): Persona? =
        _personas.value.firstOrNull { it.isDefault } ?: _personas.value.firstOrNull()

    fun setDefaultPersona(id: String) {
        _personas.value = _personas.value.map { it.copy(isDefault = it.id == id) }
        save()
    }

    // ---------------------------------------------------------------- sub agents

    fun upsertAgent(a: SubAgent) {
        val list = _agents.value.toMutableList()
        val idx = list.indexOfFirst { it.id == a.id }
        if (idx >= 0) list[idx] = a else list.add(a)
        _agents.value = list
        save()
    }

    fun removeAgent(id: String) {
        _agents.value = _agents.value.filterNot { it.id == id }
        save()
    }

    fun agentByName(name: String): SubAgent? =
        _agents.value.firstOrNull { it.name.equals(name, ignoreCase = true) }

    // ---------------------------------------------------------------- cron

    fun upsertCron(job: CronJob) {
        val list = _crons.value.toMutableList()
        val idx = list.indexOfFirst { it.id == job.id }
        if (idx >= 0) list[idx] = job else list.add(job)
        _crons.value = list
        save()
    }

    fun removeCron(id: String) {
        _crons.value = _crons.value.filterNot { it.id == id }
        save()
    }

    fun markCronRun(id: String) {
        _crons.value = _crons.value.map { if (it.id == id) it.copy(lastRun = System.currentTimeMillis()) else it }
        save()
    }

    // ---------------------------------------------------------------- plugins

    fun pluginEnabled(id: String, default: Boolean): Boolean = _plugins.value[id] ?: default

    fun setPlugin(id: String, enabled: Boolean) {
        _plugins.value += (id to enabled)
        save()
    }

    // ---------------------------------------------------------------- json

    private fun load() {
        if (!file.exists()) return
        runCatching {
            val root = JSONObject(file.readText())
            _platforms.value = root.optJSONArray("platforms").toList { o ->
                PlatformConfig(
                    id = o.optString("id"),
                    kind = PlatformKind.byName(o.optString("kind")),
                    label = o.optString("label"),
                    enabled = o.optBoolean("enabled"),
                    values = o.optJSONObject("values").toStringMap(),
                    personaId = o.optString("personaId"),
                    groupReply = o.optBoolean("groupReply", true),
                    prefix = o.optString("prefix"),
                    modelRef = o.optString("modelRef")
                )
            }
            _personas.value = root.optJSONArray("personas").toList { o ->
                Persona(
                    id = o.optString("id"),
                    name = o.optString("name"),
                    prompt = o.optString("prompt"),
                    isDefault = o.optBoolean("isDefault")
                )
            }
            _agents.value = root.optJSONArray("agents").toList { o ->
                SubAgent(
                    id = o.optString("id"),
                    name = o.optString("name"),
                    prompt = o.optString("prompt"),
                    keywords = o.optString("keywords")
                )
            }
            _crons.value = root.optJSONArray("crons").toList { o ->
                CronJob(
                    id = o.optString("id"),
                    name = o.optString("name"),
                    expr = o.optString("expr"),
                    platformId = o.optString("platformId"),
                    conversation = o.optString("conversation"),
                    prompt = o.optString("prompt"),
                    enabled = o.optBoolean("enabled", true),
                    lastRun = o.optLong("lastRun")
                )
            }
            _plugins.value = root.optJSONObject("plugins").toStringBoolMap()
        }
    }

    private fun save() {
        runCatching {
            val root = JSONObject()
            root.put("platforms", JSONArray().also { arr ->
                _platforms.value.forEach { p ->
                    arr.put(JSONObject().apply {
                        put("id", p.id); put("kind", p.kind.name); put("label", p.label)
                        put("enabled", p.enabled); put("personaId", p.personaId)
                        put("groupReply", p.groupReply); put("prefix", p.prefix); put("modelRef", p.modelRef)
                        put("values", JSONObject().also { v -> p.values.forEach { [k, x] -> v.put(k, x) } })
                    })
                }
            })
            root.put("personas", JSONArray().also { arr ->
                _personas.value.forEach { p ->
                    arr.put(JSONObject().apply {
                        put("id", p.id); put("name", p.name); put("prompt", p.prompt); put("isDefault", p.isDefault)
                    })
                }
            })
            root.put("agents", JSONArray().also { arr ->
                _agents.value.forEach { a ->
                    arr.put(JSONObject().apply {
                        put("id", a.id); put("name", a.name); put("prompt", a.prompt); put("keywords", a.keywords)
                    })
                }
            })
            root.put("crons", JSONArray().also { arr ->
                _crons.value.forEach { c ->
                    arr.put(JSONObject().apply {
                        put("id", c.id); put("name", c.name); put("expr", c.expr)
                        put("platformId", c.platformId); put("conversation", c.conversation)
                        put("prompt", c.prompt); put("enabled", c.enabled); put("lastRun", c.lastRun)
                    })
                }
            })
            root.put("plugins", JSONObject().also { o -> _plugins.value.forEach { [k, v] -> o.put(k, v) } })
            file.writeText(root.toString(2))
        }
    }
}

private inline fun <T> JSONArray?.toList(crossinline map: (JSONObject) -> T): List<T> {
    if (this == null) return emptyList()
    val out = ArrayList<T>(length())
    for (i in 0 until length()) {
        val obj = optJSONObject(i) ?: continue
        out.add(map(obj))
    }
    return out
}

private fun JSONObject?.toStringMap(): Map<String, String> {
    if (this == null) return emptyMap()
    val out = HashMap<String, String>()
    val it = keys()
    while (it.hasNext()) {
        val k = it.next()
        out[k] = optString(k)
    }
    return out
}

private fun JSONObject?.toStringBoolMap(): Map<String, Boolean> {
    if (this == null) return emptyMap()
    val out = HashMap<String, Boolean>()
    val it = keys()
    while (it.hasNext()) {
        val k = it.next()
        out[k] = optBoolean(k)
    }
    return out
}
