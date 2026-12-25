package com.astrlocal.ai.core.engine

import android.util.Log
import com.astrlocal.ai.core.ChatMessage
import com.astrlocal.ai.core.Settings
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.time.Duration.Companion.milliseconds

enum class EnginePhase { EMPTY, LOADING, READY, GENERATING, ERROR }

data class EngineState(
    val phase: EnginePhase = EnginePhase.EMPTY,
    val modelId: String = "",
    val modelTitle: String = "",
    val modelPath: String = "",
    val nCtx: Int = 0,
    val nVocab: Int = 0,
    val desc: String = "",
    val progress: Float = -1f,
    val message: String = "",
    val lastTokens: Int = 0,
    val lastMs: Long = 0,
    val tokensPerSec: Double = 0.0
) {
    val loaded: Boolean get() = phase == EnginePhase.READY || phase == EnginePhase.GENERATING
    val busy: Boolean get() = phase == EnginePhase.GENERATING
}

data class GenStats(val tokens: Int, val ms: Long) {
    val tps: Double get() = if (ms <= 0) 0.0 else tokens * 1000.0 / ms
}

/**
 * Owns the native context. One model at a time, one generation at a time.
 */
class LlamaEngine {

    private val _state = MutableStateFlow(EngineState())
    val state: StateFlow<EngineState> = _state.asStateFlow()

    private val logs = MutableStateFlow<List<String>>(emptyList())
    val logLines: StateFlow<List<String>> = logs.asStateFlow()

    /**
     * 原生句柄。声明成 @Volatile：stop() 在 UI 线程读它、release() 在 IO 线程把它清零，
     * 没有 volatile 时可能读到已被 free 的旧值，nativeStop 就会踩到野指针（native crash）。
     */
    @Volatile
    private var handle: Long = 0
    private val gate = Mutex()
    private val housekeeping = CoroutineScope(
        SupervisorJob() + Dispatchers.IO +
            CoroutineExceptionHandler { _, e -> log("后台任务异常：${e::class.simpleName}: ${e.message}") }
    )

