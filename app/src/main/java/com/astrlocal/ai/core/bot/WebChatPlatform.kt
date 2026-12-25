package com.astrlocal.ai.core.bot

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds

/**
 * 内置网页聊天（对标 AstrBot 的 webchat 适配器）。
 *
 * 不连任何外部服务：手机在局域网里开一个网页，任何浏览器打开就能和本机模型聊天。
 * 本类只管「会话 → 待取走的回复」这一层队列，以及页面本身（[WebChatPage]）；
 * HTTP 入口由 [BotHttpServer] 提供，建议按下面三个路由接：
 *
 * ```
 * GET  /                 → WebChatPage.html("网页聊天", config.display)
 * POST /webchat/send     → {"conv":"…","text":"…"} 组一条 BotMessage 交给 BotCore.handleInbound()
 * GET  /webchat/poll     → poll(conv)，返回 JSON 数组 ["回复一","回复二"]
 * ```
 *
 * 链路是单向的两段：网页 POST → BotCore 推理 → BotCore 调 send(conv, 回复) 入队 → 网页轮询取走。
 * 所以这里不需要回调，也不需要 OkHttp / WebSocket。
 */
class WebChatPlatform(override val config: PlatformConfig) : BotPlatform {

    private val _state = MutableStateFlow(PlatformState())
    override val state: StateFlow<PlatformState> = _state.asStateFlow()

    /** conv id → 会话。网页端用 localStorage 里的随机 id 认领，刷新页面也不会丢。 */
    private val conversations = ConcurrentHashMap<String, Conversation>()

    /** 清理僵尸会话的看门狗。 */
    private var janitor: Job? = null

    override fun start(scope: CoroutineScope) {
        _state.value = PlatformState(Phase.ONLINE, "等待网页访问")
        janitor?.cancel()
        janitor = scope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(PRUNE_INTERVAL_MS.milliseconds)
                prune()
            }
        }
    }

    override fun stop() {
        janitor?.cancel()
        janitor = null
        _state.value = PlatformState(Phase.OFF)
    }

    /**
     * 把一条回复放进该会话的待取队列，最多留 [MAX_PENDING] 条（超出丢最旧的）。
     * 空的会话 id 或空文本返回 false —— 网页那边没什么可渲染的。
     */
    override suspend fun send(conversationId: String, text: String): Boolean {
        val id = conversationId.trim()
        if (id.isEmpty() || text.isBlank()) return false
        conversation(id).offer(text, MAX_PENDING)
        return true
    }

    /** 取走并清空该会话的待取回复；没有会话时返回空表（不会顺手建一个）。 */
    fun poll(conversationId: String): List<String> {
        val id = conversationId.trim()
        if (id.isEmpty()) return emptyList()
        val conv = conversations[id] ?: return emptyList()
        conv.lastSeen = System.currentTimeMillis()
        return conv.drain()
    }

    /** 打个活点，让会话别被 [prune] 当僵尸收走。 */
    fun touch(conversationId: String) {
        val id = conversationId.trim()
        if (id.isEmpty()) return
        val conv = conversations[id] ?: return
        conv.lastSeen = System.currentTimeMillis()
    }

    private fun conversation(id: String): Conversation =
        conversations.getOrPut(id) { Conversation(id) }

    private fun prune() {
        val cutoff = System.currentTimeMillis() - IDLE_LIMIT_MS
        for ((key, value) in conversations) {
            if (value.lastSeen < cutoff) conversations.remove(key, value)
        }
    }

    companion object {
        /** 单会话最多留几条待取回复。 */
        const val MAX_PENDING = 20

        /** 超过这么久没动静的会话直接丢掉。 */
        private const val IDLE_LIMIT_MS = 6L * 60L * 60L * 1000L

        private const val PRUNE_INTERVAL_MS = 10L * 60L * 1000L
    }
}

/**
 * 一个网页会话：等着被网页取走的回复 + 最后一次活动时间。
 *
 * [pending] 的所有访问都在 this 上加锁；[lastSeen] 用 @Volatile，读的一方（看门狗、轮询）
 * 只要看到新值就够了，不必加锁。
 */
