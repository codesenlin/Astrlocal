package com.astrlocal.ai.core.gbox

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.astrlocal.ai.core.agent.Automation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/** GBox 支持的外部 AI 应用。 */
data class GboxApp(val id: String, val pkg: String, val title: String)

/**
 * GBox：用已有的无障碍自动化（Automation）把一段文本送进设备上的 Gemini / ChatGPT / Claude / Grok 等，
 * 再把界面上的回答读回来。不是反向代理，只是自动点外部 App。
 *
 * 另外负责 GBox 容器（gboxlab.com，自带 Google Play 商店）的下载、安装与其中的商店自动化：
 * 很多 AI 应用（Gemini / Claude / Grok…）可以装在 GBox 里，这时系统包管理器查不到它们，
 * 这里统一用「打开 GBox 商店详情页 → 点打开 / 点安装」来启动和安装。
 */
object GboxBridge {

    /** GBox 容器的包名、官网与官方安装包（官网 Stable v1.8.5.02，2026-12-22）。 */
    const val GBOX_PKG = "com.gbox.android"
    const val GBOX_SITE = "https://gboxlab.com/"
    const val GBOX_URL = "https://agile-files.gboxlab.com/GBox-1.8.5.02-1080502-7979323-website.apk"

    val APPS: List<GboxApp> = listOf(
        GboxApp("gemini", "com.google.android.apps.bard", "Gemini"),
        GboxApp("chatgpt", "com.openai.chatgpt", "ChatGPT"),
        GboxApp("claude", "com.anthropic.claude", "Claude"),
        GboxApp("grok", "ai.x.grok", "Grok"),
        GboxApp("copilot", "com.microsoft.copilot", "Copilot"),
        GboxApp("perplexity", "ai.perplexity.app.android", "Perplexity"),
        GboxApp("deepseek", "com.deepseek.chat", "DeepSeek")
    )

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    private val lineRegex = Regex("^\\[(\\d+)]\\s+(\\S+)\\s+\"(.*)\"\\s*(.*)$")

    private val noiseWords = setOf(
        "发送", "send", "send message", "发送消息", "提交", "stop", "停止",
        "新聊天", "new chat", "新对话", "gemini", "chatgpt", "claude", "grok",
        "copilot", "perplexity", "deepseek",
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

    // ------------------------------------------------------------ GBox 容器（下载 / 安装 / 商店）

    /** GBox（gboxlab.com）是否已安装。 */
    fun gboxInstalled(context: Context): Boolean = installed(context, GBOX_PKG)

    /** 能否用：系统里直接装了，或者装了 GBox（应用可能在 GBox 容器里，系统包管理器查不到）。 */
    fun usable(context: Context, app: GboxApp): Boolean =
        installed(context, app.pkg) || gboxInstalled(context)

    /** 打开 gboxlab.com。 */
    fun openSite(context: Context): Boolean = runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(GBOX_SITE)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    }.getOrDefault(false)

