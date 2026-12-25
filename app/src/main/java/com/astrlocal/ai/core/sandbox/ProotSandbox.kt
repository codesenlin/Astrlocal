package com.astrlocal.ai.core.sandbox

import android.content.Context
import android.os.Build
import android.system.Os
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.InputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/**
 * 内置的 Linux 用户态：Alpine rootfs + PRoot。
 *
 * 为什么这条路能走通：Android 10 起应用私有目录是 noexec 挂载的，rootfs 里解出来的
 * `/bin/sh` 直接 exec 会 EACCES。PRoot 不 exec 任何 guest 文件 —— 它自己（从
 * nativeLibraryDir 这个可执行目录跑）ptrace 住子进程，在用户态把 guest 的
 * execve/stat/open 翻译成"rootfs 里的路径 + 自己加载 ELF"，所以 noexec 挡不住它。
 *
 * 四个 so 的来历（Termux 官方仓库对应架构的包，已按 jniLibs 只能打包 lib*.so 的规则改名）：
 *  - libproot.so        ← proot 5.1.107.105，DT_NEEDED 里的 libtalloc.so.2 已改写成
 *                         libtalloc.so（等长替换成 \0\0，.dynstr 偏移不变）
 *  - libtalloc.so       ← libtalloc 的 libtalloc.so.2*（arm64 一份是 2.5.0，其余三架构 2.6.0）
 *  - libandroid-shmem.so← libandroid-shmem 0.7
 *  - libproot_loader.so ← proot 的 libexec/proot/loader，靠 PROOT_LOADER 指过去
 *                         （proot 二进制里硬编码的是 /data/data/com.termux/...）
 *
 * 四套架构（arm64-v8a / armeabi-v7a / x86_64 / x86）各一份；rootfs 也是按 ABI 分目录
 * 放的 Alpine 3.20.0 minirootfs（assets/proot/<abi>/alpine-minirootfs.tar.gz）。
 */
class ProotSandbox(context: Context) {

    data class SandboxState(
        val ready: Boolean = false,
        val busy: Boolean = false,
        val message: String = "尚未初始化",
        val rootfs: String = "",
        val alpineVersion: String = ""
    )

    private val app: Context = context.applicationContext

    /** 当前设备主 ABI（arm64-v8a / armeabi-v7a / x86_64 / x86），决定用哪一套 proot 与 rootfs。 */
    private val abiTag: String = Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a"

    /** assets 里的 rootfs 版本；sealed 过就不再重复解包。 */
    private val assetVersion = "alpine-3.20.0-$abiTag"

    /** 本 ABI 的 rootfs 资产路径；aapt2 可能把 .gz 解掉，rootfsAsset() 会两种名字都试。 */
    private val rootfsAssetPath = "proot/$abiTag/alpine-minirootfs.tar.gz"

    private val baseDir = File(app.filesDir, "proot")
    val rootfs: File = File(baseDir, "alpine")

    /** host 侧映射：guest 的 `/host` 就是 App 的 filesDir。 */
    val hostDir: File = app.filesDir

    /** AI 工作区（Workspace 的应用目录模式）：guest 的 `/workspace` 就是它，读写文件两边一致。 */
    val workspaceDir: File = File(app.getExternalFilesDir(null) ?: app.filesDir, "workspace")

    private val tmpDir = File(baseDir, "tmp")
    private val stampFile = File(baseDir, ".rootfs")
    private val nativeDir = File(app.applicationInfo.nativeLibraryDir)
    private val prootBin = File(nativeDir, "libproot.so")
    private val loaderBin = File(nativeDir, "libproot_loader.so")

    private val _state = MutableStateFlow(SandboxState())
    val state: StateFlow<SandboxState> = _state.asStateFlow()

    @Volatile
    private var lastError: String = ""

    init {
        refresh()
    }

    /** 只读状态：不解包、不跑进程（界面每次进屏都能安全调）。 */
    fun refresh() {
        val installed = stampFile.isFile && stampFile.readText().trim() == assetVersion &&
            File(rootfs, "bin/busybox").exists()
        val version = if (installed) readAlpineVersion() else ""
        _state.value = SandboxState(
            ready = installed,
            busy = false,
            message = when {
                installed -> "rootfs 就绪 · Alpine $version"
                lastError.isNotBlank() -> "上次初始化失败：$lastError"
                else -> "首次使用需要解包（约 5 秒）"
            },
            rootfs = rootfs.absolutePath,
            alpineVersion = version
        )
    }

