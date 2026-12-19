package com.astrlocal.ai.core

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** A model that lives on another machine: a cloud provider, or a phone/PC on the LAN. */
data class RemoteEndpoint(
    val id: String,
    val name: String,
    val baseUrl: String,        // stored WITHOUT trailing slash, e.g. "https://api.openai.com/v1"
    val apiKey: String = "",
    val model: String = "local",
    val source: String = "cloud",   // "cloud" | "lan" | "pair"
    val addedAt: Long = System.currentTimeMillis()
) {
    /** One list row title: name plus host; falls back to the host when the name is blank. */
    val display: String get() = if (name.isBlank()) hostLabel else "$name · $hostLabel"

    /**
     * 列表行的标题：有具体模型时是「名称 · 模型名」。一个服务商可以挂好几个模型，
     * 只有把模型名摆在标题里，用户才能在下拉里分清是 gpt-4o 还是 gpt-4o-mini；
     * model 为空或 "local"（= 让服务端决定）时退回名称/主机，和旧列表观感保持一致。
     */
    val label: String
        get() = if (model.isBlank() || model == "local") {
            name.ifBlank { hostLabel }
        } else {
            "${name.ifBlank { hostLabel }} · $model"
        }

    val isLan: Boolean get() = source != "cloud"

    /** Host with port, no scheme and no path — "api.openai.com" or "192.168.1.5:8100". */
    val hostLabel: String get() = hostOf(baseUrl)

    companion object {
        /** 同上，但对一个还没成型的地址也能用（对话框里填到一半时算默认显示名）。 */
        fun hostOf(url: String): String {
            val raw = url.trim()
            val afterScheme = if (raw.contains("://")) raw.substringAfter("://") else raw
            val host = afterScheme.substringBefore('/').substringBefore('?')
            return host.ifBlank { raw }
        }

        /**
         * 规整用户输入的地址：去空白、去结尾斜杠；只有"主机后面没有路径段"时才补 /v1，
         * 这样 "https://x/v1" 原样保留，"http://192.168.1.5:8100" 变成 ".../v1"。
         */
        fun sanitizeBase(url: String): String {
            val t = url.trim().trimEnd('/')
            if (t.isEmpty()) return t
            val schemeAt = t.indexOf("://")
            // 从 scheme 之后开始找第一个 '/'：找不到就说明只有主机，没有路径段
            val pathAt = if (schemeAt >= 0) t.indexOf('/', schemeAt + 3) else t.indexOf('/')
            return if (pathAt < 0) "$t/v1" else t
        }

        /**
         * 稳定 id。先 sanitizeBase 再取哈希，所以 "http://x" 和 "http://x/" 落到同一个 id，
         * 同一台机器反复添加不会长出多条记录。
         */
        fun guessId(baseUrl: String): String =
            "remote-" + Integer.toHexString(sanitizeBase(baseUrl).hashCode()).take(8)

        /**
         * 同一 baseUrl + 模型名稳定得到同一个 id —— 一个服务商可以挂多个模型，各占一条记录，
         * 聊天页因此能把它们当成不同的「模型」切换。
         *
         * model 为空或 "local"（语义是"让服务端决定"）时退回只按地址算的老规则，
         * 所以升级前存的旧记录 id 不会变，也就不会在列表里重复出现。
         */
        fun guessId(baseUrl: String, model: String): String {
            val m = model.trim()
            if (m.isEmpty() || m == "local") return guessId(baseUrl)
            val key = sanitizeBase(baseUrl) + "#" + m
            return "remote-" + Integer.toHexString(key.hashCode()).take(8)
        }
    }
}

/**
 * 远端端点清单。整份列表写成一个小 json（filesDir/remotes.json），
 * 每次改动整文件重写 —— 文件只有几百字节，不值得做增量落盘。
 */
class RemoteStore(context: Context) {

    private val file = File(context.filesDir, "remotes.json")

    private val _endpoints = MutableStateFlow<List<RemoteEndpoint>>(emptyList())
    val endpoints: StateFlow<List<RemoteEndpoint>> = _endpoints.asStateFlow()

    /** 在线状态只活在内存里：它是一次探测的结论，重启后重新探测即可。 */
    private val online = mutableMapOf<String, Boolean>()

    init {
        load()
    }

    fun upsert(ep: RemoteEndpoint) {
        val cur = _endpoints.value
        // 命中同 id 就原位替换（保持列表顺序），否则追加到末尾
        _endpoints.value = if (cur.any { it.id == ep.id }) {
            cur.map { if (it.id == ep.id) ep else it }
        } else {
            cur + ep
        }
        persist()
    }

