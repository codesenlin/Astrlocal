package com.astrlocal.ai.core

import android.content.Context
import com.astrlocal.ai.core.agent.AgentRunner
import com.astrlocal.ai.core.agent.Workspace
import com.astrlocal.ai.core.bot.BotCore
import com.astrlocal.ai.core.bot.BotService
import com.astrlocal.ai.core.bot.BotStore
import com.astrlocal.ai.core.bot.StickerStore
import com.astrlocal.ai.core.bot.KnowledgeStore
import com.astrlocal.ai.core.engine.LlamaEngine
import com.astrlocal.ai.core.gbox.GboxApp
import com.astrlocal.ai.core.gbox.GboxBridge
import com.astrlocal.ai.core.gbox.GboxStore
import com.astrlocal.ai.core.pack.Packager
import com.astrlocal.ai.core.plugin.BotPluginBridge
import com.astrlocal.ai.core.plugin.CustomPluginStore
import com.astrlocal.ai.core.plugin.PluginDesigner
import com.astrlocal.ai.core.plugin.PluginRunner
import com.astrlocal.ai.core.sandbox.ProotSandbox
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class AppContainer(context: Context) {

    val appContext: Context = context.applicationContext
    val settings = SettingsStore(appContext)
    val account = AccountStore(appContext)
    val device = DeviceProfile.read(appContext)
    val models = ModelManager(appContext)
    val chat = ChatStore(appContext)
    /** GBox：用无障碍把消息转给外部 AI 应用（Gemini / ChatGPT） */
    val gbox = GboxStore(appContext)
    val engine = LlamaEngine()
    val chats = ChatController(this)
    val tunnel = TunnelManager(appContext, settings)

    // ---- 云端 / 局域网模型
    val remotes = RemoteStore(appContext)
    val remote = RemoteClient()
    val web = WebSearch()
    val lan = LanDiscovery(appContext)
    val pairing = Pairing(settings)

    // ---- robot: message platforms, personas, plugins, knowledge, cron, sub-agents
    val botStore = BotStore(appContext)
    val knowledge = KnowledgeStore(appContext)
    val stickers = StickerStore(appContext)
    val bot = BotCore(appContext, botStore, knowledge, settings, engine, remotes, remote, web, stickers) { searchConfig() }

    // ---- 用户自定义插件（/天气 这类命令，可由 AI 生成）
    val pluginStore = CustomPluginStore(appContext)
    val pluginRunner = PluginRunner(this)
    val pluginDesigner = PluginDesigner(this)
    val botPlugins = BotPluginBridge(this)

    // ---- Linux 沙箱：内置 Alpine rootfs + proot（用户态，不装 Termux）
    val sandbox = ProotSandbox(appContext)

    // ---- 内置 Gradle 打包（移植自 AppPackager）：AI 和「AI 打包」页共用
    val packager = Packager(appContext)

    // ---- agent: 无障碍操控 + 工作区文件
    val workspace = Workspace(appContext)
    val agent = AgentRunner(this)

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    var api: ApiServer? = null
        private set

    init {
        ThemeState.apply(settings.value.themeAccent, settings.value.themeDark)
        bot.plugins = botPlugins
        engine.log("AstrLocal 启动 · ${LlamaEngine.version}")
        engine.log("设备 ${device.deviceName} · ${device.ramLabel} RAM · ${device.bigCores}/${device.cores} 大核 · 建议线程 ${device.threads}")
        models.refresh()
        syncClock()
        if (settings.value.serverEnabled) startApi()
        autoLoad()
        if (settings.value.botEnabled && botStore.platforms.value.any { it.enabled }) startBot()
    }

    /** 网络校时：启动时一次，之后每 30 分钟一次（系统时钟跑偏时模型就会说错日期）。 */
    fun syncClock(force: Boolean = false) {
        scope.launch {
            val st = Clock.sync(force)
            engine.log("校时 · ${st.source} · ${st.message}")
        }
    }

    /** 给提示词用的时间行；顺带在超过 30 分钟没校时的时候后台补一次。 */
    fun timeLine(): String {
        val st = Clock.state.value
        if (System.currentTimeMillis() - st.checkedAt > 30 * 60_000L) syncClock()
        return Clock.promptLine()
    }

    // ------------------------------------------------------------------ bot

    fun startBot(): Boolean {
        val ok = bot.start()
        if (ok) BotService.start(appContext)
        return ok
    }

    fun stopBot() {
        bot.stop()
        BotService.stop(appContext)
    }

    // ------------------------------------------------------------------ api server

    fun startApi(): Boolean {
        stopApi()
        val server = ApiServer(settings, engine, pairing, "AstrLocal · ${device.deviceName}")
        return if (server.boot()) {
            api = server
            settings.update { it.copy(serverEnabled = true) }
            runCatching { lan.advertise(settings.value.serverPort, device.deviceName) }
            true
        } else {
            settings.update { it.copy(serverEnabled = false) }
            false
        }
    }

    fun stopApi() {
        runCatching { lan.stopAdvertise() }
        api?.shutdown()
        api = null
        settings.update { it.copy(serverEnabled = false) }
    }

    fun restartApi() {
        if (settings.value.serverEnabled) startApi()
    }

    // ------------------------------------------------------------------ model loading

    fun activeInstalled(): InstalledModel? {
        val id = settings.value.activeModelId
        return models.installed.value.firstOrNull { it.entryId == id }
    }

    fun autoLoad() {
        val id = settings.value.activeModelId
        // 云端/局域网模型、GBox 外部应用都不需要本地载入
        if (id.isBlank() || id.startsWith("remote:") || id.startsWith("gbox:")) return
        scope.launch {
            // 先按已安装列表找（文件名不一定是 "<id>.gguf"，用户可能改过名）；
            // 找不到再退回目录扫描，最后才试默认命名，避免一个硬编码后缀把整个自启流程卡死。
            val installed = activeInstalled() ?: models.scan().firstOrNull { it.entryId == id }
            val file = installed?.file
                ?: File(models.modelsDir, "$id.gguf").takeIf { it.isFile }
                ?: run {
                    engine.log("上次的模型找不到，需要重新选择")
                    return@launch
                }
            val entry = ModelCatalog.byId(id)
            val title = installed?.title ?: entry?.title ?: file.name
            engine.load(file.absolutePath, id, title, settings.value)
        }
    }

    /**
     * 进程退出前的收尾：停 HTTP 服务、停机器人、停隧道、释放原生上下文。
     * 系统不保证回调，但能跑到就不要留后台线程和 61MB 的原生映射在那里等被强杀。
     */
    fun shutdown() {
        runCatching { stopApi() }
        runCatching { if (bot.running.value) stopBot() }
        runCatching { tunnel.stop(quiet = true) }
        runCatching { engine.release() }
        runCatching { scope.cancel() }
    }

    suspend fun loadModel(model: InstalledModel): Boolean = withContext(Dispatchers.IO) {
        CrashGuard.note(appContext, "载入模型 ${model.entryId} (${model.sizeMb}MB)")
        val ok = engine.load(model.file.absolutePath, model.entryId, model.title, settings.value)
        if (ok) settings.update { it.copy(activeModelId = model.entryId) }
        ok
    }

    fun suggestSettings(sizeMb: Int) {
        val ctx = device.suggestedCtx(sizeMb)
        settings.update {
            it.copy(
                ctxSize = ctx,
                threads = device.threads,
                batch = if (device.cores >= 8) 256 else 128,
                maxTokens = minOf(it.maxTokens, ctx / 2)
            )
        }
    }

    // ------------------------------------------------------------------ 云端 / 局域网模型

    /** 当前选中的是否是云端/局域网模型（activeModelId 形如 "remote:<id>"）。 */
    val activeRemote: RemoteEndpoint?
        get() = settings.value.activeModelId
            .takeIf { it.startsWith("remote:") }
            ?.removePrefix("remote:")
            ?.let { remotes.find(it) }

    val usingRemote: Boolean get() = activeRemote != null

    /** 当前选中的是否是 GBox 外部应用（activeModelId 形如 "gbox:<appId>"）。 */
    val activeGbox: String?
        get() = settings.value.activeModelId
            .takeIf { it.startsWith("gbox:") }
            ?.removePrefix("gbox:")
            ?.takeIf { it.isNotBlank() }

    /** 当前 GBox 应用；id 不认识时为 null。 */
    val activeGboxApp: GboxApp?
        get() = activeGbox?.let { GboxBridge.byId(it) }

    /**
     * 当前生效模型的名字，给「模型名里带 deepseek 就切鲸鲸」这类判断用。
     * 本地取 engine 的标题（含量化档），云端把端点名、model、host 都拼上 —— 用户可能在
     * 任何一处写了 deepseek，全都认。
     */
    fun currentModelName(): String {
        activeGboxApp?.let { return "GBox ${it.title}" }
        activeRemote?.let { ep ->
            val parts = listOf(ep.name, ep.model, ep.baseUrl).filter { it.isNotBlank() }
            if (parts.isNotEmpty()) return parts.joinToString(" ")
        }
        val st = engine.state.value
        if (st.modelTitle.isNotBlank()) return st.modelTitle
        if (st.modelId.isNotBlank()) return st.modelId
        return ModelCatalog.byId(settings.value.activeModelId)?.title.orEmpty()
    }

    fun isRemoteActive(): Boolean = activeRemote != null

    fun selectRemote(ep: RemoteEndpoint) {
        remotes.upsert(ep)
        engine.release()
        settings.update { it.copy(activeModelId = "remote:${ep.id}") }
        scope.launch {
            val ok = remote.probe(ep)
            remotes.setOnline(ep.id, ok)
            engine.log("切换到云端模型 ${ep.label} · ${if (ok) "在线" else "连不上"}")
        }
    }

    fun forgetRemote(id: String) {
        remotes.remove(id)
        if (settings.value.activeModelId == "remote:$id") {
            settings.update { it.copy(activeModelId = "") }
        }
    }

    /** 批量探活，给模型列表上的「在线」小圆点用。 */
    suspend fun probeRemotes() = withContext(Dispatchers.IO) {
        // 一个服务商可以挂好几个模型（每个模型一条记录），它们的地址与密钥完全相同，
        // 探活结论必然一样：按「地址 + 密钥」去重，只真请求一次，再套给同组的所有记录。
        val groups = remotes.endpoints.value.groupBy { it.baseUrl.trimEnd('/') to it.apiKey }
        groups.values.forEach { group ->
            val ok = remote.probe(group.first())
            group.forEach { remotes.setOnline(it.id, ok) }
        }
    }

    fun searchConfig(): SearchConfig = SearchConfig(
        provider = settings.value.searchProvider,
        apiKey = settings.value.searchKey,
        instance = settings.value.searchInstance
    )

    // ------------------------------------------------------------------ 外观

    fun applyTheme(accentId: String = settings.value.themeAccent, dark: Boolean = settings.value.themeDark) {
        settings.update { it.copy(themeAccent = accentId, themeDark = dark) }
        ThemeState.apply(accentId, dark)
    }
}
