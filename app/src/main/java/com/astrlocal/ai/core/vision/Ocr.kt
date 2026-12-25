package com.astrlocal.ai.core.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import kotlin.coroutines.resume
import androidx.core.graphics.scale

/**
 * 端侧识图与文件读取工具。
 * 识别：ML Kit 中文模型（中英文混排都能认）。
 * 图片转 data URL：供支持视觉的云端模型使用。
 */
object Ocr {

    // 进程内复用一个识别器，避免反复初始化（用完不 close）。
    private val client by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    // 物品/动物识别器（自带端侧模型，离线可用，约 4MB）
    private val labeler by lazy {
        ImageLabeling.getClient(
            ImageLabelerOptions.Builder()
                .setConfidenceThreshold(0.55f)
                .build()
        )
    }

    /**
     * 识别图片里的物品/动物/场景，返回按置信度排序的中文标签。
     * ML Kit 输出的是英文标签（cat / golden retriever / sofa），这里过一层常用词表，
     * 表里没有的原样保留，让模型自己翻。
     */
    suspend fun labelImage(context: Context, uri: Uri, top: Int = 8): List<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val image = InputImage.fromFilePath(context, uri)
                suspendCancellableCoroutine { cont ->
                    labeler.process(image)
                        .addOnSuccessListener { labels ->
                            if (cont.isActive) {
                                cont.resume(
                                    labels.asSequence().filter { it.confidence >= 0.55f }
                                        .sortedByDescending { it.confidence }
                                        .take(top)
                                        .map { humanize(it.text) }
                                        .distinct().toList()
                                )
                            }
                        }
                        .addOnFailureListener { if (cont.isActive) cont.resume(emptyList()) }
                }
            }.getOrDefault(emptyList())
        }

    /** 英文标签 → 中文。只覆盖手机相册里最常见的那些，其余原样返回。 */
    private fun humanize(raw: String): String {
        val key = raw.lowercase().replace('_', ' ')
        Gloss[key]?.let { return it }
        // “golden retriever” 这类品种名：先看整串，再看最后一个词（retriever 不在表里就退到 dog）
        val last = key.substringAfterLast(' ')
        Gloss[last]?.let { return it }
        return raw
    }

    private val Gloss: Map<String, String> by lazy {
        mapOf(
            // 动物
            "cat" to "猫", "kitten" to "小猫", "dog" to "狗", "puppy" to "小狗",
            "bird" to "鸟", "fish" to "鱼", "horse" to "马", "cow" to "牛",
            "sheep" to "羊", "goat" to "山羊", "pig" to "猪", "rabbit" to "兔子",
            "hamster" to "仓鼠", "mouse" to "老鼠", "rat" to "老鼠", "squirrel" to "松鼠",
            "panda" to "熊猫", "bear" to "熊", "elephant" to "大象", "tiger" to "老虎",
            "lion" to "狮子", "wolf" to "狼", "fox" to "狐狸", "deer" to "鹿",
            "monkey" to "猴子", "snake" to "蛇", "lizard" to "蜥蜴", "turtle" to "乌龟",
            "frog" to "青蛙", "insect" to "昆虫", "bee" to "蜜蜂", "butterfly" to "蝴蝶",
            "penguin" to "企鹅", "owl" to "猫头鹰", "duck" to "鸭子", "chicken" to "鸡",
            "parrot" to "鹦鹉", "whale" to "鲸", "dolphin" to "海豚", "shark" to "鲨鱼",
            "jellyfish" to "水母", "crab" to "螃蟹", "starfish" to "海星",
            // 人
            "person" to "人", "people" to "人群", "human" to "人", "face" to "人脸",
            "selfie" to "自拍", "smile" to "微笑", "child" to "孩子", "baby" to "婴儿",
            // 常见物
            "car" to "汽车", "vehicle" to "车辆", "bicycle" to "自行车", "motorcycle" to "摩托车",
            "bus" to "公交车", "truck" to "卡车", "train" to "火车", "airplane" to "飞机",
            "boat" to "船", "ship" to "船", "building" to "建筑", "house" to "房子",
            "tree" to "树", "plant" to "植物", "flower" to "花", "grass" to "草",
            "food" to "食物", "fruit" to "水果", "vegetable" to "蔬菜", "bread" to "面包",
            "cake" to "蛋糕", "coffee" to "咖啡", "tea" to "茶", "drink" to "饮料",
            "bottle" to "瓶子", "cup" to "杯子", "plate" to "盘子", "bowl" to "碗",
            "phone" to "手机", "laptop" to "笔记本电脑", "computer" to "电脑",
            "keyboard" to "键盘", "monitor" to "显示器", "camera" to "相机",
            "book" to "书", "paper" to "纸", "pen" to "笔", "bag" to "包",
            "clothing" to "衣物", "shirt" to "衬衫", "shoe" to "鞋", "hat" to "帽子",
            "furniture" to "家具", "chair" to "椅子", "table" to "桌子", "sofa" to "沙发",
            "bed" to "床", "window" to "窗户", "door" to "门", "wall" to "墙",
            "sky" to "天空", "cloud" to "云", "sun" to "太阳", "moon" to "月亮",
            "water" to "水", "sea" to "海", "beach" to "海滩", "mountain" to "山",
            "snow" to "雪", "rain" to "雨", "fire" to "火", "light" to "灯光",
            "toy" to "玩具", "ball" to "球", "sport" to "运动", "game" to "游戏"
        )
    }

    /** 端侧识别图片里的中英文，成功返回按行拼接的纯文本（空图片返回 ""）；异常返回 "" */
    suspend fun imageToText(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
        runCatching {
            val image = InputImage.fromFilePath(context, uri)
            suspendCancellableCoroutine { cont ->
                client.process(image)
                    .addOnSuccessListener { result ->
                        if (cont.isActive) cont.resume(result.text)
                    }
                    .addOnFailureListener {
                        if (cont.isActive) cont.resume("")
                    }
                // 取消时不动 client（进程内复用）
                cont.invokeOnCancellation { }
            }
        }.getOrDefault("")
    }

    /** 把图片压成 data URL（base64，jpeg，最长边 maxSide），给支持视觉的云端模型用；失败返回 null */
    fun dataUrl(context: Context, uri: Uri, maxSide: Int = 1024, quality: Int = 80): String? =
        runCatching {
            val side = maxSide.coerceAtLeast(1)
            // 先只解边界，算出采样率，让解码后的最长边落在 side*2 以内
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            } ?: return@runCatching null
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null

            var sample = 1
            val target = side * 2
            while (bounds.outWidth / sample > target || bounds.outHeight / sample > target) {
                sample *= 2
            }

            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: return@runCatching null

            // 再精确缩放到最长边 = side
            val longest = maxOf(decoded.width, decoded.height)
            val scaled = if (longest > side) {
                val scale = side.toFloat() / longest
                val w = (decoded.width * scale).toInt().coerceAtLeast(1)
                val h = (decoded.height * scale).toInt().coerceAtLeast(1)
                decoded.scale(w, h)
            } else {
                decoded
            }

            val bytes = ByteArrayOutputStream().use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(1, 100), out)
                out.toByteArray()
            }

            // 回收，避免大图占内存
            if (scaled !== decoded) scaled.recycle()
            decoded.recycle()

            val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            "data:image/jpeg;base64,$b64"
        }.getOrNull()
}

