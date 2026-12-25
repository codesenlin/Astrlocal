package com.astrlocal.ai.core.agent

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import androidx.core.net.toUri
import androidx.core.content.edit

/** 偏好文件名 */
private const val PREFS = "astr_workspace"

/** 偏好里的 SAF 根 uri 键 */
private const val KEY_TREE = "tree_uri"

/** 单文件最多读取字节数 */
private const val MAX_READ = 512 * 1024

/** 列表最多返回条数 */
private const val MAX_LIST = 200

/** 截断提示 */
private const val TRUNCATED = "\n…（文件较大，已截断）"

/** 工作区条目 */
data class WsEntry(
    val name: String,
    val path: String,        // 相对工作区根的名字（SAF 下就是文件名；应用目录下是相对路径，用 / 分隔）
    val sizeBytes: Long,
    val isDir: Boolean
) {
    /** 人类可读的大小，如 "1.2 KB" / "13 KB" / "2.4 MB" */
    val sizeLabel: String
        get() {
            val b = sizeBytes.coerceAtLeast(0L)
            if (b < 1024) return "$b B"
            val kb = b / 1024.0
            if (kb < 1024.0) return if (kb < 10.0) "${oneDecimal(kb)} KB" else "${kb.toLong()} KB"
            val mb = kb / 1024.0
            return if (mb < 10.0) "${oneDecimal(mb)} MB" else "${mb.toLong()} MB"
        }

    /** 小写扩展名，没有则空串 */
    val ext: String
        get() {
            val dot = name.lastIndexOf('.')
            if (dot <= 0 || dot == name.length - 1) return ""
            return name.substring(dot + 1).lowercase()
        }

    /** 保留一位小数，不依赖 Locale */
    private fun oneDecimal(v: Double): String = ((v * 10).toLong() / 10.0).toString()
}

/**
 * AI 改文件的工作区读写层。
 * 用户选过 SAF 目录就用它，否则退回应用自有目录。
 */
class Workspace(private val context: Context) {

    private val prefs: SharedPreferences
        get() = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 应用内兜底根目录，首次访问时创建 */
    private val rootDir: File by lazy {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        val dir = File(base, "workspace")
        if (!dir.exists()) dir.mkdirs()
        dir
    }

    /** 应用内兜底目录的绝对路径 */
    val fallbackPath: String
        get() = rootDir.absolutePath

    /** 用户选的 SAF 根 uri；没选时返回 "" */
    val folderUri: String
        get() = prefs.getString(KEY_TREE, "") ?: ""

    /** 用户选的文件夹显示名；没选时返回 "应用目录" */
    val folderLabel: String
        get() {
            val u = folderUri
            if (u.isEmpty()) return "应用目录"
            val n = runCatching { DocumentFile.fromTreeUri(context, u.toUri())?.name }.getOrNull()
            return if (n.isNullOrBlank()) "已选文件夹" else n
        }

    /** 当前工作区根的真实可读路径：应用目录模式为绝对路径，SAF 模式为 uri 字符串 */
    val displayPath: String
        get() = folderUri.ifEmpty { rootDir.absolutePath }

    /** 保存 SAF 根并申请持久授权；授权失败也要记住 uri */
    fun setFolder(uri: Uri) {
        prefs.edit { putString(KEY_TREE, uri.toString())}
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
    }

