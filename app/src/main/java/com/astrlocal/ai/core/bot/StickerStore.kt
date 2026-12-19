package com.astrlocal.ai.core.bot

import android.content.Context
import android.net.Uri
import com.astrlocal.ai.core.vision.Ocr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/**
 * 一张表情包。`file` 是 stickers/ 目录下的文件名；`name` 是 AI 用来「点歌」的名字。
 */
data class Sticker(
    val id: String,
    val name: String,
    val file: String,
    val mime: String = "image/png",
    val note: String = "",
    val auto: Boolean = false,
    val createdAt: Long = 0L,
    val hash: String = ""
)

/** 识图自动取名的结果：短名字给 AI 点用，note 是画面描述（认字/标签）。 */
data class StickerNaming(val name: String, val note: String = "")

/**
 * 表情包图库：图片存在 `files/stickers/`，元数据在 `stickers.json`。
 *
 * 用户可以手动添加/改名/删除；机器人从群里收集到群友的表情包时（见 BotCore），
 * 用 [suggestName] 识图自动取名后也存进来。AI 的提示词里会带上所有名字，
 * 回复里写 `[表情:名字]` 就会由平台发出去。
 */
class StickerStore(context: Context) {

    private val app = context.applicationContext
    private val dir = File(app.filesDir, "stickers")
    private val metaFile = File(dir, "stickers.json")
    private val mutex = Mutex()

    private val _items = MutableStateFlow<List<Sticker>>(emptyList())
    val items: StateFlow<List<Sticker>> = _items.asStateFlow()

    init {
        _items.value = load()
    }

    // ------------------------------------------------------------------ 查询

    fun fileOf(sticker: Sticker): File = File(dir, sticker.file)

    /** 按名字找：先精确（去引号/空格），再忽略大小写，最后允许「包含」的模糊匹配。 */
    fun findByName(name: String): Sticker? {
        val key = name.trim().trim('「', '」', '“', '”', '"', '\'', '【', '】')
        if (key.isEmpty()) return null
        val all = _items.value
        return all.firstOrNull { it.name == key }
            ?: all.firstOrNull { it.name.equals(key, ignoreCase = true) }
            ?: all.firstOrNull { it.name.contains(key) || key.contains(it.name) }
    }

    /** 给提示词用的清单：名字（画面说明）。最多 [limit] 个。 */
    fun promptList(limit: Int = 60): String = _items.value.take(limit).joinToString("、") { s ->
        if (s.note.isBlank()) s.name else "${s.name}（${s.note.take(24)}）"
    }

    // ------------------------------------------------------------------ 增删改

