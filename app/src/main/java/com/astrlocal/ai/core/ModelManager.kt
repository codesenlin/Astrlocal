package com.astrlocal.ai.core

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class InstalledModel(
    val entryId: String,
    val title: String,
    val file: File,
    val sizeMb: Int
) {
    val id: String get() = entryId
}

sealed interface DlState {
    data object Idle : DlState
    data class Resolving(val repo: String) : DlState
    data class Downloading(
        val entryId: String,
        val fileName: String,
        val doneBytes: Long,
        val totalBytes: Long,
        val speedBps: Long
    ) : DlState {
        val progress: Float
            get() = if (totalBytes <= 0) 0f else (doneBytes.toFloat() / totalBytes).coerceIn(0f, 1f)
        val etaSeconds: Int
            get() {
                if (speedBps <= 0 || totalBytes <= 0) return -1
                return ((totalBytes - doneBytes) / speedBps).toInt().coerceAtLeast(0)
            }
    }

    data class Verifying(val entryId: String) : DlState
    data class Failed(val entryId: String, val message: String) : DlState
    data class Done(val entryId: String, val path: String) : DlState
}

/**
 * Owns everything on disk: resolving a catalogue entry to a concrete gguf, resumable
 * downloads, and the list of models that are already installed.
 */
class ModelManager(context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = ModelScope.http.newBuilder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    val modelsDir: File = File(context.filesDir, "models").apply { mkdirs() }
    private val partDir: File = File(modelsDir, ".partial").apply { mkdirs() }

    private val _installed = MutableStateFlow(scan())
    val installed: StateFlow<List<InstalledModel>> = _installed.asStateFlow()

    private val _download = MutableStateFlow<DlState>(DlState.Idle)
    val download: StateFlow<DlState> = _download.asStateFlow()

    /** Resolved (file, size) per catalogue entry, refreshed from the network when possible. */
    private val _resolved = MutableStateFlow<Map<String, RemoteFile>>(emptyMap())
    val resolved: StateFlow<Map<String, RemoteFile>> = _resolved.asStateFlow()

    private val jobs = ConcurrentHashMap<String, Job>()

    // ------------------------------------------------------------------ resolve

    fun resolveAll(device: DeviceProfile) {
        ModelCatalog.entries.forEach { entry ->
            if (_resolved.value.containsKey(entry.id)) return@forEach
            scope.launch {
                runCatching {
                    val files = ModelScope.listFiles(entry.repo)
                    ModelScope.pickQuant(files, entry.quants, device.budgetMb + 2048)
                }.onSuccess { file ->
                    if (file != null) _resolved.value += (entry.id to file)
                }
            }
        }
    }

    suspend fun resolveOne(entry: ModelEntry, device: DeviceProfile): RemoteFile? =
        withContext(Dispatchers.IO) {
            _resolved.value[entry.id]?.let { return@withContext it }
            _download.value = DlState.Resolving(entry.repo)
            val file = runCatching {
                ModelScope.pickQuant(ModelScope.listFiles(entry.repo), entry.quants, device.budgetMb + 2048)
            }.getOrNull()
            _download.value = DlState.Idle
            if (file != null) _resolved.value += (entry.id to file)
            file
        }

    // ------------------------------------------------------------------ download

    fun startDownload(entry: ModelEntry, file: RemoteFile) {
        if (jobs.containsKey(entry.id)) return
        val job = scope.launch { runDownload(entry, file) }
        jobs[entry.id] = job
        job.invokeOnCompletion { jobs.remove(entry.id) }
    }

    fun cancelDownload(entryId: String) {
        jobs.remove(entryId)?.cancel()
        _download.value = DlState.Idle
    }

    private suspend fun runDownload(entry: ModelEntry, file: RemoteFile) = withContext(Dispatchers.IO) {
        val part = File(partDir, "${entry.id}.part")
        val target = File(modelsDir, "${entry.id}.gguf")

        var existing = if (part.exists()) part.length() else 0L
        if (file.sizeBytes in 1..existing) {
            // stale part file, start clean
            part.delete()
            existing = 0L
        }

        val url = ModelScope.downloadUrl(entry.repo, file.path)
        val builder = Request.Builder().url(url)
            .header("User-Agent", "AstrLocal/1.0 (Android)")
        if (existing > 0) builder.header("Range", "bytes=$existing-")

        try {
            client.newCall(builder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    _download.value = DlState.Failed(entry.id, "HTTP ${resp.code}")
                    return@use
                }
                val body = resp.body

                val total = if (resp.code == 206) {
                    existing + (body.contentLength().coerceAtLeast(0))
                } else {
                    if (resp.code == 200 && existing > 0) {
                        part.delete()
                        existing = 0
                    }
                    body.contentLength().coerceAtLeast(file.sizeBytes)
                }

                var done = existing
                var windowStart = System.currentTimeMillis()
                var windowBytes = 0L
                var speed = 0L

                RandomAccessFile(part, "rw").use { raf ->
                    raf.seek(existing)
                    body.byteStream().use { input ->
                        val buf = ByteArray(256 * 1024)
                        while (true) {
                            if (!jobs.containsKey(entry.id)) return@use
                            val read = input.read(buf)
                            if (read <= 0) break
                            raf.write(buf, 0, read)
                            done += read
                            windowBytes += read

                            val now = System.currentTimeMillis()
                            if (now - windowStart >= 500) {
                                speed = (windowBytes * 1000L) / (now - windowStart).coerceAtLeast(1)
                                windowStart = now
                                windowBytes = 0
                                _download.value = DlState.Downloading(
                                    entry.id, file.fileName, done, total.coerceAtLeast(done), speed
                                )
                            }
                        }
                    }
                }
                _download.value = DlState.Downloading(entry.id, file.fileName, done, total, speed)
            }

            val partNow = File(partDir, "${entry.id}.part")
            if (!partNow.exists()) return@withContext

            _download.value = DlState.Verifying(entry.id)
            val expected = file.sizeBytes
            val actual = partNow.length()
            if (expected > 0 && actual < expected * 0.99) {
                _download.value = DlState.Failed(entry.id, "文件不完整 ($actual/$expected)")
                return@withContext
            }

            if (target.exists()) target.delete()
            if (!partNow.renameTo(target)) {
                partNow.copyTo(target, overwrite = true)
                partNow.delete()
            }
            refresh()
            _download.value = DlState.Done(entry.id, target.absolutePath)
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) {
                _download.value = DlState.Idle
            } else {
                _download.value = DlState.Failed(entry.id, t.message ?: "下载失败")
            }
        }
    }

    // ------------------------------------------------------------------ local state

    fun refresh() {
        _installed.value = scan()
    }

    fun scan(): List<InstalledModel> {
        val out = mutableListOf<InstalledModel>()
        modelsDir.listFiles()?.forEach { f ->
            if (f.isFile && f.name.endsWith(".gguf")) {
                val id = f.nameWithoutExtension
                val entry = ModelCatalog.byId(id)
                out += InstalledModel(
                    entryId = id,
                    title = entry?.title ?: f.name,
                    file = f,
                    sizeMb = (f.length() / (1024 * 1024)).toInt()
                )
            }
        }
        return out.sortedBy { it.title }
    }

    fun delete(model: InstalledModel): Boolean = model.file.delete().also { refresh() }

    fun freeStorageMb(): Int = (modelsDir.usableSpace / (1024 * 1024)).toInt()

    fun writeManifest() {
        runCatching {
            val arr = org.json.JSONArray()
            _installed.value.forEach {
                arr.put(JSONObject().put("id", it.entryId).put("size", it.sizeMb))
            }
            File(modelsDir, "installed.json").writeText(arr.toString())
        }
    }
}