    /** 清空选择，回到应用目录 */
    fun clearFolder() {
        val old = folderUri
        prefs.edit {remove(KEY_TREE)}
        if (old.isNotEmpty()) runCatching {
            context.contentResolver.releasePersistableUriPermission(
                old.toUri(),
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
    }

    /** 非递归列目录，按名字排序，最多 200 项 */
    suspend fun list(): List<WsEntry> = withContext(Dispatchers.IO) {
        runCatching {
            val safRoot = tree()
            if (safRoot != null) {
                val docs = runCatching { safRoot.listFiles() }.getOrDefault(emptyArray<DocumentFile>())
                docs.asSequence()
                    .mapNotNull { df ->
                        val n = runCatching { df.name }.getOrNull() ?: return@mapNotNull null
                        val isDir = runCatching { df.isDirectory }.getOrDefault(false)
                        val size = if (isDir) 0L else runCatching { df.length() }.getOrDefault(0L)
                        WsEntry(n, n, size, isDir)
                    }
                    .sortedBy { it.name.lowercase() }
                    .take(MAX_LIST)
                    .toList()
            } else {
                val files = rootDir.listFiles()
                files?.asSequence()?.map { f -> entryOf(f) }?.sortedBy { it.name.lowercase() }?.take(MAX_LIST)
                    ?.toList()
                    ?: emptyList()
            }
        }.getOrNull() ?: emptyList()
    }

    /** 读文本；不存在或失败返回 null，超过 512 KB 截断 */
    suspend fun read(path: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val safRoot = tree()
            if (safRoot != null) readSaf(safRoot, path) else readFile(path)
        }.getOrNull()
    }

    /** 写文本。forceNew=true 时绝不覆盖，自动改名 name (1).ext；失败返回 null */
    suspend fun write(path: String, content: String, forceNew: Boolean): WsEntry? =
        withContext(Dispatchers.IO) {
            runCatching {
                val safRoot = tree()
                if (safRoot != null) writeSaf(safRoot, path, content, forceNew)
                else writeFile(path, content, forceNew)
            }.getOrNull()
        }

    /** 删除文件或目录 */
    suspend fun delete(path: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val safRoot = tree()
            if (safRoot != null) deleteSaf(safRoot, path) else deleteFile(path)
        }.getOrDefault(false)
    }

    /** 是否存在（同步，可能有一次 SAF 查询） */
    fun exists(path: String): Boolean = runCatching {
        val safRoot = tree()
        if (safRoot != null) findIn(safRoot, path) != null else fileFor(path)?.exists() == true
    }.getOrDefault(false)

    // ---- 内部实现 ----

    /** 当前的 SAF 根；未选择或不可用时返回 null */
    private fun tree(): DocumentFile? {
        val u = folderUri
        if (u.isEmpty()) return null
        val df = runCatching { DocumentFile.fromTreeUri(context, u.toUri()) }.getOrNull() ?: return null
        return if (runCatching { df.exists() && df.canRead() }.getOrDefault(false)) df else null
    }

    /** SAF 读文本 */
    private fun readSaf(root: DocumentFile, path: String): String? {
        val df = findIn(root, path) ?: return null
        if (runCatching { df.isDirectory }.getOrDefault(false)) return null
        val input = context.contentResolver.openInputStream(df.uri) ?: return null
        return input.use { readLimited(it) }
    }

    /** 应用目录读文本 */
    private fun readFile(path: String): String? {
        val f = fileFor(path) ?: return null
        if (!f.isFile) return null
        return FileInputStream(f).use { readLimited(it) }
    }

    /** SAF 删除 */
    private fun deleteSaf(root: DocumentFile, path: String): Boolean {
        val df = findIn(root, path) ?: return false
        return runCatching { df.delete() }.getOrDefault(false)
    }

    /** 应用目录删除 */
    private fun deleteFile(path: String): Boolean {
        val f = fileFor(path) ?: return false
        return f.exists() && f.deleteRecursively()
    }

    /** SAF 下按名字找文件（路径只允许单层名字） */
    private fun findIn(root: DocumentFile, path: String): DocumentFile? {
        val n = safName(path) ?: return null
        return runCatching { root.findFile(n) }.getOrNull()
    }

    /** 收敛成安全文件名，越界返回 null */
    private fun safName(path: String): String? {
        val n = path.replace('\\', '/').trim('/').trim()
        if (n.isEmpty() || n == "." || n.contains("..") || n.contains('/')) return null
        return n
    }

