package com.astrlocal.ai.core.bot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.astrlocal.ai.App
import com.astrlocal.ai.MainActivity
import com.astrlocal.ai.R
import com.astrlocal.ai.core.KeepAlive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Keeps the bot online while the app is in the background: message platforms use long polling /
 * websockets, so the process has to stay alive. Foreground service + persistent notification.
 */
class BotService : Service() {

    companion object {
        private const val CHANNEL = "astr_bot"
        private const val NOTIFICATION_ID = 1001

        /** 服务内看门狗检查周期。 */
        private const val WATCHDOG_PERIOD_MS = 30_000L
        /** 平台停在 ERROR 多久算「掉线」。 */
        private const val ERROR_GRACE_MS = 60_000L
        /** 任意两次自动重启之间的最小间隔。 */
        private const val RESTART_MIN_INTERVAL_MS = 120_000L

        fun start(context: Context) {
            val intent = Intent(context, BotService::class.java)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, BotService::class.java))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * 保活用的两个锁：
     *  - PARTIAL_WAKE_LOCK：CPU 不休眠，长轮询/WS 心跳才不会在息屏后掉线；
     *  - WIFI_MODE_FULL_HIGH_PERF：避免息屏后 WiFi 进入省电模式丢包。
     * 两个都是「不亮屏、低功耗」级别，随 service 一起释放，不会长期占着电。
     */
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    // ---- 服务内看门狗：机器人掉线 / 平台 ERROR 时自动重启（与 KeepAlive 的系统闹钟互补）
    private val watchdogScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var watchdogJob: Job? = null
    private val restartGuard = Any()
    @Volatile private var lastRestartAt = 0L
    private val errorSince = HashMap<String, Long>()

    private fun acquireLocks() {
        runCatching {
            if (wakeLock == null) {
                val pm = getSystemService(PowerManager::class.java)
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "astr:bot")?.apply {
                    setReferenceCounted(false)
                    acquire(12 * 60 * 60 * 1000L) // 12 小时封顶，service 存活时会重新拿
                }
            } else if (wakeLock?.isHeld == false) {
                wakeLock?.acquire(12 * 60 * 60 * 1000L)
            }
        }
        runCatching {
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(WIFI_SERVICE) as? WifiManager
                // WIFI_MODE_FULL_HIGH_PERF 从 API 29 起被 WIFI_MODE_FULL_LOW_LATENCY 取代；
                // 低版本没有新常量，只能继续用旧的，所以这里按版本分支并局部压掉告警。
                @Suppress("DEPRECATION")
                val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm?.createWifiLock(lockMode, "astr:wifi")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        }
    }

    private fun releaseLocks() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        wakeLock = null
        wifiLock = null
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        startWatchdog()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val container = (application as? App)?.container
        val count = container?.botStore?.platforms?.value?.count { it.enabled } ?: 0
        val notification = buildNotification(count)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // Android 14+：dataSync 单日只有 6 小时额度，机器人是长期在线的常驻用途 → specialUse
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        acquireLocks()
        // 让系统闹钟也盯着：进程被杀后由 KeepAliveReceiver 重新拉起
        KeepAlive.scheduleWatchdog(this)
        return START_STICKY
    }

    override fun onDestroy() {
        watchdogJob?.cancel()
        watchdogJob = null
        releaseLocks()
        super.onDestroy()
        // 注意：这里不再调 bot.stop()。stop() 会把 settings.botEnabled 写成 false，
        // 系统回收服务后就再也不会自动恢复了。用户主动停止走 AppContainer.stopBot()，
        // 那里会调 bot.stop() 并把 botEnabled 置 false。
        runCatching {
            val container = (application as? App)?.container
            if (container?.settings?.value?.botEnabled != true) {
                // 只有用户主动停止（或机器人确实没开）时才取消看门狗闹钟
                KeepAlive.cancelWatchdog(this)
            }
        }
    }

    // ------------------------------------------------------------------ watchdog

    private fun startWatchdog() {
        if (watchdogJob?.isActive == true) return
        watchdogJob = watchdogScope.launch {
            while (isActive) {
                delay(WATCHDOG_PERIOD_MS)
                runCatching { watchdogTick() }.onFailure { t ->
                    runCatching {
                        (application as? App)?.container?.bot?.log("warn", "看门狗异常：${t.message}")
                    }
                }
            }
        }
    }

    /**
     * 每 30 秒检查一次：
     *  - 机器人整体没在跑 → container.startBot()；
     *  - 已启用平台的 runtime 丢了 → 重启机器人；
     *  - 平台停在 ERROR 超过 60 秒 → 重启机器人。
     */
    private fun watchdogTick() {
        val container = (application as? App)?.container ?: return
        if (!container.settings.value.botEnabled) {
            errorSince.clear()
            return
        }
        val enabled = container.botStore.platforms.value.filter { it.enabled }
        if (enabled.isEmpty()) {
            errorSince.clear()
            return
        }
        val bot = container.bot
        if (!bot.running.value) {
            autoRestart(bot, "看门狗：机器人未运行，自动重启") { container.startBot() }
            return
        }
        val now = System.currentTimeMillis()
        val alive = HashSet<String>()
        for (cfg in enabled) {
            alive.add(cfg.id)
            val rt = bot.platformRuntime(cfg.id)
            if (rt == null) {
                autoRestart(bot, "看门狗：${cfg.display} 接入未运行，自动重连") { bot.restart() }
                return
            }
            if (rt.state.value.phase == Phase.ERROR) {
                val since = errorSince.getOrPut(cfg.id) { now }
                if (now - since >= ERROR_GRACE_MS) {
                    autoRestart(bot, "看门狗：${cfg.display} 掉线，自动重连") { bot.restart() }
                    return
                }
            } else {
                errorSince.remove(cfg.id)
            }
        }
        // 已停用/删除的平台不再保留 ERROR 计时
        errorSince.keys.retainAll(alive)
    }

    /** 执行一次自动重启；120 秒冷却期内直接跳过。 */
    private fun autoRestart(bot: BotCore, message: String, action: () -> Unit) {
        val now = System.currentTimeMillis()
        synchronized(restartGuard) {
            if (now - lastRestartAt < RESTART_MIN_INTERVAL_MS) return
            lastRestartAt = now
        }
        errorSince.clear()
        bot.log("warn", message)
        runCatching { action() }
        // restart() 里 stop() 会把 botEnabled 写成 false，若随后 start() 失败开关就残留 false；
        // 系统再回收进程后看门狗也不会恢复它 —— 这里兜底改回 true。
        runCatching {
            val s = (application as? App)?.container?.settings ?: return@runCatching
            if (!s.value.botEnabled) s.update { it.copy(botEnabled = true) }
        }
    }

    private fun ensureChannel() {
        val mgr = getSystemService(NotificationManager::class.java)
        if (mgr.getNotificationChannel(CHANNEL) != null) return
        val channel = NotificationChannel(CHANNEL, "机器人常驻", NotificationManager.IMPORTANCE_LOW).apply {
            description = "让消息平台在后台保持在线"
            setShowBadge(false)
        }
        mgr.createNotificationChannel(channel)
    }

    private fun buildNotification(platforms: Int): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply { addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP) },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val builder =
            Notification.Builder(this, CHANNEL)
        return builder
            .setContentTitle("AstrLocal 机器人运行中")
            .setContentText("$platforms 个消息平台在线 · 本地模型应答")
            .setSmallIcon(R.drawable.ic_stat_bot)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }
}
