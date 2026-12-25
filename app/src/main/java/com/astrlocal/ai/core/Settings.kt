package com.astrlocal.ai.core

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import androidx.core.content.edit

/**
 * Everything the user can tune. Persisted as flat primitives so a schema change can never
 * crash the app on upgrade.
 */
data class Settings(
    val onboarded: Boolean = false,
    val activeModelId: String = "",

    // generation
    val ctxSize: Int = 2048,
    val threads: Int = 4,
    val batch: Int = 256,
    val temperature: Float = 0.70f,
    val topP: Float = 0.90f,
    val topK: Int = 40,
    val repeatPenalty: Float = 1.10f,
    val maxTokens: Int = 512,
    val systemPrompt: String = "你是一个运行在手机本地的 AI 助手。回答要简洁、准确，必要时用列表说明。",

    // openai compatible server
    val serverEnabled: Boolean = false,
    val serverPort: Int = 8100,
    val lanAccess: Boolean = true,
    val requireKey: Boolean = true,
    val apiKeys: List<String> = emptyList(),

    // bot runtime
    val botEnabled: Boolean = false,
    val botPort: Int = 8200,

    // public access (cloudflare tunnel)
    val tunnelToken: String = "",
    val tunnelHost: String = "",
    val tunnelMode: String = "quick",

    // 内置插件（桌面版 DSH 插件的手机等价物）
    val effortLevel: Int = 3,          // 推理力度 1~5
    val whaleEnabled: Boolean = true,  // 鲸鲸人格（模型名带 deepseek 时自动切换）
    val whaleCloudOnly: Boolean = true, // 只在云端/局域网模型注入，本地模型保持原提示词
    val contextPackEnabled: Boolean = true,
    val blenderEnabled: Boolean = true,

    // ui
    val showThinking: Boolean = true,
    val monoFont: Boolean = false,
    val themeAccent: String = "violet",
    val themeDark: Boolean = true,

    // 应用背景（图片存 filesDir/background.jpg；bgImage 只是开关，bgDim 是压暗程度 0~0.8）
    val bgImage: Boolean = false,
    val bgDim: Float = 0.35f,

    // 思考模式（关掉时给支持 /no_think 的模型加指令）
    val thinkingEnabled: Boolean = true,

    // AI 操控模式（记住开关；开启不再强制要求无障碍——沙箱/文件/打包用不到它）
    val agentMode: Boolean = false,

    // AI 打包（Gradle 工具链，沿用 AppPackager 的默认地址）
    val packGradleUrl: String = "https://mirrors.aliyun.com/gradle/distributions/v8.5.0/gradle-8.5-bin.zip",
    val packJdkUrl: String = "",
    val packSdkDir: String = "",

    // 联网搜索
    val webSearchEnabled: Boolean = false,
    val botVisionEnabled: Boolean = true,
    // 表情包（机器人）
    val stickerEnabled: Boolean = true,
    val stickerAutoCollect: Boolean = true,
    val searchProvider: String = "duckduckgo",
    val searchKey: String = "",
    val searchInstance: String = "",

    // QQ 群管理（官方机器人）
    val qqAdminEnabled: Boolean = true,
    val qqAdminKick: Boolean = false,
    val qqAdminMute: Boolean = false,
    val qqAdminRecall: Boolean = false,
    val qqAdminBlacklist: Boolean = false,

    // 隐藏的开发者模式（设置页连点版本号 8 次 + 密码解锁）；实验功能默认不显示在侧边栏
    val devUnlocked: Boolean = false,
    val gboxExperimental: Boolean = false
)

class SettingsStore(context: Context) {

