package com.astrlocal.ai.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.astrlocal.ai.App
import com.astrlocal.ai.core.bot.BotService

/**
 * 系统唤醒入口：开机（BOOT_COMPLETED）、覆盖安装（MY_PACKAGE_REPLACED）以及
 * KeepAlive 的看门狗闹钟（ACTION_WATCHDOG）都会走到这里。
 *
 * 只做一件事：如果用户本来就把机器人开着（settings.botEnabled 且有启用的平台），
 * 就把它拉回来 —— 机器人没在跑就重新 startBot()，还在跑就把前台服务叫起来。
 * 用户主动关掉机器人后（botEnabled=false）这里什么都不做。
 */
class KeepAliveReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        runCatching {
            val action = intent?.action ?: return
            if (action != Intent.ACTION_BOOT_COMPLETED &&
                action != Intent.ACTION_MY_PACKAGE_REPLACED &&
                action != ACTION_WATCHDOG
            ) return
            val app = context.applicationContext as? App ?: return
            val container = app.container
            if (!container.settings.value.botEnabled) return
            if (container.botStore.platforms.value.none { it.enabled }) return
            if (!container.bot.running.value) {
                // 进程被杀 / 开机：机器人本体与前台服务一起重建（= bot.start() + BotService.start()）
                container.startBot()
            } else {
                // 机器人还在跑，但前台服务可能被系统回收了：把服务重新叫起来
                BotService.start(app)
            }
        }
    }

    companion object {
        /** 看门狗闹钟的 action，KeepAlive.scheduleWatchdog 与 AndroidManifest 里都用它。 */
        const val ACTION_WATCHDOG = "com.astrlocal.ai.action.WATCHDOG"
    }
}