    /**
     * 在 GBox 自带的 Play 商店里打开某个应用的详情页：
     * GBox 注册了 market:// 与 virtualmarket:// 的 details，指定包名就会交给 GBox 处理。
     */
    fun openInGboxStore(context: Context, pkg: String): Boolean {
        if (!gboxInstalled(context)) return false
        for (url in listOf("market://details?id=$pkg", "virtualmarket://details?id=$pkg")) {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .setPackage(GBOX_PKG)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(intent) }.isSuccess) return true
        }
        return launch(context, GBOX_PKG)
    }

    /** 下载 GBox 官方安装包到 cacheDir/gbox/GBox.apk。失败返回 null。 */
    suspend fun downloadGbox(
        context: Context,
        onProgress: (Int, Long, Long) -> Unit
    ): File? = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "gbox").apply { mkdirs() }
        val out = File(dir, "GBox.apk")
        if (out.exists() && out.length() > 50L * 1024 * 1024) return@withContext out
        val part = File(dir, "GBox.apk.part")
        runCatching {
            val req = Request.Builder().url(GBOX_URL)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AstrLocal")
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val body = resp.body ?: return@withContext null
                val total = body.contentLength()
                var done = 0L
                var last = 0L
                body.byteStream().use { input ->
                    part.outputStream().use { output ->
                        val buf = ByteArray(256 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            done += n
                            val now = System.currentTimeMillis()
                            if (now - last >= 400 || done == total) {
                                last = now
                                onProgress(
                                    if (total > 0) ((done * 100) / total).toInt() else -1,
                                    done,
                                    total
                                )
                            }
                        }
                    }
                }
            }
            if (part.renameTo(out)) out else null
        }.getOrNull()
    }

    /** 用系统安装器安装 APK；返回给用户看的提示。 */
    fun installApk(context: Context, file: File): String {
        if (!file.exists() || file.length() == 0L) return "安装包还没下载好"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            runCatching {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${context.packageName}")
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            return "先允许「安装未知应用」：已打开设置，打开开关后回来再点一次安装"
        }
        val uri = runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        }.getOrNull() ?: return "安装包位置不对，重新下载一次"
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (runCatching { context.startActivity(intent) }.isSuccess) {
            "已打开系统安装器，按提示安装 GBox"
        } else {
            "打不开系统安装器"
        }
    }

    /**
     * 在 GBox 的 Play 商店里给指定应用点「安装」，全程用无障碍。
     * onStep 给界面回报当前进度；返回值是给用户看的结果。
     */
    suspend fun installViaGboxStore(
        context: Context,
        app: GboxApp,
        onStep: (String) -> Unit = {}
    ): String {
        if (!Automation.ready) return "需要先开启无障碍（手机操控）"
        if (!gboxInstalled(context)) return "还没安装 GBox：先点上面的「下载 GBox」"
        onStep("在 GBox 里打开商店…")
        if (!openInGboxStore(context, app.pkg)) {
            return "打不开 GBox 的商店：先手动打开 GBox 并登录 Google 账号，再试一次"
        }
        var dump = ""
        val loadDeadline = System.currentTimeMillis() + 15_000L
        while (System.currentTimeMillis() < loadDeadline) {
            delay(1500L)
            dump = Automation.dump(140)
            if (parse(dump).any {
                    it.label.contains(app.title) || it.label == "安装" ||
                        it.label.equals("Install", true) || it.label == "打开" ||
                        it.label.equals("Open", true)
                }
            ) break
        }
        if (dump.isBlank()) return "商店页面没加载出来，稍后再试"
        val firstItems = parse(dump)
        val hasInstall = firstItems.any {
            it.label == "安装" || it.label.equals("Install", true) || it.label.startsWith("安装")
        }
        val hasOpen = firstItems.any { it.label == "打开" || it.label.equals("Open", true) }
        if (hasOpen) return "已经在 GBox 商店里装好了 ${app.title}，在 GBox 里打开它即可"
        if (!hasInstall && (dump.contains("登录") || dump.contains("Sign in"))) {
            return "需要先在 GBox 的商店里登录 Google 账号，登录后再点一次「GBox 商店下载」"
        }
        val installWords = listOf("安装", "Install", "获取", "Get", "下载", "Download", "更新", "Update")
        val deadline = System.currentTimeMillis() + 240_000L
        var tapped = false
        while (System.currentTimeMillis() < deadline) {
            val items = parse(Automation.dump(140))
            val open = items.firstOrNull {
                !it.editable && (it.label == "打开" || it.label.equals("Open", true))
            }
            if (open != null) return "已在 GBox 商店里装好 ${app.title}，在 GBox 里打开它即可"
            val btn = items.firstOrNull { it ->
                !it.editable && installWords.any { w -> it.label == w || it.label.startsWith(w) }
            }
            if (btn != null) {
                if (!tapped) {
                    if (Automation.tap(btn.index)) {
                        tapped = true
                        onStep("已点「${btn.label}」，等它下完…")
                    }
                }
            } else if (tapped) {
                onStep("正在下载 / 安装，等 GBox 里出现「打开」…")
            }
            delay(2500L)
        }
        return if (tapped) {
            "已在 GBox 商店点了「安装」，但还没看到「打开」：请到 GBox 里确认下载进度"
        } else {
            "没找到「安装」按钮：可能要先登录 Google 账号，或这个应用在 GBox 商店里不可用"
        }
    }

    /** 系统里有就直接打开；否则通过 GBox 商店详情页的「打开」进入 GBox 容器里的应用。 */
    private suspend fun launchApp(context: Context, app: GboxApp): Boolean {
        if (installed(context, app.pkg) && launch(context, app.pkg)) return true
        if (!gboxInstalled(context)) return false
        if (!openInGboxStore(context, app.pkg)) return false
        val deadline = System.currentTimeMillis() + 15_000L
        while (System.currentTimeMillis() < deadline) {
            delay(1200L)
            val items = parse(Automation.dump(140))
            val open = items.firstOrNull {
                !it.editable && (it.label == "打开" || it.label.equals("Open", true))
            }
            if (open != null && Automation.tap(open.index)) {
                delay(1200L)
                return true
            }
        }
        return false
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
        if (!usable(context, app)) return null
        if (!launchApp(context, app)) return null

        // 1. 等界面：每 1s dump 一次，最多 20s。看到应用包名 / 可输入框就算就绪。
        //    不能靠「出现应用名」判断：GBox 商店详情页里也有应用名，会提前误判。
        var firstDump = ""
        var up = false
        val uiDeadline = System.currentTimeMillis() + 20_000L
        while (System.currentTimeMillis() < uiDeadline) {
            val d = Automation.dump(120)
            val pkg = packageOf(d)
            if (pkg == app.pkg || parse(d).any { it.editable }) {
                firstDump = d
                up = true
                break
            }
            delay(1000L)
        }
        if (!up) return null

        // 2. 输入
        if (!typePrompt(firstDump, text, app)) return null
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

    private suspend fun typePrompt(dump: String, text: String, app: GboxApp): Boolean {
        // 先直接 input：Automation.input 会选已聚焦或第一个可输入框
        if (parse(dump).any { it.editable } && Automation.input(text)) return true
        // 再点常见占位文字，把输入框激活后重试
        for (hint in listOf(
            "Ask anything", "Ask Gemini", "Message", "Message ChatGPT",
            "Ask ${app.title}", "Message ${app.title}",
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
