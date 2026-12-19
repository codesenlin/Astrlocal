package com.astrlocal.ai.core.pack

import android.content.Context
import android.os.Build
import android.system.Os
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.tukaani.xz.XZInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

/**
 * 内置的 Gradle 打包能力（移植自 打包助手/AppPackager v1.2，com.yxyy.ide）。
 *
 * 工具链放在 files/toolchain 下：
 *  - Gradle：阿里云镜像的 gradle-8.5-bin.zip
 *  - JDK：Termux 的 bionic openjdk-17（.deb，按设备架构选包，自动装依赖闭包）
 * Android 10+ 不能直接执行私有目录里的 ELF，运行 Gradle 时走 linker64；
 * 打 Android 项目还需要设备上有 Android SDK（packSdkDir 或常见目录自动探测）。
 */
class Packager(private val context: Context) {

    companion object {
        const val DEFAULT_GRADLE_URL =
            "https://mirrors.aliyun.com/gradle/distributions/v8.5.0/gradle-8.5-bin.zip"
        private const val TERMUX_BASE = "https://mirrors.aliyun.com/termux/termux-main"
        const val TERMUX_JDK_VERSION = "17.0.21.1"

        fun termuxArch(): String {
            val abis = Build.SUPPORTED_ABIS.toList()
            return when {
                abis.contains("arm64-v8a") -> "aarch64"
                abis.contains("x86_64") -> "x86_64"
                abis.contains("armeabi-v7a") || abis.contains("armeabi") -> "arm"
                else -> "i686"
            }
        }

        fun defaultJdkUrl(): String =
            "$TERMUX_BASE/pool/main/o/openjdk-17/openjdk-17_${TERMUX_JDK_VERSION}_${termuxArch()}.deb"

        fun defaultGradleUrl(): String = DEFAULT_GRADLE_URL
    }

    val toolDir: File get() = File(context.filesDir, "toolchain")
    val gradleHome: File get() = File(toolDir, "gradle")
    val jdkHome: File get() = File(toolDir, "jdk")

    // ------------------------------------------------------------ 工具链探测

    /** 找 gradle-launcher-*.jar，找不到返回 null */
    fun gradleLauncher(): File? {
        val root = gradleHome
        if (!root.exists()) return null
        val libDirs = mutableListOf(File(root, "lib"))
        root.listFiles()?.filter { it.isDirectory }?.forEach { libDirs.add(File(it, "lib")) }
        for (lib in libDirs) {
            if (!lib.isDirectory) continue
            lib.listFiles { f -> f.isFile && f.name.startsWith("gradle-launcher") && f.name.endsWith(".jar") }
                ?.sortedByDescending { it.name }
                ?.firstOrNull()
                ?.let { return it }
        }
        return null
    }

    /** 递归找 java 可执行文件（Termux JDK 在 lib/jvm/java-17-openjdk/bin/java） */
    fun javaBin(): File? {
        val root = jdkHome
        if (!root.isDirectory) return null
        val stack = ArrayDeque<Pair<File, Int>>()
        stack.add(root to 0)
        var guard = 0
        while (stack.isNotEmpty() && guard < 20000) {
            guard++
            val (dir, depth) = stack.removeFirst()
            if (!dir.isDirectory) continue
            val direct = File(dir, "bin/java")
            if (direct.isFile) return direct
            if (depth >= 6) continue
            dir.listFiles()?.forEach { if (it.isDirectory) stack.add(it to depth + 1) }
        }
        return null
    }

    val hasGradle: Boolean get() = gradleLauncher() != null
    val hasJdk: Boolean get() = javaBin() != null

    // ------------------------------------------------------------ 安装工具链

    suspend fun installGradle(url: String, onProgress: (Int, Long, Long) -> Unit) =
        withContext(Dispatchers.IO) {
            install("gradle", url.trim().ifBlank { DEFAULT_GRADLE_URL }, onProgress)
        }

    suspend fun installJdk(url: String, onProgress: (Int, Long, Long) -> Unit) =
        withContext(Dispatchers.IO) {
            install("jdk", url.trim().ifBlank { defaultJdkUrl() }, onProgress)
        }

