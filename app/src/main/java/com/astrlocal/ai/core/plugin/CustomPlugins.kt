package com.astrlocal.ai.core.plugin

import android.content.Context
import com.astrlocal.ai.core.AppContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * 用户自定义插件：一条指令 + 一个数据来源 + 一套回答风格 + 若干按钮。
 *
 * 设计上刻意不执行任何代码（不跑 JS、不加载 dex），只做「取数 → 让模型按风格复述」，
 * 所以 AI 生成的插件再怎么写也越不出这几件事的边界。
 */
data class CustomPlugin(
    val id: String = UUID.randomUUID().toString().take(8),
    val name: String = "",
    val trigger: String = "",          // 以 / 开头，例如 /天气
    val usage: String = "",            // 没带参数时的提示
    val desc: String = "",
    val enabled: Boolean = true,
    val source: String = SOURCE_WEATHER,
    val url: String = "",
    val style: String = "",
    val buttons: List<String> = listOf("刷新"),
    val builtin: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
) {
    val triggerKey: String get() = trigger.trim().lowercase().removeSuffix(" ")

    companion object {
        const val SOURCE_WEATHER = "weather"
        const val SOURCE_SEARCH = "search"
        const val SOURCE_MODEL = "model"
        const val SOURCE_HTTP = "http"

        val SOURCES = listOf(
            SOURCE_WEATHER to "真实天气（Open-Meteo，免 Key）",
            SOURCE_SEARCH to "联网搜索（用设置里的搜索源）",
            SOURCE_MODEL to "模型自己答（不联网）",
            SOURCE_HTTP to "自定义 URL（{q}/{city}/{district} 占位）"
        )

        fun sourceLabel(id: String): String = SOURCES.firstOrNull { it.first == id }?.second ?: id

        fun weather(): CustomPlugin = CustomPlugin(
            id = "builtin-weather",
            name = "天气",
            trigger = "/天气",
            usage = "请输入 /天气 城市，或 /天气 城市 区县\n例如：/天气 舟山市 嵊泗县",
            desc = "查真实天气：Open-Meteo 地理编码 + 逐日预报，免 API Key。",
            source = SOURCE_WEATHER,
            style = "用中文简报，第一行一句话结论（今天大概什么天、要不要带伞），然后列体感温度、湿度、风、今日最高/最低，最后附未来两天的最高最低。不要编造数据，只用给到的数字。",
            buttons = listOf("刷新", "复制"),
            builtin = true
        )
    }
}

/** 插件仓库：一个 json 文件，首启内置一个 /天气。 */
class CustomPluginStore(context: Context) {

    private val file = File(context.filesDir, "custom_plugins.json")
    private val _plugins = MutableStateFlow<List<CustomPlugin>>(emptyList())
    val plugins: StateFlow<List<CustomPlugin>> = _plugins.asStateFlow()

    init {
        load()
    }

    private fun load() {
        val loaded = runCatching {
            if (!file.isFile) return@runCatching emptyList()
            val arr = JSONArray(file.readText())
            (0 until arr.length()).mapNotNull { i -> parse(arr.optJSONObject(i)) }
        }.getOrDefault(emptyList())

        _plugins.value = if (loaded.isEmpty()) listOf(CustomPlugin.weather()) else mergeBuiltin(loaded)
        if (!file.isFile) save()
    }

    private fun mergeBuiltin(list: List<CustomPlugin>): List<CustomPlugin> =
        if (list.any { it.id == "builtin-weather" }) list
        else list + CustomPlugin.weather()

    fun upsert(p: CustomPlugin) {
        val cur = _plugins.value
        val idx = cur.indexOfFirst { it.id == p.id }
        _plugins.value = if (idx >= 0) cur.toMutableList().also { it[idx] = p } else cur + p
        save()
    }

    fun remove(id: String) {
        _plugins.value = _plugins.value.filterNot { it.id == id }
        save()
    }

    fun setEnabled(id: String, on: Boolean) {
        _plugins.value = _plugins.value.map { if (it.id == id) it.copy(enabled = on) else it }
        save()
    }

    fun byId(id: String): CustomPlugin? = _plugins.value.firstOrNull { it.id == id }