    /**
     * 解包 rootfs + 配置网络文件 + 给 proot/loader 置执行位。
     *
     * 阻塞函数：调用方必须在 IO 线程跑（界面用 Dispatchers.IO）。重复调用是安全的：
     * 已经就绪就只回一行日志。
     */
    @Synchronized
    fun ensureReady(onLog: (String) -> Unit) {
        if (_state.value.ready) {
            onLog("rootfs 已在 ${rootfs.absolutePath}，跳过解包")
            return
        }
        _state.value = _state.value.copy(busy = true, message = "正在解包 rootfs…")
        val started = System.currentTimeMillis()
        try {
            baseDir.mkdirs()
            tmpDir.mkdirs()
            if (!File(rootfs, "bin/busybox").exists()) {
                extractRootfs(onLog)
            } else {
                onLog("检测到上次解包的残留，只补配置")
            }
            configure(onLog)
            stampFile.writeText(assetVersion)
            val version = readAlpineVersion()
            lastError = ""
            _state.value = SandboxState(
                ready = true,
                busy = false,
                message = "就绪 · Alpine $version · ${System.currentTimeMillis() - started} ms",
                rootfs = rootfs.absolutePath,
                alpineVersion = version
            )
            onLog("rootfs 就绪：Alpine $version（${rootfs.absolutePath}）")
            onLog("host 目录已映射到 guest 的 /host：${hostDir.absolutePath}")
        } catch (t: Throwable) {
            val msg = t.message ?: t.toString()
            lastError = msg
            _state.value = _state.value.copy(busy = false, ready = false, message = "初始化失败：$msg")
            onLog("初始化失败：${t::class.java.simpleName}: $msg")
        }
    }

    /**
     * 跑一条 guest 命令，逐行回调输出，返回退出码（超时返回 124，启动失败返回 -1）。
     *
     * `cmd[0]` 可以写 guest 绝对路径，也可以只写名字（`apk` / `sh`）—— 名字会在 rootfs 的
     * bin/sbin/usr/bin/usr/sbin 里解析成绝对路径。**不要**指望交给 proot 去 PATH 里找：
     * proot 是用 host 的 PATH 找 argv[0] 的，`sh` 会被解析成 /system/bin/sh 而失败。
     */
    fun exec(cmd: List<String>, onLine: (String) -> Unit, timeoutSec: Int = 120): Int {
        if (cmd.isEmpty()) return -1
        if (!_state.value.ready) {
            onLine("沙箱还没初始化：先在页面上点「初始化」")
            return -1
        }
        prepareExecutable()
        val args = mutableListOf(
            prootBin.absolutePath,
            "-r", rootfs.absolutePath,
            "-0",
            "-w", "/root",
            "-b", "/dev",
            "-b", "/proc",
            "-b", "/sys",
            "-b", "${hostDir.absolutePath}:/host",
            "-b", "${workspaceDir.absolutePath}:/workspace",
            resolveBin(cmd.first())
        )
        args.addAll(cmd.drop(1))

        var proc: Process? = null
        return try {
            val pb = ProcessBuilder(args).redirectErrorStream(true)
            pb.directory(baseDir)
            pb.environment().apply {
                clear()
                put("LD_LIBRARY_PATH", nativeDir.absolutePath)
                put("PROOT_LOADER", loaderBin.absolutePath)
                put("PROOT_TMP_DIR", tmpDir.absolutePath)
                put("HOME", "/root")
                put("PATH", "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin")
                put("LANG", "C.UTF-8")
                put("TERM", "xterm-256color")
            }
            proc = pb.start()
            pump(proc, timeoutSec, onLine)
        } catch (t: Throwable) {
            onLine("启动 proot 失败：${t::class.java.simpleName}: ${t.message}")
            -1
        } finally {
            runCatching { proc?.destroy() }
        }
    }

