package com.astrlocal.ai.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class RemoteFile(
    val path: String,
    val sizeBytes: Long,
    val sha256: String
) {
    val fileName: String get() = path.substringAfterLast('/')
    val sizeMb: Int get() = (sizeBytes / (1024 * 1024)).toInt()
}

/**
 * Thin client for the public ModelScope open API — the same endpoints the website uses.
 *
 *   files:   GET /api/v1/models/{namespace}/{name}/repo/files?Revision=master&Recursive=true
 *   content: GET /models/{namespace}/{name}/resolve/master/{path}
 */
object ModelScope {

    const val WEB = "https://www.modelscope.cn"

    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    private const val UA =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122 Mobile Safari/537.36"

    suspend fun listFiles(repo: String): List<RemoteFile> = withContext(Dispatchers.IO) {
        val url = "$WEB/api/v1/models/$repo/repo/files?Revision=master&Recursive=true"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Accept", "application/json")
            .build()

        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("ModelScope ${resp.code} for $repo")
            val body = resp.body.string()
            val root = JSONObject(body)
            if (!root.optBoolean("Success", true)) {
                error(root.optString("Message", "ModelScope error"))
            }
            val files = root.optJSONObject("Data")?.optJSONArray("Files") ?: return@use emptyList()
            buildList {
                for (i in 0 until files.length()) {
                    val o = files.optJSONObject(i) ?: continue
                    val path = o.optString("Path").ifBlank { o.optString("Name") }
                    if (!path.endsWith(".gguf", ignoreCase = true)) continue
                    add(
                        RemoteFile(
                            path = path,
                            sizeBytes = o.optLong("Size", 0L),
                            sha256 = o.optString("Sha256", "")
                        )
                    )
                }
            }
        }
    }

    fun downloadUrl(repo: String, filePath: String): String =
        "$WEB/models/$repo/resolve/master/$filePath"

    fun repoPage(repo: String): String = "$WEB/models/$repo"

    /**
     * ModelScope keeps the full quant matrix in one repo. Pick the quant we actually want,
     * falling back to the closest usable size instead of guessing a filename.
     */
    fun pickQuant(files: List<RemoteFile>, preference: List<String>, maxMb: Int): RemoteFile? {
        val usable = files.filter {
            it.sizeBytes > 40L * 1024 * 1024 &&
                !it.fileName.contains("mmproj", true) &&
                !it.fileName.contains("imatrix", true) &&
                !it.fileName.contains("LoRA", true)
        }
        if (usable.isEmpty()) return null

        for (quant in preference) {
            val hit = usable.firstOrNull { it.fileName.contains(quant, ignoreCase = true) }
            if (hit != null) return hit
        }
        // nothing matched by name: take the largest file that still fits the device
        return usable.filter { it.sizeMb <= maxMb }.maxByOrNull { it.sizeBytes }
            ?: usable.minByOrNull { it.sizeBytes }
    }
}