    /** 命中哪条指令（不比参数，只看第一个空格前的词）。 */
    fun match(text: String): Pair<CustomPlugin, String>? {
        val trimmed = text.trim()
        if (!trimmed.startsWith("/")) return null
        val head = trimmed.substringBefore(' ').lowercase()
        val rest = trimmed.substringAfter(' ', "").trim()
        val hit = _plugins.value.firstOrNull { it.enabled && it.triggerKey == head } ?: return null
        return hit to rest
    }

    private fun save() {
        runCatching {
            val arr = JSONArray()
            _plugins.value.forEach { arr.put(toJson(it)) }
            file.writeText(arr.toString())
        }
    }

    private fun toJson(p: CustomPlugin) = JSONObject()
        .put("id", p.id)
        .put("name", p.name)
        .put("trigger", p.trigger)
        .put("usage", p.usage)
        .put("desc", p.desc)
        .put("enabled", p.enabled)
        .put("source", p.source)
        .put("url", p.url)
        .put("style", p.style)
        .put("buttons", JSONArray(p.buttons))
        .put("builtin", p.builtin)
        .put("createdAt", p.createdAt)

    private fun parse(o: JSONObject?): CustomPlugin? {
        o ?: return null
        val trigger = o.optString("trigger", "")
        if (trigger.isBlank()) return null
        val btns = o.optJSONArray("buttons")
        val list = if (btns == null) listOf("刷新") else (0 until btns.length()).map { btns.optString(it) }.filter { it.isNotBlank() }
        return CustomPlugin(
            id = o.optString("id", UUID.randomUUID().toString().take(8)),
            name = o.optString("name", trigger),
            trigger = trigger,
            usage = o.optString("usage", ""),
            desc = o.optString("desc", ""),
            enabled = o.optBoolean("enabled", true),
            source = o.optString("source", CustomPlugin.SOURCE_WEATHER),
            url = o.optString("url", ""),
            style = o.optString("style", ""),
            buttons = list,
            builtin = o.optBoolean("builtin", false),
            createdAt = o.optLong("createdAt", System.currentTimeMillis())
        )
    }
}

/**
 * 让模型根据一句话需求写出插件定义。
 *
 * 只允许四种数据来源，模型不可能凭空造出「执行任意代码」的插件；
 * 生成的 JSON 若不合规（缺 trigger、来源不认识）会被判失败并让用户重说。
 */
class PluginDesigner(private val container: AppContainer) {

    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .build()

    private val system = """
你是 AstrLocal 的插件生成器。用户会用一句中文描述他想要的机器人插件，你要输出**一个 JSON 对象**，不要输出任何解释、不要加代码块围栏。

字段：
- name: 插件名（2-6 个汉字）
- trigger: 指令，必须以 / 开头、不带空格，例如 /天气、/汇率、/单词
- usage: 用户只发指令没带参数时展示的提示，一句话，含示例
- desc: 这个插件做什么，一句话
- source: 数据来源，只能取以下之一
    "weather" 真实天气（已内置 Open-Meteo，无需 key，适合天气类）
    "search"  联网搜索（适合新闻、价格、实时信息）
    "model"   模型自己回答（适合翻译、解释、创作，不需要联网）
    "http"    调用一个公开 HTTP 接口（必须同时给 url，用 {q} 表示用户输入的参数）
- url: 仅 source=http 时填写，公开的 JSON 接口，含 {q} 占位符，例如 https://api.example.com/x?q={q}
- style: 给模型看的回答风格要求，例如「先用一句话给结论，再列三条要点，不要超过 120 字」
- buttons: 字符串数组，回答下方的按钮，通常 ["刷新"] 或 ["刷新","复制"]，最多 2 个

只输出 JSON。示例：
{"name":"天气","trigger":"/天气","usage":"请输入 /天气 城市，例如 /天气 舟山市","desc":"查真实天气","source":"weather","url":"","style":"先用一句话说结论，再列温度/体感/湿度/风","buttons":["刷新","复制"]}
""".trimIndent()