    /** 在 guest 的 busybox sh 里跑一段脚本（`sh -lc "<script>"`）。 */
    fun runScript(script: String, onLine: (String) -> Unit, timeoutSec: Int = 120): Int =
        exec(listOf("/bin/sh", "-lc", script), onLine, timeoutSec)

    /** 跑一条命令行：先在 cwd 里 cd，再执行（每条命令都是新进程，cwd 由界面记住）。 */
    fun runLine(line: String, cwd: String, onLine: (String) -> Unit, timeoutSec: Int = 120): Int {
        val dir = cwd.ifBlank { "/root" }
        val script = if (line.trim() == dir) line else "cd ${quote(dir)} 2>/dev/null || cd /; $line"
        return runScript(script, onLine, timeoutSec)
    }

    /** `/host` 这类 guest 路径 → host 上的真实路径，给界面显示用。 */
    fun hostPathOf(guest: String): String = when {
        guest == "/host" || guest.startsWith("/host/") ->
            hostDir.absolutePath + guest.removePrefix("/host")
        guest == "/" -> rootfs.absolutePath
        else -> rootfs.absolutePath + guest
    }

    // ------------------------------------------------------------------ rootfs

    private fun extractRootfs(onLog: (String) -> Unit) {
        val name = rootfsAsset()
        onLog("解包 $name → ${rootfs.absolutePath}")
        rootfs.deleteRecursively()
        rootfs.mkdirs()
        val count = app.assets.open(name).use { raw ->
            val buf = java.io.BufferedInputStream(raw, 64 * 1024)
            buf.mark(4)
            val magic = ByteArray(2)
            buf.read(magic)
            buf.reset()
            // aapt2 会把 .gz 资源解开再打包（名字也去掉 .gz），所以要按魔数判断，而不是按扩展名
            if (magic[0] == 0x1f.toByte() && magic[1] == 0x8b.toByte()) {
                GZIPInputStream(buf, 64 * 1024).use { tar -> unpackTar(tar, rootfs, onLog) }
            } else {
                unpackTar(buf, rootfs, onLog)
            }
        }
        onLog("解包完成：$count 个条目")
    }

    /** `alpine-minirootfs.tar.gz` 与 `alpine-minirootfs.tar` 都试一遍：打包工具会改名。 */
    private fun rootfsAsset(): String {
        val plain = rootfsAssetPath.removeSuffix(".gz")
        return listOf(rootfsAssetPath, plain).firstOrNull { candidate ->
            runCatching { app.assets.open(candidate).close() }.isSuccess
        } ?: rootfsAssetPath
    }

    /**
     * 只认 tar 的三种类型（普通文件 / 目录 / 符号链接）就够 Alpine minirootfs 用了；
     * pax 长名头和 GNU longname 也一并处理，换更新的 rootfs（含长路径）不会崩。
     */
    private fun unpackTar(input: InputStream, root: File, onLog: (String) -> Unit): Int {
        val hdr = ByteArray(512)
        var paxPath: String? = null
        var paxLink: String? = null
        var count = 0
        var symlinkFail = 0
        val rootCanon = root.canonicalPath

        while (true) {
            if (!readFully(input, hdr, 512)) break
            if (hdr.all { it == 0.toByte() }) break

            val rawName = cstr(hdr, 0, 100)
            val mode = octal(hdr, 100, 8)
            val size = octal(hdr, 124, 12)
            val type = hdr[156].toInt().toChar()
            val rawLink = cstr(hdr, 157, 100)
            val prefix = cstr(hdr, 345, 155)
            var name = if (prefix.isNotEmpty()) "$prefix/$rawName" else rawName

            if (type == 'x' || type == 'g' || type == 'L' || type == 'K') {
                val body = readExact(input, size.toInt())
                if (type == 'x' || type == 'g') {
                    val rec = parsePax(body)
                    if (type == 'x') {
                        paxPath = rec["path"] ?: paxPath
                        paxLink = rec["linkpath"] ?: paxLink
                    }
                } else if (type == 'L') {
                    paxPath = body.toString(Charsets.UTF_8).trimEnd('\u0000')
                } else {
                    paxLink = body.toString(Charsets.UTF_8).trimEnd('\u0000')
                }
                skipPadding(input, size)
                continue
            }
            if (paxPath != null) name = paxPath!!
            val link = paxLink ?: rawLink
            paxPath = null
            paxLink = null

            val rel = name.trimStart('.', '/').trimEnd('/')
            if (rel.isEmpty()) {
                skipPadding(input, size)
                continue
            }
            val dest = File(root, rel)
            // 防御 tar 里的 ../ 逃逸：解包目标必须还在 rootfs 里
            if (!dest.canonicalPath.startsWith(rootCanon + File.separator)) {
                onLog("跳过越界条目：$name")
                skipPadding(input, size)
                continue
            }
            when (type) {
                '5' -> dest.mkdirs()
                '2' -> {
                    dest.parentFile?.mkdirs()
                    if (dest.exists() || isLink(dest)) dest.delete()
                    if (!symlink(link, dest)) symlinkFail++
                }
                '1' -> {
                    val src = File(root, link.trimStart('.', '/'))
                    if (src.isFile) {
                        dest.parentFile?.mkdirs()
                        dest.delete()
                        runCatching { src.copyTo(dest, overwrite = true) }
                    }
                }
                else -> {
                    dest.parentFile?.mkdirs()
                    dest.delete()
                    dest.outputStream().buffered().use { out ->
                        copyExact(input, out, size)
                    }
                    if (mode and 0x49 != 0L) dest.setExecutable(true, false)
                    dest.setReadable(true, false)
                }
            }
            skipPadding(input, size)
            count++
            if (count % 100 == 0) onLog("…已解出 $count 个条目")
        }
        if (symlinkFail > 0) {
            onLog("警告：$symlinkFail 个符号链接没能创建（文件系统不支持 symlink 时 guest 会缺命令）")
        }
        return count
    }

