package com.astrlocal.ai.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** 一条检索结果：标题、链接、摘要（都已去掉 HTML 标签，可以直接拼进提示词）。 */
data class WebHit(val title: String, val url: String, val snippet: String)

/**
 * 联网检索配置。
 * provider 见 [WebProviders.all]；tavily / brave 需要 apiKey，searx 需要 instance，duckduckgo 什么都不用填。
 */
data class SearchConfig(
    val provider: String = "duckduckgo",   // "duckduckgo" | "searx" | "tavily" | "brave"
    val apiKey: String = "",
    val instance: String = ""              // for searx: e.g. "https://searx.be"
)

/** provider 清单与密钥说明，设置页直接拿来渲染。 */
object WebProviders {

    /** provider id 到中文显示名，顺序即下拉框顺序。 */
    val all: List<Pair<String, String>> = listOf(
        "duckduckgo" to "DuckDuckGo（免密钥）",
        "searx" to "SearXNG 实例（免密钥）",
        "tavily" to "Tavily（免费 1000 次/月）",
        "brave" to "Brave Search（免费 2000 次/月）"
    )

    /** 该 provider 需要填什么，显示在密钥输入框下面；免密钥的明确说"无需密钥"。 */
    fun keyHint(provider: String): String = when (provider.lowercase()) {
        "duckduckgo" -> "无需密钥"
        "searx" -> "无需密钥，只需填写实例地址，例如 https://searx.be（实例需开启 JSON 接口）"
        "tavily" -> "需要 Tavily API Key（通常以 tvly- 开头），在 tavily.com 注册即可，免费额度每月 1000 次"
        "brave" -> "需要 Brave Search API Key，在 api.search.brave.com 申请，免费额度每月 2000 次"
        else -> "无需密钥"
    }
}

/**
 * 联网检索。四种 provider 走同一入口，任何异常都吞掉并返回空列表 —— 检索是"锦上添花"，
 * 绝不能因为它把整轮对话搞崩。
 */