class Conversation(val id: String) {

    /** 待取走的回复，网页每 700ms 取一次。 */
    val pending: ArrayDeque<String> = ArrayDeque()

    /** 最后一次活动（发消息 / 取回复）的毫秒时间戳。 */
    @Volatile
    var lastSeen: Long = System.currentTimeMillis()

    /** 入队；超过 [limit] 条就丢最旧的，网页卡死也不至于把内存撑爆。 */
    fun offer(text: String, limit: Int) {
        val cap = if (limit < 1) 1 else limit
        synchronized(this) {
            while (pending.size >= cap) pending.pollFirst()
            pending.addLast(text)
        }
    }

    /** 取走并清空。 */
    fun drain(): List<String> {
        synchronized(this) {
            if (pending.isEmpty()) return emptyList()
            val out = ArrayList<String>(pending.size)
            while (true) {
                val next = pending.pollFirst() ?: break
                out.add(next)
            }
            return out
        }
    }
}

/**
 * 内置网页聊天的前端：一整页 HTML，内联 CSS + JS，没有 CDN、没有外链字体、没有图片，
 * 断网也能打开（只要手机那头的服务在）。
 *
 * 页面里用的都是相对路径 `webchat/send`、`webchat/poll`，所以它必须挂在根路径 `/`
 * （或以 `/` 结尾的路径）上，否则相对路径会跑到上一级去。
 */
object WebChatPage {

