package com.astrlocal.ai.core

import android.util.Log
import com.astrlocal.ai.core.engine.LlamaEngine
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicLong

/**
 * OpenAI-compatible HTTP surface. Mirrors the proxy.py that ships with the desktop llama
 * bundle: bearer auth, /v1/models, /v1/chat/completions with SSE passthrough.
 */
class ApiServer(
    private val store: SettingsStore,
    private val engine: LlamaEngine,
    private val pairing: Pairing? = null,
    private val appName: String = "AstrLocal"
) : NanoHTTPD("0.0.0.0", store.value.serverPort) {

    data class Status(val running: Boolean, val port: Int, val lanUrl: String, val localUrl: String, val requests: Long)

    private val counter = AtomicLong(0)
    private val startedAt = AtomicLong(0)

    val requests: Long get() = counter.get()
    val uptimeMs: Long get() = if (startedAt.get() == 0L) 0 else System.currentTimeMillis() - startedAt.get()

    val lanUrl: String
        get() = "http://${Net.localIpv4() ?: "127.0.0.1"}:${store.value.serverPort}"
    val localUrl: String get() = "http://127.0.0.1:${store.value.serverPort}"

    fun boot(): Boolean = runCatching {
        if (!isAlive) {
            start(SOCKET_READ_TIMEOUT, false)
            startedAt.set(System.currentTimeMillis())
            engine.log("API 服务已启动 :${store.value.serverPort}")
        }
        true
    }.getOrElse {
        engine.log("API 启动失败: ${it.message}")
        false
    }

    fun shutdown() {
        // 停服务失败不应影响后续清理，异常吞掉但要显式写出来。
        try {
            stop()
        } catch (_: Throwable) {
        }
        startedAt.set(0)
        engine.log("API 服务已停止")
    }

    // ------------------------------------------------------------------ routing

    override fun serve(session: IHTTPSession): Response {
        counter.incrementAndGet()
        val uri = session.uri.trimEnd('/').ifEmpty { "/" }

        if (session.method == Method.OPTIONS) {
            return cors(newFixedLengthResponse(Response.Status.OK, MIME_PLAINTEXT, ""))
        }

        val cfg = store.value
        // 配对相关接口必须在鉴权之前：对方手上还没有 Key
        if (uri == "/pair/info") {
            return cors(pairInfo())
        }
        if (uri == "/pair/claim" && session.method == Method.POST) {
            return cors(pairClaim(session))
        }
        if (cfg.requireKey && uri != "/" && uri != "/health") {
            val provided = extractKey(session)
            if (provided == null || !cfg.apiKeys.contains(provided)) {
                return cors(json(Response.Status.UNAUTHORIZED, errorJson("invalid api key", "invalid_request_error")))
            }
        }

        return cors(
            when (uri) {
                "/", "/index.html" -> landing()
                "/health" -> json(
                    Response.Status.OK,
                    JSONObject()
                        .put("status", "ok")
                        .put("model", modelId())
                        .put("name", appName)
                        .put("pair", pairing?.current() != null)
                )
                "/v1/models" -> models()
                "/v1/chat/completions" if session.method == Method.POST -> chatCompletions(session)
                "/v1/completions" if session.method == Method.POST -> completions(session)
                else -> json(Response.Status.NOT_FOUND, errorJson("unknown endpoint $uri", "not_found"))
            }
        )
    }

    /** GET /pair/info — 局域网发现用：告诉对方我是谁、有没有开配对。 */
    private fun pairInfo(): Response = json(
        Response.Status.OK,
        JSONObject()
            .put("app", appName)
            .put("name", appName)
            .put("model", modelId())
            .put("pairing", pairing?.current() != null)
            .put("requireKey", store.value.requireKey)
            .put("port", store.value.serverPort)
    )

    /** POST /pair/claim — 对方用配对码换一把 API Key。 */
    private fun pairClaim(session: IHTTPSession): Response {
        val p = pairing ?: return json(
            Response.Status.NOT_FOUND,
            errorJson("pairing disabled", "not_found")
        )
        val body = bodyJson(session)
        val code = body.optString("code").trim()
        if (code.isEmpty()) {
            return json(Response.Status.BAD_REQUEST, errorJson("missing code", "invalid_request_error"))
        }
        val key = p.claim(code) ?: return json(
            Response.Status.FORBIDDEN,
            errorJson("配对码错误或已过期，请在对方手机上重新生成", "invalid_request_error")
        )
        return json(
            Response.Status.OK,
            JSONObject()
                .put("ok", true)
                .put("token", key)
                .put("model", modelId())
                .put("name", appName)
                .put("baseUrl", "http://${Net.localIpv4() ?: "127.0.0.1"}:${store.value.serverPort}/v1")
        )
    }

    private fun bodyJson(session: IHTTPSession): JSONObject {
        val map = HashMap<String, String>()
        runCatching { session.parseBody(map) }
        val raw = map["postData"].orEmpty()
        return runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
    }

    private fun extractKey(session: IHTTPSession): String? {
        val auth = session.headers["authorization"]
        if (auth != null && auth.startsWith("Bearer ", ignoreCase = true)) {
            return auth.substring(7).trim()
        }
        session.headers["x-api-key"]?.let { return it.trim() }
        session.parameters["key"]?.firstOrNull()?.let { return it.trim() }
        return null
    }

    private fun modelId(): String = store.value.activeModelId.ifBlank { "local" }

    // ------------------------------------------------------------------ endpoints

    private fun landing(): Response {
        val html = """
            <!doctype html><meta charset="utf-8"><title>AstrLocal API</title>
            <style>body{background:#080b12;color:#e7ebf5;font:15px/1.6 -apple-system,system-ui,sans-serif;padding:32px}
            code{background:#131a27;padding:2px 6px;border-radius:6px;color:#8de6d8}
            h1{font-weight:600;letter-spacing:-.5px} a{color:#9d8bff}</style>
            <h1>AstrLocal · 本地模型 API</h1>
            <p>模型：<code>${modelId()}</code></p>
            <p>兼容 OpenAI 协议：<code>POST /v1/chat/completions</code> · <code>GET /v1/models</code></p>
            <p>鉴权：<code>Authorization: Bearer &lt;你的 API Key&gt;</code></p>
        """.trimIndent()
        return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", html)
    }

    private fun models(): Response {
        val arr = JSONArray().put(
            JSONObject()
                .put("id", modelId())
                .put("object", "model")
                .put("created", System.currentTimeMillis() / 1000)
                .put("owned_by", "astrlocal")
        )
        return json(Response.Status.OK, JSONObject().put("object", "list").put("data", arr))
    }

    private fun chatCompletions(session: IHTTPSession): Response {
        val body = readBody(session) ?: return json(
            Response.Status.BAD_REQUEST, errorJson("empty body", "invalid_request_error")
        )

        val parsed = runCatching { JSONObject(body) }.getOrNull()
            ?: return json(Response.Status.BAD_REQUEST, errorJson("invalid json", "invalid_request_error"))

        val st = engine.state.value
        if (!st.loaded) {
            return json(Response.Status.SERVICE_UNAVAILABLE, errorJson("no model loaded", "server_error"))
        }
        if (st.busy) {
            return json(Response.Status.CONFLICT, errorJson("model busy, retry later", "server_error"))
        }

        val cfg = store.value
        val msgs = mutableListOf<ChatMessage>()
        val arr = parsed.optJSONArray("messages") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i) ?: continue
            val role = m.optString("role", "user")
            val content = m.optString("content", "")
            if (content.isNotEmpty()) msgs += ChatMessage(role = role, content = content)
        }
        if (msgs.isEmpty()) {
            return json(Response.Status.BAD_REQUEST, errorJson("messages is empty", "invalid_request_error"))
        }

        val settings = cfg.copy(
            maxTokens = parsed.optInt("max_tokens", cfg.maxTokens).coerceIn(1, 4096),
            temperature = parsed.optDouble("temperature", cfg.temperature.toDouble()).toFloat(),
            topP = parsed.optDouble("top_p", cfg.topP.toDouble()).toFloat(),
            systemPrompt = "" // system prompt comes from the request itself
        )

        val stream = parsed.optBoolean("stream", false)
        return if (stream) streamResponse(settings, msgs) else blockingResponse(settings, msgs)
    }

    /** Legacy /v1/completions — map "prompt" onto a single user turn. */
    private fun completions(session: IHTTPSession): Response {
        val body = readBody(session) ?: return json(
            Response.Status.BAD_REQUEST, errorJson("empty body", "invalid_request_error")
        )
        val parsed = runCatching { JSONObject(body) }.getOrNull()
            ?: return json(Response.Status.BAD_REQUEST, errorJson("invalid json", "invalid_request_error"))
        val prompt = parsed.optString("prompt", "")
        if (prompt.isBlank()) {
            return json(Response.Status.BAD_REQUEST, errorJson("prompt is empty", "invalid_request_error"))
        }
        val st = engine.state.value
        if (!st.loaded) {
            return json(Response.Status.SERVICE_UNAVAILABLE, errorJson("no model loaded", "server_error"))
        }
        val base = store.value
        val cfg = base.copy(maxTokens = parsed.optInt("max_tokens", base.maxTokens))
        val msgs = listOf(ChatMessage(role = "user", content = prompt))
        return blockingResponse(cfg, msgs)
    }

    private fun blockingResponse(settings: Settings, msgs: List<ChatMessage>): Response {
        val text = runBlocking {
            engine.generate(msgs, settings) { }
        }
        val payload = JSONObject()
            .put("id", "chatcmpl-" + System.currentTimeMillis())
            .put("object", "chat.completion")
            .put("created", System.currentTimeMillis() / 1000)
            .put("model", modelId())
            .put("choices", JSONArray().put(
                JSONObject()
                    .put("index", 0)
                    .put("message", JSONObject().put("role", "assistant").put("content", text.first))
                    .put("finish_reason", "stop")
            ))
            .put("usage", JSONObject()
                .put("prompt_tokens", 0)
                .put("completion_tokens", text.second.tokens)
                .put("total_tokens", text.second.tokens))
        return json(Response.Status.OK, payload)
    }

    private fun streamResponse(settings: Settings, msgs: List<ChatMessage>): Response {
        val queue = QueueInputStream()
        val model = modelId()
        val id = "chatcmpl-" + System.currentTimeMillis()

        Thread({
            try {
                runBlocking {
                    engine.generate(msgs, settings) { piece ->
                        val chunk = JSONObject()
                            .put("id", id)
                            .put("object", "chat.completion.chunk")
                            .put("created", System.currentTimeMillis() / 1000)
                            .put("model", model)
                            .put("choices", JSONArray().put(
                                JSONObject()
                                    .put("index", 0)
                                    .put("delta", JSONObject().put("content", piece))
                                    .put("finish_reason", JSONObject.NULL)
                            ))
                        queue.push("data: $chunk\n\n".toByteArray())
                    }
                }
                val last = JSONObject()
                    .put("id", id)
                    .put("object", "chat.completion.chunk")
                    .put("created", System.currentTimeMillis() / 1000)
                    .put("model", model)
                    .put("choices", JSONArray().put(
                        JSONObject().put("index", 0).put("delta", JSONObject())
                            .put("finish_reason", "stop")
                    ))
                queue.push("data: $last\n\n".toByteArray())
                queue.push("data: [DONE]\n\n".toByteArray())
            } catch (t: Throwable) {
                Log.w("AstrL", "stream failed", t)
                engine.log("流式输出中断：${t::class.simpleName}: ${t.message}")
            } finally {
                queue.finish()
            }
        }, "astr-sse").start()

        val resp = newChunkedResponse(Response.Status.OK, "text/event-stream", queue)
        resp.addHeader("Cache-Control", "no-cache")
        resp.addHeader("X-Accel-Buffering", "no")
        resp.addHeader("Connection", "keep-alive")
        return resp
    }

    // ------------------------------------------------------------------ helpers

    private fun readBody(session: IHTTPSession): String? {
        return try {
            val map = HashMap<String, String>()
            session.parseBody(map)
            map["postData"]?.takeIf { it.isNotBlank() }
                ?: session.inputStream?.bufferedReader()?.readText()?.takeIf { it.isNotBlank() }
        } catch (t: Throwable) {
            // 读 body 失败（客户端提前断开、Content-Length 和实际不符）在公网访问时很常见，
            // 记下来但不影响其它请求；调用方会当成空 body 返回 400。
            engine.log("读取请求体失败：${t::class.simpleName}")
            null
        }
    }

    private fun json(status: Response.Status, obj: JSONObject): Response =
        newFixedLengthResponse(status, "application/json; charset=utf-8", obj.toString())

    private fun errorJson(message: String, type: String): JSONObject = JSONObject()
        .put("error", JSONObject().put("message", message).put("type", type))

    private fun cors(resp: Response): Response {
        resp.addHeader("Access-Control-Allow-Origin", "*")
        resp.addHeader("Access-Control-Allow-Headers", "*")
        resp.addHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        return resp
    }

    /**
     * Blocking byte queue dressed as an InputStream — what NanoHTTPD's chunked writer
     * drains while the model keeps producing tokens.
     */
    private class QueueInputStream : InputStream() {
        private val queue = LinkedBlockingQueue<ByteArray>()
        private var current = ByteArray(0)
        private var pos = 0
        @Volatile private var eof = false

        fun push(bytes: ByteArray) {
            if (!eof) queue.put(bytes)
        }

        fun finish() {
            eof = true
            queue.put(ByteArray(0))
        }

        private fun nextChunk(): Boolean {
            while (pos >= current.size) {
                val next = if (eof && queue.isEmpty()) ByteArray(0) else queue.take()
                if (next.isEmpty()) return false
                current = next
                pos = 0
            }
            return true
        }

        override fun read(): Int {
            if (!nextChunk()) return -1
            return current[pos++].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (!nextChunk()) return -1
            val n = minOf(len, current.size - pos)
            System.arraycopy(current, pos, b, off, n)
            pos += n
            return n
        }

        override fun available(): Int = if (pos < current.size) current.size - pos else 0
    }

    companion object {
        const val DEFAULT_PORT = 8100
    }
}