    private fun install(id: String, url: String, onProgress: (Int, Long, Long) -> Unit) {
        toolDir.mkdirs()
        val tmp = File(context.cacheDir, "dl_${id}.bin")
        if (tmp.exists()) tmp.delete()

        onProgress(0, 0, -1)
        download(url, tmp, onProgress)

        val extractDir = File(context.cacheDir, "ex_${id}")
        deleteRec(extractDir)
        extractDir.mkdirs()

        when {
            looksLikeZip(tmp) -> unzip(tmp, extractDir)
            looksLikeAr(tmp) -> {
                extractDeb(tmp, extractDir)
                if (id == "jdk") installTermuxDeps(url, extractDir, onProgress)
            }
            else -> openCompressed(tmp).use { input -> extractTar(input, extractDir) }
        }

        // 解压后可能多一层目录，取其内容
        val entries = extractDir.listFiles()?.toList().orEmpty()
        val source = if (entries.size == 1 && entries[0].isDirectory) entries[0] else extractDir

        val dest = File(toolDir, id)
        deleteRec(dest)
        if (!source.renameTo(dest)) {
            copyRecursively(source, dest)
        }
        makeExecutable(dest)
        tmp.delete()
        deleteRec(extractDir)

        // 校验是否真的装好了
        val ok = if (id == "gradle") gradleLauncher() != null else javaBin() != null
        if (!ok) {
            deleteRec(dest)
            throw IllegalStateException(
                if (id == "gradle") "压缩包解开了，但没找到 gradle-launcher*.jar，可能下错包了"
                else "压缩包解开了，但没找到 bin/java —— 需要 Termux 的 bionic openjdk-17（.deb）或 Linux/aarch64 JDK"
            )
        }
    }

    // ---------------- 网络 ----------------

