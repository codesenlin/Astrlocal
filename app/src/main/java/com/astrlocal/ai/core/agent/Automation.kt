package com.astrlocal.ai.core.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.content.pm.ResolveInfo
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.milliseconds

/**
 * 手机操控执行层：dump 把屏幕读成带序号的清单，tap/input/swipe 按序号或坐标操作。
 * 节点操作全部在主线程执行；所有失败一律返回 false，不向上抛异常。
 */
object Automation {

    /** 服务是否已连接。 */
    @Volatile
    var ready: Boolean = false
        private set

    /** 无障碍服务在系统设置里显示的入口名。 */
    const val serviceLabel: String = "AstrLocal 手机操控"

    @Volatile
    private var svc: AstrAccessService? = null

    @Volatile
    private var lastPkg: String = ""

    /** 上一次 dump 的清单，tap/longPress 用它把序号换成坐标。 */
    @Volatile
    private var lastItems: List<Item> = emptyList()

    private val spaceRegex = Regex("\\s+")

    // ---------- 生命周期 ----------

    fun attach(s: AstrAccessService) {
        svc = s
        ready = true
        // 兜底：确认能拿到多窗口节点，XML 里已开，这里防止被系统重置
        runCatching {
            val info = s.serviceInfo ?: return@runCatching
            info.flags = info.flags or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
            s.serviceInfo = info
        }
    }

    fun detach(s: AstrAccessService) {
        if (svc === s) {
            svc = null
            ready = false
            lastItems = emptyList()
        }
    }

    /** 服务把事件包名丢进来，dump 时显示上下文。 */
    internal fun noteEventPackage(pkg: String) {
        lastPkg = pkg
    }

    // ---------- 屏幕信息 ----------

    fun currentPackage(): String {
        val live = if (Looper.myLooper() == Looper.getMainLooper()) {
            runCatching {
                val s = svc ?: return@runCatching ""
                val n = s.rootNode() ?: return@runCatching ""
                try {
                    n.packageName?.toString().orEmpty()
                } finally {
                    releaseNode(n)
                }
            }.getOrDefault("")
        } else {
            ""
        }
        return live.ifEmpty { lastPkg }
    }

    fun lastEventPackage(): String = lastPkg

    fun screenSize(): Pair<Int, Int> {
        val s = svc ?: return 0 to 0
        return runCatching {
            val m = s.resources.displayMetrics
            m.widthPixels to m.heightPixels
        }.getOrDefault(0 to 0)
    }

    // ---------- 看屏幕 ----------

    /**
     * 把当前屏幕的可见文字/按钮列成带序号的清单。
     * 每行形如：[3] 按钮 "登录"  (可点) / [5] 文本 "用户名" / [7] 输入框 ""  (可输入)
     */
    fun dump(limit: Int = 90): String {
        val cap = limit.coerceIn(1, 300)
        val res = onMainBlocking(2000) {
            val snap = buildSnapshot(cap) ?: return@onMainBlocking null
            try {
                snap.pkg to snap.items
            } finally {
                snap.release()
            }
        }
        if (res == null) {
            return "当前应用：未知\n（读不到屏幕：无障碍服务可能没开，或在系统设置里打开「AstrLocal 手机操控」）"
        }
        val [pkg, items] = res
        lastItems = items
        val sb = StringBuilder("当前应用：")
        sb.append(pkg.ifEmpty { "未知" })
        if (items.isEmpty()) {
            sb.append('\n').append("（屏幕上没有可识别的文字或按钮）")
            return sb.toString()
        }
        for (it in items) sb.append('\n').append(it.line())
        return sb.toString()
    }

    // ---------- 点击/长按 ----------

    suspend fun tap(index: Int): Boolean = runCatching {
        val item = itemAt(index) ?: return@runCatching false
        // 先按坐标手势点，兼容那些可点区域画在子节点上的控件
        if (pressAt(item.x, item.y, 60L)) return@runCatching true
        // 手势失败再退回节点 ACTION_CLICK
        clickNode(index)
    }.getOrDefault(false)

    suspend fun tapText(text: String): Boolean = runCatching {
        val q = text.trim()
        if (q.isEmpty()) return@runCatching false
        val pt = withContext(Dispatchers.Main) { findTextCenter(q) }
        if (pt != null && pressAt(pt.first, pt.second, 60L)) return@runCatching true
        clickTextNode(q)
    }.getOrDefault(false)