    /**
     * 批量写入：一次请求拉出 5 个模型就是 5 条记录，逐条 upsert 会把整个 json 重写 5 遍，
     * 中间还会让 UI 闪 4 次中间态。这里合并完只写一次盘。
     */
    fun upsertMany(eps: List<RemoteEndpoint>) {
        if (eps.isEmpty()) return
        val merged = _endpoints.value.toMutableList()
        eps.forEach { ep ->
            val at = merged.indexOfFirst { it.id == ep.id }
            if (at >= 0) merged[at] = ep else merged.add(ep)
        }
        _endpoints.value = merged
        persist()
    }

    fun remove(id: String) {
        online.remove(id)
        _endpoints.value = _endpoints.value.filterNot { it.id == id }
        persist()
    }

    fun find(id: String): RemoteEndpoint? = _endpoints.value.firstOrNull { it.id == id }

    fun setOnline(id: String, online: Boolean) {
        this.online[id] = online
    }

    /** null = 还没探测过（UI 显示灰点，而不是"离线"）。 */
    fun onlineOf(id: String): Boolean? = online[id]

    // ------------------------------------------------------------------ persist

    private fun load() {
        if (!file.exists()) return
        val list = runCatching {
            val arr = JSONObject(file.readText()).optJSONArray("endpoints") ?: JSONArray()
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val base = o.optString("baseUrl").trimEnd('/')
                    if (base.isBlank()) continue
                    val id = o.optString("id").ifBlank { RemoteEndpoint.guessId(base) }
                    add(
                        RemoteEndpoint(
                            id = id,
                            name = o.optString("name").ifBlank { id },
                            baseUrl = base,
                            apiKey = o.optString("apiKey", ""),
                            model = o.optString("model", "local").ifBlank { "local" },
                            source = o.optString("source", "cloud").ifBlank { "cloud" },
                            addedAt = o.optLong("addedAt", 0L)
                        )
                    )
                }
            }
        }.getOrElse { emptyList() }
        _endpoints.value = list
    }

    private fun persist() {
        runCatching {
            val arr = JSONArray()
            _endpoints.value.forEach { e ->
                arr.put(
                    JSONObject()
                        .put("id", e.id)
                        .put("name", e.name)
                        .put("baseUrl", e.baseUrl)
                        .put("apiKey", e.apiKey)
                        .put("model", e.model)
                        .put("source", e.source)
                        .put("addedAt", e.addedAt)
                )
            }
            file.writeText(JSONObject().put("endpoints", arr).toString())
        }
    }
}

/**
 * 问一个 OpenAI 兼容服务「你有哪些模型」，给「拉取可用模型」用。
 *
 * 不走 RemoteClient：那一套的 models() 失败一律吞成空表（探测场景需要这样），
 * 而这里必须把失败原因原样抛给用户 —— "401 密钥不对" 和 "404 路径不对" 是两种完全不同的
 * 修法，UI 要能把它们分开显示。
 *
 * 各家 /models 的位置不统一（官方是 /v1/models，有的中转站直接 /models，少数回 /model），
 * 所以按顺序试，谁先成功用谁。
 */
object RemoteDiscovery {

    /** 一次最多收 500 个，够用且不会被某个巨长的列表把下拉框打爆。 */
    private const val MAX_MODELS = 500

    /** 错误体只留前 200 字：够认出 "invalid api key"，又不至于把整页 html 塞进对话框。 */
    private const val SNIPPET = 200

    /** 单次请求封顶 15 秒；三条候选串行，最坏也就 45 秒，对话框里有转圈提示。 */
    private val http: OkHttpClient by lazy {
        ModelScope.http.newBuilder().callTimeout(15, TimeUnit.SECONDS).build()
    }

    /**
     * 候选地址。base 已经 sanitize 过（只有主机时会补 /v1），所以这里要防 /v1/v1/models：
     * base 以 /v1 结尾时第二条直接不存在。
     */
    fun candidateUrls(baseUrl: String): List<String> {
        val base = RemoteEndpoint.sanitizeBase(baseUrl).trimEnd('/')
        if (base.isEmpty()) return emptyList()
        return if (base.endsWith("/v1", ignoreCase = true)) {
            listOf("$base/models", "$base/model")
        } else {
            listOf("$base/models", "$base/v1/models", "$base/model")
        }
    }