    private val sp = context.getSharedPreferences("astr_settings", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(read())
    val state: StateFlow<Settings> = _state.asStateFlow()

    val value: Settings get() = _state.value

    fun update(transform: (Settings) -> Settings) {
        val next = transform(_state.value)
        _state.value = next
        write(next)
    }

    fun ensureKey(): String {
        val keys = _state.value.apiKeys
        if (keys.isNotEmpty()) return keys.first()
        val generated = newKey()
        update { it.copy(apiKeys = listOf(generated)) }
        return generated
    }

    fun addKey(): String {
        val generated = newKey()
        update { it.copy(apiKeys = it.apiKeys + generated) }
        return generated
    }

    fun removeKey(key: String) {
        update { it.copy(apiKeys = it.apiKeys - key) }
    }

    fun newKey(): String = "sk-astr-" + (1..4).joinToString("") {
        (0 until 4).map { "0123456789abcdef"[(Math.random() * 16).toInt()] }.joinToString("")
    }

    private fun read(): Settings {
        val d = Settings()
        return Settings(
            onboarded = sp.getBoolean("onboarded", d.onboarded),
            activeModelId = sp.getString("activeModelId", d.activeModelId) ?: d.activeModelId,
            ctxSize = sp.getInt("ctxSize", d.ctxSize),
            threads = sp.getInt("threads", d.threads),
            batch = sp.getInt("batch", d.batch),
            temperature = sp.getFloat("temperature", d.temperature),
            topP = sp.getFloat("topP", d.topP),
            topK = sp.getInt("topK", d.topK),
            repeatPenalty = sp.getFloat("repeatPenalty", d.repeatPenalty),
            maxTokens = sp.getInt("maxTokens", d.maxTokens),
            systemPrompt = sp.getString("systemPrompt", d.systemPrompt) ?: d.systemPrompt,
            serverEnabled = sp.getBoolean("serverEnabled", d.serverEnabled),
            serverPort = sp.getInt("serverPort", d.serverPort),
            lanAccess = sp.getBoolean("lanAccess", d.lanAccess),
            requireKey = sp.getBoolean("requireKey", d.requireKey),
            apiKeys = (sp.getString("apiKeys", "") ?: "").split('\n').filter { it.isNotBlank() },
            botEnabled = sp.getBoolean("botEnabled", d.botEnabled),
            botPort = sp.getInt("botPort", d.botPort),
            tunnelToken = sp.getString("tunnelToken", d.tunnelToken) ?: d.tunnelToken,
            tunnelHost = sp.getString("tunnelHost", d.tunnelHost) ?: d.tunnelHost,
            tunnelMode = sp.getString("tunnelMode", d.tunnelMode) ?: d.tunnelMode,
            showThinking = sp.getBoolean("showThinking", d.showThinking),
            monoFont = sp.getBoolean("monoFont", d.monoFont),
            themeAccent = sp.getString("themeAccent", d.themeAccent) ?: d.themeAccent,
            themeDark = sp.getBoolean("themeDark", d.themeDark),
            bgImage = sp.getBoolean("bgImage", d.bgImage),
            bgDim = sp.getFloat("bgDim", d.bgDim),
            effortLevel = sp.getInt("effortLevel", d.effortLevel),
            whaleEnabled = sp.getBoolean("whaleEnabled", d.whaleEnabled),
            whaleCloudOnly = sp.getBoolean("whaleCloudOnly", d.whaleCloudOnly),
            contextPackEnabled = sp.getBoolean("contextPackEnabled", d.contextPackEnabled),
            blenderEnabled = sp.getBoolean("blenderEnabled", d.blenderEnabled),
            thinkingEnabled = sp.getBoolean("thinkingEnabled", d.thinkingEnabled),
            agentMode = sp.getBoolean("agentMode", d.agentMode),
            packGradleUrl = sp.getString("packGradleUrl", d.packGradleUrl)
                ?.takeUnless { it.startsWith("https://mirrors.cloud.tencent.com/gradle/gradle-8.7") }
                ?: d.packGradleUrl,
            packJdkUrl = sp.getString("packJdkUrl", d.packJdkUrl)
                ?.takeUnless { it.startsWith("https://github.com/adoptium/temurin17-binaries") }
                ?: d.packJdkUrl,
            packSdkDir = sp.getString("packSdkDir", d.packSdkDir) ?: d.packSdkDir,
            webSearchEnabled = sp.getBoolean("webSearchEnabled", d.webSearchEnabled),
            botVisionEnabled = sp.getBoolean("botVisionEnabled", d.botVisionEnabled),
            stickerEnabled = sp.getBoolean("stickerEnabled", d.stickerEnabled),
            stickerAutoCollect = sp.getBoolean("stickerAutoCollect", d.stickerAutoCollect),
            searchProvider = sp.getString("searchProvider", d.searchProvider) ?: d.searchProvider,
            searchKey = sp.getString("searchKey", d.searchKey) ?: d.searchKey,
            searchInstance = sp.getString("searchInstance", d.searchInstance) ?: d.searchInstance,
            qqAdminEnabled = sp.getBoolean("qqAdminEnabled", d.qqAdminEnabled),
            qqAdminKick = sp.getBoolean("qqAdminKick", d.qqAdminKick),
            qqAdminMute = sp.getBoolean("qqAdminMute", d.qqAdminMute),
            qqAdminRecall = sp.getBoolean("qqAdminRecall", d.qqAdminRecall),
            qqAdminBlacklist = sp.getBoolean("qqAdminBlacklist", d.qqAdminBlacklist),
            devUnlocked = sp.getBoolean("devUnlocked", d.devUnlocked),
            gboxExperimental = sp.getBoolean("gboxExperimental", d.gboxExperimental)
        )
    }

    private fun write(s: Settings) {
        sp.edit {
            putBoolean("onboarded", s.onboarded)
                .putString("activeModelId", s.activeModelId)
                .putInt("ctxSize", s.ctxSize)
                .putInt("threads", s.threads)
                .putInt("batch", s.batch)
                .putFloat("temperature", s.temperature)
                .putFloat("topP", s.topP)
                .putInt("topK", s.topK)
                .putFloat("repeatPenalty", s.repeatPenalty)
                .putInt("maxTokens", s.maxTokens)
                .putString("systemPrompt", s.systemPrompt)
                .putBoolean("serverEnabled", s.serverEnabled)
                .putInt("serverPort", s.serverPort)
                .putBoolean("lanAccess", s.lanAccess)
                .putBoolean("requireKey", s.requireKey)
                .putString("apiKeys", s.apiKeys.joinToString("\n"))
                .putBoolean("botEnabled", s.botEnabled)
                .putInt("botPort", s.botPort)
                .putString("tunnelToken", s.tunnelToken)
                .putString("tunnelHost", s.tunnelHost)
                .putString("tunnelMode", s.tunnelMode)
                .putBoolean("showThinking", s.showThinking)
                .putBoolean("monoFont", s.monoFont)
                .putString("themeAccent", s.themeAccent)
                .putBoolean("themeDark", s.themeDark)
                .putBoolean("bgImage", s.bgImage)
                .putFloat("bgDim", s.bgDim)
                .putInt("effortLevel", s.effortLevel)
                .putBoolean("whaleEnabled", s.whaleEnabled)
                .putBoolean("whaleCloudOnly", s.whaleCloudOnly)
                .putBoolean("contextPackEnabled", s.contextPackEnabled)
                .putBoolean("blenderEnabled", s.blenderEnabled)
                .putBoolean("thinkingEnabled", s.thinkingEnabled)
                .putBoolean("agentMode", s.agentMode)
                .putString("packGradleUrl", s.packGradleUrl)
                .putString("packJdkUrl", s.packJdkUrl)
                .putString("packSdkDir", s.packSdkDir)
                .putBoolean("webSearchEnabled", s.webSearchEnabled)
                .putBoolean("botVisionEnabled", s.botVisionEnabled)
                .putBoolean("stickerEnabled", s.stickerEnabled)
                .putBoolean("stickerAutoCollect", s.stickerAutoCollect)
                .putString("searchProvider", s.searchProvider)
                .putString("searchKey", s.searchKey)
                .putString("searchInstance", s.searchInstance)
                .putBoolean("qqAdminEnabled", s.qqAdminEnabled)
                .putBoolean("qqAdminKick", s.qqAdminKick)
                .putBoolean("qqAdminMute", s.qqAdminMute)
                .putBoolean("qqAdminRecall", s.qqAdminRecall)
                .putBoolean("qqAdminBlacklist", s.qqAdminBlacklist)
                .putBoolean("devUnlocked", s.devUnlocked)
                .putBoolean("gboxExperimental", s.gboxExperimental)
        }
    }
}
