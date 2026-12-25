package com.astrlocal.ai.core.bot

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.math.ln

data class KbDoc(
    val id: String,
    val title: String,
    val chars: Int,
    val chunks: Int,
    val addedAt: Long
)

data class KbHit(val doc: String, val text: String, val score: Double)

private class Chunk(val docTitle: String, val text: String, val tf: Map<String, Int>, val len: Int)

/**
 * Tiny local knowledge base: documents are chunked, indexed with character bigrams (works for
 * Chinese without any tokenizer dependency) and ranked with BM25. Used to ground the bot's answers.
 */
class KnowledgeStore(context: Context) {

    private val dir = File(context.filesDir, "kb").apply { mkdirs() }
    private val metaFile = File(dir, "index.json")

    private val _docs = MutableStateFlow<List<KbDoc>>(emptyList())
    val docs: StateFlow<List<KbDoc>> = _docs.asStateFlow()

    private var chunks: List<Chunk> = emptyList()
    private val idf = HashMap<String, Double>()
    private var avgLen = 1.0

    init {
        load()
    }

    val totalChars: Int get() = _docs.value.sumOf { it.chars }
    val totalChunks: Int get() = chunks.size

    fun addDocument(name: String, text: String): KbDoc? {
        val clean = text.replace("\r\n", "\n").trim()
        if (clean.length < 20) return null
        val id = UUID.randomUUID().toString().take(8)
        val title = name.substringAfterLast('/').substringAfterLast('\\').ifBlank { "文档 $id" }
        val docChunks = split(clean, title)
        File(dir, "$id.txt").writeText(clean)
        val doc = KbDoc(id, title, clean.length, docChunks.size, System.currentTimeMillis())
        _docs.value += doc
        reindex()
        return doc
    }

    fun remove(id: String) {
        File(dir, "$id.txt").delete()
        _docs.value = _docs.value.filterNot { it.id == id }
        reindex()
    }

    fun clear() {
        dir.listFiles()?.forEach { if (it.name != "index.json") it.delete() }
        _docs.value = emptyList()
        reindex()
    }

    /** Top-k grounded passages for a query; empty when nothing scores. */
    fun search(query: String, top: Int = 3): List<KbHit> {
        if (chunks.isEmpty()) return emptyList()
        val q = terms(query)
        if (q.isEmpty()) return emptyList()
        val scored = chunks.map { c ->
            var score = 0.0
            for (term in q) {
                val f = c.tf[term] ?: continue
                val idfV = idf[term] ?: 0.0
                val k1 = 1.4
                val b = 0.75
                score += idfV * (f * (k1 + 1)) / (f + k1 * (1 - b + b * c.len / avgLen))
            }
            KbHit(c.docTitle, c.text, score)
        }.filter { it.score > 0.0 }.sortedByDescending { it.score }
        if (scored.isEmpty()) return emptyList()
        val best = scored.first().score
        return scored.take(top).filter { it.score >= best * 0.35 }
    }

    // ------------------------------------------------------------------ internals

    private fun split(text: String, title: String): List<Chunk> {
        val parts = ArrayList<String>()
        val size = 420
        var start = 0
        while (start < text.length) {
            var end = minOf(start + size, text.length)
            if (end < text.length) {
                val nl = text.lastIndexOf('\n', end)
                if (nl > start + size / 2) end = nl
            }
            val piece = text.substring(start, end).trim()
            if (piece.length > 30) parts.add(piece)
            start = if (end >= text.length) text.length else maxOf(end - 60, start + 1)
        }
        return parts.map { body ->
            val t = terms(body)
            val tf = HashMap<String, Int>()
            t.forEach { tf[it] = (tf[it] ?: 0) + 1 }
            Chunk(title, body, tf, t.size)
        }
    }

    private fun terms(s: String): List<String> {
        val out = ArrayList<String>()
        val lower = s.lowercase()
        val parts = lower.split(Regex("[^\\u4e00-\\u9fff\\u3040-\\u30ffA-Za-z0-9]+"))
        for (p in parts) {
            if (p.isBlank()) continue
            val cjk = p.any { it in '\u4e00'..'\u9fff' || it in '\u3040'..'\u30ff' }
            if (cjk) {
                if (p.length <= 2) out.add(p) else for (i in 0..p.length - 2) out.add(p.substring(i, i + 2))
            } else if (p.length >= 2) {
                out.add(p)
            }
        }
        return out
    }

    private fun reindex() {
        val all = ArrayList<Chunk>()
        for ((id, title) in _docs.value) {
            val f = File(dir, "$id.txt")
            if (!f.exists()) continue
            all.addAll(split(f.readText(), title))
        }
        chunks = all
        avgLen = if (all.isEmpty()) 1.0 else all.sumOf { it.len }.toDouble() / all.size
        idf.clear()
        val df = HashMap<String, Int>()
        all.forEach { c -> c.tf.keys.forEach { df[it] = (df[it] ?: 0) + 1 } }
        val n = all.size.toDouble().coerceAtLeast(1.0)
        df.forEach { [term, count] ->
            idf[term] = ln(1.0 + (n - count + 0.5) / (count + 0.5))
        }
        saveMeta()
    }

    private fun load() {
        runCatching {
            if (!metaFile.exists()) return
            val root = JSONObject(metaFile.readText())
            val arr = root.optJSONArray("docs") ?: JSONArray()
            val list = ArrayList<KbDoc>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                list.add(
                    KbDoc(
                        o.optString("id"),
                        o.optString("title"),
                        o.optInt("chars"),
                        o.optInt("chunks"),
                        o.optLong("addedAt")
                    )
                )
            }
            _docs.value = list.filter { File(dir, "${it.id}.txt").exists() }
            reindex()
        }
    }

    private fun saveMeta() {
        runCatching {
            val arr = JSONArray()
            _docs.value.forEach { d ->
                arr.put(JSONObject().apply {
                    put("id", d.id); put("title", d.title); put("chars", d.chars)
                    put("chunks", d.chunks); put("addedAt", d.addedAt)
                })
            }
            metaFile.writeText(JSONObject().put("docs", arr).toString(2))
        }
    }
}