    fun log(line: String) {
        val stamped = "%s  %s".format(
            java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date()),
            line
        )
        logs.value = (logs.value + stamped).takeLast(300)
        Log.i("AstrL", line)
    }

    fun clearLogs() {
        logs.value = emptyList()
    }

    // ------------------------------------------------------------------ lifecycle

    suspend fun load(
        path: String,
        modelId: String,
        title: String,
        settings: Settings
    ): Boolean = gate.withLock {
        if (handle != 0L) releaseLocked()

        val file = File(path)
        if (!file.exists()) {
            _state.value = EngineState(phase = EnginePhase.ERROR, message = "模型文件不存在：$path")
            return@withLock false
        }

        val nCtx = settings.ctxSize
        val nThreads = settings.threads
        val nBatch = settings.batch

        _state.value = EngineState(
            phase = EnginePhase.LOADING,
            modelId = modelId,
            modelTitle = title,
            modelPath = path,
            progress = 0f,
            message = "正在载入权重…"
        )
        log("加载模型 $title (${file.length() / (1024 * 1024)}MB) ctx=$nCtx threads=$nThreads")

        val started = System.currentTimeMillis()
        val result = withContext(Dispatchers.IO) {
            val progressJob = launchProgressPump()
            try {
                Llama.nativeLoadModel(path, nCtx, nThreads, nBatch)
            } finally {
                progressJob.cancel()
            }
        }

        if (result == 0L) {
            _state.value = _state.value.copy(
                phase = EnginePhase.ERROR,
                message = "载入失败，可能是内存不足或文件损坏",
                progress = -1f
            )
            log("载入失败")
            return@withLock false
        }

        handle = result
        val info = Llama.nativeInfo(handle).split('|')
        val ms = System.currentTimeMillis() - started
        _state.value = EngineState(
            phase = EnginePhase.READY,
            modelId = modelId,
            modelTitle = title,
            modelPath = path,
            nCtx = info.getOrNull(0)?.toIntOrNull() ?: nCtx,
            nVocab = info.getOrNull(1)?.toIntOrNull() ?: 0,
            desc = info.getOrNull(2) ?: "",
            progress = 1f,
            message = "就绪 · 载入耗时 ${ms / 1000.0}s"
        )
        log("就绪 n_ctx=${_state.value.nCtx} vocab=${_state.value.nVocab} ${_state.value.desc}")
        return@withLock true
    }

    fun release() {
        // Freeing a model can block for seconds while an in-flight generation unwinds, so this
        // must never run on the UI thread (that used to look like "应用异常关闭" on slow phones).
        housekeeping.launch {
            gate.withLock {
                if (handle == 0L) return@withLock
                releaseLocked()
                _state.value = EngineState()
                log("模型已卸载")
            }
        }
    }

    /** Blocks until the native context is really gone; used when switching models. */
    suspend fun releaseNow() = gate.withLock {
        if (handle != 0L) {
            releaseLocked()
            _state.value = EngineState()
            log("模型已卸载")
        }
    }

    private fun releaseLocked() {
        val h = handle
        // 先清零再释放：即使 nativeFreeModel 因为内部状态异常没走完，句柄也已经失效，
        // 后面任何 stop()/generate() 都会看到 0 而直接返回，不会二次释放同一块内存。
        handle = 0
        if (h == 0L) return
        try {
            Llama.nativeFreeModel(h)
        } catch (t: Throwable) {
            log("释放模型失败：${t::class.simpleName}: ${t.message}")
        }
    }

    /**
     * 请求停止生成。只做「告诉原生层别再出 token」这一件事，不释放任何资源。
     *
     * 必须带状态判断：如果此刻并没有在生成（handle 可能正在被 release 清掉），
     * 再去 nativeStop 一个正在 free 的指针就是 use-after-free。
     */
    fun stop() {
        if (_state.value.phase != EnginePhase.GENERATING) return
        val h = handle
        if (h == 0L) return
        runCatching { Llama.nativeStop(h) }
            .onFailure { log("停止失败：${it.message}") }
    }

    private fun CoroutineScope.launchProgressPump(): Job = launch(Dispatchers.IO) {
            while (isActive) {
                val p = runCatching { Llama.nativeLoadProgress() }.getOrDefault(-1f)
                if (p in 0f..1f && _state.value.phase == EnginePhase.LOADING) {
                    _state.value = _state.value.copy(
                        progress = p,
                        message = if (p < 0.98f) "正在载入权重… ${(p * 100).toInt()}%"
                        else "正在初始化计算图…"
                    )
                }
                delay(200.milliseconds)
            }
        }

    // ------------------------------------------------------------------ inference

    /**
     * Runs one completion. [onToken] is invoked on a background thread for every streamed
     * piece — collect into a StateFlow rather than touching views directly.
     */
    suspend fun generate(
        history: List<ChatMessage>,
        settings: Settings,
        onToken: (String) -> Unit
    ): Pair<String, GenStats> = gate.withLock {
        val h = handle
        if (h == 0L) {
            _state.value = _state.value.copy(phase = EnginePhase.EMPTY, message = "尚未载入模型")
            return@withLock "" to GenStats(0, 0)
        }

        val prepared = buildPromptMessages(history, settings)
        if (prepared.isEmpty()) return@withLock "" to GenStats(0, 0)

        _state.value = _state.value.copy(phase = EnginePhase.GENERATING, message = "生成中…")

        val roles = prepared.map { it.role }.toTypedArray()
        val contents = prepared.map { it.content }.toTypedArray()

        var count = 0
        val sink = Llama.TokenSink { piece ->
            count++
            onToken(piece)
            true
        }

        val started = System.currentTimeMillis()
        val text = withContext(Dispatchers.IO) {
            runCatching {
                Llama.nativeGenerate(
                    h, roles, contents,
                    settings.maxTokens,
                    settings.temperature,
                    settings.topP,
                    settings.topK,
                    settings.repeatPenalty,
                    0,
                    sink
                )
            }.getOrElse { t ->
                log("生成异常: ${t.message}")
                ""
            }
        }
        val elapsed = System.currentTimeMillis() - started

        val stats = GenStats(count, elapsed)
        _state.value = _state.value.copy(
            phase = EnginePhase.READY,
            lastTokens = count,
            lastMs = elapsed,
            tokensPerSec = stats.tps,
            message = "就绪"
        )
        log("生成 $count tokens / ${elapsed}ms = %.1f tok/s".format(stats.tps))
        return@withLock text to stats
    }

    /**
     * Trim the transcript until it plausibly fits the context window. Very rough
     * (≈2.2 chars per token for zh + en mix) but keeps the native side from truncating
     * in the middle of a message.
     */
    private fun buildPromptMessages(history: List<ChatMessage>, settings: Settings): List<ChatMessage> {
        val ctx = if (_state.value.nCtx > 0) _state.value.nCtx else settings.ctxSize
        val reserve = settings.maxTokens.coerceAtMost(ctx / 2)
        val budgetTokens = (ctx - reserve).coerceAtLeast(256)
        val budgetChars = budgetTokens * 2

        val trimmed = mutableListOf<ChatMessage>()
        var used = 0
        for (m in history.asReversed()) {
            val cost = m.content.length + 24
            if (used + cost > budgetChars && trimmed.isNotEmpty()) break
            trimmed.add(0, m)
            used += cost
        }

        val out = mutableListOf<ChatMessage>()
        val sysRaw = settings.systemPrompt.trim()
        // 关掉思考时：Qwen3 系列认 /no_think（放在 system 里也生效），不支持的模型会直接忽略
        val sys = if (!settings.thinkingEnabled && sysRaw.isNotEmpty()) "$sysRaw\n\n/no_think" else sysRaw
        if (sys.isNotEmpty()) out += ChatMessage(role = "system", content = sys)
        out += trimmed
        return out
    }

    companion object {
        val version: String by lazy { runCatching { Llama.nativeVersion() }.getOrDefault("llama.cpp") }
    }
}
