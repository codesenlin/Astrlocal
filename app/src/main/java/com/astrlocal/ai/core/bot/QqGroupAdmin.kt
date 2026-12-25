package com.astrlocal.ai.core.bot

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * QQ 官方机器人「群管理」接口封装（Bot API v2）。
 *
 * 覆盖文档里的这些能力：
 *  - 群信息 / 机器人群内状态      GET  /v2/groups/{g}/info、/bot_state
 *  - 群成员列表                   GET  /v2/groups/{g}/members
 *  - 成员批量移除（踢人）         POST /v2/groups/{g}/batch_remove_members
 *  - 成员禁言 / 解除              POST /v2/groups/{g}/restrict_chat_setting
 *  - 撤回消息                     DELETE /v2/groups/{g}/messages/{id}
 *  - 黑名单                       POST /v2/groups/{g}/member_blacklist
 *
 * 注意：踢人/禁言要求机器人本身是群管理员，并且群主在群设置里允许机器人操作；
 * 否则会返回 40103011 / 40103012，这里会翻成人话提示。
 */
object QqGroupAdmin {

    private val JSON = "application/json; charset=utf-8".toMediaType()

    data class AdminResult(val ok: Boolean, val message: String, val raw: String = "")

    /** 统一请求：带鉴权头，返回 (状态码, 响应体)。 */
    private suspend fun request(
        http: OkHttpClient,
        base: String,
        token: String,
        appId: String,
        method: String,
        path: String,
        body: JSONObject? = null
    ): Pair<Int, String> = withContext(Dispatchers.IO) {
        val builder = Request.Builder()
            .url(base.trimEnd('/') + path)
            .header("Authorization", "QQBot $token")
            .header("X-Union-Appid", appId)
        when (method) {
            "GET" -> builder.get()
            "DELETE" -> builder.delete()
            else -> builder.post((body ?: JSONObject()).toString().toRequestBody(JSON))
        }
        http.newCall(builder.build()).execute().use { resp ->
            resp.code to (resp.body.string())
        }
    }

    private fun ok(code: Int) = code in 200..299

    /** 把平台返回的错误码翻成能直接照做的中文。 */
    fun explain(code: Int, raw: String): String {
        val json = runCatching { JSONObject(raw) }.getOrNull()
        val apiCode = json?.optInt("code", json.optInt("err_code", 0)) ?: 0
        val apiMsg = json?.optString("message", json.optString("msg", "")).orEmpty()
        val meaning = when (apiCode) {
            40103011 -> "机器人这边还没开「移除群成员」权限：去 q.qq.com 后台 → 开发设置 → 把该权限打开，再重新发布。"
            40103012 -> "群主关闭了机器人的管理权限：让群主在群设置里允许机器人操作成员。"
            40034101, 40054003 -> "机器人不在这个群里（或已被移出），先把机器人拉进群。"
            40034128, 304103, 40034005 -> "被动回复已过期（超过 60 分钟或次数用完），这次只能作废。"
            40054005 -> "这条 msg_id 的回复序号重复了，换一次即可。"
            40054010 -> "内容里有链接（http/https），QQ 群消息不允许发 URL。"
            40054007 -> "内容太长，QQ 群消息最多 1600 字左右。"
            304023, 304033 -> "没有调用该接口的权限，去后台申请对应权限。"
            else -> null
        }
        val head = when {
            apiCode != 0 && apiMsg.isNotBlank() -> "HTTP $code · 错误码 $apiCode · $apiMsg"
            apiMsg.isNotBlank() -> "HTTP $code · $apiMsg"
            else -> "HTTP $code · ${raw.take(160)}"
        }
        return if (meaning == null) head else "$head\n$meaning"
    }

    // ------------------------------------------------------------------ 查询

    suspend fun groupInfo(http: OkHttpClient, base: String, token: String, appId: String, group: String) =
        run(http, base, token, appId, "GET", "/v2/groups/${enc(group)}/info")

    suspend fun botState(http: OkHttpClient, base: String, token: String, appId: String, group: String) =
        run(http, base, token, appId, "GET", "/v2/groups/${enc(group)}/bot_state")

    /** 成员列表：返回原始 JSON，UI 自行解析 members/next_cursor。 */
    suspend fun members(http: OkHttpClient, base: String, token: String, appId: String, group: String, cursor: String = "") =
        run(
            http, base, token, appId, "GET",
            "/v2/groups/${enc(group)}/members?limit=100" + if (cursor.isBlank()) "" else "&cursor=${enc(cursor)}"
        )

    // ------------------------------------------------------------------ 操作

    /** 踢人，单次最多 20 个。 */
    suspend fun kick(http: OkHttpClient, base: String, token: String, appId: String, group: String, openIds: List<String>) =
        run(
            http, base, token, appId, "POST", "/v2/groups/${enc(group)}/batch_remove_members",
            JSONObject().put("member_openids", JSONArray(openIds.take(20)))
        )

    /** 禁言：seconds 秒后自动解除（最大 30 天，超了按 30 天算）。 */
    suspend fun mute(
        http: OkHttpClient,
        base: String,
        token: String,
        appId: String,
        group: String,
        openId: String,
        seconds: Long
    ): AdminResult {
        val secondsClamped = seconds.coerceIn(60L, 30L * 24 * 3600)
        val member = JSONObject()
            .put("op", "add")
            .put("member_openid", openId)
            .put("mute_expire_at", rfc3339(System.currentTimeMillis() + secondsClamped * 1000))
        return run(
            http, base, token, appId, "POST", "/v2/groups/${enc(group)}/restrict_chat_setting",
            JSONObject().put("members", JSONArray().put(member))
        )
    }

    /** 解除禁言。 */
    suspend fun unmute(http: OkHttpClient, base: String, token: String, appId: String, group: String, openId: String): AdminResult {
        val member = JSONObject()
            .put("op", "del")
            .put("member_openid", openId)
            .put("mute_expire_at", "")
        return run(
            http, base, token, appId, "POST", "/v2/groups/${enc(group)}/restrict_chat_setting",
            JSONObject().put("members", JSONArray().put(member))
        )
    }

    /** 撤回机器人自己发的群消息。 */
    suspend fun recall(http: OkHttpClient, base: String, token: String, appId: String, group: String, messageId: String) =
        run(http, base, token, appId, "DELETE", "/v2/groups/${enc(group)}/messages/${enc(messageId)}")

    /** 黑名单：add=true 拉黑，false 解除。 */
    suspend fun blacklist(
        http: OkHttpClient,
        base: String,
        token: String,
        appId: String,
        group: String,
        openId: String,
        add: Boolean
    ): AdminResult {
        val member = JSONObject()
            .put("op", if (add) "add" else "del")
            .put("member_openid", openId)
        return run(
            http, base, token, appId, "POST", "/v2/groups/${enc(group)}/member_blacklist",
            JSONObject().put("members", JSONArray().put(member))
        )
    }

    // ------------------------------------------------------------------ 内部

    private suspend fun run(
        http: OkHttpClient,
        base: String,
        token: String,
        appId: String,
        method: String,
        path: String,
        body: JSONObject? = null
    ): AdminResult = try {
        val [code, raw] = request(http, base, token, appId, method, path, body)
        if (ok(code)) AdminResult(true, "成功", raw) else AdminResult(false, explain(code, raw), raw)
    } catch (t: Throwable) {
        AdminResult(false, "请求失败：${t::class.java.simpleName}: ${t.message}", "")
    }

    private fun enc(s: String): String = s.trim()

    private fun rfc3339(at: Long): String {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
        f.timeZone = TimeZone.getDefault()
        return f.format(Date(at))
    }
}