    private fun configure(onLog: (String) -> Unit) {
        val etc = File(rootfs, "etc").apply { mkdirs() }
        // resolv.conf / hosts：rootfs 里没有（Alpine 启动时才生成），自己不写就没 DNS
        val resolv = File(etc, "resolv.conf")
        if (resolv.exists()) resolv.delete()
        resolv.writeText("nameserver 8.8.8.8\nnameserver 223.5.5.5\n")
        val hosts = File(etc, "hosts")
        if (hosts.exists()) hosts.delete()
        hosts.writeText(
            "127.0.0.1 localhost localhost.localdomain\n" +
                "::1 localhost ip6-localhost ip6-loopback\n"
        )
        listOf("root", "dev", "proc", "sys", "tmp", "host", "etc/apk").forEach {
            File(rootfs, it).mkdirs()
        }
        tmpDir.mkdirs()
        prepareExecutable()
        onLog("已写 /etc/resolv.conf（8.8.8.8 / 223.5.5.5）与 /etc/hosts")
    }

    /**
     * filesDir 是 noexec，能执行的只有 nativeLibraryDir。nativeLibraryDir 里随包解出来的 so
     * 一般是 755，但个别 ROM 给 644 —— 每次跑之前补一次执行位，失败也不拦流程。
     */
    private fun prepareExecutable() {
        listOf(prootBin, loaderBin).forEach { f ->
            if (f.isFile && (!f.canExecute() || !f.canRead())) {
                f.setExecutable(true, false)
                f.setReadable(true, false)
            }
        }
    }

    private fun resolveBin(bin: String): String {
        if (bin.contains('/')) return bin
        val candidates = listOf("/bin/$bin", "/usr/bin/$bin", "/sbin/$bin", "/usr/sbin/$bin")
        return candidates.firstOrNull { File(rootfs, it.removePrefix("/")).exists() } ?: "/bin/$bin"
    }

    private fun readAlpineVersion(): String {
        val f = File(rootfs, "etc/alpine-release")
        val raw = runCatching { f.readText() }.getOrDefault("")
        return raw.trim().ifBlank { "3.20" }
    }

    // ------------------------------------------------------------------ process

