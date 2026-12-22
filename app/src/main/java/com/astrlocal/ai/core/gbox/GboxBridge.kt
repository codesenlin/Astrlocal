package com.astrlocal.ai.core.gbox

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import com.astrlocal.ai.core.agent.Automation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** GBox 支持的外部 AI 应用。 */
data class GboxApp(val id: String, val pkg: String, val title: String)

/**
 * GBox：用已有的无障碍自动化（Automation）把一段文本送进设备上的 Gemini / ChatGPT，
 * 再把界面上的回答读回来。不是反向代理，只是自动点外部 App。
 */
object GboxBridge {

    val APPS: List<GboxApp> = listOf(
        GboxApp("gemini", "com.google.android.apps.bard", "Gemini"),
        GboxApp("chatgpt", "com.openai.chatgpt", "ChatGPT")
    )

    private val lineRegex = Regex("^\\[(\\d+)]\\s+(\\S+)\\s+\"(.*)\"\\s*(.*)$")

    private val noiseWords = setOf(
        "发送", "send", "send message", "发送消息", "提交", "stop", "停止",
        "新聊天", "new chat", "新对话", "gemini", "chatgpt",
        "登录", "sign in", "log in", "upgrade", "升级", "设置", "settings",
        "更多", "more", "复制", "copy", "重新生成", "regenerate", "分享", "share",
        "思考中", "thinking", "thinking...", "searching", "正在搜索",
        "generating", "generating...", "生成中", "深度思考", "deep think",
        "搜索", "search", "相机", "camera", "语音", "voice", "附件", "attach",
        "工具", "tools", "菜单", "menu", "关闭", "close", "取消", "cancel",
        "确定", "ok", "back", "返回", "新会话", "new session"
    )

    private val noiseContains = listOf(
        "can make mistakes", "may display inaccurate", "check important info",
        "可能会出错", "请核查重要信息", "正在思考", "thinking", "正在搜索", "searching",
        "生成中", "generating", "加载中", "loading", "gemini can", "chatgpt can"
    )

    private data class Item(
        val index: Int,
        val kind: String,
        val label: String,
        val editable: Boolean,
        val clickable: Boolean
    )

    fun normalizeId(id: String): String = id.trim().removePrefix("gbox:").trim().lowercase()

    fun byId(id: String): GboxApp? = APPS.firstOrNull { it.id == normalizeId(id) }