/** 读取用户选中的文档为纯文本。 */
object Files {

    const val MAX_CHARS: Int = 20000

    // 常见纯文本扩展名白名单（小写，不含点）
    private val TEXT_EXT = setOf(
        "txt", "md", "markdown", "json", "csv", "tsv", "log", "xml", "html", "htm",
        "kt", "kts", "java", "py", "js", "ts", "jsx", "tsx", "c", "h", "cpp", "hpp",
        "cs", "go", "rs", "rb", "php", "swift", "sh", "bat", "ps1", "sql", "css",
        "scss", "yaml", "yml", "ini", "conf", "cfg", "properties", "gradle", "toml", "lua"
    )

    /** 读取用户选中的文档为文本：支持 txt/md/json/csv/log/xml/html/kt/java/py/js 等纯文本；
     *  超过 MAX_CHARS 截断并加 "\n…（已截断）"。返回 Pair(文件名, 内容)；不是文本或失败返回 null */
    suspend fun readText(context: Context, uri: Uri): Pair<String, String>? =
        withContext(Dispatchers.IO) {
            runCatching {
                val name = queryName(context, uri)
                val bytes = readPrefix(context, uri, MAX_CHARS * 4) ?: return@runCatching null
                val text = String(bytes, StandardCharsets.UTF_8)

                // 扩展名白名单外，用控制字符比例判断是否二进制
                if (!isTextByName(name) && !looksLikeText(text)) return@runCatching null

                val content = if (text.length > MAX_CHARS) {
                    text.substring(0, MAX_CHARS) + "\n…（已截断）"
                } else {
                    text
                }
                name to content
            }.getOrNull()
        }

    /** 取文件名：优先查询 DISPLAY_NAME，取不到用 uri 末段。 */
    private fun queryName(context: Context, uri: Uri): String {
        runCatching {
            context.contentResolver.query(
                uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
            )?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val v = c.getString(idx)
                        if (!v.isNullOrBlank()) return v
                    }
                }
            }
        }
        return uri.lastPathSegment ?: "未命名文件"
    }

    /** 只读前 limit 字节，避免大文件全量读入。 */
    private fun readPrefix(context: Context, uri: Uri, limit: Int): ByteArray? {
        val input: InputStream = context.contentResolver.openInputStream(uri) ?: return null
        return input.use { ins ->
            val buf = ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            var total = 0
            while (total < limit) {
                val n = ins.read(chunk, 0, minOf(chunk.size, limit - total))
                if (n <= 0) break
                buf.write(chunk, 0, n)
                total += n
            }
            buf.toByteArray()
        }
    }

    /** 扩展名是否在白名单里。 */
    private fun isTextByName(name: String): Boolean {
        val dot = name.lastIndexOf('.')
        return !(dot < 0 || dot == name.length - 1) && name.substring(dot + 1).lowercase() in TEXT_EXT
    }

    /** 前 200 个字符里控制字符比例超过 10% 视为二进制。 */
    private fun looksLikeText(text: String): Boolean {
        val head = text.take(200)
        if (head.isEmpty()) return false
        var bad = 0
        for (c in head) {
            val code = c.code
            // 允许 \t \n \r，其余 C0 控制字符与 DEL 视为异常
            if ((code < 32 && code != 9 && code != 10 && code != 13) || code == 127) bad++
        }
        return bad.toFloat() / head.length <= 0.1f
    }
}