    /**
     * 逐行抽输出。读线程 + 队列是为了让超时真的生效：直接 readLine() 时进程不吭声就永远卡死。
     */
    private fun pump(proc: Process, timeoutSec: Int, onLine: (String) -> Unit): Int {
        val queue = LinkedBlockingQueue<String>()
        val reader = Thread({
            runCatching {
                proc.inputStream.bufferedReader(Charsets.UTF_8).use { r ->
                    while (true) {
                        val line = r.readLine() ?: break
                        queue.offer(line)
                    }
                }
            }
        }, "proot-out").apply {
            isDaemon = true
            start()
        }

        val deadline = System.currentTimeMillis() + timeoutSec * 1000L
        while (true) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) {
                onLine("（超过 ${timeoutSec}s，已终止）")
                runCatching { proc.destroyForcibly() }
                return 124
            }
            val line = queue.poll(minOf(left, 200L), TimeUnit.MILLISECONDS)
            if (line != null) {
                onLine(line)
                continue
            }
            if (!proc.isAlive) {
                // 进程已退出：把队列里剩下的行吐干净再收工
                while (true) {
                    val rest = queue.poll(50, TimeUnit.MILLISECONDS) ?: break
                    onLine(rest)
                }
                reader.join(500)
                return runCatching { proc.waitFor(2, TimeUnit.SECONDS); proc.exitValue() }
                    .getOrDefault(-1)
            }
        }
    }

    // ------------------------------------------------------------------ tar 原语

    private fun readFully(input: InputStream, buf: ByteArray, len: Int): Boolean {
        var off = 0
        while (off < len) {
            val n = input.read(buf, off, len - off)
            if (n < 0) return off > 0
            off += n
        }
        return true
    }

    private fun readExact(input: InputStream, len: Int): ByteArray {
        val buf = ByteArray(len)
        if (len > 0 && !readFully(input, buf, len)) throw java.io.EOFException("tar 头声明 $len 字节，实际不够")
        return buf
    }

    private fun copyExact(input: InputStream, out: java.io.OutputStream, len: Long) {
        var left = len
        val buf = ByteArray(64 * 1024)
        while (left > 0) {
            val n = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
            if (n < 0) throw java.io.EOFException("tar 数据提前结束")
            out.write(buf, 0, n)
            left -= n
        }
    }

    private fun skipPadding(input: InputStream, size: Long) {
        val pad = ((512 - (size % 512)) % 512).toInt()
        if (pad > 0 && !readFully(input, ByteArray(pad), pad)) throw java.io.EOFException("tar 填充不足")
    }

    private fun octal(hdr: ByteArray, off: Int, len: Int): Long {
        // GNU base-256：最高位置 1 时是大端整数（超大文件才用得到）
        if (hdr[off].toInt() and 0x80 != 0) {
            var v = 0L
            for (i in off until off + len) v = (v shl 8) or (hdr[i].toLong() and 0xFF)
            return v and 0x7FFFFFFFFFFFFFFFL
        }
        var v = 0L
        for (i in off until off + len) {
            val c = hdr[i].toInt()
            if (c == 0 || c == ' '.code) continue
            if (c < '0'.code || c > '7'.code) continue
            v = v * 8 + (c - '0'.code)
        }
        return v
    }

    private fun cstr(buf: ByteArray, off: Int, len: Int): String {
        var end = off
        while (end < off + len && buf[end] != 0.toByte()) end++
        return String(buf, off, end - off, Charsets.UTF_8)
    }

    private fun parsePax(body: ByteArray): Map<String, String> {
        val out = HashMap<String, String>()
        var i = 0
        while (i < body.size) {
            var j = i
            while (j < body.size && body[j] != ' '.code.toByte()) j++
            val len = String(body, i, j - i, Charsets.UTF_8).toIntOrNull() ?: break
            if (len <= 0 || i + len > body.size) break
            val rec = String(body, j + 1, i + len - (j + 1) - 1, Charsets.UTF_8)
            val eq = rec.indexOf('=')
            if (eq > 0) out[rec.substring(0, eq)] = rec.substring(eq + 1)
            i += len
        }
        return out
    }

    private fun isLink(f: File): Boolean =
        runCatching { java.nio.file.Files.isSymbolicLink(f.toPath()) }.getOrDefault(false)

    private fun symlink(target: String, link: File): Boolean {
        val ok = runCatching { Os.symlink(target, link.absolutePath) }.isSuccess ||
            runCatching { java.nio.file.Files.createSymbolicLink(link.toPath(), File(target).toPath()) }.isSuccess
        return ok
    }

    private fun quote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

}