    /** 设备上是否已安装。查询失败一律当未安装。 */
    fun installed(context: Context, pkg: String): Boolean = runCatching {
        val pm = context.packageManager
        if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(pkg, 0)
        }
        true
    }.getOrDefault(false)

    /** 打开已安装的应用。 */
    fun launch(context: Context, pkg: String): Boolean = runCatching {
        val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return@runCatching false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    /** 去应用商店下载：先 market://，失败回退 Play 网页。返回是否成功发起。 */
    fun install(context: Context, pkg: String): Boolean {
        val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(market) }.isSuccess) return true
        val web = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://play.google.com/store/apps/details?id=$pkg")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(web) }.isSuccess
    }

    /**
     * 把 prompt 送进指定应用并读回回答。
     * 失败/超时返回 null；超时时会尽力返回已经读到的文本。
     */
    suspend fun ask(
        context: Context,
        appId: String,
        prompt: String,
        timeoutMs: Long = 90_000L
    ): String? {
        val app = byId(appId) ?: return null
        val text = prompt.trim()
        if (text.isEmpty() || !Automation.ready) return null
        return withContext(Dispatchers.IO) {
            runCatching { runAsk(context.applicationContext, app, text, timeoutMs) }.getOrNull()
        }
    }

    /** modelId 支持 "gemini" / "chatgpt" / "gbox:gemini"。 */
    suspend fun askByModel(
        context: Context,
        modelId: String,
        prompt: String,
        timeoutMs: Long = 90_000L
    ): String? = ask(context, normalizeId(modelId), prompt, timeoutMs)

    // ------------------------------------------------------------------ 内部

    private suspend fun runAsk(
        context: Context,
        app: GboxApp,
        text: String,
        timeoutMs: Long
    ): String? {
        if (!installed(context, app.pkg)) return null
        launch(context, app.pkg)

        // 1. 等界面：每 1s dump 一次，最多 10s。看到应用包名 / 可输入框 / 应用名就算就绪。
        var firstDump = ""
        var up = false
        val uiDeadline = System.currentTimeMillis() + 10_000L
        while (System.currentTimeMillis() < uiDeadline) {
            val d = Automation.dump(120)
            val pkg = packageOf(d)
            if (pkg == app.pkg || parse(d).any { it.editable } || d.contains(app.title)) {
                firstDump = d
                up = true
                break
            }
            delay(1000L)
        }
        if (!up) return null

        // 2. 输入
        if (!typePrompt(firstDump, text)) return null
        Automation.waitFor(800L)

        // 3. 发送前快照（之后只把“新出现”的文本当回答候选）
        val beforeDump = Automation.dump(120)
        val baseline = texts(beforeDump, app).toSet()

        // 4. 发送
        pressSend()

        // 5. 轮询读回答：连续两次轮询新文本集合不变，就认为答案稳定了
        val deadline = System.currentTimeMillis() + timeoutMs.coerceAtLeast(5_000L)
        var lastSig = ""
        var stable = 0
        var best = ""
        while (System.currentTimeMillis() < deadline) {
            delay(1500L)
            val d = Automation.dump(120)
            val fresh = texts(d, app)
                .filter { it !in baseline && !isEcho(it, text) }
            if (fresh.isEmpty()) {
                stable = 0
                lastSig = ""
                continue
            }
            val candidate = fresh.maxByOrNull { it.length }.orEmpty()
            if (candidate.length > best.length) best = candidate
            val sig = fresh.sorted().joinToString("\n")
            if (sig == lastSig) stable++ else {
                stable = 1
                lastSig = sig
            }
            if (stable >= 2 && candidate.length >= 2) return candidate
        }
        return best.ifBlank { null }
    }

    private suspend fun typePrompt(dump: String, text: String): Boolean {
        // 先直接 input：Automation.input 会选已聚焦或第一个可输入框
        if (parse(dump).any { it.editable } && Automation.input(text)) return true
        // 再点常见占位文字，把输入框激活后重试
        for (hint in listOf(
            "Ask anything", "Ask Gemini", "Message", "Message ChatGPT",
            "输入", "发消息", "问点什么", "有什么可以帮你"
        )) {
            if (Automation.tapText(hint)) {
                Automation.waitFor(250L)
                if (Automation.input(text)) return true
            }
        }
        // 最后按 dump 里的可输入项序号点一下
        val d = Automation.dump(120)
        val field = parse(d).firstOrNull { it.editable }
        if (field != null) {
            if (Automation.tap(field.index)) {
                Automation.waitFor(300L)
                if (Automation.input(text)) return true
            }
        }
        return Automation.input(text)
    }

    private suspend fun pressSend(): Boolean {
        // 先从 dump 里找发送按钮（避免 prompt 本身含“发送”时误点输入框）
        val d = Automation.dump(120)
        val hit = parse(d).firstOrNull { item ->
            if (item.editable) return@firstOrNull false
            val l = item.label
            l.contains("发送") || l.contains("提交") ||
                l.equals("Send", true) || l.contains("Send message", true) ||
                l.contains("发送消息") || l == "↑" || l.contains("arrow", true)
        }
        if (hit != null && Automation.tap(hit.index)) return true
        for (hint in listOf("发送", "Send", "提交")) {
            if (Automation.tapText(hint)) return true
        }
        return false
    }

    private fun parse(dump: String): List<Item> {
        val out = ArrayList<Item>()
        for (line in dump.lineSequence()) {
            if (!line.startsWith("[")) continue
            val m = lineRegex.find(line) ?: continue
            val index = m.groupValues[1].toIntOrNull() ?: continue
            val kind = m.groupValues[2]
            val label = m.groupValues[3].trim()
            val tail = m.groupValues[4]
            out.add(
                Item(
                    index = index,
                    kind = kind,
                    label = label,
                    editable = kind == "输入框" || tail.contains("可输入"),
                    clickable = kind == "按钮" || tail.contains("可点")
                )
            )
        }
        return out
    }

    private fun packageOf(dump: String): String {
        val first = dump.lineSequence().firstOrNull().orEmpty()
        return first.removePrefix("当前应用：").trim()
    }

    /** 收集 dump 里的文本行，过滤包名/应用名/常见 UI 词。 */
    private fun texts(dump: String, app: GboxApp): List<String> =
        parse(dump).map { it.label }.filter { it.isNotBlank() && !isNoise(it, app) }

    private fun isNoise(label: String, app: GboxApp): Boolean {
        val l = label.trim().lowercase()
        if (l.isEmpty()) return true
        if (l == app.title.lowercase() || l == app.pkg.lowercase()) return true
        if (l in noiseWords) return true
        if (l.length <= 24 && (l.startsWith("send") || l.startsWith("发送"))) return true
        if (noiseContains.any { l.contains(it) }) return true
        return false
    }

    /** Automation.clean 会把每个节点截到 48 字；按同样规则判断是否是用户自己发的 prompt。 */
    private fun cleanLabel(raw: String): String {
        val flat = raw.replace('\n', ' ').replace('\r', ' ').replace('"', ' ')
        val squeezed = Regex("\\s+").replace(flat, " ").trim()
        return if (squeezed.length > 48) squeezed.take(48) + "…" else squeezed
    }

    private fun isEcho(label: String, prompt: String): Boolean {
        val p = cleanLabel(prompt)
        val bare = p.removeSuffix("…")
        if (label == p || label == bare) return true
        if (bare.length >= 12 && label.contains(bare)) return true
        return false
    }
}
