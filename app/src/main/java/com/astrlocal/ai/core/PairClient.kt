package com.astrlocal.ai.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/** 客户端侧：拿配对码去换一把 Key，并组成本地可用的 RemoteEndpoint。 */
object PairClient {

    private val JSON = "application/json; charset=utf-8".toMediaType()

    /**
     * @param host 对方地址，允许三种写法：`192.168.1.5`、`192.168.1.5:8100`、`http://192.168.1.5:8100`
     */
    suspend fun claim(
        http: OkHttpClient,
        host: String,
        code: String,
        fallbackName: String = "局域网模型"
    ): Result<RemoteEndpoint> = withContext(Dispatchers.IO) {
        runCatching {
            val base = normalizeHost(host)
            val body = JSONObject().put("code", code.trim()).toString()
            val req = Request.Builder()
                .url("$base/pair/claim")
                .post(body.toRequestBody(JSON))
                .build()
            http.newCall(req).execute().use { resp ->
                val text = resp.body.string()
                if (!resp.isSuccessful) {
                    val reason = runCatching { JSONObject(text).optJSONObject("error")?.optString("message") }
                        .getOrNull().orEmpty()
                    throw IllegalStateException(
                        (reason.ifBlank { "HTTP ${resp.code}" }) + "（${text.take(120)}）"
                    )
                }
                val json = JSONObject(text)
                val token = json.optString("token")
                if (token.isBlank()) throw IllegalStateException("对方没有返回 Key")
                val model = json.optString("model").ifBlank { "local" }
                val name = json.optString("name").ifBlank { fallbackName }
                RemoteEndpoint(
                    id = RemoteEndpoint.guessId(base),
                    name = name,
                    baseUrl = RemoteEndpoint.sanitizeBase(base),
                    apiKey = token,
                    model = model,
                    source = "pair"
                )
            }
        }
    }

    /** 补全 scheme 与默认端口，返回不带尾部斜杠、不带 /v1 的根地址。 */
    fun normalizeHost(raw: String): String {
        var s = raw.trim().removeSuffix("/")
        if (s.isEmpty()) throw IllegalStateException("请填写对方地址")
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "http://$s"
        val hasPort = Regex("://[^/]+:\\d+").containsMatchIn(s)
        if (!hasPort) {
            val hostPart = s.substringAfter("://").substringBefore("/")
            if (hostPart.isNotBlank() && !hostPart.contains(':')) s = "${s.substringBefore(hostPart)}$hostPart:8100"
        }
        return s.trimEnd('/')
    }
}