    /**
     * 依次问三条地址，返回去重排序后的模型 id。
     *
     * 成功但列表为空（服务确实不说话）时返回空表，让 UI 建议手填；
     * 三条全失败才抛 [IOException]，消息里带每次尝试的 HTTP 码与响应体片段。
     */
    suspend fun discoverModels(baseUrl: String, apiKey: String): List<String> =
        withContext(Dispatchers.IO) {
            val urls = candidateUrls(baseUrl)
            if (urls.isEmpty()) throw IOException("接口地址为空")
            val failures = mutableListOf<String>()
            var anySuccess = false

            for (url in urls) {
                try {
                    val ids = fetch(url, apiKey)
                    anySuccess = true
                    if (ids.isNotEmpty()) return@withContext ids
                } catch (c: CancellationException) {
                    throw c                       // 用户关掉对话框就立刻停，不要等超时
                } catch (t: Throwable) {
                    failures += "$url → ${t.message ?: t.javaClass.simpleName}"
                }
            }

            if (anySuccess) return@withContext emptyList()
            throw IOException("列模型失败：\n" + failures.joinToString("\n"))
        }

    /** 单次请求：2xx 解析，其余抛带码和片段的 IOException。 */
    private fun fetch(url: String, apiKey: String): List<String> {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .get()
        // key 为空就不带 Authorization：本地服务会把 "Bearer " 当成错误凭证
        if (apiKey.isNotBlank()) builder.header("Authorization", "Bearer ${apiKey.trim()}")

        http.newCall(builder.build()).execute().use { resp ->
            val body = runCatching { resp.body?.string() }.getOrNull().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code} ${snippet(body)}".trim())
            }
            return parseModels(body)
        }
    }

    /**
     * 三种常见形状都认：
     *   {"data":[{"id":"gpt-4o"}]}   OpenAI 官方与绝大多数中转站
     *   {"models":[{"name":"qwen"}]} 少数代理（ollama 的一些网关）
     *   ["a","b"]                    最简的裸数组
     * 去重后按字母序排，最多 [MAX_MODELS] 个。
     */
    fun parseModels(body: String): List<String> {
        val text = body.trim().removePrefix("\uFEFF")
        if (text.isEmpty()) return emptyList()
        val ids = linkedSetOf<String>()

        runCatching {
            if (text.startsWith("[")) {
                val arr = JSONArray(text)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i)
                    val id = if (o != null) {
                        o.optString("id").ifBlank { o.optString("name") }
                    } else {
                        arr.optString(i)
                    }
                    if (id.isNotBlank()) ids += id.trim()
                }
            } else {
                val root = JSONObject(text)
                val arr = root.optJSONArray("data")
                    ?: root.optJSONArray("models")
                    ?: JSONArray()
                for (i in 0 until arr.length()) {
                    // 不用 continue：这一层在 runCatching 的 inline lambda 里，break/continue 不可用
                    val o = arr.optJSONObject(i)
                    if (o != null) {
                        val id = o.optString("id").ifBlank { o.optString("name") }
                        if (id.isNotBlank()) ids += id.trim()
                    }
                }
            }
        }.getOrElse {
            // 2xx 但回的是 html / 别的 json 形状：当作「没有模型」，不当作错误
            return emptyList()
        }

        return ids.sortedBy { it.lowercase() }.take(MAX_MODELS)
    }

    /** 空白压成单空格再去头尾，避免多行 html 把对话框撑成十行。 */
    private fun snippet(body: String): String =
        body.replace(Regex("\\s+"), " ").trim().take(SNIPPET)
}

/**
 * OpenAI 兼容的远端调用。三条路径的失败姿势不同：probe 只回 true/false，
 * models 失败回空表，只有 chat 把错误抛出来交给 UI 显示。
 */
class RemoteClient(private val http: OkHttpClient = DEFAULT) {

    /** 探测专用：总时长 8 秒封顶，局域网里连不上的机器不该让界面干等。 */
    private val probeHttp: OkHttpClient by lazy {
        http.newBuilder().callTimeout(8, TimeUnit.SECONDS).build()
    }

    /** 列模型也压一个上限，避免半死的服务把协程一直挂住。 */
    private val listHttp: OkHttpClient by lazy {
        http.newBuilder().callTimeout(20, TimeUnit.SECONDS).build()
    }

    suspend fun probe(ep: RemoteEndpoint): Boolean = withContext(Dispatchers.IO) {
        try {
            probeHttp.newCall(get(ep, "/models")).execute().use { it.isSuccessful }
        } catch (c: CancellationException) {
            throw c            // 取消必须透传，否则调用方就中断不了
        } catch (t: Throwable) {
            false
        }
    }