    fun html(title: String, botName: String): String {
        val pageTitle = esc(title.trim().ifBlank { "网页聊天" })
        val name = esc(botName.trim().ifBlank { "本地助手" })
        return """
            <!doctype html>
            <html lang="zh-CN">
            <head>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,viewport-fit=cover">
            <meta name="color-scheme" content="dark">
            <meta name="theme-color" content="#0b0f18">
            <title>${pageTitle}</title>
            <style>
            *{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
            html,body{height:100%}
            body{
              margin:0;padding:0;overflow:hidden;background:#0b0f18;color:#e8ecf7;
              font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",system-ui,"PingFang SC","Hiragino Sans GB","Microsoft YaHei",sans-serif;
              font-size:15px;line-height:1.55;
              display:flex;flex-direction:column;height:100vh;height:100dvh;
            }
            header{
              position:relative;z-index:2;display:flex;align-items:center;gap:11px;
              padding:12px 16px;background:rgba(13,18,29,.92);
              border-bottom:1px solid #1c2434;backdrop-filter:blur(14px);
            }
            header::after{
              content:"";position:absolute;left:0;right:0;bottom:-1px;height:1px;
              background:linear-gradient(90deg,rgba(124,107,255,0),#7C6BFF,rgba(53,224,208,0));
            }
            .avatar{
              flex:0 0 auto;width:34px;height:34px;border-radius:11px;display:flex;
              align-items:center;justify-content:center;font-size:13px;font-weight:700;
              letter-spacing:.5px;color:#08101a;
              background:linear-gradient(135deg,#7C6BFF,#35E0D0);
            }
            .who{flex:1;min-width:0}
            .who b{display:block;font-size:15px;font-weight:600;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
            .who span{display:block;margin-top:1px;font-size:11px;color:#7c88a1}
            .dot{
              flex:0 0 auto;width:9px;height:9px;border-radius:50%;background:#3a4459;
              transition:background .25s ease,box-shadow .25s ease;
            }
            .dot.ok{background:#35E0A2;box-shadow:0 0 0 3px rgba(53,224,162,.16),0 0 10px rgba(53,224,162,.55)}
            .dot.bad{background:#ff5d73;box-shadow:0 0 0 3px rgba(255,93,115,.16),0 0 10px rgba(255,93,115,.5)}
            main{
              flex:1;overflow-y:auto;overscroll-behavior:contain;-webkit-overflow-scrolling:touch;
              display:flex;flex-direction:column;gap:14px;padding:18px 14px 6px;
            }
            .empty{margin:auto;max-width:320px;text-align:center;color:#6b7791;font-size:13px;line-height:1.9}
            .empty .big{font-size:26px;line-height:1.4;color:#9aa6bd}
            .empty p{margin:0;font-size:14px;color:#8b96ad}
            .empty span{display:block;margin-top:2px;font-size:12px;color:#5b667f}
            .row{
              display:flex;flex-direction:column;gap:4px;max-width:86%;
              animation:rise .18s ease-out both;
            }
            .row.me{align-self:flex-end;align-items:flex-end}
            .row.bot{align-self:flex-start;align-items:flex-start}
            @keyframes rise{from{opacity:0;transform:translateY(6px)}to{opacity:1;transform:none}}
            .bubble{
              padding:10px 14px;border-radius:16px;white-space:pre-wrap;
              overflow-wrap:anywhere;word-break:break-word;font-size:15px;
            }
            .bubble.bot{
              background:linear-gradient(135deg,#7C6BFF,#35E0D0);color:#08101a;
              border-bottom-left-radius:5px;font-weight:500;
            }
            .bubble.me{
              background:#182237;border:1px solid #26314a;color:#e8ecf7;
              border-bottom-right-radius:5px;
            }
            .stamp{
              padding:0 4px;font-family:ui-monospace,SFMono-Regular,Menlo,Consolas,monospace;
              font-size:11px;line-height:1;letter-spacing:.4px;color:#5b667f;
            }
            #err{
              display:none;padding:0 16px 6px;text-align:center;
              font-size:12px;color:#ff6b81;letter-spacing:.2px;
            }
            #err.show{display:block}
            footer{
              display:flex;align-items:flex-end;gap:9px;
              padding:10px 12px calc(10px + env(safe-area-inset-bottom));
              background:rgba(13,18,29,.96);border-top:1px solid #1c2434;backdrop-filter:blur(14px);
            }
            textarea{
              flex:1;min-width:0;min-height:44px;max-height:132px;resize:none;padding:12px 14px;
              overflow-y:hidden;
              border:1px solid #232e44;border-radius:14px;background:#131a27;color:#e8ecf7;
              font-family:inherit;font-size:15px;line-height:1.4;outline:none;
              transition:border-color .2s ease,box-shadow .2s ease;
            }
            textarea:focus{border-color:#4b4b8f;box-shadow:0 0 0 3px rgba(124,107,255,.12)}
            textarea::placeholder{color:#5b667f}
            button{
              flex:0 0 auto;height:44px;padding:0 20px;border:0;border-radius:14px;cursor:pointer;
              font-family:inherit;font-size:15px;font-weight:600;line-height:1;color:#08101a;
              background:linear-gradient(135deg,#7C6BFF,#35E0D0);
              transition:opacity .2s ease,transform .1s ease;
            }
            button:active{transform:scale(.97)}
            button:disabled{opacity:.45}
            @media (prefers-reduced-motion:reduce){*{animation:none!important;transition:none!important}}
            </style>
            </head>
            <body>
            <header>
              <div class="avatar">AI</div>
              <div class="who">
                <b>${name}</b>
                <span>局域网 · 本机模型</span>
              </div>
              <div class="dot" id="dot" title="连接状态"></div>
            </header>
            <main id="feed">
              <div class="empty" id="empty">
                <div class="big">💬</div>
                <p>网页聊天已就绪</p>
                <span>消息只在这台手机上推理，不经过任何服务器</span>
              </div>
            </main>
            <div id="err">服务未就绪</div>
            <footer>
              <textarea id="input" rows="1" placeholder="说点什么…" autocomplete="off" autocapitalize="sentences"></textarea>
              <button id="send" type="button">发送</button>
            </footer>
            <script>
            (function () {
              'use strict';

              var STORE_KEY = 'astrlocal.webchat.conv';
              var conv = '';
              try { conv = localStorage.getItem(STORE_KEY) || ''; } catch (e) { conv = ''; }
              if (!conv) {
                conv = 'w' + Math.random().toString(36).slice(2, 10) + Date.now().toString(36);
                try { localStorage.setItem(STORE_KEY, conv); } catch (e) { /* 无痕模式：只能用这一次 */ }
              }

              var feed = document.getElementById('feed');
              var box = document.getElementById('input');
              var sendBtn = document.getElementById('send');
              var dot = document.getElementById('dot');
              var err = document.getElementById('err');
              var empty = document.getElementById('empty');

              var inflight = false;
              var sending = false;

              function two(n) { return n < 10 ? '0' + n : '' + n; }

              function now() {
                var d = new Date();
                return two(d.getHours()) + ':' + two(d.getMinutes()) + ':' + two(d.getSeconds());
              }

              function nearBottom() {
                return feed.scrollHeight - feed.scrollTop - feed.clientHeight < 120;
              }

              function toBottom() { feed.scrollTop = feed.scrollHeight; }

              function dropEmpty() {
                if (!empty) return;
                if (empty.parentNode) empty.parentNode.removeChild(empty);
                empty = null;
              }

              function add(text, mine) {
                dropEmpty();
                var stick = nearBottom();
                var row = document.createElement('div');
                row.className = 'row ' + (mine ? 'me' : 'bot');
                var bubble = document.createElement('div');
                bubble.className = 'bubble ' + (mine ? 'me' : 'bot');
                bubble.textContent = text;
                var stamp = document.createElement('div');
                stamp.className = 'stamp';
                stamp.textContent = now();
                row.appendChild(bubble);
                row.appendChild(stamp);
                feed.appendChild(row);
                if (mine || stick) toBottom();
              }

              function markUp() {
                dot.className = 'dot ok';
                err.className = 'err';
              }

              function markDown() {
                dot.className = 'dot bad';
                err.className = 'err show';
              }

              function poll() {
                if (inflight) return;
                inflight = true;
                fetch('webchat/poll?conv=' + encodeURIComponent(conv), { cache: 'no-store' })
                  .then(function (r) {
                    if (!r.ok) throw new Error('HTTP ' + r.status);
                    return r.json();
                  })
                  .then(function (list) {
                    markUp();
                    if (Object.prototype.toString.call(list) === '[object Array]') {
                      for (var i = 0; i < list.length; i++) add(String(list[i]), false);
                    }
                  })
                  .catch(function () { markDown(); })
                  .then(function () { inflight = false; });
              }

              function push(text) {
                sending = true;
                sendBtn.disabled = true;
                fetch('webchat/send', {
                  method: 'POST',
                  headers: { 'Content-Type': 'application/json' },
                  body: JSON.stringify({ conv: conv, text: text })
                })
                  .then(function (r) {
                    if (!r.ok) throw new Error('HTTP ' + r.status);
                    markUp();
                  })
                  .catch(function () { markDown(); })
                  .then(function () {
                    sending = false;
                    sendBtn.disabled = false;
                    poll();
                  });
              }

              function fit() {
                box.style.height = 'auto';
                var full = box.scrollHeight + 2;
                box.style.height = Math.min(full, 132) + 'px';
                box.style.overflowY = full > 132 ? 'auto' : 'hidden';
              }

              function submit() {
                var text = box.value.trim();
                if (!text || sending) return;
                add(text, true);
                box.value = '';
                fit();
                push(text);
              }

              box.addEventListener('keydown', function (e) {
                if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
                  e.preventDefault();
                  submit();
                }
              });
              box.addEventListener('input', fit);
              sendBtn.addEventListener('click', submit);
              window.addEventListener('focus', poll);
              document.addEventListener('visibilitychange', function () {
                if (!document.hidden) poll();
              });

              fit();
              toBottom();
              poll();
              setInterval(poll, 700);
            })();
            </script>
            </body>
            </html>
        """.trimIndent()
    }

    /** 最小 HTML 转义：标题和机器人名字是外部数据，不能直接拼进标签。 */
    private fun esc(raw: String): String {
        val sb = StringBuilder(raw.length + 16)
        for (c in raw) {
            when (c) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&#39;")
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }
}