    private fun openConnection(url: String): HttpURLConnection {
        var current = URL(url)
        var redirects = 0
        while (true) {
            val conn = (current.openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "AstrLocal/1.9")
                setRequestProperty("Accept", "*/*")
            }
            val code = conn.responseCode
            if (code in 300..399 && redirects < 6) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IllegalStateException("下载失败：重定向地址为空")
                current = URL(current, loc)
                redirects++
                continue
            }
            if (code !in 200..299) {
                conn.disconnect()
                throw IllegalStateException("下载失败 HTTP $code")
            }
            return conn
        }
    }

    private fun download(url: String, target: File, onProgress: (Int, Long, Long) -> Unit) {
        val conn = openConnection(url)
        val total = conn.contentLengthLong.coerceAtLeast(0L)
        var done = 0L
        var lastPct = -100
        var lastReport = 0L

        conn.inputStream.use { input ->
            FileOutputStream(target).use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    done += n
                    val pct = if (total > 0) ((done * 100) / total).toInt() else -1
                    val now = System.currentTimeMillis()
                    if (pct != lastPct || now - lastReport > 500) {
                        lastPct = pct
                        lastReport = now
                        onProgress(pct, done, total)
                    }
                }
                out.flush()
            }
        }
        conn.disconnect()
        onProgress(100, done, total)
    }

    // ---------------- 压缩格式识别 ----------------

    private fun looksLikeZip(f: File): Boolean {
        if (f.length() < 4) return false
        return runCatching {
            f.inputStream().use { i ->
                val b = ByteArray(2)
                if (i.read(b) < 2) return false
                b[0] == 0x50.toByte() && b[1] == 0x4B.toByte()
            }
        }.getOrDefault(false)
    }

    private fun looksLikeAr(f: File): Boolean {
        if (f.length() < 8) return false
        return runCatching {
            f.inputStream().use { i ->
                val b = ByteArray(8)
                if (i.read(b) < 8) return false
                String(b, Charsets.US_ASCII) == "!<arch>\n"
            }
        }.getOrDefault(false)
    }

    private fun openCompressed(f: File): InputStream {
        val head = ByteArray(6)
        FileInputStream(f).use { it.read(head) }
        return when {
            head[0] == 0x1f.toByte() && head[1] == 0x8b.toByte() ->
                GZIPInputStream(BufferedInputStream(FileInputStream(f)))
            head[0] == 0xFD.toByte() && head[1] == 0x37.toByte() &&
                head[2] == 0x7A.toByte() && head[3] == 0x58.toByte() &&
                head[4] == 0x5A.toByte() && head[5] == 0x00.toByte() ->
                XZInputStream(BufferedInputStream(FileInputStream(f)))
            else -> BufferedInputStream(FileInputStream(f))
        }
    }

    // ---------------- zip / deb / tar ----------------

    private fun unzip(zip: File, dest: File) {
        val root = dest.canonicalPath
        ZipInputStream(zip.inputStream().buffered()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val outFile = File(dest, entry.name)
                if (!outFile.canonicalPath.startsWith(root)) {
                    throw IllegalStateException("压缩包路径非法: ${entry.name}")
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    outFile.outputStream().use { zis.copyTo(it) }
                }
                zis.closeEntry()
            }
        }
    }

    /** deb = ar 归档，里面 data.tar.xz 是实际内容 */
    private fun extractDeb(deb: File, dest: File) {
        val ar = ArReader(deb)
        try {
            while (true) {
                val entry = ar.next() ?: break
                val name = entry.name
                if (name.startsWith("data.tar")) {
                    val raw = ar.openEntryStream()
                    val stream: InputStream = when {
                        name.endsWith(".xz") -> XZInputStream(raw)
                        name.endsWith(".gz") -> GZIPInputStream(raw)
                        else -> raw
                    }
                    stream.use { extractTar(it, dest, stripTermuxPrefix = true) }
                    break
                }
            }
        } finally {
            ar.close()
        }
    }

    // ---------------- termux 依赖 ----------------

    private data class TermuxPkg(
        val name: String,
        val filename: String,
        val size: Long,
        val deps: List<String>
    )

    private fun parsePackages(text: String): Map<String, TermuxPkg> {
        val map = LinkedHashMap<String, TermuxPkg>()
        for (block in text.replace("\r\n", "\n").split("\n\n")) {
            var name = ""
            var filename = ""
            var size = 0L
            val deps = mutableListOf<String>()
            for (line in block.lines()) {
                when {
                    line.startsWith("Package: ") -> name = line.removePrefix("Package: ").trim()
                    line.startsWith("Filename: ") -> filename = line.removePrefix("Filename: ").trim()
                    line.startsWith("Size: ") -> size = line.removePrefix("Size: ").trim().toLongOrNull() ?: 0L
                    line.startsWith("Depends: ") || line.startsWith("Pre-Depends: ") -> {
                        val v = line.substringAfter(": ").trim()
                        if (v.isNotEmpty()) {
                            v.split(",").forEach { item ->
                                val n = item.trim().split("|").firstOrNull()
                                    ?.trim()?.substringBefore("(")?.trim().orEmpty()
                                if (n.isNotEmpty()) deps.add(n)
                            }
                        }
                    }
                }
            }
            if (name.isNotEmpty() && filename.isNotEmpty()) {
                map[name] = TermuxPkg(name, filename, size, deps)
            }
        }
        return map
    }

    /**
     * 安装 termux 主包（openjdk-17）的运行时依赖：
     * 下载同仓库的 Packages 索引 → 解析依赖闭包 → 逐个下载 .deb 解到同一目录。
     */
    private fun installTermuxDeps(
        mainUrl: String,
        dest: File,
        onProgress: (Int, Long, Long) -> Unit
    ) {
        val marker = "/termux-main/pool/"
        val idx = mainUrl.indexOf(marker)
        if (idx < 0) return
        val base = mainUrl.substring(0, mainUrl.indexOf("/termux-main") + "/termux-main".length)
        val file = mainUrl.substringAfterLast('/')
        val arch = file.substringAfterLast('_').removeSuffix(".deb")
        val pkgName = file.substringBefore('_')
        if (arch.isBlank() || pkgName.isBlank()) return

        val indexFile = File(context.cacheDir, "termux_Packages_$arch")
        if (indexFile.exists()) indexFile.delete()
        download("$base/dists/stable/main/binary-$arch/Packages", indexFile) { _, _, _ -> }

        val index = parsePackages(indexFile.readText())
        val root = index[pkgName] ?: return

        // 依赖闭包（不含主包）
        val seen = HashSet<String>()
        seen.add(pkgName)
        val queue = ArrayDeque<TermuxPkg>()
        val toInstall = ArrayList<TermuxPkg>()
        root.deps.forEach { d ->
            if (seen.add(d)) index[d]?.let { queue.add(it); toInstall.add(it) }
        }
        while (queue.isNotEmpty()) {
            val p = queue.removeFirst()
            p.deps.forEach { d ->
                if (seen.add(d)) index[d]?.let { queue.add(it); toInstall.add(it) }
            }
        }
        if (toInstall.isEmpty()) return

        val total = toInstall.sumOf { it.size }
        var done = 0L
        val tmp = File(context.cacheDir, "dep.deb")

        for (p in toInstall) {
            if (tmp.exists()) tmp.delete()
            val url = "$base/${p.filename}"
            download(url, tmp) { pct, d2, _ ->
                val overall = if (total > 0) (done + d2) else 0L
                onProgress(
                    if (total > 0) ((overall * 100) / total).toInt() else pct,
                    overall,
                    total
                )
            }
            extractDeb(tmp, dest)
            done += p.size
            onProgress(if (total > 0) ((done * 100) / total).toInt() else 100, done, total)
        }
        tmp.delete()
    }

    // ---------------- 自带的极简 ar 读取 ----------------

    private class ArReader(file: File) : AutoCloseable {
        private val input = BufferedInputStream(FileInputStream(file))
        private var remaining = 0L

        class Entry(val name: String, val size: Long)

        init {
            val magic = ByteArray(8)
            input.read(magic)
            if (String(magic, Charsets.US_ASCII) != "!<arch>\n") {
                throw IllegalStateException("不是有效的 deb(ar) 文件")
            }
        }

        fun next(): Entry? {
            skipRemaining()
            val hdr = ByteArray(60)
            var got = 0
            while (got < 60) {
                val n = input.read(hdr, got, 60 - got)
                if (n <= 0) return if (got == 0) null else throw IllegalStateException("ar 文件损坏")
                got += n
            }
            val nameRaw = String(hdr, 0, 16, Charsets.US_ASCII).trim()
            val name = nameRaw.removeSuffix("/")
            val sizeStr = String(hdr, 48, 10, Charsets.US_ASCII).trim()
            val size = sizeStr.toLongOrNull() ?: 0L
            remaining = size
            return Entry(name, size)
        }

        fun openEntryStream(): InputStream = object : InputStream() {
            override fun read(): Int {
                if (remaining <= 0) return -1
                val b = input.read()
                if (b < 0) return -1
                remaining--
                return b
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (remaining <= 0) return -1
                val want = minOf(len.toLong(), remaining).toInt()
                val n = input.read(b, off, want)
                if (n > 0) remaining -= n
                return n
            }
        }

        private fun skipRemaining() {
            var toSkip = remaining
            while (toSkip > 0) {
                val n = input.skip(toSkip)
                if (n <= 0) break
                toSkip -= n
            }
            remaining = 0
        }

        override fun close() {
            runCatching { input.close() }
        }
    }

    // ---------------- 自带的极简 tar 读取 ----------------

    private fun cString(hdr: ByteArray, off: Int, len: Int): String {
        var end = off
        val limit = minOf(off + len, hdr.size)
        while (end < limit && hdr[end] != 0.toByte()) end++
        return String(hdr, off, end - off, Charsets.UTF_8)
    }

    private fun octal(hdr: ByteArray, off: Int, len: Int): Long {
        val s = cString(hdr, off, len).trim()
        if (s.isEmpty()) return 0L
        return try {
            s.toLong(8)
        } catch (e: Exception) {
            0L
        }
    }

    private fun readFully(input: InputStream, buf: ByteArray): Boolean {
        var got = 0
        while (got < buf.size) {
            val n = input.read(buf, got, buf.size - got)
            if (n <= 0) return false
            got += n
        }
        return true
    }

    private fun skipFully(input: InputStream, count: Long) {
        var left = count
        val buf = ByteArray(8 * 1024)
        while (left > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n <= 0) break
            left -= n
        }
    }

    /**
     * 极简 tar 解包：普通文件、目录、符号链接、硬链接（复制）、
     * GNU 长文件名('L'/'K')、PAX 扩展头('x')。Android 上不依赖系统 tar 命令。
     */
    private fun extractTar(
        input: InputStream,
        dest: File,
        stripTermuxPrefix: Boolean = false
    ) {
        val hdr = ByteArray(512)
        var pendingLongName: String? = null
        var pendingLongLink: String? = null
        val destCanonical = dest.canonicalPath

        fun parsePax(data: ByteArray): Map<String, String> {
            val map = HashMap<String, String>()
            var i = 0
            while (i < data.size) {
                var sp = i
                while (sp < data.size && data[sp] != ' '.code.toByte()) sp++
                if (sp >= data.size) break
                val len = String(data, i, sp - i, Charsets.US_ASCII).trim().toIntOrNull() ?: break
                if (len <= 0) break
                val lineEnd = minOf(i + len - 1, data.size)
                val rec = String(data, sp + 1, maxOf(0, lineEnd - sp - 1), Charsets.UTF_8)
                val eq = rec.indexOf('=')
                if (eq > 0) map[rec.substring(0, eq)] = rec.substring(eq + 1)
                i += len
            }
            return map
        }

        while (true) {
            if (!readFully(input, hdr)) break
            if (hdr.all { it == 0.toByte() }) break

            val type = hdr[156].toInt().toChar()
            var name = cString(hdr, 0, 100)
            val prefix = cString(hdr, 345, 155)
            if (prefix.isNotEmpty()) name = "$prefix/$name"
            var link = cString(hdr, 157, 100)
            var size = octal(hdr, 124, 12)

            // GNU 长名
            if (type == 'L' || type == 'K') {
                val data = ByteArray(size.toInt())
                if (!readFully(input, data)) break
                skipFully(input, (512 - (size % 512)) % 512)
                val s = String(data, Charsets.UTF_8).trimEnd('\u0000', '\n')
                if (type == 'L') pendingLongName = s else pendingLongLink = s
                continue
            }

            // PAX 扩展头
            if (type == 'x' || type == 'g') {
                val data = ByteArray(size.toInt())
                if (!readFully(input, data)) break
                skipFully(input, (512 - (size % 512)) % 512)
                val pax = parsePax(data)
                if (type == 'x') {
                    pax["path"]?.let { pendingLongName = it }
                    pax["linkpath"]?.let { pendingLongLink = it }
                    pax["size"]?.toLongOrNull()?.let { size = it }
                }
                continue
            }

            pendingLongName?.let { name = it; pendingLongName = null }
            pendingLongLink?.let { link = it; pendingLongLink = null }

            // 去掉 ./ 前缀
            var rel = name.removePrefix("./")
            if (stripTermuxPrefix) {
                rel = rel.removePrefix("data/data/com.termux/files/usr/")
            }
            val file = File(dest, rel)
            val canonical = file.canonicalPath
            val allowed = canonical == destCanonical || canonical.startsWith(destCanonical + File.separator)
            if (!allowed) {
                throw IllegalStateException("压缩包路径非法: $name")
            }

            when (type) {
                '5' -> {
                    file.mkdirs()
                    skipFully(input, size + ((512 - size % 512) % 512))
                }
                '2' -> {
                    // 符号链接
                    file.parentFile?.mkdirs()
                    runCatching { file.delete() }
                    try {
                        Os.symlink(link, file.absolutePath)
                    } catch (e: Exception) {
                        // 忽略失败的链接，后面 javaBin 可能靠真实文件
                    }
                    skipFully(input, size + ((512 - size % 512) % 512))
                }
                '1' -> {
                    // 硬链接：复制已有目标
                    val target = File(dest, link.removePrefix("./").let {
                        if (stripTermuxPrefix) it.removePrefix("data/data/com.termux/files/usr/") else it
                    })
                    file.parentFile?.mkdirs()
                    runCatching {
                        if (target.isFile) {
                            if (file.exists()) file.delete()
                            target.copyTo(file, overwrite = true)
                        }
                    }
                    skipFully(input, size + ((512 - size % 512) % 512))
                }
                else -> {
                    file.parentFile?.mkdirs()
                    FileOutputStream(file).use { out ->
                        var left = size
                        val buf = ByteArray(64 * 1024)
                        while (left > 0) {
                            val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            left -= n
                        }
                    }
                    skipFully(input, (512 - (size % 512)) % 512)
                }
            }
        }
    }

    /**
     * 递归给工具链目录补权限：目录和文件统一 0775，保证 java / *.so / bin 下的
     * 可执行文件都能被动态链接器加载执行（旧版本装出来的 JDK 可能缺 x 位）。
     */
    private fun makeExecutable(root: File) {
        if (!root.exists()) return
        val stack = ArrayDeque<File>()
        stack.add(root)
        var guard = 0
        while (stack.isNotEmpty() && guard < 60000) {
            guard++
            val f = stack.removeFirst()
            runCatching { Os.chmod(f.absolutePath, 0x1FD) } // 0775
            if (f.isDirectory) {
                f.listFiles()?.forEach { stack.add(it) }
            }
        }
    }

    /** 打包前调用：给已安装的 Gradle / JDK 补 0775 权限（兼容旧版本装出来的目录）。 */
    fun fixPermissions() {
        runCatching { makeExecutable(gradleHome) }
        runCatching { makeExecutable(jdkHome) }
    }

    // ------------------------------------------------------------ 打包

    data class BuildResult(val ok: Boolean, val exitCode: Int, val log: String, val apk: File?)

    suspend fun build(
        projectDir: File,
        release: Boolean,
        sdkDir: String,
        onLine: (String) -> Unit
    ): BuildResult = withContext(Dispatchers.IO) {
        if (!projectDir.isDirectory) {
            return@withContext BuildResult(false, -1, "项目目录不存在：${projectDir.absolutePath}", null)
        }
        val java = javaBin() ?: return@withContext BuildResult(
            false, -1,
            "还没装 JDK：去「开发 → AI 打包」里下载（默认 Termux bionic openjdk-17），或把 JDK 解压到 ${jdkHome.absolutePath}", null
        )
        val launcher = gradleLauncher() ?: return@withContext BuildResult(
            false, -1, "还没装 Gradle：去「开发 → AI 打包」里下载", null
        )
        val task = if (release) "assembleRelease" else "assembleDebug"
        fixPermissions()
        onLine("项目目录: ${projectDir.absolutePath}")
        onLine("执行任务: $task")
        onLine("Gradle  : ${launcher.absolutePath}")
        onLine("Java    : ${java.absolutePath}")

        val cmd = listOf(
            java.absolutePath, "-Xmx2g", "-Dorg.gradle.daemon=false", "-Dfile.encoding=UTF-8",
            "-classpath", launcher.absolutePath, "org.gradle.launcher.GradleMain",
            task, "-p", projectDir.absolutePath, "--console=plain", "--no-daemon", "--stacktrace"
        )
        val env = HashMap<String, String>()
        env["JAVA_HOME"] = jdkHome.absolutePath
        env["GRADLE_USER_HOME"] = File(projectDir, ".gradle_user_home").absolutePath
        env["LD_LIBRARY_PATH"] = libraryPath(jdkHome, java)
        env["TMPDIR"] = context.cacheDir.absolutePath
        env["PATH"] = (System.getenv("PATH") ?: "/system/bin") + ":" + (java.parentFile?.absolutePath ?: "")
        val sdk = sdkDir.trim().ifBlank { findAndroidSdk().orEmpty() }
        if (sdk.isNotBlank()) {
            env["ANDROID_HOME"] = sdk
            env["ANDROID_SDK_ROOT"] = sdk
        }

        val log = StringBuilder()
        val proc = try {
            startProcess(cmd, projectDir, env) { line ->
                if (log.length < 80_000) log.append(line).append('\n')
                runCatching { onLine(line) }
            }
        } catch (e: Exception) {
            return@withContext BuildResult(false, -1, "启动 Gradle 失败：${e.message}", null)
        }
        val timedOut = AtomicBoolean(false)
        val watchdog = Thread {
            try {
                Thread.sleep(45 * 60 * 1000L)
                if (proc.isAlive) {
                    timedOut.set(true)
                    proc.destroy()
                }
            } catch (_: InterruptedException) {
            }
        }
        watchdog.isDaemon = true
        watchdog.start()
        val exit = try {
            proc.inputStream.bufferedReader().use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    if (log.length < 80_000) log.append(line).append('\n')
                    runCatching { onLine(line) }
                }
            }
            proc.waitFor()
        } catch (e: Exception) {
            proc.waitFor()
        }
        watchdog.interrupt()
        if (timedOut.get()) {
            return@withContext BuildResult(false, -1, log.append("\n…超时 45 分钟，已终止").toString(), null)
        }
        val apk = findApk(projectDir, release)
        BuildResult(exit == 0, exit, log.toString(), apk)
    }

    /**
     * Android 10(API 29)+ 禁止直接 execve 应用私有目录里的文件（W^X）。
     * 解决：让系统动态链接器加载目标 ELF，并通过 /system/bin/sh 的 exec 显式传参，
     * 保证 argv[1] 是目标文件的绝对路径（linker64 直接模式要求如此，否则报 expected absolute path）。
     */
    private fun startProcess(
        cmd: List<String>,
        workDir: File,
        env: Map<String, String>,
        onLine: (String) -> Unit
    ): Process {
        if (cmd.isEmpty()) throw IllegalStateException("空的启动命令")
        fun build(args: List<String>): Process {
            val pb = ProcessBuilder(args)
            pb.directory(workDir)
            pb.redirectErrorStream(true)
            pb.environment().putAll(env)
            return pb.start()
        }
        val inPrivateDir = cmd[0].startsWith("/data/")
        if (Build.VERSION.SDK_INT >= 29 && inPrivateDir) {
            val abis = Build.SUPPORTED_64_BIT_ABIS
            val linker = if (abis != null && abis.isNotEmpty()) "/system/bin/linker64" else "/system/bin/linker"
            if (File(linker).canExecute()) {
                val script = "exec " + cmd.joinToString(" ") { shQuote(it) }
                onLine("Android 10+ 限制直接执行，改用动态链接器: $linker")
                try {
                    return build(listOf("/system/bin/sh", "-c", "exec ${shQuote(linker)} $script"))
                } catch (e: Exception) {
                    onLine("经 sh 启动动态链接器失败: ${e.message}")
                }
            }
        }
        return try {
            build(cmd)
        } catch (e: Exception) {
            onLine("直接启动失败: ${e.message}")
            throw e
        }
    }

    private fun shQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    private fun libraryPath(jdk: File, java: File): String {
        val list = ArrayList<File>()
        list.add(File(jdk, "lib"))
        val jvmDir = java.parentFile?.parentFile
        if (jvmDir != null) {
            list.add(File(jvmDir, "lib"))
            list.add(File(jvmDir, "lib/server"))
            list.add(File(jvmDir, "lib/jli"))
        }
        val jvmRoot = File(jdk, "lib/jvm")
        jvmRoot.listFiles()?.filter { it.isDirectory }?.forEach { j ->
            list.add(File(j, "lib"))
            list.add(File(j, "lib/server"))
        }
        return list.filter { it.isDirectory }
            .map { it.absolutePath }
            .distinct()
            .joinToString(":")
    }

    private fun findAndroidSdk(): String? {
        val candidates = mutableListOf<String>()
        context.getExternalFilesDir(null)?.let { candidates.add(File(it, "Android/Sdk").absolutePath) }
        @Suppress("DEPRECATION")
        candidates.add(android.os.Environment.getExternalStorageDirectory().absolutePath + "/Android/Sdk")
        candidates.add("/sdcard/Android/Sdk")
        candidates.add("/data/data/com.termux/files/home/Android/Sdk")
        return candidates.firstOrNull { File(it).isDirectory }
    }

    fun findApk(projectDir: File, release: Boolean): File? {
        val variant = if (release) "release" else "debug"
        val roots = listOf(
            File(projectDir, "app/build/outputs/apk"),
            File(projectDir, "build/outputs/apk")
        )
        for (root in roots) {
            if (!root.exists()) continue
            val preferred = File(root, variant)
            if (preferred.exists()) {
                preferred.walkTopDown()
                    .filter { it.isFile && it.extension.equals("apk", true) }
                    .sortedByDescending { it.lastModified() }
                    .firstOrNull()
                    ?.let { return it }
            }
            root.walkTopDown()
                .filter { it.isFile && it.extension.equals("apk", true) }
                .sortedByDescending { it.lastModified() }
                .firstOrNull()
                ?.let { return it }
        }
        return null
    }

    // ------------------------------------------------------------ 工具

    fun deleteRec(file: File) {
        runCatching {
            if (file.isDirectory) file.listFiles()?.forEach { deleteRec(it) }
            file.delete()
        }
    }

    private fun copyRecursively(src: File, dest: File) {
        if (src.isDirectory) {
            dest.mkdirs()
            src.listFiles()?.forEach { copyRecursively(it, File(dest, it.name)) }
        } else {
            dest.parentFile?.mkdirs()
            src.copyTo(dest, overwrite = true)
        }
    }
}
