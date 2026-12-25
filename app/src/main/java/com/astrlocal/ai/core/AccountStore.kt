package com.astrlocal.ai.core

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * AstrLocal 账号。
 *
 * 账号统一显示为「AstrLocal账号」。注册 / 登录要填邮箱，接口在 cat-email.cnplaymc.xyz：
 * 发验证码和提交注册都是 POST JSON，邮箱字段名是 target（服务端只认这个字段）。
 */
data class AccountState(
    val email: String = "",
    val loggedIn: Boolean = false,
    val since: Long = 0L
) {
    val displayName: String get() = "AstrLocal账号"
}

class AccountStore(context: Context) {

    private val sp = context.applicationContext.getSharedPreferences("astr_account", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<AccountState> = _state.asStateFlow()
    val value: AccountState get() = _state.value

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    private fun load(): AccountState = AccountState(
        email = sp.getString("email", "").orEmpty(),
        loggedIn = sp.getBoolean("loggedIn", false),
        since = sp.getLong("since", 0L)
    )

    private fun save(s: AccountState) {
        _state.value = s
        sp.edit()
            .putString("email", s.email)
            .putBoolean("loggedIn", s.loggedIn)
            .putLong("since", s.since)
            .apply()
    }

    /** 发送邮箱验证码：POST {"target": 邮箱}。 */
    suspend fun sendCode(email: String): Result<String> = post(mapOf("target" to email.trim()))

    /**
     * 注册 / 登录。验证码为空时只提交邮箱（一步注册的服务端可以直接用）；
     * 填了验证码就再带上 code 字段。服务端返回 ok=true 才记为已登录。
     */
    suspend fun register(email: String, code: String): Result<String> {
        val body = mutableMapOf<String, String>()
        body["target"] = email.trim()
        if (code.isNotBlank()) body["code"] = code.trim()
        return post(body).onSuccess {
            save(AccountState(email = email.trim(), loggedIn = true, since = System.currentTimeMillis()))
        }
    }

    fun logout() {
        save(AccountState())
    }

    private suspend fun post(body: Map<String, String>): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = JSONObject().apply {
                body.forEach { (k, v) -> put(k, v) }
            }.toString()
            val request = Request.Builder()
                .url(ENDPOINT)
                .post(payload.toRequestBody(JSON_MEDIA))
                .header("Accept", "application/json")
                .build()
            http.newCall(request).execute().use { resp ->
                val text = runCatching { resp.body?.string() }.getOrNull().orEmpty()
                val obj = runCatching { JSONObject(text) }.getOrNull()
                val ok = obj?.optBoolean("ok", false) ?: false
                val msg = obj?.optString("msg").orEmpty().ifBlank { "HTTP ${resp.code}" }
                if (!resp.isSuccessful || !ok) throw IllegalStateException(msg)
                msg
            }
        }
    }

    private companion object {
        const val ENDPOINT = "https://cat-email.cnplaymc.xyz/"
        val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