    suspend fun design(requirement: String): Result<CustomPlugin> = withContext(Dispatchers.IO) {
        runCatching {
            val raw = ask(requirement)
            val json = firstJson(raw) ?: error("模型没有给出 JSON，再试一次或换个说法")
            parsePlugin(json)
        }
    }

    private suspend fun ask(requirement: String): String {
        val remote = container.activeRemote
        if (remote != null) {
            val sb = StringBuilder()
            val text = container.remote.chat(
                ep = remote,
                systemPrompt = system,
                messages = listOf("user" to requirement),
                temperature = 0.3f,
                maxTokens = 420,
                onToken = { sb.append(it) }
            )
            val out = text.ifBlank { sb.toString() }
            if (out.isNotBlank()) return out
        }

        val settings = container.settings.value
        val prompt = listOf(
            com.astrlocal.ai.core.ChatMessage(role = "user", content = requirement)
        )
        var out = ""
        runCatching {
            container.engine.generate(prompt, settings.copy(maxTokens = 420, temperature = 0.3f, systemPrompt = system)) { }
        }.onSuccess { out = it.first }
        if (out.isBlank()) error("还没有可用的模型，先在「模型」页载入一个，或添加云端模型")
        return out
    }

    private fun parsePlugin(json: String): CustomPlugin {
        val o = JSONObject(json)
        val trigger = o.optString("trigger", "").trim()
        require(trigger.startsWith("/")) { "指令必须以 / 开头" }
        require(!trigger.contains(' ')) { "指令里不能有空格" }
        val source = o.optString("source", CustomPlugin.SOURCE_MODEL)
        require(CustomPlugin.SOURCES.any { it.first == source }) { "不认识的数据来源：$source" }
        val url = o.optString("url", "")
        if (source == CustomPlugin.SOURCE_HTTP) require(url.startsWith("http")) { "source=http 时需要一个公开的 http 地址" }

        val btnsArr = o.optJSONArray("buttons")
        val buttons = if (btnsArr == null) listOf("刷新")
        else (0 until btnsArr.length()).map { btnsArr.optString(it) }.filter { it.isNotBlank() }.take(2)

        return CustomPlugin(
            name = o.optString("name", trigger.removePrefix("/")),
            trigger = trigger,
            usage = o.optString("usage", "请输入 $trigger 参数"),
            desc = o.optString("desc", ""),
            source = source,
            url = url,
            style = o.optString("style", ""),
            buttons = buttons.ifEmpty { listOf("刷新") }
        )
    }

    /** 取第一个括号配平的 JSON 对象（模型偶尔会包一层说明文字或代码围栏）。 */
    private fun firstJson(raw: String): String? {
        val start = raw.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inStr = false
        var esc = false
        for (i in start until raw.length) {
            val c = raw[i]
            if (inStr) {
                when {
                    esc -> esc = false
                    c == '\\' -> esc = true
                    c == '"' -> inStr = false
                }
                continue
            }
            when (c) {
                '"' -> inStr = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return raw.substring(start, i + 1)
                }
            }
        }
        return null
    }

    @Suppress("unused")
    private fun postJson(url: String, body: String): String? = runCatching {
        val req = Request.Builder()
            .url(url)
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(req).execute().use { it.body.string() }
    }.getOrNull()
}

/** 消息里标记「这条回答带插件按钮」：meta = "#p#<pluginId>#<按钮1,按钮2>"。 */
object PluginMeta {
    private const val PREFIX = "#p#"

    fun encode(pluginId: String, buttons: List<String>, extra: String = ""): String {
        val head = PREFIX + pluginId + "#" + buttons.joinToString(",")
        return if (extra.isBlank()) head else "$head·$extra"
    }

    fun decode(meta: String): Pair<String, List<String>>? {
        if (!meta.startsWith(PREFIX)) return null
        val body = meta.removePrefix(PREFIX).substringBefore('·')
        val id = body.substringBefore('#')
        val btns = body.substringAfter('#', "").split(',').filter { it.isNotBlank() }
        return id to btns
    }

    fun strip(meta: String): String {
        if (!meta.startsWith(PREFIX)) return meta
        val rest = meta.substringAfter('·', "")
        return rest
    }
}