    suspend fun longPress(index: Int): Boolean = runCatching {
        val item = itemAt(index) ?: return@runCatching false
        pressAt(item.x, item.y, 600L)
    }.getOrDefault(false)

    // ---------- 输入 ----------

    suspend fun input(text: String): Boolean = runCatching {
        withContext(Dispatchers.Main) {
            val snap = buildSnapshot(200) ?: return@withContext false
            try {
                val fields = snap.nodes.filterNotNull().filter { isEditable(it) }
                val target = fields.firstOrNull { runCatching { it.isFocused }.getOrDefault(false) }
                    ?: fields.firstOrNull()
                    ?: return@withContext false
                setText(target, text)
            } finally {
                snap.release()
            }
        }
    }.getOrDefault(false)

    // ---------- 滑动与全局动作 ----------

    /** 从屏幕中心按 dx,dy 位移滑动。 */
    suspend fun swipe(dx: Int, dy: Int, durationMs: Long = 320): Boolean = runCatching {
        val [w, h] = screenSize()
        if (w < 8 || h < 8) return@runCatching false
        val cx = w / 2f
        val cy = h / 2f
        val tx = (cx + dx).coerceIn(2f, (w - 3).toFloat())
        val ty = (cy + dy).coerceIn(2f, (h - 3).toFloat())
        val path = Path()
        path.moveTo(cx, cy)
        path.lineTo(tx, ty)
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(80L, 3000L)))
            .build()
        dispatchWait(g, durationMs + 2000L)
    }.getOrDefault(false)

    fun back(): Boolean = global(AccessibilityService.GLOBAL_ACTION_BACK)

    fun home(): Boolean = global(AccessibilityService.GLOBAL_ACTION_HOME)

    fun recents(): Boolean = global(AccessibilityService.GLOBAL_ACTION_RECENTS)

    /** 下拉通知栏。 */
    fun notifications(): Boolean = global(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)

    /** 单纯的等待，调用方断开协程即可打断。 */
    suspend fun waitFor(ms: Long) {
        delay(ms.coerceIn(0L, 60_000L).milliseconds)
    }

    // ---------- 打开应用 ----------

    suspend fun openApp(query: String): Boolean = runCatching {
        val s = svc ?: return@runCatching false
        val q = query.trim()
        if (q.isEmpty()) return@runCatching false
        val pm = s.packageManager
        val apps: List<Triple<String, String, String>> = withContext(Dispatchers.IO) {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved: List<ResolveInfo> =
                runCatching { pm.queryIntentActivities(intent, 0) }.getOrDefault(emptyList())
            resolved.mapNotNull { ri ->
                val ai = ri.activityInfo ?: return@mapNotNull null
                val pkg = ai.packageName ?: return@mapNotNull null
                val label = runCatching { ri.loadLabel(pm).toString() }.getOrDefault("")
                Triple(pkg, label, ai.name)
            }.distinctBy { it.first }
        }
        // 先包名精确匹配，再按应用名忽略大小写包含匹配
        val hit = apps.firstOrNull { it.first == q }
            ?: apps.firstOrNull { it.first.equals(q, ignoreCase = true) }
            ?: apps.firstOrNull { it.second.contains(q, ignoreCase = true) }
        if (hit == null) {
            // 列表里没有，按包名直连（部分应用没有 launcher 入口的兜底）
            val direct = runCatching { pm.getLaunchIntentForPackage(q) }.getOrNull()
                ?: return@runCatching false
            val ok = runCatching {
                s.startActivity(direct.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.isSuccess
            if (ok) delay(400L.milliseconds)
            return@runCatching ok
        }
        val launch = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setClassName(hit.first, hit.third)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        val ok = runCatching { s.startActivity(launch) }.isSuccess
        if (ok) delay(400L.milliseconds)
        ok
    }.getOrDefault(false)

    // ---------- 内部：清单与节点 ----------

    private fun itemAt(index: Int): Item? = lastItems.firstOrNull { it.index == index }

    private fun isEditable(n: AccessibilityNodeInfo): Boolean =
        runCatching { n.isEditable }.getOrDefault(false) ||
            runCatching { n.className?.toString()?.contains("EditText") == true }.getOrDefault(false)

    private fun global(action: Int): Boolean {
        val s = svc ?: return false
        return runCatching { s.performGlobal(action) }.getOrDefault(false)
    }

    /** 按序号在最新一屏里找节点并点它。 */
    private suspend fun clickNode(index: Int): Boolean = runCatching {
        withContext(Dispatchers.Main) {
            val snap = buildSnapshot(index.coerceIn(1, 200)) ?: return@withContext false
            try {
                val n = snap.nodes.getOrNull(index - 1) ?: return@withContext false
                runCatching { n.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
            } finally {
                snap.release()
            }
        }
    }.getOrDefault(false)

    /** 在主线程扫一遍，返回第一个命中文本的可点（或可输入）节点的中心。 */
    private fun findTextCenter(q: String): Pair<Int, Int>? {
        val snap = buildSnapshot(200) ?: return null
        try {
            var fallback: Pair<Int, Int>? = null
            for (n in snap.nodes) {
                if (n == null || !matches(n, q)) continue
                val c = centerOf(n) ?: continue
                val clickable = runCatching { n.isClickable }.getOrDefault(false)
                if (clickable || isEditable(n)) return c
                if (fallback == null) fallback = c
            }
            return fallback
        } finally {
            snap.release()
        }
    }

    /** 手势点不到时，直接对节点做 ACTION_CLICK（必要时往上找可点的祖先）。 */
    private suspend fun clickTextNode(q: String): Boolean = runCatching {
        withContext(Dispatchers.Main) {
            val snap = buildSnapshot(200) ?: return@withContext false
            try {
                val n = snap.nodes.filterNotNull().firstOrNull { matches(it, q) }
                    ?: return@withContext false
                var cur: AccessibilityNodeInfo? = n
                var depth = 0
                while (cur != null && depth < 5) {
                    if (runCatching { cur.isClickable }.getOrDefault(false) &&
                        runCatching { cur.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
                    ) {
                        return@withContext true
                    }
                    cur = runCatching { cur.parent }.getOrNull()?.let { snap.track(it) }
                    depth++
                }
                false
            } finally {
                snap.release()
            }
        }
    }.getOrDefault(false)

    private fun setText(n: AccessibilityNodeInfo, text: String): Boolean {
        val args = Bundle()
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        if (runCatching { n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }.getOrDefault(false)) {
            return true
        }
        runCatching { n.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
        return runCatching { n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }.getOrDefault(false)
    }

    /** BFS 收集一屏，返回清单与对应节点（调用方 release）。服务未连接返回 null。 */
    private fun buildSnapshot(limit: Int): Snapshot? {
        val s = svc ?: return null
        val root = s.rootNode() ?: return Snapshot(emptyList(), emptyList(), lastPkg)
        val items = ArrayList<Item>(limit)
        val nodes = ArrayList<AccessibilityNodeInfo?>(limit)
        val snap = Snapshot(items, nodes, root.packageName?.toString().orEmpty().ifEmpty { lastPkg })
        snap.track(root)
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var lastLabel = ""
        while (queue.isNotEmpty() && items.size < limit) {
            val n = queue.removeFirst()
            // 不可见节点整枝跳过
            if (!runCatching { n.isVisibleToUser }.getOrDefault(true)) continue
            val count = runCatching { n.childCount }.getOrDefault(0)
            for (i in 0 until count) {
                val c = runCatching { n.getChild(i) }.getOrNull() ?: continue
                if (c === n) {
                    releaseNode(c)
                    continue
                }
                snap.track(c)
                queue.add(c)
            }
            val text = clean(n.text?.toString().orEmpty())
            val desc = clean(n.contentDescription?.toString().orEmpty())
            val label = text.ifEmpty { desc }
            val editable = isEditable(n)
            val clickable = runCatching { n.isClickable }.getOrDefault(false)
            // 无文字且不可输入的节点对模型没用
            if (label.isEmpty() && !editable) continue
            if (label.isNotEmpty()) {
                // 相邻同名只留一个
                if (label == lastLabel) continue
                lastLabel = label
            }
            val c = centerOf(n) ?: continue
            items.add(Item(items.size + 1, label, clickable, editable, c.first, c.second))
            nodes.add(n)
        }
        return snap
    }

    /** 节点中心坐标，bounds 为空时用父节点的。 */
    private fun centerOf(n: AccessibilityNodeInfo): Pair<Int, Int>? {
        val r = Rect()
        runCatching { n.getBoundsInScreen(r) }
        if (r.width() > 0 && r.height() > 0) return r.centerX() to r.centerY()
        val p = runCatching { n.parent }.getOrNull() ?: return null
        try {
            val pr = Rect()
            runCatching { p.getBoundsInScreen(pr) }
            if (pr.width() > 0 && pr.height() > 0) return pr.centerX() to pr.centerY()
            return null
        } finally {
            releaseNode(p)
        }
    }

    private fun matches(n: AccessibilityNodeInfo, q: String): Boolean {
        val t = n.text?.toString().orEmpty()
        val d = n.contentDescription?.toString().orEmpty()
        return t.contains(q, ignoreCase = true) || d.contains(q, ignoreCase = true)
    }

    private fun clean(raw: String): String {
        if (raw.isEmpty()) return ""
        val flat = raw.replace('\n', ' ').replace('\r', ' ').replace('"', ' ')
        val squeezed = spaceRegex.replace(flat, " ").trim()
        return if (squeezed.length > 48) squeezed.take(48) + "…" else squeezed
    }

    // ---------- 内部：手势 ----------

    private suspend fun pressAt(x: Int, y: Int, durationMs: Long): Boolean {
        val [w, h] = screenSize()
        if (w < 8 || h < 8) return false
        val px = x.coerceIn(2, w - 3).toFloat()
        val py = y.coerceIn(2, h - 3).toFloat()
        val path = Path()
        path.moveTo(px, py)
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(1L, 5000L)))
            .build()
        return dispatchWait(g, durationMs + 2000L)
    }

    /** 派发手势并等回调，超时或未提交都算失败。 */
    private suspend fun dispatchWait(g: GestureDescription, timeoutMs: Long = 2500L): Boolean {
        val s = svc ?: return false
        val r = withTimeoutOrNull(timeoutMs.milliseconds) {
            suspendCancellableCoroutine { cont ->
                val sent = runCatching {
                    s.dispatch(g, cb = { ok -> if (cont.isActive) cont.resume(ok) })
                }.getOrDefault(false)
                if (!sent && cont.isActive) cont.resume(false)
            }
        }
        return r ?: false
    }

    /** 非主线程调用时切到主线程执行并等结果；超时或异常返回 null。 */
    private fun <T> onMainBlocking(timeoutMs: Long = 2000L, block: () -> T): T? {
        if (Looper.myLooper() == Looper.getMainLooper()) return runCatching(block).getOrNull()
        return runCatching {
            runBlocking { withTimeoutOrNull(timeoutMs.milliseconds) { withContext(Dispatchers.Main) { block() } } }
        }.getOrNull()
    }

    // ---------- 内部：数据结构 ----------

    /** 清单里的一行。 */
    private class Item(
        val index: Int,
        val label: String,
        val clickable: Boolean,
        val editable: Boolean,
        val x: Int,
        val y: Int
    ) {
        fun line(): String {
            val q = "\"$label\""
            return when {
                editable -> "[$index] 输入框 $q  (可输入)"
                clickable -> "[$index] 按钮 $q  (可点)"
                else -> "[$index] 文本 $q"
            }
        }
    }

    /** 一次遍历的结果，统一回收节点。 */
    private class Snapshot(
        val items: List<Item>,
        val nodes: List<AccessibilityNodeInfo?>,
        val pkg: String
    ) {
        private val owned = ArrayList<AccessibilityNodeInfo>()

        fun track(n: AccessibilityNodeInfo): AccessibilityNodeInfo {
            owned.add(n)
            return n
        }

        fun release() {
            owned.forEach { releaseNode(it) }
            owned.clear()
        }
    }
}

/** API 33 起节点由系统管理，低版本手动回收。 */
private fun releaseNode(n: AccessibilityNodeInfo?) {
    if (n == null || Build.VERSION.SDK_INT >= 33) return
    @Suppress("DEPRECATION")
    try {
        n.recycle()
    } catch (t: Throwable) {
        // 已被回收或服务断开，忽略
    }
}