    suspend fun models(ep: RemoteEndpoint): List<String> = withContext(Dispatchers.IO) {
        try {
            listHttp.newCall(get(ep, "/models")).execute().use { resp ->
                if (!resp.isSuccessful) return@use emptyList<String>()
                // 2xx 但没有 data 数组（有的服务回 html 或空对象）→ 当作没有模型，不报错
                RemoteDiscovery.parseModels(resp.body?.string().orEmpty())
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            emptyList()
        }
    }

    suspend fun chat(
        ep: RemoteEndpoint,
        systemPrompt: String,
        messages: List<Pair<String, String>>,   // role to content, oldest first
        temperature: Float,
        maxTokens: Int,
        onToken: (String) -> Unit,
        imageDataUrl: String? = null            // 给了就按 OpenAI 的 image_url 多模态格式发
    ): String = withContext(Dispatchers.IO) {
        val payload = JSONObject()
            .put(
                "messages",
                JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", systemPrompt))
                    messages.forEachIndexed { i, (role, content) ->
                        val last = i == messages.lastIndex
                        if (last && imageDataUrl != null && role == "user") {
                            // 图文混排：一段文字 + 一张图
                            put(
                                JSONObject().put("role", role).put(
                                    "content",
                                    JSONArray()
                                        .put(JSONObject().put("type", "text").put("text", content))
                                        .put(
                                            JSONObject()
                                                .put("type", "image_url")
                                                .put("image_url", JSONObject().put("url", imageDataUrl))
                                        )
                                )
                            )
                        } else {
                            put(JSONObject().put("role", role).put("content", content))
                        }
                    }
                }
            )
            .put("temperature", temperature.toDouble())
            .put("max_tokens", maxTokens)
            .put("stream", true)

        // "local" 是「让服务端决定」的占位符，不能当成模型名发出去（有些服务直接 400）
        if (ep.model.isNotBlank() && ep.model != "local") payload.put("model", ep.model)

        http.newCall(post(ep, "/chat/completions", payload.toString())).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code}: ${errorSnippet(resp)}")
            }
            val source = resp.body?.source()
                ?: throw IllegalStateException("HTTP ${resp.code}: empty body")
            val out = StringBuilder()

            while (true) {
                // socket 读是阻塞的，一行检查一次取消信号是这里唯一能做到的"可中断"
                ensureActive()
                val line = source.readUtf8Line() ?: break
                val text = line.trim()
                if (text.isEmpty()) continue

                // 不认 stream 参数的服务会直接把整个 chat.completion 对象糊回来（可能就一行）
                if (text.startsWith("{")) {
                    val whole = extract(text)
                    if (whole.isNotEmpty()) {
                        out.append(whole)
                        onToken(whole)
                    }
                    continue
                }

                if (!text.startsWith("data:")) continue   // event:/id:/注释行一律忽略
                val data = text.removePrefix("data:").trim()
                if (data.isEmpty()) continue
                if (data == "[DONE]") break               // 流结束，后面不会再有正文
                val piece = extract(data)
                if (piece.isEmpty()) continue
                out.append(piece)
                onToken(piece)
            }
            out.toString()
        }
    }

    // ------------------------------------------------------------------- helpers

    private fun baseOf(ep: RemoteEndpoint): String = ep.baseUrl.trim().trimEnd('/')

    /** 没填 key 就不发 Authorization，免得本地服务把 "Bearer " 当成错误凭证。 */
    private fun Request.Builder.auth(ep: RemoteEndpoint): Request.Builder =
        if (ep.apiKey.isBlank()) this else header("Authorization", "Bearer ${ep.apiKey}")

    private fun get(ep: RemoteEndpoint, path: String): Request =
        Request.Builder().url(baseOf(ep) + path).auth(ep).get().build()

    private fun post(ep: RemoteEndpoint, path: String, body: String): Request =
        Request.Builder().url(baseOf(ep) + path).auth(ep)
            .post(body.toRequestBody(JSON_MEDIA))
            .build()

    /** 一帧里取正文：先 delta.content（流式），取不到再退到 message.content（整包）。 */
    private fun extract(json: String): String {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return ""
        val choice = root.optJSONArray("choices")?.optJSONObject(0) ?: return ""
        val delta = choice.optJSONObject("delta")?.optString("content").orEmpty()
        if (delta.isNotEmpty()) return delta
        return choice.optJSONObject("message")?.optString("content").orEmpty()
    }

    /** 错误响应最多留 300 字，别把整页 html 塞进异常消息。 */
    private fun errorSnippet(resp: Response): String {
        val src = runCatching { resp.body?.source() }.getOrNull() ?: return ""
        // peek 先试着读满 300 字节；响应更短会抛 EOF，那时再整段读一次（peek 没消费源）
        val text = runCatching { src.peek().readUtf8(300L) }
            .getOrElse { runCatching { src.readUtf8() }.getOrNull().orEmpty() }
        return text.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ').trim().take(300)
    }

    companion object {
        /**
         * 默认客户端：连接 20 s；读不设超时 —— 流式生成两帧之间可能长时间静默，
         * 读超时会把正常的长回答掐断。总时长也不封顶（生成可能有几分钟）。
         */
        val DEFAULT: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS)
            .build()

        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}