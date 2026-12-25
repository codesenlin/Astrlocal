package com.astrlocal.ai.core

import com.astrlocal.ai.core.agent.Automation
import com.astrlocal.ai.core.context.ContextPacker
import com.astrlocal.ai.core.gbox.GboxBridge
import com.astrlocal.ai.core.plugin.BlenderScript
import com.astrlocal.ai.core.plugin.CustomPlugin
import com.astrlocal.ai.core.plugin.Effort
import com.astrlocal.ai.core.plugin.PluginMeta
import com.astrlocal.ai.core.plugin.WhalePersona
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.time.Duration.Companion.milliseconds

/**
 * Glue between the chat UI and the engine: appends messages, streams tokens, records stats.
 *
 * 支持三种后端：本机 llama.cpp、云端 OpenAI 兼容接口、局域网里另一台 AstrLocal。
 * 联网搜索在生成前跑一次，命中结果拼进 system prompt，并把条数写进消息 meta。
 */
class ChatController(private val container: AppContainer) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _streaming = MutableStateFlow("")
    val streaming: StateFlow<String> = _streaming.asStateFlow()

    private val _sending = MutableStateFlow(false)
    val sending: StateFlow<Boolean> = _sending.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    /** 生成前的旁白：正在联网搜索 / 已联网 N 条。 */
    private val _note = MutableStateFlow("")
    val note: StateFlow<String> = _note.asStateFlow()

    private var job: Job? = null

    fun clearError() {
        _error.value = null
    }

    fun clearNote() {
        _note.value = ""
    }

    fun send(text: String, imageDataUrl: String? = null) {
        val body = text.trim()
        if (body.isEmpty() || _sending.value) return

        // /blender 是内置插件指令：离线生成脚本，不进模型
        if (body.startsWith("/blender")) {
            if (!container.settings.value.blenderEnabled) {
                _error.value = "Blender 脚本插件已关闭，到「插件」页打开内置插件即可。"
                return
            }
            runBlender(body.removePrefix("/blender").trim())
            return
        }

        // 自定义插件优先：/天气、/汇率 这类指令不进模型
        val hit = container.pluginStore.match(body)
        if (hit != null) {
            runPlugin(hit.first, hit.second)
            return
        }

        // GBox：用无障碍把消息送进外部 AI 应用（Gemini / ChatGPT），再读回回答
        val gboxId = container.activeGbox
        if (gboxId != null) {
            val app = GboxBridge.byId(gboxId)
            if (app == null || !GboxBridge.usable(container.appContext, app) || !Automation.ready) {
                _error.value = "GBox 需要先安装对应 AI 应用（装进 GBox 也可以），且开启无障碍（手机操控）"
                return
            }
            _sending.value = true
            _streaming.value = ""
            _error.value = null
            _note.value = "正在 GBox 中操作外部 AI 应用…"
            job = scope.launch {
                try {
                    val store = container.chat
                    val session = store.active() ?: store.newSession()
                    store.append(session.id, ChatMessage(role = "user", content = body))
                    val reply = runCatching {
                        GboxBridge.ask(container.appContext, gboxId, body)
                    }.getOrNull()
                    val content = reply?.trim().orEmpty().ifBlank {
                        "GBox 没有读到回答：请确认应用已打开、无障碍已开启，或稍后重试。"
                    }
                    store.append(session.id, ChatMessage(role = "assistant", content = content))
                } catch (e: Exception) {
                    _error.value = "GBox 调用失败：${e.message ?: "未知错误"}"
                } finally {
                    _sending.value = false
                    _streaming.value = ""
                    _note.value = ""
                    job = null
                }
            }
            return
        }

        val endpoint = container.activeRemote
        if (endpoint == null && !container.engine.state.value.loaded) {
            _error.value = "还没有载入模型，请先到「模型」页安装并启用一个模型，或添加一个云端模型。"
            return
        }

        _sending.value = true
        _streaming.value = ""
        _error.value = null
        _note.value = ""

        job = scope.launch {
            val store = container.chat
            val session = store.active() ?: store.newSession()
            store.append(session.id, ChatMessage(role = "user", content = body))
            val assistant = ChatMessage(role = "assistant", content = "")
            store.append(session.id, assistant)

            val history = store.sessions.value.first { it.id == session.id }.messages.dropLast(1)
            val cfg = container.settings.value

            // ---- 联网搜索（可选）
            var extraSystem = ""
            var netCount = 0
            if (cfg.webSearchEnabled) {
                _note.value = "正在联网搜索…"
                // 卡死也要有个上限：最多等 14 秒，超了就当没搜到，别让「正在联网搜索…」一直挂着
                val hits = withTimeoutOrNull(14_000.milliseconds) {
                    runCatching {
                        container.web.search(body, container.searchConfig(), 4)
                    }.getOrDefault(emptyList())
                }.orEmpty()
                netCount = hits.size
                if (hits.isNotEmpty()) {
                    extraSystem = "\n\n" + container.web.formatForPrompt(body, hits)
                    _note.value = "已联网 · ${hits.size} 条参考"
                } else {
                    _note.value = "没搜到结果（或超时），按本地知识回答"
                }
            }

            // 模型自己不知道今天几号，提示词里必须带上真实时间（已网络校时）
            val timeLine = "当前时间：" + Clock.promptLine() + "。涉及日期、星期、时间的问题都以它为准。"

            // 内置插件三件：鲸鲸人格（模型名带 deepseek 时）、推理力度、长对话压缩
            val modelName = container.currentModelName()
            val isRemote = endpoint != null
            val whale = WhalePersona.applied(modelName, isRemote, cfg)
            val persona = WhalePersona.compose(cfg.systemPrompt, modelName, isRemote, cfg)
            val tuned = Effort.tune(cfg, cfg.effortLevel).copy(
                systemPrompt = timeLine + "\n" + persona + Effort.hint(cfg.effortLevel) + extraSystem
            )

            var workHistory = history
            var packedDropped = 0
            if (cfg.contextPackEnabled) {
                val ctxTokens = if (container.engine.state.value.nCtx > 0) {
                    container.engine.state.value.nCtx
                } else {
                    cfg.ctxSize
                }
                val budgetChars = (ctxTokens - tuned.maxTokens).coerceAtLeast(256) * 2
                val packed = ContextPacker.pack(history, budgetChars)
                if (packed.compressed) {
                    workHistory = packed.messages
                    packedDropped = packed.dropped
                    val prev = _note.value
                    _note.value = if (prev.isBlank()) {
                        "已压缩 ${packed.dropped} 条早期消息"
                    } else {
                        "$prev · 已压缩 ${packed.dropped} 条早期消息"
                    }
                }
            }

            val startAt = System.currentTimeMillis()
            var thinkEndAt = 0L
            var thought = false
            var pieces = 0

            fun onPiece(piece: String) {
                if (piece.isEmpty()) return
                pieces++
                _streaming.value += piece
                if (!thought && Think.thinkFinished(_streaming.value)) {
                    thought = true
                    thinkEndAt = System.currentTimeMillis()
                }
            }

            try {
                val reply: String
                if (endpoint != null) {
                    reply = container.remote.chat(
                        ep = endpoint,
                        systemPrompt = tuned.systemPrompt,
                        messages = workHistory.map { it.role to it.content },
                        temperature = tuned.temperature,
                        maxTokens = tuned.maxTokens,
                        onToken = { onPiece(it) },
                        imageDataUrl = imageDataUrl
                    )
                } else {
                    val [text2, _] = container.engine.generate(workHistory, tuned) { onPiece(it) }
                    reply = text2
                }

                val finalText = reply.ifBlank { _streaming.value }
                val meta = buildString {
                    if (imageDataUrl != null) append("看图 · ")
                    if (whale) append("鲸鲸 · ")
                    if (packedDropped > 0) append("压 $packedDropped 条 · ")
                    if (netCount > 0) append("联网 $netCount 条 · ")
                    if (thinkEndAt > 0) {
                        append("思考 ")
                        append(String.format(Locale.US, "%.1f", (thinkEndAt - startAt) / 1000.0))
                        append("s · ")
                    }
                    if (endpoint != null) {
                        append("云端 · ")
                        append(if (pieces > 0) "$pieces 段" else "完成")
                    } else {
                        val st = container.engine.state.value
                        if (st.lastTokens > 0) append("${st.lastTokens} tokens")
                        if (st.tokensPerSec > 0) {
                            append(" · ")
                            append(String.format(Locale.US, "%.1f tok/s", st.tokensPerSec))
                        }
                    }
                }
                store.updateLast(
                    session.id,
                    finalText.ifBlank { "（没有生成内容）" },
                    meta
                )
            } catch (t: Throwable) {
                _error.value = t.message ?: "生成失败"
                store.updateLast(session.id, _streaming.value.ifBlank { "（生成中断）" }, "中断")
            } finally {
                _streaming.value = ""
                _sending.value = false
                _note.value = ""
                job = null
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        container.engine.stop()
        _sending.value = false
        _streaming.value = ""
        _note.value = ""
    }

    fun regenerate() {
        val session = container.chat.active() ?: return
        val msgs = session.messages
        val lastUser = msgs.lastOrNull { it.isUser } ?: return
        // drop the trailing assistant turn before re-sending
        if (msgs.lastOrNull()?.isAssistant == true) {
            container.chat.updateLast(session.id, "", "")
        }
        send(lastUser.content)
    }

    /* ------------------------------------------------------------- 自定义插件 */

    /** 执行一条插件指令。回答写进最后一条 assistant 消息，按钮信息编码在 meta 里。 */
    private fun runPlugin(plugin: CustomPlugin, args: String) {
        _sending.value = true
        _streaming.value = ""
        _error.value = null
        _note.value = "插件「${plugin.name}」正在执行…"

        job = scope.launch {
            val store = container.chat
            val session = store.active() ?: store.newSession()
            val echo = plugin.trigger + if (args.isBlank()) "" else " $args"
            store.append(session.id, ChatMessage(role = "user", content = echo))
            val assistant = ChatMessage(role = "assistant", content = "")
            store.append(session.id, assistant)

            try {
                val result = container.pluginRunner.run(plugin, args)
                store.replace(
                    session.id,
                    assistant.id,
                    result.text.ifBlank { "（插件没有返回内容）" },
                    PluginMeta.encode(plugin.id, result.buttons)
                )
                if (!result.ok) _note.value = "插件返回了一个提示"
            } catch (t: Throwable) {
                _error.value = t.message ?: "插件执行失败"
                store.replace(session.id, assistant.id, "插件执行失败：${t.message ?: t::class.simpleName}", "")
            } finally {
                _streaming.value = ""
                _sending.value = false
                if (_note.value.startsWith("插件")) _note.value = ""
                job = null
            }
        }
    }

    /* ------------------------------------------------------------- 内置插件：/blender */

    /** 生成 bpy 脚本并写进对话；气泡上只有「复制」按钮（脚本已经生成好，不需要刷新）。 */
    private fun runBlender(arg: String) {
        _sending.value = true
        _streaming.value = ""
        _error.value = null
        _note.value = "正在生成 Blender 脚本…"

        job = scope.launch {
            val store = container.chat
            val session = store.active() ?: store.newSession()
            val echo = if (arg.isBlank()) "/blender" else "/blender $arg"
            store.append(session.id, ChatMessage(role = "user", content = echo))
            val assistant = ChatMessage(role = "assistant", content = "")
            store.append(session.id, assistant)

            try {
                val script = BlenderScript.generate(arg)
                store.replace(
                    session.id,
                    assistant.id,
                    script,
                    PluginMeta.encode("builtin-blender", listOf("复制"))
                )
            } catch (t: Throwable) {
                _error.value = t.message ?: "脚本生成失败"
                store.replace(session.id, assistant.id, "脚本生成失败：${t.message ?: t::class.simpleName}", "")
            } finally {
                _streaming.value = ""
                _sending.value = false
                if (_note.value.startsWith("正在生成")) _note.value = ""
                job = null
            }
        }
    }

    /** 气泡上的「刷新」：撤回这条回答（连同它的提问一起重来）。 */
    fun rerun(messageId: String) {
        if (_sending.value) return
        val session = container.chat.sessions.value
            .firstOrNull { s -> s.messages.any { it.id == messageId } } ?: return
        val idx = session.messages.indexOfFirst { it.id == messageId }
        if (idx < 0) return
        val userIdx = (idx - 1 downTo 0).firstOrNull { session.messages[it].isUser } ?: return
        val userText = session.messages[userIdx].content
        val hit = container.pluginStore.match(userText) ?: return
        container.chat.truncateFrom(session.id, userIdx)
        runPlugin(hit.first, hit.second)
    }
}