class WebSearch(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()
) {

    // 用移动端 UA：DuckDuckGo 对桌面 UA 的 html 页面会给验证码
    private val ua =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36"

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    /** 检索入口。永不抛异常；失败或没有结果都返回空列表，最多返回 [limit] 条。 */
    suspend fun search(query: String, cfg: SearchConfig, limit: Int = 5): List<WebHit> {
        if (query.isBlank() || limit <= 0) return emptyList()
        return withContext(Dispatchers.IO) {
            runCatching {
                when (cfg.provider.lowercase()) {
                    "searx" -> searx(query, cfg, limit)
                    "tavily" -> tavily(query, cfg, limit)
                    "brave" -> brave(query, cfg, limit)
                    // 未知 provider 回落到免密钥的 DuckDuckGo，总比直接没结果好
                    else -> duckduckgo(query, limit)
                }
            }.getOrElse { e ->
                // 协程取消必须继续往上抛，否则 withContext 会吞掉取消信号
                if (e is CancellationException) throw e
                emptyList()
            }.take(limit)
        }
    }

    // ---------------------------------------------------------------- DuckDuckGo

    private fun duckduckgo(query: String, limit: Int): List<WebHit> {
        val form = FormBody.Builder().add("q", query).build()
        val req = Request.Builder()
            .url("https://html.duckduckgo.com/html/")
            .header("User-Agent", ua)
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .post(form)
            .build()
        val html = http.newCall(req).execute().use { r ->
            if (r.isSuccessful) r.body.string() else null
        } ?: return emptyList()
        return parseDuckDuckGo(html, limit)
    }

    /**
     * 只靠正则刨 html 页面（没有 jsoup 依赖）：
     * 结果链接是 `<a rel="nofollow" class="result__a" href="...">TITLE</a>`，
     * 摘要是 `<a class="result__snippet" ...>SNIPPET</a>`，两者按出现位置配对。
     */
    private fun parseDuckDuckGo(html: String, limit: Int): List<WebHit> {
        val linkRe = Regex(
            """<a\b([^>]*class="[^"]*result__a[^"]*"[^>]*)>(.*?)</a>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        // 摘要的容器可能是 <a>，也可能被 DDG 换成 <div>/<td>，所以标签名用匹配组 + 反向引用
        val snippetRe = Regex(
            """<([a-zA-Z]+)\b[^>]*class="[^"]*result__snippet[^"]*"[^>]*>(.*?)</\1>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        val hrefRe = Regex("""href\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)

        // (起始下标, 已解码链接, 标题)
        val links = linkRe.findAll(html).mapNotNull { m ->
            val href = hrefRe.find(m.groupValues[1])?.groupValues?.get(1).orEmpty()
            val title = clean(m.groupValues[2])
            if (href.isBlank() || title.isEmpty()) null
            else Triple(m.range.first, unwrapDdg(href), title)
        }.toList()
        if (links.isEmpty()) return emptyList()

        val snippets = snippetRe.findAll(html)
            .map { it.range.first to clean(it.groupValues[2]) }
            .toList()

        val out = ArrayList<WebHit>(limit)
        for ([i, link] in links.withIndex()) {
            if (out.size >= limit) break
            val nextAt = links.getOrNull(i + 1)?.first ?: Int.MAX_VALUE
            // 只认"本条的链接之后、下一条链接之前"的摘要，避免串行错位
            val snippet = snippets.firstOrNull { it.first > link.first && it.first < nextAt }?.second.orEmpty()
            out += WebHit(link.third, link.second, snippet)
        }
        return out
    }

    /** 结果链接常被包成 `//duckduckgo.com/l/?uddg=<urlencoded>` 的跳转，这里把真实地址解出来。 */
    private fun unwrapDdg(href: String): String {
        val s = when {
            href.startsWith("//") -> "https:$href"
            href.startsWith("/") -> "https://duckduckgo.com$href"
            else -> href
        }
        val marker = "uddg="
        val at = s.indexOf(marker)
        if (at < 0) return s
        val tail = s.substring(at + marker.length)
        val amp = tail.indexOf('&')
        val enc = if (amp >= 0) tail.substring(0, amp) else tail
        if (enc.isBlank()) return s
        return runCatching { URLDecoder.decode(enc, "UTF-8") }.getOrDefault(s)
    }

    // ---------------------------------------------------------------------- SearX

    private fun searx(query: String, cfg: SearchConfig, limit: Int): List<WebHit> {
        var base = cfg.instance.trim().trimEnd('/')
        if (base.isBlank()) base = "https://searx.be"
        else if (!base.startsWith("http://") && !base.startsWith("https://")) base = "https://$base"
        val url = "$base/search?q=${enc(query)}&format=json"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", ua)
            .header("Accept", "application/json")
            .get()
            .build()
        val text = http.newCall(req).execute().use { r ->
            if (r.isSuccessful) r.body.string() else null
        } ?: return emptyList()
        // 不少实例把 JSON 接口关了，会返回 html —— JSONObject 解析失败就当没有结果
        val arr = runCatching { JSONObject(text).optJSONArray("results") }.getOrNull()
            ?: return emptyList()
        return collect(arr, limit, "title", "url", "content")
    }

    // --------------------------------------------------------------------- Tavily

    private fun tavily(query: String, cfg: SearchConfig, limit: Int): List<WebHit> {
        val key = cfg.apiKey.trim()
        if (key.isEmpty()) return emptyList()
        val payload = JSONObject()
            .put("api_key", key)
            .put("query", query)
            .put("max_results", limit.coerceIn(1, 20))   // Tavily 上限 20
            .put("search_depth", "basic")
            .toString()
        val req = Request.Builder()
            .url("https://api.tavily.com/search")
            .header("Accept", "application/json")
            .post(payload.toRequestBody(jsonType))
            .build()
        val text = http.newCall(req).execute().use { r ->
            if (r.isSuccessful) r.body.string() else null
        } ?: return emptyList()
        val arr = runCatching { JSONObject(text).optJSONArray("results") }.getOrNull()
            ?: return emptyList()
        return collect(arr, limit, "title", "url", "content")
    }

    // ---------------------------------------------------------------------- Brave

    private fun brave(query: String, cfg: SearchConfig, limit: Int): List<WebHit> {
        val key = cfg.apiKey.trim()
        if (key.isEmpty()) return emptyList()
        val count = limit.coerceIn(1, 20)                // Brave 上限 20
        val url = "https://api.search.brave.com/res/v1/web/search?q=${enc(query)}&count=$count"
        val req = Request.Builder()
            .url(url)
            .header("X-Subscription-Token", key)
            .header("Accept", "application/json")
            .get()
            .build()
        val text = http.newCall(req).execute().use { r ->
            if (r.isSuccessful) r.body.string() else null
        } ?: return emptyList()
        val arr = runCatching {
            JSONObject(text).optJSONObject("web")?.optJSONArray("results")
        }.getOrNull() ?: return emptyList()
        return collect(arr, limit, "title", "url", "description")
    }

    // --------------------------------------------------------------------- 公共

    /** searx / tavily / brave 的 results[] 字段名不同，结构一样，用同一段代码取。 */
    private fun collect(
        arr: JSONArray,
        limit: Int,
        titleKey: String,
        urlKey: String,
        snippetKey: String
    ): List<WebHit> {
        val out = ArrayList<WebHit>(limit)
        for (i in 0 until arr.length()) {
            if (out.size >= limit) break
            val o = arr.optJSONObject(i) ?: continue
            val url = o.optString(urlKey).trim()
            if (url.isEmpty()) continue
            val title = clean(o.optString(titleKey)).ifBlank { url }
            out += WebHit(title, url, clean(o.optString(snippetKey)))
        }
        return out
    }

    private fun enc(s: String): String = runCatching {
        URLEncoder.encode(s, "UTF-8")
    }.getOrDefault(s)

    private val tagRe = Regex("<[^>]*>")
    private val wsRe = Regex("\\s+")

    /** 去标签 + 解常用实体 + 压空白，得到能直接塞进提示词的单行文本。 */
    private fun clean(raw: String): String {
        val noTag = tagRe.replace(raw, " ")
        val text = noTag
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#x27;", "'")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")            // 放最后，避免二次解码
        return text.replace(wsRe, " ").trim()
    }

    private fun clip(s: String, max: Int): String =
        if (s.length <= max) s else s.substring(0, max).trimEnd() + "…"

    /**
     * 拼成给模型看的紧凑中文块。没有结果时返回空串，由调用方决定要不要注入。
     * 单条摘要截到 240 字，整块控制在 1800 字左右（超出就丢掉后面的条目）。
     * query 参数不写进正文：调用方通常已经把用户问题放在提示词里了，这里重复会浪费上下文。
     */
    fun formatForPrompt(query: String, hits: List<WebHit>): String {
        if (hits.isEmpty()) return ""
        val header = "【联网搜索结果】"
        val footer = "（以上为检索结果，引用时注明编号，不要编造未出现的事实）"
        val budget = 1800 - header.length - footer.length - 2

        val body = StringBuilder()
        var used = 0
        var n = 0
        for ((title, url, snippet) in hits) {
            val title = clip(title.trim().ifBlank { url }, 120)
            val snippet = clip(snippet.trim(), 240)
            val line = buildString {
                append(n + 1).append(". ").append(title)
                if (snippet.isNotEmpty()) append(" — ").append(snippet)
                append('\n').append("   ").append(url)
            }
            if (n > 0 && used + line.length + 1 > budget) break
            body.append(line).append('\n')
            used += line.length + 1
            n++
        }
        if (n == 0) return ""
        return header + "\n" + body.toString().trimEnd('\n') + "\n" + footer
    }
}