    /**
     * 收藏一张表情包。同样的图片（按内容 hash）不会重复存。
     *
     * @param name 用户起的或识图得到的名字；空则用「表情包」占位
     * @return 新存的条目，或重复时已有的条目
     */
    suspend fun add(
        bytes: ByteArray,
        mime: String = "image/png",
        name: String = "",
        note: String = "",
        auto: Boolean = false
    ): Sticker? = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (bytes.isEmpty()) return@withContext null
            val hash = sha256(bytes)
            _items.value.firstOrNull { it.hash == hash }?.let { return@withContext it }
            val ext = when {
                mime.contains("gif") -> "gif"
                mime.contains("webp") -> "webp"
                mime.contains("png") -> "png"
                mime.contains("jpeg") || mime.contains("jpg") -> "jpg"
                else -> "png"
            }
            if (!dir.exists()) dir.mkdirs()
            val id = UUID.randomUUID().toString().take(8)
            val filename = "$id.$ext"
            val ok = runCatching { File(dir, filename).writeBytes(bytes) }.isSuccess
            if (!ok) return@withContext null
            val clean = sanitizeName(name)
            val sticker = Sticker(
                id = id,
                name = uniqueName(clean.ifBlank { "表情包" }),
                file = filename,
                mime = mime.ifBlank { "image/$ext" },
                note = note.trim().take(120),
                auto = auto,
                createdAt = System.currentTimeMillis(),
                hash = hash
            )
            _items.value = _items.value + sticker
            save()
            sticker
        }
    }

    suspend fun rename(id: String, name: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val clean = sanitizeName(name)
            if (clean.isEmpty()) return@withContext
            _items.value = _items.value.map {
                if (it.id == id) it.copy(name = uniqueName(clean, except = id)) else it
            }
            save()
        }
    }

    suspend fun updateNote(id: String, note: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            _items.value = _items.value.map { if (it.id == id) it.copy(note = note.trim().take(120)) else it }
            save()
        }
    }

    suspend fun remove(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val hit = _items.value.firstOrNull { it.id == id } ?: return@withContext
            runCatching { fileOf(hit).delete() }
            _items.value = _items.value.filterNot { it.id == id }
            save()
        }
    }

    // ------------------------------------------------------------------ 识图取名

    /**
     * 用本机 ML Kit 认字 + 打标签，给表情包起一个短名字。
     * 有字优先用字（「笑死」），没字用标签（「猫」），再不行就叫「表情包」。
     */
    suspend fun suggestName(bytes: ByteArray, mime: String): StickerNaming = withContext(Dispatchers.IO) {
        if (bytes.isEmpty()) return@withContext StickerNaming("表情包")
        val ext = when {
            mime.contains("gif") -> "gif"
            mime.contains("webp") -> "webp"
            else -> "png"
        }
        val tmp = File(app.cacheDir, "sticker-name-${System.nanoTime()}.$ext")
        try {
            if (!runCatching { tmp.writeBytes(bytes) }.isSuccess) return@withContext StickerNaming("表情包")
            val uri = Uri.fromFile(tmp)
            val text = runCatching { Ocr.imageToText(app, uri) }.getOrDefault("").trim()
            val labels = runCatching { Ocr.labelImage(app, uri, 5) }.getOrDefault(emptyList())
            val noteParts = ArrayList<String>(2)
            if (labels.isNotEmpty()) noteParts.add(labels.take(3).joinToString("、"))
            if (text.isNotBlank()) noteParts.add("文字：" + text.replace("\n", " ").take(40))
            val note = noteParts.joinToString("；")

            val flat = text.replace(Regex("\\s+"), " ").trim()
            val name = when {
                flat.length in 1..10 -> flat
                flat.length > 10 -> flat.take(10)
                labels.isNotEmpty() -> labels.take(2).joinToString("") { it.take(6) }
                else -> "表情包"
            }
            StickerNaming(name = sanitizeName(name).ifBlank { "表情包" }, note = note)
        } finally {
            runCatching { tmp.delete() }
        }
    }

    // ------------------------------------------------------------------ 持久化

    private fun sanitizeName(raw: String): String =
        raw.trim().replace(Regex("[\\[\\]【】\"'“”\\n\\r]"), "").take(16)

    private fun uniqueName(base: String, except: String = ""): String {
        val taken = _items.value.filter { it.id != except }.map { it.name }.toSet()
        if (base !in taken) return base
        var i = 2
        while ("$base$i" in taken) i++
        return "$base$i"
    }

    private fun load(): List<Sticker> {
        return runCatching {
            if (!metaFile.exists()) return emptyList()
            val arr = JSONArray(metaFile.readText())
            val out = ArrayList<Sticker>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val file = o.optString("file")
                if (file.isBlank()) continue
                val s = Sticker(
                    id = o.optString("id").ifBlank { file.substringBefore('.') },
                    name = o.optString("name").ifBlank { "表情包" },
                    file = file,
                    mime = o.optString("mime").ifBlank { "image/png" },
                    note = o.optString("note"),
                    auto = o.optBoolean("auto", false),
                    createdAt = o.optLong("createdAt", 0L),
                    hash = o.optString("hash")
                )
                if (File(dir, file).exists()) out.add(s)
            }
            out
        }.getOrDefault(emptyList())
    }

    private fun save() {
        runCatching {
            if (!dir.exists()) dir.mkdirs()
            val arr = JSONArray()
            _items.value.forEach { s ->
                arr.put(
                    JSONObject()
                        .put("id", s.id)
                        .put("name", s.name)
                        .put("file", s.file)
                        .put("mime", s.mime)
                        .put("note", s.note)
                        .put("auto", s.auto)
                        .put("createdAt", s.createdAt)
                        .put("hash", s.hash)
                )
            }
            metaFile.writeText(arr.toString())
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