    /** 应用目录模式：解析相对路径，拒绝 ../ 越界 */
    private fun fileFor(path: String): File? {
        val rel = path.replace('\\', '/').trim('/').trim()
        if (rel.isEmpty() || rel.contains("..")) return null
        val f = File(rootDir, rel)
        val rootPath = runCatching { rootDir.canonicalPath }.getOrDefault(rootDir.absolutePath)
        val target = runCatching { f.canonicalPath }.getOrNull() ?: return null
        return if (target.startsWith(rootPath + File.separator)) f else null
    }

    /** File 转条目 */
    private fun entryOf(f: File): WsEntry =
        WsEntry(f.name, relPath(f), if (f.isDirectory) 0L else f.length(), f.isDirectory)

    /** 相对根目录的路径，用 / 分隔 */
    private fun relPath(f: File): String {
        val base = runCatching { rootDir.canonicalPath }.getOrDefault(rootDir.absolutePath)
        val p = runCatching { f.canonicalPath }.getOrDefault(f.absolutePath)
        return if (p.startsWith(base + File.separator)) {
            p.substring(base.length + 1).replace('\\', '/')
        } else {
            f.name
        }
    }

    /** 读流，超限截断 */
    private fun readLimited(input: InputStream): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        var truncated = false
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (total + n > MAX_READ) {
                val keep = MAX_READ - total
                if (keep > 0) out.write(buf, 0, keep)
                truncated = true
                break
            }
            out.write(buf, 0, n)
            total += n
        }
        val text = out.toString("UTF-8")
        return if (truncated) text + TRUNCATED else text
    }

    /** 应用目录模式写文件 */
    private fun writeFile(path: String, content: String, forceNew: Boolean): WsEntry? {
        val target = fileFor(path) ?: return null
        val parent = target.parentFile ?: return null
        if (!parent.exists()) parent.mkdirs()
        if (!parent.isDirectory) return null
        val file = if (forceNew) (uniqueFile(target) ?: return null) else target
        file.writeText(content, Charsets.UTF_8)
        return WsEntry(file.name, relPath(file), file.length(), false)
    }

    /** forceNew 时找一个没被占用的名字；实在找不到返回 null */
    private fun uniqueFile(f: File): File? {
        if (!f.exists()) return f
        var i = 1
        while (i <= 9999) {
            val cand = File(f.parentFile, numbered(f.name, i))
            if (!cand.exists()) return cand
            i++
        }
        return null
    }

    /** SAF 模式写文件 */
    private fun writeSaf(root: DocumentFile, path: String, content: String, forceNew: Boolean): WsEntry? {
        val name = safName(path) ?: return null
        val bytes = content.toByteArray(Charsets.UTF_8)

        // 不要求新文件时直接覆盖同名项（"wt" 截断）
        if (!forceNew) {
            val exist = runCatching { root.findFile(name) }.getOrNull()
            if (exist != null && !runCatching { exist.isDirectory }.getOrDefault(false)) {
                val out = context.contentResolver.openOutputStream(exist.uri, "wt") ?: return null
                out.use { it.write(bytes) }
                return WsEntry(name, name, bytes.size.toLong(), false)
            }
        }

        // 新建：挑一个没被占用的名字
        var want = name
        var i = 0
        while (true) {
            val hit = runCatching { root.findFile(want) }.getOrNull()
            if (hit == null) break
            i++
            if (i > 9999) return null
            want = numbered(name, i)
        }

        val doc = root.createFile("text/plain", want) ?: return null
        // createFile 可能自动补 .txt，名字不对就改回来
        if (runCatching { doc.name }.getOrNull() != want) {
            runCatching { doc.renameTo(want) }
        }
        val actual = runCatching { doc.name }.getOrNull() ?: want
        val out = context.contentResolver.openOutputStream(doc.uri, "wt") ?: return null
        out.use { it.write(bytes) }
        return WsEntry(actual, actual, bytes.size.toLong(), false)
    }

    /** name.ext -> "name (i).ext" */
    private fun numbered(name: String, i: Int): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) name.substring(0, dot) + " ($i)" + name.substring(dot) else "$name ($i)"
    }
}
